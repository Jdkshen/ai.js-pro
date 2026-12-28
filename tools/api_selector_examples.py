"""Global selector, gesture, system key and screen capture examples.

Keep potentially interactive operations inside functions, so pasting a snippet
does not activate a gesture, permission prompt or clipboard operation.
"""
from functools import lru_cache

import api_media_examples


def _queries():

    queries={'selector':('', '无参数'), 'algorithm':('"BFS"', 'algorithm 遍历方式字符串 BFS 或 DFS')}
    for stem,value,desc in [
        ('id', 'submit', '资源 ID'),
        ('text', '确定', '控件文字'),
        ('desc', '返回', '无障碍描述'),
        ('className', 'android.widget.Button', '控件类名'),
        ('packageName', 'com.example.demo', '应用包名'),
    ]:
        for suffix,rule in [('', '精确匹配'), ('Contains','包含'), ('StartsWith','开头匹配'), ('EndsWith','结尾匹配'), ('Matches','正则匹配')]:
            sample=value.replace('.','[.]') if suffix=='Matches' else value
            queries[stem+suffix]=('"'+sample+'"', 'value 字符串，' + rule + desc)
    for key in 'row rowSpan rowCount column columnSpan columnCount depth drawingOrder indexInParent'.split():
        queries[key]=('1', key + ' 整数，按节点对应数值筛选')
    for key in 'checkable checked focusable focused visibleToUser accessibilityFocused selected clickable longClickable enabled password scrollable editable contentInvalid contextClickable multiLine dismissable'.split():
        queries[key]=('true','value? boolean，默认 true，传 false 匹配未设置该状态的控件')
    for key in ['bounds','boundsInside','boundsContains']:
        queries[key]=('0, 0, 320, 480', 'left, top, right, bottom 左上及右下边界，单位为像素')
    for key in ['filter','addFilter']:
        queries[key]=('function(node) { return node != null; }', 'predicate 接收节点并返回 boolean 的筛选函数')
    return queries


@lru_cache(maxsize=None)
def _index(engine):
    rows = {}
    rhino = engine == 'rhino'
    none, void = '无参数', '无返回值'

    def add(key, params, returns, example):
        rows[key] = dict(params=params, returns=returns, example=example)

    def call(key, params, returns, args='', formal=''):
        add(key, params, returns,
            'function example(' + formal + ') {\n  return ' + key + '(' + args + ');\n}')

    def delegate(module, keys):
        for key in keys.split():
            full = module + '.' + key
            item = api_media_examples.describe(full, engine, 'global')
            if item:
                item['example'] = item['example'].replace(full + '(', key + '(')
                rows[key] = item

    delegate('images', 'captureScreen requestScreenCapture findColor findColorEquals findColorInRegion findMultiColors')
    if engine == 'nodejs':
        return rows
    delegate('images', 'findImage findImageInRegion requestScreenCaptureAsync')

    for key, (args, params) in _queries().items():
        add(key, params, 'UiSelector，可继续追加条件，此时尚未查找节点',
            'var query = ' + key + '(' + args + ');')
    for original in ('auto', 'selector'):
        if original == 'auto':
            call('auto', 'mode? 字符串 "normal" 或 "fast"，必要时申请无障碍服务', void, '"normal"')
        alias = '$' + original
        item = rows[original]
        add(alias, item['params'], item['returns'], item['example'].replace(original + '(', alias + '('))

    single = 'UiObject，找不到时为 null'
    many = 'UiObjectCollection，未找到时为空集合'
    wait = ('timeout? 等待毫秒数，省略或非正数时一直等待。interval? 本地缓存刷新或远端轮询间隔毫秒数。'
            '需在非 UI 线程调用')
    call('find', none, many)
    call('findOnce', 'index? 匹配序号整数，从 0 开始，默认 0', single, '0')
    call('findOne', wait, single, '1000')
    call('untilFind', wait, many, '1000')
    call('untilFindOne', '无参数，阻塞至找到节点', 'UiObject')
    call('waitFor', '无参数，阻塞至找到节点', void)
    call('exists', none, 'boolean，是否有匹配节点')
    call('findOneOf', 'node 子树根节点 UiObject', single, 'node', 'node')
    call('findOf', 'node 子树根节点 UiObject，max? 最多返回的节点数', many, 'node, 3', 'node')
    call('findAndReturnList', 'node 子树根节点 UiObject，max 返回数量上限，-1 表示全部',
         'List<UiObject>' if rhino else 'UiObject 数组', 'node, 3', 'node')

    delegate('automator', 'click longClick press gesture gestureAsync gestures gesturesAsync input setText swipe scrollUp scrollDown')
    if rhino:
        for key in ('click', 'longClick'):
            rows[key]['params'] += '。也支持 text 字符串与可选 index 整数，或 left, top, right, bottom 四个边界值'
        for key in ('input', 'setText'):
            rows[key]['params'] += '。可在 text 前传入可编辑控件序号 index，从 0 开始'
    actions = {
        'accessibilityFocus': '请求无障碍焦点', 'clearAccessibilityFocus': '清除无障碍焦点',
        'focus': '请求输入焦点', 'clearFocus': '清除输入焦点',
        'copy': '复制选中文字', 'cut': '剪切选中文字', 'paste': '粘贴文本',
        'collapse': '收起', 'expand': '展开', 'dismiss': '关闭', 'show': '滚动到可见位置',
        'scrollForward': '向前滚动', 'scrollBackward': '向后滚动',
        'scrollLeft': '向左滚动', 'scrollRight': '向右滚动', 'contextClick': '上下文点击'
    }
    if rhino:
        actions.update(clickCenter='点击中心', select='选中控件')
    else:
        call('select', 'title 标题字符串，items 字符串数组', '整数，所选下标从 0 开始，取消为 -1',
             '"选择颜色", ["红", "蓝"]')
    for key, label in actions.items():
        if key.startswith('scroll'):
            call(key, 'index? 可用滚动控件的序号，从 0 开始，默认 0',
                 'boolean，单个控件是否成功' + label + '。未找到或拒绝滚动时为 false', '0')
        else:
            call(key, '无参数，按空选择器执行，建议先限定目标控件', 'boolean，是否成功执行' + label)
    call('setSelection', 'start, end 选区起止偏移整数，从 0 开始', 'boolean，是否设置成功', '0, 2')
    call('setProgress', 'value 进度数值，取值范围由控件决定', 'boolean，是否设置成功', '50')
    if rhino:
        for short, method in (('progress', 'setProgress'), ('selection', 'setSelection')):
            entry = rows[method]
            add(short, method + ' 的别名。' + entry['params'], entry['returns'],
                entry['example'].replace(method + '(', short + '('))
    call('scrollTo', 'row, column 目标行列整数，从 0 开始',
         'boolean，只操作首个可用滚动控件。没有匹配或控件不支持指定行列时为 false', '2, 0')

    for key, label in dict(back='返回', home='回桌面', recents='打开最近任务',
                           notifications='展开通知栏', quickSettings='打开快捷设置',
                           powerDialog='显示电源菜单', splitScreen='请求分屏').items():
        call(key, none, 'boolean，系统是否接受' + label + '请求')
    for typ, desc, value in [('Activity', 'Activity 类名', 'com.example.demo.MainActivity'),
                             ('Package', '应用包名', 'com.example.demo')]:
        call('current' + typ, none, '前台' + desc + '字符串，未获取到时可能为空')
        call('waitFor' + typ, ('activity' if typ == 'Activity' else 'packageName') + ' ' + desc +
             '字符串，period? 检查间隔毫秒数，默认 200', '无返回值，在非 UI 线程等待直至匹配', '"' + value + '", 200')
    call('getClip', none, '剪贴板文本字符串，系统限制读取时可能为空')
    call('setClip', 'text 写入剪贴板的字符串', void, '"示例"')
    dimensions = 'width, height 设计稿宽高，单位为像素'
    call('setScreenMetrics', dimensions, void, '1080, 1920')
    call('SetScreenMetrics', dimensions + ('，作用于 Root Shell' if rhino else ''), void, '1080, 1920')

    shell = void if rhino else 'Shell 命令结果对象，含 code、result 和 error'
    for key, label in dict(Back='返回', Home='主页', Menu='菜单', OK='确认', Camera='相机',
                           Power='电源', Left='向左', Right='向右', Up='向上', Down='向下',
                           VolumeUp='提高音量', VolumeDown='降低音量').items():
        call(key, '无参数，主屏优先使用已授权的 ADB 或 Shizuku，显式设置优先。发送' + label + '键', shell)
    for key, params, args in [
        ('Tap', 'x, y 点击位置像素坐标', '60, 80'),
        ('Swipe', 'x1, y1 起点和 x2, y2 终点像素坐标，duration? 持续毫秒数', '60, 180, 60, 80, 350'),
        ('Screencap', 'path 可写的 PNG 文件绝对路径字符串', '"/sdcard/Download/example.png"'),
        ('Text', 'text 输入字符串', '"demo"'), ('Input', 'text 输入字符串', '"demo"'),
        ('KeyCode', 'keyCode Android 按键码整数', '4')
    ]:
        call(key, params + '。默认通过 Root Shell 执行', shell, args)
    add('KeyEvent', 'Android 按键事件类，可读取按键常量', 'KEYCODE_BACK 等常量为整数',
        'var backCode = KeyEvent.KEYCODE_BACK;')
    for key in ('RootAutomator', '$RootAutomator', 'RootAutomator2'):
        modern = key.endswith('2')
        params = ('options? 对象，adb 和 root 为互斥布尔选项，默认使用 root' if modern else
                  'inputDevice? 触摸设备路径字符串，nonBlockingForReady? 布尔值，默认 false。也可传 {adb:true} 使用已授权的 ADB 或 Shizuku 单指模式')
        add(key, params + '。虚拟屏不支持直接写入触摸设备', '触摸控制器实例，用完调用 exit()',
            'function createController() {\n  return new ' + key + '({adb:true});\n}')
    return rows


def describe(name: str, engine: str, access: str):
    """Only real global functions, not methods with a matching suffix."""
    if access != 'global' or '.' in name or engine not in ('nodejs', 'quickjs', 'rhino'):
        return None
    row = _index(engine).get(name)
    return row.copy() if row else None
