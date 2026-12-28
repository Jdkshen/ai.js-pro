"""Generate K40-only vdscript activity checks. Stop each owned run before starting the next."""

import json


_RHINO = r'''"ui";
(function(d) {
    var target = runtime.getScriptDisplay(), info = $plugins.getDisplayInfo();
    if (!info || info.displayId !== d || !target || target.getId() !== d ||
        activity.getWindowManager().getDefaultDisplay().getDisplayId() !== d)
        throw Error("VD_RHINO_UNBOUND");
    var root = ui.inflate('<vertical><text text="Rhino97"/></vertical>');
    ui.setContentView(root);
    var end = Date.now()+1800;
    function read() {
        if (!root.isAttachedToWindow() && Date.now()<end) { setTimeout(read,40); return; }
        if (!root.isAttachedToWindow() || root.getDisplay().getDisplayId()!==d ||
            String(root.getChildAt(0).getText())!=="Rhino97" || activity.isFinishing())
            throw Error("VD_RHINO_BAD_ROOT");
        ui.finish();
        if (!activity.isFinishing()) throw Error("VD_RHINO_CLOSE_FAILED");
        console.log('V97='+JSON.stringify({"ui.setContentView":true,"ui.finish":true}));
    }
    setTimeout(read,50);
})(__DISPLAY__);
'''


_QUICK = r'''"ui quickjs";
(function(d) {
    function field(o,k){var f=o.getClass().getDeclaredField(k);f.setAccessible(true);return f.get(o)}
    var api=Java.type("com.stardust.autojs.engine.QuickJsApiExtensions").forEngine(Number(engines.myEngine().id));
    var rt=api.getRuntime(), host=field(api,"host"), a=field(host,"mUiHostActivity");
    var target=rt.getScriptDisplay(), info=$plugins.getDisplayInfo();
    if (!info || info.displayId!==d || !target || target.getId()!==d || !a ||
        a.getWindowManager().getDefaultDisplay().getDisplayId()!==d)
        throw Error("VD_QJS_UNBOUND");
    if (field(host,"sUiOverlayRoot")) throw Error("VD_QJS_EXISTING_OVERLAY");
    ui.layout('<vertical><text id="probe97" text="Quick97"/></vertical>');
    var end=Date.now()+1800;
    function read() {
        var root=field(host,"mUiRoot");
        if (root && !root.isAttachedToWindow() && Date.now()<end) {setTimeout(read,40);return;}
        if (!root || !root.isAttachedToWindow() || root.getDisplay().getDisplayId()!==d ||
            String(ui.getText("probe97"))!=="Quick97" || a.isFinishing())
            throw Error("VD_QJS_BAD_ROOT");
        var v=ui.findView("probe97"), found=ui.findById("probe97");
        if (!v || !found || String(v.getText())!=="Quick97" || String(found.getText())!=="Quick97")
            throw Error("VD_QJS_FIND_FAILED");
        var clicked=0;
        v.on("click",function(){clicked++;});
        if (!ui.performClick(v)) throw Error("VD_QJS_CLICK_FAILED");
        var result={"ui.layout":true,"ui.findView":true,"ui.findById":true};
        __STATUS__
        function close() {
            if (!clicked && Date.now()<end) {setTimeout(close,40);return;}
            if (clicked!==1) throw Error("VD_QJS_CLICK_MISSED");
            result["ui.performClick"]=true;
            ui.__METHOD__();
            // The host clears mUiRoot synchronously, then posts Activity.finish().
            // The runner independently verifies that this owned run leaves the display.
            if (field(host,"mUiRoot")!=null || ui.findView("probe97")!=null)
                throw Error("VD_QJS_CLOSE_FAILED");
            result["ui.__METHOD__"]=true;
            console.log('V97='+JSON.stringify(result));
        }
    }
    setTimeout(read,50);
})(__DISPLAY__);
'''

_STATUS = r'''var current=rt.app.getCurrentActivity();
        if (!current || !current.equals(a) || current.getWindowManager().getDefaultDisplay().getDisplayId()!==d)
            throw Error("VD_QJS_NO_CURRENT");
        var color=(a.getWindow().getStatusBarColor()>>>0)===0xff154361?"#284570":"#154361";
        var expected=parseInt("ff"+color.slice(1),16);
        ui.statusBarColor(color);
        function verify() {
            if ((a.getWindow().getStatusBarColor()>>>0)!==expected) {
                if(Date.now()<end){setTimeout(verify,40);return;}
                throw Error("VD_QJS_COLOR_NOT_APPLIED");
            }
            result["ui.statusBarColor"]=true;
            close();
        }
        setTimeout(verify,40);'''

_NODE = r'''"nodejs";
(async function(d) {
    const info=require("plugins").getDisplayInfo();
    if (!info || info.displayId!==d) throw Error("VD_NODE_UNBOUND");
    const ui=require("ui");
    const root=ui.__METHOD__('<vertical><text id="probe97" text="Node97"/></vertical>');
    const a=ui.currentActivity();
    const until=async fn=>{
        const end=Date.now()+1600;
        while (!fn()) {
            if (Date.now()>=end) return false;
            await new Promise(done=>setTimeout(done,40));
        }
        return true;
    };
    if (!root || !a || !(await until(()=>root.isAttachedToWindow())) ||
        root.getDisplay().getDisplayId()!==d || a.getWindowManager().getDefaultDisplay().getDisplayId()!==d ||
        String(root.getChildAt(0).getText())!=="Node97" || a.isFinishing())
        throw Error("VD_NODE_BAD_ROOT");
    const found=ui.findViewById("probe97");
    if(!found || String(found.getText())!=="Node97")throw Error("VD_NODE_FIND_FAILED");
    ui.close();
    if (!(await until(()=>a.isFinishing()||a.isDestroyed()||!root.isAttachedToWindow())))
        throw Error("VD_NODE_CLOSE_FAILED");
    console.log("V97="+JSON.stringify({"ui.__METHOD__":true,"ui.close":true,"ui.findViewById":true}));
})(__DISPLAY__).catch(e=>{console.error(String(e));process.exitCode=1});
'''


def sources(engine,displayId):
    """Return one source per lifecycle. Runner MUST use vdscript on the given display."""
    if type(displayId) is not int or displayId<=0:
        raise ValueError("positive virtual display ID required")
    if engine=='rhino':
        scripts={'ui.setContentView':_RHINO}
    elif engine=='quickjs':
        scripts={'ui.'+m:_QUICK.replace('__METHOD__',m).replace('__STATUS__',_STATUS if m=='finish' else 'close();')
                 for m in ('close','finish')}
    elif engine in ('node','nodejs'):
        scripts={'ui.'+m:_NODE.replace('__METHOD__',m) for m in ('layout','setContentView')}
    else:
        raise ValueError(engine)
    return {key:value.replace('__DISPLAY__',json.dumps(displayId)) for key,value in scripts.items()}


_RESOURCE = r'''"nodejs";
(async function(d) {
    const info=require("plugins").getDisplayInfo();
    if (!info || info.displayId!==d) throw Error("VD_NODE_UNBOUND");
    const ui=require("ui"), res=await ui.loadAndroidResources();
    const layout=res.layouts.api97, ids=res.r.id;
    if (!res.ok || res.resDir!=="res" || !res.types.includes("layout") ||
        !layout || !layout.id || !/api97\.xml$/.test(layout.file) ||
        layout.id!==res.r.layout.api97 || !res.ids.includes("label97") ||
        !ids || !ids.label97 || ids.label97===layout.id)
        throw Error("VD_NODE_RESOURCE_MISMATCH");
    console.log("V97="+JSON.stringify({"ui.loadAndroidResources":true}));
})(__DISPLAY__).catch(e=>{console.error(String(e));process.exitCode=1});
'''


def resource_files(displayId):
    """Create in a fresh isolated directory only. Use that directory as projectDir for main.js."""
    if type(displayId) is not int or displayId<=0:
        raise ValueError("positive virtual display ID required")
    pkg='com.jdkshen.aijspro.fixture97'
    project=dict(name='API97',packageName=pkg,versionName='1.0',versionCode=1,
                 main='main.js',type='node',
                 androidResources={'resDir':'res','manifest':'AndroidManifest.xml'})
    return {
        'main.js':_RESOURCE.replace('__DISPLAY__',json.dumps(displayId)),
        'project.json':json.dumps(project),
        'AndroidManifest.xml':'<manifest xmlns:android="http://schemas.android.com/apk/res/android" '
                              'package="'+pkg+'"><application/></manifest>',
        'res/layout/api97.xml':'<TextView xmlns:android="http://schemas.android.com/apk/res/android" '
                               'android:id="@+id/label97" android:text="Resource97" '
                               'android:layout_width="match_parent" android:layout_height="wrap_content"/>',
    }


def submenu(engine):
    """Read-only selector probes against the original Probe97/Tail97 page."""
    if engine in ('node','nodejs'):
        return {}
    if engine not in ('rhino','quickjs'):
        raise ValueError(engine)
    guard=_guard(engine)+r'''
        var b=text("Probe97").findOnce();
        if (!b || String(b.text())!=="Probe97" || !text("Tail97").exists() ||
            String(b.className())!=="android.widget.Button")
            throw Error("VD_PROBE97_MISSING");
        var p=b.parent();
        if(!p || !text("Tail97").findOneOf(p))throw Error("VD_BAD_PARENT");
    '''
    checks={
        'findOneOf': 'var self=findOneOf(b);return self!==null&&String(self.text())==="Probe97"',
        'findOf': 'var a=findOf(p);var found=false,tail=false;'
                  'for(var i=0;i<a.size();i++){var t=String(a.get(i).text());'
                  'if(t==="Probe97")found=true;if(t==="Tail97")tail=true;}return found&&tail',
        'findAndReturnList': 'var a=findAndReturnList(p,2);return a.size()===2&&'
                             'String(a.get(0).className())===String(p.className())&&'
                             'String(a.get(1).text())==="API Studio"',
    }
    return {k:'(function(){'+guard+v+'})()' for k,v in checks.items()}


def _guard(engine):
    rt=('runtime' if engine=='rhino' else
        'Java.type("com.stardust.autojs.engine.QuickJsApiExtensions").forEngine('
        'Number(engines.myEngine().id)).getRuntime()')
    return ('var d=$plugins.getDisplayInfo(),rt='+rt+';'
            'if(!d||!(d.displayId>0)||d.width!==720||d.height!==1280||'
            '!rt.getScriptDisplay()||rt.getScriptDisplay().getId()!==d.displayId||'
            '!/^(Remote)?UiSelector$/.test(String(rt.selector().getClass().getSimpleName())))'
            'throw Error("VD_PROBE97_UNBOUND");'
            'var bridge=rt.accessibilityBridge,df=bridge.getClass();'
            'while(df&&String(df.getSimpleName())!=="AccessibilityBridge")df=df.getSuperclass();'
            'var fld=df.getDeclaredField("scriptDisplayId");fld.setAccessible(true);'
            'if(fld.getInt(bridge)!==d.displayId)throw Error("VD_BRIDGE_MISMATCH");')


_SCROLL = r'''"ui";
(function(d,horizontal) {
    var target=runtime.getScriptDisplay(), info=$plugins.getDisplayInfo();
    if (!info || info.displayId!==d || !target || target.getId()!==d ||
        activity.getWindowManager().getDefaultDisplay().getDisplayId()!==d ||
        info.width!==720 || info.height!==1280) throw Error("VD_SCROLL_UNBOUND");
    var root=new android.widget.LinearLayout(activity);
    root.setOrientation(1);
    var status=new android.widget.TextView(activity);
    status.setText("Offset97:0");
    root.addView(status,new android.widget.LinearLayout.LayoutParams(-1,100));
    var scroll=horizontal ? new android.widget.HorizontalScrollView(activity) :
                          new android.widget.ScrollView(activity);
    scroll.setContentDescription(horizontal?"Horizontal97":"Vertical97");
    var content=new android.widget.TextView(activity);
    content.setText("Scroll97");
    content.setMinimumWidth(horizontal?810:490);
    content.setMinimumHeight(horizontal?430:810);
    scroll.addView(content,new android.widget.FrameLayout.LayoutParams(
        horizontal?810:490,horizontal?430:810));
    root.addView(scroll,new android.widget.LinearLayout.LayoutParams(500,500));
    scroll.setOnScrollChangeListener(new android.view.View.OnScrollChangeListener({
        onScrollChange:function(view,x,y,prevX,prevY) {
            status.setText("Offset97:"+(horizontal?x:y));
        }
    }));
    ui.setContentView(root);
    setTimeout(function() {
        if(!scroll.isAttachedToWindow() || scroll.getDisplay().getDisplayId()!==d ||
            !(horizontal?scroll.canScrollHorizontally(1):scroll.canScrollVertically(1)))
            throw Error("VD_SCROLL_NOT_READY");
        console.log("V97=SCROLL_READY");
    },250);
})(__DISPLAY__,__HORIZONTAL__);
'''


def scroll_page(displayId, horizontal=False):
    """Standalone Rhino fixture. Own and stop this run after scroll() tests."""
    if type(displayId) is not int or displayId<=0:
        raise ValueError("positive virtual display ID required")
    if type(horizontal) is not bool:
        raise TypeError("horizontal must be bool")
    return (_SCROLL.replace('__DISPLAY__',json.dumps(displayId))
            .replace('__HORIZONTAL__',json.dumps(horizontal)))


def scroll(engine,horizontal=False):
    """Each call positions the single scroll view, then checks a real listener's offset."""
    if type(horizontal) is not bool:
        raise TypeError("horizontal must be bool")
    axis='Horizontal97' if horizontal else 'Vertical97'
    if engine in ('node','nodejs'):
        if horizontal:
            return {}
        setup=r'''
            const d=require("plugins").getDisplayInfo();
            if(!d||!(d.displayId>0)||d.width!==720||d.height!==1280)throw Error("VD_SCROLL_UNBOUND");
            const a=require("accessibility");
            function offset(){
                const nodes=a.tree().map(n=>n.raw());
                if(!nodes.length||!nodes.every(n=>n.displayId===d.displayId)||
                   nodes.filter(n=>n.desc==="Vertical97"&&n.className==="android.widget.ScrollView").length!==1) throw Error("VD_SCROLL_WRONG_PAGE");
                const row=nodes.find(n=>/^Offset97:\d+$/.test(n.text));
                if(!row)throw Error("VD_SCROLL_NO_OFFSET");
                return Number(row.text.slice(9));
            }
            const wait=ms=>new Promise(resolve=>setTimeout(resolve,ms));
            async function expect(y) {
                const end=Date.now()+1200;
                while(offset()!==y){
                    if(Date.now()>end)throw Error("VD_SCROLL_MISSED_"+y+"_"+offset());
                    await wait(50);
                }
            }
            async function move(to) {
                const ok=to?await a.scrollForward(0):await a.scrollBackward(0);
                await expect(to);
                if(ok!==true)throw Error("VD_SCROLL_APPLIED_BUT_FALSE");
            }
        '''
        return {'accessibility.'+name:'(async function(){'+setup+
                'const y='+str(y)+';if(offset()!==310-y)await move(310-y);await move(y);return true})()'
                for name,y in [('scrollForward',310),('scrollBackward',0)]}
    if engine not in ('rhino','quickjs'):
        raise ValueError(engine)
    probe=_guard(engine)+r'''
        function target(){
            var rows=desc("__AXIS__").find();
            if(rows.size()!==1||!/ScrollView$/.test(String(rows.get(0).className())))
                throw Error("VD_SCROLL_WRONG_PAGE");
            return rows.get(0);
        }
        function offset(){
            var node=textStartsWith("Offset97:").findOnce();
            if(!node||!/^Offset97:\d+$/.test(String(node.text())))throw Error("VD_SCROLL_NO_OFFSET");
            return Number(String(node.text()).slice(9));
        }
        function expect(y){
            var end=Date.now()+1200;
            while(offset()!==y) {
                if(Date.now()>end)throw Error("VD_SCROLL_MISSED_"+y+"_"+offset());
                sleep(50);
            }
        }
        var v=target(), to=__TO__;
        if(offset()!==310-to){
            var ready=to?v.scrollBackward():v.scrollForward();
            expect(310-to);
            if(!ready)throw Error("VD_SCROLL_SETUP_FAILED");
        }
        target();
        var ok=__CALL__();
        expect(to);
        if(ok!==true)throw Error("VD_SCROLL_APPLIED_BUT_FALSE");
        return true;
    '''
    names=[('scrollRight',310),('scrollLeft',0)] if horizontal else [
        ('scrollForward',310),('scrollBackward',0),('scrollDown',310),('scrollUp',0),
        ('automator.scrollDown',310),('automator.scrollUp',0)]
    return {name:'(function(){'+probe.replace('__AXIS__',axis).replace('__TO__',str(y))
                 .replace('__CALL__',name)+'})()' for name,y in names}
