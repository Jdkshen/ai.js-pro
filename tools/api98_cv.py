"""Positive vision probes for ARM64 MCP run_test. Run each HighGUI probe alone."""
import json


_WHITE = "iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAIAAAD8GO2jAAAAJklEQVR4nO3NMQ0AAAwDoPo33anosQQMkI5FIBAIBAKBQCAQ9Elwi1X0pql03eYAAAAASUVORK5CYII="
_BLACK = "iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAIAAAD8GO2jAAAAGklEQVR4nO3BAQ0AAADCoPdP7WYOoAAAALoBDCAAATV8oiUAAAAASUVORK5CYII="
# Original ONNX, opset 11. GlobalAveragePool -> Flatten -> Gemm. Score is
# mean RGB intensity, and the predicted box covers the central 24x24 pixels.
_ONNX = (
    "CAc6iwIKGwoBWBIDYXZnIhFHbG9iYWxBdmVyYWdlUG9vbAoTCgNhdmcSA3JnYiIHRmxhdHRlbgol"
    "CgNyZ2IKAVcKAWISA2JveCIER2VtbSoNCgZ0cmFuc0IYAaABAhIEbWVhbipTCAYIAxABQgFXSkgA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACrqqo+q6qqPquqqj4A"
    "AAAAAAAAAAAAAAAqIQgGEAFCAWJKGAAAgEAAAIBAAADgQQAA4EEAAAAAAAAAAFobCgFYEhYKFAgBEhAK"
    "AggBCgIIAwoCCCAKAgggYhUKA2JveBIOCgwIARIICgIIAQoCCAZCBAoAEAs="
)


def _java(engine, name):
    if engine == "rhino":
        return "Packages." + name
    return ("$java.findClass" if engine == "nodejs" else "Java.type") + "('" + name + "')"


def _run(engine, key, setup, call, check, cleanup=""):
    # Rhino cannot parse async/await. Keep fixtures and Mats alive until the
    # returned Promise settles, including its rejection path.
    prefix = "(function(){"
    body = "function clean(){" + cleanup + "}function verify(v){" + check + "}"
    if key.endswith("Async") and engine != "nodejs":
        prefix = "/*async*/" + prefix
        body += ("var job;try{" + setup + "job=" + call + ";}catch(e){clean();throw e;}"
                 "return job.then(function(v){try{return verify(v)}finally{clean()}},"
                 "function(e){clean();throw e;});")
    else:
        if key.endswith("Async"):
            prefix, call = "(async function(){", "await " + call
        body += "try{" + setup + "return verify(" + call + ")}finally{clean()}"
    return prefix + "var cv=opencv;" + body + "})()"


def _file(engine, suffix):
    return "var F=" + _java(engine, "java.io.File") + ";" + r"""
var root=String(files.cwd()).replace(/\/+$/,''),dir=new F(root);
if(!/^\/.+\/mcp-test-\d+$/.test(root)||String(dir.getCanonicalPath())!==root)
    throw Error('run_test directory required');
var p=root+'/cv98-'+Date.now()+'-'+Math.floor(Math.random()*1e9)+'SUFFIX';
var f=new F(p),owned=f.createNewFile();
if(!owned)throw Error('fixture collision');
""".replace("SUFFIX", suffix)


_UNLINK = """
if(owned&&(String(f.getCanonicalPath())!==p||!f.isFile()||!f['delete']()))
    throw Error('fixture cleanup failed '+p);
"""


def _ocr(engine, key):
    # OpenCV FileStorage XML. Eleven distinct KNN samples of one class.
    # CNN has one 8x8 filter, identity whitening, nine pools and two logits.
    cnn = "CNN" in key
    setup = _file(engine, ".xml") + """
var xml='<?xml version="1.0"?><opencv_storage>';
function mat(k,r,c,t,fn){
    xml+='<'+k+' type_id="opencv-matrix"><rows>'+r+'</rows><cols>'+c+'</cols><dt>'+t+'</dt><data>';
    for(var i=0;i<r*c;i++)xml+=' '+fn(i);
    xml+=' </data></'+k+'>';
}
function one(){return 1;}
function zero(){return 0;}
"""
    if cnn:
        setup += """
mat('M',1,64,'d',zero);
mat('P',64,64,'d',function(i){return i%65===0?1:0});
mat('kernels',1,64,'d',function(i){return i===0?1:0});
mat('weights',9,2,'f',function(i){return i%2});
mat('feature_min',1,9,'d',function(){return -2});
mat('feature_max',1,9,'d',one);
"""
    else:
        setup += """
mat('hus',11,200,'f',function(i){return 1+Math.floor(i/200)});
mat('labels',11,1,'f',one);
"""
    setup += "xml+='</opencv_storage>';"
    setup += ("require('node:fs').writeFileSync(p,xml);" if engine == "nodejs"
              else "files.write(p,xml);")
    setup += """
var refs=[];
var hold=function(x){refs.push(x);return x;};
var glyph=hold(new cv.Mat(48,48,cv.CV_8UC1,0));
glyph.drawCircle(new cv.Point2(24,24),16,255,4);
"""
    if key.startswith("load"):
        call = "cv." + key + "(p)"
    else:
        setup += """
var chars='abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789';
var model=hold(cv.loadOCRHMMClassifierNM(p));
var t=hold(cv.createOCRHMMTransitionsTable(chars,[chars+'a']));
var e=hold(cv.Mat.eye(62,62,cv.CV_64F));
"""
        call = "new cv." + key + "(model,chars,t,e)"
    if key == "OCRHMMDecoder":
        check = """
hold(v);model.release();t.release();e.release();
var r=v.runWithInfo(glyph);
return v instanceof cv.OCRHMMDecoder&&r.outputText==='b'&&r.words.length===1&&
    r.words[0]==='b'&&r.rects[0].width===48&&isFinite(r.confidences[0])&&v.run(glyph)==='b';
"""
    else:
        check = """
hold(v);if(typeof model!=='undefined')model.release();
var r=v.eval(glyph);
return v instanceof cv.OCRHMMClassifier&&r.classes[0]===1&&
    r.classes.length===r.confidences.length&&isFinite(r.confidences[0])&&r.confidences[0]>0;
"""
    return _run(engine, key, setup, call, check,
                "try{while(refs&&refs.length)refs.pop().release()}finally{" + _UNLINK + "}")


def _yolo():
    setup = _file("quickjs", ".onnx") + """
var before=cv.getNumThreads();
if(before<1||before>8)throw Error('cannot preserve OpenCV thread count');
files.writeBytes(p,new Uint8Array([BYTES]));
var light=images.fromBase64('WHITE'),dark=images.fromBase64('BLACK');
var detector=yolo.load({model:p,labels:['light'],inputSize:32,threads:before});
""".replace("WHITE", _WHITE).replace("BLACK", _BLACK)
    import base64
    setup = setup.replace("BYTES", ",".join(map(str, base64.b64decode(_ONNX, validate=True))))
    return _run("quickjs", "YoloDetector", setup, "detector", """
if(!(v instanceof YoloDetector)||v.isClosed())return false;
var a=v.detect(light,{confidence:0.5}),b=v.detect(dark,{confidence:0.5});
return a.length===1&&a[0].label==='light'&&a[0].score>0.99&&a[0].bounds.left===4&&
    a[0].bounds.bottom===28&&b.length===0&&v.close()===true&&v.isClosed()===true;
""", """
try{if(detector&&!detector.isClosed())detector.close()}
finally{try{if(light)light.recycle();if(dark)dark.recycle()}finally{""" + _UNLINK + "}}")


_LOAD = """
(function(status,encoded,valid){
var ip=java.net.InetAddress.getByName('127.0.0.1'),server=new java.net.ServerSocket(0,1,ip);
var path='/cv98-'+Date.now()+'-'+Math.floor(Math.random()*1e9),worker,img;
try{
    server.setSoTimeout(4000);
    var data=android.util.Base64.decode(encoded,0);
    worker=threads.start(function(){
        var socket;
        try{
            socket=server.accept();socket.setSoTimeout(1500);
            var r=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream()));
            if(String(r.readLine()).indexOf('GET '+path+' HTTP/')!==0)return;
            for(var n=0;n<100;n++){var s=r.readLine();if(s===null)return;if(!String(s))break;}
            var out=socket.getOutputStream();
            out.write(new java.lang.String('HTTP/1.1 '+status+'\\r\\nContent-Type: image/png\\r\\nContent-Length: '+
                data.length+'\\r\\nConnection: close\\r\\n\\r\\n').getBytes('US-ASCII'));
            out.write(data);out.flush();
        }finally{if(socket)socket.close()}
    });
    img=images.load('http://127.0.0.1:'+server.getLocalPort()+path);
    if(!valid)return img===null;
    return !!img&&img.getWidth()===32&&img.getHeight()===32&&(images.pixel(img,4,4)&0xffffff)===0xffffff;
}finally{
    try{if(img)img.recycle()}finally{server.close();if(worker)worker.join(2500)}
}
})
""".strip()


def image_load_regression():
    """Run on a patched Rhino host through device.script('rhino', ...)."""
    return ("(function(){var probe=" + _LOAD + ",png='" + _WHITE + "';" + """
var checks=[
    function(){return images.load('file:///api98-http-only')===null},
    function(){return images.load('not-a-url')===null},
    function(){return probe('200 OK','bm90LWFuLWltYWdl',false)},
    function(){return probe('404 Not Found',png,false)},
    function(){return probe('200 OK',png,true)}
];
console.log('K96='+JSON.stringify(checks.map(function(check){
    try{return check()?1:'unexpected'}catch(e){return String(e).slice(0,100)}
})));
})();""")


# showAndWait blocks the JS engine thread. Run a small Rhino Runnable on
# Android's main looper in this same process, even in a Node worker process.
# Match the exact random title and the OpenCV image's own click action.
# No screen coordinates, key injection, external accessibility or polling of
# other apps. WindowInspector only enumerates views in this process (API 29+).
_ARM = """
(function(title){
    var inspector=Packages.android.view.inspector.WindowInspector;
    var handler=new Packages.android.os.Handler(Packages.android.os.Looper.getMainLooper());
    function image(){
        var roots=inspector.getGlobalWindowViews();
        for(var i=0;i<roots.size();i++){
            var v=roots.get(i);
            if(String(v.getLayoutParams().getTitle())!=='OpenCV · '+title)continue;
            var child=v.getChildAt(1);
            if(String(child.getContentDescription())==='轻触图像发送回车')return child;
        }
        return null;
    }
    var target=image(),retries=10;
    if(!target)throw Error('test panel not found');
    var task=new java.lang.Runnable({run:function(){
        // A stopped test may already have detached its view. Never let a
        // stale callback propagate an exception to Android's main looper.
        try{
            if(!target.isAttachedToWindow())return;
            var panel=target.getParent();
            if((panel.getLayoutParams().flags&8)===0)target.callOnClick();
            else if(--retries>0)handler.postDelayed(task,100);
        }catch(ignored){}
    }});
    if(!handler.postDelayed(task,220))throw Error('cannot schedule test panel click');
})(TITLE)
"""


def _window(engine, key):
    name = key.removesuffix("Async")
    setup = """
var id='CV98-'+Date.now()+'-'+Math.floor(Math.random()*1e9);
var mat=new cv.Mat(44,96,cv.CV_8UC1,100);
mat.drawCircle(new cv.Point2(48,22),14,255,3);
"""
    if name != "imshow":
        setup += "cv.imshow(id,mat);"
    if name == "imshowWait":
        if engine == "rhino":
            setup += _ARM.replace("TITLE", "id") + ";"
        else:
            setup += ("var Rhino=" + _java(engine, "org.mozilla.javascript.Context") + ";"
                      "var cx=Rhino.enter();try{cx.setOptimizationLevel(-1);"
                      "cx.evaluateString(cx.initStandardObjects()," + json.dumps(_ARM) +
                      ".replace('TITLE',JSON.stringify(id)),'cv98',1,null);"
                      "}finally{Rhino.exit()}")
        setup += "var started=Date.now();"
    call = "cv." + key + ("(id,32,88)" if name == "moveWindow" else "(id,mat)")
    check = """
if(v!==undefined)return false;
cv.moveWindow(id,40,92);
cv.destroyWindow(id);
try{cv.moveWindow(id,50,100);return false}catch(e){return /窗口不存在/.test(String(e))}
"""
    if name == "imshowWait":
        check = "if(Date.now()-started<100)return false;" + check
    return _run(engine, key, setup, call, check,
                "try{if(id)cv.destroyWindow(id)}finally{if(mat)mat.release()}")


def cases(inventory):
    for engine, access, module, name in inventory:
        if access != "global":
            continue
        key = name.rsplit(".", 1)[-1]
        method = key.removesuffix("Async")
        if name == "images.load" and engine == "rhino":
            expr = _LOAD + "('200 OK','" + _WHITE + "',true)"
        elif name == "YoloDetector" and engine == "quickjs":
            expr = _yolo()
        elif module != "opencv":
            continue
        elif method in ("imshow", "imshowWait", "moveWindow"):
            expr = _window(engine, key)
        elif method in ("OCRHMMClassifier", "OCRHMMDecoder",
                        "loadOCRHMMClassifierCNN", "loadOCRHMMClassifierNM"):
            expr = _ocr(engine, key)
        elif method == "setNumThreads":
            expr = _run(engine, key, "var n=cv.getNumThreads();if(!(n>=1))throw Error('bad thread count');",
                        "cv." + key + "(n)", "return v===undefined&&cv.getNumThreads()===n;")
        else:
            continue
        yield engine, access, name, expr, "checked"
