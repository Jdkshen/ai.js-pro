# AI.js Pro 开发说明

先查看[文档索引](docs/README.md)、[仓库目录](docs/guides/repository-layout.md)和[编译指南](docs/guides/编译指南.md)。使用 JDK 17，通过 Git LFS 获取构建所需原生库及打包模板。

- Android 宿主在 `apps/app/`，主界面在 `flutter-ui/`。完整 APK 需要先生成 Flutter AOT，并用 `-PflutterPoc=true` 构建。
- 引擎代码在 `modules/`。公共 API 改动须检查 Rhino、QuickJS 和 Node.js 的示例与兼容行为。
- 独立 APK 模板在 `apps/inrt/`，组件工程在 `plugins/`。改过运行时模板时按打包指南重建并检查成品。组件更新按条校验版本和兼容范围。
- 修改 API 指南后运行 `python tools/build-api-reference.py`，同步 App 与 MCP 共用的离线索引。
- 本地只构建时用 Gradle 或 `.\build-miuix-debug.ps1 -NoPublish`。在有发布授权时才修改更新源或推送 GitHub。
