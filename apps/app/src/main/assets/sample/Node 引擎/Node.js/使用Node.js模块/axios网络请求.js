"nodejs";

// AI.js Pro 内置 axios。这里只输出响应摘要，避免把整个响应对象写入日志。
const axios = require('axios');
const fs = require('fs');
const path = require('path');
const pipeline = require('stream/promises').pipeline;

async function main() {
    // Get请求并打印，文档 https://axios-http.com/docs/example
    const page = await axios.get('https://www.baidu.com', { timeout: 15000 });
    console.log('页面状态', page.status, String(page.data).slice(0, 100));

    // Get请求并下载到本地
    {
        const response = await axios.get('https://www.qq.com', {
            responseType: 'stream', timeout: 15000
        });
        const output = path.join(__dirname, 'qq-' + Date.now() + '.html');
        await pipeline(response.data, fs.createWriteStream(output, { flags: "wx" }));
        console.log('下载完成:', output);
    }


    // Post请求
    {
        // 文档 https://axios-http.com/docs/post_example
        const res = await axios.post('https://httpbin.org/post', {
            hello: 'world',
            version: 1,
        }, { timeout: 15000 });
        console.log('提交状态', res.status, res.data && res.data.json);
    }
}

main().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
