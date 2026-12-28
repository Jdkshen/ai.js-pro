# AI.js Pro

AI.js Pro 是 Android 上的 JavaScript 自动化开发工具，支持 Rhino、QuickJS 和 Node.js 24。可以在手机里编辑、调试和运行脚本，也可以用 VS Code 或 MCP 从电脑连接到手机。

| 入口 | 说明 |
| --- | --- |
| [使用文档](docs/README.md) | 入门、三引擎 API、Node UI、MCP 和开发指南 |
| [更新日志](CHANGELOG.md) | 默认分支的版本记录 |
| [GitHub Releases](https://github.com/Jdkshen/ai.js-pro/releases/latest) | 公开 APK，发布页提供加速与直连下载 |

## 在手机上试跑示例

打开「示例」，选择引擎和脚本。点 `.js` 或 `.mjs` 文件行查看源码，点右侧三角按钮运行，长按三角按钮托管运行。工作区里的脚本可直接编辑。文件达到 1 MiB 时，点文件行先打开[分页预览](docs/guides/分页预览与网页打包.md)，点铅笔可打开完整源码。

## 能做什么

- 通过无障碍服务操作界面、查找节点和分析布局，使用截图、找色、找图和 OCR 处理屏幕内容。
- 在编程器里查看日志，给 Rhino 脚本、`"ui"` 脚本和 Java 监听器设置断点。
- 运行 Node.js 项目和原生 Android UI，使用组件扩展功能，并把脚本打包为独立 APK。
- 通过 MCP 读 API 文档、运行脚本和查看日志，通过 VS Code 扩展在电脑上开发。

## 开发入口

| 目录 | 内容 |
| --- | --- |
| [apps](apps/) | Android 宿主和独立 APK 运行时模板 |
| [modules](modules/) | 三引擎运行时、自动化和公共库 |
| [flutter-ui](flutter-ui/) | Flutter 主界面 |
| [plugins](plugins/) | 打包、OCR、象棋组件源码 |
| [内置示例](apps/app/src/main/assets/sample/) | 手机「示例」中的 Rhino、QuickJS 和 Node.js 脚本 |
| [samples](samples/) | 独立示例工程 |
| [vscode-extension](vscode-extension/) | VS Code 扩展 |

Windows 上使用 JDK 17、Android SDK、Git LFS 和仓库指定的 Flutter SDK 构建。完整流程见[编译指南](docs/guides/编译指南.md)。

[许可证](LICENSE.md)
