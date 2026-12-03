"nodejs";

// 用本机临时服务演示一次 HTTP GET。外网请求见「axios网络请求」。
const assert = require('assert').strict;
const http = require('http');
const { once } = require('events');

async function main() {
    const server = http.createServer((request, response) => {
        response.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' });
        response.end('你好，Node.js');
    });
    try {
        server.listen(0, '127.0.0.1');
        await once(server, 'listening');
        const address = 'http://127.0.0.1:' + server.address().port;
        const response = await new Promise((resolve, reject) => {
            const request = http.get(address, res => {
                let body = '';
                res.setEncoding('utf8');
                res.on('data', chunk => { body += chunk; });
                res.on('error', reject);
                res.on('end', () => resolve({ status: res.statusCode, body }));
            });
            request.on('error', reject);
            request.setTimeout(3000, () => request.destroy(new Error('HTTP 请求超时')));
        });
        assert.equal(response.status, 200);
        assert.equal(response.body, '你好，Node.js');
        console.log(JSON.stringify({ ok: true, ...response }));
    } finally {
        if (server.listening) server.close();
    }
}

main().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
