"""Script examples checked against engine assets, not declarations inferred from table names.

Keep global images, modern require('image'), and require('images') separate.  The
tiny PNG used in the examples is generated from two repeating RGB stripes.  No
screen permission, network access or photo from the reader's device is needed.
"""
from functools import lru_cache

_PNG = 'iVBORw0KGgoAAAANSUhEUgAAAAYAAAAGCAIAAABvrngfAAAAFElEQVR4nGP4z8DAAMZwBpSklRAA/Ncj3V5Ars0AAAAASUVORK5CYII='
_MODULES = set('image images device color colors media ocr yolo accessibility auto automator selector ui_selector'.split())
_NONE = '无参数'
_VOID = '无返回值'
_POINT = 'Point {x, y}，未命中返回 null'
_OPTIONS = 'options? 对象，可传 region [x,y,宽,高] 和 threshold 0–255'
_MATCH = 'options? 对象，可传 region [x,y,宽,高] 和 threshold 相似度 0–1'
_RGB = 'color 颜色整数或 #RRGGBB 字符串'
_RECT = 'x, y 起点坐标，width, height 正整数像素'
_XY = 'x, y 从左上角起算的整数像素坐标'
_PATH = 'path 可读文件路径字符串'
_FMT = 'format? 字符串 png 或 jpeg，quality? 整数 0–100'


class _Examples:
    def __init__(self, module, engine, access):
        self.module = module
        self.engine = engine
        self.node = engine == 'nodejs'
        self.qjs = engine == 'quickjs'
        self.rhino = engine == 'rhino'
        self.modern = access == 'require'
        self.prefix = ('var api = require("' + module + '");\n') if self.modern else ''
        self.obj = 'api' if self.modern else module
        self.items = {}

    def put(self, key, params, returns, code):
        self.items[key] = dict(params=params, returns=returns, example=self.prefix + code.replace('@', self.obj))

    def read(self, key, returns, suffix='', params='无参数，直接读取属性'):
        self.put(key, params, returns, 'var value = @.' + key + suffix + ';')

    def call(self, key, params, returns, args='', *, action=False, setup=''):
        expr = '@.' + key + '(' + args + ')'
        if action:
            code = 'function example() {\n  ' + ('return ' if returns != _VOID else '') + expr + ';\n}'
        else:
            code = ('var value = ' if returns != _VOID else '') + expr + ';'
        self.put(key, params, returns, setup + code)


def _color(d):
    modern = d.module == 'color'
    result = 'Color 对象，可用 .value 获取 ARGB 整数' if modern else '有符号 32 位 ARGB 颜色整数'
    for component in ('alpha', 'red', 'green', 'blue'):
        d.call(component, _RGB + '，也可传 #AARRGGBB', '通道整数 0–255', '"#FF123456"')
    d.call('argb', 'alpha, red, green, blue 四个整数，各 0–255', result, '128, 18, 52, 86')
    d.call('rgb', 'red, green, blue 三个整数，各 0–255', result, '18, 52, 86')
    d.call('parseColor', _RGB + '，也可传 #AARRGGBB', result, '"#123456"')
    d.call('isSimilar', 'first, second 两个颜色，threshold? 整数 0–255' +
           ('，默认 0' if modern else '，algorithm? 比较算法，如 diff'), 'boolean', '"#123456", "#123457", 4')
    if modern:
        d.call('toColorInt', 'number 32 位颜色整数，接受有符号和无符号写法', '有符号 32 位整数', '0xffffffff')
        d.put('Color', 'value 32 位 ARGB 颜色整数', 'Color 对象', 'var value = new @.Color(0xFF123456);')
        for key, last in [('HSVColor', 'value 明度'), ('HSLColor', 'lightness 亮度')]:
            d.put(key, 'alpha 0–1，hue 0–360°，saturation 饱和度 0–1，' + last + ' 0–1',
                  key + ' 对象，可调用 toColor()', 'var value = new @.' + key + '(1, 120, 1, 0.5);')
        return
    for key in 'BLACK DKGRAY GRAY LTGRAY WHITE RED GREEN BLUE YELLOW CYAN MAGENTA TRANSPARENT'.split():
        d.read(key, '32 位 ARGB 颜色整数')
    d.read('mapping', '颜色名称映射对象')
    d.call('equals', 'a, b 两个颜色', 'boolean', 'colors.RED, colors.RED')
    d.call('luminance', _RGB, 'number，范围 0–1', 'colors.WHITE')
    d.call('HSVToColor', 'alpha? 整数 0–255，hsv 数组 [色相角度, 饱和度, 明度]，后两项 0–1', result, '[120, 1, 1]')
    for key, params, args in [('RGBToHSV', 'r, g, b 三个通道整数 0–255', '0, 255, 0'),
                              ('colorToHSV', _RGB, '"#00FF00"')]:
        d.call(key, params + '，output? 可写数组', '数组 [色相角度, 饱和度, 明度]', args)


def _device(d):
    if d.modern:
        d.put('Device', _NONE, 'Device 实例', 'var phone = new @.Device();')
        d.put('EventEmitter', _NONE, '事件分发器实例', 'var bus = new @.EventEmitter();')
        d.read('device', 'Device 实例')
        d.read('BrightnessMode', '对象，Manual 为 0，Automatic 为 1')
        d.read('OS', '系统版本入口，含 sdkVersionCode 和 sdkName')
        return
    for name in ('baseOS board bootloader brand buildDisplay buildId codename device hardware incremental manufacturer '
                 'model product release securityPatch display externalStorageDirectory').split():
        d.read(name, '字符串，系统可能未提供该字段')
    for name in 'serial IMEI imei androidId fingerprint macAddress'.split():
        d.put(name, '无参数，直接读取属性，需满足系统权限', '字符串或 null，系统可能拒绝或返回占位符',
              'function isPresent() { return device.' + name + ' != null; }')
    for name in 'getIMEI getAndroidId getMacAddress'.split():
        d.put(name, '无参数，受 Android 版本和权限限制', '字符串或 null，系统可能拒绝或返回占位符',
              'function isPresent() { return device.' + name + '() != null; }')
    for name in ('width', 'height', 'screenHeight', 'screenWidth'):
        d.read(name, '整数，单位为像素')
    d.read('sdkInt', 'Android API 级别整数')
    d.read('batteryPluggedTypes', '电源类型位掩码整数')
    d.read('cpuApis', '支持的 ABI 字符串列表')
    d.read('displayMetrics', '显示信息对象')
    d.read('info', '设备信息对象')
    d.read('memoryInfo', '内存信息对象，容量以字节计')
    pairs = dict(battery='电池百分比数值', brightness='系统亮度整数', brightnessMode='0 手动或 1 自动',
                 availMem='可用内存字节数', totalMem='总内存字节数', screenOrientation='字符串 portrait 或 landscape',
                 screenRotation='旋转角度 0、90、180、270，未知为 -1', charging='boolean', screenOn='boolean')
    for stream in ['alarm', 'music', 'notification']:
        pairs[stream+'Volume'] = '当前音量档位整数'
        pairs[stream+'MaxVolume'] = '最大音量档位整数'
    for field, result in pairs.items():
        d.read(field, result)
        getter = ('is' if result == 'boolean' else 'get') + field[0].upper() + field[1:]
        d.call(getter, _NONE, result)
    d.call('getVolume', 'stream 音频流名称字符串', '音量档位整数', '"music"')
    d.call('getVolumeRange', 'stream 音频流名称字符串', '包含 min、max 的对象', '"music"')
    for name in ('MusicVolume', 'AlarmVolume', 'NotificationVolume', 'Brightness', 'BrightnessMode'):
        arg = {'BrightnessMode': 'mode 整数 0 手动或 1 自动', 'Brightness': 'brightness 系统允许的亮度整数'}.get(name, 'volume 音量档位，不能超过对应最大音量')
        d.call('set' + name, arg, _VOID, 'device.get' + name + '()', action=True)
    d.call('vibrate', 'millis 振动毫秒数', _VOID, '80', action=True)
    for name in 'cancelVibration wakeUp wakeUpIfNeeded cancelKeepingAwake'.split():
        d.call(name, _NONE, _VOID, action=True)
    for key in ('keepScreenOn', 'keepScreenDim', 'keepAwake'):
        raw = key == 'keepAwake'
        d.call(key, ('flags Android 唤醒锁标志整数，' if raw else '') + 'timeout? 持有毫秒数，结束时调用 cancelKeepingAwake()',
               _VOID, ('1, ' if raw else '') + '3000', action=True)


def _media(d):
    if d.module == 'ocr':
        for key in ['create', 'createOCR']:
            expr = '@.' + key + '({backend: "mlkit"})'
            result = 'OCR 会话，使用后调用 release()'
            d.put(key, 'options? 对象，backend 可选 mlkit 或 ppocr，需对应组件',
                  'Promise<OCR 会话>，使用后调用 release()' if d.node else result,
                  expr + '.then(function(s) { s.release(); });' if d.node else 'var session = ' + expr + ';\nsession.release();')
        d.read('OCRResult', '识别结果类型，从会话 detect 的结果中获取实例')
        d.call('liveCount', _NONE, '未释放会话数，整数')
        return
    if d.module == 'yolo':
        for key, result in [('isAvailable','boolean'), ('getVersion','版本字符串，不可用时可能为 unavailable'),
                            ('getUnavailableReason','字符串，后端可用时为空')]:
            d.call(key, 'backend? 后端名称字符串，如 opencv', result, '"opencv"')
        for key in ['create', 'load']:
            d.put(key, 'options 对象，model 为本地模型路径，labels 为类别名数组。自定义 inputWidth 和 inputHeight 需成对提供',
                  'Detector 检测器，用完调用 close()',
                  'function detect(model, frame) {\n  var det = @.' + key + '({model: model, labels: ["item"]});\n'
                  '  try { return det.detect(frame); }\n  finally { det.close(); }\n}')
        d.read('Detector', '检测器类型，通过 load 获得实例')
        return
    volume = '对象 {stream, volume, max}' if d.node else '音量档位整数'
    stream = 'stream? 音频流字符串，默认 music' if d.node else _NONE
    d.call('getVolume', stream, volume)
    d.call('getMaxVolume', stream, '最大音量档位整数')
    d.call('setVolume', 'volume 音量档位整数' + ('，' + stream if d.node else ''), volume,
           '@.getVolume()' + ('.volume' if d.node else ''), action=True)
    for key in ('getMusicDuration', 'getMusicCurrentPosition', 'getMusicPosition'):
        d.call(key, _NONE, '毫秒数，依赖播放器状态')
    for key in ('volume', 'maxVolume', 'musicCurrentPosition', 'musicDuration'):
        d.read(key, '整数，' + ('单位毫秒' if key.startswith('music') else '音量档位'))
    d.call('isMusicPlaying', _NONE, 'boolean')
    d.read('musicPlaying', 'boolean')
    for key in ('musicSeekTo', 'seekToMusic'):
        d.call(key, 'positionMs 非负整数毫秒', 'boolean' if d.node else _VOID, '1000', action=True)
    for key in ('stopMusic','pauseMusic','resumeMusic','stopSound','recycle'):
        d.call(key, _NONE, 'boolean' if d.node else _VOID, action=True)
    d.call('playMusic', _PATH + ('，options? 对象，可传 volume、looping' if d.node else '，volume? 音量比例 0–1，looping? 是否循环'),
           '播放器对象' if d.node else ('boolean' if d.qjs else _VOID),
           '"./demo.mp3", ' + ('{volume: 0.4}' if d.node else '0.4, false'), action=True)
    d.call('playSound', _PATH + '，volume? 音量比例，loop? 是否循环', '播放器对象', '"./demo.mp3", 0.4, false', action=True)
    d.call('scanFile', _PATH, '媒体扫描请求结果' if d.node else _VOID, '"./demo.mp3"', action=True)
    for key in ('scanAudio', 'scanMusic'):
        d.call(key, 'options? 对象，dir 过滤目录，limit 数量上限', '音频查询结果', '{limit: 5}', action=True)
    d.read('MediaPlayer', '播放器类型，实例使用后需释放')
    d.read('music', '音乐播放接口')
    for key, arg in [('onMediaScannerConnected',''), ('onScanCompleted','path, uri')]:
        d.put(key, 'path 文件路径字符串，uri 媒体地址' if arg else _NONE, '系统回调，无返回值',
              'function callback(' + arg + ') { @.' + key + '(' + arg + '); }')


def _node_ui(d):
    d.read('accessibility', '无障碍模块的兼容引用')
    d.read('TraversalOrder', '遍历顺序枚举对象，Normal 0，Reverse 1')
    d.put('Rect', 'left, top, right, bottom 四个像素坐标', 'Rect 矩形对象', 'var rect = new @.Rect(0, 0, 60, 80);')
    d.put('NotFoundError', 'message 消息字符串，selector? 查询条件', '未找到目标时的异常对象',
          'var err = new @.NotFoundError("未找到目标");')
    d.put('UiSelector', 'initial? 查询条件对象', 'UiSelector 实例', 'var query = new @.UiSelector({text: "确认"});')
    d.call('select', 'initial? 查询条件对象', 'UiSelector 实例，构造时不点击控件', '{text: "确认"}')
    d.call('waitFor', 'target 条件对象或选择器，timeout? 毫秒数', 'boolean，超时未找到为 false', '{text: "确认"}, 1000', action=True)
    d.read('NodeView', '节点视图类型，由 root 或 tree 的查询结果创建')
    d.read('UiObject', '控件类型，从 nodes 的结果获取')
    for k, ret in dict(tree='NodeView 数组', root='Promise<NodeView 或 null>', nodes='UiObject 数组',
                       dumpNodes='UiObject 数组', currentActivity='Activity 类名字符串，可能为空',
                       currentPackage='包名字符串或 null', snapshotInfo='对象，包含节点数 nodes、完整性 complete 和快照 generation').items():
        d.call(k, _NONE, ret, action=True)
    d.call('treePage', 'limit 正整数，cursor? 上页游标，options? 对象。快照变化后须重新获取第一页',
           '分页对象，包含节点和续页游标 cursor', '32', action=True)
    for k in ['status','statusSync']:
        d.call(k, _NONE, '同步对象 {enabled, ready}，两个字段均为 boolean')
    d.call('enableService', 'options? 对象，timeout 为正整数毫秒，toast 提示开关',
           'Promise<boolean>，等待服务就绪，超时拒绝', '{timeout: 15000}', action=True)
    d.call('enableKeyEvents', 'enabled? 布尔值，默认 true', '成功返回 true，失败抛异常', 'true', action=True)
    for k in 'openSettings home recents toggleRecents notifications openNotifications back'.split():
        d.call(k, _NONE, 'Promise<boolean>', action=True)
    for k in ('clickText','setText','inputText'):
        d.call(k, 'text 文本字符串，index? 匹配序号，从 0 开始', 'Promise<boolean>', '"确认", 0', action=True)
    for k in ('scrollBackward', 'scrollForward'):
        d.call(k, 'index? 可滚动控件序号，从 0 开始', 'Promise<boolean>', '0', action=True)
    d.call('performGlobalAction', 'action 动作名称或系统动作编号', 'boolean', '"quick_settings"', action=True)
    for k in 'openQuickSettings togglePowerDialog toggleSplitScreen sendKeyCodeHeadsethook triggerAccessibilityButton triggerAccessibilityShortcut showLauncherAllApps lockScreen'.split():
        d.call(k, _NONE, 'boolean，取决于系统支持和授权', action=True)
    d.call('takeScreenshot', 'options? 对象，可传 maxWidth、maxHeight 像素上限，0 保留原尺寸',
           'Promise<Image>，使用后调用 recycle()', '{maxWidth: 720}', action=True)
    for k in ('on', 'off'):
        d.call(k, 'type 事件名，handler 回调函数，解除监听时须传同一引用', '事件模块对象',
               '"accessibility_event", handler', action=True, setup='function handler(event) {}\n')
    d.call('nextEvent', 'type 事件名称，timeout? 超时毫秒数', 'Promise<事件>，超时拒绝', '"accessibility_event", 2000', action=True)
    d.call('nextEventOrNull', 'event 事件名称，options? 超时设置', 'Promise<事件或 null>，超时返回 null',
           '"accessibility_event", 2000', action=True)
    args = 'points 坐标数组 [[x,y],…]，duration 持续毫秒数，delay? 延迟毫秒数'
    d.put('StrokeDescription', args, '单条手势轨迹', 'var line = new @.StrokeDescription([[60, 180], [60, 80]], 350, 0);')
    for k in ('gesture', 'performGesture'):
        d.call(k, args, 'Promise<boolean>', '[[60, 180], [60, 80]], 350, 0', action=True)
    d.call('performGestures', 'strokes 由 StrokeDescription 组成的数组，或逐个传入', 'Promise<boolean>',
           '[new @.StrokeDescription([[60,180],[60,80]],350,0)]', action=True)


def _ui(d):
    if d.node:
        _node_ui(d)
    result = 'Promise<boolean>' if d.node else 'boolean'
    for key in ('click','longClick'):
        d.call(key, _XY, result, '60, 80', action=True)
    d.call('press', _XY + '，duration 按住毫秒数', result, '60, 80, 350', action=True)
    d.call('swipe', 'x1, y1 起点，x2, y2 终点，duration 滑动毫秒数', result, '60, 180, 60, 80, 350', action=True)
    if d.node:
        return
    d.call('setFlags', 'flags 标志名或名称数组，支持 findOnUiThread、useUsageStats、useShell', _VOID, '["findOnUiThread"]', action=True)
    d.call('setMode', 'mode "normal" 或 "fast"', _VOID, '"normal"', action=True)
    if d.module == 'auto':
        for k in ('waitFor','clearCache'):
            d.call(k, _NONE, _VOID, action=True)
        for k, ret in dict(service='当前无障碍服务或 null', root='当前根节点或 null',
                           rootInActiveWindow='活动窗口根节点或 null', windows='窗口列表', windowRoots='根节点列表').items():
            d.put(k, '无参数，读取属性', ret, 'function example() { return auto.' + k + '; }')
        d.put('getWindowRoot', 'window 来自 auto.windows 的窗口', '根节点或 null',
              'function rootOf(window) { return auto.getWindowRoot(window); }')
        d.call('setWindowFilter', 'filter 接收窗口并返回 boolean 的函数，或 null', _VOID,
               'function(window) { return !!window; }', action=True)
        for key in ('registerEvent','registerEvents'):
            many = key.endswith('s')
            d.put(key, 'names 事件名称字符串数组' if many else 'name 事件名字符串，callback 监听函数',
                  '事件分发器，结束时调用 dispose()',
                  'function example() {\n  var listener = auto.' + key +
                  ('(["window_state_changed"]);' if many else '("window_state_changed", function(e) {});') +
                  '\n  listener.dispose();\n}')
        return
    d.call('input', 'text 追加文本字符串', result, '"示例"', action=True)
    if d.qjs:
        d.call('setText', 'text 文本字符串。单传 text 修改全部输入框。也可传 index, text，序号从 0 开始，-1 表示全部',
               'boolean，目标全部写入成功为 true。无匹配时为 false。序号非整数或小于 -1 时抛出 RangeError',
               '0, "示例"', action=True)
    else:
        d.call('setText', 'text 替换文本字符串', result, '"示例"', action=True)
    d.call('takeScreenshot', _NONE, '图片对象，用完调用 recycle()', action=True)
    for k in ['scrollUp','scrollDown']:
        params = ('index? 可用滚动控件的序号，从 0 开始，默认 0' if d.qjs else
                  'index? 可滚动控件序号，从 0 开始，不传时选主要滚动区域')
        d.call(k, params, 'boolean，是否成功滚动。未找到或拒绝滚动时为 false', action=True)
    d.call('headsetHook', _NONE, result, action=True)
    for k, arg in [('switchToInputMethod','packageName 输入法包名'),('switchToInputMethodWithId','id 输入法服务标识符')]:
        d.put(k, arg, result, 'function selectInput(value) { return automator.' + k + '(value); }')
    for k in ('gesture', 'gestureAsync', 'gestures', 'gesturesAsync'):
        many = k.startswith('gestures')
        d.call(k, '每条轨迹为 [延迟毫秒, 持续毫秒, [x,y], ...]，可传多条' if many else 'duration 持续毫秒数，随后传入多个 [x,y] 坐标',
               _VOID if k.endswith('Async') and d.rhino else result, '[0, 350, [60,180], [60,80]]' if many else '350, [60,180], [60,80]', action=True)


def _frame(d):
    if d.node:
        d.put('captureIndependent', 'options? 对象，waitMs 1–5000 毫秒。脚本绑定虚拟屏后，打开小窗或画中画。',
              'Promise<结果>。仅 status 为 frame 时可用 image 和 meta。小窗未就绪时可能返回 noFrame。',
              'async function readFrame() {\n  const r = await @.captureIndependent({waitMs: 1000});\n'
              '  if (r.status !== "frame") return r.status;\n'
              '  try { return [r.meta.displayId, r.meta.width, r.meta.height]; }\n'
              '  finally { r.image.recycle(); }\n}\nreadFrame().then(console.log).catch(console.error);')
        d.put('startCaptureTrace', 'options? 对象，capacity 为 1–4096，默认 512', '追踪会话，stop() 返回聚合统计',
              'var trace = @.startCaptureTrace({capacity: 32});\nvar report = trace.stop();')
        d.put('readPixelsInto', 'image 图片对象，target 为容量至少宽×高×4 的 Node Buffer，options? 对象可指定 region',
              '同步元数据对象，含 width、height、bytes、rowStride。像素写入 target',
              'function firstPixel(image) {\n  var out = Buffer.alloc(4);\n'
              '  @.readPixelsInto(image, out, {region:[0,0,1,1]});\n  return out.readUInt32LE(0);\n}')
    d.call('openFrameStream', 'options? 对象，displayId 用当前虚拟屏编号，省略时使用脚本绑定的目标',
           ('Promise<帧流>' if d.node else '帧流对象') + '，结束时调用 close()', '{}', action=True)
    if d.module == 'image':
        return
    d.call('requestScreenCapture', 'options? 截图配置对象，需用户确认系统授权', 'boolean，是否获准', action=True)
    d.call('requestScreenCaptureAsync', 'options? 截图配置对象', 'Promise<boolean>' +
           ('，扩展通道可能直接返回 boolean' if d.rhino else ''), action=True)
    d.call('captureScreen', 'options? 截图选项，' + ('fresh 和 timeoutMillis 可配置' if d.node else '需先申请截图'),
           '图片对象，用完调用 recycle()', action=True)
    d.call('captureScreenPlane', 'options? 录屏配置，需可用的录屏源',
           '借用底层缓冲的 ImageWrapper，下一次取帧前完成读取', action=True)
    d.call('stopScreenCapture', _NONE, '成功返回 true' if d.node else _VOID, action=True)
    d.call('getScreenCaptureOptions', _NONE, '当前录屏配置或 null')
    d.call('shareScreenCapture', _NONE, '截图共享凭据字符串，勿写入日志', action=True)
    d.put('useSharedScreenCapture', 'token 非空共享凭据字符串', 'boolean，是否成功绑定',
          'function attach(token) { return @.useSharedScreenCapture(token); }')
    d.call('isWindowCaptureAvailable', _NONE, 'boolean，当前环境是否支持窗口截图')
    d.call('listCaptureWindows', _NONE, '主屏可选窗口列表。绑定虚拟屏时拒绝访问主屏，请使用 images.captureScreen()。', action=True)
    d.put('captureWindow', 'options 对象，windowId 为目标窗口编号，packageName? 包名，timeout? 1–5000 毫秒' +
          ('，size? 0–4096' if d.qjs else ''), '元数据对象，image 为需释放的图片',
          'function grab(id) { return @.captureWindow({windowId: id, timeout: 2000}); }')
    for key in 'on once addListener prependListener prependOnceListener removeListener'.split():
        d.put(key, 'event 事件名，listener 监听函数，移除时须使用原函数引用', '事件分发器',
              'function changeListener(listener) { return @.' + key + '("screen_capture", listener); }')
    d.call('emit', 'event 事件名，可继续传递参数', 'boolean，是否有监听器处理', '"demo"')
    d.call('eventNames', _NONE, '已注册事件名称数组')
    d.call('listenerCount', 'event 事件名', '监听器数量整数', '"screen_capture"')
    d.call('listeners', 'event 事件名', '监听函数列表', '"screen_capture"')
    d.call('removeAllListeners', 'event? 事件名称，不传会影响所有事件', '事件分发器', '"demo"', action=True)
    d.call('getMaxListeners', _NONE, '最大监听器数量整数')
    d.call('setMaxListeners', 'n 监听器数量上限整数', '事件分发器', '12', action=True)
    d.call('select', _NONE, '事件分发器，result 事件携带选择的图片或 null', action=True)


def _pictures(d):
    """Every pure operation receives the same small synthetic image, never a screenshot."""
    modern = d.module == 'image'
    async_node = modern and d.node
    decode = 'decodeImageSync' if modern else 'fromBase64'
    frame = 'var img = @.' + decode + '("' + _PNG + '");'
    d.read('Image', '图片类型，通过读取或解码创建实例')
    d.read('ImageFeatures', '图像特征类型，使用后释放实例')
    d.read('ImageFeaturesImpl', '图像特征实现类型')
    d.read('FeatureDetectMethod', '特征提取方式枚举，含 SIFT 和 ORB')
    d.read('FeatureMatcher', '特征匹配器枚举，如 FLANNBASED')
    d.read('MAX_LEVEL_AUTO', '整数 -1，表示自动选层级')
    d.read('opencvImporter', 'Rhino 的 OpenCV 类导入对象')
    d.read('opencv', 'OpenCV Java 类映射对象')

    def op(name, params, ret, args='', *, setup='', finish='', capture=True, owned=False,
           as_function=False, no_promise=False):
        # Node's image namespace deliberately exports a few synchronous methods without a Sync suffix.
        variants = [(name, async_node and not no_promise)]
        if modern:
            variants.append((name+'Sync', False))
        for key, awaited in variants:
            lines = []
            if capture:
                lines.append(frame)
            if setup:
                lines.append(setup)
            if capture:
                lines.append('try {')
            pad = '  ' if capture else ''
            lines.append(pad + 'var result = ' + ('await ' if awaited else '') + '@.' + key + '(' + args + ');')
            if owned:
                lines.append(pad + 'if (result) result.recycle();')
            if finish:
                lines.append(pad + finish)
            if capture:
                lines.append('} finally { img.recycle(); }')
            example = '\n'.join(lines)
            if as_function or awaited:
                fn = ('async ' if awaited else '') + 'function example() {\n  ' + example.replace('\n', '\n  ') + '\n}'
                example = fn if as_function else fn + '\nexample().catch(console.error);'
            d.put(key, params, ('Promise<' + ret + '>') if awaited else ret, example)

    im = 'img 图片对象'
    own = '新图片对象，需 recycle()'
    for key in ('read', 'readImage'):
        op(key, _PATH, own, '"./sample.png"', capture=False, owned=True, as_function=True)
    for key in ('load', 'loadImage'):
        op(key, 'url 图片地址字符串', own, '"https://example.org/demo.png"', capture=False, owned=True, as_function=True)
    if modern:
        op('decodeImage', 'text 图片编码字符串，encoding? 默认 base64', own, '"' + _PNG + '", "base64"', capture=False, owned=True)
        op('decodeImageFromBuffer', 'buffer 已编码图片字节', own, '@.encodeImageToBufferSync(img, "png", 100)', owned=True)
        op('encodeImage', im + '，encoding? 默认 base64，' + _FMT, '编码字符串', 'img, "base64", "png", 100')
        op('encodeImageToBuffer', im + '，' + _FMT, '包含图片字节的 Buffer', 'img, "png", 100')
    else:
        op('fromBase64', 'base64 图片编码字符串', own, '"' + _PNG + '"', capture=False, owned=True)
        op('fromBytes', 'bytes 编码后的图片字节数组', own, '@.toBytes(img, "png", 100)', owned=True)
        for key, ret in [('toBytes', '图片字节数组'), ('toBase64', 'Base64 字符串'), ('compress', 'Uint8Array')]:
            op(key, im + '，' + _FMT, ret, 'img, "png", 100')
    for key in ('save', 'saveImage', 'write', 'writeImage'):
        q_write = modern and d.qjs
        op(key, im + '，path 输出路径，' + ('quality? 0–100，格式由扩展名决定' if q_write else _FMT),
           _VOID if q_write else 'boolean', 'img, "./demo.png", ' + ('100' if q_write else '"png", 100'), as_function=True)
    d.put('recycle', im, 'boolean，资源释放结果', frame + '\n@.recycle(img);')
    d.call('diagnostics', _NONE, '诊断对象，含 liveCount、registeredPixels、limit 和 handles')
    d.call('handles', _NONE, '诊断对象，handles 字段为当前图片句柄列表')
    op('sizeOf', im, '对象 {width, height}，单位为像素', 'img', no_promise=True)
    op('pixel', im + '，' + _XY, '32 位 ARGB 颜色整数，可用 >>> 0 统一为无符号', 'img, 0, 0', no_promise=True)
    op('copy', im, own, 'img', owned=True)
    op('clip', im + '，' + _RECT, own, 'img, 0, 0, 3, 4', owned=True)
    op('resize', im + '，size [宽,高]，interpolation? 插值方式', own, 'img, [3,4]', owned=True)
    op('scale', im + '，fx, fy 水平和垂直缩放倍率，interpolation? 插值方式', own, 'img, 0.5, 0.5', owned=True)
    op('rotate', im + ('，angle 90、180、270 度' if d.qjs else '，degree 角度，x?, y? 旋转中心'), own, 'img, 90', owned=True)
    op('concat', 'img1, img2 图片对象，direction? ' +
       ('拼接方向 "horizontal"（默认）或 "vertical"' if d.qjs else '第二张图的方向 "RIGHT"（默认）、"LEFT"、"TOP" 或 "BOTTOM"'),
       own, 'img, img, "vertical"' if d.qjs else 'img, img, "BOTTOM"', owned=True)
    for name in ('grayscale', 'gray'):
        op(name, im, own, 'img', owned=True)
    op('cvtColor', im + '，code 颜色空间转换名称', own, 'img, "RGBA2GRAY"', owned=True)
    for key, arg in [('blur','3' if d.qjs else '[3,3]'), ('medianBlur','3'), ('gaussianBlur','[3,3], 1')]:
        op(key, im + '，' + ('size 正奇数' if arg=='3' else 'size [宽,高]') +
           ('，sigmaX 水平标准差，sigmaY? 垂直标准差' if key=='gaussianBlur' else ''), own, 'img, ' + arg, owned=True)
    op('interval', im + '，' + _RGB + '，threshold 通道阈值', own + '，二值掩码', 'img, "#ff0000", 5', owned=True)
    op('inRange', im + '，lowerBound, upperBound 下限与上限颜色', own + '，二值掩码',
       'img, "#f00000", "#ff1010"', owned=True)
    gray = '@.grayscaleSync(img)' if modern else '@.grayscale(img)'
    for key, params, ret, args in [
        ('threshold', 'threshold 阈值，maxValue 最大值，type? 阈值类型', own, '120, 255, ' + ('0' if d.qjs else '"BINARY"')),
        ('adaptiveThreshold', 'maxValue 最大值，adaptiveMethod "MEAN_C" 或 "GAUSSIAN_C"，thresholdType "BINARY" 或 "BINARY_INV"，blockSize 大于 1 的奇数，C 为从局部阈值中减去的数',
         own, '255, "MEAN_C", "BINARY", 3, 2'),
        ('findCircles', 'options? 对象，可传 dp 累加器分辨率反比、minDst 最小圆心间距、param1 边缘阈值、param2 累加器阈值、minRadius 和 maxRadius 半径范围，距离单位为像素' +
         ('。region? 为 [x,y,宽,高]，返回圆心相对该区域' if d.rhino else ''),
         '圆心与半径数组 [{x,y,radius}]，未检出时为空数组', '{minRadius: 1}')
    ]:
        call = 'var result = @.' + key + '(gray, ' + args + ');'
        if ret == own:
            call += '\n  result.recycle();'
        if modern:
            d.put(key, 'gray 灰度图，' + params, 'Promise<' + ret + '>',
                  frame + '\nvar gray = ' + gray + ';\n@.' + key + '(gray, ' + args + ').then(function(out) { out.recycle(); })'
                  '.finally(function() { gray.recycle(); img.recycle(); });')
            key += 'Sync'
            call = call.replace('@.threshold(', '@.thresholdSync(')
        d.put(key, 'gray 灰度图，' + params, ret,
              frame + '\nvar gray = ' + gray + ';\ntry {\n  ' + call + '\n} finally { gray.recycle(); img.recycle(); }')
    op('readRaw', 'path 原始 RGBA 文件路径，width, height 图像宽高', own, '"./screen.raw", 720, 1280', capture=False, owned=True, as_function=True)
    if d.qjs:
        op('readPixels', _PATH, '像素对象 {width,height,data}', '"./sample.png"', capture=False, as_function=True)
    else:
        op('readPixels', im + '，rect? [x,y,宽,高]', '像素对象 {data,width,height}', 'img, [0,0,3,3]')
    op('pixelBuffer', im + '，rect? [x,y,宽,高]', '像素视图，按 rowStride 逐行读取，使用后调用 release()',
       'img', finish='try { result.pixelAt(0, 0); } finally { result.release(); }')
    op('getPixels', im + '，options? 对象，含 region 和 format，格式 argb 或 gray',
       '对象 {data: Uint8Array, width, height, format}', 'img, {format:"argb"}')
    op('samplePixels', im + '，points 非空 [[x,y],…]，至多 65536 个点', 'Int32Array，依次存放 ARGB',
       'img, [[0,0],[1,0]]')
    op('exportPixels', im + '，options? 可传 points 或 region，format 选 argb 或 gray，path 必须是应用 files 或 cache 下的绝对路径，省略时复用进程临时文件，下一次导出可能覆盖它',
       '文件描述对象，含 path、bytes、format', 'img, {format:"gray"}', as_function=True)
    op('prepFrame', im + '，options? 对象，可传 needGray、resize [宽,高]',
       '对象 {gray,resized,size}，新图片需单独回收', 'img, {needGray:true, resize:[3,3]}',
       finish='if (result.gray) result.gray.recycle();\n  if (result.resized) result.resized.recycle();')

    first = 'img, "#ff0000"'
    p = im + '，' + _RGB
    hit = _POINT
    op('findColor', p + '，' + _OPTIONS, hit, first + ', {threshold:4}')
    op('findColorInRegion', p + '，' + _RECT + '，threshold? 容差整数', hit, first + ', 0, 0, 6, 6, 4')
    op('findColorEquals', p + '，' + _RECT, hit, first + ', 0, 0, 6, 6')
    op('detectsColor', p + '，' + _XY + ('，options? 阈值选项对象' if modern else '，threshold? 整数容差'),
       'boolean', first + ', 0, 0', no_promise=True)
    for key in ('findColors', 'findColorsPacked', 'findAllPointsForColor','countColor'):
        op(key, p + '，' + _OPTIONS, '匹配像素数量整数' if key=='countColor' else
           ('扁平坐标序列 [x0,y0,…]' if key.endswith('Packed') else '坐标点数组'), first + ', {threshold:4}')
    path = 'img, "#ff0000", [[1,0,"#00ff00"]]'
    params = im + '，firstColor 起点颜色，paths 偏移数组 [[dx,dy,color],…]'
    if d.qjs and modern:
        path = 'img, {firstColor:"#ff0000", offsetColors:[{offsetX:1,offsetY:0,color:"#00ff00"}]}'
        params = im + '，path 对象，含 firstColor 和 offsetColors [{offsetX,offsetY,color}]'
    op('findMultiColors', params + '，' + _OPTIONS, hit, path)
    for key in ('findMultiColorsAll','findMultiColorsAllPacked'):
        op(key, params + '，' + _OPTIONS, '扁平坐标序列 [x0,y0,…]' if key.endswith('Packed') else '坐标点数组', path)
    if modern:
        op('detectsMultiColors', params + '，' + _XY + '，options? 阈值选项对象', 'boolean', path + ', 0, 0', no_promise=True)
    else:
        op('detectsMultiColors', im + '，' + _XY + '，firstColor 起点颜色，paths 偏移数组，options? 阈值选项对象',
           'boolean', 'img, 0, 0, "#ff0000", [[1,0,"#00ff00"]]')
    op('getSimilarity', 'img1, img2 同尺寸图片，options? 对象，type 默认 MSSIM', '相似度数值', 'img, img')
    op('analyzeXiangqiBoard', im + ('，options? 可传 debug' if d.node else ''), '分析对象，先检查 ok 再读取 grid 和 circles', 'img')
    op('detectXiangqiCircles', im + '，grid 含 originX、originY、stepX、stepY 的标定对象',
       '棋子圆形检测结果', 'img, {originX:1,originY:1,stepX:1,stepY:1}', as_function=True)
    op('toMat', im, 'OpenCV Mat，需 release()', 'img', finish='result.release();')
    d.put('matToImage', 'mat OpenCV 矩阵', own, 'function convert(mat) { return @.matToImage(mat); }')
    d.put('detectAndComputeFeatures', im + '，options? 可指定 method、scale、region、grayscale',
          '图像特征对象，需 recycle()', 'function extract(img) { return @.detectAndComputeFeatures(img, {method:"SIFT"}); }')
    d.put('createSiftMatcher', 'template 模板图片，options? 匹配参数', '可重复使用的匹配器，需 close()',
          'function match(img, tpl) {\n  var matcher = @.createSiftMatcher(tpl);\n'
          '  try { return matcher.match(img); } finally { matcher.close(); }\n}')
    template = im + '，template 模板图片，'
    for key, params, ret, args in [
        ('findImage', template + _MATCH, hit, 'img, tpl, {threshold:0.9}'),
        ('findImageInRegion', template + _RECT + '，threshold? 相似度 0–1', hit, 'img, tpl, 0, 0, img.width, img.height, 0.9'),
        ('matchTemplate', template + _MATCH, '匹配数组' if modern else '匹配对象，含 matches 和 points', 'img, tpl, {threshold:0.9}'),
        ('matchTemplateMulti', 'img 图片，templates 非空模板数组，' + _MATCH, '每个模板对应一组匹配的二维数组', 'img, [tpl]'),
        ('matchMany', 'img 图片，windows 区域数组，templates 模板数组，' + _MATCH,
         '按区域及模板索引排列的匹配结果', 'img, [[0,0,img.width,img.height]], [tpl]'),
        ('matchSift', template + 'options? 特征匹配设置', 'SIFT 匹配结果对象，需检查匹配状态', 'img, tpl'),
        ('matchSiftFast', template + 'options? 特征匹配设置', 'SIFT 匹配结果对象，需检查匹配状态', 'img, tpl'),
        ('matchFeatures', 'sceneFeatures, objectFeatures 两个特征对象，options? 匹配器与比例选项',
         '匹配结果或 null', 'sceneFeatures, objectFeatures')
    ]:
        varnames = args if key=='matchFeatures' else 'img, tpl'
        for suffix in (('', 'Sync') if modern else ('',)):
            d.put(key+suffix, params, 'Promise<' + ret + '>' if async_node and not suffix else ret,
                  'function locate(' + varnames + ') {\n  return @.' + key + suffix + '(' + args + ');\n}')


@lru_cache(maxsize=None)
def _module(module, engine, access):
    d = _Examples(module, engine, access)
    if module in ('color','colors'):
        _color(d)
    elif module == 'device':
        _device(d)
    elif module in ('image','images'):
        _frame(d)
        _pictures(d)
    elif module in ('media','ocr','yolo'):
        _media(d)
    else:
        _ui(d)
    return d.items


def describe(name: str, engine: str, access: str):
    """Return a JS snippet and parameter/return contracts for a named API."""
    module, _, key = name.partition('.')
    if module not in _MODULES or engine not in ('rhino','quickjs','nodejs'):
        return None
    if not key:
        if access == 'require':
            return dict(params='模块名称字符串 "' + module + '"', returns='模块导出对象',
                        example='var api = require("' + module + '");')
        return None
    row = _module(module, engine, access).get(key)
    return row.copy() if row else None
