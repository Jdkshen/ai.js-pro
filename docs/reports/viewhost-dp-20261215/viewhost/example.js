/* 调用示例：起脚本并托管进浮窗（本地直调，不需要 MCP 服务）
 * 用法：把 target 改成你自己的脚本绝对路径（或从 argv[0] 传入）。
 * 运行前确认已授予本脚本「悬浮窗权限」；截图/无障碍/root 均不需要。 */
var vh = require("./api.js");

var target = (typeof argv !== "undefined" && argv && argv[0])
    ? String(argv[0])
    : "/storage/emulated/0/脚本/your-script/main.js";

if (!files.exists(target)) {
    toast("目标脚本不存在: " + target);
    log("请把 example.js 里的 target 改成实际脚本路径，或运行时传参: rhino example.js <脚本路径>");
    exit();
}
if (!vh.ensure()) {
    toast("viewhost 起不来：请检查悬浮窗权限/日志");
    log("ensure 失败：常见原因是未授予悬浮窗权限，或脚本引擎无法创建浮窗（不会自动帮你开权限）");
    exit();
}

/* 起脚本 + 托管（最多等 25 秒界面入册；wait 上限 120，总期限受预算限制） */
var r = vh.ask("launch", { file: target, host: true, wait: 25 }, 60000);
if (r && r.__err) {
    toast("launch 失败: " + r.__err);
    log("launch 失败: " + r.__err);
    exit();
}
if (!r || r.hosted !== true) {
    /* 预检拒绝（如 Compose 界面）/等待超时/未挂载都不是托管成功；如实报告原因，不假装成功 */
    var why = (r && (r.why || r.blocked)) || "未托管（详见 state/log）";
    toast("已启动但未托管: " + why);
    log("launch 未托管: " + why + "（可传 force:true 仅本次强制尝试，或改用 {op:\"start\"} 起真窗口）");
    exit();
}
toast("已托管: " + r.ui + " hosted=" + r.hosted);

/* 之后的操作示例（按需解开注释）：
vh.ask("state");                                   // 看状态/阶段/直连计数
vh.ask("query");                                   // 读控件树
vh.ask("tap", { text: "开始" });                   // 按文本点（默认只命中可见控件）
vh.ask("tap", { text: "开始", offscreen: true });  // 显式允许隐藏/离屏控件
// 弹窗打开时 text/坐标默认只作用于弹窗；要操作背景页请显式传 targetId/file
vh.ask("setText", { text: "备注", value: "abc" });  // 填输入框
var s = vh.ask("snap", { path: "/sdcard/a.png" });  // 零权限截图到文件（显式 png）
vh.ask("exit");                                     // 收服务（收到后先收尾再释放租约）
log("snap: " + JSON.stringify(s));
*/
