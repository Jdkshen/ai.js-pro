"""K40 API probes. Start the dedicated fixture's .Pick activity before run().

Only an unbound script with local screenshot-capable accessibility can run
these probes. Never select a window by position or fall back to a display.
"""
import json
import re


_PACKAGE = "org.example.aijspro.k40.pd9a3a974"
_MEMBERS = ("images.listCaptureWindows", "images.captureWindow")
_SOURCE = """
(function(pkg){
    var result=['not available','not run'],stage='availability',index=0;
    function check(ok,label){if(!ok)throw Error(label)}
    function positive(n){return typeof n==='number'&&isFinite(n)&&n>0&&Math.floor(n)===n}
    try{
        check(images.isWindowCaptureAvailable(),'unavailable');
        stage='window list';
        var windows=images.listCaptureWindows();
        check(Array.isArray(windows),'list');
        var own=windows.filter(function(item){return item.packageName===pkg});
        stage='unique foreground fixture';
        check(own.length===1,'ambiguous');
        var target=own[0],id=target.windowId,b=target.bounds;
        check(target.displayId===0&&target.foreground===true&&(target.active||target.focused),'inactive');
        stage='window geometry';
        check(typeof id==='number'&&id>=0&&id<=2147483647&&Math.floor(id)===id,'id');
        check(b&&positive(b.width)&&positive(b.height)&&b.right-b.left===b.width&&
            b.bottom-b.top===b.height,'bounds');
        result[0]=1;index=1;stage='window capture';
        var frame=images.captureWindow({windowId:id,packageName:pkg,screenCoordinates:false,timeout:3000});
        try{
            stage='window isolation';
            check(frame.windowId===id&&frame.packageName===pkg&&frame.displayId===0&&
                frame.isolated===true&&frame.coordinateSpace==='window'&&frame.foreground===true,'origin');
            check(positive(frame.frameId)&&positive(frame.timestamp)&&frame.rotation===target.rotation,'frame');
            stage='captured bounds';
            var rect=frame.bounds;
            check(rect.left===b.left&&rect.right===b.right&&rect.top===b.top&&rect.bottom===b.bottom,'moved');
            var image=frame.image,w=WIDTH,h=HEIGHT;
            check(positive(w)&&positive(h)&&w===frame.windowImageWidth&&h===frame.windowImageHeight,'size');
            stage='pixel read';
            var pixel=images.pixel(image,Math.floor(w/2),Math.floor(h/2));
            check(typeof pixel==='number'&&isFinite(pixel)&&Math.floor(pixel)===pixel,'pixel');
            stage='release';
        }finally{if(frame&&frame.image)frame.image.recycle()}
        result[1]=1;
    }catch(e){
        // Do not log window lists, package names, pixels or native error details.
        result[index]='failed at '+stage;
    }
    console.log('K96='+JSON.stringify(result));
})(PACKAGE);
"""


def source(engine, package=_PACKAGE):
    if not re.fullmatch(r"org\.example\.aijspro\.k40\.p[0-9a-f]{8}", package):
        raise ValueError("dedicated K40 fixture package required")
    if engine not in ("rhino", "quickjs"):
        raise ValueError(engine)
    return (_SOURCE.replace("PACKAGE", json.dumps(package))
            .replace("WIDTH", "image.getWidth()" if engine == "rhino" else "image.width")
            .replace("HEIGHT", "image.getHeight()" if engine == "rhino" else "image.height"))


def run(script, package=_PACKAGE):
    rows = []
    for engine in ("rhino", "quickjs"):
        run_id, result = script(engine, source(engine, package))
        if len(result) != len(_MEMBERS):
            raise ValueError("wrong window result count")
        rows.extend([engine, "global", name, value, run_id] for name, value in zip(_MEMBERS, result))
    return rows
