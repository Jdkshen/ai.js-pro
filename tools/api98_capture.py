"""Validate same-session sharing on a dedicated virtual display using vdscript.

The token stays in the issuing script. A bound script captures the virtual
display directly, so these checks do not prove cross-script frame transfer.
"""


_SHARE = r'''
(function(d){
    function check(ok,label){if(!ok)throw Error("VD98_CAPTURE_"+label)}
    var rt=__RUNTIME__, target=rt.getScriptDisplay(), info=$plugins.getDisplayInfo();
    check(d>0 && target && target.getId()===d && info && info.displayId===d &&
          info.width>0 && info.height>0,"UNBOUND");
    var stream=images.openFrameStream({displayId:d});
    stream.close();
    var backend=rt.getImages(), frame, token;
    check(!backend.isSharedScreenCapture() && images.getScreenCaptureOptions()==null,"IN_USE");
    try{
        check(images.requestScreenCapture()===true,"REQUEST");
        token=images.shareScreenCapture();
        check(typeof token==="string" && token.length>0 && backend.isSharedScreenCapture(),"SHARE");
        check(images.useSharedScreenCapture(token)===true && images.shareScreenCapture()===token,"REUSE");
        var options=images.getScreenCaptureOptions();
        check(options && Number(options.width)===info.width && Number(options.height)===info.height,"SIZE");
        check(rt.getScriptDisplay().getId()===d,"DISPLAY_CHANGED");
        frame=images.captureScreen({timeout:1800});
        check(frame && __WIDTH__===info.width && __HEIGHT__===info.height,"FRAME");
    }finally{
        try{if(frame)frame.recycle()}finally{images.stopScreenCapture()}
    }
    check(!backend.isSharedScreenCapture() && images.getScreenCaptureOptions()==null,"RELEASE");
    var expired=false;
    try{images.useSharedScreenCapture(token)}
    catch(e){expired=String(e).indexOf("共享截图已结束")>=0}
    finally{if(backend.isSharedScreenCapture())images.stopScreenCapture()}
    check(expired,"EXPIRED");
    console.log("V97="+JSON.stringify({"images.shareScreenCapture":true,
                                      "images.useSharedScreenCapture":true}));
})(__DISPLAY__);
'''


def sources(displayId):
    """Return one self-cleaning, synchronous script per engine, with no external fixtures."""
    if type(displayId) is not int or not 0 < displayId <= 2147483647:
        raise ValueError("positive virtual display ID required")
    scripts = {}
    for engine in ('rhino', 'quickjs'):
        quick = engine == 'quickjs'
        runtime = ('Java.type("com.stardust.autojs.engine.QuickJsApiExtensions")'
                   '.forEngine(Number(engines.myEngine().id)).getRuntime()' if quick else 'runtime')
        source = (_SHARE.replace('__DISPLAY__', str(displayId)).replace('__RUNTIME__', runtime)
                  .replace('__WIDTH__', 'frame.width' if quick else 'frame.getWidth()')
                  .replace('__HEIGHT__', 'frame.height' if quick else 'frame.getHeight()'))
        scripts[engine, 'global', 'share'] = '"' + engine + '";' + source
    return scripts
