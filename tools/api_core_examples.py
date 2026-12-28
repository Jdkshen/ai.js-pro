"""Small, independent examples for JS and script globals. No UI or network needed."""
import re

# Entry = arguments/return type/expression/boolean postcondition on v.
CORE = {}


def contract(names, args, result, expr, check=None):
    for name in names.split():
        CORE[name] = (args, result, expr.replace('@', name), check)


contract('Array', '...items 初始元素；单个数字表示长度。', 'Array 数组', '@(1, 2)', 'v.length===2 && v[1]===2')
contract('Object', 'value 可选，待包装的值。', 'Object 对象', '@({ok:1})', 'v.ok===1')
contract('Number parseInt parseFloat', 'value 字符串或数值。', 'number，无法转换时为 NaN', '@("42")', 'v===42')
contract('parseInt','text 字符串，radix 可选基数。','number 或 NaN','@("2a",16)','v===42')
contract('String', 'value 要转换的值。','string','@(42)','v==="42"')
contract('Boolean', 'value 要判断的值。','boolean','@(0)','v===false')
contract('BigInt','value 整数或整数文本。','bigint','@("42")','String(v)==="42"')
contract('Symbol','description 可选描述字符串。','唯一的 symbol','@("id")','typeof v==="symbol"')
contract('Function','...params 参数名，body 固定的函数字符串。仅使用可信源码。','可调用函数','@("a","return a+1")','v(2)===3')
contract('eval','source 固定的脚本字符串，勿传入不可信内容。','表达式的结果','@("2+3")','v===5')
contract('ArrayBuffer SharedArrayBuffer','byteLength 非负字节数。','二进制缓冲区','new @(16)','v.byteLength===16')
contract('DataView','buffer 缓冲区，byteOffset 和 byteLength 可选。','二进制视图','new @(new ArrayBuffer(8), 2)','v.byteLength===6')
contract('Uint8Array Uint16Array Uint32Array Int8Array Int16Array Int32Array Uint8ClampedArray Float16Array Float32Array Float64Array BigInt64Array BigUint64Array','length 元素数，或已有缓冲区和偏移量。','对应的类型化数组','new @(4)','v.length===4')
contract('Date','可选时间戳，单位毫秒。','Date 对象','new @(0)','v.getTime()===0')
contract('RegExp','pattern 正则文本，flags 可选标志。','正则表达式','new @("demo","i")','v.test("Demo")')
contract('Set WeakSet Map WeakMap','iterable 可选初始条目，弱集合的键须为对象。','集合实例','new @()','typeof v.has==="function"')
contract('WeakRef','target 引用目标对象。','弱引用对象','new @({x:1})','typeof v.deref==="function"')
contract('FinalizationRegistry','cleanup 回收回调，触发时间不确定。','注册表','new @(function(value){})','typeof v.register==="function"')
contract('Proxy','target 对象，handler 拦截器。','代理对象','new @({x:1},{})','v.x===1')
contract('Promise','executor 接收 resolve 和 reject 的函数。','Promise','new @(function(resolve){resolve(7)})','typeof v.then==="function"')
contract('Error TypeError RangeError EvalError ReferenceError URIError SyntaxError InternalError DOMException','message 错误信息。','错误对象','new @("demo")','v.message==="demo"')
contract('AggregateError','errors 错误数组，message 错误信息。','聚合错误','new @([],"demo")','v.errors.length===0')
contract('SuppressedError','error 原始错误，suppressed 被抑制的错误，message 信息。','错误对象','new @(Error("a"),Error("b"),"demo")','v.message==="demo"')
contract('DisposableStack AsyncDisposableStack','无参数。','资源清理栈','new @()','v.disposed===false')
contract('atob','data Base64 文本。','解码后的二进制字符串','@("YWJj")','v==="abc"')
contract('btoa','data 二进制字符串。','Base64 文本','@("abc")','v==="YWJj"')
contract('escape encodeURI encodeURIComponent','text 输入字符串。','转义后的字符串','@("a b")','v==="a%20b"')
contract('unescape decodeURI decodeURIComponent','text 编码字符串。','还原后的字符串','@("a%20b")','v==="a b"')
contract('isFinite','value 待测值。','boolean','@("1")','v===true')
contract('isNaN','value 待测值。','boolean','@("x")','v===true')
contract('isXMLName','text 节点名称。','boolean','@("name")','v===true')
contract('structuredClone','value 要复制的兼容对象，可选 options。','深拷贝结果','@({x:[1]})','v.x[0]===1')
contract('Blob','parts 内容数组，options 可选类型信息。','Blob','new @(["abc"])','v.size===3')
contract('File','parts 内容数组，name 文件名，options 可选。','内存 File 对象','new @(["abc"],"demo.txt")','v.size===3')
contract('Event CustomEvent MessageEvent CloseEvent','type 事件名，init 可选事件配置对象。','事件对象','new @("example")','v.type==="example"')
contract('EventTarget','无参数。','事件目标对象','new @()','typeof v.dispatchEvent==="function"')
contract('AbortController','无参数。','操作取消控制器','new @()','!v.signal.aborted')
contract('Headers','init 头字段对象。','Headers','new @({accept:"text/plain"})','v.get("accept")==="text/plain"')
contract('Request','input URL 字符串，init 可选请求配置。仅构造请求。','Request','new @("https://example.invalid/")','v.method==="GET"')
contract('Response','body 可选内容，init 状态和头信息。','Response','new @("ok")','v.status===200')
contract('URL','input 地址，base 可选基地址。','URL','new @("/demo","https://example.invalid")','v.pathname==="/demo"')
contract('URLSearchParams','init 可选查询字符串或对象。','查询参数对象','new @("a=7")','v.get("a")==="7"')
contract('URLPattern','input 匹配规则，baseURL 可选。','地址模式对象','new @({pathname:"/a/:id"})','v.test("https://example.invalid/a/7")')
contract('TextEncoder TextDecoder TextEncoderStream TextDecoderStream','无必填参数，解码器可指定字符集。','文本转换器','new @()','v.encoding==="utf-8"')
contract('FormData','无参数。','表单数据对象','new @()','typeof v.append==="function"')
contract('WritableStream ReadableStream TransformStream','可选底层源、写入器或转换器和队列策略。','流对象','new @()','v!=null')
contract('ByteLengthQueuingStrategy CountQueuingStrategy','init.highWaterMark 数值。','队列策略对象','new @({highWaterMark:1})','v.highWaterMark===1')
contract('CompressionStream DecompressionStream','format 压缩格式。','转换流','new @("gzip")','!!v.readable')
contract('MessageChannel','无参数。','消息通道，使用后关闭两个端口。','(function(){var c=new @();c.port1.close();c.port2.close();return c;})()','!!v.port2')
contract('BroadcastChannel','name 频道名称。','广播频道，使用后关闭。','(function(){var c=new @("example-api96");c.close();return c;})()','v.name==="example-api96"')
contract('Buffer','建议用 Buffer.from(text, encoding)。','Buffer 字节缓冲区','@.from("abc","utf8")','v.length===3')
contract('random util.random','min 和 max 数值边界。','范围内的随机数','@(1,10)','v>=1&&v<=10')
contract('util.format','format 格式字符串，...args 替换值。','格式化文本','@("%s", "demo")','String(v)==="demo"')
contract('util.inspect','object 待展示对象，options 可选。','便于调试的字符串','@({x:1})','String(v).indexOf("x")!==-1')
for key,value in dict(Array='[]', Boolean='false', Date='new Date()', Empty='[]', Error='Error("test")', Function='function(){}',Null='null',NullOrUndefined='undefined',Number='1',Object='{}',Primitive='1',RegExp='/x/',String='"abc"',Symbol='Symbol("abc")',Undefined='undefined').items():
    contract('util.is'+key, 'value 需要判断的值。','boolean','@('+value+')','v===true')
contract('util.size','value 数组或对象。','元素数量','@([2,4])','v===2')
contract('util.extend','target 目标，source 来源。','合并的对象','@({},{a:7})','v.a===7')
contract('util.range','start 起点，end 终点，可选 step 步长。','数值序列','@(1,4)','v[0]===1')
contract('util.sum','values 数值数组。','求和结果','@([1,2,3])','v===6')
contract('base64.encode','text 输入文本，charset 可选字符集。','Base64 字符串','@("abc")','String(v).trim()==="YWJj"')
contract('base64.decode','data Base64 文本，charset 可选字符集。','解码后的文本','@("YWJj")','String(v)==="abc"')
contract('getAppName','packageName 包名。','应用名称或空值','@("com.jdkshen.aijspro")','!!v')
contract('log print','...args 需要输出的信息。','无需使用返回值','@("API example")','v===undefined || v===null')
contract('sleep','millis 等待时间，单位毫秒，避免在 UI 线程调用。','无返回值','@(1)','v===undefined||v===null')
contract('isRunning isStopped notStopped isShuttingDown','无参数。','boolean','@()','typeof v==="boolean"')
contract('loop','无参数。已弃用，仅输出弃用提示。','无返回值','@()','v===undefined')
contract('queueMicrotask','callback 微任务函数。','无返回值','@(function(){})','v===undefined')
contract('require','name 模块名称或相对路径。','模块导出值','@("lang")','v!=null')
contract('uneval','value 可序列化的值。','源码字符串','@([1,2])','typeof v==="string"')
contract('XML XMLList','text XML 文本。','XML 节点或节点集合','new @("<a/>")','v!=null')
contract('QName Namespace','name 名称或命名空间。','XML 名称或命名空间','new @("demo")','v!=null')
for unit in ('Timeout','Interval','Immediate'):
    key='set'+unit
    test='(function(){var id='+key+'(function(){}'+(',1000' if unit!='Immediate' else '')+');clear'+unit+'(id);return id;})()'
    contract(key,'callback 回调'+('，delay 毫秒' if unit!='Immediate' else '')+'。','定时器句柄',test,'v!=null')
    contract('clear'+unit,'id 由 '+key+' 返回的句柄。','无需使用返回值',test.replace('return id;', 'return true;'),'v===true')


contract('util.debuglog','section 分类名。','按分类输出的日志函数','@("API")','typeof v==="function"')
contract('util.deprecate','fn 旧函数，msg 弃用消息。','包装后的函数','@(function(){return 1},"upgrade")','typeof v==="function"&&v()===1&&v()===1')
contract('util.log','...args 要记录的值。','无需使用返回值','@("test")','v==null')
contract('util.join','list 数组，separator 分隔符。','拼接后的字符串','@(["a","b"],"-")','v==="a-b"')
contract('util.hasOwnProperty','key 属性名。','boolean','@("missing_key96")','v===false')
contract('JSON','静态对象。stringify 接收值，parse 接收 JSON 字符串。','序列化文本或解析后的值','JSON.parse(JSON.stringify({a:1}))','v.a===1')
contract('Math','静态对象。max 接收多个数字。','最大值','Math.max(1,3)','v===3')
contract('Reflect','静态对象。get 接收对象和属性名。','属性值','Reflect.get({n:1},"n")','v===1')
contract('Intl','按语言和地区格式化数字或时间。','国际化命名空间','new Intl.NumberFormat("en").format(7)','v==="7"')
contract('Atomics','原子操作接收共享整数数组、索引和数值。','Atomics.add 返回旧值','Atomics.add(new Int32Array(new SharedArrayBuffer(4)),0,5)','v===0')
contract('WebAssembly','validate 接收字节数组。','是否为有效的 WebAssembly 模块','WebAssembly.validate(new Uint8Array([0,97,115,109,1,0,0,0]))','v===true')
contract('AbortSignal','通过控制器取得，无需自行构造。','取消信号','new AbortController().signal','v.aborted===false')
contract('MessagePort','创建 MessageChannel 后取得端口。','通信端口','(function(){var c=new MessageChannel();c.port1.close();c.port2.close();return c.port1;})()','v instanceof MessagePort')
contract('ReadableStreamDefaultReader','stream 尚未上锁的可读流。','流读取器','new @(new ReadableStream())','typeof v.read==="function"')
contract('ReadableStreamBYOBReader','stream 字节流。','可提供缓冲区的读取器','new @(new ReadableStream({type:"bytes"}))','typeof v.read==="function"')
contract('WritableStreamDefaultWriter','stream 尚未上锁的可写流。','流写入器','new @(new WritableStream())','typeof v.write==="function"')
contract('PerformanceObserver','callback 接收条目列表和观察器。','性能观察对象','new @(function(list){})','typeof v.observe==="function"')
contract('PerformanceMark','name 标记名，options 可选。','时间标记','new @("demo")','v.name==="demo"')
contract('JavaImporter','...packages Java 包对象。','包导入器','new @(java.util)','v!=null')
contract('getPackageName','appName 已安装应用名。','包名，未找到返回空值','@("AI.js Pro")')
contract('getClass','object Java 实例。','对应的类','@(new java.lang.String("A"))','v!=null')
contract('requiresApi','level 最低 Android API 级别。','版本过低抛异常','@(21)','v==null || v===true')
contract('requiresAutojsVersion','version 最低版本号或版本代码。','版本不足时抛错','@(1)','v==null || v===true')
contract('sync','fn 需要同步的函数，lock 可选锁对象。','同步包装函数','@(function(){return 7})','v()===7')
contract('Intent','action 可选 Android 动作名。','Intent 对象','new @("android.intent.action.VIEW")','String(v.getAction())==="android.intent.action.VIEW"')
contract('Paint','flags 可选画笔标记。','Android 画笔','new @()','v!=null')
contract('Canvas','可选 bitmap，绘制目标。','绘图画布','new @()')
contract('ColorMapping','使用 singleton 取得共享的颜色映射。','映射对象','@.singleton')
contract('postToMain runOnMainThread runOnUiThread','callback 交给主线程执行的函数。','回调负责更新界面，勿阻塞主线程','@(function(){console.log("UI")})')
contract('toast toastLog','message 要显示的文本。','无需使用返回值','@("已完成")')
contract('err','message 错误信息。','日志输出','@("示例错误")')
contract('clearConsole openConsole','无参数。','无需使用返回值','@()')
contract('exit stop','无必填参数，执行后当前脚本可能直接结束。','不应依赖后续代码执行','(function finish(){ @(); })')
contract('fetch','input URL 或请求对象，init 可选配置。','Promise，成功时返回 Response。','(function load(url){return @(url)})')
contract('WebSocket','url 服务地址，protocols 可选协议。','连接对象，用完请关闭。','(function connect(url){return new @(url)})')
contract('importClass','type 需要导入的 Java 类。','注册短类名。','@(java.util.ArrayList)')
contract('importPackage','pkg 需要导入的 Java 包。','注册包中类名。','@(java.util)')
contract('JavaAdapter','type 目标 Java 类型，impl 方法实现对象。','Java 适配对象','new @(java.lang.Runnable,{run:function(){log("run")}})')
contract('Script','source 脚本文本。','编译后的脚本对象','new @("1+1")')
contract('ZipFile','path 有效 ZIP 文件的路径。','归档对象，使用完毕后关闭。','(function loadZip(path){return new @(path)})')
contract('Shell','root 布尔值，是否使用已授权的 Root。','命令会话，用完关闭。','(function openShell(){return new @(false)})')
contract('shell','command 命令字符串，root 可选布尔值。','包含 code、result 和 error 的命令结果。','@("echo API",false)')
contract('animateView','view 目标控件。','视图动画对象','(function animate(view){return @(view)})')
contract('objectAnimator','target、property 和对应的变化值。','属性动画对象','(function fade(view){return @(view,"alpha",0,1)})')

def describe(name, engine, access):
    if name in ('io', '$io') and access == 'global':
        return dict(params='命名空间，无调用参数。',returns='文件工具对象，open 和 files 提供文件读写与路径操作。',
                    example='console.log(' + name + '.files.cwd());')
    if name == 'util.extend' and engine == 'rhino':
        return dict(params='Child 和 Parent 两个构造函数。', returns='无返回值，设置原型继承关系。',
                    example='function Parent() {}\nfunction Child() {}\nutil.extend(Child, Parent);\nconsole.log(new Child() instanceof Parent);')
    if name in CORE and access == 'global':
        args, returns, expr, _ = CORE[name]
        return dict(params=args, returns=returns, example='var value = ' + expr + ';\nconsole.log(value);')


def cases(index):
    for engine, access, module, name in index:
        if name not in CORE or access != 'global':
            continue
        _, _, expr, check = CORE[name]
        if name == 'util.extend' and engine == 'rhino':
            yield engine, access, name, '(function(){function Base(){} function Sub(){} util.extend(Sub,Base); return new Sub() instanceof Base;})()'
            continue
        if check:
            yield engine, access, name, '(function(){var v=' + expr + ';return ' + check + ';})()'
