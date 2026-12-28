"quickjs";
// Files / Http / Timers 测试
// 用途：文件读写、网络请求与定时器的组合验证
// 前置：网络可用
// 覆盖：http / files / timers

console.log("QUICKJS_ENGINE", __engine__);

// ---- timers ----
let ticks = 0;
const intervalId = setInterval(function () {
    ticks++;
    console.info("QUICKJS_TIMER_TICK", ticks);
}, 250);

setTimeout(function () {
    clearInterval(intervalId);
    if (ticks < 1) throw new Error("定时器未触发");
    console.log("QUICKJS_TIMER_OK", ticks);
    toast("定时器测试完成：共 " + ticks + " 次");
}, 1100);

// ---- files ----
const fileName = "quickjs_io_test_" + Date.now() + ".txt";
const file = files.join(files.cwd(), fileName);
const first = "AI.js Pro QuickJS files 桥接\n";
const second = "第二行\n";
if (!files.create(file)) throw new Error("未创建测试文件：" + file);
try {
    files.write(file, first);
    files.append(file, second);
    const readBack = files.read(file);
    if (readBack !== first + second || !files.isFile(file)) throw new Error("文件读写校验失败");
    console.log("QUICKJS_FILES_OK", readBack);
    if (files.listDir(".").indexOf(fileName) < 0) throw new Error("目录中未找到测试文件");
    console.log("QUICKJS_LISTDIR_OK", fileName);
} finally {
    files.remove(file);
}
if (files.exists(file)) throw new Error("临时文件删除失败：" + file);
console.log("QUICKJS_REMOVE_OK", true);

// ---- http ----
try {
    const response = http.get("https://www.baidu.com/", {
        headers: { "User-Agent": "AI.jsPro-QuickJS" }
    });
    if (response.statusCode < 200 || response.statusCode >= 300) throw new Error('HTTP ' + response.statusCode);
    console.log("QUICKJS_HTTP_OK", response.statusCode, response.body.contentType,
        response.body.string.substring(0, 40));
} catch (error) {
    console.error("QUICKJS_HTTP_FAIL", error.message);
}

try {
    const json = http.postJson("https://httpbin.org/post", { hello: "QuickJS" });
    if (json.statusCode < 200 || json.statusCode >= 300) throw new Error('HTTP ' + json.statusCode);
    console.log("QUICKJS_HTTP_JSON_OK", json.statusCode, json.body.json().data);
} catch (error) {
    console.error("QUICKJS_HTTP_JSON_FAIL", error.message);
}

"done";
