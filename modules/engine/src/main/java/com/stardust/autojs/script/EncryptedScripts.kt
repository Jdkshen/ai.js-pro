package com.stardust.autojs.script

import android.util.Log

import com.stardust.autojs.engine.encryption.ScriptEncryption
import com.stardust.autojs.engine.encryption.ScriptPayloadV2
import com.stardust.pio.PFiles
import java.io.File

/**
 * 打包产物脚本的统一入口：把「文件头 + 密文」还原成可以直接执行的脚本源。
 *
 * <p>以前解密只做在打包运行时的 Rhino 引擎里（`XJavaScriptEngine`），于是
 * **QuickJS 引擎的打包应用会拿密文当源码解析**（`illegal character` 之类的报错）。
 * 这里把「解密 + 按载荷类型分发」集中到一处，两种引擎共用。
 *
 * <p>载荷类型来自文件头 flags 的高字节（见 [EncryptedScriptFileHeader]）：
 * - 文本 → [StringScriptSource]
 * - Rhino 编译类 → [CompiledJavaScriptSource]
 * - QuickJS 字节码 → [QuickJsBytecodeSource]
 */
object EncryptedScripts {

    private const val TAG = "EncryptedScripts"

    /** 新方案（随机盐 + 签名指纹）的派生材料：由启动器在解密前注入。 */
    @Volatile
    private var hardenedPackageName: String? = null

    @Volatile
    private var hardenedSalt: String? = null

    @Volatile
    private var hardenedFingerprint: String? = null

    /**
     * 告诉这里「产物用的是新方案」：能用原生就用原生解密（密钥不落到 Java 侧）。
     *
     * <p>不设也能跑：走 JVM 侧的 [ScriptEncryption]（旧算法产物、或原生库不可用时）。
     */
    @JvmStatic
    fun setHardenedParams(packageName: String?, salt: String?, fingerprint: String?) {
        hardenedPackageName = packageName
        hardenedSalt = salt
        hardenedFingerprint = fingerprint
    }

    /**
     * @return 加密脚本对应的可执行脚本源；文件没有加密头时返回 null（调用方继续走普通文件源）。
     */
    @JvmStatic
    @JvmOverloads
    fun toSource(file: File, name: String = file.name): JavaScriptSource? {
        val bytes = PFiles.readBytes(file.path)
        if (!EncryptedScriptFileHeader.isValidFile(bytes)) {
            return null
        }
        if (EncryptedScriptFileHeader.payloadTypeOf(EncryptedScriptFileHeader.readFlags(bytes))
                == EncryptedScriptFileHeader.PAYLOAD_TYPE_SCRIPT_PACK) {
            // 脚本容器（scripts.pack）不是可执行脚本：它由启动器解包，不能被当源码执行。
            return null
        }
        return sourceOf(bytes, name, file.absolutePath)
    }

    /**
     * 解密「整个文件就是一份加密载荷」的容器（目录工程的 {@code scripts.pack}）。
     *
     * @return 解密后的原始字节；没有加密头（或只有头没有内容）时返回 null。
     */
    @JvmStatic
    fun decryptPayload(bytes: ByteArray): ByteArray? {
        if (bytes.size <= EncryptedScriptFileHeader.BLOCK_SIZE
                || !EncryptedScriptFileHeader.isValidFile(bytes)) {
            return null
        }
        return decryptBytes(bytes)
    }

    /**
     * 从「嵌在原生库尾部的载荷」还原脚本源（打包时选了 {@code scriptStorage=native} 的产物）。
     *
     * <p>产物里没有脚本文件：加密载荷被追加到各个 ABI 的 {@code libaijscrypto.so} 末尾，
     * 由原生代码读自己的文件尾部取回（见 [EmbeddedScriptFooter] / [NativeScriptCrypto]）。
     *
     * @return 可执行的脚本源；没有内嵌载荷或头不合法时返回 null
     */
    @JvmStatic
    @JvmOverloads
    fun toSourceFromLibrary(name: String = "main"): JavaScriptSource? {
        val payload = NativeScriptCrypto.readEmbeddedPayload()
        if (payload == null) {
            Log.e(TAG, "原生库里没有内嵌脚本载荷（产物不完整或不是 native 存放）")
            return null
        }
        if (!EncryptedScriptFileHeader.isValidFile(payload)) {
            Log.e(TAG, "内嵌脚本载荷的文件头不合法")
            return null
        }
        return sourceOf(payload, name)
    }

    /** 按文件头的载荷类型分发：文本 / Rhino 编译类 / QuickJS 字节码。 */
    private fun sourceOf(bytes: ByteArray, name: String, scriptPath: String? = null): JavaScriptSource {
        val flags = EncryptedScriptFileHeader.readFlags(bytes)
        val plain = decryptBytes(bytes)
        val executionMode = flags.toInt() and
                (JavaScriptSource.EXECUTION_MODE_UI or JavaScriptSource.EXECUTION_MODE_AUTO or
                        JavaScriptSource.EXECUTION_MODE_ACTIVITY_HOST)
        return when (EncryptedScriptFileHeader.payloadTypeOf(flags)) {
            EncryptedScriptFileHeader.PAYLOAD_TYPE_RHINO_CLASS -> {
                val payload = CompiledScriptPayload.read(plain)
                CompiledJavaScriptSource(name, payload.className, payload.classBytes, executionMode, scriptPath)
            }
            EncryptedScriptFileHeader.PAYLOAD_TYPE_QUICKJS_BYTECODE ->
                QuickJsBytecodeSource(name, plain, executionMode)
            else -> StringScriptSource(name, String(plain, Charsets.UTF_8), scriptPath)
        }
    }

    /**
     * 解密：优先让原生库干活（密钥不落到 Java 侧），不可用或失败时回退 JVM 实现。
     *
     * <p>回退是刻意保留的：原生产物没打进包、ABI 被裁剪、或者原生自检发现异常，
     * 都不应该让用户的打包应用直接跑不起来。
     */
    private fun decryptBytes(bytes: ByteArray): ByteArray {
        // task-126：v2（AES-256-GCM）在**拿到完整载荷的这一层**短路 —— 不能先撞原生（原生只有 CBC，
        // 只会白失败一次并打印误导性的「密文长度不是 16 字节的整数倍」）。判定用同一份 ScriptPayloadV2.isV2。
        if (ScriptPayloadV2.isV2(bytes)) {
            val keyV2 = ScriptEncryption.keyV2OrNull()
                ?: throw IllegalStateException(
                        "v2 载荷但运行端没有注入 v2 密钥：请确认 AssetsProjectLauncher 调了 ScriptEncryption.setKeyV2(deriveKeyV2(包名, 盐, 指纹))")
            Log.i(TAG, "C-INRT: payload=v2 (AES-256-GCM) → JVM 路径（原生只认 v1）")
            return ScriptPayloadV2.decrypt(bytes, keyV2)
        }
        val packageName = hardenedPackageName
        val salt = hardenedSalt
        val fingerprint = hardenedFingerprint
        if (packageName != null && salt != null && fingerprint != null
                && NativeScriptCrypto.isAvailable()) {
            try {
                return NativeScriptCrypto.decrypt(bytes, EncryptedScriptFileHeader.BLOCK_SIZE,
                        bytes.size - EncryptedScriptFileHeader.BLOCK_SIZE,
                        packageName, salt, fingerprint)
            } catch (error: Throwable) {
                Log.w(TAG, "原生解密失败，回退 JVM 实现", error)
            }
        }
        return ScriptEncryption.decrypt(bytes, EncryptedScriptFileHeader.BLOCK_SIZE)
    }

    /** 文件是否带加密头（打包产物）。 */
    @JvmStatic
    fun isEncrypted(file: File): Boolean {
        val bytes = PFiles.readBytes(file.path)
        return EncryptedScriptFileHeader.isValidFile(bytes)
    }
}
