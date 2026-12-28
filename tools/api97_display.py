"""vdscript-only probes for the 720x1280 Probe97 fixture. No primary display fallback."""


def _legacy(engine, mode):
    runtime = ('Java.type("com.stardust.autojs.engine.QuickJsApiExtensions").forEngine('
               'Number(engines.myEngine().id)).getRuntime()') if engine=='quickjs' else 'runtime'
    guard = ('var d=$plugins.getDisplayInfo(),rt='+runtime+';'
             'if(!d||!(d.displayId>0)||d.width!==720||d.height!==1280||'
             '!rt.getScriptDisplay()||rt.getScriptDisplay().getId()!==d.displayId||'
             '!/^(Remote)?UiSelector$/.test(String(rt.selector().getClass().getSimpleName())))'
             'throw Error("VD_PROBE97_UNBOUND");'
             'var bridge=rt.accessibilityBridge,df=bridge.getClass();'
             'while(df&&String(df.getSimpleName())!=="AccessibilityBridge")df=df.getSuperclass();'
             'var fld=df.getDeclaredField("scriptDisplayId");fld.setAccessible(true);'
             'if(fld.getInt(bridge)!==d.displayId)throw Error("VD_BRIDGE_MISMATCH");')
    fixture = ('var b=text("Probe97").findOnce();'
               'if(!b||String(b.text())!=="Probe97"||!text("Tail97").exists())'
               'throw Error("VD_PROBE97_MISSING");')
    def check(statement):
        return '(function(){'+guard+fixture+statement+'})()'
    if mode=='denied':
        # These guarded actions terminate in SimpleActionAutomator or the
        # display-only literal parser. Never exercise back, home, enter or del.
        def rejected(expr, reason, prefix=''):
            return check(prefix+'try{'+expr+';return false}catch(e){if(/'+reason+
                         '/.test(String(e)))return true;throw e}')
        negative = {k:rejected(k+'()', '虚拟屏不支持该全局操作.*未发送到主屏')
                    for k in ('notifications','quickSettings','recents','splitScreen','powerDialog')}
        negative['automator.headsetHook']=rejected('automator.headsetHook()', '虚拟屏不能发送手机耳机按键')
        for k in ('switchToInputMethod','switchToInputMethodWithId'):
            negative['automator.'+k]=rejected('automator.'+k+'("")','虚拟屏不能更改手机的系统输入法')
        for k in ('Shell','RootAutomator','$RootAutomator','RootAutomator2'):
            # Only the VD prelude exposes these stubs. Never construct an
            # actual interactive shell or a root device wrapper as a fallback.
            marker='if(String('+k+').indexOf("VD_SHELL_UNSUPPORTED")<0)throw Error("VD_NO_STUB");'
            negative[k]=rejected('new '+k+'()', 'VD_SHELL_UNSUPPORTED', marker)
        negative['touch.create']=rejected('touch.create({backend:"adb"})','虚拟屏不支持.*直连输入设备')
        guard_shell = ('if(String(rt.getRootShell().getClass().getSimpleName())!=="DisplayShell")'
                       'throw Error("VD_BAD_SHELL");')
        # Direction keys and OK are now valid. Exercise them only with api98_dpad's receiver.
        keys=('Camera','Power','Menu','VolumeUp','VolumeDown','KeyCode')
        for k in keys:
            args='(-97)' if k=='KeyCode' else '()'
            negative[k]=rejected(k+args,'VD_SHELL_UNSUPPORTED',guard_shell)
            if engine=='quickjs':
                negative['keys.'+k]=check(guard_shell+'return keys.'+k+args+'===false')
        if engine=='quickjs':
            for k,args in (('key','(-97)'),('keyevent','(-97)'),('roll','(1,1)')):
                negative['rawInput.'+k]=check(guard_shell+'return rawInput.'+k+args+'===false')
        return negative
    if mode=='absent':
        absent='var s=text("MissingProbe97_0001");'
        return {k:check(absent+'return '+test) for k,test in {
            'find':'s.find().empty()===true',
            'findOnce':'s.findOnce()===null',
            'findOne':'s.findOne(100)===null',
            'exists':'s.exists()===false',
            'untilFind':'s.untilFind(100).empty()===true',
        }.items()}
    checks = {
        'exists':check('return exists()===true'),
        'waitFor':check('waitFor();return text("Probe97").exists()===true'),
        'currentPackage':check('return String(currentPackage())==="com.jdkshen.aijspro"'),
        'currentActivity':check('return /Script.*Activity/.test(String(currentActivity()))'),
    }
    for name, call in [('find','find()'), ('untilFind','untilFind(1200)')]:
        checks[name]=check('var a='+call+';for(var i=0;i<a.size();i++)'
                           'if(String(a.get(i).text())==="Probe97")return true;return false')
    for name, call in [('findOnce','findOnce(0)'), ('findOne','findOne(1200)'),
                       ('untilFindOne','untilFindOne()')]:
        checks[name]=check('var r='+call+';return r!=null&&String(r.className()).length>0')
    for part in ('Package','Activity'):
        checks['waitFor'+part]=check('var before=String(current'+part+'());if(!before)return false;'
                                     'waitFor'+part+'(before,40);return String(current'+part+'())===before')
    # Keep every pointer inside the measured button; a 2px move is sufficient
    # for a swipe API without cancelling the button's click callback.
    touch = (
        'var rect=b.bounds(),x=rect.centerX(),y=rect.centerY();'
        'if(x<5||y<5||x>=715||y>=1275||!b.clickable()||'
        'String(b.className())!=="android.widget.Button")throw Error("VD_BAD_BOUNDS");'
        'function count(){if(text("ready").exists())return 0;'
        'var el=textStartsWith("clicked").findOnce();if(!el)return -1;'
        'var m=/^clicked(\\d+)$/.exec(String(el.text()));return m?Number(m[1]):-1}'
        'var prev=count();if(prev<0)throw Error("VD_BAD_STATUS");')
    for prefix in ('','automator.'):
        for key,args in {
            'click':'x,y', 'longClick':'x,y', 'press':'x,y,80',
            'swipe':'x,y,x+2,y,90', 'gesture':'90,[x,y],[x+2,y]',
            'gestureAsync':'90,[x,y],[x+2,y]', 'gestures':'[90,[x,y],[x+2,y]]',
            'gesturesAsync':'[90,[x,y],[x+2,y]]',
        }.items():
            method=prefix+key
            checks[method]=check(touch+'var r='+method+'('+args+');'
                                 'return r!==false&&text("clicked"+(prev+1)).findOne(1500)!=null')
        for key in ('setText','input'):
            method=prefix+key
            seed='S'+('A' if prefix else 'G')
            value=seed+'97'
            # A false result after a completed write was observed on dev-1896.
            # Ensure noneditable siblings no longer taint the result and test
            # indexed writes and rejection of an absent editor on the same page.
            call=method+'("'+('97' if key=='input' else value)+'")'
            extra = ''
            if engine=='quickjs' and key=='setText':
                extra = ('if(r!==true||'+method+'(1,"bad97")!==false)return false;'
                         'for(const index of [-2,0.5]){try{'+method+'(index,"bad97");return false}'
                         'catch(e){if(!(e instanceof RangeError))throw e}}'
                         'if(String(field().text())!=="'+value+'")return false;'
                         'if('+method+'(0,"Index97")!==true||!text("Index97").findOne(900))return false;'
                         'if('+method+'(-1,"All97")!==true||!text("All97").findOne(900))return false;')
            checks[method]=check(
                'function field(){return editable(true).findOnce()}'
                'if(!field()||editable(true).find().size()!==1)return false;'
                'var before="'+seed+'";if(!field().setText(before))return false;'
                'try{if(!text(before).findOne(500))return false;var r='+call+';'
                'if(!text("'+value+'").findOne(900))return false;'
                'if(r===false)throw Error("VD_WRITE_APPLIED_BUT_FALSE");'+extra+'return true}'
                'finally{var e=field();if(e)e.setText("")}')
    # Rhino redirects getRootShell to DisplayShell; QuickJS likewise enters
    # DisplayShell.execute before executing any process. Restrict the commands
    # to motion within the test button, never key events or shell text input.
    shell_guard = ('if(String(rt.getRootShell().getClass().getSimpleName())!=="DisplayShell")'
                   'throw Error("VD_BAD_SHELL");')
    gestures = {'Tap':'x,y', 'Swipe':'x,y,x+2,y,90'}
    if engine=='quickjs':
        gestures.update({'rawInput.tap':'x,y', 'rawInput.press':'x,y,80',
                         'rawInput.swipe':'x,y,x+2,y,90'})
    for method,args in gestures.items():
        checks[method]=check(shell_guard+touch+'var r='+method+'('+args+');'
                             'return r!==false&&(r==null||r===true||r.code===0)&&'
                             'text("clicked"+(prev+1)).findOne(1500)!=null')
    if engine=='rhino':
        checks['SetScreenMetrics']=check(shell_guard+touch+
            'try{SetScreenMetrics(360,640);Tap(Math.round(x/2),Math.round(y/2));'
            'return text("clicked"+(prev+1)).findOne(1500)!=null}finally{SetScreenMetrics(720,1280)}')
    # Query display membership from the actual attached View. Never call
    # floaty.closeAll(), which may also own windows outside the test script.
    for key in ('floaty.rawWindow','floaty.window'):
        view = 'w.f97.javaView' if engine=='quickjs' else 'w.f97'
        checks[key]=check(
            'if(!floaty.checkPermission())throw Error("VD_NO_OVERLAY_PERMISSION");'
            'var w='+key+"""('<frame><text id="f97" text="Overlay97" /></frame>');"""
            'try{var v='+view+';var end=Date.now()+900;'
            'while(!v.isAttachedToWindow()&&Date.now()<end)sleep(25);'
            'return v.isAttachedToWindow()&&v.getDisplay().getDisplayId()===d.displayId'
            '&&String(v.getText())==="Overlay97"}finally{w.close()}')
    checks['automator.takeScreenshot']=check(
        'var img=automator.takeScreenshot();'
        'try{return img.getWidth()===720&&img.getHeight()===1280}finally{img.recycle()}')
    return checks


def _node(mode):
    guard = ('const d=require("plugins").getDisplayInfo();'
             'if(!d||!(d.displayId>0)||d.width!==720||d.height!==1280)'
             'throw Error("VD_PROBE97_UNBOUND");')
    fixture = ('const a=require("accessibility");'
               'function match(ns){return ns.length>0&&ns.every(n=>n.raw().displayId===d.displayId)'
               '&&["Probe97","Tail97"].every(s=>ns.some(n=>n.raw().text===s))}'
               'if(!match(a.tree()))throw Error("VD_PROBE97_MISSING");')
    def check(statement):
        return '(async function(){'+guard+fixture+statement+'})()'
    if mode=='denied':
        # Node24AutomationBridge checks mDisplay before any global action.
        # Node24HostBridge similarly rejects every subscription on bound runs.
        def rejected(k,args=''):
            return check('try{await a.'+k+'('+args+');return false}catch(e){'
                         'if(/虚拟屏不支持.*未操作主屏/.test(String(e)))return true;throw e}')
        keys=('recents','notifications','toggleRecents','openNotifications','openQuickSettings',
              'togglePowerDialog','toggleSplitScreen','sendKeyCodeHeadsethook','triggerAccessibilityButton',
              'triggerAccessibilityShortcut','showLauncherAllApps','openSettings','enableKeyEvents','lockScreen')
        negatives={'accessibility.'+k:rejected(k) for k in keys}
        negatives['accessibility.performGlobalAction']=rejected('performGlobalAction','"recents"')
        for k in ('nextEvent','nextEventOrNull'):
            negatives['accessibility.'+k]=rejected(k,'"__probe97",100')
        return negatives
    if mode=='absent':
        out={}
        for name in ('accessibility','selector','ui_selector'):
            selector='const api=require("'+name+'"),q={text:"MissingProbe97_0001"},s=api.select(q);'
            out[name+'.select']=check(selector+'return s.findOnce()===null&&s.find().empty()===true'
                                     '&&s.exists()===false&&(await s.firstOrNull())===null')
            out[name+'.waitFor']=check(selector+'return api.waitFor(q,100)===false')
        return out
    checks = {
        'accessibility.currentPackage':check('return a.currentPackage()==="com.jdkshen.aijspro"'),
        'accessibility.currentActivity':check('return /Script.*Activity/.test(a.currentActivity())'),
        'accessibility.dumpNodes':check('return match(a.dumpNodes())'),
        'accessibility.nodes':check('return match(a.nodes())'),
    }
    for module in ('selector','ui_selector','accessibility'):
        api='require("'+module+'")'
        checks[module+'.tree']=check('return match('+api+'.tree())')
        checks[module+'.snapshotInfo']=check('const s='+api+'.snapshotInfo();'
                                             'return s.nodes>=3&&s.complete===true&&s.truncated===false')
        if module!='accessibility':
            checks[module+'.root']=check('const n=await '+api+'.root();return n!=null&&'
                                          'n.raw().displayId===d.displayId&&n.raw().path.length===0')
    pointer = (
        'const b=a.tree().find(n=>n.raw().text==="Probe97").raw();'
        'if(!b.clickable||b.className!=="android.widget.Button")throw Error("VD_BAD_BUTTON");'
        'const [l,t,r,bt]=b.bounds,x=Math.floor((l+r)/2),y=Math.floor((t+bt)/2);'
        'if(x<5||y<5||x>=715||y>=1275)throw Error("VD_BAD_BOUNDS");'
        'function count(){const raw=a.tree().map(n=>n.raw());'
        'if(raw.some(n=>n.text==="ready"))return 0;'
        'const row=raw.find(n=>/^clicked\\d+$/.test(n.text));return row?Number(row.text.slice(7)):-1}'
        'const prev=count();if(prev<0)throw Error("VD_BAD_STATUS");')
    wait='await new Promise(resolve=>setTimeout(resolve,35))'
    for key,args in {
        'clickText':'"Probe97"', 'click':'x,y', 'longClick':'x,y', 'press':'x,y,80',
        'swipe':'x,y,x+2,y,90', 'gesture':'[[x,y],[x+2,y]],90',
        'performGesture':'[[x,y],[x+2,y]],90',
        'performGestures':'[new a.StrokeDescription([[x,y],[x+2,y]],90)]',
    }.items():
        checks['accessibility.'+key]=check(
            pointer+'if(await a.'+key+'('+args+')!==true)return false;'
            'const end=Date.now()+1300;do{if(count()===prev+1)return true;'+wait+
            '}while(Date.now()<end);return false')
    for key in ('inputText','setText'):
        checks['accessibility.'+key]=check(
            'function fields(){return a.nodes().filter(n=>n.raw().editable)}'
            'async function confirm(s){const end=Date.now()+900;do{'
            'if(fields()[0].text()===s)return true;'+wait+'}while(Date.now()<end);return false}'
            'const f=fields();if(f.length!==1||!f[0].setText("Seed"))return false;'
            'try{if(!(await confirm("Seed")))return false;'
            'if(!(await a.'+key+'("N97",0)))return false;'
            'return await confirm("'+('Seed' if key=='inputText' else '')+'N97")}'
            'finally{const e=fields();if(e.length===1)e[0].setText("")}')
    checks['accessibility.takeScreenshot']=check(
        'const img=await a.takeScreenshot();'
        'try{return img.getWidth()===720&&img.getHeight()===1280}finally{img.recycle()}')
    return checks


def _cases(engine, mode):
    if engine in ('nodejs','node'):
        return _node(mode)
    if engine in ('rhino','quickjs'):
        return _legacy(engine, mode)
    raise ValueError(engine)


def bodies(engine):
    return _cases(engine,'positive')


def denied(engine):
    return _cases(engine,'denied')


def absent(engine):
    return _cases(engine,'absent')
