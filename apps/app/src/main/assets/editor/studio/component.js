// Each mount owns precisely one child. Never search the Activity by the design ID.
var quick = studioPage.engine === "quickjs", node = studioPage.engine === "node";
var toolkit = node ? require("ui") : ui;
var own = Object.prototype.hasOwnProperty;
function has(map, key) { return own.call(map, key); }
function hex(value) {
    if (typeof value === "number" && isFinite(value) && Math.floor(value) === value)
        return "#" + ("000000" + (value & 0xffffff).toString(16)).slice(-6);
    if (typeof value === "string" && /^#[0-9a-f]{6}$/i.test(value)) return value;
    throw new TypeError("theme 仅支持 #RRGGBB 或 Android 颜色整数");
}
function layout(prefix, scale, theme) {
    function resolve(entry) {
        var key = entry.key;
        return has(theme, key) ? hex(theme[key])
            : key.charAt(0) === "$" && has(theme, key.slice(1)) ? hex(theme[key.slice(1)])
            : entry.value;
    }
    function brightness(color) {
        var rgb = parseInt(color.slice(1), 16);
        return (rgb >> 16) * 299 + ((rgb >> 8) & 255) * 587 + (rgb & 255) * 114;
    }
    // XML comes from the allowlisted serializer. Only validated colors and
    // dimensions can be substituted. User text is assigned after inflation.
    return studioPage.xml.replace(/id="studio_/g, 'id="' + prefix)
        .replace(/~([xcbt])(\d+)~/g, function (_, kind, num) {
            if (kind === "x") return String(Math.round(Number(num) * scale));
            var entry = studioPage.colors[Number(num)], light;
            if (entry.stops) {
                var stops = entry.stops.map(resolve);
                if (kind === "c") return "linear-gradient(" + entry.angle + "deg," + stops.join(",") + ")";
                light = 0;
                stops.forEach(function (color) { light += brightness(color); });
                light /= stops.length;
            } else {
                var color = resolve(entry);
                if (kind === "c") return color;
                light = brightness(color);
            }
            return light >= 145000 ? "#192333" : (kind === "b" ? "#FFFFFF" : "#F7FAFF");
        });
}
function literal(value, key) {
    if (typeof value !== "string" || value.length > 512 || /\x00|[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?:^|[^\uD800-\uDBFF])[\uDC00-\uDFFF]/.test(value))
        throw new TypeError(key + " 需要有效文本，最多 512 个 UTF-16 单元");
    return value;
}
function imageValue(view, src, key) {
    if (!src) return 0;
    if (/^\/(?!\/)/.test(src) && !/\/\.\.(\/|$)/.test(src)) {
        return "file://" + src;
    } else if (/^[A-Za-z_][A-Za-z0-9_]*$/.test(src)) {
        var context = view.getContext(), res = context.getResources();
        var id = res.getIdentifier(src, "drawable", context.getPackageName())
            || res.getIdentifier(src, "mipmap", context.getPackageName());
        if (!id && src === "ic_launcher") id = context.getApplicationInfo().icon;
        return id;
    } else throw new TypeError(key + " 图片仅支持本地资源名或绝对路径");
}
function toggle(type) { return type === "switch" || type === "checkbox"; }
function prepare(view, type, value, key) {
    if (toggle(type)) {
        if (typeof value !== "boolean") throw new TypeError(key + " 需要布尔值");
        return function () { view.setChecked(value); };
    } else if (type === "image") {
        var src = imageValue(view, literal(value, key), key);
        return typeof src === "string" ? function () { view.setSource(src); }
            : function () { view.setImageResource(src); };
    } else if (type === "progress" || type === "slider") {
        if (typeof value !== "number" || !(value >= 0 && value <= 100) || Math.floor(value) !== value)
            throw new TypeError(key + " 需要 0..100 的整数");
        return function () { view.setProgress(value); };
    } else if (type === "card" || type === "group" || type === "divider") {
        throw new TypeError(key + " 不能直接设置此类控件的值");
    }
    var text = literal(typeof value === "number" && isFinite(value) ? String(value) : value, key);
    return function () { view.setText(text); };
}
// Use native tracking boundaries rather than inferring gestures from clicks or timers.
function bindStudioValue(view, id, type, change, commit, muted) {
    var live = true, tracking = false, userValue, revision = 0, unbind;
    var input = type === "input", text = input ? String(view.getText()) : null, saved = text;
    function report(phase, error) {
        console.error("[界面工作室] " + type + " " + id + " " + phase + " " + String(error));
    }
    function emit(fn, phase, value, source) {
        if (!live || !fn || muted()) return;
        var version = revision;
        function dispatch() {
            if (!live || version !== revision || muted()) return;
            try {
                fn({id: id, type: type, value: value, phase: phase, source: source,
                    fromUser: input ? null : true, view: view});
            } catch (error) { report(phase, error); }
        }
        // QuickJS already dispatches immutable snapshots on its engine queue.
        // Native callbacks must return before invoking project code (especially TextWatcher).
        if (quick) dispatch();
        else toolkit.post(dispatch);
    }
    function edit(value) {
        if (!live || muted()) return;
        value = String(value);
        if (value === text) return;
        text = value;
        emit(change, "change", value, "text");
    }
    function finish(source) {
        if (!live || muted() || text === saved) return;
        saved = text;
        emit(commit, "commit", text, source);
    }
    var events = input ? {onText: edit, onCommit: finish} : {
        onStartTrackingTouch: function () {
            tracking = true;
            userValue = undefined;
        },
        onProgressChanged: function (_, value, fromUser, nativeTracking) {
            if (!live || muted() || fromUser !== true) return;
            if (quick && typeof nativeTracking === "boolean") tracking = nativeTracking;
            value = Number(value);
            if (tracking) userValue = value;
            emit(change, "change", value, tracking ? "touch" : "discrete");
            if (!tracking) emit(commit, "commit", value, "discrete");
        },
        onStopTrackingTouch: function () {
            if (!tracking) return;
            var value = userValue;
            tracking = false;
            userValue = undefined;
            if (value !== undefined) emit(commit, "commit", value, "touch");
        }
    };
    if (quick) {
        var method = input ? "bindStudioInput" : "bindStudioSlider";
        if (typeof toolkit[method] !== "function")
            throw new Error("QuickJS 宿主缺少 ui." + method + "，请更新后再订阅 " + id);
        unbind = toolkit[method](view, events);
    } else if (!input) {
        var SliderListener = node ? $autojs.java.findClass("android.widget.SeekBar$OnSeekBarChangeListener")
            : android.widget.SeekBar.OnSeekBarChangeListener;
        view.setOnSeekBarChangeListener(new SliderListener(events));
        unbind = function () { view.setOnSeekBarChangeListener(null); };
    } else {
        var Watcher = node ? $autojs.java.findClass("android.text.TextWatcher") : android.text.TextWatcher;
        var Editor = node ? $autojs.java.findClass("android.widget.TextView$OnEditorActionListener")
            : android.widget.TextView.OnEditorActionListener;
        var Focus = node ? $autojs.java.findClass("android.view.View$OnFocusChangeListener")
            : android.view.View.OnFocusChangeListener;
        var watcher = new Watcher({beforeTextChanged: function () {}, onTextChanged: function () {},
            afterTextChanged: function (editable) { edit(editable); }});
        var editor = new Editor({onEditorAction: function (_, action, key) {
            // IME_ACTION_GO/SEARCH/SEND/NEXT/DONE; allow Android to handle normal input.
            if ((action >= 2 && action <= 6) || (action === 0 && key && key.getAction() === 0
                    && key.getKeyCode() === 66 && (view.getInputType() & 0x20000) === 0)) finish("ime");
            return false;
        }});
        var focus = new Focus({onFocusChange: function (_, focused) { if (!focused) finish("blur"); }});
        unbind = function () {
            view.removeTextChangedListener(watcher);
            view.setOnEditorActionListener(null);
            view.setOnFocusChangeListener(null);
        };
        try {
            view.addTextChangedListener(watcher);
            view.setOnEditorActionListener(editor);
            view.setOnFocusChangeListener(focus);
        } catch (error) { live = false; unbind(); throw error; }
    }
    return {
        write: function (apply) {
            ++revision;
            userValue = undefined;
            if (quick) unbind.mute(true);
            try {
                apply();
                if (input) text = saved = String(view.getText());
            } finally { if (quick) unbind.mute(false); }
        },
        dispose: function () {
            live = false;
            try { unbind(); } catch (error) { report("dispose", error); }
            finally { unbind = view = change = commit = null; }
        }
    };
}
function createSizing() {
    var name = "com.stardust.autojs.core.ui.StudioComponentSizing";
    try {
        var sizingClass = node ? $autojs.java.findClass(name)
            : quick ? Java.type(name) : Packages.com.stardust.autojs.core.ui.StudioComponentSizing;
        return sizingClass.create();
    } catch (missing) {
        // Hosts predating dynamic fit still use the initial scaled XML.
        return null;
    }
}
// QuickJS ui.on retains callbacks until its UI closes. The released callback
// holds only an empty slot, never a disposed tree or its project callbacks.
function listener(slot) {
    return function () { if (slot.fire) slot.fire(); };
}
// The QuickJS host executes the script on a worker. The UI bridge serializes
// callback return values, so transfer native views in a closure, never as JSON.
function onUi(fn) {
    if (!quick) return fn();
    var value;
    toolkit.run(function () { value = fn(); });
    return value;
}
function mount(parent, options) {
    return onUi(function () { return attach(parent, options); });
}
function attach(parent, options) {
    options = options || {};
    var on = options.on || {}, views = Object.create(null), types = Object.create(null);
    var slots = [], disposed = false, writing = false, sizing = null;
    var valueBindings = Object.create(null);
    if (quick && parent && typeof parent.__id === "string")
        parent = parent.getRootView().findViewById(parent.getId());
    if (!parent || typeof parent.addView !== "function") throw new TypeError("mount 需要 Android ViewGroup");
    var ctx = parent.getContext(), metrics = ctx.getResources().getDisplayMetrics();
    var width = Number(parent.getWidth()) - Number(parent.getPaddingLeft()) - Number(parent.getPaddingRight());
    var dp = width > 0 ? width / Number(metrics.density) : Number(options.widthDp) || studioPage.width;
    var scale = dp > 0 && isFinite(dp) ? dp / (studioPage.designWidth || studioPage.width) : 1;
    var prefix = "st" + Math.random().toString(36).slice(2, 12) + "_";
    // Native proportional layout takes a 1:1 snapshot, including unnamed
    // card wrappers and scroll content. Never scale its x coordinates twice.
    var proportional = studioPage.fitMode === "proportional";
    var xml = layout(prefix, proportional ? 1 : scale, options.theme || {});
    var root = toolkit.inflate(xml, parent, false);
    var helper = quick ? Java.type("com.stardust.autojs.core.ui.JsViewHelper") : null;
    function get(id) {
        if (disposed) throw new Error("组件已卸载");
        if (!has(views, id)) throw new Error("页面 " + studioPage.pageId + " 不含控件 " + id);
        return views[id];
    }
    function update(data) {
        if (disposed) throw new Error("组件已卸载");
        if (!data || typeof data !== "object" || Array.isArray(data))
            throw new TypeError("data 需要以控件 ID 为键的对象");
        // Capture and validate the entire batch before performing any setter.
        var changes = Object.keys(data).map(function (id) {
            if (!has(views, id)) throw new Error("data." + id + " 找不到对应控件");
            var apply = prepare(get(id), types[id], data[id], "data." + id);
            return valueBindings[id] ? function () { valueBindings[id].write(apply); } : apply;
        });
        writing = true;
        try { changes.forEach(function (apply) { apply(); }); }
        finally { writing = false; }
    }
    function dispose() {
        if (disposed) return;
        disposed = true;
        Object.keys(valueBindings).forEach(function (id) { valueBindings[id].dispose(); });
        if (sizing) sizing.dispose();
        slots.forEach(function (slot) { slot.fire = null; });
        parent.removeView(root);
    }
    function subscribeValues() {
        var ids = Object.create(null);
        function callbacks(name) {
            var map = options[name];
            if (map === undefined) return Object.create(null);
            if (!map || typeof map !== "object" || Array.isArray(map))
                throw new TypeError(name + " 需要以控件 ID 为键的回调表");
            Object.keys(map).forEach(function (id) {
                get(id);
                if (types[id] !== "slider" && types[id] !== "input")
                    throw new TypeError(name + "." + id + " 仅支持 slider 或 input");
                if (typeof map[id] !== "function") throw new TypeError(name + "." + id + " 需要函数");
                ids[id] = true;
            });
            return map;
        }
        var changes = callbacks("onChange"), commits = callbacks("onCommit");
        Object.keys(ids).forEach(function (id) {
            valueBindings[id] = bindStudioValue(get(id), id, types[id],
                has(changes, id) ? changes[id] : null, has(commits, id) ? commits[id] : null,
                function () { return disposed || writing; });
        });
    }
    function bind(item) {
        var id = item.id, action = item.action, handler = has(on, id) ? on[id] : null;
        if (item.hidden || (!handler && !action)) return;
        var view = get(id), type = types[id];
        function setLabel() {
            if (!disposed) {
                var data = Object.create(null);
                data[action.target] = action.value;
                update(data);
            }
        }
        function fire() {
            if (disposed || writing) return;
            var event = {id: id, type: type, view: view};
            if (toggle(type)) event.checked = !!view.isChecked();
            // One native listener per view. Never replay a child's click on
            // its parent or run the design action after an explicit callback.
            if (handler) { handler(event); return; }
            if (action.type === "setText") {
                if (node) toolkit.runOnUiThread(setLabel).catch(function (error) {
                    if (!disposed) console.error("[界面工作室] " + String(error));
                });
                else onUi(setLabel);
            } else if (typeof options.onAction === "function") {
                event.action = {type: action.type};
                if (action.target) event.action.target = action.target;
                options.onAction(event);
            }
        }
        function listen(key) {
            if (quick) {
                var target = toolkit.findView(prefix + key);
                if (!target) throw new Error("QuickJS 请将容器挂入当前 UI 后再绑定 " + id);
                var slot = {fire: fire};
                slots.push(slot);
                target.on("click", listener(slot));
                return;
            }
            var receiver = key === id ? view : find(key);
            if (node) receiver.setOnClickListener(fire);
            else if (toggle(type) && handler) {
                receiver.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener({
                    onCheckedChanged: fire
                }));
            } else receiver.setOnClickListener(new android.view.View.OnClickListener({onClick: fire}));
        }
        listen(id);
        if (item.tapId) {
            // Keep get(id) and callback.view pointing at the scroll container.
            // Its content receives real taps, with no gesture interception.
            if (typeof view.setFillViewport === "function") view.setFillViewport(true);
            listen(item.tapId);
        }
    }
    function find(id) {
        var name = prefix + id;
        var view = quick ? helper.findViewByStringId(root, name)
            : node ? root.findView(name) : toolkit.findByStringId(root, name);
        if (!view) throw new Error("未找到组件控件 " + id);
        return view;
    }
    studioPage.items.forEach(function (item) {
        var view = find(item.id);
        views[item.id] = view;
        types[item.id] = item.type;
        if (item.type === "input") {
            view.setHint(item.text);
            if (has(item, "value")) view.setText(item.value);
        }
        else if (item.type === "image") prepare(view, "image", item.text, item.id)();
        else if (toggle(item.type) || /^(text|button|materialButton|fab)$/.test(item.type))
            view.setText(item.text);
    });
    if (has(options, "data")) update(options.data);
    parent.addView(root);
    try {
        if (proportional) {
            sizing = createSizing();
            if (!sizing || typeof sizing.watchProportional !== "function")
                throw new Error("等比适配需要新版 AI.js Pro，请更新宿主后重新挂载");
            sizing.watchProportional(root, studioPage.designWidth, dp);
        } else if (studioPage.items.some(function (item) { return item.fit; })) {
            sizing = createSizing();
            if (sizing) studioPage.items.forEach(function (item) {
                var fit = item.fit;
                if (fit) sizing.watch(get(item.id), fit.wrapped, fit.base, fit.x, fit.w);
            });
        }
        Object.keys(on).forEach(function (id) {
            get(id);
            if (typeof on[id] !== "function") throw new TypeError("on." + id + " 需要函数");
        });
        subscribeValues();
        studioPage.items.forEach(bind);
    }
    catch (error) { dispose(); throw error; }
    return {root: root, views: views, get: get,
        update: function (data) { return onUi(function () { update(data); }); },
        dispose: function () { return onUi(dispose); }};
}
module.exports = {pageId: studioPage.pageId, mount: mount};
