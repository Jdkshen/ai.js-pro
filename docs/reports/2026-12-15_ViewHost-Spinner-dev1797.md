# dev-1797 托管脚本的 Spinner 对话框

## 触发条件

用户在 Android 37、dev-1795 上托管运行《下拉菜单.js》，点击第二个选择器后出现 `WindowDecorActionBar.getDecorToolbar` 空指针。电脑项目里的对应示例位于 `apps/app/src/main/assets/sample/Rhino 引擎/界面控件/下拉菜单.js`，本次保留原样。

在小米 8（Android API 35、dev-1796）用同一脚本对照。第二个控件显式指定 `spinnerMode="dialog"`，直接调用其 `performClick()` 并在脚本层捕获异常。普通页面能打开，托管页出现 NullPointerException。根据相同 popup context 构造的 AppCompat 对话框，普通页 `FEATURE_ACTION_BAR=false`、`FEATURE_NO_TITLE=true`。托管页分别为 true 和 false，且未查到平台 action_bar 视图。

托管使用进程内子 Activity。原来的 AppCompatSpinner.DialogPopup 经由 Dialog.show() 建立独立系统窗口，没有使用脚本的托管弹窗层。这也是修改脚本的 entries 或增加等待时间无法解决的原因。

## 修复范围

- JsSpinner 仅在对话框模式下检查所属 Activity。普通运行沿用 AppCompat 行为，默认下拉菜单保持原有实现。
- 宿主内嵌子 Activity 使用页面自己的 HostedSpinnerDialog。复用原适配器的下拉行、禁用状态和选中位置。保留 prompt，长标题最多两行。选中后更新原 Spinner，取消不改值。用户切换数据源、解除托管或关闭时清理弹层。
- Rhino 和 QuickJS 通过 ScriptExecuteActivity 绑定，Node.js 通过 NodeHostedWindow 与当前面板绑定。弹窗可见时 MCP 查询、截图与点击使用该弹层。Node 共享 Surface 将返回键传给当前层。
- 适用范围为动态布局的 JsSpinner。任意第三方控件自行创建的系统 Dialog 不在本次改动范围内。

## 复测方法

在专用测试机开启 MCP，用 viewhost_control 启动内置示例的副本，确认当前选择是选项1、选项4。记录返回的 sessionId、targetId，替换下方占位符。如果服务开启认证，测试进程通过 AIJS_MCP_TOKEN 环境变量读取令牌。

```sh
python tools/tests/viewhost/spinner_device.py --url "<MCP URL>" --session "<sessionId>" --target "<targetId>"
```

测试只操作指定窗口，验证选项5、点击空白取消、选择选项3。另测原生返回键、反复点开、带弹窗关闭、脚本退出。

## 开发通道验收

小米 8（API 35）已安装 dev-1797。Rhino 使用应用内原版示例，QuickJS 和 Node.js 使用相同双菜单布局，并为单选菜单补充提示文字及条目样式。三组均通过 MCP 选项查询、选择、返回键取消、点击空白取消、再次打开、打开中关闭托管和停止状态检查。Rhino 普通运行仍可显示原生菜单。缩放至 0.6 倍后，用系统触摸事件打开第二个菜单并选中选项6，回读结果为选项3、选项6。

API 37 设备已通过局域网读取更新清单。按手动升级约定，未在该设备安装新版或复测。未验证所有厂商系统和第三方自定义适配器。

- 8 组 ViewHost 本地脚本检查通过。独立模板重新生成且校验通过，主包与上一版及按需模板的资源表比对通过。
- Android release 构建、Lint Vital 和 29 个原生库的 16 KB 检查通过。使用局域网开发通道签名。
- 局域网包 `AI-js-Pro-Flutter-dev-1797.apk` 共 110,511,830 字节。重新下载的整包、更新清单和小米 8 已装 APK 的 SHA-256 一致。

`e44f0b827d6cfec0dce9cd0af5d6040e02dd3c9f6091c6f9fdd002ea67d39911`

