/** AI.js Pro embedded ViewHost service, private versioned client only.
 * The same-process native geometry backend preserves natural content size and attachment.
 * Control: ../client.js; never shares the original viewhost.* namespace.
 * Scope: explicit ScriptExecuteActivity / Dialog / Popup targets in :script.
 * Same-process native Android Views only; excludes Flutter, external apps, Surface/Compose.
 */
/* Embedded service: only the private client can create a session. */
var VH_CONFIG = JSON.parse(String(engines.myEngine().execArgv.viewhostConfig || "{}"));
if (!VH_CONFIG.sessionId || !/^aijs\.viewhost\.v1\.[a-zA-Z0-9-]+\.$/.test(VH_CONFIG.namespace))
    throw new Error("Missing or invalid embedded viewhost session");
/* 自定位：viewhost.js 与其他模块同在 lib/ 下 —— LIB_DIR 就是自身所在目录 */
var SELF_PATH = String(engines.myEngine().getSource());
var LIB_DIR = SELF_PATH.substring(0, SELF_PATH.lastIndexOf("/")) + "/";
var LIB_MODULES = ["core.js", "host.js", "commands.js", "ui.js", "integration.js", "runtime.js"];

function vhCheckStartupDeadline() {
    if(typeof VH_CONFIG.startDeadlineMs!=="number"||!isFinite(VH_CONFIG.startDeadlineMs)||Date.now()>=VH_CONFIG.startDeadlineMs) {
        var expired=new Error("Request expired before ViewHost window creation");expired.viewhostCode="REQUEST_EXPIRED";throw expired;
    }
    var active=JSON.parse(String(java.lang.System.getProperty("aijs.viewhost.v1.active")||"null"));
    if(!active || active.sessionId!==VH_CONFIG.sessionId || active.generation!==VH_CONFIG.generation)
        throw new Error("ViewHost reservation revoked");
}
try {
vhCheckStartupDeadline();
(function loadModules() {
    for (var i = 0; i < LIB_MODULES.length; i++) {
        var f = LIB_DIR + LIB_MODULES[i];
        var code = files.read(f);
        try {
            (0, eval)(code);   // 间接 eval = 全局作用域执行
        } catch (e) {
            var wrapped=new Error("[viewhost] 模块加载失败: " + LIB_MODULES[i] + " → " + e);wrapped.viewhostCode=e.viewhostCode;throw wrapped;
        }
    }
})();
} catch (startupError) {
    try {
        var raw=String(java.lang.System.getProperty("aijs.viewhost.v1.active")||"");
        var r=JSON.parse(raw||"null");
        if(r && r.sessionId===VH_CONFIG.sessionId && r.generation===VH_CONFIG.generation) {
            java.lang.System.setProperty(VH_CONFIG.namespace+"terminal", JSON.stringify({closed:true,restored:false,
                lifecycle:"CLOSED",generation:VH_CONFIG.generation,startFailure:String(startupError),startFailureCode:startupError.viewhostCode||"SERVICE_START_FAILED",at:Date.now()}));
            java.lang.System.getProperties().remove("aijs.viewhost.v1.active",raw);
        }
        if(typeof win!=="undefined")ui.post(function(){win.close();});
    } catch(cleanupError){}
    throw startupError;
}
