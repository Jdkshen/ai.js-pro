"""Real ENTER key probes and a shared ENTER/DPAD receiver on an isolated vdscript display.

Start page(displayId) once, wait for KEY98_READY, then run sources(displayId)
serially on the same display. Stop only this receiver afterwards. It also
finishes itself after 90 seconds. The button never opens the soft keyboard.
"""


_PAGE = r'''"ui";
(function(d){
    var target=runtime.getScriptDisplay(), info=$plugins.getDisplayInfo();
    if(!info || info.displayId!==d || !target || target.getId()!==d ||
       activity.getWindowManager().getDefaultDisplay().getDisplayId()!==d)
        throw Error("KEY98_UNBOUND_PAGE");
    var view=new android.widget.Button(activity);
    var prefix="VDKey98-"+d+"-", hits=0, down=0;
    view.setAllCaps(false);
    view.setText("Preparing98");
    view.setFocusable(true);
    view.setFocusableInTouchMode(true);
    view.setOnKeyListener(new android.view.View.OnKeyListener({
        onKey:function(v,code,event){
            if((code!==66 && (code<19 || code>23)) || !v.isAttachedToWindow() ||
               v.getDisplay().getDisplayId()!==d)
                return false;
            if(event.getAction()===0 && event.getRepeatCount()===0)down=code;
            if(event.getAction()===1 && down===code){
                down=0;
                if(!event.isCanceled())v.setText(prefix+(++hits)+(code===66?"":"-"+code));
            }
            return true;
        }
    }));
    ui.setContentView(view);
    var end=Date.now()+4000;
    function ready(){
        if(!view.isAttachedToWindow() || !view.hasWindowFocus() ||
           (!view.isFocused() && !view.requestFocus())){
            if(Date.now()>=end)throw Error("KEY98_FOCUS");
            setTimeout(ready,60);
            return;
        }
        if(view.getDisplay().getDisplayId()!==d)throw Error("KEY98_WRONG_DISPLAY");
        view.setText(prefix+hits);
        console.log("KEY98_READY");
    }
    setTimeout(ready,80);
    setTimeout(function(){ui.finish()},90000);
})(__DISPLAY__);
'''


_SENDER = r'''
(function(d){
    var rt=__RUNTIME__, info=$plugins.getDisplayInfo(), target=rt.getScriptDisplay();
    if(!info || info.displayId!==d || !target || target.getId()!==d ||
       String(rt.getRootShell().getClass().getSimpleName())!=="DisplayShell")
        throw Error("KEY98_NOT_DISPLAY_SHELL");
    __QUICK_GUARD__
    var bridge=rt.accessibilityBridge, type=bridge.getClass();
    while(type && String(type.getSimpleName())!=="AccessibilityBridge")type=type.getSuperclass();
    var field=type.getDeclaredField("scriptDisplayId");
    field.setAccessible(true);
    if(field.getInt(bridge)!==d)throw Error("KEY98_BRIDGE");
    var prefix="VDKey98-"+d+"-", results={};
    function count(){
        if(String(currentPackage())!=="com.jdkshen.aijspro" || !/Script.*Activity/.test(String(currentActivity())))
            throw Error("KEY98_FOREGROUND");
        var rows=textStartsWith(prefix).find();
        if(rows.size()!==1)throw Error("KEY98_RECEIVER_COUNT");
        var v=rows.get(0), s=String(v.text()).slice(prefix.length);
        if(String(v.className())!=="android.widget.Button" || !/^\d+(?:-(?:19|2[0-3]))?$/.test(s))
            throw Error("KEY98_RECEIVER");
        return Number(s.split("-")[0]);
    }
    function verify(name,send,code){
        var before=count(), status=send();
        if(status!==undefined && status!==true && !(status && status.code===0))
            throw Error("KEY98_DISPATCH_"+name);
        if(!text(prefix+(before+1)+(code?"-"+code:"")).findOne(1800) || count()!==before+1)
            throw Error("KEY98_NOT_RECEIVED_"+name);
        results[name]=true;
    }
    __CALLS__
    console.log("V97="+JSON.stringify(results));
})(__DISPLAY__);
'''


def _display(display_id):
    if type(display_id) is not int or not 0 < display_id <= 2147483647:
        raise ValueError("positive virtual display ID required")
    return str(display_id)


def page(displayId):
    return _PAGE.replace('__DISPLAY__', _display(displayId))


def _sender(displayId, engine, calls):
    template = _SENDER.replace('__DISPLAY__', _display(displayId))
    if engine not in ('rhino', 'quickjs'):
        raise ValueError(engine)
    bridge = ('Java.type("com.stardust.autojs.engine.QuickJsApiExtensions")'
              '.forEngine(Number(engines.myEngine().id)).getRuntime()')
    quick_guard = ('if(String(Shell).indexOf("VD_SHELL_UNSUPPORTED")<0)'
                   'throw Error("KEY98_MISSING_VD_PRELUDE");')
    quick = engine == 'quickjs'
    return ('"' + engine + '";' + template.replace('__RUNTIME__', bridge if quick else 'runtime')
            .replace('__QUICK_GUARD__', quick_guard if quick else '').replace('__CALLS__', calls))


def sources(displayId):
    call = 'verify("KeyCode",function(){return KeyCode(66)});'
    quick_calls = """
    verify("keys.KeyCode",function(){return keys.KeyCode(66)});
    verify("rawInput.key",function(){return rawInput.key(66)});
    verify("rawInput.keyevent",function(){return rawInput.keyevent(66)});
    """
    return {
        ('rhino', 'global', 'enter'): _sender(displayId, 'rhino', call),
        ('quickjs', 'global', 'enter'): _sender(displayId, 'quickjs', call + quick_calls),
    }
