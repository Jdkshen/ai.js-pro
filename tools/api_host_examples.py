"""Parameter and return contracts for AI.js Pro host APIs.

See engine assets/modules/{common-api,__*__,qjs-*,pro-modern-*}.js, node24/
{prelude,ui,modules/*}.js and com.stardust.autojs.runtime.api. Known differences
are selected before rendering; example imports depend on the actual access path.
"""
from functools import lru_cache

_VOID = '无返回值。'
_FIELD = '属性，直接读取。'
_PATH = 'path 字符串，绝对路径或相对工作目录的路径。'
_PKG = 'packageName 字符串，应用包名。'
_TEXT = '字符串。'
_OPT = '可选 options 对象。'
_MODE = "path 字符串，可选 mode 为 r、w 或 a，分别表示读、覆盖、追加，可选 encoding 默认 UTF-8。"
_INTENT = 'options 对象，按需填写 action、packageName、className、data、type、extras、flags。'
_CFG = '可选 config 对象，支持 arguments 脚本参数和 path 模块查找路径。'
_MSG = '...args 任意值，按顺序格式化输出。'


@lru_cache(maxsize=None)
def _records(engine, access):
    node = engine == 'nodejs'
    qjs = engine == 'quickjs'
    rhino = engine == 'rhino'
    req = access == 'require'
    records = {}

    def add(name, params, result, example):
        group = name.split('.')[0]
        if req and name != group:
            example = 'const ' + group + ' = require("' + group + '");\n' + example
        records[name] = dict(params=params, returns=result, example=example)

    def method(name, args='', result=_VOID, example=''):
        add(name, args or '无参数。', result, name + '(' + example + ');')

    def field(name, what):
        add(name, _FIELD, what, 'console.log(' + name + ');')

    for module in ('files io storages engines app ui console dialogs floaty floating_window '
                   'events threads timers http axios shell').split():
        if req:
            add(module, 'require 接收模块名字符串 "' + module + '"。', '模块导出对象。' if module != 'axios' else '可调用的 HTTP 客户端，带请求方法。', 'const ' + module + ' = require("' + module + '");')
    # Files.java and common-api.js share the Android host filesystem.
    method('files.cwd', result='字符串，当前脚本的工作目录。')
    method('files.getSdcardPath', result='字符串，共享存储路径。可访问范围受系统授权限制。')
    field('files.sdcardPath', '字符串，共享存储路径。')
    method('files.join', 'parent 字符串，后跟一个或多个子路径字符串。', '字符串，拼接后的路径。', '"assets", "data.json"')
    method('files.getHumanReadableSize', 'bytes 数字，字节数。', '带单位的大小字符串。', '2048')
    for suffix, result in {
        'getExtension':'文件扩展名字符串，不带点。',
        'getName':'含扩展名的文件名字符串。',
        'getNameWithoutExtension':'去掉最后一个扩展名后的字符串。',
        'dirname':'父目录字符串。没有父目录时可能为空。',
        'path':'按工作目录解析得到的路径字符串。',
        'getSimplifiedPath':'适合显示的简化路径字符串。',
        'exists':'布尔值，文件或目录是否存在。',
        'isFile':'布尔值，路径是否指向普通文件。',
        'isDir':'布尔值，路径是否指向目录。',
        'isEmptyDir':'布尔值，是否为已存在且为空的目录。',
        'stat':'文件信息对象，含路径、大小、修改时间、可读和可写标志。',
        'mkdir':'布尔值，创建成功或目录已存在时为 true。',
        'ensureDir':'布尔值，用于创建父目录。已有目录可再用 isDir 确认。',
        'create':'布尔值，本次是否成功创建。以 / 结尾时创建目录。',
        'createWithDirs':'布尔值，自动准备父目录，文件已存在时返回 false。',
        'createIfNotExists':'布尔值，本次新建文件时为 true。',
        'readBytes':'Uint8Array，文件的原始字节。' if qjs else '字节序列，可通过 length 取长度。',
        'readAssets':'字符串，从 APK 内的 assets 读取文本。',
        'observe':'文件观察器对象。使用完毕后应停止观察。',
    }.items():
        sample = '"demo"' if suffix in ('mkdir','isEmptyDir','isDir','observe') else '"demo/note.txt"'
        if suffix == 'readAssets':
            sample = '"modules/common-api.js"'
        method('files.' + suffix, 'path 字符串，相对 assets 根目录。' if suffix == 'readAssets' else _PATH, result, sample)
    for key in ('list', 'listDir'):
        method('files.' + key, _PATH + '可选 filter(name) 函数，返回 true 时保留该名称。', '文件和子目录的名称数组。', '".", function(name) { return /[.]js$/.test(String(name)); }')
    for key in ('read', 'readText'):
        method('files.' + key, _PATH + '可选 encoding 字符串，默认 UTF-8。', _TEXT, '"note.txt", "UTF-8"')
    for key in ('write','writeText','append'):
        method('files.' + key, 'path 路径字符串，text 文本，可选 encoding 字符串，默认 UTF-8。' + ('追加到文件末尾。' if key == 'append' else '会覆盖已有内容。'), '成功返回 true，写入异常会抛出。' if key == 'writeText' else _VOID, '"sample-" + Date.now() + ".txt", "Hello", "UTF-8"')
    for key in ('writeBytes', 'appendBytes'):
        method('files.' + key, 'path 路径字符串，bytes 字节序列。' + ('会覆盖原文件。' if key=='writeBytes' else '在原文件末尾追加。'), _VOID, '"sample-" + Date.now() + ".bin", files.readBytes("input.bin")')
    for key in ('files.open','io.open'):
        add(key, _MODE, '流对象。读模式可调用 read，写模式可调用 write。完成后必须 close。', 'var f = ' + key + '("note.txt", "r");\ntry { console.log(f.read()); } finally { f.close(); }')
    field('io.files', '文件模块，提供路径与文件操作。')
    for key in ('remove', 'removeDir', 'copy', 'move', 'rename', 'renameWithoutExtension'):
        params, sample = _PATH, 'p'
        if key in ('copy','move'):
            params, sample = 'from 源路径和 to 目标路径，均为字符串。建议用绝对路径并确保目标不存在。', 'p, p + ".copy"'
        if key.startswith('rename'):
            label = '不含扩展名，将保留原扩展名。' if key.endswith('Extension') else '含扩展名。'
            params = _PATH + 'newName 同目录的新文件名，' + label
            sample = 'p, "archived-" + Date.now()' + ('' if key.endswith('Extension') else ' + ".txt"')
        if key == 'removeDir':
            params += '递归删除目录，执行前确认目录归属。'
        add('files.'+key, params, '布尔值，操作成功时为 true。', 'var p = files.path("demo-" + Date.now() + ".txt");\nif (' + ('!files.exists(p) && files.mkdir(p)' if key == 'removeDir' else 'files.create(p)') + ') console.log(files.' + key + '(' + sample + '));')
    for key in ('dir','emptyDir','extension','file','humanReadableSize','name','nameWithoutExtension','simplifiedPath'):
        alt = ('is' if key in ('dir','emptyDir','file') else 'get') + key[0].upper() + key[1:]
        add('files.' + key, _FIELD, 'Rhino 从 Java 方法暴露的名称。需要参数时显式调用 files.' + alt + '。', records['files.'+alt]['example'])

    method('storages.create', 'name 非空字符串，同名存储共享数据。', '存储对象，可用 get、put、contains、remove、clear 读写。', '"example.preferences"')
    for key in ('remove','removeStorage'):
        if not (key=='remove' and req and node):
            add('storages.' + key,'name 存储名称字符串，清空该命名空间。',_VOID,'var key = "example." + Date.now();\nstorages.create(key).put("n", 1);\nstorages.' + key + '(key);')
    # Node flat storage and namespace storage expose different remove methods.
    if req and node:
        for key, params, ret, args in [
            ('get','key 字符串，可选 name 存储名。','存储的字符串，缺失时为空。','"title", "example"'),
            ('put','key 字符串，value 会转为字符串，可选 name 存储名。','写入操作的宿主结果。','"title", "Demo", "example"'),
            ('clear','name 存储名字符串，清空该存储。','清空操作的宿主结果。','"demo." + Date.now()'),
            ('remove','key 字符串，可选 name 存储名。','删除操作的宿主结果。','"demo." + Date.now(), "example"'),
        ]:
            method('storages.'+key,params,ret,args)
    method('engines.broadcast','event 事件名字符串，后续可传可序列化的参数。','无返回值。向运行中的脚本广播，接收端需要监听同名事件。','"jobProgress", 97')
    method('engines.myEngine',result='当前脚本引擎或其代理对象。')
    method('engines.capabilities','可选 engine 名称字符串，省略时检查当前引擎。','引擎能力说明对象，含当前探测或静态参考结果。','"'+engine+'"')
    method('engines.suggestEngine','source 待分析的脚本文本字符串。','推荐对象，含 engine、reason 等字段。','"console.log(42)"')
    for key in ('all','getRunningEngines'):
        method('engines.'+key,result='正在运行的脚本引擎对象列表。')
    method('engines.execScript','name 任务名字符串，source 脚本源码字符串。' + _CFG,'脚本执行句柄。只表示启动请求已接受。','"sum", "console.log(2 + 3)"')
    for key in ('execScriptFile','execAutoFile'):
        method('engines.'+key,'path 脚本路径字符串。'+_CFG,'脚本执行句柄。','"./worker.'+('auto' if key=='execAutoFile' else 'js')+'"')
    method('engines.startFloatingController','path 脚本路径。'+_CFG+'第三个参数 options.runImmediately 为可选布尔值。','悬浮控制器对象，需悬浮窗权限。','"./worker.js", {}, {runImmediately: false}')
    for key in ('stopAll','stopAllAndToast'):
        add('engines.' + key,'无参数。请求停止所有脚本，包含当前脚本。QuickJS 可能先执行完当前同步语句。', '数字，请求停止的脚本数。' if key=='stopAll' else _VOID, 'function stopAllAfterConfirmation() {\n  engines.' + key + '();\n}')

    # Application and broadcast interfaces.
    pkg = '"com.jdkshen.aijspro"'
    intent = '{action:"android.intent.action.VIEW", data:"https://example.org/"}'
    method('app.getAppName',_PKG,'应用名称字符串。包不可见或不存在时可能为空。',pkg)
    method('app.getPackageName','name 应用名称字符串。','匹配到的包名字符串，找不到时可能为空。','"AI.js Pro"')
    method('app.getAppInfo',_PKG,'应用信息 JSON 字符串。' if rhino else '含包名、标签和版本的应用信息。',pkg)
    for key in ('getInstalledApps','getInstalledPackages','getInstalledPackageList','getInstalledApplicationList'):
        raw = key.endswith('List')
        method('app.'+key,'flags 为 Android PackageManager 查询标志整数。' if raw or qjs else '可选 options 对象，按需指定 get 和 match 过滤标记。',('Java 列表' if raw else '数组')+'，受系统包可见性限制。', '0' if raw or qjs else '')
    method('app.getApkInfo','path 本地 APK 文件路径字符串。','PackageInfo 对象，解析失败可能为 null。','files.path("demo.apk")')
    method('app.isInstalled',_PKG,'布尔值，系统能否找到该应用。',pkg)
    for key, ret in [('getVersionCode','宿主版本号数字。'),('getVersionName','宿主版本名称字符串。'),('getClipboard','剪贴板文本，受系统限制。'),('getTopActivity','当前宿主顶部 Activity 或其摘要，无可用窗口时为空。'),('getCurrentActivity','当前 Activity 或 null。'),('getFileProviderAuthority','FileProvider 的 authority 字符串。')]:
        method('app.'+key,result=ret)
    method('app.setClipboard','text 字符串，会替换当前剪贴板内容。',_VOID,'"示例"')
    method('app.toast','text 要显示的提示字符串。',_VOID,'"就绪"')
    for key, value in [('packageName','宿主应用的包名字符串。'),('versionName','宿主版本名称字符串。'),('versionCode','宿主版本号数字。'),('fileProviderAuthority','文件 URI 的 authority 字符串。'),('autojs','宿主应用信息对象。'),('currentActivity','当前宿主 Activity 或 null。'),('topActivity','顶部 Activity 或 null。'),('installedPackageList','系统可见的已安装包列表。')]:
        field('app.'+key,value)
    # JavaBean aliases may require arguments. Use the explicit getter.
    for key, alt in [('apkInfo','getApkInfo'), ('appInfo','getAppInfo'), ('appName','getAppName'),('installedApplicationList','getInstalledApplicationList'),('pathFromUri','getPathFromUri')]:
        getter = 'app.'+alt
        if key=='pathFromUri':
            method(getter,'uri 字符串或 Uri 对象。','可解析的文件路径字符串，无法定位时可能为 null。','"file:///sdcard/demo.txt"')
        add('app.'+key,_FIELD,'Rhino 反射属性名称。输入参数请传给 '+getter+'。',records[getter]['example'])
    method('app.parseUri','uri 字符串。','Android Uri 或对应的宿主代理。','"https://example.org/"')
    method('app.getUriForFile',_PATH,'FileProvider 内容 URI，路径必须位于允许分享的目录内。','files.path("demo.txt")')
    method('app.openUrl','url 含协议的地址字符串，交给系统处理。',_VOID,'"https://example.org/"')
    for key in ('intent','makeIntent','intentToShell'):
        method('app.'+key,_INTENT,'命令行参数字符串，不执行命令。' if key=='intentToShell' else 'Android Intent 对象。',intent)
    for key in ('launchPackage','launch','launchApp','openAppSetting','openAppSettings'):
        method('app.'+key,'name 应用名称字符串。' if key=='launchApp' else _PKG,'布尔值，表示启动请求是否成功。','"AI.js Pro"' if key=='launchApp' else pkg)
    for key in ('viewFile','editFile'):
        method('app.'+key,_PATH,'交给系统选择处理应用，不返回文件内容。','files.path("demo.txt")')
    uninstall_result = ('返回宿主调用结果。' if node else
                        '返回布尔值，表示是否发起请求。' if qjs and access == 'global' else _VOID)
    add('app.uninstall',_PKG,uninstall_result+'发起系统卸载确认，仍需用户同意。请通过安装状态确认结果。','function requestRemoval(packageName) {\n  app.uninstall(packageName);\n}')
    method('app.startActivity',_INTENT,'提交启动请求，不返回界面或业务结果。',intent)
    method('app.startService',_INTENT,'提交启动请求，部分引擎返回系统提供的 ComponentName。','{packageName:"org.example.demo", className:"org.example.demo.SyncService"}')
    method('app.sendEmail','options 邮件对象，含 email、subject、text 等字段。','打开邮件客户端，仍需用户确认。','{subject:"示例", text:"你好"}')
    method('app.sendBroadcast',_INTENT,'提交广播，不返回接收器的执行结果。','{action:"org.example.demo.UPDATED", packageName:"org.example.demo"}')
    method('app.sendLocalBroadcastSync','intent Android Intent 对象。',_VOID,'app.intent({action:"org.example.demo.UPDATED"})')
    reg = 'var receiver = app.registerBroadcastReceiver("org.example.demo.UPDATED", function() { console.log("updated"); });'
    for key in ('registerBroadcastReceiver','unregisterBroadcastReceiver'):
        listen = key.startswith('register')
        add('app.'+key,'filter 为 action 字符串或过滤对象，listener 为广播回调函数。' if listen else 'receiver 注册时返回的句柄。','注册句柄，退出时解除监听。' if listen else '布尔值，是否成功移除监听。',reg+'\nsetTimeout(function() { app.unregisterBroadcastReceiver(receiver); }, 3000);')
    add('app.unregisterAllBroadcastReceivers','无参数。会移除当前脚本已注册的全部广播监听。','移除操作结果，具体值因引擎而异。','function cleanupReceivers() { app.unregisterAllBroadcastReceivers(); }')
    for key in ('setTopActivity','setCurrentActivity'):
        add('app.'+key,'activity 为 Android Activity，仅供宿主管理生命周期。',_VOID,'// 宿主内部签名，不建议脚本更改窗口归属。\nfunction syncActivity(activity) { app.'+key+'(activity); }')
    add('app.forScriptDisplay','target 为宿主 ScriptUiDisplay 对象。','与该显示目标关联的 AppUtils。','function bindDisplay(target) { return app.forScriptDisplay(target); }')

    # Rhino requires an explicit UI directive for layout examples.
    if rhino:
        for key in ('io.files','io.open','app.packageName'):
            records[key]['params'] = 'dev-1896 起支持。' + records[key]['params']

    # UI. Standalone XML examples use script strings rather than Rhino E4X.
    xml = "'<vertical><text id=\"tip\" text=\"就绪\" /></vertical>'"
    root = 'ui.layout(' + xml + ');\n'
    layout_result = '已设置的根 View。' if node else ('数字，宿主分配的界面编号。' if qjs else _VOID)
    method('ui.layout','xml 布局字符串。',layout_result,xml)
    method('ui.layoutFile','path XML 布局文件路径字符串。',layout_result,'"./page.xml"')
    for key in ('inflate','inflateXml'):
        method('ui.'+key,'xml 布局字符串，可选 parent 父容器与 attachToParent 布尔值。','创建的 View 或其代理。',xml)
    method('ui.inflateBatch','layoutOrXml 布局字符串，count 数量，可选 parent 父容器。','创建的视图数组。',xml+', 2')
    method('ui.setContentView','view 根视图对象。',layout_result,'ui.inflate('+xml+')')
    for key in ('findById','findView','findViewById'):
        add('ui.'+key,'id 为控件标识字符串。','控件或代理，找不到时可能为空。',root+'var tip = ui.'+key+'("tip");')
    add('ui.findByStringId','view 起点视图，id 控件标识字符串。','匹配的控件或 null。',root+'var tip = ui.findByStringId(ui.view, "tip");')
    for key, typ, value, ret in [
        ('getAttr','name 属性名字符串','"text"','属性值。'),('getText','','',_TEXT),('setText','text 文本字符串','"新标题"',_VOID),
        ('setBackgroundColor','color 颜色字符串','"#6A61CE"',_VOID),('setVisibility','visibility 数字，0 显示、4 隐藏占位、8 隐藏不占位','0',_VOID),
        ('performClick','','','布尔值，View 是否处理点击。'),
        ('replaceAccessibilityAction','action 为 click 或 long_click，label 说明文字，callback 处理函数','"click", "显示提示", function() { return true; }','在已有控件上替换指定动作。'),
    ]:
        add('ui.'+key,'id 控件标识字符串'+('，'+typ if typ else '')+'。',ret,root+'ui.'+key+'("tip"'+(', '+value if value else '')+');')
    method('ui.isUiThread',result='布尔值，当前执行线程是否为 Android UI 线程。')
    for k, p, ret in [
        ('run','fn 回调函数。'+('Node 在当前 JS 线程调用函数，原生操作由桥接层调度。' if node else '在 UI 线程执行。'),'回调的结果。'),
        ('post','fn 回调函数，可选 delay 毫秒延迟。',_VOID if rhino else '定时器句柄。JS 回调在脚本线程执行。'),
        ('runOnUiThread','fn 回调函数，原生界面操作由宿主调度。','Promise，完成后取得回调结果。')]:
        method('ui.'+k,p,ret,'function() { console.log("ready"); }'+(', 50' if k=='post' else ''))
    for key in ('finish','close'):
        add('ui.'+key,'无参数。关闭当前脚本界面。',_VOID,root+'setTimeout(function() { ui.'+key+'(); }, 2000);')
    for key, ret in [('getWindow','Android Window 或宿主代理对象。'), ('currentActivity','当前 Activity 或宿主代理对象。'),('getCurrentActivity','当前 Activity 或宿主代理对象。'),('useAndroidResources','项目资源对象，需已有 Android 资源。'), ('loadAndroidResources','项目 Android 资源加载结果。')]:
        method('ui.'+key,result=ret)
    method('ui.statusBarColor','color 颜色值，支持十六进制颜色字符串。',_VOID,'"#6756C8"')
    add('ui.registerWidget','name 字符串，自定义标签名称。widget 为控件构造器。',_VOID,'function register(WidgetClass) { ui.registerWidget("customTip", WidgetClass); }')
    for key in ('setMainActivity','startActivity'):
        add('ui.'+key,'Ctor 为 ui.Activity 的子类，可选 options 对象。','界面启动信息，需在有效的界面脚本环境调用。','class Page extends ui.Activity {\n  get layoutXml() { return '+xml+'; }\n}\nui.'+key+'(Page);')
    add('ui.afterFirstFrame','view 目标视图，callback 首帧回调。','注册首帧监听，返回值不作为绘制结果。','function listen(view) { ui.afterFirstFrame(view, function() { console.log("ready"); }); }')
    for key, desc in [('R','项目资源 ID 表。'),('activity','Activity 对象或空值。'),('view','当前布局根视图或空值。'),('emitter','界面事件分发对象。'),('projectTheme','工程样式中解析到的颜色表。'),('projectStyleName','当前项目样式名称字符串。'),('bindingContext','布局表达式求值所用的上下文对象。'),('uiThread','布尔值，当前是否在主线程。'),('imageLoader','异步图片加载接口。'),('defaultThemeContext','默认主题上下文。'),('activityLifecycle','界面生命周期事件对象。'),('MATCH_PARENT','数字 -1，填充父容器。'),('WRAP_CONTENT','数字 -2，按内容决定尺寸。')]:
        field('ui.'+key,desc)
    if rhino:
        add('ui.emitter', _FIELD, '界面事件分发对象。非 UI 脚本没有 Activity 时返回 null。', 'var emitter = ui.emitter;\nif (emitter) console.log("UI ready");')
    if qjs:
        add('ui.R', _FIELD, '项目资源 ID 表。先在启用 androidResources 的工程中调用 ui.useAndroidResources()，加载前为 undefined。', 'ui.useAndroidResources();\nvar ids = ui.R;')
    add('ui.Activity','供页面类继承。','基类，结合 ui.setMainActivity 使用。','class Demo extends ui.Activity { get layoutXml() { return '+xml+'; } }')
    add('ui.Widget','自定义组件基类。','组件构造器。','var BaseWidget = ui.Widget;')
    for key, callbacks in [('bindStudioInput','onText, onCommit'),('bindStudioSlider','onStartTrackingTouch, onProgressChanged, onStopTrackingTouch')]:
        handlers = ',\n      '.join(n+': function() {}' for n in callbacks.split(', '))
        add('ui.'+key,'view 已挂载到当前 UI 的原生控件，events 回调对象，含 '+callbacks+'。',
            '返回解除监听的函数。绑定、解除均在 UI 线程执行。',
            'function bind(view) {\n  var release;\n  ui.run(function() {\n'
            '    release = ui.'+key+'(view, {\n      '+handlers+'\n    });\n'
            '  });\n  return function() { ui.run(function() { release(); }); };\n}')

    # Logging and interactive input.
    for key in ('log','info','verbose','warn','error','print','debug','trace'):
        method('console.'+key,_MSG,_VOID,'"合计", 6 + 7 + 9')
    method('console.assert','value 断言条件，可选 message 字符串。',_VOID + '条件不成立时可能抛错或写错误日志。','2 + 2 === 4, "sum"')
    for key in ('time','timeEnd','timeLog'):
        head='' if key=='time' else 'console.time("scan");\n'
        add('console.'+key,'可选 label 计时标签字符串，开始与结束要同名。',_VOID,head+'console.'+key+'("scan");')
    for key in ('show','hide','clear'):
        add('console.'+key,'无参数。'+('会清除可见日志。' if key=='clear' else ''),_VOID,'function changeConsole() { console.'+key+'(); }')
    for key, params, arg in [('setTitle','title 标题字符串。','"任务进度"'),('setPosition','x、y 屏幕坐标数字。','30, 80'),('setSize','width、height 宽高数字。','540, 420')]:
        method('console.'+key,params,_VOID,arg)
    method('console.rawInput','可选提示文字。','用户输入的原始文本。请在可等待输入的脚本线程调用。','"输入名称"')
    add('console.input','可选提示文字。'+('会对输入求值。请勿传入不可信内容。' if rhino else ''),'求值后的数据。' if rhino else '输入结果。优先使用 rawInput 读取文本。','function readTrustedInput() { return console.input("输入值"); }')
    method('console.getGlobalLogConfig',result='日志配置副本对象，尚未配置时为 null。')
    method('console.setGlobalLogConfig','options 对象，可含 rootLevel 日志级别、file 日志路径。','配置副本，仅对本引擎生效。' if qjs else '可通过 getGlobalLogConfig 读取生效配置。','{rootLevel:"INFO"}')
    for key,arg in [('count','"pass"'),('countReset','"pass"'),('group','"section"'),('groupCollapsed','"details"'),('groupEnd',''),('profile','"demo"'),('profileEnd','"demo"'),('timeStamp','"created"')]:
        method('console.'+key,'可选 label 字符串。' if arg else '',_VOID+('仅在连接检查器时可见。' if key.startswith('profile') or key=='timeStamp' else ''),arg)
    method('console.table','data 数组或对象，可选 properties 字段名数组。',_VOID,'[{id:1, done:true}]')
    for k in ('dir','dirxml'):
        method('console.'+k,'value 待检查的值。',_VOID,'{count:3}')
    add('console.Console','stdout 可写流，可选 stderr 可写流。','独立的 Console 实例。','var sink = new console.Console(process.stdout, process.stderr);')
    method('console.context','name 上下文名称字符串。','检查器中的控制台上下文对象，依赖当前 Node 版本。','"demo"')
    method('console.createTask','name 任务名字符串。','用于检查器跟踪的任务对象。','"load"')
    # Dialog aliases have synchronous and async variants.
    for key in ('setDefaultDialogType','getDefaultDialogType'):
        method('dialogs.'+key,'type 类型字符串，app 使用应用窗口，overlay 需要悬浮窗权限。' if key.startswith('set') else '','当前默认弹窗类型。' if key.startswith('get') else _VOID,'"app"' if key.startswith('set') else '')
    field('dialogs.defaultDialogType','当前默认弹窗类型字符串。')
    for key, args, example, ret in [
        ('alert','可选 content 正文字符串','"通知", "已完成"','无业务值'),
        ('confirm','可选 content 正文字符串','"确认", "继续吗？"','布尔值'),
        ('prompt','message 和 defaultValue 字符串' if node else '可选 prefill 预填文本','"姓名", "请输入", ""' if node else '"姓名", ""','输入字符串或 null'),
        ('rawInput','可选 prefill 预填文本','"名称", ""','输入字符串或 null'),
        ('input','prefill 表达式文本，会求值，仅限可信输入','"算式", "1+1"','求值结果'),
        ('select','items 选项字符串数组','"选择", ["A","B"]','从 0 开始的序号，取消时为 -1'),
        ('singleChoice','items 选项字符串数组，可选 index 默认选中项','"选择", ["A","B"], 0','选中序号或 -1'),
        ('multiChoice','items 选项字符串数组，可选 indices 默认选中序号数组','"选择", ["A","B"], [0]','选中的序号数组')]:
        short = 'title 标题字符串，'+args
        result = 'Promise，完成值为'+ret+'。' if node else (
            ret+'。在脚本线程等待对话框结果。' if qjs else ret+'。传回调时结果交给回调。UI 线程不传回调时返回 Promise。')
        code = 'dialogs.'+key+'('+example+')'
        add('dialogs.'+key,short+('。' if node or qjs else '，可选 callback 回调函数。'),result,'function readTrusted() { return '+code+'; }' if key=='input' else code+';')
    for key,args,extra,ret in [
        ('Alert','','','无业务值'), ('Confirm','','','布尔值'),
        ('Input',', ""','，prefill 预填字符串','文本或 null'),
        ('Select',', ["A","B"]','，items 选项数组','选中序号或 -1'),
        ('SingleChoice',', ["A","B"], 0','，items 选项数组和 index 默认序号','选中序号或 -1'),
        ('MultiChoice',', ["A","B"], [0]','，items 选项数组和 indices 默认序号数组','序号数组，取消时可能为 null')]:
        method('dialogs.show'+key+'Dialog','title 标题字符串'+extra+'，可选 properties 配置对象。','Promise，完成值为'+ret+'。','"示例"'+args+', {}')
    for key in ('build','showDialog','buildDialog'):
        method('dialogs.'+key,'properties 弹窗配置对象，如 title、content、positive。',('Promise，完成值为弹窗句柄。' if key!='build' else ('同步返回链式构建器。' if node else '弹窗句柄。'))+('构造后再调用 show() 显示。' if key!='showDialog' else ''),'{title:"示例", content:"已完成", positive:"确定"}')
    # Overlay control.
    method('floaty.checkPermission',result='布尔值，当前是否有悬浮窗权限。')
    method('floaty.requestPermission',result='打开授权页。回到脚本后再次调用 checkPermission 确认。')
    for key in ('window','rawWindow'):
        add('floaty.'+key,'xml 布局字符串，需悬浮窗权限。','悬浮窗对象，用完调用 close()。','if (floaty.checkPermission()) {\n  var w = floaty.'+key+'('+xml+');\n  setTimeout(function() { w.close(); }, 2000);\n}')
    for key in ('exists','windowById','getWindow'):
        method('floaty.'+key,'id 已创建窗口的编号。','是否存在的布尔值。' if key=='exists' else '匹配的窗口对象或空值。','1')
    method('floaty.supportsTouchRegion',result='布尔值，是否支持自定义触摸区域。')
    method('floaty.touchRegionInfo',result='触摸区域能力信息。')
    for module in ('floaty','floating_window'):
        add(module+'.closeAll','无参数，关闭脚本的全部悬浮窗。','操作结果，按具体窗口状态确认。','function closeWindows() { '+module+'.closeAll(); }')
    method('floating_window.canDrawOverlays',result='当前悬浮窗权限状态。')
    method('floating_window.manageDrawOverlays',result='发起系统设置跳转，返回后检查 canDrawOverlays。')
    for key in ('createWindow','create','rawWindow','show','FloatingWindow'):
        cmd=('new ' if key=='FloatingWindow' else '')+'floating_window.'+key+'({text:"示例"})'
        add('floating_window.'+key,'options 配置对象，含 text、x、y 等。','已显示的悬浮窗句柄。' if key=='show' else '悬浮窗实例，需调用实例的 show() 显示。','var w = '+cmd+';')
    add('floating_window.close','handleOrId 为 show 返回的句柄或窗口编号。','布尔值，是否关闭。','function closeWindow(w) { return floating_window.close(w); }')
    field('floating_window.version','模块版本字符串。')
    field('floating_window.legacyRebuild','是否使用旧版窗口重建方式的布尔值。')
    for key in ('DIM_BEHIND','FULLSCREEN','KEEP_SCREEN_ON','LAYOUT_IN_SCREEN','LAYOUT_NO_LIMITS','NOT_FOCUSABLE','NOT_TOUCHABLE','SECURE','WATCH_OUTSIDE_TOUCH'):
        field('floating_window.FLAG_'+key,'Android 窗口标志整数，可用按位或组合。')
    # Event emitter APIs.
    for key in ('on','once','addListener','prependListener','prependOnceListener','off','removeListener'):
        fn = 'function ready() { console.log("ready"); }\n'
        if key in ('off','removeListener'):
            fn += 'events.on("ready", ready);\n'
        add('events.'+key,'name 事件名字符串，listener 回调函数。取消时须传同一个函数对象。','当前事件分发器。',fn+'events.'+key+'("ready", ready);')
    for k in ('emit','emitSync'):
        method('events.'+k,'name 事件名字符串，后面可带任意事件参数。','布尔值，是否有匹配的监听器。','"ready", 42')
    for key in ('listeners','rawListeners','listenerCount','removeAllListeners'):
        method('events.'+key,'name 事件名字符串。',{'listenerCount':'当前监听器数量。','removeAllListeners':'当前事件分发器。'}.get(key,'监听器数组。'),'"ready"')
    for k,v in [('eventNames','已注册的事件名数组。'),('getMaxListeners','每个事件允许的最大监听器数量。'),('getTouchEventTimeout','触摸事件超时时间，单位毫秒。'),('isFingerprintGestureAvailable','布尔值，指纹手势是否可用。'),('emitter','新的事件分发器。'),('stopObservingFingerprintGesture','停止监听指纹手势。'),('stopObserving','当前事件分发器。'),('removeAllTouchListeners','当前事件分发器。')]:
        method('events.'+k,result=v)
    for key, label in [('setTouchEventTimeout','timeout 毫秒数。'),('setMaxListeners','count 监听器上限整数。'),('setKeyInterceptionEnabled','可选 key 按键名，enabled 是否拦截。请避免拦截系统按键。')]:
        method('events.'+key,label,'当前分发器。' if key=='setMaxListeners' or qjs else _VOID,'false' if key=='setKeyInterceptionEnabled' else '100')
    for key in ('Key','Touch','Toast','Notification','FingerprintGesture','Gesture','Clip'):
        add('events.observe'+key,'无参数，需要设备或系统允许相应事件监听。','布尔值，是否成功开始观察。' if qjs or key=='FingerprintGesture' else _VOID,'function startObserver() { return events.observe'+key+'(); }')
    for key in ('onKeyDown','onceKeyDown','onKeyUp','onceKeyUp','removeAllKeyDownListeners','removeAllKeyUpListeners'):
        remove=key.startswith('remove')
        method('events.'+key,'keyName 按键名字符串'+('。' if remove else '，listener 按键回调。监听前调用 observeKey。'),'当前事件分发器。','"volume_up"'+('' if remove else ', function() { console.log("key"); }'))
    for key in ('Touch','Notification','Toast'):
        method('events.on'+key,'listener 事件回调函数。先调用 events.observe'+key+'()。','当前事件分发器。','function() { console.log("received"); }')
    if qjs:
        method('events.broadcast','name 事件名字符串，后面可附加数据。','广播发送结果。','"ready", 1')
    else:
        field('events.broadcast','跨脚本事件分发器。')
    for key,desc in [('maxListeners','监听器上限整数。'),('touchEventTimeout','触摸事件超时时间，单位毫秒。'),('fingerprintGestureAvailable','布尔值，指纹识别手势是否可用。'),('bus','事件总线对象。')]:
        field('events.'+key,desc)
    add('events.EventEmitter','无参数。','事件分发器实例。','var bus = new events.EventEmitter();')
    add('events.keyInterceptionEnabled',_FIELD,'Rhino Java 映射名称，使用 setKeyInterceptionEnabled 显式控制拦截。','function releaseKeys() { events.setKeyInterceptionEnabled(false); }')
    for key,args in [('onGesture','gestureId 数字'),('onPrimaryClipChanged','无参数'),('onKeyEvent','keyCode 数字，event 为 KeyEvent 对象')]:
        add('events.'+key,args+'。宿主分发事件用。',_VOID,'// 注册监听请使用 events.on，不要手动派发系统事件。\nvar dispatch = events.'+key+';')

    method('events.cancelPendingEmitAsync',result='布尔值，是否取消了待派发事件。')
    add('events.recycle','无参数。仅在脚本结束时调用，停止监听。',_VOID,'function releaseObservers() { events.recycle(); }')

    # Timers and WorkManager are separate lifecycles.
    for kind in ('Interval','Timeout','Immediate'):
        args='callback 函数，'+('' if kind=='Immediate' else 'delay 毫秒数，')+'可选后续参数会传给回调。'
        start='var id = timers.set'+kind+'(function() { console.log("tick"); }'+('' if kind=='Immediate' else ', 100')+');'
        end='timers.clear'+kind+'(id);'
        add('timers.set'+kind,args,'数字，当前引擎内的定时器标识。',start+('\nsetTimeout(function() { '+end+' }, 500);' if kind=='Interval' else ''))
        add('timers.clear'+kind,'id 来自 timers.set'+kind+' 的数字标识。','布尔值，是否取消对应回调。',start+'\n'+end)
        low=kind.lower()
        add('timers.'+low,_FIELD,'Rhino 反射名称。创建定时器请显式调用 timers.set'+kind+'。',records['timers.set'+kind]['example'])
    for name, desc in [('getMainTimer','主脚本定时器。'),('getTimerForCurrentThread','当前线程定时器，未初始化时可能为空。'),('getTimerForCurrentOrMainThread','当前线程定时器，缺少时使用主脚本定时器。'),('getTimerForThread','指定线程定时器，未初始化时可能为空。'),('hasPendingCallbacks','布尔值，是否还存在待执行的回调。')]:
        arg = name=='getTimerForThread'
        method('timers.'+name,'thread 脚本线程对象。' if arg else '',desc,'threads.getMainThread()' if arg else '')
        if name.startswith('get'):
            alias=name[3].lower()+name[4:]
            add('timers.'+alias,_FIELD,desc,records['timers.'+name]['example'] if arg else 'var timer = timers.'+alias+';')
    add('timers.newTimer','runtime 当前脚本的 ScriptRuntime 实例，供宿主使用。','新的 Timer 对象。','function makeTimer(runtime) { return timers.newTimer(runtime); }')
    add('timers.recycle','无参数，释放计时器。仅在结束时调用。',_VOID,'function cleanup() { timers.recycle(); }')
    for key in ('TimedTask','IntentTask'):
        method('timers.get'+key,'id 任务编号数字。','任务对象，未找到时为 null。','1')
        method('timers.query'+key+'s','可选 filter 过滤对象，可按 path 查询。','符合条件的任务数组。','{path: files.path("worker.js")}')
        add('timers.remove'+key,'id 本脚本创建的任务编号数字。','布尔值，是否成功删除。','function removeOwnTask(id) { return timers.remove'+key+'(id); }')
    for key in ('getAllTasks','getAllIntentTasks','getTaskCount'):
        method('timers.'+key,result='定时任务数量。' if key=='getTaskCount' else '任务数组。')
    for key, opts, desc in [
        ('Daily', 'time:"09:00"', 'time 为每日执行时刻字符串'),
        ('Weekly', 'time:"09:00", daysOfWeek:["一","五"]','time 执行时间和 daysOfWeek 星期数组'),
        ('Disposable','date:Date.now()+60000','date 为执行时间的毫秒时间戳'),
        ('OneTime','date:Date.now()+60000','date 为执行时间的毫秒时间戳'),
        ('Intent','action:"org.example.demo.UPDATED"','action 触发动作字符串'),
        ('ActivityIntent','action:"android.intent.action.VIEW"','action 触发动作字符串'),
        ('BroadcastIntent','action:"org.example.demo.UPDATED"','action 广播动作字符串')]:
        op='timers.add'+key+'Task'
        add(op,'options 对象，含 path 脚本路径和 '+desc+'。','IntentTask 任务对象。' if key.endswith('Intent') else 'TimedTask 任务对象。','function schedule(path) { return '+op+'({path:path, '+opts+'}); }')

    # Threads
    method('threads.currentThread',result='当前脚本线程或工作线程的句柄。')
    method('threads.getMainThread',result='当前脚本的主线程对象。')
    field('threads.mainThread','当前脚本的主线程对象。')
    method('threads.hasRunningThreads',result='布尔值，是否有运行中的工作线程。')
    method('threads.disposable',result='用于线程间一次性交付值的对象。')
    method('threads.lock',result='互斥锁对象，解锁应放在 finally 中。')
    method('threads.createPool','corePoolSize 和 maxPoolSize 为线程数整数，可选 keepAliveTime 毫秒。','脚本线程池，结束时调用 shutdown。','1, 2')
    add('threads.pool','options 对象，含 corePoolSize、maxPoolSize、keepAliveTime 毫秒。','线程池对象。','var pool = threads.pool({corePoolSize:1,maxPoolSize:2});\npool.shutdown();')
    add('threads.atomic','可选 initial 初始整数，默认 0。'+('dev-1896 起限 JS 安全整数，可作为直接参数传给 threads.start 共享。' if node else ''),'整数计数对象，可调用 get、set、incrementAndGet 和 compareAndSet。','var total = threads.atomic(0);\nconsole.log(total.incrementAndGet());')
    method('threads.start','fn 任务函数。'+('子线程独立执行，不捕获主线程作用域。' if not rhino else ''),'线程句柄，可检查 isAlive() 或请求 interrupt()。','function() { console.log("worker"); }')
    method('threads.exec',('dev-1896 起支持。' if node else '')+'name 任务名字符串，source 脚本源码字符串，args 通过 __args 传入。','与 threads.start 相同的线程句柄。','"demo", "console.log(__args.count)", {count:3}')
    for key in ('shutDownAll','exit'):
        add('threads.'+key,'无参数。仅用于脚本收尾。',_VOID,'function finishThreads() { threads.'+key+'(); }')

    # Network code snippets build local configs. Request examples use callbacks
    # or promises; real requests are explicit user actions, never smoke tests.
    method('http.client',result='底层 OkHttpClient 对象。')
    method('http.buildRequest','url 地址字符串，options 含 method、headers 和 body。','OkHttp Request 对象，尚未发送。','"https://example.org/", {method:"GET"}')
    for key in ('request','get','post','postJson','postMultipart'):
        data, args = '', ''
        if key.startswith('post'):
            data = 'fields 表单对象，' if key=='postMultipart' else 'data 请求数据，'
            args = ', {message:"hello"}'
        add('http.'+key,'url 地址字符串，'+ data + 'options 请求选项对象，可选 callback(response, error)。','同步调用返回响应对象，可查看 statusCode 和 body。传回调时请在回调中处理结果。','function send(url) {\n  http.'+key+'(url'+args+', '+('{method:"GET"}' if key=='request' else '{}')+', function(res, err) {\n    if (err) { console.warn(String(err)); return; }\n    console.log(res.statusCode, res.body.string());\n  });\n}')
    for key in ('get','delete','head','options','post','put','patch','request'):
        data=key in ('post','put','patch')
        args='{url:url, method:"GET"}' if key=='request' else ('url, {message:"hello"}' if data else 'url')
        params='config 含 url 和 method 等选项。' if key=='request' else 'url 地址字符串，'+('data 请求体，' if data else '')+'可选 config 对象。'
        add('axios.'+key,params,'Promise，成功返回含 status、data 和 headers 的响应。默认拒绝非 2xx，可用 validateStatus 自定义。','async function send(url) {\n  const res = await axios.'+key+'('+args+');\n  return res.data;\n}')
    for key in ('create','createLegacy'):
        method('axios.'+key,'可选 config 对象，含 baseURL、headers、timeout 毫秒等。','带独立配置的 Axios 客户端。','{timeout:5000}')
    method('axios.getUri','config 含 url 和可选 params 查询参数。','拼接后的 URL 字符串，不发请求。','{url:"https://example.org/", params:{page:2}}')
    method('axios.isCancel','error 任意错误对象。','是否为取消错误的布尔值。','new Error("example")')
    method('axios.isAxiosError','error 任意错误对象。','是否为 Axios 错误的布尔值。','new Error("example")')
    method('axios.all','values 结果或 Promise 数组。','Promise，完成后得到按原顺序排列的结果数组。','[Promise.resolve(1), Promise.resolve(2)]')
    method('axios.spread','fn 以多个独立参数调用的函数。','接收数组并把元素展开传给 fn 的函数。','function(a, b) { return a + b; }')
    for key in ('Cancel','CanceledError','AxiosError'):
        add('axios.'+key,'message 错误信息字符串。','取消错误对象。' if key!='AxiosError' else 'AxiosError 实例。','var error = new axios.'+key+'("demo");')
    add('axios.CancelToken','executor 接收取消函数的回调。也可使用静态 source()。','取消令牌，source() 返回含 token 和 cancel 的对象。','const source = axios.CancelToken.source();\nsource.cancel("取消");')
    for key, label in [('defaults','客户端默认配置对象。'),('default','默认导出的客户端。'),('Axios','Axios 类型或兼容入口。优先用 create() 创建客户端。'),('interceptors','请求和响应拦截器管理对象。'),('name','JS 函数名字符串。'),('length','JS 形参数量数字。')]:
        field('axios.'+key,label)

    # Shell uses explicit, read-only examples and never requests elevation.
    method('shell.checkAccess','type 字符串，检查已授权的执行通道。', 'Promise，完成后得到是否可用的布尔值。' if node else '布尔值，通道是否可用。','"adb"')
    method('shell.isRootAvailable',result='Promise，完成后得到布尔值。' if node else '布尔值，只表示是否发现可用的执行入口。')
    method('shell.getDefaultShellOptions',result='当前默认执行选项的副本对象。')
    for key in ('setDefaultShellOptions','setDefaultOptions'):
        add('shell.'+key,'options 默认执行配置对象。','成功返回 true。' if node else _VOID,'function configure() { return shell.'+key+'({root:false}); }')
    add('shell.exec','command 命令字符串，可选 options 执行选项。','Promise，完成值含退出码 code、标准输出 result 和错误 error。','shell.exec("echo hello").then(function(r) { console.log(r.code, r.result); });')
    add('shell.createShell',_OPT,'带 exec 和 exit 方法的 Shell 对象。虚拟屏中不支持交互式 Shell。','async function demo() {\n  const sh = shell.createShell();\n  try { return await sh.exec("echo hello"); } finally { await sh.exit(); }\n}')
    for key,params,args in [('Tap','x 和 y 屏幕坐标数字。','x, y'),('Swipe','x1、y1、x2、y2 为起止坐标数字，duration 为可选毫秒数。','x1, y1, x2, y2, duration'),('SendKey','key 按键码。','key'),('InputText','text 文本字符串。','text'),('KeyEvent','keyCode(key) 接收按键码。','key')]:
        add('shell.'+key,params,'Promise，命令执行失败时拒绝。' if key!='KeyEvent' else '按键操作对象，keyCode 方法返回 Promise。','function perform('+args+') { return shell.'+key+('.keyCode' if key=='KeyEvent' else '')+'('+args+'); }')
    if rhino:
        for key, contract in records.items():
            if key.startswith('ui.'):
                contract['example'] = '"ui";\n' + contract['example']
    return records


def describe(name: str, engine: str, access: str):
    """Resolve one complete host member; caller selects available names."""
    value = _records(engine, access).get(name)
    return value.copy() if value else None
