"""Isolated API checks. No real overlay, media projection, or device settings."""
import json


def _call(expr, expected="v===undefined", *, asynchronous=False):
    test = "function(v){return " + expected + "}"
    if asynchronous:
        return "/*async*/Promise.resolve().then(function(){return " + expr + "}).then(" + test + ")"
    return "(" + test + ")(" + expr + ")"


def _reject(expr, pattern, *, asynchronous=False):
    predicate = "/" + pattern + "/i.test(String(x))"
    if asynchronous:
        return ("/*async*/Promise.resolve().then(function(){return " + expr +
                "}).then(function(){return false},function(x){return " + predicate + "})")
    return "(function(){try{" + expr + ";return false}catch(x){return " + predicate + "}})()"


def _opencv(key):
    asynchronous = key.endswith("Async")
    method = key.removesuffix("Async")
    api = "opencv." + key

    # Point/Vec are dimensionless bases. Exercise dimensions and inherited methods.
    if method in ("Point", "Vec"):
        return (_call("new " + api + "2(3,4)", "v instanceof " + api +
                      "&&v.at(0)===3&&v.at(1)===4&&v.norm()===5"), "checked")
    if method in ("OCRHMMClassifier", "OCRHMMDecoder"):
        return _reject("new " + api + "(null)", "需要 OCRHMMClassifier"), "negative"
    if method.startswith("loadOCRHMMClassifier"):
        return _reject(api + "('')", "OpenCV 需要文件路径", asynchronous=asynchronous), "negative"
    if method in ("imshow", "imshowWait"):
        return _reject(api + "('',null)", "窗口名需要非空字符串", asynchronous=asynchronous), "negative"
    if method == "moveWindow":
        return _reject(api + "('api97missing',1,1)", "窗口不存在", asynchronous=asynchronous), "negative"
    if method in ("waitKey", "waitKeyEx"):
        return _call(api + "(2)", "v===-1", asynchronous=asynchronous), "checked"
    if method in ("destroyWindow", "destroyAllWindows"):
        # The execution owns no windows. Exercise documented idempotent cleanup.
        args = "'api97missing'" if method == "destroyWindow" else ""
        return _call(api + "(" + args + ")", asynchronous=asynchronous), "checked"
    if method == "setNumThreads":
        # Invalid int fails in JS, before the process-wide native setter.
        return _reject(api + "(0.5)", "32 位整数", asynchronous=asynchronous), "negative"
    if method == "dangerousEnableCustomMatAllocator":
        # The native allocator is reference-counted. Release only the lease acquired
        # here, leaving any accounting owners in the process untouched.
        check = ("function(ok){var m;try{if(!ok||!opencv.isCustomMatAllocatorEnabled())return false;"
                 "var before=opencv.getMemMetrics();m=new opencv.Mat(5,7,opencv.CV_8UC1,3);"
                 "return m.at(4,6)===3&&opencv.getMemMetrics().NumAllocations>before.NumAllocations}"
                 "finally{try{if(m)m.release()}finally{opencv.dangerousDisableCustomMatAllocator()}}}")
        if asynchronous:
            return "/*async*/"+api+"().then("+check+")", "checked"
        return "("+check+")("+api+"())", "checked"
    if method == "dangerousDisableCustomMatAllocator":
        # Disabling without a lease never releases an allocator owned by another script.
        return _call(api + "()", "v===!opencv.isCustomMatAllocatorEnabled()", asynchronous=asynchronous), "checked"


def _capture(engine, module, key, obj):
    api = obj + "." + key
    if module == "media_projection":
        if key in ("ImageUnavailableError", "ScreenCaptureRequestError", "ScreenCapturer"):
            api = "(" + api + ")"
        if key in ("ImageUnavailableError", "ScreenCaptureRequestError"):
            return _call("new " + api + "('probe')", "v instanceof Error&&v.name==='" + key + "'&&v.message==='probe'"), "checked"
        if key == "ScreenCapturer":
            if engine == "nodejs":
                # Never stop another task's projection. Constructor does not request one.
                return _call("new " + api + "()", "v.isStopped()===false"), "checked"
            return _call("new " + api + "()", "(function(){try{return v.latestImageOrNull()===null}finally{v.stop()}})()"), "checked"
        if engine == "quickjs" and key == "requestScreenCapture":
            return _reject(api+"({orientation:-1})", "Invalid screen orientation", asynchronous=True), "negative"
        if engine == "nodejs" and key in ("requestScreenCapture", "captureScreen"):
            return _reject(api + "({width:20})", "width.*height", asynchronous=True), "negative"
    if key == "openFrameStream":
        return _reject(api + "({displayId:-5})", "VD_INVALID_DISPLAY|Invalid virtual displayId", asynchronous=engine=="nodejs"), "negative"
    if key == "captureIndependent":
        return _reject(api + "({waitMs:-2})", "waitMs.*1", asynchronous=True), "negative"
    if key == "captureWindow":
        return _reject(api + "({windowId:-3})", "windowId.*nonnegative", asynchronous=False), "negative"
    if key == "captureScreen":
        if engine == "quickjs":
            return _reject(api + "(-1)", "fast size must be"), "negative"
        return _reject(api + "({fresh:'bad'})", "fresh.*布尔"), "negative"
    if key in ("requestScreenCapture", "requestScreenCaptureAsync"):
        if engine == "nodejs":
            return _reject(api + "({async:true})", "不支持 async"), "negative"
        if engine == "quickjs":
            return _reject(api + "({mode:'auto',async:true})", "async 截图流暂不支持", asynchronous=key.endswith("Async")), "negative"


_IMAGE = "'iVBORw0KGgoAAAANSUhEUgAAAAYAAAAGCAIAAABvrngfAAAAFElEQVR4nGP4z8DAAMZwBpSklRAA/Ncj3V5Ars0AAAAASUVORK5CYII='"
_BASE = "images.fromBase64(" + _IMAGE + ")"


def _owned(path_suffix, body):
    guard = (r"""(function(){var w=String(files.cwd()).replace(/\/+$/,'');
if(!/^\/.+\/mcp-test-\d+$/.test(w)||/\/\.\.?\//.test(w))throw Error('test directory required');
var F=typeof $java!=='undefined'&&typeof $java.findClass==='function'?$java.findClass('java.io.File'):
typeof Java!=='undefined'&&typeof Java.type==='function'?Java.type('java.io.File'):java.io.File;
var d=String(new F(w).getCanonicalPath());
if(d.slice(d.lastIndexOf('/'))!==w.slice(w.lastIndexOf('/')))throw Error('test directory changed');
var p=d+'/api97-'+Date.now()+'-'+Math.floor(Math.random()*1e9)+'""" + path_suffix +
             "';var f=new F(p);")
    if path_suffix == ".nnue":
        # The missing-file case has no owned output. Never unlink a subsequent file.
        return guard+"if(f.exists())throw Error('collision');"+body+"})()"
    return (guard+"if(!f.createNewFile())throw Error('collision');try{"+body+
            "}finally{if(f.exists()&&(String(f.getCanonicalPath())!==p||!f.isFile()||!f['delete']()))"
            "throw Error('fixture cleanup failed '+p)}})()")


def _extra(engine, module, key, obj):
    if module == "crypto":
        # Test-only deterministic input, never used for stored data or communication.
        if key in ("encrypt", "decrypt"):
            return ("""(function(){
var key=new crypto.Key('unit-test-16byte'),algorithm='AES/CBC/PKCS5Padding',iv='test-only-vector';
var cipher=crypto.encrypt('Roundtrip-97',key,algorithm,{iv:iv,output:'base64'});
return typeof String(cipher)==='string'&&String(cipher).length===24&&
String(crypto.decrypt(String(cipher),key,algorithm,{iv:iv,input:'base64',output:'string'}))==='Roundtrip-97'})()""", "checked")
        if key == "generateKeyPair":
            return ("""(function(){var p=crypto.generateKeyPair('RSA',2048);
return p.publicKey!=null&&p.privateKey!=null&&p.publicKey!==p.privateKey})()""", "checked")
    if module == "colors" and key == "mapping":
        return ("(function(){var i="+_BASE+";try{var m=new colors.mapping();try{m.reset(i);"
                "var p=m.findColor('#ff0000');return !!p&&Number(p.x)>=0&&Number(p.x)<6}"
                "finally{m.recycle()}}finally{i.recycle()}})()", "checked")
    if module == 'sqlite' and key == 'open':
        return _owned(".db", """var db=sqlite.open(p,{version:1});
try{db.exec('CREATE TABLE t(n INTEGER)');db.exec('INSERT INTO t VALUES(97)');}
finally{db.close()}
var db2=sqlite.open(p,{version:1});
try{return Number(db2.select('SELECT n FROM t WHERE n=97').rows.length)===1}
finally{db2.close()}"""), "checked"
    if module == "device" and key == "OS":
        return ("(function(D){var v=new D.OS();return v instanceof D.OS&&D.OS.sdkVersionCode>20&&!!D.OS.sdkName})("+obj+")", "checked")
    if module == "sensors" and engine != "nodejs":
        if key == "on" and engine == "rhino":
            return None
        if key in ("on", "unregister", "unregisterAll", "register"):
            start = "sensors.on('accelerometer',function(){},200000)" if key == "on" else "sensors.register('accelerometer',200000)"
            verify = "sensors.unregister(s)" + ("===true" if engine == "quickjs" else "===undefined")
            if key == "unregisterAll":
                verify = "sensors.unregisterAll()===undefined"
            return ("(function(){var s="+start+";try{return !!s&&"+verify+"}finally{sensors.unregisterAll()}})()", "checked")
        if key == "setMaxListeners":
            return ("(function(){var n=sensors.getMaxListeners();try{sensors.setMaxListeners(19);return sensors.getMaxListeners()===19}"
                    "finally{sensors.setMaxListeners(n)}})()", "checked")
        if key == "cancelPendingEmitAsync":
            return "sensors.cancelPendingEmitAsync()===false", "negative"
    if module == "media" and key == "MediaPlayer":
        return ("(function(m){var x=new m.MediaPlayer();try{x.reset();return x instanceof m.MediaPlayer}finally{x.release()}})(" + obj + ")", "checked")
    if module == "ocr":
        if key == "OCRResult":
            return ("(async function(m){var v=new m.OCRResult(null,null,'text',0.75,0,0);"
                    "return v.text==='text'&&v.confidence===0.75&&await v.click()===false})("+obj+")", "checked")
        if key in ("create", "createOCR"):
            async_call = engine=="nodejs"
            aw = 'await ' if async_call else ''
            return ("("+("async "if async_call else "")+"function(m){var s="+aw+"m."+key+
                    "({backend:'mlkit'});try{if(s.isReleased())return false}finally{"+aw+
                    "s.release()}return !!s.isReleased()})("+obj+")", "checked")
    if module == "yolo" and key in ("create","load","Detector"):
        # Restore the OpenCV CPU-thread preference if the YOLO loader updated it.
        loader = "load" if key == "Detector" else key
        check = "d instanceof y.Detector&&" if key == "Detector" else ""
        return ("(function(y){var count=opencv.getNumThreads(),d,im;try{d=y."+loader+
                "({model:'asset://sample/QuickJS 引擎/YOLO目标检测/DNN/models/yolo26_160.onnx',"
                "inputSize:160,threads:Math.min(8,Math.max(1,count)),labels:[]});"
                "im="+_BASE+";var matches=d.detect(im);return "+check+"Array.isArray(matches)&&!d.isClosed()}"
                "finally{try{if(im)im.recycle();if(d)d.close()}finally{if(opencv.getNumThreads()!==count)"
                "opencv.setNumThreads(count)}}})("+obj+")", "checked")
    if module in ("image","images") and key == "Image":
        fun = "m.decodeImageSync("+_IMAGE+",'base64')" if module=="image" else "m.fromBase64("+_IMAGE+")"
        return ("(function(m){var i="+fun+";try{return i instanceof m.Image&&Number(i.width)===6}"
                "finally{i.recycle()}})("+obj+")", "checked")
    if module == "image" and key in ("ImageFeatures","ImageFeaturesImpl"):
        import re
        from pathlib import Path
        source = json.loads(Path(__file__).with_name("api_media_extra_cases.json").read_text(encoding="utf8"))
        test = next(item['test'] for item in source if item['name']=='image.matchFeaturesSync')
        image = re.search(r'decodeImageSync\("([a-zA-Z0-9+/=]+)"',test).group(1)
        return ("(function(m){var i=m.decodeImageSync('"+image+"','base64');try{"
                "var f=i.detectAndComputeFeaturesSync();try{return f instanceof m."+key+"&&f.getCount()>0}"
                "finally{f.recycle()}}finally{i.recycle()}})("+obj+")", "checked")
    if module == "images" and key == "readPixels" and engine=="quickjs":
        return _owned(".png", "var i="+_BASE+";try{images.save(i,p,'png',100);var r=images.readPixels(p);"
                      "return r.width===6&&r.height===6&&r.data.length===36}finally{i.recycle()}"), "checked"
    if module == "images" and key == "readRaw" and engine=="quickjs":
        return _owned(".raw", """files.write(p,'0123456789abcdef');var i=images.readRaw(p,2,2);
try{return Number(i.width)===2&&Number(i.height)===2}finally{i.recycle()}"""), "checked"


def _audio(engine, key, obj):
    if key == "scanFile" and engine == "nodejs":
        return _reject(obj+".scanFile('')", "scanFile 需要文件路径"), "negative"
    if key not in ("playMusic", "playSound", "pauseMusic", "resumeMusic", "stopMusic",
                   "stopSound", "musicSeekTo", "seekToMusic", "scanMusic", "scanAudio", "recycle"):
        return None
    # One second of silent 16-bit mono PCM. Keep the native player at zero gain
    # as well. The device's system stream volumes and media library are untouched.
    import struct
    header = struct.pack("<4sI4s4sIHHIIHH4sI", b"RIFF", 16420, b"WAVE", b"fmt ",
                         16, 1, 1, 8192, 16384, 2, 16, b"data", 16384)
    node = engine == "nodejs"
    buffer = {
        "nodejs": "Buffer.alloc(16428)",
        "quickjs": "new Uint8Array(16428)",
        "rhino": "java.lang.reflect.Array.newInstance(java.lang.Byte.TYPE,16428)"
    }[engine]
    write = "require('node:fs').writeFileSync(p,b);" if node else "files.writeBytes(p,b);"
    body = ("var m="+obj+",b="+buffer+",head="+json.dumps(list(header))+
            ";for(var j=0;j<head.length;j++)b[j]=head[j];"+write)
    if key in ("scanMusic", "scanAudio"):
        return _owned(".wav", body+"return m."+key+"({dir:d,limit:10}).some(function(row){"
                      "return row.path===p&&row.size===16428})"), "checked"
    play = ("m.playMusic(p,{volume:0,looping:true})" if node and key!="playSound" else
            "m."+("playSound" if key=="playSound" else "playMusic")+"(p,0,true)")
    body += ("var stopped=false;try{var handle="+play+";"
             "if(!m.isMusicPlaying()||Math.abs(m.getMusicDuration()-1000)>10)return false;")
    if key in ("playMusic", "playSound"):
        body += {"rhino":"return handle===undefined", "quickjs":"return handle===true",
                 "nodejs":"return handle.isPlaying()===true"}[engine]
    elif key == "recycle":
        body += ("m.recycle();m.recycle();if(m.isMusicPlaying()||m.getMusicDuration()!==0)return false;"
                 "m.playMusic(p,0,true);return m.isMusicPlaying()")
    elif key in ("stopMusic","stopSound"):
        body += "var ret=m."+key+"();stopped=true;return !m.isMusicPlaying()&&ret==="+("true" if node else "undefined")
    else:
        body += "m.pauseMusic();if(m.isMusicPlaying())return false;"
        if key == "pauseMusic":
            body += "return true"
        elif key == "resumeMusic":
            body += "m.resumeMusic();return m.isMusicPlaying()"
        else:
            body += "m."+key+"(500);"
            if node:
                body += "await new Promise(function(done){setTimeout(done,80)});var pos=m.getMusicPosition();"
            else:
                body += "sleep(80);var pos=m.getMusicCurrentPosition();"
            body += "return pos>=400&&pos<=600"
    test = _owned(".wav", body+"}finally{if(!stopped)m.stopMusic()}")
    if node and key=="seekToMusic":
        test = test.replace("(function(){","(async function(){",1)
    return test, "checked"


def _further(engine, module, key, obj):
    if module == "media":
        return _audio(engine, key, obj)
    if module == "images" and key == "useSharedScreenCapture":
        return _reject(obj+".useSharedScreenCapture('')","需要有效的共享截图凭据"), "negative"
    if module == "images" and key == "load" and engine == "rhino":
        return obj+".load('not-a-url')===null", "negative"
    if module == "image" and key == "loadImage":
        if engine == "quickjs":
            return _call(obj+".loadImage('data:image/png;base64,'+"+_IMAGE+")",
                         "(function(){try{return v.width===6&&v.height===6}finally{v.recycle()}})()",
                         asynchronous=True), "checked"
        if engine == "nodejs":
            test = _owned(".png", "require('node:fs').writeFileSync(p,Buffer.from("+_IMAGE+",'base64'));"
                          "var v=await "+obj+".loadImage(p);try{return v.width===6&&v.height===6}"
                          "finally{v.recycle()}")
            return test.replace("(function(){","(async function(){",1), "checked"
    if module == "pikafish":
        # Invalid inputs are rejected before any process-wide engine can be started.
        if key == "start":
            return _owned(".nnue", "var v=pikafish.start({evalFile:p,threads:1,hashMb:16});"
                          "return v.ok===false&&/找不到.*nnue|Pikafish 原生库不可用/.test(v.error)"), "negative"
        if key in ("analyze","analyzePosition"):
            reason = "无效 FEN" if key=="analyze" else "无效的 Pikafish 局面历史命令"
            return _call("pikafish."+key+"('bad',20,100)","v.ok===false&&/"+reason+
                         "|Pikafish 原生库不可用/.test(v.error)"), "negative"


def _device(engine, module, key):
    # Each engine owns its own Device instance. Hold only a timed PARTIAL_WAKE_LOCK
    # (no screen wake), release it immediately, and verify screen state is stable.
    if module=="device" and key in ("keepAwake", "cancelKeepingAwake"):
        return ("""(function(){var before=device.isScreenOn(),acquired,released;
try{acquired=device.keepAwake(1,100)}finally{released=device.cancelKeepingAwake()}
return acquired==null&&released==null&&before===device.isScreenOn()})()""", "checked")
    # Only Java methods dispatched with exact argument-count checking are safe here.
    # Require the specific overload error, including the intended class and method.
    # A negative case never indicates that a real setting was written or an ID read.
    if module=="device":
        if engine=="quickjs" and key=="getIMEI":
            # Never call a device identifier API on a phone that can actually read it.
            return ("(function(){if(context.checkSelfPermission('android.permission.READ_PHONE_STATE')!==-1)"
                    "throw Error('requires a device without READ_PHONE_STATE');"
                    "var v=device.getIMEI();return v===null||v==='';})()", "negative")
        if engine=="quickjs" and key=="keepScreenOn":
            # JS_ToInt32 rejects symbols before calling the Android wake-lock helper.
            return _reject("device.keepScreenOn(Symbol('bad'))",
                           r"device\.keepScreenOn\(timeout\) requires a number"), "negative"
        if engine=="quickjs" and key in ("vibrate","cancelVibration","wakeUp"):
            return None
        if key in ("setBrightness","setBrightnessMode","setMusicVolume","setAlarmVolume",
                   "setNotificationVolume","vibrate"):
            args = ""
        elif key in ("getAndroidId","getMacAddress","getIMEI","cancelVibration",
                     "wakeUp","wakeUpIfNeeded","keepScreenDim","keepScreenOn"):
            args = "'bad','arity'"
        else:
            return None
        java_class = "Device"
    elif module=="media" and engine=="rhino" and key in (
        "setVolume", "scanFile", "onScanCompleted", "onMediaScannerConnected"
    ):
        args = "'bad'" if key=="onMediaScannerConnected" else ""
        java_class = "Media"
    else:
        return None
    reason = {"nodejs":"找不到方法 ", "quickjs":"没有匹配参数的方法：",
              "rhino":r"Can't find method "}[engine]
    return _reject(module+"."+key+"("+args+")", reason+r".*\b"+java_class+r"\."+key+r"\("), "negative"


def updated_media_cases(inventory):
    """Run on the fixed APK only. Never let an older fallback silently mute the phone."""
    for engine, access, module, name in inventory:
        if module != "media" or engine not in ("quickjs","nodejs"):
            continue
        obj = module if access == "global" else "require(" + json.dumps(module) + ")"
        if name=="media.setVolume":
            key, error = "setVolume", "media.setVolume 需要有效音量"
        elif name=="media.scanFile" and engine=="quickjs":
            key, error = "scanFile", "media.scanFile 需要文件路径"
        else:
            continue
        api = obj+"."+key
        expr = ("(function(){if(String("+api+").indexOf('"+error+"')<0)"
                "throw Error('unsafe on an older build');return "+_reject(api+"()",error)+"})()")
        yield engine, access, name, expr, "negative"


def cases(inventory):
    for engine, access, module, name in inventory:
        key = name.rsplit(".", 1)[-1]
        obj = module if access == "global" else "require(" + json.dumps(module) + ")"
        answer = None
        if module == "opencv":
            answer = _opencv(key)
        elif module in ("images", "image", "media_projection"):
            answer = _capture(engine, module, key, obj)
        if not answer:
            answer = _extra(engine, module, key, obj)
        if not answer:
            answer = _further(engine, module, key, obj)
        if not answer:
            answer = _device(engine, module, key)
        if answer:
            yield engine, access, name, *answer
