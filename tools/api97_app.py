"""Isolated app and scheduler probes. Only dispatch from MCP run_test."""
from __future__ import annotations

import json


def _iife(source, deferred=False):
    return ("(async " if deferred else "(") + "function(){" + source + "})()"


def _reject(expression, pattern, deferred=False):
    call = ("await " if deferred else "") + expression
    return _iife("try{" + call + ";return false}catch(x){return /" + pattern +
                 "/i.test(String(x))}", deferred), "negative"


def _task(engine, module, key, obj):
    defer = engine == "nodejs"
    call = obj + "." + key
    if key.startswith("add") and key.endswith("Task"):
        # Explicitly omit path. Even a future scheduler with a default path
        # should reject the deliberately invalid timing and action fields.
        return _reject(call + '({time:"bad-time",date:"bad-date",loopTimes:-1})',
                       r'path 不能为空|脚本的绝对路径', defer)
    if key in ("queryTimedTasks", "queryIntentTasks"):
        value = ("await " if defer else "") + call + '({path:files.path("nonexistent-97.js")})'
        return _iife("var q=" + value + ";return Array.isArray(q)?q.length===0:Number(q.size())===0",
                     defer), "negative"
    if key in ("removeIntentTask", "removeTimedTask"):
        # No user task can match a negative id. Also verify absence first.
        get = obj + ".get" + key[6:]
        prefix = "await " if defer else ""
        return _iife("return (" + prefix + get + "(-97))==null&&(" +
                     prefix + call + "(-97))===false", defer), "negative"


def _app(engine, access, key, obj):
    call = obj + "." + key
    if key in ("launchPackage", "launch", "launchApp"):
        # '/' and ':' cannot appear in a package. Use a nonce for labels.
        value = ('"AIjs:api97:"+Date.now()+":"+Math.random()' if key == "launchApp"
                 else '"invalid.package:/api97"')
        return call + "(" + value + ")===false", "negative"
    if key == "getPathFromUri":
        return _iife('var p=String(files.path("api97.txt"));return String(' +
                     call + '("file://"+p))===p'), "checked"
    if key == "getUriForFile":
        return _iife('var u=' + call + '(files.path("api97.txt"));return ' +
                     'String(u.getScheme())==="content"&&String(u.getLastPathSegment())==="api97.txt"'), "checked"
    if key in ("getInstalledPackages", "getInstalledApps"):
        if engine == "quickjs" and key == "getInstalledPackages" and access == "global":
            return _reject(call + '(Symbol("flags"))', "symbol.*number|number.*symbol")
        return _reject(call + '("bad-options")', r'应用查询选项必须是对象|expected.*object')
    if key in ("registerBroadcastReceiver", "unregisterBroadcastReceiver",
               "unregisterAllBroadcastReceivers"):
        if key == "unregisterAllBroadcastReceivers" and engine == "rhino":
            return  # Rhino receiver registry is process-wide.
        # Random private action, no broadcasts sent. Unregister even on failure.
        action = '"com.jdkshen.aijspro.api97."+Date.now()+"."+Math.floor(Math.random()*1e8)'
        action_code = ('var a=' + obj + ';var h=a.registerBroadcastReceiver(' + action +
                       ',function(){});try{if(!h)return false;')
        if key == "unregisterAllBroadcastReceivers":
            action_code += "a.unregisterAllBroadcastReceivers();return a.unregisterBroadcastReceiver(h)===false"
        else:
            action_code += "return a.unregisterBroadcastReceiver(h)===true&&a.unregisterBroadcastReceiver(h)===false"
        return _iife(action_code + "}finally{if(h)a.unregisterBroadcastReceiver(h)}"), "checked"
    if engine == "quickjs" and access == "require":
        if key == "viewFile":
            return _reject(call + '("unused",{fresh:2})', r'options\.fresh')
        if key == "startService":
            return _reject(call + '("api97-missing")', r'Service options must be an object', True)
        if key == "startActivity":
            return _reject(call + '("api97-missing")', r'No such activity: api97-missing', True)
        if key == "sendBroadcast":
            return _reject(call + '("api97-missing")', r'named inspector broadcasts', True)
    if key == "startActivity" and engine == "rhino":
        return _reject(call + '("api97-missing")', r'class api97-missing not found')
    if key == "viewFile" and engine == "nodejs":
        return _reject(call + '(files.path("unused"),{fresh:2})', r'options\.fresh')
    return _intent_preflight(engine, access, key, call)


def _intent_preflight(engine, access, key, call):
    # Validate arguments before any Activity, Service or broadcast dispatch.
    # No options point at an installed app, mailbox, website or user file.
    if key == "startActivity" and engine == "quickjs" and access == "global":
        return _reject('(function(){var e={};e.loop=e;' + call +
                       '({extras:e})})()', "circular reference|cyclic")
    if key in ("startActivity", "startService", "sendBroadcast"):
        if engine == "nodejs":
            return _reject(call + '({extras:{bad:{}}})', 'extras.*仅支持')
        if engine == "quickjs":
            return _reject(call + '({flags:[{}]})', 'Unknown Intent flag')
        return _reject(call + '({action:123})', 'indexOf')
    if key == "sendEmail":
        if engine == "nodejs":
            return _reject(call + r'({subject:"\ud800"})', "URI malformed")
        if engine == "quickjs":
            return _reject(call + '({email:["",1]})', "homogeneous primitive arrays")
        return _reject(call + '({email:{length:-1}})', 'NegativeArraySizeException|negative.*length')
    if key == "getTopActivity" or key == "getCurrentActivity":
        # The headless run_test process may not have any own Activity.
        own = ('String(a.packageName)==="com.jdkshen.aijspro"&&!!a.className'
               if engine == "quickjs" else
               'String(a.getPackageName())===String(context.getPackageName())')
        return _iife('var a=' + call + '();return a===null||(' + own + ')'), "checked"
    if engine == "rhino":
        if key in ("openUrl", "uninstall", "openAppSetting", "sendLocalBroadcastSync",
                   "setCurrentActivity", "setTopActivity"):
            # These are required Java arguments. The Rhino overload resolver
            # must reject a missing one before any invocation or UI dispatch.
            return _reject(call + '()', r"Can.t find method .*\." + key + r"\(\)")
        if key == "forScriptDisplay":
            return _iife('var a=app.forScriptDisplay(null);return a!==app&&'
                         'String(a.getClass().getName())==="com.stardust.autojs.runtime.api.AppUtils"'), "checked"
        if key in ("getInstalledApplicationList", "getInstalledPackageList"):
            return _reject(call + '("bad-flags")', 'Cannot convert.*int|Cannot find function.*List|Can.t find method.*List')
        if key == "editFile":
            return _reject(call + '(null)', 'path == null')
        if key == "viewFile":
            return _reject(call + '(files.path("unused"),{fresh:2})', r'options\.fresh')
    if engine == "nodejs":
        if key == "openUrl":
            return _reject(call + '("")', r'app\.openUrl 需要 url')
        if key == "editFile":
            return _reject(call + '(false)', 'path.*must be of type string')
    # Non-coercible values must be rejected before Android is invoked.
    invalid = '({toString:null,valueOf:null})'
    if engine == "quickjs" and key == "openAppSettings":
        return call + invalid + '===false', "negative"
    if ((engine == "quickjs" and key in ("editFile", "openAppSetting", "openUrl", "uninstall", "viewFile"))
            or (engine == "nodejs" and key in ("openAppSettings", "uninstall", "toast", "setClipboard"))):
        return _reject(call + invalid, 'toPrimitive|convert object to primitive|convert.*object.*string')


def _execution(engine, access, key, call):
    if key == "startFloatingController":
        return _reject(call + '(null)', 'path 必须是(?:非空)?字符串')
    if key not in ("execScript", "execAutoFile", "execScriptFile"):
        return
    if engine == "nodejs":
        if key == "execScript":
            return _reject(call + '("","")', 'name 必须是非空字符串')
        return _reject(call + '("")', 'path 必须是非空字符串')
    if engine == "quickjs" and access == "require":
        return _reject(call + '(files.path("unused.js"),{arguments:{bad:undefined}})',
                       'Execution arguments must be JSON serializable')
    start = call + ('("api97","",' if key == "execScript" else '(files.path("unused.js"),')
    if engine == "quickjs" and key != "execAutoFile":
        return _reject('(function(){var c={};c.args=c;' + start + 'c)})()', "circular reference|cyclic")
    return _reject(start + '{path:[{toString:null,valueOf:null}]})',
                   'Cannot find default value|toPrimitive|convert object to primitive|convert.*object.*string')


def _local_event(engine, key):
    # Only subscribe locally. Never call observeKey, observeTouch, etc.
    if key == "setKeyInterceptionEnabled" and engine == "quickjs":
        return _reject("events.setKeyInterceptionEnabled()", r"没有匹配参数的方法.*setKeyInterceptionEnabled\(0 个参数\)")
    if engine == "rhino" and key in ("onKeyEvent", "onNotification", "onToast", "onGesture",
                                     "setKeyInterceptionEnabled"):
        # Required arguments omitted so no real listener or interceptor can be installed.
        return _reject("events." + key + "()", r"Can.t find method .*\." + key + r"\(\)")
    if key == "broadcast" and engine == "quickjs":
        # Legacy QuickJS events.broadcast only calls events.emit on this engine,
        # unlike events.bus.emit or engines.broadcast (inter-engine dispatch).
        return _iife('var e=events,k="api97-"+Date.now(),n=0,f=function(x){n=x};'
                     'try{e.once(k,f);return e.broadcast(k,97)===true&&n===97&&!e.listenerCount(k)}'
                     'finally{e.removeListener(k,f)}'), "checked"
    if key == "cancelPendingEmitAsync":
        return _iife('var e=events;if(e.listenerCount("exit"))return false;'
                     'var n=0,f=function(){n++};try{e.on("exit",f);return e.emit("exit")===true&&'
                     'e.cancelPendingEmitAsync()===true&&n===0&&!e.cancelPendingEmitAsync()}'
                     'finally{e.removeListener("exit",f)}'), "checked"
    if key in ("stopObserving", "stopObservingFingerprintGesture"):
        # Stopping an idle observer must be safe and idempotent; a local event
        # should remain usable. Do not activate any system event subscribers.
        return _iife('var e=events,n=0,k="local-"+Date.now(),f=function(){n++};'
                     'try{e.once(k,f);e.' + key + '();e.' + key + '();'
                     'return e.emit(k)===true&&n===1&&!e.listenerCount(k)}'
                     'finally{e.removeListener(k,f)}'), "checked"
    if key == "isFingerprintGestureAvailable":
        return _iife('var b=events.isFingerprintGestureAvailable();return b===true||b===false'), "checked"
    if key == "setTouchEventTimeout":
        return _iife('var old=events.getTouchEventTimeout();try{events.setTouchEventTimeout(97);'
                     'return Number(events.getTouchEventTimeout())===97'
                     '}finally{events.setTouchEventTimeout(old)}'), "checked"
    if key == "removeAllTouchListeners":
        return _iife('var e=events,f=function(){};if(e.listenerCount("touch"))return false;'
                     'try{e.onTouch(f);if(Number(e.listenerCount("touch"))!==1)return false;'
                     'e.removeAllTouchListeners();return !e.listenerCount("touch")'
                     '}finally{e.removeListener("touch",f)}'), "checked"
    events = {"onKeyDown": "__key_down__#api97", "onKeyUp": "__key_up__#api97", "onTouch": "touch"}
    if engine == "quickjs":
        events.update({"onToast": "toast", "onNotification": "notification"})
    if key in events:
        args = '"api97",f' if key.startswith("onKey") else 'f'
        return _iife('var k="' + events[key] + '",e=events,n=0,f=function(x){n+=x};'
                     'if(e.listenerCount(k))return false;try{e.' + key + '(' + args + ');'
                     'if(Number(e.listenerCount(k))!==1)return false;e.emit(k,97);'
                     'e.removeListener(k,f);return n===97&&!e.listenerCount(k)'
                     '}finally{e.removeListener(k,f)}'), "checked"


def _storage(engine, access, module, key, obj):
    flat = engine == "nodejs" and access == "require" and key in ("get", "put", "remove", "clear")
    prefix = "node24.storage." if flat or module == "datastore" else "autojs.localstorage."
    ctx, file_type = {
        "nodejs": ("$autojs.androidContext", '$java.findClass("java.io.File")'),
        "quickjs": ("context", 'Java.type("java.io.File")'),
        "rhino": ("context", 'java.io.File'),
    }[engine]
    if module == "datastore":
        body = """var db=a.createDatastore(id);try{
            db.setSync("k",{n:97});return db.getSync("k").n===97;
        }finally{db.clearSync()}"""
    elif flat:
        check = {
            "get": 'a.get("k",id)==="probe"',
            "put": 'a.get("k",id)==="probe"',
            "remove": 'a.remove("k",id)===true&&a.get("k",id)==null',
            "clear": 'a.clear(id)===true&&a.get("k",id)==null',
        }[key]
        body = ('try{if(a.put("k","probe",id)!==true)return false;return ' +
                check + '}finally{a.clear(id)}')
    elif key in ("create", "remove", "removeStorage"):
        act = ('db.get("k").n===97' if key == "create" else
               '(a.' + key + '(id),!db.contains("k"))')
        body = ('var db=a.create(id);try{db.put("k",{n:97});return ' +
                act + '}finally{db.clear()}')
    else:
        return
    # Both LocalStorage and flat Node persist even when clear() was called.
    # Limit deletion to an unused, test-owned SharedPreferences name.
    code = (r'var d=String(files.cwd()).replace(/\/+$/,"").split("/").pop();'
            r'if(!/^mcp-test-\d+$/.test(d))throw Error("MCP test expected");'
            'var ctx=' + ctx + ',F=' + file_type + ',a=' + obj + ';'
            'var id=d+"-api97-"+Date.now()+"-"+Math.floor(Math.random()*1e9);'
            'var k="' + prefix + '"+id,p=String(ctx.getDataDir().getAbsolutePath())+"/shared_prefs/"+k+".xml";'
            'var f=new F(p),b=new F(p+".bak");'
            'if(f.exists()||b.exists()||String(f.getCanonicalPath())!==p)throw Error("unsafe storage name");'
            'try{' + body + '}finally{ctx.deleteSharedPreferences(k);'
            'if(f.exists()||b.exists())throw Error("storage cleanup failed "+k)}')
    return _iife(code), "checked"


def _node(module, key, obj):
    if module == "notification":
        if key in ("notify", "update"):
            return _reject(obj + "." + key + '("not-an-id",{})', "id 必须是数字")
        if key == "addAction":
            return _reject(obj + '.addAction(123456789,"test")', "需要先 notify")
        if key in ("on", "off"):
            return _iife('var n=' + obj + ',f=function(){};try{return n.on("click",f)===n&&'
                         'n.off("click",f)===n}finally{n.off("click",f)}'), "checked"
    if module in ("axios", "$autojs") and key in ("default", "axios", "Axios", "CancelToken"):
        if key == "CancelToken":
            return _iife('var a=' + obj + ',c=new a.CancelToken(function(f){f("probe")});'
                         'return a.isCancel(c.reason)&&c.reason.message==="probe"'), "checked"
        if key == "Axios":
            return _iife('var a=' + obj + ',x=new a.Axios({baseURL:"https://api.invalid"});'
                         'return x.getUri({url:"/v",params:{k:97}})==="https://api.invalid/v?k=97"'), "checked"
        return _iife('var a=' + obj + '.' + key + ',c=require("axios").CancelToken.source();'
                     'c.cancel("probe");try{await a({url:"http://127.0.0.1:1",cancelToken:c.token});'
                     'return false}catch(x){return require("axios").isCancel(x)&&x.message==="probe"}',
                     True), "checked"
    if module == "$autojs":
        if key == "toast":
            return _reject('$autojs.toast({toString:null,valueOf:null})', 'convert object to primitive')
        if key == "pollEvents":
            return _iife('var n=$autojs.pollEvents();return Number.isInteger(n)&&n>=0'), "checked"
        if key == "events":
            return _iife('var n=0,e=new $autojs.events();e.once("probe",function(x){n+=x});'
                         'e.emit("probe",97);e.emit("probe",1);return n===97'), "checked"
        if key == "stopRunning":
            return _iife('var a=$autojs,n=a.keepRunningCount(),t=a.keepRunning();try{'
                         'return a.keepRunningCount()===n+1&&a.stopRunning(t)===true&&a.keepRunningCount()===n'
                         '}finally{a.cancelKeepRunning(t)}'), "checked"
        if key == "registerModule":
            return _iife('var n="api97_"+Date.now()+"_"+Math.floor(Math.random()*1e8);'
                         '$autojs.registerModule(n,function(){return {v:97}});'
                         'return require(n).v===97'), "checked"
        if key in ("on", "off"):
            return _iife('var f=function(){},a=$autojs.on("probe97",f);try{'
                         'return $autojs.off("probe97",f)===undefined&&a()===undefined'
                         '}finally{$autojs.off("probe97",f)}'), "checked"
    if module in ("$java", "rhino"):
        if key == "install":
            return _iife('var a=require("rhino");return a.install()===a&&a.install()===a&&'
                         'String(java.lang.Integer.toHexString(97))==="61"'), "checked"
        if key == "defineClass":
            return _reject(obj + '.defineClass(null)', 'defineClass 需要具名 JS 类', True)
        if key == "setThreadMode":
            return _iife('var a=$java.boxInt(97);$java.setThreadMode(a,"current");'
                         'return Number(a.intValue())===97'), "checked"
        if key == "setDefaultThreadMode":
            return _reject('$java.setDefaultThreadMode($java.findClass("java.lang.String"),"bad-mode")',
                           "未知 Java 线程模式")
        if key == "implement":
            return _iife('var r=$java.findClass("java.lang.Runnable"),v=$java.implement(r,{run(){}});'
                         'return String(v.getClass().getInterfaces()[0].getName())==="java.lang.Runnable"'), "checked"
    if module == "handler_thread" and key == "HandlerThread":
        return _iife('var a=' + obj + ',t=new a.HandlerThread("probe97");try{'
                     'return t.javaObject.isAlive()&&String(t.looper.getThread().getName())==="probe97"'
                     '}finally{t.quit();t.javaObject.join(1000);if(t.javaObject.isAlive())throw Error("quit")}'
                     ), "checked"


def _more(engine, access, module, key, obj):
    if module in ("storages", "datastore"):
        return _storage(engine, access, module, key, obj)
    if module == "files" and key == "observe":
        return _iife(r'var d=String(files.cwd()).replace(/\/+$/,"");'
                     r'if(!/\/mcp-test-\d+$/.test(d))throw Error("MCP test expected");'
                     'var w=' + obj + '.observe(d);try{w.startWatching();if(!w.isWatching())return false;'
                     'w.stopWatching();return !w.isWatching()&&String(w.getPath())===d'
                     '}finally{if(w.isWatching())w.stopWatching()}'), "checked"
    if module == "plugins":
        if key in ("launch", "open") or (engine == "nodejs" and key in ("load", "info", "unload")):
            return _reject(obj + '.' + key + '("")', "必须是非空字符串")
        if key == "load":
            return _reject(obj + '.load("com.invalid.api97.nonexistent")', "NameNotFound|插件未安装|插件不存在")
    if module == "java_utils" and key == "bufferToByteArray":
        return _iife('var a=' + obj + '.bufferToByteArray([0,127,128,255]);'
                     'return Number(a[0])===0&&Number(a[1])===127&&Number(a[2])===-128&&Number(a[3])===-1'), "checked"
    if module == "web" and key == "ByteString":
        return 'String(web.ByteString.encodeUtf8("abc").hex())==="616263"', "checked"
    if engine == "nodejs":
        return _node(module, key, obj)


def _owned(engine, module, key, obj):
    # Only test timer/worker operations owned by this run_test instance.
    if module == "web" and key == "newInjectableWebView" and engine == "rhino":
        # Unattached WebView with no URL or page content.
        return ('ui.run(function(){var v=web.newInjectableWebView(context);try{'
                'return v.getParent()==null&&v.getSettings().getJavaScriptEnabled()===true&&'
                'String(v.getClass().getSimpleName())==="InjectableWebView"}finally{v.destroy()}})'), "checked"
    if module == "timers" and key == "newTimer":
        return _iife('var t=timers.newTimer(runtime);try{if(t.hasPendingCallbacks())return false;'
                     'var id=t.setTimeout(function(){},60000);return t.hasPendingCallbacks()&&'
                     'timers.clearTimeout(id)&&!t.hasPendingCallbacks()}finally{t.removeAllCallbacks()}'), "checked"
    if module == "timers" and key == "recycle":
        return _iife('if(timers.hasPendingCallbacks())return false;'
                     'var t=timers.newTimer(runtime);try{t.setTimeout(function(){},60000);'
                     'if(!t.hasPendingCallbacks())return false;timers.recycle();return !t.hasPendingCallbacks()'
                     '}finally{t.removeAllCallbacks()}'), "checked"
    if module == "threads" and key == "shutDownAll":
        if engine == "rhino":
            return _iife('var p=threads.pool({corePoolSize:0,maxPoolSize:1});'
                         'try{if(p.isShutdown())return false;threads.shutDownAll();return p.isShutdown()}'
                         'finally{p.shutdownNow()}'), "checked"
        wait = ('Atomics.wait(new Int32Array(new SharedArrayBuffer(4)),0,0,750)'
                if engine == "nodejs" else 'sleep(750)')
        return _iife('var t=' + obj + ',w=t.start(function(){' + wait + '});try{'
                     'if(!w.isAlive())return false;var count=t.shutDownAll();'
                     'return ' + ('count>=1&&' if engine == "nodejs" else '') +
                     'w.join(500)&&!w.isAlive()}finally{if(w.isAlive()){w.interrupt();w.join(1200)}}'), "checked"
    if module == "$notifications" and key == "build":
        # Build and inspect an in-memory Notification. Never call notify().
        return _iife('var n=$notifications.build({title:"api97",text:"local"}).build();'
                     'return String(n.extras.getCharSequence("android.title"))==="api97"&&'
                     'String(n.extras.getCharSequence("android.text"))==="local"'), "checked"
    if module == "plugins" and key == "unloadAll":
        # This plugin loader and registry are private to the current Node job.
        return _iife('var p=' + obj + ',missing="com.invalid.api97.noSuchPlugin";'
                     'if(p.unload(missing)!==false)return false;p.unloadAll();'
                     'return p.unload(missing)===false'), "negative"
    if module == "notification" and key == "cancel":
        return _reject(obj + '.cancel(Symbol("invalid-id"))', 'symbol.*number')


def _probe(engine, access, module, name):
    key = name.split(".")[-1]
    obj = module if access == "global" else "require(" + json.dumps(module) + ")"
    owned = _owned(engine, module, key, obj)
    if owned:
        return owned
    if module in ("work_manager", "timers", "$tasks"):
        return _task(engine, module, key, obj)
    if module == "app":
        return _app(engine, access, key, obj)
    if module == "engines":
        return _execution(engine, access, key, obj + "." + key)
    if module == "events":
        return _local_event(engine, key)
    if module == "web" and key == "newWebSocket":
        return _iife('try{web.newWebSocket("not-a-url");return false}catch(x){'
                     'if(/Expected URL scheme|无法创建 WebSocket|scheme.*https?|unexpected url.*not-a-url/i.test(String(x)))'
                     'return true;throw x}'), "negative"
    return _more(engine, access, module, key, obj)


def cases(inventory):
    for e, a, m, n in inventory:
        case = _probe(e, a, m, n)
        if case:
            yield e, a, n, *case
