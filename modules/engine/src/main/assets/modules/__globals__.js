
module.exports = function(runtime, global){
    global.toast = function(text){
        runtime.toast(text);
    }

    global.toastLog = function(text){
        runtime.toast(text);
        global.log(text);
    }

    global.sleep = function(t) {
        if(ui.isUiThread()){
            throw new Error("不能在ui线程执行阻塞操作，请使用setTimeout代替");
        }
        runtime.sleep(t);
    }

    global.isStopped = function(){
        return runtime.isStopped();
    }

    global.isShuttingDown = global.isStopped;

    global.notStopped = function(){
        return !isStopped();
    }

    global.isRunning = global.notStopped;

    global.exit = runtime.exit.bind(runtime);

    global.stop = global.exit;

    global.setClip = function(text){
        runtime.setClip(text);
    }

    global.getClip = function(text){
       return runtime.getClip();
    }

    global.currentPackage = function(){
        var target = runtime.getScriptDisplay();
        if (target) return String(target.foreground(runtime.getUiHandler().getContext(), false));
        global.auto();
        return runtime.info.getLatestPackage();
    }

    global.currentActivity = function(){
        var target = runtime.getScriptDisplay();
        if (target) return String(target.foreground(runtime.getUiHandler().getContext(), true));
        global.auto();
        return runtime.info.getLatestActivity();
    }

    global.waitForActivity = function(activity, period){
        ensureNonUiThread();
        period = period || 200;
        while(global.currentActivity() != activity){
            sleep(period);
        }
    }

    global.waitForPackage = function(packageName, period){
        ensureNonUiThread();
        period = period || 200;
        while(global.currentPackage() != packageName){
            sleep(period);
        }
    }

    function ensureNonUiThread() {
        if(ui.isUiThread()){
            throw new Error("不能在ui线程执行阻塞操作，请在子线程或子脚本执行，或者使用setInterval循环检测当前activity和package");
        }
    }

    global.random = function(min, max){
        if(arguments.length == 0){
            return Math.random();
        }
        return Math.floor(Math.random() * (max - min + 1)) + min;
    }

    global.setScreenMetrics = runtime.setScreenMetrics.bind(runtime);

    // task-79 片3 补漏（Lead 在 app 版与打包版真机都抓到）：`runtime.putProperty("sjbc", …)` 只写进
    // ScriptRuntime.mProperties，**既不是 JavaBean 属性也不是脚本全局**（真机实测 `typeof sjbc`/`runtime.sjbc`
    // 都是 undefined，而 `runtime.getProperty('sjbc')` 能拿到对象）⇒ 这里用**既有公共方法**把它读出来挂成全局。
    // 只读入口，不改任何既有行为；老引擎没有该属性时保持 undefined。
    if (!global.sjbc && runtime.getProperty) {
        try {
            var sjbcApi = runtime.getProperty("sjbc");
            if (sjbcApi) {
                global.sjbc = sjbcApi;
            }
        } catch (e) {
            console.warn("sjbc 入口不可用：" + e);
        }
    }

    global.requiresApi = runtime.requiresApi.bind(runtime);
    global.requiresAutojsVersion = function(version){
        if(typeof(version) == 'number'){
            if(compare(version, app.autojs.versionCode) > 0){
                throw new Error("需要AI.js Pro版本号" + version + "以上才能运行");
            }
        }else{
            if(compareVersion(version, app.autojs.versionName) > 0){
                throw new Error("需要AI.js Pro版本" + version + "以上才能运行");
            }
        }
    }

    var buildTypes = {
        release: 100,
        beta: 50,
        alpha: 0
    }

    function compareVersion(v1, v2){
        v1 = parseVersion(v1);
        v2 = parseVersion(v2);
        log(v1, v2);
        return v1.major != v2.major ? compare(v1.major, v2.major) :
               v1.minor != v2.minor ? compare(v1.minor, v2.minor) :
               v1.revision != v2.revision ? compare(v1.revision, v2.revision) :
               v1.buildType != v2.buildType ? compare(v1.buildType, v2.buildType) :
               compare(v1.build, v2.build);
    }

    function compare(a, b){
        return a > b ? 1 :
               a < b ? -1:
               0;
    }

    function parseVersion(v){
        var m = /(\d+)\.(\d+)\.(\d+)[ ]?(Alpha|Beta)?(\d*)/.exec(v);
        if(!m){
            throw new Error("版本格式不合法: " + v);
        }
        return {
            major: parseInt(m[1]),
            minor: parseInt(m[2]),
            revision: parseInt(m[3]),
            buildType: buildType(m[4]),
            build: m[5] ? parseInt(m[5]) : 1
        };
    }

    function buildType(str){
        if(str == 'Alpha'){
            return buildTypes.alpha;
        }
        if(str == 'Beta'){
            return buildTypes.beta;
        }
        return buildTypes.release;
    }


}