"""Assemble the script-facing, offline API handbook. No device/network required."""
from collections import defaultdict
import json
from pathlib import Path
import re

from api_cv_help import describe as describe_cv
from api_details import detail

LABELS = {'rhino': 'Rhino', 'quickjs': 'QuickJS', 'nodejs': 'Node.js'}
START = {'API_START_' + engine.upper() + '.md': engine for engine in LABELS}
SNAPSHOT = 'docs/guides/api-observed.json'
GLOSSARIES = tuple('docs/guides/api-' + key + '.json'
                   for key in ('meanings', 'globals', 'media', 'runtime'))
LANGUAGE = 'docs/guides/api-language.json'
TOPICS = {
    'app': '应用管理与广播', 'auto': '无障碍服务', 'automator': '自动操作', 'device': '设备信息',
    'images': '截图与图色', 'image': '图像读写与识别', 'color': '颜色转换', 'colors': '颜色转换',
    'files': '文件与路径', 'floaty': '悬浮窗', 'floating_window': '悬浮窗', 'ui': '界面与布局',
    'dialogs': '对话框', 'console': '控制台与日志', 'engines': '脚本运行与停止', 'storages': '本地存储',
    'http': '网络请求', 'axios': '网络请求', 'accessibility': '无障碍与自动化', 'selector': '控件选择器',
    'drawing': '绘制', 'events': '事件', 'threads': '线程', 'timers': '定时器与定时任务',
    'shell': '执行命令', 'ocr': '文字识别', 'media': '媒体', 'media_projection': '屏幕录制',
    'work_manager': '后台任务', 'shizuku': 'Shizuku 服务', 'sqlite': '数据库', 'plugins': '插件',
    'zip': '压缩与解压', 'yolo': '目标检测', 'base64': '文本编解码', 'touch': '连续触控',
    'global': '全局入口', 'builtin': 'Node.js 标准模块', 'opencv': 'OpenCV 图像处理',
    'power_manager': '电源管理', 'settings': '运行设置', 'sensors': '传感器', 'crypto': '加密接口',
    'web': '网页交互', 'notifications': '通知', 'notification': '通知', 'keys': '按键',
    'java_utils': 'Java 互操作', 'ui_object': '控件对象', 'ui_selector': '控件选择器',
}
EXTRA_PAGES = {
    'window-capture-imgui': '指定窗口截图与绘制', 'touch-and-shared-capture': '共享截图与触控',
    'web': 'WebView', 'RootAutomator': 'RootAutomator', 'continuation': 'Continuation',
    'yolo': 'YOLO 目标检测', 'util': '工具函数', 'work-with-java': '调用 Java',
}
START_PICTURES = {
    '制作点击计数器': ('guide-counter.svg', '点击「加一次」后更新计数的示意图'),
    '截取一帧并区域找色': ('guide-region.svg', '区域为截图的上半屏，下面的同色点不会命中'),
}
PICTURES = {
    'ex1.png': '纵向布局', 'ex1-horizontal.png': '横向布局', 'ex-properties.png': '修改背景和文字大小',
    'ex-w.png': '设置控件宽度', 'ex-gravity.png': '控件内文字对齐', 'ex-layout-gravity.png': '父布局内对齐',
    'ex1-margin.png': '外边距', 'ex2-margin.png': '控件之间的间距', 'ex-marginLeft.png': '左侧外边距',
    'ex-padding.png': '内容内边距', 'ex-hint.svg': '输入提示示意', 'ex-input.svg': '输入与确认示意',
    'guide-frames.svg': '读图任务结束后再释放当前帧', **dict(START_PICTURES.values()),
}


def guide_meta(file, title, engines, category):
    filename = Path(file).name
    if filename == 'API_REFERENCE.md' and re.match(r'^(?:\d+\.)+\d+\s+Node\b', title):
        engines = ['nodejs']
    if filename == 'API_DETAILS.md' and title.startswith('Node '):
        engines = ['nodejs']
    if filename == 'API_EXTRAS.md':
        prefix = re.fullmatch(r'\[([^]]+)\]\s+(.+)', title)
        if not prefix:
            raise ValueError('Expected engine labels in ' + title)
        by_label = {v:k for k,v in LABELS.items()}
        engines = [by_label[key.strip()] for key in prefix[1].split(',')]
        title = prefix[2]
    if filename == '三引擎常用接口兼容说明.md':
        if title == '回归入口' or title.startswith('三引擎常用接口兼容说明'):
            return None
        engines, title = {
            '三个引擎通用': (list(LABELS), '$base64、广播与 OpenCV 扩展'),
            'Rhino 和 QuickJS': (['rhino','quickjs'], '$timers、无障碍事件与线程'),
            'Node.js': (['nodejs'], 'Node.js 模块、Axios 和图片加载器'),
        }[title]
    return dict(title=title, engines=engines, category=category)


def quick_reference(root, rows):
    """Combine names without merging same-named globals and CommonJS members."""
    snap = json.loads((root / SNAPSHOT).read_text(encoding='utf8'))
    meanings = {}
    for path in GLOSSARIES:
        glossary = json.loads((root / path).read_text(encoding='utf8'))
        overlap = meanings.keys() & glossary.keys()
        if overlap:
            raise ValueError(f'Duplicate API names in {path}: {sorted(overlap)}')
        meanings.update(glossary)
    language = json.loads((root / LANGUAGE).read_text(encoding='utf8'))
    modules = defaultdict(dict)
    aliases = defaultdict(dict)

    def add(engine, access, module, name, row=None, observed=False):
        # Top-level module names/aliases are looked up in the global list as well.
        if name == module and access == 'global':
            module = 'global'
        if module == 'opencv' and name in shared:
            engine = 'all'
        table = modules[engine, access, module]
        item = table.setdefault(name, {})
        if observed:
            item['seen'] = True
        if row:
            if row.get('aliasOf'):
                aliases[engine][name] = row['aliasOf']
            if row.get('signature'):
                item['signature'] = row['signature']
            if row['kind'] not in ('entry', 'alias'):
                item['kind'] = row['kind']

    shared = {'opencv.' + name for name in snap['opencv']}
    for engine, group in snap['engines'].items():
        for name in group['globals']:
            add(engine, 'global', 'global', name, observed=True)
        for name in group['builtins']:
            add(engine, 'require', 'builtin', name, observed=True)
        for key, access in [('modules','global'), ('require','require')]:
            for module, members in group[key].items():
                if access == 'require':
                    add(engine, access, module, module, observed=True)
                for member in members:
                    add(engine, access, module, module + '.' + member, observed=True)
    for name in shared:
        add('all', 'global', 'opencv', name, observed=True)
    for row in rows:
        add(row['engine'],row['access'],row['module'],row['name'],row)
    kinds = {'function': '函数', 'module': '模块', 'property': '属性'}
    counts = defaultdict(int)
    records = []
    for (engine, access, module), entries in sorted(modules.items()):
        engines = list(LABELS) if engine == 'all' else [engine]
        topic = TOPICS.get(module.lstrip('$'), '')
        instance = module.endswith('.prototype')
        label = module.removesuffix('.prototype') if instance else module
        if instance:
            topic = '实例成员'
        label = (label + ' · ' + topic) if topic else label
        if access == 'require' and module != 'builtin':
            label = 'require("' + module + '")' + (' · ' + topic if topic else '')
        if module in ('global','builtin'):
            label = topic
        lead = []
        if instance:
            lead.append('下表列出实例成员。先取得 ' + '`' + module[:-10] + '`' + ' 对象，通过实例调用。')
        elif module == 'builtin':
            lead.append('这些模块由 Node.js 运行时列出。按需调用 require，列表没有展开标准库内部成员。')
        elif module == 'global':
            lead.append('在脚本中直接使用这些名字。包含引擎标准对象和宿主扩展，带 $ 的名字可单独搜索。')
        elif access == 'require':
            lead.append('用 require 加载模块后，在返回对象上访问成员。')
            if re.fullmatch(r'[A-Za-z_$][\w$]*', module):
                lead.append('```js\nconst ' + module + ' = require("' + module + '");\n```')
        else:
            lead.append('通过 ' + '`' + module + '`' + ' 访问。')
        if module == 'opencv':
            lead.append('Node.js 还可用 require("@autojs/opencv") 或 require("opencv")。矩阵与检测器用完应及时释放。')
        alternatives = []
        if access == 'global':
            alternatives = sorted(k for k, v in aliases[engines[0]].items()
                                  if v == module and all(aliases[e].get(k) == v for e in engines))
            if alternatives:
                lead.append('别名 ' + '、'.join(alternatives) + '。')
        lead.append('点成员名查看参数、返回值、示例和 K40 测试情况。表中「枚举」来自 ' + snap['build'] + ' 的名称清单，「源码」来自代码提取。')
        table = []
        details = {}
        names = sorted(entries, key=lambda n:(n.casefold(),n))
        for name in names:
            row = entries[name]
            short = name.split('.prototype.')[-1] if instance else name
            signature = row.get('signature',short).replace(module + '.', '') if instance else row.get('signature',name)
            info = meanings.get(engine + ':' + name, meanings.get(name, ''))
            if module == 'builtin':
                info = language.get('builtin:' + name, '')
            elif module == 'global' and not info:
                info = language.get(name, '')
            elif name.startswith('opencv.') and not info:
                info = describe_cv(name)
            if name in aliases[engine]:
                info = '别名 → ' + aliases[engine][name] + ('。' + info if info else '')
            if not info:
                info = kinds.get(row.get('kind'), '')
                if not info:
                    info = '模块' if name == module or module == 'builtin' else ('常量' if short.split('.')[-1].isupper() else '成员')
            details[name] = detail(root, name, engine, access, module, info, signature)
            table.append('|' + '`' + signature + '`' + '|' + info.replace('|', r'\|') + '|' + ('枚举' if row.get('seen') else '源码') + '|')
        for e in engines:
            counts[e] += len(names)
        for start in range(0,len(names),46):
            chunk = names[start:start+46]
            title = label
            if len(names)>46:
                ends = [s.removeprefix(module+'.') for s in (chunk[0],chunk[-1])]
                title += ' · ' + ' … '.join(ends)
            lines = ['| 成员与签名 | 用途或类型 | 依据 |','| --- | --- | --- |',*table[start:start+46]]
            head = '\n\n'.join(lead)
            keywords = []
            for key in chunk:
                if instance:
                    keywords.append(key.replace('.prototype.', '.'))
                keywords += [alt + key[len(module):] for alt in alternatives if key.startswith(module + '.')]
            records.append(dict(title=title,engines=engines,category='模块速查',kind='guide',source=SNAPSHOT,
                link=None, content=head+'\n\n'+'\n'.join(lines), members=chunk, module=module,
                access=access, aliases=keywords, contracts={key:details[key] for key in chunk}))
    return records, dict(counts)
