"""Success probes for API 98. Use vdscript on a dedicated display, one run at a time."""

import json

if __package__:
    from . import api97_layout
else:
    import api97_layout


_RHINO = r'''"ui";
(function(d) {
    var target=runtime.getScriptDisplay(), info=$plugins.getDisplayInfo(), a=activity;
    if (!info || info.displayId!==d || !target || target.getId()!==d ||
        a.getWindowManager().getDefaultDisplay().getDisplayId()!==d)
        throw Error("RHINO98_UNBOUND");
    var File=java.io.File, UUID=java.util.UUID, Os=android.system.Os;
    function root(){return ui.view}
'''

_QUICK = r'''"ui quickjs";
(function(d) {
    function field(o,k){var f=o.getClass().getDeclaredField(k);f.setAccessible(true);return f.get(o)}
    var api=Java.type("com.stardust.autojs.engine.QuickJsApiExtensions").forEngine(Number(engines.myEngine().id));
    var rt=api.getRuntime(), host=field(api,"host"), a=field(host,"mUiHostActivity");
    var target=rt.getScriptDisplay(), info=$plugins.getDisplayInfo();
    if (!info || info.displayId!==d || !target || target.getId()!==d || !a ||
        a.getWindowManager().getDefaultDisplay().getDisplayId()!==d)
        throw Error("QJS98_UNBOUND");
    if (field(host,"sUiOverlayRoot")) throw Error("QJS98_EXISTING_OVERLAY");
    var File=Java.type("java.io.File"), UUID=Java.type("java.util.UUID"), Os=Java.type("android.system.Os");
    function root(){return field(host,"mUiRoot")}
'''

_COMMON = r'''
    function check(value,label){if(!value)throw Error("VD98_"+label)}
    function until(test,then,label,onTimeout){
        var end=Date.now()+2200;
        function read(){
            if(test()){then();return;}
            if(Date.now()>=end){
                if(onTimeout)onTimeout();
                throw Error("VD98_TIMEOUT_"+label);
            }
            setTimeout(read,40);
        }
        setTimeout(read,40);
    }
    function ready(fn){
        until(function(){return root() && root().isAttachedToWindow()},function(){
            var v=root();
            check(!a.isFinishing() && v.getDisplay().getDisplayId()===d,"ATTACH");
            fn(v);
        },"ROOT");
    }
    function finish(results){
        console.log("V97="+JSON.stringify(results));
        ui.finish();
    }
'''

# layoutFile reads the XML synchronously. Remove only our own file and empty
# directory while the activity is still alive, before any asynchronous checks.
_FILE = r'''
    var dir=new File(a.getCacheDir(),"api98-"+UUID.randomUUID());
    check(dir.mkdir(),"MKDIR");
    var path=String(dir.getAbsolutePath()), doc=new File(dir,"page.xml");
    var name=String(doc.getAbsolutePath()), identity=Os.lstat(path), created=null;
    function same(p,s){
        var now=Os.lstat(p);
        return now.st_dev===s.st_dev && now.st_ino===s.st_ino && now.st_mode===s.st_mode;
    }
    try{
        check(doc.createNewFile(),"CREATE");
        created=Os.lstat(name);
        files.write(name,'<vertical><text id="file98" text="LayoutFile98"/></vertical>');
        ui.layoutFile(name);
    } finally {
        check(same(path,identity),"DIR_CHANGED");
        if(created)check(same(name,created) && doc["delete"](),"DELETE_FILE");
        check(dir["delete"]() && !dir.exists(),"DELETE_DIR");
    }
    ready(function(v){
        check(String(v.getChildAt(0).getText())==="LayoutFile98","FILE_TEXT");
        finish({"ui.layoutFile":true});
    });
'''

_RHINO_LAYOUT = r'''
    var renders=0;
    function Probe98(){ui.Widget.call(this)}
    util.extend(Probe98,ui.Widget);
    Probe98.prototype.render=function(){renders++;return '<text text="Rhino98"/>'};
    ui.registerWidget("probe98",Probe98);
    ui.layout('<vertical><probe98/></vertical>');
    ready(function(v){
        check(renders===1 && String(v.getChildAt(0).getText())==="Rhino98","WIDGET");
        var window=a.getWindow(), old=window.getStatusBarColor();
        var color=(old>>>0)===0xff154361?"#284570":"#154361";
        try{
            ui.statusBarColor(color);
            check((window.getStatusBarColor()>>>0)===parseInt("ff"+color.slice(1),16),"COLOR");
        }finally{ui.statusBarColor(old)}
        finish({"ui.layout":true,"ui.registerWidget":true,"ui.statusBarColor":true});
    });
'''

# On virtual displays the public getters forward to the shared activity source.
# Check the setters' actual script-local weak references and restore both.
_RHINO_ACTIVITY = r'''
    ui.setContentView(ui.inflate('<vertical><text text="Activity98"/></vertical>'));
    ready(function(){
        function field(k){
            var f=runtime.app.getClass().getDeclaredField(k);
            f.setAccessible(true);
            return f.get(runtime.app);
        }
        check(field("activitySource")!==null,"SHARED_APP");
        var cur=field("mCurrentActivity").get(),top=field("mTopActivity").get();
        try {
            app.setCurrentActivity(a);
            app.setTopActivity(a);
            check(a.equals(field("mCurrentActivity").get()),"CURRENT");
            check(a.equals(field("mTopActivity").get()),"TOP");
        } finally {
            app.setCurrentActivity(cur);
            app.setTopActivity(top);
        }
        check(field("mCurrentActivity").get()==cur && field("mTopActivity").get()==top,"RESTORE");
        finish({"app.setCurrentActivity":true,"app.setTopActivity":true});
    });
'''

_QUICK_LAYOUT = r'''
    var renders=0;
    function Probe98(){this.render=function(){renders++;return '<text text="Quick98"/>'}}
    ui.registerWidget("probe98",Probe98);
    ui.layout('<vertical><probe98 id="label98"/></vertical>');
    ready(function(v){
        var label=v.getChildAt(0);
        check(renders===1 && String(label.getText())==="Quick98","WIDGET");
        ui.run(function(){
            ui.setText("label98","Changed98");
            check(String(ui.getText("label98"))==="Changed98" &&
                  String(label.getText())==="Changed98","TEXT");
            check(String(ui.getAttr("label98","text"))==="Changed98","ATTR");
            ui.setVisibility("label98",4);
            check(label.getVisibility()===4,"HIDE");
            ui.setVisibility("label98",0);
            check(label.getVisibility()===0,"SHOW");
            ui.setBackgroundColor("label98","#13579B");
            check((label.getBackground().getColor()>>>0)===0xff13579b,"BACKGROUND");
        });
        finish({"ui.registerWidget":true,"ui.setText":true,"ui.getText":true,
                "ui.getAttr":true,"ui.setVisibility":true,"ui.setBackgroundColor":true});
    });
'''

_QUICK_STUDIO = r'''
    var staged=ui.inflate('<vertical><input id="input98" text="Before"/><seekbar id="slider98" max="100"/></vertical>');
    check(staged && !staged.isAttachedToWindow(),"STAGED");
    ui.setContentView(staged);
    ready(function(v){
        check(v.equals(staged),"ROOT_IDENTITY");
        var input=v.getChildAt(0), bar=v.getChildAt(1);
        var text="",progress=-1,expected,offInput,offBar;
        var Key=Java.type("android.view.KeyEvent");
        ui.run(function(){
            bar.setProgress(10);
            offInput=ui.bindStudioInput(input,{onText:function(s){text=String(s)},onCommit:function(){}});
            offBar=ui.bindStudioSlider(bar,{
                onStartTrackingTouch:function(){},onStopTrackingTouch:function(){},
                onProgressChanged:function(view,n,user){if(user && view.equals(bar))progress=n}
            });
            input.setText("Input98");
            // A local key on this view yields a genuine fromUser callback.
            check(bar.onKeyDown(22,new Key(0,22)),"DPAD_RIGHT");
            expected=bar.getProgress();
            check(expected>10,"SLIDER_MOVE");
        });
        until(function(){return text==="Input98" && progress===expected},function(){
            ui.run(function(){offInput();offBar()});
            finish({"ui.setContentView":true,"ui.bindStudioInput":true,"ui.bindStudioSlider":true});
        },"STUDIO_CALLBACK");
    });
'''

_QUICK_DRAW = r'''
    ui.layout('<vertical><text text="Canvas98"/></vertical>');
    ready(function(){
        check(!field(host,"mOverlay")&&!field(host,"mImGuiOverlay"),"EXISTING_DRAW");
        check(drawing.show({renderer:"canvas"})===true,"DRAW_PERMISSION");
        var overlay=field(host,"mOverlay"),view=field(overlay,"mView");
        until(function(){return view.isAttachedToWindow()},function(){
            try {
                check(view.getDisplay().getDisplayId()===d && !view.isClickable(),"DRAW_TARGET");
            } finally {drawing.hide()}
            until(function(){return !view.isAttachedToWindow()},function(){
                check(field(host,"mOverlay")==null,"DRAW_RELEASE");
                finish({"drawing.show":true});
            },"DRAW_CLOSE");
        },"DRAW_OPEN",function(){drawing.hide()});
    });
'''

_QUICK_RESOURCE = r'''
    ui.layout('<vertical><text id="resource98" text="Resource98"/></vertical>');
    var resources=ui.useAndroidResources();
    check(resources && resources.layout && resources.id && resources.layout.api97 &&
          resources.id.label97 && resources.id.label97!==resources.layout.api97 &&
          ui.R===resources && api.projectResources().idOf("layout","api97")===resources.layout.api97,
          "RESOURCE_TABLE");
    ready(function(v){
        check(String(v.getChildAt(0).getText())==="Resource98","RESOURCE_VIEW");
        setTimeout(function(){finish({"ui.useAndroidResources":true})},850);
    });
'''

_NODE = r'''"nodejs";
(async function(d){
    const info=require("plugins").getDisplayInfo();
    if(!info || info.displayId!==d)throw Error("NODE98_UNBOUND");
    const ui=require("ui"), options={hostResourcesOnly:true};
    class First98 extends ui.Activity {
        get layoutXml(){return '<vertical><text id="one98" text="First98"/></vertical>'}
    }
    class Second98 extends ui.Activity {
        get layoutXml(){return '<vertical><text id="two98" text="Second98"/></vertical>'}
    }
    async function ready(id,text){
        const deadline=Date.now()+2600;
        while(Date.now()<deadline){
            const a=ui.currentActivity(), v=ui.findViewById(id);
            if(a && !a.isFinishing() && v && v.isAttachedToWindow() && v.getWidth()>0 &&
               a.getWindowManager().getDefaultDisplay().getDisplayId()===d &&
               v.getDisplay().getDisplayId()===d && String(v.getText())===text)return {a,v};
            await new Promise(resolve=>setTimeout(resolve,40));
        }
        throw Error("NODE98_VIEW_"+id);
    }
    try{
        const result=ui.setMainActivity(First98,options);
        if(!(result.instance instanceof First98) || !result.real || !result.inline)
            throw Error("NODE98_FIRST");
        const first=await ready("one98","First98");
        const next=await ui.startActivity(Second98,options);
        if(!(next instanceof Second98))throw Error("NODE98_SECOND");
        const second=await ready("two98","Second98");
        if(first.a.equals(second.a))throw Error("NODE98_ACTIVITY_IDENTITY");
        let frames=0;
        ui.afterFirstFrame(second.v,()=>{if(second.v.isAttachedToWindow() && second.v.getHeight()>0)frames++});
        await new Promise(resolve=>setTimeout(resolve,550));
        if(frames!==1)throw Error("NODE98_FRAME_"+frames);
        console.log("V97="+JSON.stringify({"ui.setMainActivity":true,"ui.startActivity":true,
                                         "ui.afterFirstFrame":true}));
    }finally{ui.close()}
})(__DISPLAY__).catch(e=>{console.error(e.stack||String(e));process.exitCode=1});
'''


def _source(engine, body, display_id):
    if type(display_id) is not int or display_id <= 0:
        raise ValueError("positive virtual display ID required")
    if engine == 'nodejs':
        return body.replace('__DISPLAY__', str(display_id))
    prefix = {'rhino': _RHINO, 'quickjs': _QUICK}[engine]
    return prefix + _COMMON + body + '})(' + str(display_id) + ');\n'


def sources(displayId):
    """Each script owns its activity. Wait for it to exit before starting the next."""
    return {(engine, 'require' if engine == 'nodejs' else 'global', scenario):
            _source(engine, body, displayId)
            for engine, scenario, body in [
                ('rhino', 'layout', _RHINO_LAYOUT),
                ('rhino', 'layoutFile', _FILE),
                ('rhino', 'activity', _RHINO_ACTIVITY),
                ('quickjs', 'layout', _QUICK_LAYOUT),
                ('quickjs', 'layoutFile', _FILE),
                ('quickjs', 'studio', _QUICK_STUDIO),
                ('quickjs', 'drawing', _QUICK_DRAW),
                ('nodejs', 'activity', _NODE),
            ]}


def resource_files(displayId):
    """Write into a fresh project directory. Launch its main.js on this display."""
    files = api97_layout.resource_files(displayId)
    project = json.loads(files['project.json'])
    project['type'] = 'quickjs'
    files['project.json'] = json.dumps(project)
    files['main.js'] = _source('quickjs', _QUICK_RESOURCE, displayId)
    return files
