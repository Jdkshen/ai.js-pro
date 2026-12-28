"""Contracts for the script bridges and extension modules shipped by AI.js Pro."""
import re


def _groups(rows):
    return {k:v for names,v in rows.items() for k in names.split()}


_NO = '无参数'
_GET = '直接读取'
_VOID = 'undefined'
_BOOL = 'boolean'
_NUM = 'number'
_STR = 'string'
_MODE = 'mode:current、io、compute、ui 或 ui-sync'
_PKG = 'packageName:string 完整包名'
_FILE = 'file:string 文件路径'
_EV = 'name:string 事件名'
_FN = _EV + ', listener:function'
_TRACE = 'options?:{input,output,encoding,dest,iv}'
_SHARED = _groups({
    'Java.type $java.findClass $java.getClass': ('name:string 完整 Java 类名', 'Java 类引用'),
    'Java.array': ('typeName:string, values:数组', 'Java 数组'),
    '$java.defineClass': ('jsClass:继承 Java 类的具名 JS 类, options?:对象', 'Promise，解析为生成的类引用'),
    '$java.implement': ('iface:Java 接口类, implementation:方法对象或函数', 'Java 接口代理'),
    '$java.setDefaultThreadMode': ('clazz:Java 类, ' + _MODE, _VOID),
    '$java.setThreadMode': ('object:Java 对象, ' + _MODE, _VOID),
    '$java.Packages': (_GET, 'Java 包命名空间'),
    'java_utils.bufferToByteArray': ('buffer:Buffer 或字节数组', 'Java byte[]'),
    'java_utils.javaListToArray': ('list:java.util.List', 'JS 数组'),
    'java_utils.javaSetToArray': ('set:java.util.Set', 'JS 数组'),
    'java_utils.javaMapToObject': ('target:目标对象, map:Java Map, valueTransform?:值转换函数', '写入后的 target'),
    'java_utils.objectToJavaMap': ('object:JS 对象, valueTransform?:值转换函数', 'java.util.HashMap'),
    'java_utils.toStringOr': ('value:任意值, fallback:缺省值', 'string，空值返回 fallback'),
    'java_utils.toStringOrEmpty': ('value:任意值', 'string，空值返回空字符串'),
    'lang.Deferred': ('keepRunning=true，默认等到完成或拒绝', 'Deferred，可调 resolve、reject 和 promise()'),
    'lang.TimeoutError': ('message?:string', 'TimeoutError 实例'),
    'lang.delay': ('timeout:number 毫秒', 'Promise，时间到后完成'),
    'lang.sleep': ('ms:number 毫秒，阻塞当前线程', _VOID),
    'lang.exit': ('code=0', '请求结束当前任务'),
    'lang.lazy': ('target:原型, name:string, descriptor?:只读 getter 描述符', '供 Object.defineProperty 使用的属性描述符'),
    'lang.lazyProp': ('evaluator:无参求值函数', '首次读取时缓存结果的 getter 描述符'),
    'lang.promise': ('executor:(resolve,reject) => void', 'Promise，完成或拒绝后释放保活计时器'),
    'buffer.Buffer': (_GET, 'Buffer 类型，使用 from 创建缓冲区'),
    'crypto.getRandomValues': ('array:整数类型的 TypedArray', '随机填充后的原数组'),
    'crypto.randomUUID': (_NO, 'string，UUID'),
    'crypto.subtle': (_GET, 'SubtleCrypto 实例'),
    'crypto.Key': ('data:密钥材料, options?:密钥配置', 'Key 实例'),
    'crypto.KeyPair': ('publicKey:公钥材料, privateKey:私钥材料, options?:密钥配置', '含 publicKey 和 privateKey 的 KeyPair 对象'),
    'crypto.md5 crypto.sha1 crypto.sha256': ('data:string', '十六进制摘要字符串'),
    'crypto.hmacSha256': ('data:string, key:string', '消息认证码字符串'),
    'crypto.digest': ('algorithm:string, data:string。另支持 data, algorithm, options 三个参数', '摘要字符串，默认十六进制'),
    'crypto.base64Decode': ('data:Base64 字符串', '解码后的文本'),
    'crypto.base64Encode': ('data:string 文本', 'Base64 字符串'),
    'crypto.toHex': ('data:字符串或字节序列', '小写十六进制字符串'),
    'crypto.generateKeyPair': ('algorithm:string, length?:位数', '公钥和私钥组成的 KeyPair'),
    'crypto.encrypt crypto.decrypt': ('data:数据, key:密钥, algorithm:string, ' + _TRACE, '默认字节数据，也可用 output 指定输出形式'),
    'sqlite.open': ('name:string, options?:版本号或 {version,readOnly}, callbacks?:生命周期回调对象', 'Database，用完关闭'),
    'web.newWebSocket': ('url:string, options?:兼容参数', 'WebSocket，调用 on 监听事件'),
    'web.newInjectableWebClient': (_NO, '可注入脚本的 Web 客户端，仅用于可信网页'),
    'web.ByteString': (_GET, '字节串工具或类型'),
    'sjbc.debug': (_NO, '当前引擎及桥接状态对象'),
    'sjbc.hostOp': (_GET, '字符串 sjbcCall'),
    'sjbc.run': ('path:string，可信字节码文件', '执行结果对象，包含 ok、steps、prints'),
    'sjbc.runEntry': ('path:string，可信字节码文件, entryIndex:int 入口编号', '执行结果对象，包含 ok、steps、prints'),
    'debug.dumpHprof': (_FILE, '堆快照路径，文件可能含敏感信息'),
    'debug.dumpAndSendHprof': ('file?:string 默认 ./dump.hprof.zip', '本地 ZIP 路径，压缩过程不上传文件'),
    'debug.gc': (_NO, _VOID),
    'debug.getMemoryLeakCount': (_NO, _NUM),
    'debug.getStackTrace': ('error:异常对象', _STR),
    'debug.isPackagedApp debug.isMemoryLeakDetectionEnabled': (_NO, _BOOL),
    'debug.setMemoryLeakDetectionEnabled': ('enabled:boolean', _VOID),
    'debug.memoryLeakCount': (_GET, _NUM),
    'debug.memoryLeakDetectionEnabled': (_GET, _BOOL),
    'debug.stackTrace': (_GET, 'Rhino 映射名称，读取异常信息请调用 getStackTrace(error)'),
    'pikafish.available pikafish.isRunning': (_NO, _BOOL),
    'pikafish.quit pikafish.stop': (_NO, _VOID),
    'pikafish.start': ('options?:{evalFile,threads=2,hashMb=64,contempt=0}', '引擎启动结果对象'),
    'pikafish.analyze': ('fen:string, movetimeMs=1000, timeoutMs=0, multiPv=1（1 到 8）, depth=0（0 到 40）', '同步返回分析结果，含 ok，成功可读 move、depth、pv，失败可读 error'),
    'pikafish.analyzePosition': ('positionCommand:string, movetimeMs=1000, timeoutMs=0, multiPv=1（1 到 8）, depth=0（0 到 40）', '同步返回分析结果，含 ok，成功可读 move、depth、pv，失败可读 error'),
    'plugins.name': (_GET, _STR),
    'plugins.length': (_GET, 'number，函数形参数量'),
    'plugins.getDisplayInfo': (_NO, '主屏未绑定时为 null，已绑定虚拟屏时返回 {displayId,width,height,dpi}'),
    'plugins.isInstalled': (_PKG, _BOOL),
    'plugins.info': (_PKG, '插件元数据，取决于安装状态'),
    'plugins.list plugins.all': (_NO, '插件信息数组'),
    'plugins.unload': (_PKG, _BOOL),
    'plugins.unloadAll': (_NO, _VOID),
    'plugins.open plugins.launch': (_PKG, 'boolean，是否成功发起启动'),
    'shizuku.isAvailable shizuku.hasPermission': (_NO, _BOOL),
    'shizuku.getState': (_NO, '服务与权限状态对象，含 provider、available、permissionGranted 等'),
    'sensors.Delay sensors.delay sensors.SensorDelay': (_GET, '传感器延迟常量对象'),
    'sensors.ignoresUnsupportedSensor': (_GET, _BOOL),
    'sensors.getSensors sensors.getAllSensors sensors.list': (_NO, '传感器信息数组'),
    'sensors.getSensor': ('name:string 传感器名', '传感器对象或 null'),
    'sensors.unregisterAll': (_NO, _VOID),
    'sensors.addListener sensors.prependListener sensors.prependOnceListener sensors.removeListener': (_FN, '事件发射器'),
    'sensors.emit sensors.emitSync': (_EV + ', ...args:事件参数', _BOOL),
    'sensors.removeAllListeners': ('name?:事件名，省略时影响所有事件', '事件发射器'),
    'sensors.listeners': (_EV, '监听器数组'),
    'sensors.eventNames': (_NO, '事件名称数组'),
    'sensors.listenerCount': (_EV, _NUM),
    'sensors.getMaxListeners': (_NO, _NUM),
    'sensors.maxListeners': (_GET, _NUM),
    'sensors.sensor': (_GET, 'Rhino 映射名称。按名称读取请用 getSensor(name)'),
    'sensors.setMaxListeners': ('n:int', '事件发射器'),
    'sensors.shouldQuit sensors.cancelPendingEmitAsync': (_NO, _BOOL),
})


_USAGE = _groups({
    'Java.type $java.findClass $java.getClass': '("java.lang.String")',
    'Java.array': '("byte", [1, 2])',
    'crypto.randomUUID': '()',
    'crypto.getRandomValues': '(new Uint8Array(16))',
    'crypto.digest': '("SHA-256", "abc")',
    'crypto.hmacSha256': '("abc", "test")',
    'crypto.base64Encode crypto.md5 crypto.sha1 crypto.sha256 crypto.toHex': '("abc")',
    'crypto.base64Decode': '("YWJj")',
    'crypto.fromHex': '("616263")',
    'buffer.Buffer': '.from("abc")',
    'debug.getStackTrace': '(new Error("test"))',
    'sensors.getSensor': '("accelerometer")',
    'sensors.listenerCount sensors.listeners': '("change")',
    'plugins.isInstalled plugins.info': '("org.autojs.plugin.ffmpeg")',
    'java_utils.toStringOr': '(null, "test")',
    'java_utils.toStringOrEmpty': '(undefined)',
    'java_utils.objectToJavaMap': '({a: "demo"})',
    'lang.delay': '(100).then(function () { console.log("done"); })',
    'lang.promise': '(function (resolve) { resolve(9); }).then(function (v) { console.log(v); })',
})
_SAFE = set("""sensors.getAllSensors sensors.getSensors sensors.list sensors.getMaxListeners sensors.eventNames
    sensors.shouldQuit plugins.getDisplayInfo pikafish.available pikafish.isRunning sjbc.debug
    debug.getMemoryLeakCount debug.isPackagedApp debug.isMemoryLeakDetectionEnabled shizuku.getState
    shizuku.hasPermission shizuku.isAvailable""".split())

_MODULES = set('crypto $java Java java_utils lang buffer zip zips $zip sqlite web sjbc sensors debug $debug pikafish plugins shizuku'.split())


def describe(name, engine, access):
    mod, _, member = name.partition('.')
    if mod not in _MODULES:
        return None
    node = engine == 'nodejs'
    qjs = engine == 'quickjs'
    obj = 'require("' + mod + '")' if access == 'require' else mod
    if not member:
        return dict(params=_GET, returns='模块对象', example='var api = ' + obj + ';')
    key = name.replace('$debug.', 'debug.')
    contract = _SHARED.get(key)
    if mod in ('zip', 'zips', '$zip'):
        if member == 'list':
            contract = (_FILE, '归档内的条目名数组')
        elif member == 'open':
            contract = (_FILE + ', options?:{password}' if node else _FILE, '同步返回归档对象，读写方法返回 Promise' if node else 'ZipFile 对象')
        else:
            src = {'zip':'source:string', 'zipDir':'dir:string', 'zipFile':'file:string',
                   'zipFiles':'files:string[]', 'unzip':'archive:string'}.get(member)
            if src:
                dest = 'destDir:string' if member == 'unzip' else 'destZip:string'
                opts = '' if member == 'zip' or (qjs and mod == 'zips') else ', options?:{password}' if member == 'unzip' else ', options?:{password,compressionLevel,includeRootFolder}'
                contract = (src + ', ' + dest + opts, 'Promise<boolean>' if node else _BOOL)
    elif key.startswith('$java.box'):
        contract = ('value:待装箱的 ' + member[3:] + ' 值', 'Java 装箱对象')
    elif key == 'crypto.fromHex':
        contract = ('hex:string 十六进制文本', 'Uint8Array' if qjs else 'Java byte[]')
    elif key == 'web.newInjectableWebView':
        contract = (_NO if qjs else 'activity?:Activity', '可注入脚本的 WebView，仅用于可信网页')
    elif key == 'shizuku.requestPermission':
        contract = ('timeoutMs=60000，允许 1000 到 120000 毫秒', 'Promise<boolean>' if node else _BOOL)
    elif key == 'shizuku.shell':
        contract = ('command:string, options?:{timeout=10000 毫秒,maxOutput=1048576}，虚拟屏按目标屏执行', 'Promise<{code,result,error}>' if node else '{code,result,error}')
    elif key == 'plugins.load':
        contract = (_PKG, '插件对象，Node 外部插件需等待 Promise 完成' if node else '插件对象')
    elif mod == 'sensors' and member in ('register','unregister','on','once'):
        if member == 'register':
            contract = ('name:string 传感器名, delay=200000 微秒' if qjs else 'name:string 传感器名, delay=sensors.delay.normal', '传感器对象或 null' if qjs else 'SensorEventEmitter 或 null')
        elif member == 'unregister':
            contract = ('sensor:register 的返回值', _BOOL if qjs else _VOID)
        else:
            contract = ('name:string 传感器名, listener:function, delay=200000 微秒' if qjs else _FN, '传感器对象，设备不支持时抛出异常' if qjs else '事件发射器')
        if node:
            contract = ('模块级入口不接受参数', '调用会抛出异常，请改用 getSensor(name) 返回的对象监听或取消事件')
    if contract is None:
        return None
    params, returns = contract
    call = obj + '.' + member
    if key in _USAGE:
        statement = call + _USAGE[key]
        example = statement + ';' if key.startswith('lang.') else 'console.log(' + statement + ');'
    elif key in _SAFE:
        example = 'console.log(' + call + '());'
    elif key.startswith('$java.box'):
        value = {'boxBoolean': 'true', 'boxChar': '"A"'}.get(member, '2')
        example = 'var boxed = ' + call + '(' + value + ');'
    elif key == 'lang.Deferred':
        example = 'var job = new (require("lang").Deferred)(false); job.resolve(3); console.log(job.value);'
    elif key == 'lang.lazyProp':
        example = 'var obj = {}; Object.defineProperty(obj, "x", require("lang").lazyProp(function () { return 7; })); console.log(obj.x);'
    elif key == 'lang.lazy':
        example = 'var p = {}; Object.defineProperty(p, "x", require("lang").lazy(p, "x", {get: function () { return 7; }})); console.log(Object.create(p).x);'
    elif key == 'lang.TimeoutError':
        example = 'var err = new (require("lang").TimeoutError)("timeout");'
    elif key == 'java_utils.javaMapToObject':
        example = 'var util = require("java_utils"); var map = util.objectToJavaMap({a:"x"}); console.log(util.javaMapToObject({}, map).a);'
    elif key in ('java_utils.javaSetToArray', 'java_utils.javaListToArray'):
        clazz = 'java.util.' + ('HashSet' if 'Set' in key else 'ArrayList')
        if node or qjs:
            clazz = '(' + ('$java.findClass' if node else 'Java.type') + '("' + clazz + '"))'
        example = 'var s = new ' + clazz + '(); s.add("demo"); console.log(' + call + '(s));'
    elif node and mod == 'sensors' and member in ('register','unregister','on','once'):
        example = ('function stop(sensor) { sensor.disableSensorEvent(); }' if member == 'unregister'
                   else 'function watch(sensor, fn) { sensor.enableSensorEvent().' + ('once' if member == 'once' else 'on') + '("change", fn); return function () { sensor.disableSensorEvent(); }; }')
    elif params == _GET:
        example = 'var value = ' + call + ';'
    else:
        args = [] if params == _NO else [part.strip().split(':')[0].split('?')[0].split('=')[0] for part in params.split(', ')]
        args = [re.match('[A-Za-z]+', s).group() for s in args if re.match('[A-Za-z]+', s)]
        if member in ('emit','emitSync'):
            args.append('value')
        supplied = ', '.join(args)
        prefix = 'new ' if member in ('Deferred','TimeoutError','Key','KeyPair') else ''
        example = 'function demo(' + supplied + ') { return ' + prefix + call + '(' + supplied + '); }'
    return dict(params=params, returns=returns, example=example)

