# AI.js Pro 开发说明

先查看[文档索引](docs/README.md)、[仓库目录](docs/guides/repository-layout.md)和[编译指南](docs/guides/编译指南.md)。使用 JDK 17，通过 Git LFS 获取构建所需原生库及打包模板。

- 本地开发、局域网更新与 GitHub 发布共用 `main` 和 `flutter-ui/`。直接在这里修改源码，包括内置 Android 虚拟机与 VMOS+。不要维护发布副本或手改 `output/flutter-poc/` 下的生成文件。
- 如果仓库根目录有 `.codegraph/`，先用 `codegraph explore` 或 `codegraph node` 定位代码。没有索引时跳过这一步。
- Android 宿主在 `apps/app/`，主界面在 `flutter-ui/`。完整 APK 需要先生成 Flutter AOT，并用 `-PflutterPoc=true` 构建。
- 引擎代码在 `modules/`。公共 API 改动须检查 Rhino、QuickJS 和 Node.js 的示例与兼容行为。
- 独立 APK 模板在 `apps/inrt/`，组件工程在 `plugins/`。改过运行时模板时按打包指南重建并检查成品。组件更新按条校验版本和兼容范围。
- 修改 API 指南后运行 `python tools/build-api-reference.py`，同步 App 与 MCP 共用的离线索引。
- 仅编译时用 Gradle 或 `.\build-miuix-debug.ps1 -NoPublish`。维护者已授权的局域网开发通道默认在每轮应用改动验证通过后发布，核对在线清单和下载包的 SHA-256，记录版本及验证结果。系统权限和手动升级设备由用户确认。
- GitHub 推送与公开发布须有明确授权。已验收开发包可用 `--from-lan --prepare-only` 离线准备公开清单。不要提交本机配置、密钥、设备日志和私有测试记录。PowerShell 脚本保留 UTF-8 BOM。
