"ui";
"nodejs";
const ui = require('ui');
const { readFile } = require('fs').promises;
const { pathToFileURL } = require('url');
const path = require('path');
const app = require('app');
const { foregroundService } = require('settings');

// Web文件夹
const webRoot = path.join(__dirname, 'web');
const indexUrl = pathToFileURL(path.join(webRoot, 'index.html')).href;

// 显示Web的界面
class WebActivity extends ui.Activity {
    get initialStatusBar() { return { color: '#ffffff', light: true } }

    get layoutXml() {
        return `<vertical><webview id="web" w="*" h="*"/></vertical>`
    }

    onContentViewSet(contentView) {
        this.webview = contentView.findView('web');
        this.setupWebView(this.webview);

        this.webview.loadUrl(indexUrl);
    }

    setupWebView(webview) {
        // 监听WebView的控制台消息，打印到控制台
        webview.on('console_message', (event, msg) => {
            console.log(`${path.basename(msg.sourceId())}:${msg.lineNumber()}: ${msg.message()}`);
        });
        const jsBridge = webview.jsBridge;
        // 处理来自web的请求
        // 处理读取本地文件的请求
        jsBridge.handle('fetch', async (event, args) => {
            if (!args || args.path !== '/main.vue') throw new Error('找不到示例组件');
            return readFile(path.join(webRoot, 'main.vue'), 'utf8');
        });
        // 处理显示日志界面的请求
        jsBridge.handle('show-log', () => {
            app.startActivity('console');
        });
        // 处理设置前台服务的请求
        jsBridge.handle('set-foreground', (event, enabled) => {
            foregroundService.value = enabled;
        });
        // 处理获取前台服务状态的请求
        jsBridge.handle('get-foreground', () => {
            return foregroundService.value;
        });

        // 处理打开链接的请求，这里用广播方式，也可以handle的请求-响应方式
        jsBridge.on('open-url', (event, url) => {
            if (/^https:\/\//i.test(String(url))) app.openUrl(url);
        });
    }
}
ui.setMainActivity(WebActivity);
ui.activityLifecycle.on('all_activities_destroyed', () => {
    process.exit();
});
