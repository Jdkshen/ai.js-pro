"""Checks for a *bound* 720 x 1280 virtual screen. Local variable d is its displayId.

Run serially, with a fresh Node execution per request. No default-display fallback.
For Node, node_pair() covers requestScreenCapture + captureScreen in a single task.
QuickJS expressions marked /*async*/ return a Promise. Select opens a system picker
even on a virtual screen, so there is deliberately no automated select() case.
"""


def _guard(body, *, node=False):
    # ScriptFrameStream construction refuses unbound scripts or the wrong display.
    start = "(async function(){" if node else "(function(){"
    stream = "await require('images')" if node else "images"
    return (start+"if(!(d>0&&d===Math.floor(d)))throw Error('VD_EXPECTED');"
            "var probe="+stream+".openFrameStream({displayId:d});probe.close();"+body+"})()")


def _reject(call, reason, precondition=""):
    return _guard(precondition+"try{"+call+";return false}catch(e){return /"+reason+"/i.test(String(e))}")


def _node_capture(also_read):
    check = ("if(!(cap instanceof mp.ScreenCapturer)||cap.isStopped())return false;"
             "img=await "+("mp.captureScreen" if also_read else "cap.nextImage")+"({timeoutMillis:1800});"
             "return img.width===720&&img.height===1280")
    return _guard("var mp=require('media_projection'),cap=await mp.requestScreenCapture(),img;"
                  "try{"+check+"}finally{try{if(img)img.recycle()}finally{cap.stop()}}",node=True)


def node_pair():
    return _node_capture(True)


def _request(engine, name):
    check = ("var info=images.getScreenCaptureOptions();"
             "return ok===true&&!!info&&Number(info.width)===720&&Number(info.height)===1280")
    if engine=="quickjs":
        return "/*async*/"+_guard("return "+name+"().then(function(ok){try{"+check+
                                  "}finally{images.stopScreenCapture()}})")
    # Rhino returns a boolean immediately on a bound display, including the Async alias.
    return _guard("try{var ok="+name+"();"+check+"}finally{images.stopScreenCapture()}")


NEGATIVE = frozenset({
    "images.listCaptureWindows", "images.captureWindow", "images.useSharedScreenCapture",
    "images.shareScreenCapture", "images.captureScreenPlane"
})


def bodies(engine):
    if engine in ("node","nodejs"):
        result = {
            "media_projection.requestScreenCapture": _node_capture(False),
            "media_projection.captureScreen": node_pair(),
            "media_projection.ScreenCapturer": _guard(
                "var mp=require('media_projection'),x=new mp.ScreenCapturer();"
                "if(x.isStopped()||!x.stop()||!x.isStopped())return false;"
                "try{await x.nextImage();return false}catch(e){return e instanceof mp.ImageUnavailableError}",
                node=True)
        }
        for name in ("ImageUnavailableError","ScreenCaptureRequestError"):
            result["media_projection."+name] = _guard(
                "var mp=require('media_projection'),e=new mp."+name+"('probe');"
                "return e instanceof Error&&e.name==='"+name+"'&&e.message==='probe'",node=True)
        return result
    if engine not in ("rhino","quickjs"):
        raise ValueError(engine)
    # WindowCapture.list() enumerates the phone when service + API level allow.
    # Only test its refusal branch. Exclude this case if the precondition fails.
    result = {
        "images.listCaptureWindows": _reject(
            "images.listCaptureWindows()",r"VD_WINDOW_CAPTURE_UNSUPPORTED",
            "if(images.isWindowCaptureAvailable())throw Error('skip: phone windows accessible');"),
        "images.captureWindow": _reject("images.captureWindow({windowId:-3})","windowId.*nonnegative"),
        "images.useSharedScreenCapture": _reject("images.useSharedScreenCapture('')","需要有效的共享截图凭据"),
        "images.shareScreenCapture": _reject(
            "images.shareScreenCapture()","请先成功申请截图权限",
            "images.stopScreenCapture();if(images.getScreenCaptureOptions()!=null)throw Error('capture active');"),
    }
    for name in ("requestScreenCaptureAsync","images.requestScreenCaptureAsync"):
        result[name]=_request(engine,name)
    if engine=="rhino":
        result["images.captureScreenPlane"] = _reject(
            "images.captureScreenPlane({timeout:50})","captureScreenPlane: 当前截图通道没有 ImageReader 原始帧",
            "images.stopScreenCapture();")
    else:
        result["NativeFrame"] = _guard(
            "var im;try{if(!images.requestScreenCapture())return false;im=images.captureScreen();"
            "return im instanceof NativeFrame&&!im.recycled&&im.width===720&&im.height===1280}"
            "finally{try{if(im)im.recycle()}finally{images.stopScreenCapture()}}")
    return result
