"""UI contracts exercised in a fresh run_test process with no foreground UI.

A checked probe operates on an unattached view, local event or value object.
A negative probe checks a specific validation branch BEFORE any host action.
Do not substitute real device input or ask for accessibility here.
"""


def call(body, *, deferred=False):
    return ('(async ' if deferred else '(') + 'function(){' + body + '})()'


def reject(expr, error, *, deferred=False):
    prefix = 'await ' if deferred else ''
    return (call('try{' + prefix + expr + ';return false}catch(x){return /'
                 + error + '/.test(String(x))}', deferred=deferred), 'negative')


def checked(body, *, deferred=False):
    return call(body, deferred=deferred), 'checked'


def node_contract(module, key):
    api = '(require("' + module + '"))'
    expr = api + '.' + key
    if module == 'floating_window' and key in ('FloatingWindow','createWindow','create','rawWindow'):
        constructor = 'new ' if key=='FloatingWindow' else ''
        return checked('const w='+constructor+expr+'({initialPosition:{x:13,y:19}});'
                       'try{const p=w.getPosition();return p.x===13&&p.y===19&&!w.isShowing()}'
                       'finally{w.close()}')
    if module == 'root_automator':
        if key in ('RootAutomator','RootAutomator2'):
            return checked('const w=new '+expr+'();'
                           'try{return await w.flush()===true}finally{await w.exit()}', deferred=True)
        if key in ('createRootAutomator','createRootAutomator2'):
            return reject(expr+'({adb:true,root:true})','不能同时启用',deferred=True)
    if module == 'ui':
        if key=='startActivity':
            return reject(expr+'(null)', '需要一个 Activity 子类')
        # No Activity is attached in a CLI script. Check the offline fallback.
        if key in ('currentActivity','getCurrentActivity'):
            return checked('return String('+expr+'())==="[NodeUI Activity]"')
        if key=='getWindow':
            return checked('const w='+expr+'();return w.__nodeUiMarker==="Window"'
                           '&&String(w.getDecorView())==="[NodeUI View]"')
    if module in ('accessibility', 'ui_selector', 'selector', 'ui_object'):
        # These are the public snapshot constructors. Supply local value data and
        # only read properties; invoking a node action would query a real window.
        if key == 'NodeView':
            return checked('const raw={path:[],text:"local",bounds:[1,2,5,9]};'
                           'const v=new ' + expr + '({raw});raw.text="changed";'
                           'return v.text==="local" && v.bounds.width===4')
        if key == 'UiObject':
            return checked('const v=new ' + expr + '({path:[],text:"local",enabled:true});'
                           'return v.text()==="local"&&v.enabled()===true')
        if key == 'Rect':
            return checked('const r=new ' + expr + '(1,2,9,16);'
                           'return r.width===8&&r.height===14&&r.centerX===5&&r.centerY===9')
        if key == 'NotFoundError':
            return checked('const v=new ' + expr + '("absent");'
                           'return v instanceof Error&&v.message==="absent"&&v.name==="NotFoundError"')
        if key == 'treePage':
            return reject(expr + '(0)', r'treePage\.limit 必须 >= 1')
        if key == 'waitFor':
            return reject(expr + '({unknownApi97:true},1)', '未知选择器字段.*unknownApi97')
    if module == 'lazy_ui_object' and key == 'LazyUiObject':
        return checked('const {UiObject}=require("ui_object");'
                       'const v=new ' + expr + '(new UiObject({path:[],id:"test:id/local"}));'
                       'return v.fullId==="test:id/local"&&v.id==="local"&&v.root===v')
    if module == 'accessibility':
        if key=='enableService':
            return reject(expr+'([])', 'enableService.*options 必须是对象', deferred=True)
        if key=='off':
            return checked('const a='+api+';const r=a.off("local97",()=>{});'
                           'return r.on===a.on&&r.off===a.off')
        if key in ('status', 'statusSync'):
            return checked('const r=' + expr + '();'
                           'return typeof r.ready==="boolean"&&typeof r.enabled==="boolean"')
        invalid = {
            'click': ('(NaN,NaN)', 'x 必须是整数'),
            'longClick': ('(NaN,NaN)', 'x 必须是整数'),
            'press': ('(NaN,NaN,0)', 'x 必须是整数'),
            'swipe': ('(NaN,NaN,NaN,NaN,0)', 'x1 必须是整数'),
            'gesture': ('([],0)', 'points 必须是非空数组'),
            'performGesture': ('([],0)', 'points 必须是非空数组'),
            'performGestures': ('([])', '至少需要一个手势'),
        }
        if key in invalid:
            args, error = invalid[key]
            return reject(expr + args, error, deferred=True)
        if key == 'performGlobalAction':
            return reject(expr + '("INVALID_API_97")', '未知全局动作.*INVALID_API_97')
        if key == 'on':
            return reject(expr + '("api97",null)', '监听必须是函数')
    if module == 'dialogs':
        if key == 'build':
            return checked('const o={};const b=' + expr + '(o);'
                           'return b.title("local").message("m").cancelable(false)===b'
                           '&&o.title==="local"&&o.message==="m"&&o.cancelable===false')
        if key == 'buildDialog':
            return checked('const d=await ' + expr + '({title:"local"});'
                           'return d.isShowing()===false', deferred=True)
        if key == 'setDefaultDialogType':
            return checked('const d=' + api + ';const old=d.defaultDialogType;'
                           'try{d.setDefaultDialogType("overlay");return d.defaultDialogType==="overlay"}'
                           'finally{d.setDefaultDialogType(old)}')
        if key in ('alert','prompt','confirm'):
            return reject(expr + '({windowType:"INVALID_API_97"})',
                          '窗口类型只支持 app', deferred=True)
        if key == 'showDialog':
            return reject(expr + '([])', 'properties 必须是对象', deferred=True)
        if key in ('showAlertDialog','showConfirmDialog','showInputDialog'):
            return reject(expr + ('("","",[])' if key=='showInputDialog' else '("",[])'),
                          'properties 必须是对象', deferred=True)
        if key in ('showSelectDialog','showSingleChoiceDialog','showMultiChoiceDialog'):
            return reject(expr + '("",false)', 'items 必须是字符串数组', deferred=True)
    if module == 'ui':
        xml = """'<vertical><text text="Local97" /></vertical>'"""
        if key in ('inflate', 'inflateXml'):
            return checked('const v=' + expr + '(' + xml + ');'
                           'return String(v.getChildAt(0).getText())==="Local97"')
        if key == 'inflateBatch':
            return checked('const vs=' + expr + '(' + xml + ',2);'
                           'return vs.length===2&&String(vs[1].getChildAt(0).getText())==="Local97"')
        if key == 'defaultThemeContext':
            return checked('const c=' + expr + '();return c.getResources().getDisplayMetrics()!=null')
        if key=='findViewById':
            return checked('return '+expr+'(null)===null')
        if key=='setMainActivity':
            return reject(expr+'(null)', '需要一个 Activity 子类')
        if key=='afterFirstFrame':
            return reject(expr+'(null,null)', 'afterFirstFrame 需要函数')
        if key == 'run':
            return checked('return ' + expr + '(()=>97)===97')
        if key == 'runOnUiThread':
            return checked('let flag=0;await ' + expr + '(()=>{flag=97});return flag===97', deferred=True)
        if key == 'post':
            return checked('return await new Promise(resolve=>' + expr + '(()=>resolve(true),2))', deferred=True)
        if key == 'Widget':
            return checked('const w=new ' + expr + '();return w.hasAttribute("dummy")===false')


def legacy_contract(engine, module, key):
    quick = engine == 'quickjs'
    if module == 'ui':
        if key == 'Widget':
            return checked('var w=new ui.Widget();w.defineAttr("local");'
                           'w.setAttr(null,"local","abc");return w.hasAttr("local")&&w.getAttr(null,"local")==="abc"')
        if key == 'registerWidget':
            return reject('ui.registerWidget("probe97",null)',
                          '需要组件名和构造函数' if quick else 'widget should be a class-like function')
        if key in ('findView','findById','findByStringId','inflate'):
            code = """var v=ui.inflate('<vertical><text id="probe97" text="Local97" /></vertical>');"""
            if key=='inflate':
                return checked(code+'return String(v.getChildAt(0).getText())==="Local97"')
            if key=='findByStringId':
                return checked(code+'return String(ui.findByStringId(v,"probe97").getText())==="Local97"')
            if not quick:
                return checked(code+'var old=ui.view;try{ui.view=v;return String(ui.'+key+
                               '("probe97").getText())==="Local97"}finally{ui.view=old}')
    if module == 'ui':
        if key=='post':
            if quick:
                return checked('return await new Promise(r=>ui.post(()=>r(true),2))',deferred=True)
            return checked('var l=new java.util.concurrent.CountDownLatch(1);'
                           'ui.post(function(){l.countDown()},2);'
                           'return l.await(1500,java.util.concurrent.TimeUnit.MILLISECONDS)')
        if key=='useAndroidResources':
            if quick:
                return reject('ui.useAndroidResources()', 'androidResources')
            return checked('var r=ui.R;return r!=null && ui.useAndroidResources()===r')
        if quick:
            xml = """ui.inflate('<vertical><text id="probe97" text="Local97" /></vertical>')"""
            if key in ('findById','findView'):
                return checked('return ui.'+key+'("missing97")===null')
            if key in ('setText','setVisibility','getText','getAttr','setBackgroundColor'):
                return reject('ui.'+key+'("missing97","text")',r'ui\.layout\(\) must be called first')
            if key=='run':
                return checked('return ui.run(function(){return 97})===97')
            if key=='performClick':
                return checked('var v='+xml+';return ui.performClick(v.getChildAt(0))===false')
            if key=='replaceAccessibilityAction':
                return checked('var v='+xml+'.getChildAt(0);'
                               'return ui.replaceAccessibilityAction(v,"click",null,null)===v')
            if key in ('bindStudioInput','bindStudioSlider'):
                tag='input' if key=='bindStudioInput' else 'seekbar'
                # UI-thread invocation is mandatory. No attached UI root exists in run_test.
                return reject("""ui.run(function(){var v=ui.inflate('<"""+tag+""" id="field97"/>');"""
                              'ui.'+key+'(v,{})})', '缺少组件控件、UI 根或事件回调')
    if quick and module=='drawing' and key=='show':
        return reject('drawing.show({renderer:"invalid97"})','renderer must be canvas or imgui')
    if module=='automator' and key in ('switchToInputMethod','switchToInputMethodWithId'):
        # The native backend rejects the empty name before reading IME settings.
        return call('return automator.'+key+'("")===false'), 'negative'
    if module=='global' and key=='newInjectableWebClient':
        if quick:
            return reject('newInjectableWebClient().getUrl()', 'newInjectableWebClient 只有 inject')
        return checked('var c=newInjectableWebClient();'
                       'return c instanceof android.webkit.WebViewClient&&'
                       'String(c.getClass().getSimpleName())==="InjectableWebClient"')
    if module=='touch' and key=='create':
        # The session backend is lazy and exits without dispatching anything.
        return checked('var s=touch.create({backend:"adb"});'
                       'try{if(!s.isAdb()||s.isClosed()||s.pointerCount()!==0)return false}'
                       'finally{s.exit()}return s.isClosed()')
    if module=='global':
        if key=='RootAutomator2':
            return checked('var count=RootAutomator2.liveCount(),s=new RootAutomator2({adb:true});'
                           'try{if(!s.isAdb()||RootAutomator2.liveCount()!==count+1)return false}'
                           'finally{s.exit()}return RootAutomator2.liveCount()===count')
        if key=='Canvas':
            return checked('var c=new Canvas(3,4);c.drawColor(-1);'
                           'return c.getWidth()===3&&c.getHeight()===4')
        if key=='KeyEvent':
            return checked('var e=new KeyEvent(0,29);return e.getKeyCode()===29&&e.getAction()===0')
        if key=='$selector':
            return checked('var s=$selector();return s.text("Local97").clickable(true)===s')
        if key=='setScreenMetrics' or quick and key=='SetScreenMetrics':
            # A headless :script process need not have an Activity, so static
            # display scale may be uninitialised. Read the actual script-local
            # dimensions and restore even a pre-existing custom design size.
            runtime = ('Java.type("com.stardust.autojs.engine.QuickJsApiExtensions")'
                       '.forEngine(Number(engines.myEngine().id)).getRuntime()' if quick else 'runtime')
            return checked('var m='+runtime+'.getScreenMetrics();'
                           'function read(n){var f=m.getClass().getDeclaredField(n);'
                           'f.setAccessible(true);return f.getInt(m)}'
                           'var w=read("mDesignWidth"),h=read("mDesignHeight");'
                           'try{'+key+'(97,103);return read("mDesignWidth")===97&&read("mDesignHeight")===103}'
                           'finally{'+key+'(w,h)}')
        if quick and key in ('animateView','objectAnimator'):
            setup = """var v=ui.inflate('<text text="Local97"/>');"""
            if key=='animateView':
                return checked(setup+'return animateView(v,{alpha:0.5},0)===v')
            return checked(setup+'return objectAnimator(v,"alpha",1,0.5,0)===true')
    if module=='ui':
        if key=='layoutFile':
            return reject('ui.layoutFile("/dev/null/probe97.xml")',
                          'ENOTDIR|Not a directory|FileNotFoundException.*probe97|ENOENT')
        if quick and key=='setContentView':
            return reject('ui.setContentView(null)','需要未挂载的 View')
        if not quick and key=='statusBarColor':
            return reject('ui.statusBarColor("invalid97")','Unknown color')
        if not quick and key=='layout':
            # run_test has no Activity. Skip the call if a UI script uses the probe.
            return reject("""typeof activity==='undefined' && ui.layout('<text/>')""",
                          '需要在ui模式下运行')
    if module in ('global','automator'):
        method = key if module=='global' else module+'.'+key
        if quick:
            counts = {'click':'two','press':'three','longClick':'two','swipe':'five'}
            if key in counts:
                return reject(method+'()',key+'.*requires '+counts[key]+' integers')
            if key in ('gesture','gestureAsync','gestures','gesturesAsync'):
                args = '(null)' if key.startswith('gestures') else '(1,null)'
                return reject(method+args,'cannot be converted to JSONArray')
        else:
            if key in ("press","swipe","gesture","gestureAsync"):
                return reject(method+"()",r"Can.t find method .*\."+key+r"\(")
            if key in ('gestures','gesturesAsync'):
                return reject(method+'([1,null])','Cannot read property.*null|Cannot get property.*null')
    if module=='global' and not quick and key in ('findOf','findOneOf','findAndReturnList'):
        arg = '(v,1)' if key=='findAndReturnList' else '(v)'
        value = 'x' if key=='findOneOf' else 'x.get(0)'
        return checked('var node=android.view.accessibility.AccessibilityNodeInfo.obtain();'
                       'try{node.setText("Local97");'
                       'var v=com.stardust.automator.UiObject.Companion.createRoot(node);'
                       'var x='+key+arg+';return String('+value+'.text())==="Local97"}'
                       'finally{node.recycle()}')
    if module=='auto':
        if key=='registerEvent':
            return reject('auto.registerEvent("local",null)', '需要事件回调函数')
        if key=='registerEvents':
            return reject('auto.registerEvents([])', '需要无障碍事件名数组')
        if key=='getWindowRoot':
            return checked('return auto.getWindowRoot(null)===null')
        if quick and key=='setWindowFilter':
            return reject('auto.setWindowFilter(1)','窗口过滤器需要函数')
    if module in ('auto','automator') and key=='setFlags':
        return reject(module+'.setFlags("api97Invalid")','unknown flag.*api97Invalid')
    if module in ('auto','automator') and key=='setMode' or module=='global' and key in ('auto','$auto'):
        method=key if module=='global' else module+'.setMode'
        return reject(method+'("api97Invalid")','unknown mode.*api97Invalid')
    if quick and module=='global':
        if key in ('findOf','findOneOf','findAndReturnList'):
            return reject(key+'(null)', 'expects a UiObject')
        if key in ('runOnMainThread','runOnUiThread','postToMain'):
            return checked('return '+key+'(function(){return 97})===97')
    if module=='dialogs':
        if key=='build':
            if quick:
                return checked('var d=dialogs.build({title:"Local97"});'
                               'try{return d.isShowing()===false}finally{d.close()}')
            return checked('var d=dialogs.build({title:"Local97"});'
                           'try{return !d.isShowing()}finally{ui.run(function(){d.dismiss()})}')
        if key=='setDefaultDialogType':
            return checked('var old=dialogs.getDefaultDialogType();'
                           'try{dialogs.setDefaultDialogType("app");return String(dialogs.getDefaultDialogType())==="app"}'
                           'finally{dialogs.setDefaultDialogType(String(old))}')
    if quick and module=='floaty':
        if key=='touchRegionInfo':
            return checked('var r=floaty.touchRegionInfo();return typeof r.supported==="boolean"')
        if key=='exists':
            return call('return floaty.exists(-97)===false'), 'negative'
        if key in ('getWindow','windowById'):
            return reject('floaty.'+key+'(-97)','窗口不存在或已关闭.*97')


def modern_dialog(key):
    dialog='require("dialogs")'
    if key=='buildDialog':
        return checked('var d=await require("dialogs").buildDialog({title:"Local97"});'
                       'try{return !d.isShowing()}finally{d.close()}',deferred=True)
    if key=='setDefaultDialogType':
        return checked('var old=dialogs.getDefaultDialogType(),api='+dialog+';'
                       'try{api.setDefaultDialogType("app");return dialogs.getDefaultDialogType()==="app"}'
                       'finally{api.setDefaultDialogType(old)}')
    # QuickJS rejects malformed custom views before handing them to Android.
    if key.startswith('show'):
        bad='{customView:{}}'
        args={'showDialog':bad,'showAlertDialog':'"",'+bad,'showConfirmDialog':'"",'+bad,
              'showInputDialog':'"","",'+bad,'showSelectDialog':'"",[],'+bad,
              'showSingleChoiceDialog':'"",[],0,'+bad,'showMultiChoiceDialog':'"",[],[],'+bad}
        if key in args:
            return reject(dialog+'.'+key+'('+args[key]+')', 'customView 需要 XML 或未挂载的 View',deferred=True)


def cases(inventory):
    for engine, access, module, name in inventory:
        key = name.removeprefix(module + '.')
        if engine == 'nodejs' and access == 'require':
            test = node_contract(module, key)
        elif engine=='quickjs' and access=='require' and module=='dialogs':
            test=modern_dialog(key)
        elif engine in ('rhino','quickjs') and access == 'global':
            test = legacy_contract(engine, module, key)
        else:
            continue
        if test:
            yield engine, access, name, *test
