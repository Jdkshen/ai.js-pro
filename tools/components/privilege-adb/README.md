# 内置无线 ADB 组件

这是按需下载的文件组件，不需要安装 Shizuku APK，也不需要 Root。首次使用仍需要用户在 Android 11+ 的「开发者选项 → 无线调试 → 使用配对码配对设备」中手动确认。重启设备或关闭无线调试后，应重新启动宿主自己的 shell broker；不承诺系统不允许的永久免授权。

## 接口

类：`com.jdkshen.aijspro.privilege.component.AdbComponent`

标准 `loadDefault(Context, Context, Object, Object)` 返回本组件实例；`ping()` 返回组件版本；`nativePing()` 从本组件 ClassLoader 的 native 搜索路径加载 `libadb.so`，调用真实 JNI 协议版本探针，不启动网络、创建密钥或弹出权限。旧宿主最低版本限制为 1627，当前组件 1.0.1 / `versionCode=2`。

```java
public static String pair(String host, int port, String code,
    String privateKeyDir, String libraryPath, int timeoutMs);
public static String shell(String host, int port, String command,
    String privateKeyDir, String libraryPath, int timeoutMs);
```

二者均返回 JSON，在后台线程调用。`host` 为数字 IPv4/IPv6；`timeoutMs` 为 500～120000，约束整个网络操作（包含连接、握手、全部读写），不包含首次 AndroidKeyStore/RSA 身份生成的耗时。`libraryPath` 可以是已校验组件的 `lib/arm64-v8a/libadb.so` 绝对路径或其所在目录；不接受远程路径。`privateKeyDir` 应是宿主 `Context.getNoBackupFilesDir()` 下的独立目录，不能使用共享存储或组件版本目录。

`pair` 的 `port` 是配对弹窗显示的端口，`code` 是六位数字。成功返回：

```json
{"ok":true,"paired":true,"transport":"adb-tls","requiresConnectPort":true}
```

配对后，使用无线调试主页显示的**连接端口**调用 `shell`，两个端口不能混用。连接只能使用刚才配对的相同密钥目录。组件要求 TLS 连接，遇到明文/旧式 AUTH 端口会拒绝，不自动弹出另一轮 USB 授权。

```json
{"ok":true,"connected":true,"transport":"adb-tls","exitCode":0,"stdout":"uid=2000(shell)...\n","stderr":"","truncated":false}
```

`shell` 使用 `shell_v2` 返回真实远端退出码，`exitCode != 0` 时 `ok=false`，仍返回输出和退出码。命令 UTF-8 最大 16384 字节；输出总计最大 1 MiB，超限立即关闭连接并返回 `ADB_OUTPUT_LIMIT`，不返回貌似完整的截断输出。组件是低层传输，宿主应只向其传入固定、经过宿主校验的 broker 启动命令，不把配对码或密钥作为普通脚本参数。

错误结构固定为 `{"ok":false,"error":"ADB_TIMEOUT","errorType":"IOException"}`。常见错误包括 `ADB_CONNECT_FAILED`、`ADB_PAIRING_REJECTED`、`ADB_PAIRING_REQUIRED`、`ADB_TLS_REQUIRED`、`ADB_TIMEOUT`、`ADB_OUTPUT_LIMIT` 和 `IDENTITY_KEY_UNAVAILABLE_REPAIR_REQUIRED`。不回显命令、配对码、私钥或底层 TLS 错误正文。后台会释放 socket/SSL/SPAKE2/AEAD，私钥、密码和派生密钥缓冲会清零。

身份由 AndroidKeyStore AES-256-GCM 加密后保存为 `adb-identity.pk8.aesgcm`。身份损坏或系统密钥丢失会明确报错，由用户触发重置并重新配对，不能悄悄替换密钥。卸载宿主会丢失身份。

## 构建

在仓库根目录运行（无需 Gradle、手机或外部管理器）：

```powershell
C:/Python314/python.exe tools/components/build-privilege-adb.py
```

默认使用 NDK r26d、JDK17、Android API35 编译 stub 和 build-tools34 D8；输出为 Android API30+ 的 arm64 组件。可以通过 `--ndk`、`--sdk`、`--jdk`、`--out` 覆盖本机工具路径。首次从 Maven Central 下载 Shizuku 同款 BoringSSL 静态 prefab，必须通过锁定 SHA-256；未通过拒绝编译。最终库只依赖系统 `libc/libm/libdl`，无需另带 `libc++_shared.so`，所有 LOAD 段 16KB 对齐。

主机回归：`C:/Python314/python.exe tools/components/privilege-adb/tests/run-host-tests.py`。需要 MSYS2 MinGW g++（可用 `--cxx` 覆盖）；测试直接编译生产 `ShellDecoder`，检查 WRTE 任意分片、stdout/stderr/exit 分流、协议错误和输出上限，并检查公开 Java ABI、13 项输入/错误/脱敏边界及仓库组件 ZIP/DEX/ELF 契约。仅测试时下载锁定 SHA 的 org.json jar，不会装进组件或主包。

输出：`.artifacts/privilege-adb-component/privilege-adb-1.0.1-arm64-v8a.zip`。内部包括：

```text
component.json
dex/classes.dex
lib/arm64-v8a/libadb.so
licenses/{NOTICE.txt,Shizuku-Apache-2.0.txt,BoringSSL-LICENSE.txt}
sources.lock.json
SOURCE.md
sources/src/main/{java,cpp}/...
sources/build-privilege-adb.py
```

构建器在最终 `component.json.files` 中为除清单自身以外的每个 payload（含源码、构建脚本、来源锁、说明和许可证）写入 SHA-256，安装器可以逐文件验证；清单自身不参与自引用哈希。同目录 `build-report.json` 保存外层 ZIP 大小、SHA-256 和每个条目的哈希；`native-readelf.txt` 保存 ELF LOAD 对齐及系统依赖。仅支持 arm64，新增 ABI 必须分别编译验收。

## 上游及变更

- 官方 Shizuku：[`b844bc491f1790c72328e1a8e5b2349f8978f0ea`](https://github.com/RikkaApps/Shizuku/tree/b844bc491f1790c72328e1a8e5b2349f8978f0ea)。采用其中 SPAKE2 名称（包含 NUL）、TLS exporter label（包含 NUL）、HKDF context、AES-GCM nonce 和 ADB RSA 公钥格式。
- 官方 BoringSSL：[`571a7432a19592c620fa316abde47770dad4f82b`](https://github.com/google/boringssl/tree/571a7432a19592c620fa316abde47770dad4f82b)，通过 Shizuku 原有 `io.github.vvb2060.ndk:boringssl:20250114` prefab 静态链接；包装构建仓库锁定为 `20b87e2e25a793531c9cd651c629c62976b42e2b`。
- Android 官方无线调试说明：[ADB wireless pairing](https://developer.android.com/tools/adb#wireless-android11-command-line)。配对是系统信任流程，组件不能替代用户确认。
- 本地改写为 Java + C++，不依赖 Kotlin、BouncyCastle、Android hidden Conscrypt 或 Shizuku Manager 服务/资源。新增总截止时间、所有权清理、shell_v2 输出、固定错误码；删除上游调试打印。详细来源和许可随包提供。

## 验收边界

独立 NDK/javac/D8 构建、DEX 入口和 ABI/16KB 校验可在电脑完成。真正的 AndroidKeyStore、配对码校验、无线 ADB 连接及 broker 挂接，需要后续经用户安排的手机测试。不要把静态构建通过写成手机免 Root 权限已通过。
