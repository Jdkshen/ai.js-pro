"ui";
"rhino";
$ui.layout(
    <vertical>
        <webview id="web" w="*" h="*" />
    </vertical>
);

$ui.statusBarColor('#ffffff');
const webRoot = $files.join($files.cwd(), 'web');

// 监听WebView的控制台消息，打印到控制台
$ui.web.events.on('console_message', (event, msg) => {
    console.log(`${$files.getName(msg.sourceId())}:${msg.lineNumber()}: ${msg.message()}`);
});

const jsBridge = $ui.web.jsBridge;
// 处理来自web的请求
// 处理读取本地文件的请求
jsBridge.handle('fetch', (event, args) => {
    // SFC loader 请求 /main.vue。只开放本示例的组件文件，避免页面读取其它路径。
    const path = String(args && args.path || "");
    if (path !== '/main.vue' && path !== 'main.vue' && path !== './main.vue') {
        throw new Error("找不到示例组件");
    }
    return $files.read($files.join(webRoot, 'main.vue'));
})
    // 处理显示日志界面的请求
    .handle('show-log', () => {
        if ($plugins.getDisplayInfo()) console.show();
        else $app.startActivity('console');
    })
    // 处理设置前台服务的请求
    .handle('set-foreground', (event, enabled) => {
        $settings.setEnabled('foreground_service', enabled);
    })
    // 处理获取前台服务状态的请求
    .handle('get-foreground', () => {
        return $settings.isEnabled('foreground_service');
    });

// 处理打开链接的请求，这里用广播方式，也可以handle的请求-响应方式
jsBridge.on('open-url', (event, url) => {
    if (/^https:\/\//i.test(String(url))) $app.openUrl(url);
});

// 页面加载时会立刻取组件内容和设置，先注册好所有桥接方法再导航。
$ui.web.loadUrl(String(android.net.Uri.fromFile(new java.io.File(webRoot, "index.html"))));
