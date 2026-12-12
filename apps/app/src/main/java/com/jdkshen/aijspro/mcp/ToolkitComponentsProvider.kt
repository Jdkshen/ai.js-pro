package com.jdkshen.aijspro.mcp

import android.content.Context
import android.os.Build
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jdkshen.aijspro.BuildConfig
import com.jdkshen.aijspro.network.VersionService
import com.stardust.autojs.runtime.tool.ToolchainRuntime
import com.stardust.autojs.runtime.tool.ToolchainStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

/** Local backend used by the existing isolated :tools provider; no HTTP/MCP loopback. */
internal class ToolkitComponentsProvider(private val context: Context) {
    private val home get() = File(context.noBackupFilesDir, "apk-components")
    private fun sources() = ToolkitComponentSources(
        File(home, ".sources"), VersionService.updateSourceUrl(context), BuildConfig.ANDROID_TOOLCHAIN_FEED,
    )
    fun acquireUse(): AutoCloseable = try {
        ToolkitComponentUseGuard.acquireUse(context.noBackupFilesDir)
    } catch(error:ToolkitComponentUseGuard.BusyException) {
        throw ToolkitException("COMPONENT_IN_USE","组件正在删除，请稍后再启动工具任务","component")
    }
    fun remove(args:JsonObject):JsonObject {
        val id=args.tString("component")
        val target=store(id) // whitelist validation must precede any destructive operation.
        val lease=try { ToolkitComponentUseGuard.acquireRemoval(context.noBackupFilesDir) }
        catch(error:ToolkitComponentUseGuard.BusyException) {
            throw ToolkitException("COMPONENT_IN_USE",error.message?:"组件正在使用，请先结束工具任务和终端命令","component")
        }
        try {
            require(home.isDirectory||home.mkdirs()){"无法创建组件状态目录"}
            val result=JsonParser().parse(target.remove().toString()).asJsonObject
            val removedAt=System.currentTimeMillis()
            ToolkitIo.atomic(File(home,".removed-$id")){it.writeText(removedAt.toString())}
            result.addProperty("id",id)
            result.addProperty("removedAt",removedAt)
            return result
        } finally { lease.close() }
    }
    fun store(id: String): ToolchainStore {
        require(id in ToolkitComponentSources.ENTRIES) { "未知MCP组件：$id" }
        return ToolchainStore(storeRoot(id), id)
    }
    private fun storeRoot(id:String)=if(id=="cpp") ToolchainRuntime.root(context) else File(home,id)
    fun enrich(id: String, status: JsonObject): JsonObject {
        status.addProperty("lastRemovedAt",runCatching{File(home,".removed-$id").readText().trim().toLong()}.getOrDefault(0L))
        val metadata = sources().status(id, org.json.JSONObject(status.toString()))
        JsonParser().parse(metadata.toString()).asJsonObject.entrySet().forEach { (key,value) ->
            if (key == "needsUpdate") status.addProperty(key, status.get(key)?.asBoolean == true || value.asBoolean)
            else status.add(key, value)
        }
        val local=ToolkitComponentLocalFiles.inspect(storeRoot(id),id)
        JsonParser().parse(local.toString()).asJsonObject.entrySet().forEach{(key,value)->status.add(key,value)}
        // A validated active installation remains removable even when bounded inventory is incomplete.
        if(status.get("installed")?.asBoolean==true) {
            status.addProperty("removable",true)
            status.addProperty("hasLocalFiles",true)
        }
        status.addProperty("installedBytes", status.get("unpackedSize")?.takeUnless { it.isJsonNull }?.asLong ?: 0L)
        val supported = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" && Build.VERSION.SDK_INT >= if (id == "cpp") 28 else 26
        status.addProperty("installable", supported)
        status.addProperty("reason", when {
            !supported -> "组件仅支持 ARM64，且需要 Android ${if(id=="cpp") "9" else "8"} 或更高版本"
            status.get("requiresExecutableDownloadPolicy")?.asBoolean == true && !ToolchainRuntime.canExecuteDownloaded(context) -> "当前 Android 执行策略不允许直接运行下载的原生工具；安装不代表可以执行"
            else -> ""
        })
        status.addProperty("installTool", "apk_component_install")
        return status
    }
    fun refresh(args: JsonObject): JsonObject {
        val requested = args.tString("component", "")
        val ids = if (requested.isEmpty()) ToolkitComponentSources.ENTRIES.keys else setOf(requested)
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
        val source = sources()
        ids.forEach { id ->
            require(id in ToolkitComponentSources.ENTRIES) { "未知MCP组件：$id" }
        }
        val reports = if (requested.isEmpty()) source.refreshBatch(ids, abi, Build.VERSION.SDK_INT)
            else org.json.JSONArray().put(source.refresh(requested, abi, Build.VERSION.SDK_INT).put("id",requested))
        val results = (0 until reports.length()).map { index ->
            val result = reports.getJSONObject(index)
            val id = result.getString("id")
            ToolkitIo.json("id" to id, "checkedAt" to result.optLong("checkedAt"),
                "candidates" to JsonParser().parse(result.getJSONArray("candidates").toString()),
                "errors" to JsonParser().parse(result.getJSONArray("errors").toString()))
        }
        return ToolkitIo.json("checked" to results, "installed" to false,
            "note" to "本次只检查两个源的清单，不下载或替换组件；读取状态可查看可用版本")
    }
    fun install(args: JsonObject): JsonObject {
        require(Build.VERSION.SDK_INT >= 26) { "可选MCP组件需要Android8或更高" }
        val id = args.tString("component")
        val progress = ByteArrayOutputStream()
        val result = try {
            sources().install(id, args.tString("manifestUrl", ""), store(id),
                Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown", Build.VERSION.SDK_INT,
                PrintStream(progress, true, "UTF-8"))
        } catch (error: ToolchainStore.ActiveVersionChangedException) {
            throw ToolkitException("COMPONENT_CHANGED", error.message ?: "组件版本已变化，请重新检查更新", "component")
        }
        if (id in setOf("jadx", "apktool")) store(id).activeDirectory()?.let {
            File(it, ToolkitComponentSources.ENTRIES.getValue(id)).setWritable(false, false)
        }
        return JsonParser().parse(result.toString()).asJsonObject.apply {
            addProperty("log", progress.toString("UTF-8").replace("cpp", id).takeLast(8000))
        }
    }
    fun builtins(): List<JsonObject> = listOf(
        Triple("d8", "D8 / R8", com.stardust.autojs.runtime.tool.AndroidBuildTool::class.java),
        Triple("smali", "Smali / Baksmali", org.jf.smali.Main::class.java),
        Triple("apksig", "APK 签名与验签", com.android.apksig.ApkSigner::class.java),
    ).map { (id,name,type) ->
        // Class literals survive R8 renaming; a class-name string here can report a
        // present builtin as missing in release builds.
        val present = runCatching { Class.forName(type.name, false, context.classLoader) }.isSuccess
        ToolkitIo.json("id" to id, "name" to name, "description" to "随主程序提供，通过应用更新维护",
            "componentKind" to "mcp-tool", "builtin" to true, "installed" to present, "available" to present,
            "installable" to false, "version" to "builtin", "availableVersion" to "builtin", "sources" to emptyList<Any>(),
            "updateAvailable" to false,
            "sourceLabel" to "内建", "installedBytes" to null, "downloadBytes" to null,
            "reason" to if(present) "内建能力，无需单独下载" else "当前构建缺少此类，不能单独安装")
    }
}
