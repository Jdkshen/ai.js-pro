"""Member details shared by the local reader and MCP. Sources are reviewed at build time."""
import json
from pathlib import Path
from functools import lru_cache
import api_core_examples as core
import api_cv_examples as cv
import api_extension_examples as extension
import api_host_examples as host
import api_media_examples as media
import api_platform_examples as platform
import api_selector_examples as selector

PROVIDERS = (core, selector, media, host, platform, extension, cv)
EVIDENCE = 'docs/guides/api-device-checks.json'
SOURCES = [f'tools/{p.__name__}.py' for p in PROVIDERS] + [
    'tools/api_details.py', EVIDENCE, 'tools/api_cv_cases.json',
    'tools/api_media_cases.json', 'tools/api_host_cases.json', 'tools/api_extension_cases.json',
    'tools/api_selector_cases.json']
FIELD_HINTS = {
    'undefined': '未赋值时的原始值 undefined。', 'null':'空值。', 'NaN':'非数值标记，可用 Number.isNaN 判断。',
    'Infinity':'表示正无穷的 number。', 'activity':'当前界面的 Activity，普通脚本中可为 undefined。',
    'Call':'Rhino 内部调用对象。','CallSite':'Rhino 调用栈位置。','With':'Rhino 内部作用域对象。',
    'globalThis':'脚本全局对象。','global':'脚本全局对象。', 'util.java':'Java 工具对象。',
}
SOURCES.extend(p.relative_to(Path(__file__).resolve().parents[1]).as_posix()
               for p in sorted(Path(__file__).resolve().parent.glob('api_*_extra_cases.json')))
GLOBALS = {
    'open':'files.open', 'newWebSocket':'web.newWebSocket', 'newInjectableWebView':'web.newInjectableWebView',
    'newInjectableWebClient':'web.newInjectableWebClient',
    **{n:'app.'+n for n in 'launch launchApp launchPackage openAppSetting'.split()},
    **{n:'dialogs.'+n for n in 'alert confirm prompt rawInput multiChoice singleChoice'.split()},
}
# Rhino may enumerate bean property names even when the getter needs arguments.
BEAN = {
    'app.apkInfo':'getApkInfo','app.appInfo':'getAppInfo','app.appName':'getAppName',
    'app.installedApplicationList':'getInstalledApplicationList','app.pathFromUri':'getPathFromUri',
    '$debug.stackTrace':'getStackTrace','events.keyInterceptionEnabled':'isKeyInterceptionEnabled',
    'sensors.sensor':'getSensor','settings.enabled':'isEnabled',
    'work_manager.intentTask':'getIntentTask','work_manager.timedTask':'getTimedTask',
    'timers.immediate':'setImmediate','timers.interval':'setInterval','timers.timeout':'setTimeout',
    **{'files.'+n:k for n,k in dict(dir='isDir',emptyDir='isEmptyDir',extension='getExtension',
        file='isFile',humanReadableSize='getHumanReadableSize',name='getName',
        nameWithoutExtension='getNameWithoutExtension',simplifiedPath='getSimplifiedPath').items()}}
TYPES = {'number':'数字','string':'字符串','boolean':'布尔值','object':'对象','function':'函数对象',
         'undefined':'undefined','null':'null','bigint':'大整数'}
@lru_cache(maxsize=1)
def results(root):
    data = json.loads((root/EVIDENCE).read_text(encoding='utf8'))
    return {(e,a,m,n):(kind,level) for e,a,m,n,kind,level in data['rows']}


def lookup(name,engine,access):
    for provider in PROVIDERS:
        record = provider.describe(name,engine,access)
        if record:
            return dict(record)


def detail(root, name, engine, access, module, info, signature):
    kind,level = results(root).get((engine,access,module,name),('unknown','untested'))
    if engine == 'all':
        # One contract is shared by the three engines. Only claim their common evidence.
        states = {results(root).get((e,access,module,name),('unknown','untested'))
                  for e in ('rhino','quickjs','nodejs')}
        if len(states) == 1:
            kind,level = states.pop()
        elif all(k == 'function' for k,_ in states):
            kind,level = 'function','found'
    item = None
    if access == 'require' and name in (module, '@autojs/opencv') or module == 'builtin':
        spec = ('node:' if module == 'builtin' and not name.startswith('node:') else '') + name
        item = dict(params='模块名 "' + spec + '"。', returns='模块的导出值。' + info,
                    example='var api = require("' + spec + '");\nconsole.log(typeof api);')
        if name == 'trace_events':
            item.update(returns='Node.js 主线程的原生跟踪模块。createTracing 接受非空 categories 字符串数组。请在独立可写目录启动脚本，避免覆盖 node_trace 日志，用完立即关闭跟踪。',
                        example='const fs = require("node:fs");\nconst trace = require("node:trace_events");\nconst t = trace.createTracing({categories:["node.fs.sync"]});\nt.enable();\ntry { fs.statSync("."); } finally { t.disable(); }')
    if name == 'ui.emitter' and engine == 'rhino':
        item = dict(params='属性，直接读取。', returns='当前界面的事件对象，普通脚本返回 null。',
                    example='var emitter = ui.emitter;\nif (emitter) emitter.on("resume", function(){ log("已恢复"); });')
    if engine=='rhino' and name in BEAN and kind in ('undefined','skip'):
        getter = module+'.'+BEAN[name]
        alt = lookup(getter,engine,access)
        if alt:
            item = dict(alt,params='使用 '+getter+'。'+alt['params'], returns=alt['returns']+' 直接读取属性时可能为 undefined。')
    if not item and name in GLOBALS and module=='global':
        ref=GLOBALS[name]
        alt=lookup(ref,engine,access)
        if alt:
            item=dict(alt, example=alt['example'].replace(ref+'(',name+'('))
    if not item:
        item=lookup(name,engine,access)
    if not item:
        # Don't invent a callable contract for namespaces or internal constructors.
        title = FIELD_HINTS.get(name,info)
        item=dict(params='直接读取，无调用参数。',returns=TYPES.get(kind,'运行时对象')+'。'+title,
                  example='console.log(typeof '+name+');')
        if kind=='function' and not name.startswith('$'):
            item['params']='在当前脚本中检查此入口。'+('源码签名 '+signature if '(' in signature else '未确认可直接构造或调用。')
    if not all(isinstance(item.get(k),str) and item[k].strip() for k in ('params','returns','example')):
        raise ValueError((name,engine,access,item))
    if name == 'KeyCode':
        item = dict(item, params='keyCode Android 整数键码。主页、方向、确认、音量等快捷键可走已授权的 ADB 或 Shizuku，显式选择 ADB 时不支持的键码将报错。')
    if name.startswith('keys.') and name.split('.')[-1] in ('Home','Menu','Camera','Power','VolumeUp','VolumeDown') or name == 'rawInput.roll':
        item = dict(item, params=item['params']+' 可先用 shell.setDefaultOptions({adb:true}) 选择已授权的 ADB 或 Shizuku。')
    if name in ('Home','home','keys.Home','accessibility.home'):
        item = dict(item, returns=item['returns']+(' 虚拟屏无法确认桌面时返回 false。' if name=='keys.Home' else ' 虚拟屏无法确认桌面时会报告 VD_HOME_NOT_CONFIRMED。')+'请回读当前应用。')
    if name in ('Up','Down','Left','Right','OK','keys.Up','keys.Down','keys.Left','keys.Right','keys.OK'):
        item = dict(item, returns=item['returns'].rstrip('。')+'。脚本绑定虚拟屏后，方向键和确认键只发送到该屏，需检查目标控件是否响应。')
    if name in ('device.getMacAddress','device.getIMEI'):
        item = dict(item, returns='字符串或 null。系统限制、缺少权限、空值和系统占位符统一返回 null。请提供无需设备标识也能使用的路径。不会自动申请权限。')
    if name == 'engines.execAutoFile':
        item = dict(item, params=item['params']+' 可显式传 {adb:true}，只接受同分辨率、默认方向的 v1 单指短点。文件不超过 64 KiB，最多 8 点，总时长不超过 10 秒，点间隔至少 500 毫秒，按住 1–150 毫秒。仅转换为点击，不复刻按压时长。', example='function replay(path) { return engines.execAutoFile(path, {adb:true}); }', returns=item['returns'].rstrip('。')+'。ADB 模式先校验整份录制，拒绝滑动、多指、循环和虚拟屏。原始事件回放仍需 Root。收到执行句柄后请核对子脚本结果。')
    if name == 'events.observeGesture':
        item = dict(item, params='无参数。Android 8 及以上，主屏脚本工作线程调用。连接无障碍后需用户单次确认。触摸探索会让单击变成选中、双击打开、双指滚动。', returns=('开启成功返回 true。' if engine == 'quickjs' else '成功无返回值。')+'其他读屏服务已占用、拒绝或超时会报错。结束脚本或移除最后一个 gesture 监听即可恢复。', example='function listenOnce() {\n  events.observeGesture();\n  function receive(direction) {\n    events.removeListener("gesture", receive);\n    console.log(direction);\n  }\n  events.on("gesture", receive);\n  setTimeout(function () { events.removeListener("gesture", receive); }, 10000);\n}')
    if name in ('accessibility.triggerAccessibilityButton','accessibility.triggerAccessibilityShortcut'):
        item = dict(item, params='无参数。连接无障碍服务后，在系统设置中为测试目标配置'+('无障碍功能按钮。' if name.endswith('Button') else '音量键快捷方式。'), returns='布尔值。未配置目标或系统不接受请求时返回 false。true 表示系统已接受，请回读目标页面确认效果。')
    if name in ('debug.dumpAndSendHprof','$debug.dumpAndSendHprof'):
        item = dict(item, returns=item['returns'].rstrip('。')+'。仅在本地生成 ZIP，不自动上传。建议使用应用私有目录并留足压缩时间。')
    if name in ('splitScreen','accessibility.toggleSplitScreen'):
        item = dict(item, returns=item['returns'].rstrip('。')+'。主屏系统动作不可用时，尝试已授权的 ADB 或 Shizuku，并回读状态。返回 false 时请手动检查窗口。')
    if name in ('VolumeUp','VolumeDown','Power','Menu','Camera','keys.VolumeUp','keys.VolumeDown','keys.Power','keys.Menu','keys.Camera','rawInput.roll'):
        item = dict(item, returns=item['returns'].rstrip('。')+'。虚拟屏不支持此操作，也不会回退到主屏。')
    return [item['params'],item['returns'],item['example'],level]
