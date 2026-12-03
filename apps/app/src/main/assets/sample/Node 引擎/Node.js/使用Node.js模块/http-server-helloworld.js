"nodejs";
// device-test: skip 打开浏览器并保持本机 HTTP 服务，停止脚本即可关闭。

const http = require('http');
const { openUrl } = require('app');

const server = http.createServer((request, response) => {
    response.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' });
    response.end('Hello, World!');
});
server.on('error', error => {
    console.error(error);
    process.exitCode = 1;
});
server.listen(0, '127.0.0.1', () => {
    const url = 'http://127.0.0.1:' + server.address().port;
    console.log('本机 HTTP 服务：' + url + '，停止脚本即可关闭。');
    openUrl(url);
});
