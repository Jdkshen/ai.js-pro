# dev-1769 · 从暂存到交付

## 手机上怎么用

打开第三个页签，选「MCP 测试」。这里提供「代码改动」和「技能书」。审阅时可以按文件展开、切换换行或横向滚动、全屏查看。需要续读时先看完全部差异，应用前先保存编辑器中的修改。离开页面保留暂存，撤销申请可继续编辑，放弃暂存结束该工作区。历史记录中的回退会再次检查每个实际写入的文件。

打开设备页的 MCP 区域查看型号和八位短码，点按复制完整标识。需要区分不同手机时，在每个调用的参数中传完整 expectedDeviceId。它随本次安装保留，清除应用数据或重新安装后需要重新获取。

大文本和十六进制查看、试包和正式包筛选与归档、网页编译入口见[使用说明](../guides/分页预览与网页打包.md)。

## MCP 使用顺序

1. 用 `get_status` 核对设备。用 `skills_list` 查询项目、个人和内置的开发经验，`skill_read` 只读参考内容。项目条目可放在 `skills/aijs-ui/SKILL.md`。在 docs 的 Markdown 中声明技能时，将 `skill: true` 和 `name: aijs-ui` 放在开头的两行 `---` 之间。同名先读项目，再读个人和内置。个人库只能由用户在手机页面主动保存。
2. `workspace_open` 获取暂存编号与 stagedRevision。对每个待改文件调用 `workspace_read` 拿 fileRevision。整批文本总计上限 4 MiB、500 个文件。整文件写入上限 256 KiB，HTTP 整个请求也受 256 KiB 限制，大文件只传改动。
3. 例如要改入口脚本和一个模块，可对 `workspace_write_files` 传下面的参数。替换示例中的编号与摘要。单文件用 `workspace_edit_file` 时把编辑项直接放在顶层，不传 files 和 op。

```json
{
  "workspaceId": "ws-01234567",
  "expectedStagedRevision": "从打开或上次写入结果获取",
  "files": [
    {
      "op": "edit", "path": "main.js",
      "expectedFileRevision": "从 workspace_read 获取",
      "mode": "replace_match", "matchText": "const label = '旧';",
      "writeText": "const label = '新';"
    },
    {
      "op": "write", "path": "lib/new.js",
      "expectedFileRevision": "<missing>", "content": "// 新模块"
    }
  ]
}
```

4. 用 `workspace_diff` 传 `details=true`。按 nextCursor 续读，逐个文件核对行号和差异，precise=false 表示统计为估算。把本次审阅的 stagedRevision 回传给 `workspace_request_apply` 的 expectedStagedRevision。带 `reviewOnPhone=true` 等待手机确认，否则沿用已授权的直接应用方式。旧客户端不带版本时，结果中 reviewRevisionChecked 为 false。
5. `run_script` 后保留 executionId。成功或失败都可主动调用 `execution_archive`，同时允许传操作目录下一个文件的 path。运行记录和日志分别预留 512 KiB，较长日志保留尾部。使用 `execution_artifacts` 查 items 与 skipped，`execution_artifact_read` 按原始字节 nextOffset 续读，逐页解码 base64 后比对 sha256。
6. 对两个自有 APK 各用一次 `apk_workspace_open`，以 beforeWorkspaceId 和 afterWorkspaceId 调用 `apk_compare_versions`。核对权限、签名、条目、资源和方法。留意每个分区的 complete 和 nextOffset。
7. `apk_install` 提交系统安装，凭 installationId 调用 `apk_install_status`。用户在系统界面确认。安装被取消后可重提，旧包已存在不能证明本次成功。用 `apk_install_list` 和 `apk_install_cancel` 管理请求，`apk_install_clear` 只清结束记录。

## 升级与故障处理

- `STAGED_REVISION_CONFLICT` 要重读差异。真实文件已修改则返回 `SOURCE_CHANGED`，先核对相应路径。写入过程中断会尝试恢复到事务之前，无法恢复时保留备份和 `recoveryFailed`，不要清除应用数据。
- dev-1768 及更早的工作区缺少所属操作目录标识。新版本隔离这些私有记录，不自动迁移或删除。升级前请先完成旧暂存的审阅和必要回退。已写入的项目文件保持原样。
- 归档按需生成，沿用 MCP 历史保留期，单文件 4 MiB，每次执行 16 MiB，最多 100 次运行及 64 MiB。只归档需要的证据，避免保存敏感内容。

## 2026-12-13 验收记录

dev-1769 · 小米 8 探索版，Android 15，arm64。使用临时目录、测试脚本和自有样本包。两次候选构建之间调整了工具目录顺序和暂存完整性检查，最终包重新跑了工作区、三引擎、指南、双包比较和归档读取。

| 清单 | 结果与范围 |
|---|---|
| 01–03 | 真机读取 366893 字节、1600 行的 UTF-8 脚本，准确定位到第 1500 行，显示前后各三行、增删各一。无效批次未污染已有暂存，旧审阅版本被拒。手机确认应用 4 个文件，历史回退后逐字节一致，未改文件修改时间不变。Rhino、QuickJS、Node.js 分别运行原稿、应用版、回退版，9 次符合预期。中断恢复和双写竞争由 JVM 模拟。 |
| 04 | 真机 1200000 字节中文及表情日志，文本 74 页，切到第二页再换十六进制落在 0x4000，第 33 页。未做峰值内存和启动耗时统计。 |
| 05 | 真机返回安装 ID，依次查到等待前台、等待系统确认、取消。覆盖更新宿主后仍为已取消。没有代点 Android 的最终确认，实际安装成功回调、降级与签名冲突尚未做真机验收。 |
| 06–07 | 真机两页拼回终端章节共 12273 个 UTF-16 单元，摘要一致，旧摘要被拒。项目技能优先于同名内置技能，切回根目录后只读内置。手机打开内置书，个人库保存和冲突由自动测试覆盖。 |
| 08–09 | 真机归档预期失败的脚本、日志和 JSON 报告，覆盖安装并移除测试源后仍能按页还原。重启后安装标识保持，错误标识拦截创建目录和提交安装。仅使用一台手机和错误值模拟错发。 |
| 10 | 两个自有签名 APK 的 5 个分区完整扫描，识别 INTERNET 声明差异。非完整扫描由 JVM 样本覆盖。 |
| 11–12 | 电脑生成离线和 HTTPS 两个签名样本。小米 8 使用本地 HTML 实际编译，拉回核对文件与证书摘要，通过 APK v2、v3 验签。验证试包归档、恢复、切换正式标记和筛选。尚未在新装的网页 APK 中验收断网展示和域名拦截。 |

本次选定的 Android JVM 回归 145 项通过，Flutter 桥契约检查无缺口。最终完整工具目录 253 项，轻量入口 50 项。局域网更新清单版本为 dev-1769，完整下载和小米 8 已安装 APK 的摘要一致。此包使用局域网测试签名，未公开发布。

- 文件大小为 110213469 字节（105.11 MiB）
- SHA-256 为 `4dfaec3ca9a8699927a49c071e0eb33db96f8c2620580cdcd3f1dcda974fe7e8`
