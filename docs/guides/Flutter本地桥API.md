# Flutter ↔ 原生本地桥 API 契约

> 适用：`apps/app/src/flutterpoc`（`GlassFlutterActivity` + `PocBridge` 家族）与 `flutter-ui/lib`。
> 本文件是**成文契约**：方法名、通道、事件名必须与源码一致并由 `tools/flutter-bridge-contract.mjs` 校验（0 缺口）。
> **校验范围提醒**：脚本目前只比对方法名/通道/事件名（及 Dart 直接调用可达性），**不校验 args、返回字段、事件载荷或错误码**；这些列由人工维护，改桥时要同步人工 review。方法表根据源码整理：`apps/app/src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/{PocBridge,PocRuntime,PocWorkspace,PocIntegration,PocPackaging,PocServices,PocAppInfo}.java`。

## 一、三条通道

| 通道 | 类型 | 方向 | 载荷 | 证据 |
|---|---|---|---|---|
| `autojs.local.bridge` | `BasicMessageChannel<String>`（`StringCodec`） | 双向（请求/应答 + 原生→Dart 事件推送） | 请求 `{"method":"…","args":{…}}`；应答 `{"ok":true,"data":…}` 或 `{"ok":false,"error":"…"}`；推送 `{"event":"…",…}` | Dart `flutter-ui/lib/bridge.dart:8-11`；原生 `GlassFlutterActivity.java:145`（`PocBridge.CHANNEL`）、`PocBridge.java:57` |
| `autojs.local.logs` | `EventChannel` | 原生→Dart 单向流 | 脚本/宿主日志行（`Stream<dynamic>`） | Dart `flutter-ui/lib/bridge.dart:15-17` |
| `com.jdkshen.aijspro/back` | `MethodChannel` | Dart→原生单向 | 目前只有 `finish`（`GlassFlutterActivity.java:156`、`:35`） | 原生 `GlassFlutterActivity.java:35/156` |

## 二、信封与 Dart 侧语义（`LocalBridge.call`）

```dart
final data = await LocalBridge.call('方法名', {'参数': 值});   // 返回应答里的 data
```

- 应答 `ok != true` 时 **Dart 抛 `StateError(error)`**（把原生错误文本当异常消息）；`reply == null` 抛 `StateError('Android 功能接口尚未连接')`。证据：`bridge.dart:53-57`。
- 默认超时为 20 秒。`import*`、`shizukuEnableAccessibility`、`toolkitCall`、`share`、`shareFile`、`componentsFileInstall`、`componentsFileDeactivate` 以及两个 Android 客体控制方法使用 5 分钟。系统选择器的等待规则以 `flutter-ui/lib/bridge.dart` 的 `LocalBridge` 实现为准，`androidVmDocument` 不设 Flutter 超时。
- 原生侧未知方法 → `UnsupportedOperationException('POC 尚未实现集成桥方法：<method>')`，经 `PocBridge` 转成 `{ok:false,error:…}`。
- `args` 缺省为空对象；参数一律**按名取值**（`getString/getBoolean/getInt/…`），不传就是各自默认（多数是 `null`/`false`/`0`）。

### Android 客体与异步文件选择

`androidGuestVmControl` 使用内置的控制接口和按需下载的运行组件 ZIP。宿主通过 `com.jdkshen.aijspro.lite.internal` 访问非导出的内容提供者，验证包名、UID 与主应用一致。客体共享宿主内核与应用权限，请仅使用可信镜像和应用。旧独立组件的数据留在原处，不自动迁移。`legacyCount` 仅统计宿主保留的旧数据盘。

`runtimeIncluded=false` 表示应用不再携带原生库。`runtimeAvailable=true` 表示本机能使用内置控制接口，`runtimeInstalled=true` 表示所需运行库已通过校验。`runtimeVersion` 与 `runtimeLatestVersion` 为宿主支持的运行组件版本 5，系统不兼容或提供者缺失时 `runtimeVersion=0` 并返回 `state=NO_RUNTIME`。未下载运行组件也能导入系统镜像、创建及切换实例，启动须同时满足 `runtimeInstalled=true`、`imageInstalled=true` 和 `instanceId` 非空。

1. 确认手机为 Android 10 或更高版本的 64 位 ARM 系统。在实例停机时执行 `install_runtime`，从已配置的局域网源下载 `android-lite/AIjsPro-AndroidLite-5.zip`，不接收自定义 URL，不启动 APK 安装器。宿主依据随包清单 `licenses/android-lite/embedded.json` 校验 ZIP 大小和 SHA-256，再通过只读文件描述符交给提供者逐库校验。已安装时返回 `alreadyInstalled=true` 与 `downloadStarted=false`。缺系统镜像时调用 `download_rom` 或 `importAndroidGuestImage` 选择匹配的 Android 13 ARM64 `.vrom` 包。
2. 下载和导入异步执行。`IMPORTING` 时读 `archiveNote/archiveDone/archiveTotal`。下载类型 `archiveKind` 为 `runtime` 或 `rom`，结束后核对相应的 `runtimeInstalled` 或 `imageInstalled` 及 `lastError`。首次导入系统镜像会创建实例。后续 `create` 复用镜像并创建独立的应用和数据目录。`select/rename/remove` 传 `id`，`create/rename` 还需传 `name`（1 至 40 个字符）。管理实例前先停机，只能删除非当前实例。
3. `start` 可传 `instanceId`、`memoryMiB`（2048、3072、4096，默认 4096）和 `resolution`（默认 `720x1280`，另支持 `800x600`、`1024x768`、`1280x720`、`phone`）。`phone` 在启动时读取手机主屏实际像素，`phoneResolution` 可预查。系统调度 CPU，旧参数 `virtualCpus` 会被拒绝。
4. `screen/tap/swipe/key/stop/pause/resume/float` 可同时传 `instanceId` 和 `sessionId`，防止把操作发给切换后的会话。`pause/resume` 必须传 `instanceId`，暂停只保留当前进程的内存。每次暂停或继续后重新读取会话标识。`screenAvailable` 只能证明已可读取画面，`bootCompleted` 与 `bootFinished` 表示系统启动完成，还需核对桌面能否交互。

5. 当 `status.preview=true` 时，内置预览可调用 `screen` 并传 `preview=true`、当前 `instanceId/sessionId` 与 64 位整数 `sinceSeq`。首次请求或丢弃缓存时传 -1，后续传这一会话中已成功显示的 `frameSeq`。返回 `unchanged=true` 且序号相同时沿用当前画面，无 PNG。变更时返回 `unchanged=false`、`frameSeq` 和原尺寸 Base64 `png`。切换实例、恢复投屏和读帧失败后须重置序号。`frameSeq` 必须是非负整数。VMOS+ 和未指定预览的调用维持原字符串。MCP 截图保持原图。
6. `start.graphics` 支持 `auto`、`software`、`gfxstream`。默认 `auto`，GPU 探测通过后优先硬件渲染。查看 `status.guestGraphics` 核对实际渲染方式，`gpu.fallbackReason` 与 GPU 检测详情在运行参数中查看。`networkReady` 和 `storageReady` 缺失时表示未确认。

`androidVmDocument` 经系统文件选择器完成安装或互传。传 后端 `backend`（`internal` 或 `vmos`）及操作 `action`（`install`、`push` 或 `pull`）。安装选择单个可信 APK，传入选择手机文件，保存到手机时另传客体 `name` 并选择目标位置。取消选取返回空值。确认 `installed` 或 `bytes` 后再提示用户。安装成功不代表已验证启动。两个控制方法超时为 5 分钟，系统选择器等待用户操作。

- `internal` 要求 `RUNNING` 且 `bootCompleted=true`。打开选择器前保留当前 `instanceId/sessionId`，提交时必传，切换或重启后拒绝。使用只读文件描述符，单文件上限 512 MiB，目录固定为 `/sdcard/Download/AIjsPro`，不传 `directory`。同名文件不覆盖。用 `androidGuestVmControl` 的 `files` 动作加两个标识分页读取，`offset` 默认 0，`limit` 默认 80，最大 200。返回 `entries`、`total` 和 `nextOffset`。
- `vmos` 只连接手机上已启用调试并经用户授权的 VMOS+ 实例，传输使用相对客体 Download 的 `directory`。

## 三、方法总表

args / 返回列为人工整理；**核对脚本当前只校验方法名/通道/事件名，不校验 args/返回**。`—` 表示该方法的参数或返回未在整理窗口内标注（多为无参或返回非 JSON 对象），**以「实现位置」列的源码为准**。

### 桥内联（bootstrap / 目录 / 主题 / 编辑器等）（35）

| 方法 | args | 返回 `data`（键） | 实现位置 |
|---|---|---|---|
| `bootstrap` | — | `scripts`, `samples`, `storagePermission`, `dark`, `themeMode`, `frontend`, `runtime` | `PocBridge.java` |
| `appearance` | — | `themeMode` 为已保存的模式，`dark` 为当前生效的深色状态 | `PocBridge.java` |
| `scriptsRoot` | 无参读取，`path` 保存，可传 `expectedRoot` 防止覆盖其他更改。单独传 `browse` 浏览目录（空字符串从内部存储开始），可选 `showHidden` 和显式新建的 `newFolder` 名称 | `path`, `saved`。浏览时不改脚本目录，额外返回 `base`, `storage`, `writable`, `folders`, `truncated` | `PocBridge.java` → `ScriptDirectory` |
| `list` | `owner`, `path`, `query`, `showHidden`, `regex`, `recursive`, `directory`, `name` | `name`, `path`, `relativePath`, `directory`, `project`, `size`, `modified` | `PocBridge.java:209` |
| `theme` | `themeMode` 接受数字 `0`（跟随系统）、`1`（浅色）、`2`（深色）。省略时兼容 `dark` 布尔值。 | 保存成功返回 `true`。非法 `themeMode` 返回桥错误。 | `PocBridge.java` → `AppThemeRepository` |
| `localCatalog` | — | — | `PocBridge.java:214` |
| `liveLogs` | `since`, `maxLines`, `window`, `token`, `generation`, `textOnly` | `seq`, `token`, `name`, `level`, `levelName`, `time`, `line`, `content`, `entries`, `count`, `version`, `generation`, `headVersion`, `more` | `PocBridge.java:236` |
| `logAppearance` | — | `dark`, `light` | `PocBridge.java:238` |
| `clearLiveLogs` | — | `cleared`, `generation`, `version` | `PocBridge.java:247` |
| `shareLogText` | `text` | — | `PocBridge.java:249` |
| `openLog` | — | — | `PocBridge.java:272` |
| `engineSettings` | — | — | `PocBridge.java:277` |
| `openTerminal` | `path`, `backend=app/shizuku/adb` | — | `PocBridge.java` |
| `openEditor` | — | — | `PocBridge.java:288` |
| `exitApp` | — | — | `PocBridge.java:303` |
| `keepScreenOn` | `enabled` | — | `PocBridge.java:306` |
| `openUrl` | `url` | — | `PocBridge.java:315` |
| `deviceState` | — | `accessibilityEnabled`, `accessibilityUserEnabled`, `accessibilityNeedsAttention`, `floatingWindowShowing`, `floatingUserEnabled`, `overlayGranted`, `shizukuAvailable`, `shizukuAuthorized`, `storageGranted` | `PocBridge.java:329` |
| `sampleLibrary` | — | — | `PocBridge.java:333` |
| `toolkitCall` | `arguments`, `name`, `ok` | — | `PocBridge.java:337` |
| `mcpWorkspaceReview` | `action` 取 `list`、`diff`、`apply`、`cancel`、`discard` 或 `rollback`。除列表外传 `workspaceId`，修改和续页传审阅时的 `expectedStagedRevision`，续页附 `cursor`。 | 列表返回 `items[]`，修改返回工作区状态。差异返回 `workspaceId`、`stagedRevision`、`files[]`、`truncated` 和可选的 `nextCursor`。 | `PocBridge.java` → `McpWorkspaceReview.call` |
| `mcpSkillLibrary` | `action` 取 `list`、`read`、`save` 或 `delete`。读取传 `name` 和 `source`（`builtin` 或 `personal`）。新建传 `name` 和 `text`，更新或删除个人技能须传 `expectedSha256`。 | 列表返回 `items[]`（名称、来源、说明、适用引擎和摘要）。读取返回 `name`、`text`、`sha256`，写入成功返回 `ok:true`。 | `PocBridge.java` → `McpSkillLibrary.call` |
| `androidToolchainStatus` | — | `root`, `configuration`, `java`, `gradle`, `apkResources`, `verified`, `components`。`components` 按 `android-jdk`、`android-sdk`、`android-gradle` 返回安装版本、目录、有效工具位置及就绪状态。`ready` 表示找到候选工具，`missing` 列出缺项。 | `PocBridge.java` → `NativeApkCompiler.toolchainStatus` |
| `androidToolchainConfigure` | `jdkHome`, `sdkHome`, `gradleHome`, `gradleUserHome`（可选补丁，空值恢复自动查找） | 保存本机共用目录并返回 `androidToolchainStatus` 同一结构。 | `PocBridge.java` → `NativeApkCompiler.configureToolchain` |
| `androidGuestVmControl` | `action` 支持 `status/install_runtime/download_rom/create/select/rename/remove/start/stop/pause/resume/screen/tap/swipe/key/files/float/diagnose/guest_apps/guest_phone/phone_settings/phone_share`。`guest_apps` 与 `guest_phone` 仅作用于当前客体，须带实例和会话 ID。`phone_settings` 通过 `op=bluetooth/network/data` 打开手机设置页。`phone_share` 由系统选择器确认接收方，不代表传输成功。实例和启动参数见上文。点按用截图像素 `x/y`，滑动另传 `endX/endY`，按键用 `key`，小窗用布尔 `show`。 | `status` 含 `state/active/runtimeIncluded/runtimeAvailable/runtimeInstalled/runtimeVersion/runtimeLatestVersion/runtimeUpdateAvailable/preview/imageInstalled/legacyCount/instances/instanceId/sessionId/bootMessage/screenAvailable/displayWidth/displayHeight/bootCompleted/guestGraphics/gpu/networkReady/storageReady/canPause/lastError/floating/overlayAllowed`。默认截图返回 Base64 PNG，增量预览返回上述帧对象。诊断返回当前 `instanceId` 和只读启动日志 `log`。 | `PocBridge.java` → `AndroidGuestVm`、`GuestFloatWindow` |
| `androidVmDocument` | `backend` 取 `internal` 或 `vmos`。`action` 取 `install`、`push` 或 `pull`。内置客体须传 `instanceId/sessionId`，目录固定为 `Download/AIjsPro`。VMOS+ 可传相对 Download 的 `directory`。取回文件须传 `name`。 | 系统选择器取消时返回空值。安装核对 `installed`，内置客体另返回 `packageName`、`launchVerified=false`。传输核对 `bytes`。 | `PocIntegration.startAsync` → `GuestDocument` → `LiteGuestFiles` 或 `GuestTransfer` |
| `androidVmosControl` | `action` 为 `status/connect/disconnect/screen/tap/swipe/key/files/float/diagnose/cast_settings/display_settings`。连接指定本机 VMOS+ Android 15 客体的 `port`（1–65535），点按用 `x/y`，按键用 `key`。 | 状态含 `state/active/screenAvailable/port/model/release`，截图为 Base64 PNG。滑动另传 `endX/endY`，按键含 `enter`。需要客体调试授权。`diagnose` 只读检测客体 Shell UID 和 su 可见性，`cast_settings/display_settings` 请求打开客体投屏或显示设置。`files` 加相对 `directory` 列出 Download 子目录，`float` 加布尔 `show` 开关小窗，`status` 可读 `floating/overlayAllowed`。 | `PocBridge.java` → `VmosGuestVm`、`GuestFloatWindow` |
| `accessibilitySettings` | — | — | `PocBridge.java:379` |
| `overlaySettings` | — | — | `PocBridge.java:382` |
| `storagePermission` | — | — | `PocBridge.java:393` |
| `computerPluginState` | — | — | `PocBridge.java:412` |
| `runtimePreferences` | `key`, `value`, `consoleMaxLogCount`, `logMaxFileSize`, `logMaxBackups`, `consoleInitialReadFileSize` | `path`, `consoleMaxLogCount`, `logMaxFileSize`, `logMaxBackups`, `consoleInitialReadFileSize`, `stableMode`, `key_script_dir_path`, `key_npm_registry` | `PocBridge.java`。`key_npm_registry` 接受域名或 HTTP(S) 地址，保存后返回标准化地址。空字符串恢复 npm 的默认配置。Node.js 脚本下一次启动内置 npm 时读取。 |
| `drawerPreferences` | `value`, `drawer.developer`, `remoteDebug`, `keepScreenOn`, `devPluginTipDismissed` | `remoteDebug`, `keepScreenOn`, `devPluginTipDismissed` | `PocBridge.java:421` |
| `browserPreferences` | `profile`, `value`, `browser.` | — | `PocBridge.java:423` |
| `importRecords` | — | — | `PocBridge.java:425` |

### 运行 / 任务 / 日志（8）

| 方法 | args | 返回 `data`（键） | 实现位置 |
|---|---|---|---|
| `runProject` | `path` | — | `PocRuntime.java:172` |
| `floatRun` | `path` | — | `PocRuntime.java:175` |
| `tasks` | — | `token`, `kind`, `name`, `path`, `engine`, `detail`, `nextTime`, `running`, `scheduled` | `PocRuntime.java:177` |
| `stopAllScripts` | — | — | `PocRuntime.java:183` |
| `stopTasks` | `tokens` | — | `PocRuntime.java:179` |
| `cancelTask` | `token` | — | `PocRuntime.java:181` |
| `timedTask` | `path` | — | `PocRuntime.java:188` |
| `logs` | — | `content`, `truncated`, `length`, `start`, `end`, `name`, `path`, `modified` | `PocRuntime.java:186` |

### 文件、工作区与回收站（18）

| 方法 | args | 返回 `data`（键） | 实现位置 |
|---|---|---|---|
| `createFile` | — | — | `PocWorkspace.java:154` |
| `createFolder` | — | — | `PocWorkspace.java:156` |
| `createProject` | — | — | `PocWorkspace.java:158` |
| `rename` | — | — | `PocWorkspace.java:160` |
| `delete` | — | — | `PocWorkspace.java:162` |
| `deletePaths` | — | — | `PocWorkspace.java:164` |
| `fileClipboard` | — | — | `PocWorkspace.java:166` |
| `pastePaths` | — | — | `PocWorkspace.java:168` |
| `trashList` | — | — | `PocWorkspace.java:170` |
| `restoreTrash` | — | — | `PocWorkspace.java:172` |
| `workspaceContext` | `path` | — | `PocWorkspace.java:174` |
| `share` | — | — | `PocWorkspace.java:176` |
| `shareFile` | — | — | `PocWorkspace.java:177` |
| `openWith` | — | — | `PocWorkspace.java:179` |
| `previewImage` | `{path}` | `true`，打开内置图片预览 | `PocWorkspace` 校验脚本或示例目录内的本地文件，支持 PNG、JPG、JPEG、WebP、GIF、BMP |
| `previewMarkdown` | `{path}` | `true`，打开 Markdown 预览 | `PocWorkspace` 校验脚本或示例目录内的 `.md`、`.markdown` 文件，预览页可用目录跳转章节并进入编程器 |
| `previewFilePage` | `path`, `offset`, `hex`, `version?` | `size`, `version`, `bytes`（Base64） | `PocWorkspace` 后台只读窗口，文本包含边界字节，见[分页预览与网页打包](分页预览与网页打包.md) |
| `aceOpenFile` | — | — | `PocWorkspace.java:181` |

### MCP / 插件 / 示例 / 快捷方式（43）

| 方法 | args | 返回 `data`（键） | 实现位置 |
|---|---|---|---|
| `run` | — | `path` | `PocIntegration.java:1038` |
| `mcpState` | — | `deviceModel`, `deviceShortCode`, `deviceId`, `toolCount`, `requestCount`, `lastRequestAt`, `recentEvents`, `engineDiagnostics`, `schemaVersion`, `unavailable`, `bindHost`, `running`, `enabled`, `liveRunning`, `state`, `stale`, `updatedAt` | `PocIntegration.java` |
| `mcpSet` | `enabled`, `lanEnabled`, `port` | — | `PocIntegration.java:93` |
| `pluginStates` | — | `disabled` | `PocIntegration.java:95` |
| `pluginSetEnabled` | `packageName`, `enabled` | `enabled` | `PocIntegration.java:97` |
| `pluginIcon` | `packageName` | — | `PocIntegration.java:100` |
| `pluginCatalog` | — | `url`, `source`, `plugins[]`（每条含 `id`/`displayName`/`package`/`version`/`versionCode`/`sizeBytes`/`sha256`/`requiresRestart`/`abis`/`notes`/`state`/`detail`/`actionable`/`iconPath`/`iconBase64`） | `PocIntegration.java:131`（处理 `PluginBridge.java:72`） |
| `pluginInstall` | `id` | `state`（`running`）, `receivedBytes`, `totalBytes`, `id` | `PocIntegration.java:132`（处理 `PluginBridge.java:74`） |
| `pluginInstallStatus` | `id` | `state`（`running`/`success`/`failed`）, `receivedBytes`, `totalBytes`, `reasonCode`（`source`/`manifest`/`network`/`checksum`/`permission`/`missing`）, `requiresRestart`, `path`, `message`, `action`（`openInstallPermissionSettings`）, `actionLabel` | `PocIntegration.java:133`（处理 `PluginBridge.java:76`） |
| `pluginUninstall` | `id` | — | `PocIntegration.java:134`（处理 `PluginBridge.java:78`） |
| `openInstallPermissionSettings` | — | `opened`, `canInstall` | `PocIntegration.java:135`（处理 `PluginBridge.java:80`） |
| `createLauncherShortcut` | `label`（可选） | `supported`, `requested`, `mode`（`pin`/`broadcast`）, `reason`（不支持/旧接口时） | `PocIntegration.java:136`（处理 `PluginBridge.java:82`） |
| `shortcut` | `path` | — | `PocIntegration.java:106` |
| `resetSample` | `path` | `path` | `PocIntegration.java:108` |
| `copyExampleTree` | `path` | `path` | `PocIntegration.java:110` |
| `sampleAction` | `action`, `path` | `path` | `PocIntegration.java:112` |
| `openBuildPage` | `path` | — | `PocIntegration.java:102` |
| `apkBreakdown` | `path` | `apkBytes`, `entries`, `uncompressedBytes`, `buckets[]`（每条 `key`/`uncompressedBytes`/`uncompressedMiB`/`entries`） | `PocIntegration.java:116`（见 `ApkBreakdownBridge.java`） |
| `componentsList` | `path`（可选：project.json 所在目录；不给 = 默认口径只读） | `projectPath`, `projectName`, `hasProject`, `writable`, `readOnlyReason`, `revision`, `hostApk`, `hostApkBytes`, `measuredAt`, `sizeNote`, `items[]`（每条含 `id`/`name`/`desc`/`pathPattern`/`sizeBytes`/`sizeMiB`/`compressedBytes`/`entries`/`installed`/`trimmed`/`stateSource`/`readOnly`/`removable`/`presentOnDevice`/`toggleKey`/`toggleValue`/`trimValue`/`restoreValue`/`note`） | `PocIntegration.java:119`（处理 `ComponentsBridge.java`，task-145） |
| `componentsTrim` | `path`, `id`（`ocr`/`opencv`/`nodejs`）, `enabled`, `revision`（可选 CAS） | 与 `componentsList` **同一形状**（写回后重新读出来的最新状态）+ `action`（`id`/`enabled`/`toggleKey`/`previousRevision`） | `PocIntegration.java:120`（处理 `ComponentsBridge.java`，task-145） |
| `projectLoad` | — | — | `PocIntegration.java:115` |
| `projectSave` | — | — | `PocIntegration.java:116` |
| `projectBuild` | `path`, `revision?`, `compileSource?`, `releaseStage?`, `web?` | 构建任务，含 `id`, `status` | 默认试包。网页模式使用独立 Android Java 工程 |
| `projectBuildStatus` | `path`, `id?` | 当前项目构建任务 | 不传 ID 时读取运行中或最近未归档的任务 |
| `projectBuildList` | `path` | 项目构建记录数组 | 仅列出仍有文件的成功构建，含归档记录 |
| `projectBuildUpdate` | `path`, `id`, `action`, `expectedSha256`, `expectedStage`, `expectedArchived` | 更新后的项目构建任务 | `trial` / `final` / `archive` / `restore`，详见[分页预览与网页打包](分页预览与网页打包.md) |
| `projectSigningList` | — | — | `PocIntegration.java:119` |
| `projectSigningAliases` | — | — | `PocIntegration.java:120` |
| `projectSigningCreate` | — | — | `PocIntegration.java:121` |
| `prepareSingleFile` | — | — | `PocIntegration.java:122` |
| `projectBuildInstall` | `id` | `installationId`, `status`, `pending`, `hint?` | 复核构建的文件哈希后提交系统安装，回调状态以 `projectBuildStatus.installation` 为准 |
| `projectBuildCancelInstall` | `path`, `id`, `installationId` | 安装状态记录 | 仅接受同项目、同构建路径和文件哈希的请求 |
| `projectBuildShare` | — | — | `PocIntegration.java:124` |
| `nativePackagingRequest` | — | — | `PocIntegration.java:125` |
| `pendingAction` | — | — | `PocIntegration.java:104` |
| `importWorkspace` | `path` | — | `PocIntegration.java:143` |
| `importPlugin` | — | — | `PocIntegration.java:147` |
| `importResource` | — | — | `PocIntegration.java:150` |
| `importCatalogResource` | — | — | `PocIntegration.java:153` |
| `importProjectIcon` | `path` | — | `PocIntegration.java:156` |
| `importProjectSigning` | — | — | `PocIntegration.java:164` |
| `installPlugin` | — | — | `PocIntegration.java:173` |
| `computerPluginSet` | — | — | `PocIntegration.java:176` |

### 组件管理：文件形态组件（列表 / 安装 / 停用）（task-153）

> 与上面第 96-139 行那组 `componentsList`/`componentsTrim` **不是同一件东西**：那组处理的是**宿主 APK 安装包里的条目桶**（`lib/**`、`assets/template.apk` 之类，开关写 `project.json`）；本组处理的是 **`files/components/<id>/<version>/` 真实目录**（布局与判据见 `ComponentStore`/`ComponentRegistry`）。**不提供**下载器与文件选择器：安装源是调用方给的绝对路径（白名单 = 外部存储根 / 脚本目录 / App 私有目录）。

| 方法 | args | 返回 `data`（键） | 实现位置 |
|---|---|---|---|
| `componentsFileList` | —（无参；本批**不读** `path`） | `root`, `deviceAbi`, `exists`, `measuredAt`, `items[]`（**主键**）、`components[]`（同一数组的别名）、`problems[]`（坏条目点名）、`ignored[]`、`installedIds[]`、`note`；`items[]` 每条：`id`/`name`/`version`/`versionCode`/`installed`/`active`/`dir`/`versionDir`/`sizeBytes`/`totalBytes`/`files`/`abi`/`versions`/`versionNames[]`/`newestVersion`/`pendingUpgrade`/`readyRaw`/`lastError`/`note`/`template`（仅 `apkbuilder` 非 null：`present`/`usable`/`bytes`/`file`/`declaredPresent`/`sha256`/`reason`） | `PocBridge.java:448`（直调 `ComponentsBridge.java:387`，task-153） |
| `componentsFileInstall` | `zipPath`（**必填**，绝对路径）, `id`（空 = 不校验组件包内的 id）, `replace`（默认 `false`） | 成功：`data.ok=true` + `id`/`name`/`version`/`versionCode`/`abi`/`files`/`shaVerified`/`replaced`/`elapsedMs`/`warnings[]`/`dir`/`list`（= `componentsFileList` 形状）；失败：`data.ok=false` + `code`/`error`/`hint`/`list`（**不抛异常**，见下） | `PocBridge.java:449`（直调 `ComponentsBridge.java:557`，task-153） |
| `componentsFileDeactivate` | `id`（**必填**） | 成功：`data.ok=true` + `id`/`removed`/`note`/`list`；失败：`data.ok=false` + `code`/`error`/`hint`/`list` | `PocBridge.java:450`（直调 `ComponentsBridge.java:618`，task-153） |
| `componentsAutoStatus` | `id`（可选）、`retry`（可选，**唯一有副作用的参数**） | 成功：`data.ok=true` + `id`/`state`(`idle\|downloading\|installing\|ready\|failed`)/`stage`/`version`/`installed`/`progressBytes`/`totalBytes`/`percent`/`shaVerified`/`failures`/`retriable`/`code`/`error`/`hint`/`retryInMs`/`partial`/`catalogUrl`；**只读，默认零副作用**（`retry=true` 才触发一次后台重试）。**不轮询**：刷新时机=进页面/AppBar/下拉/动作后。 |

> **判据与别的方法不同（前端照这个来）**：`componentsFileInstall`/`componentsFileDeactivate` 的**动作失败不抛异常**，而是把 `{ok:false, code, error, hint, list}` 放进 `data` —— 外层信封仍是 `{"ok":true,"data":{…}}`，含义是「桥把这次请求处理完了」，**不代表动作成功**。理由（历史教训，dev-1463）：桥一抛异常，Dart 侧的 `catch` 很容易把原因吞掉/变形，真机表现就是「点了没反应」。⇒ Dart 侧必须判 `data['ok'] != true`，再用 `hint`+`error` 提示并刷新 `list`。
>
> **`template.present=false` 不一定是故障（前端别直接写「缺失」）**：`component.json` 的 `template.present=false` 表示「这版组件只声明模板指纹、模板由宿主其它通道提供」——**属预期**；要判「残缺」必须看 `declaredPresent`（true = 清单自称随包、但文件不在 ⇒ 建议重装）。两者的完整区分在 `reason` 原文里（`ComponentApkTemplate.unusableReason` 的两种文案），桥只负责把 `present`/`declaredPresent`/`usable`/`reason` 原样交出去，不替前端下结论。
>
> **超时**：安装要解压 + 逐文件算 SHA-256（秒级；带 ~78 MB 模板的 `apkbuilder` 组件可能更长），而 `LocalBridge.call` 默认 20s ⇒ 两个写方法属「慢调用」，**已进** `bridge.dart` 的 `slow` 名单（`flutter-ui/lib/bridge.dart:139-140` 的 `componentsFileInstall` / `componentsFileDeactivate`，超时 5 分钟）。**改这条名单时请把这两个一起带上**，否则大组件首装会被 Dart 侧 20s 掐断（原生其实还在装，用户看到的是假失败）。
>
> **安装源白名单**：外部存储根（`/sdcard` 规范化后 = `/storage/emulated/0`）、脚本目录根、本 App 的 `filesDir`/`cacheDir`/`getExternalFilesDir`。越界 → `code=INSTALL_BAD_PATH` 点名拒绝（不静默）。
>
> **MCP 反射路径未登记**：这三个方法只在 `PocBridge` 登记（读线程名单 + switch，两处都改了），**没有**进 `PocIntegration.execute` 的分发口 ⇒ MCP 侧调不到（Flutter 侧不受影响）。要让 MCP 也能装组件时，在 `PocIntegration` 加一行 `case` 即可。

### 系统服务（Shizuku / 无障碍 / 悬浮菜单）（8）

| 方法 | args | 返回 `data`（键） | 实现位置 |
|---|---|---|---|
| `shizukuState` | — | `running`, `authorized`, `supported`, `installed`, `busy`, `phase`, `hint` | `PocServices.java:77` |
| `shizukuOpen` | — | — | `PocServices.java:79` |
| `privilegeControl` | `action=state/install/discover/pair/activate/stop/select`, `host`, `port`, `code`（仅本机配对）, `provider` | 内置 ADB 状态、组件版本、真实 UID、busy、脱敏操作结果；dev1629 增加真实 `deviceIp/localAddresses`、当前唯一 `pairPort/connectPort`、`discovery` 进度及本机 `services`；历史 `host/port` 单列 | `InternalAdbController.java`；后台 reader，配对和启动另起有界任务；MCP 使用不收配对码的独立工具 |
| `wirelessDebugSettings` | — | 打开开发者选项，由用户手动确认无线调试/配对 | `PocBridge.java` |
| `privilegePairingControl` | `action=start/stop/state` | 通知栏配对助手状态（通知开关、阶段、连接端口；不含配对码） | `InternalAdbPairingService.java`；仅本机入口，手动通知回复后才配对及启动 |
| `privilegeNotificationSettings` | — | 打开配对通知的系统设置，用户手动确认 | `PocBridge.java` |
| `repairAccessibility` | — | `repaired`, `hint` | `PocServices.java:81` |
| `floatingWindow` | `enabled` | `granted`, `showing`, `userEnabled` | `PocServices.java:83` |

### 应用信息与偏好（7）

| 方法 | args | 返回 `data`（键） | 实现位置 |
|---|---|---|---|
| `checkUpdate` | — | — | `PocAppInfo.java:57` |
| `updateSource` | `url` | `url` | `PocAppInfo.java:59` |
| `openIssueReport` | — | — | `PocAppInfo.java:61` |
| `openAbout` | — | — | `PocAppInfo.java:63` |
| `openLicenses` | — | — | `PocAppInfo.java:64` |
| `editorSettings` | `textSize` | `textSize` | `PocAppInfo.java:70` |
| `aboutInfo` | — | `versionName`, `versionCode`, `author`, `gitCommit`, `gitAuthor`, `gitDate`, `gitSubject`, `flutterUi` | `PocAppInfo.java:67` |

> 总表列出 `PocBridge.java` 登记的 123 个方法，其中包括由系统选择器异步处理的 `androidVmDocument`。另有两个方法只从异步入口分发，分别为 `importAndroidGuestImage` 和 `shizukuEnableAccessibility`。共 125 个可调用方法。其他 9 个内部动作标签不接受 Dart 直接调用。使用 `node tools/flutter-bridge-contract.mjs --strict` 检查当前契约。

## 四、原生→Dart 事件（`autojs.local.bridge` 上的推送）

| 事件 | 载荷 | 状态 | 证据 |
|---|---|---|---|
| `nativePackagingReady` | `{event:"nativePackagingReady", …}` → Dart `LocalBridge.onNativePackagingReady()` | 已实现 | Dart `bridge.dart:25-26` |
| `pendingAction` | `{event:"pendingAction", …}` → Dart `LocalBridge.onPendingAction()`；原生 `pendingAction` 方法也可主动拉取（`PocIntegration.java:104`） | 已实现 | Dart `bridge.dart:27-28`；原生 `GlassFlutterActivity.java:50/176` |
| `taskChanged(reason, path, state)` | 任务列表变化 | **本批新增（W4 task-F2）** | `FlutterBridgeEvents.java:98-99` |
| `accessibilityState(connected, reason, state, …)` | 无障碍启用状态变化 | **本批新增（W4 task-F2）** | `FlutterBridgeEvents.java:102-104` |
| `debugConnectionState(state, detail)` | 调试连接（VSCode/PC）状态变化 | **本批新增（W4 task-F2）** | `FlutterBridgeEvents.java:108-109` |
| `prefsChanged(key)` | 偏好项被外部改动 | **本批新增（W4 task-F2）** | `FlutterBridgeEvents.java:113-114` |
| `processResumed()` | 进程回到前台 | **本批新增（W4 task-F2）** | `FlutterBridgeEvents.java:117-118` |

> 新增 5 个事件的**统一语义**（`FlutterBridgeEvents.java:9-17`）：**只在 Flutter 界面存活时发送**（`activity != null && !isFinishing() && mLocalChannel != null`，不存活直接丢弃、零开销）、**150ms 内按 key 合并**、每次发送打一条 logcat `FlutterBridgeEvent: <name> <摘要>`。

> 日志不是事件而是独立 `EventChannel`（`autojs.local.logs`）。**新增事件必须同步本表**，否则 `tools/flutter-bridge-contract.mjs` 的 doc↔代码比对会报缺口。
>
> **覆盖范围更新（task-50，dev-1440）**：`taskChanged` 现在**同时覆盖 MCP 运行路径**（MCP `run_script` 不再绕过引擎全局监听）与 **TimedTask 增删改**；**事件名与字段未变**（`FlutterBridgeEventCodec` 常量不变），所以本表与核对脚本无需改判据。对照：dev-1439 时 MCP 路径**不触发** `taskChanged`（MCP 走自己的 runner），dev-1440 起已覆盖。

### 手机端工作区与技能书

两项操作通过本地桥访问，即使本机 MCP 服务未运行也能打开。设备页显示型号和短码，点按复制完整的安装标识 `deviceId`，用于核对 `expectedDeviceId`。

- **审阅**。按工作区读取暂存差异。以文件路径合并跨页的行，`continued:true` 表示本行尚有下一段，`precise:false` 表示统计为估算。续页和提交必须绑定同一版本。若收到 `STAGED_REVISION_CONFLICT`，需重新读取列表和差异，不能仅替换版本号重试。
- **写入和历史**。`apply` 写入已审阅的暂存版本。`cancel` 撤销待确认申请并保留改动，`discard` 放弃暂存。返回上一页不发送写请求。历史使用 `changedPaths` 展示文件，`hasBackup` 指示备份状态，`rollback` 在写入后文件未被再次修改时恢复原稿。标记为 `discarded` 的草稿不会列为已回退项目。
- **技能书**。内置条目只读，需另存为个人技能再编辑。名称限 1–64 个汉字、字母、数字、下划线或短横线，正文最多 128 KiB UTF-8。个人技能的写入和删除使用读取正文得到的摘要，冲突时保留当前编辑内容供核对。

## 五、`toolkitCall`：Flutter 可调用 McpToolkit 工具子集（不是全部 MCP 工具）

- 形状：`LocalBridge.call('toolkitCall', {'name': '<McpToolkit 工具名>', 'arguments': {…}})`；原生 `PocBridge` 转发到 `McpToolkitBridge`（经 `:tools` 进程的 `McpToolkit.call`）并把工具结果放进 `data`。
- 可调用范围**只限 `McpToolkitCatalog.names`**（toolkit 子集：工具/文件/ZIP/APK/DEX/ELF/逆向/文件组件等），参数以 `tools/list`/`tool_schema` 为准。**不是完整 MCP 工具面**：`run_script`、`stop_script`、`get_ui_layout`、`ui_studio` 等主进程 `McpTools` 工具不在此入口，调用会得到 `未知工具：<name>`（`McpToolkit.kt:117`）；它们请走 MCP HTTP，或对应的原生桥方法。
- 这是 toolkit 工具集的**正式契约**：`McpToolkitCatalog.names` 内新增工具时 **Flutter 侧无需改代码**即可调用（工具名与参数以 `tools/list`/`tool_schema` 为准）。
- 当前 Dart 侧已在用它的 **10 个 MCP 工具名**（`flutter-ui/lib/toolkit_page.dart:20-21`：页面本地 helper `call(name, args)` 固定走 `LocalBridge.call('toolkitCall', {'name': name, 'arguments': args})`）：`toolkit_status`、`apk_list`、`apk_list_available_apks`、`apk_workspace_open`、`apk_workspace_delete`、`apk_read_text`、`apk_session_create`、`apk_continue`、`file_list`、`zip_list`。
- 超时按 `toolkitCall` = **5 分钟**（`bridge.dart:43`）；失败走 `{ok:false,error}` → Dart `StateError`。

## 六、适用边界：**UI 布局与运行方式不变**

- 本文只描述**桥契约**（方法/参数/返回/事件/通道）。**不改**：Flutter 页面的布局与导航结构、`GlassFlutterActivity` 的启动方式、原生页面与 Flutter 页面的职责划分。
- 桥是**进程内**调用（同一 App 进程的 Flutter engine ↔ Activity），不走网络、不跨进程；因此**没有鉴权层**，不要把它当公网接口。
- `toolkitCall` 的**能力边界是 McpToolkit 工具子集（`McpToolkitCatalog.names`）**，不等于整个 MCP 工具面：主进程 `McpTools` 的 `run_script`、`stop_script`、`get_ui_layout`、`ui_studio` 等不在其中；未收录的名称会以 `未知工具：<name>` 失败（经工具桥错误信封返回）。
- 事件是**推送、可能丢**（进程被杀/engine 未挂载时不补发）；需要确定性请用对应的**拉取方法**（如 `tasks`/`pendingAction`/`mcpState`）。
- 参数默认值以**源码**为准（`getXxx` 缺省），本文 args 列为人工整理（脚本不校验）；改方法名/通道/事件必须让核对脚本 PASS，改 args/返回要同步本文并人工 review。
- **引擎侧反射与函数原型语义不属于本桥契约**：`Method.invoke(target,argArray)` 的 varargs 展开、Java 函数包装的 `Function.prototype`（`apply`/`call`/`bind`）属 **Rhino/JS↔Java 语义层**，与 Flutter 桥无关；其回归测试见 `modules/engine/src/test/java/com/stardust/autojs/rhino/ScriptJavaSemanticsTest.java`（task-53 新增，文件已在仓库中）。桥契约只覆盖 `autojs.local.bridge` 上的方法/参数/返回与事件。

## 七、已知缺口（本批核对发现，待处理）

核对脚本 `--strict` 会列出 **Dart 调了、但原生没有 `case`** 的方法。本批实测 **2 条**：

| Dart 调用点 | 方法 | 现象 | 建议 |
|---|---|---|---|
| `flutter-ui/lib/browser.dart:405` | `sampleDownload` | 原生 `PocBridge` 无此 case → 走 `default` → `{ok:false,error:"POC 尚未实现集成桥方法：sampleDownload"}` → Dart 抛 `StateError` | 要么在原生补实现（示例包按需下载），要么删掉这个调用 |
| `flutter-ui/lib/main.dart:672` | `storageIntroduce` | 同上（无 case） | 同上（存储引导页） |

> **状态：两条均已修复（task-49，dev-1439）**——`sampleDownload` 清掉了死调用（该下载已禁用），`storageIntroduce` 改用现行名 `storagePermission`。当前 `node tools/flutter-bridge-contract.mjs --strict` = **PASS / 0 gaps / dartDeadCalls=0**（Lead 独立复跑确认）。本节保留为**回归记录**：以后出现同类破口，`--strict` 会立刻 FAIL。

## 八、原生有、Dart 未直接命中（F4 复核，22 条）

> 判据：`node tools/flutter-bridge-contract.mjs --native-unused` 打印的名单（原生 93 个桥方法中，Dart 侧**字面量直呼**没命中的）。逐条人工判定三态：**动态调用**（Dart 用变量/三元传方法名）/ **未接线（死代码）** / **真缺口**。
> ⚠️ **口径：24 实测 22**。差额 **恰好 = task-49 清掉的两处 Dart 死调用**（`sampleDownload`/`storageIntroduce`，`dartNames` 85→83），所以在本轮快照下「原生有、Dart 未用」只剩 22 条；数字一律以脚本实扫为准（`native=93 dart=73 toolkits=10 doc=93`），不是人工清点。

**动态调用点一共 9 处**（`toolkit_page.dart:21` 的 `toolkitCall` 透传只是其中一处）：
`browser.dart:384`（run/runProject）、`browser.dart:810`（create*）、`browser.dart:1196`（shortcut）、`browser.dart:1260`（shareFile/copyExampleTree）、`catalog_page.dart:418`（importPlugin/importResource）、`device_page.dart:404`（permission 名）、`permission_guide.dart:156`（accessibility/overlay/storage）、`service_drawer.dart:356`+`:379`（permission 名 / floatingWindow）、`settings_page.dart:260`（aboutAction）、`project_page.dart:1142`（projectBuildInstall/Share）、`toolkit_page.dart:64`（MCP 工具名透传）。

| 方法 | 判定 | 证据 | 建议动作 |
|---|---|---|---|
| `run` | 动态调用 | `flutter-ui/lib/browser.dart:384-385`（`file['project']==true ? 'runProject' : 'run'`） | 不需动 |
| `runProject` | 动态调用 | 同上 | 不需动 |
| `createFile` | 动态调用 | `browser.dart:810-815`（`kind=='folder'?'createFolder':kind=='project'?'createProject':'createFile'`） | 不需动 |
| `createFolder` | 动态调用 | 同上 | 不需动 |
| `createProject` | 动态调用 | 同上 | 不需动 |
| `shareFile` | 动态调用 | `browser.dart:1260-1262`（`action=='share' ? 'shareFile' : …`） | 不需动 |
| `copyExampleTree` | 动态调用 | `browser.dart:1260-1265`（`… : 'copyExampleTree'`） | 不需动 |
| `importPlugin` | 动态调用 | `flutter-ui/lib/catalog_page.dart:418-419`（`plugin ? 'importPlugin' : 'importResource'`） | 不需动 |
| `importResource` | 动态调用 | 同上 | 不需动 |
| `accessibilitySettings` | 动态调用 | `flutter-ui/lib/permission_guide.dart:151-156`（kind 三元）+ `device_page.dart:397-404`/`service_drawer.dart:349-356`（形参 `method`） | 不需动 |
| `overlaySettings` | 动态调用 | `permission_guide.dart:151-156`（kind 三元） | 不需动 |
| `floatingWindow` | 动态调用 | `service_drawer.dart:372-379`（`const action='floatingWindow'`） | 不需动 |
| `projectBuildInstall` | 动态调用 | `flutter-ui/lib/project_page.dart:1248` → `artifactAction`（`:1137`/`:1142`） | 不需动 |
| `projectBuildShare` | 动态调用 | `project_page.dart:1242` → 同上 | 不需动 |
| `checkUpdate` | 动态调用 | `flutter-ui/lib/settings_page.dart:581` → `aboutAction`（`:257`/`:260`） | 不需动 |
| `shortcut` | 动态调用 | `browser.dart:1194-1196`（`action=='openWith'||action=='shortcut'` → `LocalBridge.call(action,…)`） | 不需动 |
| `share` | 未接线（旧名） | Dart 只用 `shareFile`（`browser.dart:1260-1262`）；`share` 仅出现在超时名单 `bridge.dart:97`，**无调用点**（原生 `PocBridge` 有 case） | 保留 case（兼容旧客户端）；可在本文标注「旧名，未接线」 |
| `openLog` | 未接线 | Dart **无任何引用**；Dart 自带任务日志页 `task_page.dart:249 openLog()`（同名不同物，不走桥） | 保留（原生页可达） |
| `openAbout` | 未接线 | Dart 走**本地页** `settings_page.dart:243 openAboutPage()`（`:613` 绑定） | 保留 |
| `openLicenses` | 未接线 | Dart 走**本地页** `settings_page.dart:249 openLicensesPage()`（`:620` 绑定） | 保留 |
| `engineSettings` | 未接线（**低危缺口**） | 原生 `PocBridge.java:298`；Dart 侧**无引用**（`settings_page.dart` 只有 `:522` 的「稳定运行设置」文案，不是这个页面） | **仅原生页可达（有意）**：按用户决策「**不改 Flutter UI 布局/入口**」，**不补 Dart 入口**；原生 case 保留（原生侧仍可达）。 |
| `openBuildPage` | 未接线（原生内部可达） | 原生 `PocBridge.java:375` + **内部调用** `PocIntegration.java:1046/1053`（示例包动作）→ 不经 Dart | 不需动 |

**小结**：**16 条动态调用**（全部有明确调用点，不需要动）+ **6 条未接线**（`share`/`openLog`/`openAbout`/`openLicenses` 是「原生命名 / Dart 本地页取代」的有意并存，保留不删；`openBuildPage` 由原生菜单内部到达）。**本表唯一低危缺口是 `engineSettings`**（Dart 侧无入口）：**按「不改 Flutter UI 布局/入口」的用户决策定判为「仅原生页可达（有意）」**，不补 Dart 入口——本节因此**无遗留待办**，后续若出现新的未接线项，`--native-unused` 会立刻列出来。

## 九、可复跑核对

```text
node tools/flutter-bridge-contract.mjs
```

本次核对得到 `native=123 dart=93 toolkits=10 doc=123 缺口=[]`。严格模式要求方法表与原生登记双向匹配、Dart 直接调用均可达、通道与事件已覆盖；**它不校验 args/返回/事件载荷/错误码**。新增桥方法后请重新执行核对。

