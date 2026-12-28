# 自建更新源测试 SOP（改代码 → 手机收到更新）

本页介绍用本机 HTTP 服务和 `update.json` 测试开发包更新。App 会同时检查自定义源和默认公网源，优先选择兼容的较高版本，版本相同优先自定义源。发布到自建源不会向 GitHub 上传文件。

先按[编译指南](编译指南.md)准备 Flutter AOT 产物。修改 Dart 源码后重新生成 AOT。只验证参数时用 `.\tools\dev-update.ps1 -DryRun`。`-NoServe` 仍会写入真实更新源。

---

## 零、只想快速装机（不测更新链路，最快）

```powershell
# 选择实际构建产物。先确认包名、版本和签名与目标设备匹配。
$apk = Read-Host '已验证的 APK 完整路径'
adb install -r $apk
```

如 `adb` 未加入 PATH，使用 Android SDK 下的 `platform-tools\adb.exe` 完整路径。

---

## 一、标准流程（3 步）

```mermaid
flowchart LR
    A["改代码"] --> B["电脑: .\\tools\\dev-update.ps1"]
    B --> C["自动: 版本号+1 → 构建 → 发布 update.json → 起 HTTP 服务 + adb reverse"]
    C --> D["手机: 设置 → 关于 → 检查更新"]
    D --> E["发现新版本 dev-N → 直接下载 → 安装"]
```

1. **检查版本码**。用 `python tools/components/check_release.py` 核对默认构建版本码，再用 `.\tools\dev-update.ps1 -DryRun` 预览开发包版本。自动计算的版本低于按需组件要求时，用 `-VersionCode` 指定满足下限且高于已安装和已分发版本的值。
2. **发布到自建源**。确认版本和目标设备后，运行以下命令。

   ```powershell
   .\tools\dev-update.ps1 -ReleaseNotes "fix: xxx"
   ```

   脚本依次执行以下操作。
   - 未指定版本码时，取仓库、上次发布和目标设备的最大版本码加 1。只有成功读取设备版本时才会计入该值。
   - 临时把新版本号写进 `project-versions.json`，构建完**自动还原**（仓库保持干净）
   - 构建 `arm64-v8a` 的 `miuixCompat` debug 包
   - 手机连着 USB 时自动 `adb reverse tcp:8080 tcp:8080`
   - 发布到 `.artifacts/updates/`（写 `update.json`，带 SHA-256）并起 HTTP 服务

   > 服务是**前台阻塞**的：测试期间别关这个终端窗口；测完 `Ctrl+C` 停掉即可。

3. **在手机上核对并安装**。打开「设置」，在「关于」分组点「检查更新」。确认版本与预期一致后下载，按系统提示确认安装。
   - 弹窗里除了本次更新说明，还有一行**「更新历史（N 个版本）」**（点一下展开/收起，逐条列出历次版本号 · 日期 · 改动）；发过几版之后这一行才会出现

---

### 更新历史的来源

| 源 | 数据来源 | 说明 |
|---|---|---|
| 自建源 | `update.json` 的 `oldVersions[].{versionCode, versionName, date, issues}` | `serve-updates.ps1` / `dev-update.ps1` 每次发布都会把「本次版本 + 日期 + 更新说明」追加进同目录的 `update-history.json`（新到旧、按 versionCode 去重、默认保留全部；仅显式指定正数 `-HistoryLimit` 才截断）。`oldVersions` 默认只含最近 30 条，由 `serve-updates.ps1` 的 `-ManifestHistoryLimit` 控制。完整记录可查看 `release-history.html` |
| GitHub 加速源 | `update-gh-proxy.json` | 从加速清单读取版本与历史记录 |
| GitHub 直连 | 发布列表（`releases?per_page=30`） | 取第一个非草稿/非预发布为「最新版本」，其余比它旧的发布组成历史；日期取 `published_at` 前 10 位 |

> 历史里不会重复显示「正在安装的那个版本」（它就是弹窗上半部的「本次更新」），
> 对应实现：`VersionInfo.historyForDialog()`；界面侧 Miuix 弹窗与旧版 Material 弹窗都已支持。
> 另外 `oldVersions` 里保留着当前已发布版本的条目，所以装完之后再看「检查更新」时，
> 仍能查到当前版本自己的更新说明（Auto.js 的老语义）。

---

## 二、手机上的「检查更新」入口

| 界面 | 代码路径 |
| --- | --- |
| Flutter 主界面「设置 → 关于 → 检查更新」 | [settings_page.dart](../../flutter-ui/lib/settings_page.dart) → `checkUpdate` → [PocAppInfo](../../apps/app/src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocAppInfo.java) → `UpdateCheckDialog` |
| 原生主界面抽屉 | `DrawerFragment.checkForUpdatesFromDrawer()` → `UpdateCheckDialog` |
| 原生主界面自动检查 | `VersionGuard.checkForDeprecatesAndUpdates()` → `checkForUpdatesIfNeededAndUsingWifi()` |

[VersionService](../../apps/app/src/main/java/com/jdkshen/aijspro/network/VersionService.java) 负责合并自定义源、GitHub 加速源和直连源的结果。

> **2026-09-11 修复**：抽屉入口以前直接调**无参** `checkForUpdates()`——它**永远只查 GitHub，不读「更新源」设置**，配了自建源也不会生效。
> 现在抽屉已统一走 `UpdateCheckDialog`（含错误详情），与设置页完全一致。
> ⚠️ 该修复要**装上新构建的包**才生效——也就是说修好之后第一次仍需手动 `adb install -r` 装一次。

---

## 三、常见问题排查

| 现象 | 原因 | 处理 |
|---|---|---|
| 提示「已经是最新版本」 | 源的 versionCode **不比你手机上的大**（相等不提示） | 用 `dev-update.ps1`（自动 +1）；或手动核对两侧版本号 |
| **永远**提示发现新版本、装了还是提示 | 更新源被写入了**天文数字版本号**（例如误用 `-VersionCode 9999` 试参数） | 见下方「更新源被污染」一节的恢复步骤 |
| 提示「检查更新失败：…（自建更新源可在设置里修改）」 | 服务没起 / 地址写错 / 手机连不上电脑 | 看详情里的具体原因；确认终端里服务在跑；`adb reverse` 或改走局域网 IP |
| 下载完装不上 | APK 与手机上的**签名不一致**（app 会自动拦截） | 自测统一用 debug 包（同一台电脑的 debug keystore） |
| 服务在跑，手机却报网络错误 | 更新源填的是 `127.0.0.1`，但没做 `adb reverse`（拔了 USB / 换 WiFi 场景） | 重新插 USB（脚本自动 reverse）；或把更新源改成 `http://<电脑局域网IP>:8080/update.json` |
| GitHub 检查更新常年失败 | 本机网络到 GitHub 不稳 | 核对自定义源的清单与下载地址。默认公网源仍会参与检查 |
| `serve-updates.ps1` 报成功但更新源没变 | 脚本把文件写到了**仓库外**（旧版默认 `$Dir` 用 `$PSScriptRoot\..` 解析，`powershell -File` 调用时会算成 `C:\.artifacts\updates`） | 已修：改用 `$MyInvocation.MyCommand.Path` 推断仓库根并校验 `project-versions.json`；如再遇到，检查脚本打印的 `Update folder` 是否真的是仓库内路径 |

### 更新源被污染后怎么恢复

症状为 `update.json` 出现异常版本号，或历史里混入测试记录。

1. 查看当前清单。

   ```powershell
   (Get-Content -LiteralPath .artifacts\updates\update.json -Raw -Encoding UTF8 | ConvertFrom-Json) |
       Select-Object versionCode, versionName, apkSha256
   ```

2. 找到上一次验收通过的 APK 和对应清单，先对照原始 SHA-256。缺少原件时按[编译指南](编译指南.md)重建，重新验证签名、版本和内容。
3. 修复前备份现有清单与历史文件。用已验证的包恢复清单，核对 `update-history.json` 和 `update.json` 中的 `oldVersions`，保留正常版本记录。
4. 从设备使用的地址重新读取清单并下载，核对版本码和实际文件的 SHA-256。

---

## 四、命令速查

> ⚠️ **先读这条：`-NoServe` 不等于「只试不发」。**
> 它**只**跳过起 HTTP 服务；**写 `update.json` + 拷贝 APK 的发布动作照常执行**。
> 加 `-DryRun` 可预览版本和设备信息，跳过构建与发布。
>
> 真实事故：用 `-VersionCode 9999` 试 `-DeviceId` 参数，结果：
> 更新源 `versionCode` 变成 9999 → 手机「检查更新」永远提示发现新版本（已装 535 < 9999）；
> 历史里多出一条 `9999 dev-9999`；原来那个 535 的 APK 被覆盖，只能重建。

```powershell
# 仅检查参数和版本计算
.\tools\dev-update.ps1 -DryRun

# 多设备在线时显式指定目标机，先预览
$deviceId = Read-Host '目标机序列号'
.\tools\dev-update.ps1 -DeviceId $deviceId -DryRun

# 确认要发布到自建源时，执行构建、发布和启动服务
.\tools\dev-update.ps1 -DeviceId $deviceId -ReleaseNotes "本次更新说明"
```

`dev-update.ps1` 构建 `arm64-v8a` 的 Flutter 开发包。`-Port` 可指定 HTTP 服务端口。已有服务正在提供 `.artifacts/updates/` 时可加 `-NoServe`，此时仍会发布新包。

---

## 五、版本号规则（记住这一条）

> **`update.json` 的 versionCode 必须严格大于手机上已装的 versionCode，才会提示更新。**

- 比较版本时看 `versionCode`。`dev-<版本码>` 是开发包的显示名称。
- 覆盖安装时，新旧 APK 的包名和签名必须一致。

---

## 六、复用已验收的 Flutter 开发包

已有常驻 HTTP 服务时，可按[编译指南](编译指南.md)使用 `tools/publish.ps1` 的 `-SkipBuild -ApkPath` 指定已验收的 APK。显式指定设备序列号、电脑地址和版本码，先加 `-DryRun` 核对版本计算。实际发布时工具还会检查包名、版本名 `dev-<版本码>`、USB 自动发现 Provider 和现有通道的签名。

---

## 七、首次使用前的两个前提（一次性）

1. 在手机「设置」的「关于」分组中打开「更新源」，按连接方式填写地址。
   - USB 场景：`http://127.0.0.1:8080/update.json`（配合 `adb reverse`）
   - 局域网场景：`http://<电脑IP>:8080/update.json`
2. 手机上装的必须是与构建产物**同签名的包**（本机 debug 包用本机 debug 签名，直接覆盖装）

清空自定义地址后，App 仅检查默认公网源。
