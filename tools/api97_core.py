"""Standalone per-run checks. No UI, network, user files or persistent settings."""

NODE = {
    'Iterator':'Iterator.from([4,5]).next().value===4',
    'CryptoKey':'(async()=>{const k=await crypto.subtle.generateKey({name:"AES-GCM",length:128},false,["encrypt"]);return k instanceof CryptoKey && !k.extractable})()',
    'MessagePort':'(()=>{const c=new MessageChannel();try{return c.port1 instanceof MessagePort && c.port2!==c.port1}finally{c.port1.close();c.port2.close()}})()',
    'PerformanceEntry':'(()=>{let id="api97-mark";try{return performance.mark(id) instanceof PerformanceEntry}finally{performance.clearMarks(id)}})()',
    'PerformanceMeasure':'(()=>{let id="api97-measure";try{return performance.measure(id) instanceof PerformanceMeasure}finally{performance.clearMeasures(id)}})()',
    'PerformanceObserverEntryList':'(async()=>new Promise(resolve=>{const id="api97-watch";const ob=new PerformanceObserver(list=>{ob.disconnect();performance.clearMarks(id);resolve(list instanceof PerformanceObserverEntryList&&list.getEntriesByName(id).length===1)});ob.observe({type:"mark"});performance.mark(id)}))()',
    'PerformanceResourceTiming':'(()=>{const u="https://example.invalid/demo";try{let t=performance.markResourceTiming({startTime:1,endTime:2},u,"script",globalThis,"",{},200);return t instanceof PerformanceResourceTiming&&t.name===u}finally{performance.clearResourceTimings()}})()',
    'ReadableStreamBYOBRequest':'(async()=>{let ok=false;const s=new ReadableStream({type:"bytes",pull(c){const r=c.byobRequest;ok=r instanceof ReadableStreamBYOBRequest;r.view[0]=12;r.respond(1);c.close()}});return (await s.getReader({mode:"byob"}).read(new Uint8Array(1))).value[0]===12&&ok})()',
    'WebSocket':'(()=>{try{new WebSocket("ftp://example.invalid");return false}catch(e){return e.name==="SyntaxError"}})()',
    'java':'Number(java.lang.Integer.parseInt("97"))===97',
    'javax':'String(javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").getAlgorithm())==="AES/GCM/NoPadding"',
    'org':'Number(new org.json.JSONArray("[1,2]").length())===2',
    'android':'android.os.Process.myUid()>0',
    'androidx':'Number(androidx.core.view.ViewCompat.LAYOUT_DIRECTION_LTR)===0',
    'com':'String(com.google.android.material.button.MaterialButton.class.getName()).endsWith(".MaterialButton")',
    'net':'new net.lingala.zip4j.core.ZipFile("missing97.zip").isValidZipFile()===false',
    'console.context':'typeof console.context("probe97").log==="function"',
    'console.profile':'(()=>{console.profile("probe97");console.profileEnd("probe97");return true})()',
    'console.profileEnd':'(()=>{console.profile("probe98");console.profileEnd("probe98");return true})()',
    'power_manager.newWakeLock':'require("power_manager").newWakeLock(1,"api:probe").isHeld()===false',
    'shell.createShell':'(async()=>{const sh=require("shell").createShell({root:false});try{const r=await sh.exec("echo api97");return r.code===0&&r.result.trim()==="api97"}finally{await sh.exit()}})()',
    'shell.exec':'(async()=>{const r=await require("shell").exec("echo api97");return r.code===0&&r.result.trim()==="api97"})()',
    'shell.checkAccess':'(async()=>await require("shell").checkAccess("normal"))()',
    'shell.isRootAvailable':'(async()=>typeof (await require("shell").isRootAvailable())==="boolean")()',
    'shell.setDefaultShellOptions':'(()=>{const s=require("shell"),old=s.getDefaultShellOptions();try{s.setDefaultShellOptions({timeout:1500});return s.getDefaultShellOptions().timeout===1500}finally{s.setDefaultShellOptions(old)}})()',
}
for stream, kind in [('ReadableStream',''),('ReadableStream','bytes'),('WritableStream',''),('TransformStream','')]:
    name='ReadableByteStreamController' if kind else stream+'DefaultController'
    args=('type:"bytes",' if kind else '')+'start(c){ok=c instanceof '+name+'}'
    NODE[name]='(()=>{let ok=false;new '+stream+'({'+args+'});return ok})()'

COMMON={
    'console.trace':'(function(){console.trace("probe97");return true})()',
    'console.error':'(function(){console.error("expected-test-log97");return true})()',
    'err':'(function(){err("expected-test-err97");return true})()',
    'MutableOkHttp':'(function(){var c=new MutableOkHttp();c.setTimeout(5000);return Number(c.getTimeout())===5000})()',
    'Image':'(function(){var img=new Image(16,15);try{return Number(img.getWidth())===16&&Number(img.getHeight())===15}finally{img.recycle()}})()',
    'importClass':'(function(){importClass(java.util.concurrent.atomic.AtomicLong);return Number(new AtomicLong(9).incrementAndGet())===10})()',
    'importPackage':'(function(){importPackage(java.util.concurrent.atomic);return Number(new AtomicInteger(9).incrementAndGet())===10})()',
    'JavaAdapter':'(function(){var x=0;var r=new JavaAdapter(java.lang.Runnable,{run:function(){x++}});r.run();return x===1})()',
    'shell.isRootAvailable':'typeof shell.isRootAvailable()==="boolean"',
    'shell.checkAccess':'typeof shell.checkAccess("adb")==="boolean"',
    'shell.setDefaultOptions':'(function(){shell.setDefaultOptions({root:false});return String(shell("echo api97").result).trim()==="api97"})()',
}
RHINO={
    'Iterator':'String(Iterator({size:12},true).next())==="size"',
    'Script':'new Script("3+4")()===7',
    '$shell':'(function(){var r=$shell("echo api97",false);return r.code===0&&String(r.result).trim()==="api97"})()',
    'continuation.create':'(function(){var c=continuation.create();return !!c&&typeof c.resume==="function" && typeof c.await==="function"})()',
    'continuation.await':'(function(){try{continuation.await(42)}catch(e){return /cannot await/.test(String(e))}return false})()',
    'ColorMapping':'ColorMapping.singleton!=null',
    'JavaException':'(function(){try{java.lang.Integer.parseInt("x")}catch(e){return e instanceof JavaException}})()',
    'Module':'(function(){try{Module.require("./no-97-file.js")}catch(e){return /找不到模块|not found|does not exist/i.test(String(e))}return false})()',
}
QUICK={
    'Iterator':'[4,5][Symbol.iterator]() instanceof Iterator && [4,5][Symbol.iterator]().next().value===4',
    'LocalStorage':'new LocalStorage("api97-"+engines.myEngine().id).get("size",12)===12',
    'JavaAdapter':'(function(){var obj=new JavaAdapter(android.webkit.WebViewClient,{});return String(obj.getClass().getSuperclass().getName())==="android.webkit.WebViewClient"})()',
}
def cases(remaining):
    for e,a,m,n in remaining:
        # These namespaces are functions with empty bodies. Exercise the API via a real member.
        names={'images':'isWindowCaptureAvailable', 'plugins':'getDisplayInfo', 'yolo':'load', 'continuation':'create'}
        if m=='global' and n.lstrip('$') in names:
            ns=n.lstrip('$')
            verify={'images':'typeof obj.isWindowCaptureAvailable()==="boolean"',
                    'plugins':'obj.getDisplayInfo()==null',
                    'yolo':'typeof obj.isAvailable()==="boolean"',
                    'continuation':'typeof obj.create().resume==="function"'}
            expr='(function(obj){return obj()===undefined && '+verify[ns]+'})('+n+')'
            yield (e,a,n,expr,'namespace')
            continue
        tests = NODE if e=='nodejs' else RHINO if e=='rhino' else QUICK
        expr=tests.get(n,COMMON.get(n))
        if expr:
            yield (e,a,n,expr,'negative' if n in ('WebSocket','Module','continuation.await') else 'checked')
