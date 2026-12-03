# 文件形态组件 PoC（task-148）—— 不装 APK 也能加载组件

日期：2026-11-16 · 分支：`feature/components` · 任务：task-148（w11-file-comp-poc）
对齐文档：`docs/plans/2026-11-16_文件形态组件_格式与加载器设计方案（task-147）.md`（w10，本 README 的契约与它 §2.5/§3.5 逐条对齐）

## 0. 一句话结论

`下载 zip → 解压到 App 私有目录 → DexClassLoader（librarySearchPath 指组件 lib）→ 反射调组件入口`
这条链的**宿主侧代码已写完，离线断言 47/47 全过**（清单校验 / zip 解压 / zip-slip / 类加载 / 反射调用 /
失败码 / 生产入口形状）。**真机部分（DexClassLoader 行为、System.load、librarySearchPath 是否命中、
optDir 是否可写、/proc/self/maps、同名库谁生效）未上机**——命令与期望值在 §5，由 Lead 跑；对应结论
一律在 §6 标「未验证」。

## 1. 红线遵守

- **未 build 工程**（没跑 gradle）、**未 install / publish / commit / 切分支**。只写了夹具构建脚本并本地跑过
  （javac + d8 + clang 三个单文件工具，产物全部落 `output/file-comp-poc-20261116/`）。
- 不动包名、`AutoJs*` 类名、`src/test/**`、`excluded-zip-files*`。
- **`PluginNativeLoader` 一行未改**：本任务是**新增独立包**，不读 `PackageManager`、不被既有代码引用。
  现有 OCR / 象棋 / 打包组件的 APK 加载路径行为**不变**。
- 文件面零重叠：w10 只写 `docs/plans/`；本任务只写 `components/` 新包 + `tools/fixtures/file-component/`。

## 2. 新增文件

| 文件 | 行 | 作用 |
|---|---|---|
| `modules/engine/src/main/java/com/stardust/autojs/components/ComponentManifest.java` | 299 | `component.json` → 不可变描述；逐字段校验 + 点名 code。**纯 Java（org.json），无 Android 依赖** |
| `.../components/ComponentArchive.java` | 235 | zip 安全解压（zip-slip 双保险 + 条目/单文件/总量限额）、读写小文件。**纯 Java** |
| `.../components/ComponentEntryProbe.java` | 155 | 反射调入口 `public static String xxx()`；失败点名 8 个 code。**纯 Java** |
| `.../components/FileComponentLoader.java` | 545 | Android 侧胶水：私有目录、System.load、DexClassLoader、optDir 可写性、`/proc/self/maps` 取证、对照实验入口 |
| `tools/fixtures/file-component/component.json` | | 夹具清单（契约样例，含 `entry.method`） |
| `tools/fixtures/file-component/src/com/aijspro/poc/ComponentEntry.java` | | 夹具入口：`ping()` + `nativePing()` + 生产形状 `loadDefault(Object×4)` |
| `tools/fixtures/file-component/native/native.c` | | 最小 JNI 库（1 个符号 + `JNI_OnLoad`），`-DPOC_LIB_VERSION` 出 v1/v2 两版 |
| `tools/fixtures/file-component/build.py` | | 夹具构建：javac→d8→jar→clang→**确定性 zip**（不碰 gradle） |
| `tools/fixtures/file-component/verify/VerifyJvm.java` + `verify-jvm.ps1` | | 离线断言（47 项）+「无 Android 依赖」编译证明 |
| `tools/fixtures/file-component/deploy-probe.js` | | 真机验证脚本（App 内运行，含 4 个对照实验，输出 `C-COMP-PROBE:` 前缀） |

> **行号口径提醒（实测 2026-11-16，w10 真机侧也踩到）**：这 4 个文件是 **LF-only UTF-8（无 BOM）**。
> Windows PowerShell 5.1 的 `Get-Content`/`Select-String` **默认按 ANSI(GBK) 解码**，会读出**更少的行数**
> （实测：`ComponentManifest` 291 vs 299、`ComponentArchive` 231 vs 235、`ComponentEntryProbe` 145 vs 155、
> `FileComponentLoader` 517 vs 545）。核行号必须 `Get-Content -Encoding UTF8`（或用 read 工具）；
> **行数对不上先怀疑编码，不是文件被改动**。

关键位置（供方案文档引用行号，均按 UTF-8 口径的真行号）：

- 解压安装 + `READY` 标记：`FileComponentLoader.java:122-160`（`READY` 内容照抄
  `PluginNativeLoader.java:103`：`version|abi|files|source`）
- DexClassLoader 三参数（**第 3 个是 librarySearchPath**）：`FileComponentLoader.java:261-266`（构造在 :262）
- optDir 可写性取证（实验 1c）：`FileComponentLoader.java:252-264, 342-356`
- 宿主按绝对路径 `System.load`：`FileComponentLoader.java:318-340`（`loadHostAbsolute`，`System.load` 在 :334；与
  `PluginNativeLoader.java:124` 同手法）
- 对照实验（librarySearchPath=null）：`FileComponentLoader.java:189-191` / 脚本入口 `:427-437`
- `/proc/self/maps` 取证：`FileComponentLoader.java:372-398`（`countMapsLines`）
- 同路径二次 `System.load` 取证：`FileComponentLoader.java:358-370`（`duplicateLoad`）
- ABI 不匹配点名：`FileComponentLoader.java:231-241`
- 清单非法值拦截（`..`/绝对路径/库名带目录/schema 版本/`entry.method`）：`ComponentManifest.java:105-172, 252-266`
- zip-slip 双保险：`ComponentArchive.java:130-139`
- 入口反射 + 「同名方法参数个数不符」诊断：`ComponentEntryProbe.java:61-133, 135-151`

## 3. 契约 v1（组件作者能看到的全部）

```
<filesDir>/components/<id>/<version>/
    component.json           # 唯一清单（字段见下表）
    dex/classes.dex          # entry.dex 指向它；也可以是含 classes.dex 的 jar（DexClassLoader 两者都吃）
    lib/<abi>/*.so           # 可选；native.abi 非空时按 ABI 分子目录
    assets/**                # 可选；解成普通文件目录，不走 AssetManager.addAssetPath
    READY                    # 安装完成标记（loader 写，不随 zip 发）
<filesDir>/components/<id>/active    # 当前生效 version 文本
<codeCacheDir>/components/<id>/<version>/   # dex 的 optDir（odex）
```

| 字段 | 必填 | 默认 | 规则 |
|---|---|---|---|
| `schema` | ✓ | — | 只认 `1`；其它值点名 `MANIFEST_UNSUPPORTED_SCHEMA` |
| `id` | ✓ | — | `[A-Za-z0-9._-]+`、不含 `..`（会当目录名用） |
| `version` | ✓ | — | 同上；**升级必须 bump 它**（见硬约束 2） |
| `entry.method` | 生产必填 | 空 | 生产装配入口名（v1 生产值 `loadDefault`）。**本 PoC 只解析并回显，不调用**（PoC 探活走 `entry.ping`） |
| `entry.dex` | | `dex/classes.dex` | 目录内相对路径；禁绝对路径/`..`/反斜杠 |
| `entry.class` | ✓ | — | 点分 Java 类名 |
| `entry.ping` | | `ping` | 无参 `public static String` 探活方法（PoC 必调） |
| `entry.nativePing` | | `nativePing` | 无参 `public static String` JNI 探活方法（声明了 native 时调） |
| `native.load` | | 有 libraries 时 `component` | `component`（组件自己 loadLibrary，靠 librarySearchPath）/ `host`（宿主绝对路径 load，**生产兜底可选值**，也是 A/B 对照）/ `none` |
| `native.abi` | | 空 | 非空时库在 `lib/<abi>/`；与设备首选 ABI 不符点名 `NATIVE_ABI_MISMATCH` |
| `native.libraries` | | 空 | 纯文件名、必须以 `.so` 结尾；**依赖在前**（如 `libc++_shared.so` 在前） |

入口约定：`public static String ping()`（探活）+ `public static Object loadDefault(Context, Context, Object, Object)`
（生产装配，**方法名与参数个数保留**，只允许反射这两个名字；不提供任意方法调用入口）。

夹具里三个都在：`ping()` 返回 `ok`、`nativePing()` 返回 `native-ok|v=<n>|via=<加载方式>`、
`loadDefault(Object,Object,Object,Object)` 只验形状（真机不调用；`VerifyJvm` 已断言「拿它当无参 ping 调」会报
`ENTRY_METHOD_HAS_PARAMETERS` 并点出参数个数）。

### 三条硬约束（方案里必须写）

1. **组件里若有 Activity/Service/Provider/Receiver ⇒ 文件形态做不到**。这些必须由 `PackageManager`
   登记；纯文件形态没有安装态，系统不会解析组件里的 AndroidManifest。组件只能是「纯代码 + 数据 + .so」。
2. **已 `System.load` 的 .so 不能卸载**（Android 无 dlclose 公开 API）⇒ 升级只能换新版本目录 +
   **重启进程**；同一进程内新旧两份 .so 会同时映射（符号/全局状态可能打架）。所以
   `installFromZip` 对**同 version 默认拒绝覆盖**（`COMPONENT_VERSION_EXISTS`）。
3. **权限只能靠宿主**：组件没有自己的 uid、声明不了权限、申请不到运行时权限，只能借用宿主已授权的
   （存储/无障碍/悬浮窗/……）。

## 4. 离线验证（可复现；无设备、无 gradle、无 adb）

> 行号/文件读取请用 UTF-8 口径（见 §2 顶部的「行号口径提醒」），PowerShell 5.1 默认 ANSI 解码会少算 8~28 行。

```powershell
# 1) 造夹具（javac + d8 + clang，产物只在 output/）
C:/Python314/python.exe -X utf8 tools/fixtures/file-component/build.py

# 2) 离线断言（编译 Android 胶水 + 编译纯类 + 跑 47 项断言）
powershell -NoProfile -ExecutionPolicy Bypass -File tools/fixtures/file-component/verify-jvm.ps1
```

本机实际结果（2026-11-16，Windows + JDK 17 + android-35 + NDK r26d）：

```
OK  step A: Android-facing loader compiles against android.jar (4 files)
OK  step B: ComponentManifest/Archive/EntryProbe compile with no android.jar (no Android dependency)
OK  step C: fixture ComponentEntry compiles
OK  step D: VerifyJvm compiles
...
RESULT: checks=47 failures=0
ALL OFFLINE CHECKS PASSED
```

夹具产物（`output/file-comp-poc-20261116/`，**确定性构建**：同输入同 sha256，实测连续两次一致）：

| 文件 | 大小 | sha256(前 16) | 说明 |
|---|---|---|---|
| `dex/classes.dex` | 2060 B | `5783505650180a26` | dex 035；`dexdump` 确认含 `Lcom/aijspro/poc/ComponentEntry;` 与 `nativePingImpl` |
| `classes.jar` | 2180 B | `8a788adde0b5b6db` | 同一 dex 封成 jar（A/B「dex vs jar」用） |
| `native/arm64-v8a/libpoc.so` | 5368 B | `a395f0efd9d70ef9` | 导出 `Java_com_aijspro_poc_ComponentEntry_nativePingImpl` + `JNI_OnLoad`；16 KB 页对齐 |
| `native-v2/arm64-v8a/libpoc.so` | 5368 B | `a3248e1e59e79c02` | 同名库 v2（返回 `native-ok|v=2`），做 SONAME 实验 |
| `poc-component.zip` | 10534 B | `332b19a8eefd3350` | 5 条目：`component.json`/`dex/classes.dex`/`classes.jar`/`lib/arm64-v8a/libpoc.so`/`assets/probe.txt` |
| `poc-component-v2.zip` | 10534 B | `1ea6382e1d7b2682` | version `1.0.1` + v2 库 |

离线断言覆盖（`VerifyJvm.java`，47 项）：

1. 清单正常解析 14 项（含 `entry.method=loadDefault`、`libraryRelativePath` 拼出 `lib/arm64-v8a/libpoc.so`、
   `toJson` 可再解析且保留 `method`）。
2. 清单拒绝 7 类非法输入并点名 code（缺 schema / schema 版本 / id 带 `..` / 库名带目录 /
   `native.load` 非法 / 入口类名非法 / dex 绝对路径）。
3. zip 解压 4 条目、落地路径、内容逐字一致；`readZipEntry` 缺条目点名 `ARCHIVE_ENTRY_MISSING`。
4. **zip-slip**：`../evil.txt` 被拒（`ARCHIVE_UNSAFE_ENTRY`）且**越界文件确实没写出**。
5. 类加载 + 反射：`ping()` 返回 `ok`；类不存在/方法不存在/非 static 三种失败码；
   `loadDefault` 4 参形状仍存在，且「当无参 ping 调」→ `ENTRY_METHOD_HAS_PARAMETERS`。
6. `nativePing()` 在 JVM 上**点名失败**（`ENTRY_INVOCATION_FAILED`，消息含 `loadLibrary` 与
   `UnsatisfiedLinkError`）——证明失败路径不静默、不吞成 null。
7. 真实组件包布局与清单交叉校验（条目集合、`entry.dex` 在包里、库在包里、dex magic、ELF magic、aarch64）。

**为什么这三门类能在 JVM 上跑**：它们刻意不 import 任何 `android.*`；step B 用**不带 android.jar**
的 classpath 单独编译成功（并断言 `classes-pure` 里没有 `android/` 引用）。Android 专属部分
（DexClassLoader/System.load/optDir 可写性/maps）集中在 `FileComponentLoader` 一个文件里。

## 5. 真机验证（由 Lead 执行）

```powershell
# 0) 前置：一份包含 components 新包的包（本任务不 build）。注意打包版还要求重建 template.apk，
#    否则打包版没有这个类（engine 改动进模板是既有发布规则）。

# 1) 推夹具
adb -s <serial> push output/file-comp-poc-20261116/poc-component.zip    /sdcard/Download/
adb -s <serial> push output/file-comp-poc-20261116/poc-component-v2.zip /sdcard/Download/

# 2) 运行 tools/fixtures/file-component/deploy-probe.js（App 内「运行脚本」，Rhino 即可）
#    或任意脚本里一行：
#    var L = Packages.com.stardust.autojs.components.FileComponentLoader;
#    print(L.installAndProbeJson(context, "/sdcard/Download/poc-component.zip", "poc"));

# 3) 抓结果
adb -s <serial> logcat -d | Select-String -Pattern 'C-COMP'
```

期望（happy path）：

```
C-COMP: installed id=poc version=1.0.0 files=5 dir=/data/user/0/<pkg>/files/components/poc/1.0.0
C-COMP: DexClassLoader ok dex=.../components/poc/1.0.0/dex/classes.dex optDir=/data/user/0/<pkg>/code_cache/components/poc/1.0.0 librarySearchPath=.../components/poc/1.0.0/lib/arm64-v8a parent=...
C-COMP: probe done id=poc ping=ok native=native-ok|v=1|via=component-loadLibrary ok=true mapsHits=<>=1> json={...}
```

`probeJson` 的返回里，方案要的三条实验证据是这几个字段：

| 字段 | 回答哪个问题 | 期望 |
|---|---|---|
| `optDexDirWritable` / `optDexDirWriteError` | **1c**：`getCodeCacheDir()` 子目录能不能真写 | `true`（false 时 error 里是 errno 级别的原文） |
| `native.ping` 里的 `via=` | 1a/2a：库是谁加载的 | `component-loadLibrary`（component 模式）/ `host-preloaded`（host 模式） |
| `native.duplicateLoad` | 2b：同路径再 `System.load` 一次 | `ok(no-throw)` 或 `threw=<异常原文>` |
| `native.mapsHits` | 2c：已映射的 .so 能否在 `/proc/self/maps` 看到绝对路径 | `>=1`（脚本里还会逐行打印路径） |
| `probeControlJson`（脚本第 2 步） | 1b：librarySearchPath=null 的对照 | nativePing 失败，`dlopen failed ... not found` |
| 装 v2 后 maps 行数/路径 | 3：同名 SONAME 谁生效 | `native.ping` 里的 `v=` + maps 里是否两个版本目录都在 |

失败码表（真机若失败，用这张表定位；全部带绝对路径）：

| code | 含义 / 先查什么 |
|---|---|
| `COMPONENT_NOT_INSTALLED` | `active` 标记不存在 → 没装过（先 installFromZip） |
| `COMPONENT_VERSION_EXISTS` | 同 version 已装 → **属预期**，升级要 bump version |
| `DEX_MISSING` | `entry.dex` 指向的文件不存在（包内路径与清单不一致） |
| `NATIVE_ABI_MISMATCH` | 组件 `native.abi` 与设备首选 ABI 不同 → 下对应 ABI 的包 |
| `NATIVE_LIBS_DIR_MISSING` | 声明了 native 但 `lib/<abi>/` 不存在 |
| `NATIVE_HOST_LOAD_FAILED` | `native.load=host` 时宿主 `System.load` 抛了（原因在错误文本里） |
| `DEX_LOADER_FAILED` | DexClassLoader 构造失败（optDir 不可写 / dex 损坏） |
| `ENTRY_CLASS_NOT_FOUND` | dex 里没有 `entry.class` 这个类 |
| `ENTRY_METHOD_NOT_FOUND` / `ENTRY_METHOD_NOT_STATIC` / `ENTRY_METHOD_HAS_PARAMETERS` / `ENTRY_METHOD_BAD_RETURN` | 入口方法不符合约定（`HAS_PARAMETERS` 会点出实际参数个数，例如把 4 参 `loadDefault` 当探活用） |
| `ENTRY_INVOCATION_FAILED` | 方法内部抛异常（native 加载失败也走这里，cause 里是 `UnsatisfiedLinkError`） |
| `ENTRY_NULL_RETURN` | 入口返回 null |

## 6. 对 w10 五个问题 + 三条差异的回答

| # | 问题 | 结论 | 证据 | 状态 |
|---|---|---|---|---|
| 1a | librarySearchPath 传组件 lib，`System.loadLibrary` 能否命中 | **设计上可行**：`DexClassLoader` 第 3 参数就是 `nativeLibraryDirectories`，组件类 `loadLibrary` 走自己 loader 的 `findLibrary` | 代码 `FileComponentLoader.java:261-266`；仓库同类用法 `AndroidClassLoader.java:88,181` + 注释 `:186-190`（「作为 DexClassLoader 的 librarySearchPath，脚本 jar 里的 System.load 才能找到依赖」） | **真机未验**（夹具已备，跑 `deploy-probe.js` 即得） |
| 1b | 不传 librarySearchPath 是否必然失败（对照） | **期望必然 `UnsatisfiedLinkError`**；PoC 内置 `probeDirControl` 一条命令出对照 | `FileComponentLoader.java:189-191, 428-437`；JVM 侧同类失败已实测（无库时 `no poc in java.library.path`，见离线断言 §6） | **真机未验**（对照代码就位） |
| 1c | optDir 用 `getCodeCacheDir()` 是否可写/可加载 | **大概率可写**：仓库已有生产用法（`ProjectCodeCache.java:87-100`，且 mkdirs 失败会退化 `getCacheDir()`；**注意它第 3 个参数 `librarySearchPath` 传 null** —— 那条链不需要组件 lib 目录，与我们的需求不同，别把它的成功当成 1a 的证据）；targetSdk=28 不受 Android 14「可写 dex」限制 | `ProjectCodeCache.java:87-100`；`project-versions.json`（`mini=21, target=28, compile=35`）；PoC 同款退化 `FileComponentLoader.java:252-264` + **新增可写性取证** `:342-356`（`optDexDirWritable`/`optDexDirWriteError`） | **真机未验**（w10 要的真机钉：跑一次 `deploy-probe.js` 就有 `optDexDirWritable` 与异常原文） |
| 2a | 私有目录里的 .so 直接 `System.load(绝对路径)` 能否成功 | **可以**（私有目录不需要世界可读，同 uid 即可） | 仓库既有同类落地：`PluginNativeLoader.java:124`（OCR 插件库先复制到 `files/plugins/<pkg>/<v>/lib` 再绝对路径 load，已有真机使用记录） | **本形态未真机验**（引擎/插件形态已用过） |
| 2b | 重复 load 同一路径的行为（no-op 还是抛） | **不确定，PoC 直接测**：`duplicateLoad` 记 `ok(no-throw)` 还是 `threw=<异常>` | `FileComponentLoader.java:358-370`；loader 自身用 `LOADED_LIBS` 去重（同 `PluginNativeLoader.LOADED` 思路） | **未验**（一次运行即得） |
| 2c | 已装载 .so 能否在 `/proc/self/maps` 看到绝对路径 | **能**（Linux 映射表按文件路径列出）；PoC 已实现计数 + 脚本侧逐行打印 | `FileComponentLoader.java:372-398`（`mapsHits`）、`deploy-probe.js` 的 `mapsLines()` | **未验**（代码就位） |
| 3 | 先在 A 目录 load v1，再从 B 目录 load 同名库，拿到哪个 | **用 v1/v2 两个包实测**：`nativePing` 返回值里 `v=1`/`v=2` 就是答案；maps 里两个路径同时在 ⇒ 两份都映射进进程 | `build.py` 出 v1/v2 两个包（同名 `libpoc.so`）；`ComponentEntry.nativePing()` 返回 `native-ok|v=<n>|via=<加载方式>` | **未验**（夹具已备） |
| 4 | assets 走普通文件目录（不用 `AssetManager.addAssetPath`） | **已按纯文件目录实现**：`assets/**` 解到版本目录，`Result.assetsDir/assetsFiles` 报出；**PoC 未使用 `addAssetPath`** | `FileComponentLoader.java:205-212`；夹具 `assets/probe.txt` 已随包落地（离线断言） | 纯文件路线已离线证实；`addAssetPath` 路线**未验**（也不建议：隐藏 API，且我们不需要） |
| 5 | 失败语义：是否都带「点名的绝对路径 + 原因」 | **是**：全部是带 code 的点名异常；`Result.errors` 逐条带绝对路径；不返回 null、不静默 | `FileComponentLoader.java:231-300, 416-418`（`context()` 统一追加目录与 dex 绝对路径）；`ComponentEntryProbe.java:61-125` | 离线已验；真机文案待复验 |

### w10 提的三条差异（本 PoC 的答复：**三条全部按你文档口径收尾**）

1. **目录/标记以 PoC 为准** —— 已一致：`files/components/<id>/<version>/` + `<id>/active` + `<version>/READY`
   （`version|abi|files|source`）+ odex 落 `codeCacheDir/components/<id>/<version>`。
2. **`entry.method` 并存** —— **已实现**（不是"不改实现"）：`ComponentManifest` 解析并校验它
   （`ComponentManifest.java:137, 252-266`），`Result` 回显 `entryMethod` 与 `entryMethodInvoked=false`
   （`FileComponentLoader.java:458, 519-520`）；夹具 `component.json` 已写 `"method": "loadDefault"`，
   夹具类里也保留 `loadDefault(Object,Object,Object,Object)` 形状（`VerifyJvm` 已断言）。
   **注意**：PoC 的 loader **不反射 `loadDefault`**（生产由 w10 文档 §3.5 的 `ComponentRuntime` 负责）；
   另加了诊断：把 4 参 `loadDefault` 当无参探活调会报 `ENTRY_METHOD_HAS_PARAMETERS` 并点出参数个数。
3. **`native.load=host` 保留为生产兜底值** —— 已按此口径改注释（`ComponentManifest.java` 的常量 javadoc），
   实现本来就有（`loadHostAbsolute`，`FileComponentLoader.java:318-340`），默认仍 `component`。

## 7. 未验证边界（照实写）

1. **真机一项都没跑**：DexClassLoader 行为、`System.load` 成功与否、librarySearchPath 命中、
   optDir 可写性、`/proc/self/maps`、重复 load、v1→v2 同名库谁生效——只有代码 + 期望值，
   **不得对外声称已验证**。
2. **本仓库当前包不含 `components` 包**（按红线不 build）：真机验证前置 = Lead 出包；
   打包版还要求重建 `template.apk`，否则打包版没有这个类。
3. **v7a / x86 未覆盖**：夹具只出了 `arm64-v8a`；其它 ABI 要重编（`native.abi` 会点名不匹配）。
4. **`entry.method` 的本 PoC 不调用**：只解析/回显；生产装配由 w10 文档的 `ComponentRuntime` 实现（未落地）。
5. **`System.loadLibrary` 与 `DT_NEEDED` 缺失依赖时的报错文本**未实测（夹具故意无外部依赖）。
6. **assets 的 `AssetManager` 语义**（资源 id、`R.` 常量、`getAssets()`）文件形态下**完全不支持** ——
   产品层约束，不是 PoC 缺陷；建议 assets 只放数据文件。
7. **签名/完整性未实现**：没有 zip sha256 校验、没有发布方签名校验（本 PoC 只保证「先验清单再落盘」+ zip-slip）。
8. **升级回收策略未实现**：换 `active` 即可切版本，但已加载的 .so 不会卸载；「进程启动时清理非 active 版本目录」
   还没写（方案里建议补）。
9. `deploy-probe.js` 依赖 `context`/`activity` 全局（`ScriptEngineService.java:193` 注入）；MCP
   `run_script` 等其它入口是否同样注入，**未核**。

## 8. 与方案/打包口径的接口

- 契约与 w10 文档 §2.5/§3.5 逐条对齐（差异三条见 §6 末尾）；`ComponentRuntime`、`ComponentContext`、
  逐文件 sha256、跨进程 `FileLock` 属**生产新增**（PoC 不覆盖，不阻塞）。
- 现有「可选组件」（`noBackupFilesDir/apk-components`，`AndroidToolkitRuntime.kt:80`）已证明
  「下载 → 解压 → 跑」在 App 里可用；本 PoC 的差别是**在宿主进程内加载 dex + .so**（不需要子进程），
  代价是 .so 不能卸载。
- 与 APK 组件（`PluginNativeLoader` / 插件链路）**并存**：文件形态先作新分支，真机结论出来再谈迁移；
  **本任务不迁移任何现有组件**。
