(function () {
    'use strict';
    const data = window.AIJS_API_REFERENCE;
    const search = document.getElementById('search'), category = document.getElementById('category');
    const results = document.getElementById('results'), status = document.getElementById('status');
    const empty = document.getElementById('empty'), more = document.getElementById('more');
    const filters = document.getElementById('filters'), filterToggle = document.getElementById('filter-toggle');
    const notice = document.getElementById('notice');
    const buttons = Array.from(document.querySelectorAll('[data-engine]'));
    let noticeTimer;
    function tell(message) {
        clearTimeout(noticeTimer); notice.textContent = message; notice.hidden = false;
        noticeTimer = setTimeout(() => {notice.hidden = true;}, 2600);
    }
    function copySelection(text) {
        const selection = window.getSelection(), ranges = [];
        if (selection) for (let i = 0; i < selection.rangeCount; i++) ranges.push(selection.getRangeAt(i).cloneRange());
        const active = document.activeElement, x = window.scrollX, y = window.scrollY;
        const field = document.createElement('textarea'); field.value = text; field.className = 'copy-buffer';
        field.readOnly = true; document.body.appendChild(field); field.select();
        let copied = false;
        try {copied = document.execCommand('copy');} catch (_) { /* Use the clipboard fallback below. */ }
        field.remove();
        if (active && typeof active.focus === 'function') active.focus({preventScroll: true});
        if (selection) {selection.removeAllRanges(); ranges.forEach(range => selection.addRange(range));}
        window.scrollTo(x, y); return copied;
    }
    async function copyCode(text) {
        if (window.AIJS_DOCS_NATIVE === true) {
            const reply = window.prompt('aijs-docs:copy', text);
            if (reply === 'copied') return true;
            if (reply === 'too_large') {tell('这段代码较长，请长按分段复制'); return false;}
        }
        if (copySelection(text)) return true;
        try {if (navigator.clipboard) {await navigator.clipboard.writeText(text); return true;}} catch (_) { /* Keep the code selectable. */ }
        tell('复制未成功，请长按代码选择复制'); return false;
    }
    function addCodeTools(body) {
        body.querySelectorAll('pre').forEach(pre => {
            if (pre.closest('.code-block')) return;
            const text = (pre.querySelector('code') || pre).textContent;
            if (!text.trim()) return;
            const block = document.createElement('div'); block.className = 'code-block';
            const tools = document.createElement('div'); tools.className = 'code-tools';
            const label = document.createElement('span'); label.textContent = '示例代码';
            const originalCode = pre.querySelector('code');
            const declared = originalCode && ((originalCode.className.match(/(?:language|lang)-([\w-]+)/) || [])[1]);
            const rendered = window.AIJS_DOCS_CODE && window.AIJS_DOCS_CODE.render(text, declared);
            const code = document.createElement('code');
            if (rendered) {
                code.innerHTML = rendered.html;
                // Text fidelity always takes priority over colored decoration.
                if (code.textContent !== text) code.textContent = text;
                label.textContent = rendered.label + ' · ' + text.split('\n').length + ' 行';
                code.className = 'language-' + rendered.language;
            } else code.textContent = text;
            pre.replaceChildren(code);
            const actions = document.createElement('div'); actions.className = 'code-actions';
            const wrap = document.createElement('button'); wrap.type = 'button'; wrap.className = 'wrap-code';
            wrap.textContent = '换行'; wrap.setAttribute('aria-pressed', String(wrapCodes)); wrap.setAttribute('aria-label', '切换代码自动换行');
            pre.classList.toggle('no-wrap', !wrapCodes);
            wrap.addEventListener('click', () => {
                wrapCodes = !wrapCodes;
                results.querySelectorAll('.wrap-code').forEach(b => b.setAttribute('aria-pressed', String(wrapCodes)));
                results.querySelectorAll('.code-block pre').forEach(p => p.classList.toggle('no-wrap', !wrapCodes));
                try {window.history.replaceState(Object.assign({}, window.history.state, {wrapCodes}), '');} catch (_) { /* Optional viewer state. */ }
            });
            const button = document.createElement('button'); button.type = 'button';
            button.className = 'copy-code'; button.textContent = '复制代码';
            button.addEventListener('click', async () => {
                button.disabled = true;
                try {
                    if (await copyCode(text)) {
                        button.textContent = '已复制 ✓'; button.classList.add('copied');
                        setTimeout(() => {button.textContent = '复制代码'; button.classList.remove('copied');}, 1800);
                    }
                } finally {button.disabled = false;}
            });
            actions.append(wrap, button); tools.append(label, actions); pre.replaceWith(block); block.append(tools, pre);
        });
    }
    function setFilters(open) {
        filters.hidden = !open; filterToggle.setAttribute('aria-expanded', String(open));
    }
    filterToggle.addEventListener('click', () => setFilters(filters.hidden));
    document.getElementById('back').addEventListener('click', () => {
        if (!filters.hidden) {setFilters(false); return;}
        if (browsing) {browse(); return;}
        if (window.AIJS_DOCS_NATIVE === true) location.href = 'aijs-docs://back';
        else if (history.length > 1) history.back();
    });
    document.getElementById('collapse-all').addEventListener('click', () => {
        results.querySelectorAll('details[open]').forEach(detail => {detail.open = false;});
    });
    if (!data || !Array.isArray(data.records)) {
        status.textContent = '本地文档未完整加载，请返回后重试。'; return;
    }
    const labels = {rhino: 'Rhino', quickjs: 'QuickJS', nodejs: 'Node.js'};
    let saved = {};
    try {saved = window.history.state || {};} catch (_) { /* Older viewers keep the default filters. */ }
    let wrapCodes = saved.wrapCodes !== false;
    let engine = ['all', 'rhino', 'quickjs', 'nodejs'].includes(saved.engine) ? saved.engine : 'all';
    let pageSize = 20, visible = Math.max(20, Math.min(1000, Number(saved.visible) || 20)), timer;
    search.value = typeof saved.query === 'string' ? saved.query : '';
    Array.from(new Set(data.records.map(r => r.category))).forEach(name => {
        const option = document.createElement('option'); option.value = name; option.textContent = name; category.appendChild(option);
    });
    if (Array.from(category.options).some(o => o.value === saved.category)) category.value = saved.category;
    buttons.forEach(b => b.setAttribute('aria-pressed', String(b.dataset.engine === engine)));
    // Reuse formatted bodies across searches/pagination. Bound retained DOM so
    // browsing the whole reference does not retain every highlighted example.
    const contentCache = new Map();
    const library = document.getElementById('library'), resultBar = document.querySelector('.result-bar');
    const collapse = document.getElementById('collapse-all');
    const lessons = document.getElementById('lessons'), modules = document.getElementById('modules');
    let shelfFilter = Boolean(saved.shelfFilter);
    let browsing = Boolean(saved.browsing || search.value || category.value);
    const topics = [
        ['运行第一段脚本', '第一段脚本', '运行与日志', 'M7 4L20 12 7 20Z'],
        ['制作点击计数器', '画个界面', '按钮与回调', 'M3 4h18v16H3z M3 9h18 M9 9v11'],
        ['定位并读取文件', '读写文件', '路径与编码', 'M3 5h7l2 3h9v12H3Z M8 14h8'],
        ['查找一个按钮', '查找控件', '无障碍选择器', 'M10 3a7 7 0 1 0 .01 0M15 15l6 6'],
        ['截取一帧并区域找色', '截图找色', '区域与坐标', 'M3 9V3h6 M15 3h6v6 M21 15v6h-6 M9 21H3v-6 M12 9a3 3 0 1 0 .01 0'],
        ['确认虚拟屏目标', '虚拟屏', '确认显示目标', 'M3 4h18v13H3Z M12 17v4 M8 21h8'],
        ['保存选项并恢复默认值', '保存设置', '键值与默认值', 'M4 6h16v12H4z M8 10h8 M8 14h4'],
        ['定时执行并退出', '定时执行', '退出与清理', 'M12 3a9 9 0 1 0 .01 0 M12 7v5l3 2']
    ];
    function browse(query = '', filter = '', all = false) {
        shelfFilter = Boolean(filter && !all);
        clearTimeout(timer);
        search.value = query; category.value = filter; visible = pageSize;
        browsing = Boolean(query || filter || all);
        setFilters(false); render(true);
    }
    function shelfButton(container, title, hint, action, icon) {
        const button = document.createElement('button'), text = document.createElement('span');
        const label = document.createElement('strong'), note = document.createElement('small');
        if (icon) {
            const pict = document.createElement('i');
            // The path is one of the static lesson icons above.
            pict.innerHTML = '<svg width="20" height="20" viewBox="0 0 24 24" aria-hidden="true"><path d="' + icon + '" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/></svg>';
            button.appendChild(pict);
        }
        label.textContent = title; note.textContent = hint;
        text.append(label, note); button.appendChild(text); button.type = 'button';
        button.addEventListener('click', action); container.appendChild(button);
    }
    const illustrated = document.querySelectorAll('.illustrations button');
    illustrated.forEach(btn => btn.addEventListener('click', () => browse(topics[Number(btn.dataset.topic)][0], '动手实践')));
    const exactQuery = () => search.value.trim().replace(/\(\)$/, '');
    topics.forEach(([query, title, hint, icon]) => shelfButton(lessons, title, hint, () => browse(query, '动手实践'), icon));
    document.getElementById('examples').addEventListener('click', () => browse('', '动手实践'));
    document.getElementById('show-all').addEventListener('click', () => browse('', '', true));
    document.getElementById('home').addEventListener('click', () => browse());
    const applies = row => engine === 'all' || row.engines.includes(engine);
    const list = [
        ['全局入口', 'global'], ['文件与路径', 'files'], ['应用管理', 'app'], ['设备信息', 'device'],
        ['图像处理', 'images'], ['颜色转换', 'colors'], ['界面与布局', 'ui'], ['控制台', 'console'],
        ['本地存储', 'storages'], ['浮窗', 'floaty'], ['脚本管理', 'engines'], ['对话框', 'dialogs'],
        ['图像算法', 'opencv'], ['文字识别', 'ocr'], ['无障碍', 'auto'], ['网络请求', 'http']
    ];
    const nodeModules = {floaty:'floating_window', auto:'accessibility', http:'axios', images:'image'};
    function renderLibrary() {
        modules.replaceChildren();
        document.getElementById('inventory').textContent = engine === 'all' ? '按用途查找' : data.memberCounts[engine] + ' 个入口';
        for (const [title, key] of list) {
            const module = engine === 'nodejs' ? nodeModules[key] || key : key;
            if (!data.records.some(row => row.module === module && applies(row))) continue;
            shelfButton(modules, title, module, () => browse(module === 'global' ? '全局入口' : module, '模块速查'));
        }
        shelfButton(modules, '更多模块', '全部速查表', () => browse('', '模块速查'));
        shelfButton(modules, '进阶案例', '控件与回调', () => browse('', '控件与回调'));
    }
    function score(row, query) {
        const title = row.title.toLowerCase();
        if (title === query || title.startsWith(query + '(') || title.startsWith(query + '：')) return 120;
        if (!row.module && title.includes(query)) return row.category === 'API 详解与实践' ? 115 : 105;
        if (row.module && (row.module.toLowerCase() === query || row.members.some(m => m.toLowerCase() === query)
            || row.aliases.some(m => m.toLowerCase() === query))) return 100;
        if (title.includes(query)) return row.module ? 74 : 90;
        if (row.category === '动手实践') return 60;
        return row.module ? 10 : 20;
    }
    const evidence = {
        namespace:'K40 · 模块及成员调用', isolated:'本地隔离测试 · 模拟系统服务',
        checked:'K40 · 样例通过', negative:'K40 · 仅验证边界情况，未确认正常效果', loaded:'K40 已加载模块',
        read:'K40 仅读取属性或常量', found:'K40 仅确认函数入口', unavailable:'K40 当前环境不可用',
        context:'K40 当前上下文未取到值', untested:'未实测'
    };
    function showMember(body, row, line, manual) {
        const old = body.querySelector('.member-detail');
        if (old) old.remove();
        const previous = body.querySelector('.member-toggle[aria-expanded="true"]');
        if (previous) previous.setAttribute('aria-expanded', 'false');
        if (!line) return;
        const button = line.querySelector('.member-toggle');
        if (!button || (manual && previous === button)) return;
        button.setAttribute('aria-expanded', 'true');
        const name = line.dataset.member;
        const [params, returns, example, state] = row.contracts[name];
        const panel = document.createElement('section');
        panel.className = 'member-detail';
        function field(tag, text) {
            const el = document.createElement(tag);
            el.textContent = text; panel.appendChild(el); return el;
        }
        field('strong', name);
        field('small', evidence[state] || evidence.untested);
        for (const [title, value] of [['参数', params], ['返回值', returns]]) {
            const p = field('p', ''), label = document.createElement('b');
            label.textContent = title; p.append(label, value);
        }
        if (row.module === 'dialogs' && row.engines.length === 1) {
            const engine = row.engines[0];
            const id = engine + '-' + name.split('.').pop();
            const photo = Array.from(document.getElementById('dialog-shots').content.children)
                .find(item => item.dataset.dialog === id);
            if (photo) {
                const figure = field('details', ''), caption = document.createElement('summary');
                figure.className = 'device-shot';
                caption.textContent = '查看 K40 实拍 · ' + (engine === 'rhino' ? 'Rhino' : 'QuickJS');
                figure.append(caption, photo.cloneNode());
            }
        }
        const diagram = /find.*color|detect.*color/i.test(name) ? 1 :
            /captureScreen|captureIndependent|openFrameStream|getDisplayInfo/i.test(name) ? 2 :
            /^(?:ui\.layout|ui\.setMainActivity|ui\.inflate)$/.test(name) ? 0 : -1;
        if (diagram !== -1) {
            const figure = field('details', ''), caption = document.createElement('summary');
            caption.textContent = '查看图解 · ' + illustrated[diagram].textContent;
            figure.append(caption, illustrated[diagram].querySelector('img').cloneNode());
        }
        const code = document.createElement('code');
        code.className = 'language-js'; code.textContent = example;
        field('pre', '').appendChild(code);
        addCodeTools(panel);
        body.prepend(panel);
        if (manual) panel.scrollIntoView({block:'start'});
    }
    function emphasize(body, row, query) {
        if (!row.module) return;
        const lines = Array.from(body.querySelectorAll('tr')).slice(1);
        const exact = [], near = [];
        lines.forEach((line,i) => {
            line.classList.remove('hit');
            if (!line.dataset.member) {
                line.dataset.member = row.members[i] || '';
                line.dataset.order = String(i);
                if (row.contracts && Array.isArray(row.contracts[line.dataset.member])) {
                    const cell = line.cells[0];
                    const button = document.createElement('button');
                    button.type = 'button'; button.className = 'member-toggle';
                    button.setAttribute('aria-expanded', 'false');
                    button.setAttribute('aria-label', '查看参数、返回值和示例 ' + line.dataset.member);
                    while (cell.firstChild) button.appendChild(cell.firstChild);
                    cell.appendChild(button);
                    button.addEventListener('click', () => showMember(body, row, line, true));
                }
            }
            const key = line.dataset.member.toLowerCase();
            if (query && (key === query || key.replace('.prototype.', '.') === query || key === query.replace(/^\$/, ''))) exact.push(line);
            else if (key.endsWith('.' + query)) near.push(line);
        });
        // Move exact hits above the long table without changing the order of other rows.
        const requested = exactQuery().replace(/^\$/, '');
        const sameCase = line => line.dataset.member === exactQuery() || line.dataset.member.replace('.prototype.', '.') === requested;
        exact.sort((a, b) => Number(sameCase(b)) - Number(sameCase(a)));
        showMember(body, row, exact.length === 1 || (exact[0] && sameCase(exact[0])) ? exact[0] : null, false);
        const hits = exact.length ? exact : near;
        if (lines.length) {
            const parent = lines[0].parentNode;
            lines.sort((a, b) => Number(a.dataset.order) - Number(b.dataset.order));
            lines.forEach(line => parent.appendChild(line));
            hits.reverse().forEach(line => {line.classList.add('hit'); parent.insertBefore(line, parent.children[1]);});
        }
    }
    function render(resetScroll = false) {
        const firstRender = results.childElementCount === 0;
        const expanded = new Set(Array.from(results.querySelectorAll('details[open]'), d => d.dataset.id));
        const query = exactQuery().toLowerCase();
        library.hidden = browsing; resultBar.hidden = !browsing;
        Array.from(category.options).forEach(o => {
            if (o.value) o.disabled = !data.records.some(row => row.category === o.value && applies(row));
        });
        if (!browsing) renderLibrary();
        const words = query.split(/\s+/).filter(Boolean);
        const exactModule = category.value === '模块速查' && data.records.some(row =>
            applies(row) && row.module && row.module.toLowerCase() === query);
        const matches = browsing ? data.records.filter(row => applies(row)
            && (!category.value || row.category === category.value)
            && (exactModule ? row.module && row.module.toLowerCase() === query : words.every(w => row.search.includes(w)))) : [];
        // A method-name hit precedes incidental mentions in a larger chapter.
        if (query) {
            const name = exactQuery(), rank = row => row.contracts && Object.hasOwnProperty.call(row.contracts, name) ? 200 : score(row, query);
            matches.sort((a, b) => rank(b) - rank(a));
        }
        results.replaceChildren();
        matches.slice(0, visible).forEach((row, index) => {
            const article = document.createElement('article'), detail = document.createElement('details');
            detail.dataset.id = row.id;
            const summary = document.createElement('summary'), title = document.createElement('span');
            const hit = row.members && query && (row.members.includes(exactQuery()) ? exactQuery() : row.members.concat(row.aliases).find(n => n.toLowerCase() === query));
            title.className = 'title';
            title.textContent = hit || row.title.replace(/`([^`]+)`/g, '$1');
            summary.appendChild(title);
            const badge = document.createElement('span'); badge.className = 'badge';
            badge.textContent = row.kind === 'legacy' ? 'Rhino · 传统 API 参考' : row.category + ' · ' + row.engines.map(x => labels[x]).join(' / ');
            if (row.examples && row.examples.length) badge.textContent += ' · ' + row.examples.length + ' 个示例';
            summary.appendChild(badge);
            const preview = document.createElement('span'); preview.className = 'preview';
            const sample = row.members && query ? row.members.concat(row.aliases).filter(n => n.toLowerCase().includes(query)) : [];
            preview.textContent = row.members ? (sample.length ? sample : row.members).slice(0, 4).join(' · ')
                + '  /  ' + row.members.length + ' 项' : row.text.slice(0, 90) + (row.text.length > 90 ? '…' : '');
            summary.appendChild(preview); detail.appendChild(summary);
            let loaded = false;
            function load() {
                if (loaded) return; loaded = true;
                const cached = contentCache.get(row.id);
                if (cached) {
                    contentCache.delete(row.id); contentCache.set(row.id, cached);
                    cached.querySelectorAll('pre').forEach(pre => pre.classList.toggle('no-wrap', !wrapCodes));
                    cached.querySelectorAll('.wrap-code').forEach(button => button.setAttribute('aria-pressed', String(wrapCodes)));
                    emphasize(cached, row, query);
                    detail.appendChild(cached); return;
                }
                const body = document.createElement('div'); body.className = 'content';
                // The build step sanitizes legacy HTML and escapes Markdown. There is no user HTML input.
                body.innerHTML = row.html;
                if (row.module) {body.classList.add('api-directory'); emphasize(body, row, query);}
                const headings = Array.from(body.querySelectorAll('h2,h3,h4'));
                if (headings.length > 1) {
                    const outline = document.createElement('div'); outline.className = 'section-links'; outline.setAttribute('aria-label', '本条目录');
                    headings.forEach((heading, i) => {
                        heading.id = row.id + '-section-' + i;
                        const button = document.createElement('button'); button.type = 'button'; button.textContent = heading.textContent;
                        button.addEventListener('click', () => heading.scrollIntoView({block: 'start', behavior: 'smooth'})); outline.appendChild(button);
                    });
                    body.prepend(outline);
                }
                addCodeTools(body);
                if (row.link) {const link = document.createElement('a'); link.className = 'chapter'; link.href = row.link; link.textContent = '查看完整章节'; body.appendChild(link);}
                detail.appendChild(body);
                contentCache.set(row.id, body);
                if (contentCache.size > 32) contentCache.delete(contentCache.keys().next().value);
            }
            detail.addEventListener('toggle', () => {if (detail.open) load();});
            if ((query && index === 0 && (resetScroll || firstRender)) || (!resetScroll && expanded.has(row.id))) {
                load(); detail.open = true;
            }
            article.appendChild(detail); results.appendChild(article);
        });
        empty.hidden = !browsing || matches.length !== 0;
        collapse.hidden = matches.length === 0; more.hidden = matches.length <= visible;
        status.textContent = (labels[engine] || '全部') + ' · ' + matches.length + ' 条'
            + (matches.length > visible ? '，已显示 ' + visible + ' 条' : '');
        filterToggle.classList.toggle('active', Boolean(category.value));
        try {window.history.replaceState({engine, query: search.value, category: category.value, visible, wrapCodes, browsing, shelfFilter}, '');}
        catch (_) { /* Searching still works when a viewer disallows history state. */ }
        if (resetScroll) window.scrollTo(0, 0);
    }
    search.addEventListener('input', () => {
        if (shelfFilter) {category.value = ''; shelfFilter = false;}
        clearTimeout(timer); visible = pageSize;
        timer = setTimeout(() => {browsing = Boolean(search.value.trim() || category.value); render(true);}, 100);
    });
    category.addEventListener('change', () => browse(search.value, category.value, true));
    buttons.forEach(button => button.addEventListener('click', () => {
        const target = button.dataset.engine;
        if (category.value === '模块速查' && engine !== target) {
            for (const [key, value] of Object.entries(nodeModules)) {
                if (target === 'nodejs' && search.value === key) search.value = value;
                else if (target !== 'nodejs' && engine === 'nodejs' && search.value === value) search.value = key;
            }
        }
        engine = target; visible = pageSize; setFilters(false);
        if (category.value && !data.records.some(r => r.category === category.value && (engine === 'all' || r.engines.includes(engine)))) category.value = '';
        buttons.forEach(b => b.setAttribute('aria-pressed', String(b === button))); render(true);
    }));
    more.addEventListener('click', () => {visible += pageSize; render();});
    function measureHeader() {document.documentElement.style.setProperty('--doc-header-height', document.querySelector('header').offsetHeight + 'px');}
    if (window.ResizeObserver) new ResizeObserver(measureHeader).observe(document.querySelector('header'));
    measureHeader();
    render();
})();
