"ui";
"nodejs";
const ui = require('ui');
const fs = require('fs');
const path = require('path');
const { pathToFileURL } = require('url');
const { createHash } = require('crypto');
const { myEngine } = require('engines');
const { createShell } = require('shell');

// npm run build 会在 dist 生成同名入口，开发时仍以项目根目录为准。
const root = path.basename(__dirname) === 'dist' && fs.existsSync(path.join(__dirname, '../package.json'))
    ? path.dirname(__dirname) : __dirname;
let server, shell, closed = false;
let pageReady;

// 预览是原始示例的生产构建。复制后只要改动源码，就改用本地开发服务器。
function previewMatchesSource() {
    const expected = JSON.parse(fs.readFileSync(path.join(root, 'preview/sources.json'), 'utf8'));
    const names = new Set(Object.keys(expected));
    function matches(rel) {
        const file = path.join(root, rel);
        if (fs.lstatSync(file).isDirectory()) {
            return fs.readdirSync(file).every(name => matches(rel + '/' + name));
        }
        if (!names.delete(rel)) return false;
        const bytes = fs.readFileSync(file);
        const data = /\.(png|ico)$/.test(rel) ? bytes : bytes.toString('utf8').replace(/\r\n/g, '\n');
        return createHash('sha256').update(data).digest('hex') === expected[rel];
    }
    return matches('src') && matches('public') &&
        Array.from(names).every(name => !name.includes('/') && matches(name));
}

class WebActivity extends ui.Activity {
    get initialStatusBar() { return { color: '#ffffff', light: true } }
    get layoutXml() { return '<vertical><webview id="web" w="*" h="*"/></vertical>'; }

    onContentViewSet(view) {
        const web = view.binding.web;
        web.on('console_message', (event, msg) => {
            console.log(path.basename(msg.sourceId()) + ':' + msg.lineNumber() + ': ' + msg.message());
        });
        // 编译、报错和正式页面共用同一 WebView，托管时不再另开 Activity。
        const show = text => web.loadUrl('data:text/plain;charset=utf-8,' + encodeURIComponent(text));
        if (!pageReady) pageReady = startPage(show);
        pageReady.then(url => {
            if (!closed) web.loadUrl(url);
        }).catch(error => {
            console.error(error);
            if (!closed) show(String(error));
        });
    }
}

async function startPage(show) {
    if (myEngine().executionConfig.getProjectConfig()?.buildInfo?.isRelease()) {
        // APK 使用 build.sh 现编的 web，绝不使用示例预览。
        const handler = require('serve-handler');
        return new Promise((resolve, reject) => {
            server = require('http').createServer((req, res) =>
                handler(req, res, { public: path.join(__dirname, 'web') }));
            server.once('error', reject);
            server.listen(0, '127.0.0.1', () => resolve('http://127.0.0.1:' + server.address().port));
        });
    }
    const preview = path.join(root, 'preview/index.html');
    if (fs.existsSync(preview) && fs.existsSync(path.join(root, 'preview/sources.json'))) {
        try {
            if (previewMatchesSource()) return pathToFileURL(preview).href;
        } catch (error) {
            console.warn('离线预览不可用，将从源码编译', error.message);
        }
    }
    shell = createShell({ cwd: root });
    shell.on('line', line => console.log(line));
    if (!fs.existsSync(path.join(root, 'node_modules/@vue/cli-service/bin/vue-cli-service.js'))) {
        show('正在安装开发依赖，请保持网络连接。进度见运行日志。');
        const install = await shell.exec('npm i --no-bin-links --prefer-offline');
        if (install.code !== 0) throw new Error('安装依赖失败，请检查运行日志。');
    }
    if (closed) throw new Error('页面已关闭');
    show('正在从源码编译，完成后自动显示。');
    return new Promise((resolve, reject) => {
        shell.on('line', line => {
            const local = line.replace(/\x1b\[[0-9;]*m/g, '').match(/^\s*(?:-?\s*Local:\s*)?http:\/\/(?:127\.0\.0\.1|localhost):(\d+)/i);
            if (local) resolve('http://127.0.0.1:' + local[1] + '/');
        });
        shell.exec('WATCHPACK_POLLING=1000 HOST=127.0.0.1 npm run serve -- --host 127.0.0.1').then(result => {
            if (!closed) reject(new Error('开发服务退出，退出码 ' + result.code + '，请检查运行日志。'));
        }, reject);
    });
}

ui.activityLifecycle.on('all_activities_destroyed', () => {
    closed = true;
    if (shell) shell.exit(true);
    if (server) server.close();
    process.exit();
});
ui.setMainActivity(WebActivity);
