# 更新日志

这里记录 GitHub 默认分支的源码更新。公开安装包可在 [GitHub Releases](https://github.com/Jdkshen/ai.js-pro/releases) 查看。

## dev-1694 · 2026-12-06

- 修复 Android 8 至 11 上的系统 API 版本检查，覆盖启动、无障碍截图、布局分析和无线调试通知。
- 修复脚本运行状态页的布局方向常量。画中画在将本应用任务移到前台前检查系统权限。
- 将 Flutter 桥和打包测试纳入对应源集，修复在 CI 上选中停用网卡导致的 ADB 地址测试失败。

## dev-1693 · 2026-12-05

- Rhino 调试支持原生 Java 点击、长按监听器和显式 `JavaAdapter`。暂停时延后 `Handler.postDelayed(Runnable)` 回调，继续后按序执行，停止时清理待执行回调。
- 修复显式 `JavaAdapter` 停止调试时可能让 Android 主线程退出的问题。启用 Java 接口默认方法时，长按只进入一次脚本回调。
- 最终开发包在小米 8 通过七组真机验证，覆盖断点、步过、步入、步出、继续和停止。

## dev-1692 · 2026-12-05

- 带 `"ui"` 声明的 Rhino 脚本可在编程器调试，覆盖启动代码和 UI 回调。暂停时界面仍可响应，继续和停止从编程器发出。

## dev-1691 · 2026-12-05

- 修复普通 Rhino 调试的源码断点、单步和继续，保留脚本原始行号。

旧版源码和文档可按提交查阅。 [前一次公开源码快照](https://github.com/Jdkshen/ai.js-pro/tree/6afe3ec676f7d394bb0b67a0c7fc17b4c3399804)
