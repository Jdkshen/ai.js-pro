"ui";
"nodejs";
const ui = require('ui');
const fs = require('fs').promises;
const path = require('path');
const { pathToFileURL } = require('url');

class WebActivity extends ui.Activity {
    get initialStatusBar() {
        return { color: '#ffffff', light: true };
    }

    get layoutXml() {
        return `
<vertical>
    <webview id="web" w="*" h="*"/>
</vertical>
        `
    }

    onContentViewSet(contentView) {
        this.webview = contentView.binding.web;
        this.initializeWebView(this.webview);
    }

    initializeWebView(webview) {
        // 监听WebView的控制台消息，打印到控制台
        webview.on('console_message', (event, msg) => {
            console.log(`${path.basename(msg.sourceId())}:${msg.lineNumber()}: ${msg.message()}`);
        });
        const jsBridge = webview.jsBridge;
        // 监听Web的listFiles请求，返回文件夹的文件列表
        jsBridge.handle('listFiles', async (event, args) => {
            const root = await fs.realpath('/sdcard');
            const dir = await fs.realpath(args.path);
            const relative = path.relative(root, dir);
            if (relative === '..' || relative.startsWith('..' + path.sep) || path.isAbsolute(relative)) {
                throw new Error('只能浏览共享存储目录');
            }
            const entries = await fs.readdir(dir, { withFileTypes: true });
            const files = entries.map(entry => ({
                type: entry.isDirectory() ? 'dir' : 'file',
                name: entry.name,
                path: path.join(dir, entry.name)
            })).sort((a, b) => a.type.localeCompare(b.type) || a.name.localeCompare(b.name));
            return { path: dir, parent: relative ? path.dirname(dir) : null, files };
        });
        // 监听Web的finish请求，销毁界面
        jsBridge.handle('finish', () => {
            this.finish();
        });
        webview.loadUrl(pathToFileURL(path.join(__dirname, 'index.html')).href);
    }

    // 监听Activity的返回事件
    onBackPressed() {
        // 不调用super.onBackPressed()，避免返回时销毁界面
        // 通知web返回上一级目录
        if (this.webview) {
            this.webview.jsBridge.invoke('go-back').catch(error => console.warn(error));
        } else {
            super.onBackPressed();
        }
    }
}
ui.setMainActivity(WebActivity);
