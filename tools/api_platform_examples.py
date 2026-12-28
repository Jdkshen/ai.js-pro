"""Host services in the Node prelude and in Rhino / QuickJS compatibility layers."""
from functools import lru_cache
import api_host_examples


@lru_cache(maxsize=None)
def _records(engine, access):
    node = engine == 'nodejs'
    quick = engine == 'quickjs'
    entries = {}
    void = '无返回值。'

    def add(name, params, result, snippet):
        module = name.partition('.')[0]
        if access == 'require' and name != module:
            snippet = 'const ' + module + ' = require("' + module + '");\n' + snippet
        entries[name] = dict(params=params, returns=result, example=snippet)

    def field(name, result, example=None):
        add(name, '直接读取属性。', result, example or 'var value = ' + name + ';')

    def call(name, params='', result=void, args=''):
        add(name, params or '无参数。', result, name + '(' + args + ');')

    if access == 'require':
        for module in ('power_manager settings work_manager notification clip_manager toast handler_thread rhino '
                       'ui_object lazy_ui_object datastore media_projection root_automator').split():
            add(module,'require 接收字符串 "'+module+'"。','模块导出对象。','const '+module+' = require("'+module+'");')

    # Node's prelude packageRef, web platform globals and the two script host layers.
    if access == 'global' and node:
        for package, detail, sample in [
                ('android', 'Android 系统 API', 'var api = android.os.Build.VERSION.SDK_INT;'),
                ('androidx', '宿主已打包的 AndroidX 库', 'var flags = androidx.core.view.ViewCompat.LAYOUT_DIRECTION_LTR;'),
                ('com', '应用与依赖库', 'var view = com.google.android.material.button.MaterialButton;'),
                ('java', 'Java 标准库', 'var n = java.lang.Integer.parseInt("42");'),
                ('javax', 'Java 扩展库', 'var unit = javax.xml.XMLConstants.NULL_NS_URI;'),
                ('net', '以 net 开头的第三方库', 'var pkg = net.sf;\nconsole.log(String(pkg));'),
                ('org', '以 org 开头的库', 'var data = new org.json.JSONObject();\nconsole.log(String(data));')]:
            add(package, '包根无参数。用点号逐级访问，类名首字母大写。', detail+'的 Java 包代理。获取类代理不保证该类可实例化，须由宿主实际加载。', sample)
        add('Iterator', 'Iterator.from(source) 接收可迭代对象或迭代器。', '迭代器。next() 返回含 value 和 done 的对象。', 'const it = Iterator.from([4, 5]);\nconsole.log(it.next().value);')
        for name, obj, desc, snippet in [
                ('Navigator','navigator','运行环境信息对象。','console.log(navigator.language);'),
                ('Crypto','crypto','Web Crypto 接口实例。','const bytes = crypto.getRandomValues(new Uint8Array(4));'),
                ('SubtleCrypto','crypto.subtle','Web Crypto 异步操作接口。','const subtle = crypto.subtle;\nconsole.log(subtle instanceof SubtleCrypto);'),
                ('Performance','performance','性能时间线对象。now() 返回相对时间原点的毫秒数。','console.log(performance.now());')]:
            add(name, '接口类型，无需构造。直接读取全局 '+obj+'。', desc, snippet)
        add('CryptoKey', '用 crypto.subtle.generateKey(algorithm, extractable, keyUsages) 创建，依次传算法、是否允许导出、用途数组。', 'Promise。对称算法生成一个 CryptoKey，非对称算法可返回密钥对。', 'async function keyType() {\n  const key = await crypto.subtle.generateKey({name:"AES-GCM", length:128}, false, ["encrypt"]);\n  return key instanceof CryptoKey;\n}')
        add('PerformanceEntry', '从 performance.getEntriesByType(type) 取得。type 是记录类型字符串。', '返回记录数组。每项包含 name、entryType、startTime 和 duration，时间以毫秒计。', 'for (const e of performance.getEntriesByType("mark")) console.log(e.name, e.startTime);')
        add('PerformanceMeasure', 'performance.measure(name, options) 接收记录名及起止时间或标记名称。', '一次计时的记录，duration 为毫秒。', 'const p = performance.measure("demo.duration", {start:0, end:performance.now()});\nconsole.log(p.duration);\nperformance.clearMeasures(p.name);')
        add('PerformanceObserverEntryList', '由 PerformanceObserver 回调的首个参数取得，observe 的 entryTypes 指定观察类型。', '本批性能记录集合。getEntries() 取得记录数组。', 'const observer = new PerformanceObserver(list => {\n  try { console.log(list.getEntries().length); } finally { observer.disconnect(); }\n});\nobserver.observe({entryTypes:["mark"]});\nperformance.mark("demo.mark");\nperformance.clearMarks("demo.mark");')
        add('PerformanceResourceTiming', '从 performance.getEntriesByType("resource") 取得，无需手动构造。', '资源计时记录数组，无记录时为空数组。单项包括资源名、耗时和传输大小。', 'for (const r of performance.getEntriesByType("resource")) console.log(r.duration, r.transferSize);')
        for name, arg, desc, snippet in [
                ('ReadableStreamDefaultController','ReadableStream 的 start(controller) 或 pull(controller)','普通可读流控制器。enqueue(value) 追加数据，close() 结束流。','new ReadableStream({start(c) { c.enqueue("ok"); c.close(); }})'),
                ('ReadableByteStreamController','type 为 "bytes" 的 ReadableStream 的 start(controller) 或 pull(controller)','可读字节流控制器。enqueue 接收非空字节块。','new ReadableStream({type:"bytes", start(c) { c.enqueue(new Uint8Array([1])); c.close(); }})'),
                ('TransformStreamDefaultController','TransformStream 的 transform(chunk, controller)','转换流控制器。enqueue(value) 把转换结果传到可读端。','new TransformStream({transform(chunk, c) { c.enqueue(String(chunk)); }})'),
                ('WritableStreamDefaultController','WritableStream 的 start(controller) 或 write(chunk, controller)','可写流控制器。error(reason) 将流置为失败状态。','new WritableStream({write(chunk, c) { if (chunk == null) c.error(new TypeError("empty")); }})')]:
            add(name, '由 '+arg+' 回调取得，无需直接构造。', desc,'const stream = '+snippet+';')
        add('ReadableStreamBYOBRequest', '字节流 pull(controller) 内读取 controller.byobRequest。读取端使用 mode 为 "byob" 的 reader 并传入缓冲区。', '请求对象或 null。写入 view 后用 respond(n) 提交已写字节数。', 'async function readByte() {\n  const s = new ReadableStream({type:"bytes", pull(c) {\n    const req = c.byobRequest;\n    if (req) { req.view[0] = 65; req.respond(1); }\n    c.close();\n  }});\n  const reader = s.getReader({mode:"byob"});\n  try { return await reader.read(new Uint8Array(1)); } finally { reader.releaseLock(); }\n}')
    if access == 'global' and engine in ('quickjs','rhino'):
        add('Image', 'new Image(width, height)，宽高均为正整数像素。', 'Java ImageWrapper 对象，创建空白 ARGB_8888 位图，用完调用 recycle()。'+('区别于 QuickJS 的 NativeFrame。' if quick else ''), 'var bmp = new Image(16, 16);\ntry { console.log(bmp.getWidth()); } finally { bmp.recycle(); }')
        add('MutableOkHttp', 'new MutableOkHttp() 无参数。可用 setTimeout(ms) 设置超时毫秒数。', '可配置的 Java HTTP 客户端包装对象，client() 返回内部 OkHttpClient 实例。', 'var client = new MutableOkHttp();\nclient.setTimeout(5000);\nconsole.log(client.getTimeout());')
    if access == 'global' and quick:
        add('Iterator','通过数组的 [Symbol.iterator]() 获取迭代器，无参数。','迭代器对象。next() 返回含 value 和 done 的对象。','const it = [4, 5][Symbol.iterator]();\nconsole.log(it.next().value);')
        add('LocalStorage','new LocalStorage(name) 或 storages.create(name)。name 为存储名字符串，省略时为 default。','命名键值存储对象。get(key, fallback) 读取键或返回默认值。','const store = new LocalStorage("demo.options");\nconst size = store.get("size", 12);')
        add('NativeFrame','调用 images.read(path) 传入图像路径字符串，也可在已授权时调用 images.captureScreen()。直接 new 会抛错。','原生图像帧，可读取 width、height 等属性，使用后需 recycle()。','function widthOf(path) {\n  const frame = images.read(path);\n  if (!frame) return null;\n  try { return frame.width; } finally { frame.recycle(); }\n}')
        add('YoloDetector','使用 yolo.load(options)，model 为模型路径，labels 可传标签数组或路径。默认后端 opencv，直接 new 会抛错。','检测器实例。detect(frame) 接收 NativeFrame，返回检测结果数组，用完调用 close()。','function detect(model, frame) {\n  const detector = yolo.load({model:model});\n  try { return detector.detect(frame); } finally { detector.close(); }\n}')
    if access == 'global' and engine == 'rhino':
        add('Iterator', 'Iterator(object, keysOnly) 接收待枚举对象。keysOnly 可选，传 true 只枚举键。','Rhino 旧式迭代器。next() 返回键或键值对，耗尽时抛出 StopIteration。','var it = Iterator({size:12}, true);\nconsole.log(it.next());')
        for name, description in [('Call','函数执行时的内部调用作用域类型。'),('CallSite','格式化异常栈时使用的调用位置类型。'),('With','用于 with 语句的内部作用域包装类型。'),('Continuation','保存执行位置的底层续体类型。脚本可用 continuation.create() 创建宿主续体包装对象。')]:
            add(name, 'Rhino 运行时内部类型。仅引用类型时无参数，业务代码无需手动构造。', description+'直接读取取得类型引用。','var type = '+name+';\nconsole.log(typeof type);')
        add('JavaException','通过 catch(err) 捕获 Java 调用抛出的异常，无需直接构造。','Java 异常的 Rhino 包装类型。可检查 err.javaException 取得底层异常对象。','try { java.lang.Integer.parseInt("abc"); } catch (err) {\n  console.log(err.javaException ? String(err.javaException) : String(err));\n}')
        add('Module','通过 Module.require(id) 传入模块名或相对当前项目的路径字符串。','Rhino 模块加载器。require 返回目标模块的 exports，加载失败时抛出异常。','function loadHelper() { return Module.require("./helper.js"); }')
        add('continuation','直接读取模块。调用 continuation.create(scope) 时可提供作用域，默认用全局作用域。','宿主续体模块。enabled 表示当前执行环境是否启用续体。','if (continuation.enabled) {\n  var task = continuation.create();\n}')
        add('images','直接读取图像模块。images.read(path) 接收图像路径字符串。','图像操作模块。read 成功返回 ImageWrapper，失败时检查空值或异常，使用后调用 recycle()。','function widthOf(path) {\n  var img = images.read(path);\n  if (!img) return null;\n  try { return img.getWidth(); } finally { img.recycle(); }\n}')
        add('yolo','直接读取检测模块。yolo.isAvailable(backend) 可传后端名称字符串。','目标检测模块。isAvailable 返回布尔值，判断后端是否可用。','console.log(yolo.isAvailable("opencv"));')
        # __selector__.js mirrors Rhino JavaBean names including write-only properties.
        for name, method, params, sample in [('progress','setProgress','value 数字，目标进度','0.5'), ('selection','setSelection','start、end 为文本选择范围的起止整数索引','0, 3')]:
            add(name, '选择器反射枚举出的属性名。请在指定控件的选择器上显式调用 '+method+'，'+params+'。','属性名本身不提供独立查询。'+method+' 返回布尔值，表示无障碍动作是否成功。','function change(targetId) { return id(targetId).'+method+'('+sample+'); }')

    # WorkManagerModule.kt, pro-rhino.js and the real workManagerReal bridge.
    for module in ('work_manager','$tasks'):
        for key in ('getAllTasks getAllIntentTasks getTaskCount addDailyTask addDisposableTask addWeeklyTask '
                    'addOneTimeTask addIntentTask addActivityIntentTask addBroadcastIntentTask '
                    'getIntentTask getTimedTask queryIntentTasks queryTimedTasks removeIntentTask removeTimedTask').split():
            item = api_host_examples.describe('timers.'+key, engine, 'global')
            if item:
                result=item['returns']
                if node:
                    result='Promise，完成值为'+result.replace('TimedTask 任务对象','任务数据对象').replace('IntentTask 任务对象','任务数据对象')
                add(module+'.'+key, item['params'], result, item['example'].replace('timers.',module+'.'))
    for key in ('allTasks','allIntentTasks','taskCount','timedTask','intentTask'):
        getter='work_manager.get'+key[0].upper()+key[1:]
        info=entries[getter]
        add('work_manager.'+key, 'Rhino Java 属性名，带参数时请显式调用 '+getter+'。', info['returns'], info['example'])

    for module in ('settings','$settings'):
        call(module+'.isEnabled','key 设置项名称字符串。','布尔值，当前开关状态。','"stableMode"')
        add(module+'.setEnabled','key 设置项名称字符串，value 布尔值。修改宿主设置，需先确认。',void,'function setMode(value) { '+module+'.setEnabled("stableMode", value); }')
        for key in ('enableAccessibilityServiceByRoot','foregroundService','noConsoleOnLaunch','stableMode','stopAllOnVolumeUp'):
            field(module+'.'+key,'设置项对象，key 是存储键，value 是布尔开关。','var current = '+module+'.'+key+'.value;')
    field('settings.enabled','Rhino JavaBean 映射名称。显式调用 isEnabled 时传入设置名。','var current = settings.isEnabled("stableMode");')

    # Node task context.
    for key,result in {
        'androidContext':'Android Context 对象。','application':'当前应用的 Application 上下文。',
        'projectDir':'项目目录路径字符串，可能为空。','scriptFile':'当前脚本路径字符串，可能为空。',
        'isReleaseMode':'布尔值，项目配置是否为发布构建。','isRoot':'当前实现为 false，不用于检测设备 Root 状态。',
        'properties':'Map 对象，保存宿主提供的初始属性。','deviceModule':'设备与系统对象模块。',
        'accessibility':'无障碍模块。','java':'Java 互操作模块。','lang':'语言工具模块。',
    }.items():
        field('$autojs.'+key,result)
    for key in ('app axios clip_manager color datastore device dialogs engines events files floating_window image images '
                'media_projection notification pikafish power_manager sensors settings shell shizuku storages threads toast '
                'ui_object ui_selector work_manager yolo').split():
        field('$autojs.'+key, '宿主提供的 '+key+' 接口对象，具体成员见同名模块。')
    call('$autojs.requireAutoJsVersion','minimum 数字或点分版本字符串。','满足条件时无返回值。版本不足或无法比较时抛错。','"1.0"')
    for key in ('cancelKeepRunning','stopRunning','keepRunning'):
        release=key if key!='keepRunning' else 'cancelKeepRunning'
        add('$autojs.'+key,'无参数。' if key=='keepRunning' else 'token 为 keepRunning 返回的编号。','数字，当前保活令牌。' if key=='keepRunning' else '是否释放了有效令牌的布尔值。','const token = $autojs.keepRunning();\ntry { console.log("ready"); } finally { $autojs.'+release+'(token); }')
    call('$autojs.keepRunningCount', result='数字，当前尚未释放的保活令牌数。')
    call('$autojs.setTimeout','callback 回调函数，delayMs 延迟毫秒数。','可供 clearTimeout 取消的句柄。','function() { console.log("done"); }, 100')
    add('$autojs.clearTimeout','handle 为宿主定时器句柄。',void,'const id = $autojs.setTimeout(function() {}, 500);\n$autojs.clearTimeout(id);')
    for key in ('on','off'):
        add('$autojs.'+key,'type 宿主事件名字符串，handler 同一个回调函数。','解除监听的函数。' if key=='on' else void,'function listen(type, fn) {\n  $autojs.on(type, fn);\n  return () => $autojs.off(type, fn);\n}')
    call('$autojs.pollEvents', result='数字，本批派发的事件数量。业务结果由监听函数接收。')
    add('$autojs.registerModule','name 模块名字符串，factory 模块工厂函数。重名会替换旧工厂。',void,'function register(name) { $autojs.registerModule(name, () => ({value: 1})); }')

    for module in ('power_manager','$power_manager'):
        call(module+'.isIgnoringBatteryOptimizations','可选 pkg 包名字符串，默认当前宿主。','布尔值，应用是否已获电池优化豁免。')
        add(module+'.requestIgnoreBatteryOptimizations','可选 force 布尔值，pkg 包名字符串。','发起系统申请，返回后用 isIgnoringBatteryOptimizations 确认。','function requestExemption() { '+module+'.requestIgnoreBatteryOptimizations(false); }')
    field('$power_manager.ignoringBatteryOptimizations','布尔值，当前应用是否已获电池优化豁免。')
    call('power_manager.isScreenOn',result='布尔值，当前屏幕是否开启。')
    call('power_manager.newWakeLock','level 唤醒锁级别整数，tag 用途标签字符串。','WakeLock 对象，创建后尚未持有。获取后要在 finally 中释放。','1, "example:job"')
    add('power_manager.wakeUp','无参数。需设备策略允许。','布尔值，受限时可能抛错。','function wake() { return power_manager.wakeUp(); }')
    call('$notifications.build','input 配置对象，可传 title、text、channelId、id。','通知构建器。只构建，不会申请权限或发布。','{title:"进度", text:"完成"}')
    for key in ('notify','update'):
        add('notification.'+key,'id 整数，options 含 title、text 等字段。','含 id 的通知对象。','function publish(id) { return notification.'+key+'(id, {title:"任务", text:"已完成"}); }')
    for key,desc,params,args in [
        ('goToNotificationListenerSettings',void,'无参数。打开系统通知使用权设置。',''),
        ('requestListeningNotifications','Promise，完成后取得支持 on 和 off 的服务对象。','可选 options 对象，需用户授权通知读取。',''),
        ('stopListeningNotifications','宿主停止监听的结果。','无参数。',''),
        ('cancel','宿主取消结果。','id 本脚本发布的通知编号。','id'),
        ('cancelAll','宿主取消结果。','无参数，取消宿主的所有通知。',''),
        ('addAction','成功返回 true，目标未发布时抛错。','id 已发布通知编号，title 按钮标题。','id, "打开"')]:
        add('notification.'+key,params,desc,'function run('+('id' if args else '')+') { return notification.'+key+'('+args+'); }')
    for key in ('on','off'):
        add('notification.'+key,'type 事件名字符串，handler 监听回调函数。','通知模块本身。','function bind(type, fn) { return notification.'+key+'(type, fn); }')
    field('clip_manager.clipboardManager','剪贴板事件分发器，支持 change 事件。')
    call('clip_manager.getClip',result='剪贴板内容字符串。系统可能限制后台读取。')
    call('clip_manager.hasClip',result='布尔值，剪贴板是否有条目。条目可能是空文本。')
    add('clip_manager.clearClip','无参数。清空当前剪贴板。Android 9 以下写入空文本。',void,'function clearClipboard() { clip_manager.clearClip(); }')
    add('clip_manager.setClip','text 文本字符串，会替换原剪贴板内容。',void,'function copy(text) { clip_manager.setClip(text); }')
    for key in ('toast','showToast'):
        call('toast.'+key,'text 提示字符串。',void,'"已就绪"')
    field('toast.Color','颜色工具对象。')
    call('toast.toColorInt','n 数字颜色值。','Android 颜色整数。','0xff336699')
    field('handler_thread.sharedHandlerThread','共享的 HandlerThread 实例。')
    add('handler_thread.HandlerThread','name 线程名字符串。','内部运行消息队列的工作线程对象。','function createThread(name) { return new handler_thread.HandlerThread(name); }')
    call('rhino.install',result='Rhino 兼容模块对象。Node 默认已启用包链式访问。')
    call('rhino.getClass','className 完整 Java 类名字符串。','Java 类引用。','"java.lang.String"')
    add('rhino.defineClass','jsClass 脚本类，可选 options 对象。','Promise，完成值是桥接的 Java 类。','function define(Ctor) { return rhino.defineClass(Ctor, {}); }')
    for key in ('Packages','java'):
        field('rhino.'+key,'Java 包命名空间代理。')
    for key in ('getCacheDir','getExternalCacheDir','getExternalFilesDir','getFilesDir','getNoBackupFilesDir'):
        call('context.'+key,'type 目录分类字符串或 null。' if key=='getExternalFilesDir' else '', 'Android File 目录对象，外部存储不可用时可能为空。', 'null' if key=='getExternalFilesDir' else '')
    call('context.getPackageName',result='当前应用包名字符串。')
    field('context.packageName','当前应用包名字符串。')
    for key in ('NodeView','NotFoundError','Rect','UiObject'):
        field('ui_object.'+key, {'NodeView':'节点视图','NotFoundError':'控件未找到错误','Rect':'矩形边界','UiObject':'控件对象'}[key]+'类型。')
    field('lazy_ui_object.LazyUiObject','延迟查找控件的代理类型。')

    field('continuation.enabled','当前是否支持 continuation 的布尔值。'+('QuickJS 只能在脚本线程等待尚未完成的任务。' if quick else ''))
    call('continuation.delay','millis 等待毫秒数。',void+('QuickJS 会阻塞当前线程。' if quick else ''),'50')
    if quick:
        add('continuation.await','promise 原生 Promise，timeoutMs? 最长等待毫秒数，默认 30000。','同步返回完成值。拒绝时抛出原错误，超时抛错。不要在 Android 主线程等待。','const p = new Promise(resolve => setTimeout(() => resolve(42), 20));\nconsole.log(continuation.await(p, 1000));')
        add('continuation.create','可选 scope 参数仅用于兼容。','返回一次性结果对象。用 resume(value) 或 resumeError(error) 完成，await(timeoutMs?) 取得结果，默认 30 秒。','const pending = continuation.create();\nsetTimeout(() => pending.resume(42), 20);\nconsole.log(pending.await(1000));')
    else:
        call('continuation.await','promise 异步结果对象，需支持 continuation。','Promise 的完成值，拒绝时抛错。','Promise.resolve(42)')
        call('continuation.create','可选 scope 作用域对象。','带 await 和 resume 方法的挂起对象。')
    for key,desc in [('global','全局对象。'),('engines','脚本引擎管理对象。'),('engine','当前引擎信息对象。'),('platform','平台标识字符串 android。')]:
        field('runtime.'+key,desc)
    call('runtime.cwd',result='当前工作目录字符串。')
    call('runtime.sdcard',result='共享存储路径字符串。')
    call('performance.now',result='单调计时值，单位为毫秒，取两次差值可测耗时。')
    for key in ('require','runMain'):
        add('Module.'+key,'path 模块路径字符串。','模块导出值。runMain 使用与 require 相同的模块加载逻辑。','function load(path) { return Module.'+key+'(path); }')
    add('touch.create','options.backend 指定 root、adb 或 shizuku，需要相应授权。','连续触控会话对象，完成后要 close。','function openSession() { return touch.create({backend:"adb"}); }')
    for key,args,desc in [('key','keyCode','按键码'),('keyevent','keyCode','按键码'),('text','text','输入字符串'),('tap','x, y','屏幕坐标'),('press','x, y, duration','坐标和按压毫秒数'),('swipe','x1, y1, x2, y2, duration','起止坐标和滑动毫秒数'),('roll','x, y','水平和垂直滚动量')]:
        add('rawInput.'+key,args+'，'+desc+'。','布尔值，表示输入命令的提交结果，不能证明界面已变化。','function send('+args+') { return rawInput.'+key+'('+args+'); }')
    for key in ('back','home','power','menu','enter','dpad_center','volume_down','volume_up'):
        field('keys.'+key,'按键码整数，读取不会发送按键。')
    for key in ('Back Camera Down Home KeyCode Left Menu OK Power Right Text Up VolumeDown VolumeUp').split():
        arg={'KeyCode':'code','Text':'text'}.get(key,'')
        add('keys.'+key,{'code':'code 按键码整数。','text':'text 输入文本。','':'无参数。'}[arg],'布尔值，表示输入命令提交结果。','function send('+arg+') { return keys.'+key+'('+arg+'); }')
    for key, label, args in [
            ('drawArrow','起点 x1、y1，终点 x2、y2，color 颜色，strokeWidth 线宽，headSize 箭头尺寸','10,10,120,60,"#6655CC",3,12'),
            ('drawRect','左上角 x1、y1，右下角 x2、y2，color 颜色，strokeWidth 线宽','10,10,100,60,"#6655CC",3'),
            ('drawLine','起点 x1、y1，终点 x2、y2，color 颜色，strokeWidth 线宽','10,10,100,60,"#6655CC",3'),
            ('drawCircle','圆心 x、y，radius 半径，color 颜色，strokeWidth 线宽','50,50,20,"#6655CC",3'),
            ('drawText','坐标 x、y，text 文本，color 颜色，size 字号','20,50,"Hello","#6655CC",18')]:
        add('drawing.'+key,label+'。坐标和尺寸为数字。','当前 drawing 对象，需调用 update 提交图形。','drawing.'+key+'('+args+');\ndrawing.update([]);')
    field('drawing.panel','操作面板对象，含 show、update、poll 和 hide。')
    call('drawing.show','options.renderer 为 canvas 或 imgui，显示前需悬浮窗权限。','布尔值，是否成功创建绘制层。','{renderer:"canvas"}')
    call('drawing.hide')
    call('drawing.clear',result=void)
    call('drawing.update','detections 为检测框数组，stats 为可选状态文本。',void,'[{x:10,y:20,width:90,height:60}], "demo"')
    call('datastore.createDatastore','name 非空存储名字符串，可选 options 对象。','数据存储实例，含 get、put 和 edit 等接口。','"demo.settings"')
    for key,desc in [('Orientation','方向枚举，各引擎数值有差异，优先读取枚举名称。'),('ImageUnavailableError','没有可读帧时的异常类型。'),('ScreenCaptureRequestError','录屏授权失败的异常类型。'),('ScreenCapturer','录屏会话类型，使用 requestScreenCapture 获取实例。')]:
        field('media_projection.'+key,desc)
    add('media_projection.requestScreenCapture','可选 options 录屏选项对象。需要用户确认系统授权。','Promise，成功得到 ScreenCapturer，用完后 stop。','async function preview() {\n  const cap = await media_projection.requestScreenCapture({});\n  let frame;\n  try { frame = await cap.nextImage(); return !!frame; }\n  finally { try { if (frame && frame.recycle) frame.recycle(); } finally { cap.stop(); } }\n}')
    add('media_projection.captureScreen','可选 options 取帧选项对象。首次使用可能要求用户授权。','Promise，完成后取得图像对象。','async function capture() {\n  const img = await media_projection.captureScreen({});\n  try { return !!img; } finally { img.recycle(); }\n}')
    for key in ('RootAutomator','RootAutomator2'):
        field('root_automator.'+key,'触摸工具类型。使用工厂创建实例便于检查权限。')
        add('root_automator.create'+key,'options 可传 {adb:true} 使用已授权的内置 ADB 或 Shizuku 单指模式，与 root 互斥。默认需要 Root。','Promise，成功返回触摸控制器。结束后调用 exit()。','async function open() { return await root_automator.create'+key+'({adb:true}); }')
    return entries


def describe(name: str, engine: str, access: str):
    entry = _records(engine, access).get(name)
    return entry.copy() if entry else None
