// QuickJS compatibility surface. Bind lazily, after the engine's runtime is installed.
// Keep the native bootstrap's frozen objects intact and retain their accessor descriptors.
(function (g) {
    'use strict';
    const modules = g.__aiModernModules || (g.__aiModernModules = Object.create(null));
    let extension;
    function bridge() {
        return extension || (extension = g.Java.type('com.stardust.autojs.engine.QuickJsApiExtensions')
            .forEngine(Number(g.engines.myEngine().id)));
    }
    const runtime = () => bridge().getRuntime();
    const displayShell = typeof __aiDisplayShell !== 'undefined' && __aiDisplayShell === true;
    if (displayShell) {
        g.Shell = function () { throw new Error('VD_SHELL_UNSUPPORTED：虚拟屏不支持交互 Shell，请用 shell(command)'); };
        g.RootAutomator = function () { throw new Error('VD_SHELL_UNSUPPORTED：虚拟屏不支持直接写入触摸设备'); };
    }
    function extend(base, additions) {
        const descriptors = Object.getOwnPropertyDescriptors(base || {});
        Object.assign(descriptors, Object.getOwnPropertyDescriptors(additions));
        // common-color.js and other shared modules inherit native methods from a frozen prototype.
        return Object.freeze(Object.create(base ? Object.getPrototypeOf(base) : Object.prototype, descriptors));
    }
    function delegate(get, names) {
        const methods = {};
        names.split(' ').forEach(name => {
            methods[name] = function (...args) { return get()[name](...args); };
        });
        return methods;
    }
    function options(obj) { return bridge().options(JSON.stringify(obj || {})); }
    function list(value) {
        const result = [];
        for (let i = 0, n = value.size(); i < n; i++) result.push(value.get(i));
        return result;
    }
    function taskApi() {
        const service = runtime().getProperty('work_manager');
        if (!service) throw new Error('当前宿主未提供 work_manager 定时任务服务');
        return service;
    }
    const tasks = delegate(taskApi, 'getIntentTask getTimedTask removeIntentTask removeTimedTask getTaskCount');
    for (const name of ['addDailyTask','addDisposableTask','addWeeklyTask',
            'addBroadcastIntentTask','addActivityIntentTask','addIntentTask','queryIntentTasks','queryTimedTasks']) {
        tasks[name] = function (params) {
            const values = Object.assign({}, params);
            if (values.path) values.path = g.files.path(String(values.path));
            if (values.date instanceof Date) values.date = values.date.getTime();
            const json = new (g.Java.type('org.json.JSONObject'))(JSON.stringify(values));
            const result = taskApi()[name](json);
            return name.startsWith('query') ? list(result) : result;
        };
    }
    tasks.addOneTimeTask = tasks.addDisposableTask;
    tasks.getAllTasks = () => list(taskApi().getAllTasks());
    tasks.getAllIntentTasks = () => list(taskApi().getAllIntentTasks());
    g.work_manager = extend(g.work_manager, tasks);
    g.timers = extend(g.timers, tasks);

    const platform = modules.app;
    if (platform) {
        g.app = extend(g.app, {
            intent: platform.makeIntent, intentToShell: platform.intentToShell, parseUri: platform.parseUri,
            getUriForFile: platform.getUriForFile, sendEmail: platform.sendEmail,
            getPathFromUri: uri => runtime().app.getPathFromUri(String(uri)),
            getApkInfo(path, flags) {
                return g.context.getPackageManager().getPackageArchiveInfo(g.files.path(path), Number(flags || 0));
            },
            getInstalledPackages(flags) {
                return list(g.context.getPackageManager().getInstalledPackages(Number(flags || 0)));
            },
            sendBroadcast(target) {
                if (target && target.root === true) return platform.sendBroadcast(target);
                return g.context.sendBroadcast(target && target.__javaHandle ? target : platform.makeIntent(target));
            },
            startService(target) {
                if (target && target.root === true) return platform.startService(target);
                return g.context.startService(target && target.__javaHandle ? target : platform.makeIntent(target));
            }
        });
    }
    g.debug = extend(g.debug, delegate(() => runtime().debug,
        'gc dumpHprof dumpAndSendHprof getStackTrace setMemoryLeakDetectionEnabled isMemoryLeakDetectionEnabled getMemoryLeakCount'));
    g.power_manager = extend(g.power_manager, delegate(() => runtime().powerManager,
        'isIgnoringBatteryOptimizations requestIgnoreBatteryOptimizations'));
    g.automator = extend(g.automator, delegate(() => runtime().automator,
        'headsetHook switchToInputMethod switchToInputMethodWithId takeScreenshot'));
    g.RootAutomator2 = function RootAutomator2(opts = {}) {
        if (displayShell) throw new Error('VD_SHELL_UNSUPPORTED：虚拟屏不支持直接写入触摸设备');
        if (opts.adb && opts.root) throw new Error('adb 和 root 不能同时启用');
        if (!opts.adb && opts.root === false) throw new Error('必须指定 adb 或 root');
        const target = new (g.Java.type('com.stardust.autojs.core.inputevent.RootAutomator2'))(runtime(),g.context,!!opts.adb);
        for (const name of ['touchDown','touchMove','touchUp']) {
            this[name] = (...args) => {
                if (!Array.isArray(args[0])) return target[name](...args);
                if (opts.adb && args[0].length > 1) throw new Error('adb 不支持多指触摸');
                args[0].forEach((p,i) => {
                    const id = p.id == null ? i : p.id;
                    if (name === 'touchUp') target.touchUp(id);
                    else target[name](p.x,p.y,id);
                });
            };
        }
        for (const name of ['setScreenMetrics','isAdb','tap','press','longPress','swipe','flush','exit','close']) {
            this[name] = (...args) => target[name](...args);
        }
    };
    g.RootAutomator2.liveCount = () => g.Java.type('com.stardust.autojs.core.inputevent.RootAutomator2').liveCount();
    if (!displayShell && typeof g.RootAutomator === 'function') {
        const nativeAutomator = g.RootAutomator;
        g.RootAutomator = function RootAutomator(device, nonBlocking) {
            if (device && typeof device === 'object' && device.adb === true) {
                if (device.inputDevice != null || nonBlocking != null)
                    throw new Error('adb 通道不支持设备路径或 nonBlockingForReady');
                return new g.RootAutomator2(device);
            }
            return nativeAutomator.apply(this, arguments);
        };
        g.RootAutomator.prototype = nativeAutomator.prototype;
    }
    function config(options = {}) {
        const c = new (g.Java.type('com.stardust.autojs.execution.ExecutionConfig'))();
        const paths = [].concat(options.path || g.files.cwd()).map(String);
        c.setPath(paths);
        if (paths.length) c.setWorkingDirectory(paths[0]);
        c.setDelay(options.delay || 0);
        c.setInterval(options.interval || 0);
        c.setLoopTimes(options.loopTimes ?? 1);
        for (const key of Object.keys(options.arguments || {})) c.setArgument(key,options.arguments[key]);
        return c;
    }
    function startFloatingController(path, c, opts) {
        if (typeof path !== 'string' || !path.trim()) {
            throw new TypeError('engines.startFloatingController(path)：path 必须是非空字符串');
        }
        if (c != null && (typeof c !== 'object' || Array.isArray(c))) {
            throw new TypeError('engines 配置必须是对象');
        }
        c = c || {};
        const args = c.arguments;
        if (args != null && (typeof args !== 'object' || Array.isArray(args))) {
            throw new TypeError('engines 配置的 arguments 必须是对象');
        }
        // Resolve against the original directory in Java, before folding '..' in staging.
        const cwd = c.workingDirectory == null ? '' : String(c.workingDirectory);
        const paths = [].concat(c.path).filter(p => p != null && String(p)).map(String);
        const data = {path:paths, arguments:args, delay:c.delay, interval:c.interval, loopTimes:c.loopTimes};
        return bridge().startFloatingController(path, JSON.stringify(data), cwd, !!(opts && opts.runImmediately));
    }
    g.engines = extend(g.engines, {
        execAutoFile: (path,c) => {
            if (c && c.adb === true) {
                if (c.root) throw new Error('root 与 adb 不能同时启用');
                return runtime().engines.execAutoFileAdb(path,config(c));
            }
            return runtime().engines.execAutoFile(path,config(c));
        },
        startFloatingController
    });
    // require('engines') has its own modern API; preserve its engine and event semantics.
    if (modules.engines) {
        modules.engines.startFloatingController = startFloatingController;
        const coverage = g.__aiModernModuleCoverage && g.__aiModernModuleCoverage.engines;
        if (coverage) coverage.exports = Object.keys(modules.engines);
    }
    if (g.auto) {
        g.auto.clearCache = () => runtime().accessibilityBridge.clearCache();
        g.auto.getWindowRoot = window => {
            const root = window && window.root;
            return root ? g.Java.type('com.stardust.automator.UiObject').Companion.createRoot(root) : null;
        };
        // Run user predicates only on the engine thread. The native selector may
        // search on the Android UI thread and receives just the matching window IDs.
        let windowFilter = null, evaluating = false;
        function windows() {
            const service = runtime().accessibilityBridge.getService();
            return service ? list(service.getWindows()) : [];
        }
        function select(predicate) {
            if (evaluating) throw new Error('窗口过滤条件不能递归调用选择器');
            evaluating = true;
            try {
                const accepted = windows().filter(w => predicate(w));
                bridge().selectWindows(JSON.stringify(accepted.map(w => w.getId())));
                return accepted;
            } finally { evaluating = false; }
        }
        const readAuto = g.__aiNativeAutoCall, query = g.__aiNativeAutomatorCall;
        const needsWindows = /^(find|findOnce|findOne|untilFind|exists|waitFor|click|longClick|setText|scrollForward|scrollBackward|performAction)$/;
        function filteredAuto(method, value) {
            if (method === 'rootCurrent') select(windowFilter);
            return readAuto(method, value);
        }
        function filteredQuery(handle, method, args) {
            if (needsWindows.test(method)) select(windowFilter);
            return query(handle, method, args);
        }
        Object.defineProperties(g.auto, {
            windows: {get: windows},
            windowRoots: {get() {
                if (windowFilter) return select(windowFilter).map(g.auto.getWindowRoot).filter(Boolean);
                const root = g.auto.root;
                return root ? [root] : [];
            }}
        });
        g.auto.setWindowFilter = function (predicate) {
            if (evaluating) throw new Error('不能在过滤条件内替换窗口过滤器');
            if (predicate == null) {
                if (!windowFilter) return;
                bridge().selectWindows(null);
                windowFilter = null;
                g.__aiNativeAutoCall = readAuto;
                g.__aiNativeAutomatorCall = query;
                return;
            }
            if (typeof predicate !== 'function') throw new TypeError('窗口过滤器需要函数或 null');
            select(predicate);
            windowFilter = predicate;
            g.__aiNativeAutoCall = filteredAuto;
            g.__aiNativeAutomatorCall = filteredQuery;
        };
        const listeners = new Set();
        let dispatcher = 0;
        const key = name => String(name).toLowerCase().replace(/^type_/,'');
        function deliver(event) {
            const type = Number(event.eventType);
            const translated = key(g.Java.type('android.view.accessibility.AccessibilityEvent').eventTypeToString(type));
            for (const listener of listeners) {
                for (const name of listener.names) {
                    if ([translated, key(event.kind), String(type), 'accessibility_event'].includes(key(name))) {
                        listener.emitter.emit(name,event);
                    }
                }
            }
        }
        g.auto.registerEvents = names => {
            if (!Array.isArray(names) || !names.length || names.some(name => !key(name))) {
                throw new TypeError('需要无障碍事件名数组');
            }
            const emitter = g.events.emitter();
            const listener = {names:new Set(names.map(String)),emitter};
            if (!dispatcher) dispatcher = g.__aiRegisterCallback(deliver);
            if (!listeners.size) bridge().observeAccessibility(dispatcher);
            listeners.add(listener);
            emitter.dispose = emitter.unregister = () => {
                if (!listeners.delete(listener)) return;
                emitter.removeAllListeners();
                if (!listeners.size) bridge().observeAccessibility(0);
            };
            return emitter;
        };
        g.auto.registerEvent = function (name, callback) {
            if (typeof callback !== 'function') throw new TypeError('需要事件回调函数');
            const emitter = g.auto.registerEvents([name]);
            emitter.on(String(name),callback);
            return emitter;
        };
    }
    g.events = extend(g.events, {
        getTouchEventTimeout: () => bridge().getTouchEventTimeout(),
        removeAllTouchListeners: () => g.events.removeAllListeners('touch'),
        setKeyInterceptionEnabled: (...args) => runtime().events.setKeyInterceptionEnabled(...args),
        emitter() { return new modules.events.EventEmitter(); }
    });
    function workerPool(config = {}) {
        const size = Number(typeof config === 'number' ? config : config.maxPoolSize || config.corePoolSize || 1);
        if (!Number.isInteger(size) || size < 1) throw new RangeError('maxPoolSize must be positive');
        const active = new Set(), pending = [];
        let stopped = false, timer;
        function drain() {
            for (const task of active) if (!task.isAlive()) active.delete(task);
            while (pending.length && active.size < size) {
                const [fn,args] = pending.shift();
                active.add(g.threads.start(fn,args));
            }
            if (active.size && !timer) timer = g.setInterval(drain, 40);
            if (!active.size && timer) { g.clearInterval(timer); timer = null; }
        }
        return {
            execute(fn,args) {
                if (stopped) throw new Error('线程池已关闭');
                if (typeof fn !== 'function' && typeof fn !== 'string') throw new TypeError('需要函数或脚本');
                pending.push([fn,args]);
                drain();
            },
            shutdown() { stopped = true; },
            shutdownNow() {
                stopped = true;
                const cancelled = pending.splice(0);
                for (const task of active) task.interrupt();
                drain();
                return cancelled;
            },
            isShutdown: () => stopped,
            isTerminated: () => stopped && !active.size && !pending.length,
            getActiveCount: () => active.size
        };
    }
    g.threads = extend(g.threads, Object.assign(delegate(() => runtime().threads,'lock disposable atomic'), {pool:workerPool}));
    // Log configuration is scoped to this engine. No log4j installation is required.
    const clocks = new Map();
    const originalConsole = g.console;
    const levels = {ALL:0,TRACE:1,VERBOSE:1,DEBUG:2,INFO:3,WARN:4,ERROR:5,OFF:6};
    let logConfig = null;
    const logMethods = {
        setGlobalLogConfig(opts = {}) {
            const level = String(opts.rootLevel || 'ALL').toUpperCase();
            if (!Object.prototype.hasOwnProperty.call(levels,level)) throw new RangeError('未知日志级别: ' + level);
            const file = opts.file ? g.files.path(opts.file) : null;
            if (file) {
                g.files.ensureDir(file);
                g.files.append(file,'');
            }
            logConfig = {file,rootLevel:level,scope:'engine',degraded:true,reason:'仅记录当前引擎 console 调用，不提供全局日志轮转'};
            return Object.assign({},logConfig);
        },
        getGlobalLogConfig() { return logConfig && Object.assign({},logConfig); }
    };
    for (const name of ['verbose','debug','log','print','info','warn','error']) {
        if (typeof originalConsole[name] !== 'function') continue;
        logMethods[name] = function (...args) {
            if (logConfig) {
                const level = name === 'log' || name === 'print' ? 'DEBUG' : name.toUpperCase();
                if (levels[level] < levels[logConfig.rootLevel]) return;
                if (logConfig.file) g.files.append(logConfig.file,
                    new Date().toISOString() + ' ' + level + ' ' + args.map(String).join(' ') + '\n');
            }
            return originalConsole[name](...args);
        };
    }
    g.console = extend(g.console, {
        ...logMethods,
        time(label = 'default') { clocks.set(label, Date.now()); },
        timeEnd(label = 'default') {
            if (!clocks.has(label)) throw new Error('计时器不存在: ' + label);
            const elapsed = Date.now() - clocks.get(label);
            clocks.delete(label);
            g.console.log(label + ': ' + elapsed + 'ms');
            return elapsed;
        },
        trace(...args) { g.console.log(...args, new Error().stack); },
        rawInput(...args) { return g.dialogs.rawInput(...args); },
        input(...args) { return g.dialogs.input(...args); }
    });
    if (g.rawInput && typeof g.rawInput !== 'function') {
        g.rawInput = Object.assign(function (...args) { return g.dialogs.rawInput(...args); }, g.rawInput);
    }
    g.colors = extend(g.colors, {equals: (a,b) => g.colors.parseColor(a) === g.colors.parseColor(b)});
    const keyCodes = {Home:3,Back:4,Up:19,Down:20,Left:21,Right:22,OK:23,VolumeUp:24,
        VolumeDown:25,Power:26,Camera:27,Menu:82};
    const keys = {KeyCode: code => g.rawInput.keyevent(code), Text: text => g.rawInput.text(text)};
    Object.keys(keyCodes).forEach(name => keys[name] = () => g.rawInput.keyevent(keyCodes[name]));
    g.keys = extend(g.keys, keys);
    for (const name of ['back','home','notifications','powerDialog','quickSettings','recents','splitScreen']) {
        if (typeof g[name] === 'function') keys[name] = g[name];
    }
    g.$keys = extend(g.keys, keys);
    if (typeof g.shell === 'function') {
        const original = g.shell;
        let defaults = {};
        function normalize(opts) {
            if (typeof opts === 'boolean') return {root:opts,shizuku:false};
            if (opts === 'root') return {root:true,shizuku:false};
            if (opts === 'adb' || opts === 'shizuku') return {root:false,shizuku:true};
            if (typeof opts === 'string') throw new TypeError('未知 Shell 后端: ' + opts);
            const out = Object.assign({},opts);
            if (out.adb !== undefined) out.shizuku = !!out.adb;
            if (out.shizuku && out.root == null) out.root = false;
            if (out.root && out.shizuku == null) out.shizuku = false;
            return out;
        }
        if (!displayShell && g.rawInput) {
            // Only these numeric commands can use the selected provider automatically.
            // Once sent they must never be retried through su (including on timeout).
            const nativeKey = g.KeyCode, raw = g.rawInput;
            const rawKey = raw.keyevent, rawRoll = raw.roll;
            const codes = new Set([...Object.values(keyCodes),66,67]);
            function useAdb() {
                if (defaults.root || !g.shizuku) return false;
                if (defaults.shizuku) return true;
                if (defaults.shizuku === false || defaults.root === false) return false;
                if (g.shizuku.hasPermission()) return true;
                const state = g.shizuku.getState();
                return state.provider === 'internal-adb' && state.selected && state.backendOnDemand;
            }
            function input(command) {
                const prefix = g.device.sdkInt >= 29 ? 'input -d 0 ' : 'input ';
                return original(prefix + command, {root:false,shizuku:true});
            }
            g.KeyCode = function (value) {
                const code = Number(value);
                if (defaults.shizuku && !codes.has(code)) throw new TypeError('ADB 快捷键不支持此键码');
                if (!codes.has(code) || !useAdb()) return nativeKey(value);
                const result = input('keyevent ' + code);
                if (!result || result.code !== 0) throw new Error(result && result.error || 'ADB 按键发送失败');
                return result;
            };
            g.Menu = () => g.KeyCode(keyCodes.Menu);
            raw.key = raw.keyevent = function (value) {
                const code = Number(value);
                if (defaults.shizuku && !codes.has(code)) return false;
                if (!codes.has(code) || !useAdb()) return rawKey(value);
                const result = input('keyevent ' + code);
                return !!result && result.code === 0;
            };
            raw.roll = function (x,y) {
                const dx = Math.round(Number(x)), dy = Math.round(Number(y));
                if (!Number.isSafeInteger(dx) || !Number.isSafeInteger(dy)) return false;
                if (!useAdb()) return rawRoll(dx,dy);
                const result = input('roll ' + dx + ' ' + dy);
                return !!result && result.code === 0;
            };
        }
        g.shell = Object.assign(function (cmd, opts) {
            const options = Object.assign({}, defaults, normalize(opts));
            if (displayShell && (options.display != null || options.displayId != null || options.shell || options.cwd || options.env)) {
                throw new Error('VD_SHELL_UNSUPPORTED：虚拟屏使用脚本工作目录和目标屏');
            }
            return original(cmd, options);
        }, original, {
            setDefaultOptions(opts) { defaults = normalize(opts); },
            checkAccess(opts) {
                const backend = Object.assign({},defaults,normalize(opts));
                if (backend.shizuku && (!g.shizuku.isAvailable() || !g.shizuku.hasPermission())) return false;
                const result = original('id -u',backend);
                if (!result || result.code !== 0) return false;
                const uid = String(result.result).trim();
                return backend.root ? uid === '0' : backend.shizuku ? uid === '2000' || uid === '0' : /^\d+$/.test(uid);
            }
        });
    }
    if (displayShell) {
        // The native bootstrap checks for su before invoking these shortcuts. No su is needed here.
        function run(command) {
            const result = g.shell(command);
            if (result.code !== 0) throw new Error(result.error);
            return result;
        }
        g.KeyCode = key => run('input keyevent ' + key);
        g.Tap = (x, y) => run('input tap ' + Math.round(x) + ' ' + Math.round(y));
        g.Swipe = (x, y, tx, ty, duration) => run('input swipe ' + [x, y, tx, ty].map(Math.round).join(' ') +
            (duration == null ? '' : ' ' + Math.round(duration)));
        g.Screencap = path => run('screencap -p "' + String(path) + '"');
        g.Text = text => run('input text "' + String(text) + '"');
        modules.shell = g.shell;
        modules.shizuku = g.shizuku;
    }
    const zip = {open: path => runtime().zips.open(path)};
    for (const name of ['zipFile','zipFiles','zipDir','unzip']) {
        zip[name] = (source, dest, opts) => runtime().zips[name](source, dest, options(opts));
    }
    g.zip = extend(g.zip || g.zips, zip);

    function Key(data, opts) {
        if (!(this instanceof Key)) return new Key(data, opts);
        this.data = data;
        this.options = Object.assign({}, opts);
    }
    function KeyPair(pub, priv, opts) {
        this.publicKey = new Key(pub, Object.assign({}, opts, {keyType:'public'}));
        this.privateKey = new Key(priv, Object.assign({}, opts, {keyType:'private'}));
    }
    function nativeKey(key) {
        if (!(key instanceof Key)) return key;
        if (key.data && key.data.__javaHandle) return key.data;
        return options(Object.assign({}, key.options, {data:key.data}));
    }
    const crypto = {
        Key, KeyPair,
        generateKeyPair(algorithm, length) {
            const pair = runtime().crypto.__generateKeyPair(algorithm, length == null ? null : length);
            return new KeyPair(pair.getPublic(), pair.getPrivate());
        },
        digest(data, algorithm, opts) { return runtime().crypto.digest(data, algorithm, options(opts)); }
    };
    for (const name of ['encrypt','decrypt']) {
        crypto[name] = (data,key,algorithm,opts) => runtime().crypto[name](data,nativeKey(key),algorithm,options(opts));
    }
    const originalDigest = g.crypto && g.crypto.digest;
    g.crypto = extend(g.crypto, Object.assign({}, crypto, {
        digest(a,b,opts) {
            if (opts === undefined && originalDigest && /^(MD5|SHA-?\d+)$/i.test(a)) return originalDigest(a,b);
            return crypto.digest(a,b,opts);
        }
    }));

    function withImage(frame, fn) {
        if (frame && frame.__javaHandle && typeof frame.getMat === 'function') return fn(frame);
        const mat = g.images.toMat(frame);
        try {
            const image = bridge().copyImage(mat);
            try { return fn(image); } finally { image.recycle(); }
        } finally { mat.release(); }
    }
    const imageMethods = {
        detectsMultiColors(frame, x, y, first, points, opts = {}) {
            const threshold = opts.similarity == null ? opts.threshold : Math.trunc(255 * (1 - Number(opts.similarity)));
            const matches = (color, dx, dy) => g.images.detectsColor(frame, color, x + dx, y + dy, threshold);
            return matches(first, 0, 0) && points.every(p => matches(p[2], Number(p[0]), Number(p[1])));
        },
        getSimilarity(a,b,opts = {}) {
            return withImage(a, one => withImage(b, two =>
                bridge().getImages().getSimilarity(one,two,opts.type || 'MSSIM')));
        },
        detectAndComputeFeatures(frame, opts = {}) {
            const r = opts.region;
            const region = r ? new (g.Java.type('org.opencv.core.Rect'))(r[0],r[1],r[2],r[3]) : null;
            const scale = opts.scale === undefined ? -1 : Number(opts.scale);
            if (!Number.isFinite(scale)) throw new TypeError('scale must be finite');
            // Keep the source alive for drawMatches until the feature's recycle().
            const mat = g.images.toMat(frame);
            let image;
            try {
                image = bridge().copyImage(mat);
                const features = bridge().getImages().detectAndComputeFeatures(image, scale,
                    opts.grayscale !== false, opts.method || 'SIFT', region);
                return {features,
                    get count() { return features.getCount(); },
                    getCount:()=>features.getCount(), getScale:()=>features.getScale(),
                    getMethod:()=>features.getMethod(), isRecycled:()=>features.isRecycled(),
                    getWidth:()=>features.getWidth(), getHeight:()=>features.getHeight(),
                    recycle() {
                    if (!image) return;
                    try { features.recycle(); } finally { image.recycle(); image = null; }
                }};
            } catch (err) {
                if (image) image.recycle();
                throw err;
            } finally { mat.release(); }
        },
        matchFeatures(scene, obj, opts = {}) {
            const ratio = Number(opts.thredshold ?? opts.threshold ?? 0.7);
            if (!Number.isFinite(ratio)) throw new TypeError('threshold must be finite');
            return bridge().getImages().matchFeatures(scene.features || scene, obj.features || obj,
                opts.matcher || 'FLANNBASED', opts.drawMatches ? g.files.path(opts.drawMatches) : null, ratio);
        }
    };
    g.images = extend(g.images, imageMethods);
    if (modules.images) modules.images = extend(modules.images, imageMethods);
    if (g.ui) {
        g.ui.findById = id => g.ui.findView(String(id));
        g.ui.findByStringId = function (view,id) {
            if (id == null) return g.ui.findById(view);
            if (view && typeof view.__id === 'string') view = view.getRootView().findViewById(view.getId());
            return g.Java.type('com.stardust.autojs.core.ui.JsViewHelper').findViewByStringId(view,String(id));
        };
        // QuickJS layouts are strings. Resolve registered custom leaf tags before native inflation,
        // then dispatch lifecycle hooks on the main thread using the actual mounted controls.
        const widgets = new Map();
        let nextWidget = 0;
        function Widget() { this.__attrs__ = Object.create(null); }
        Widget.prototype.defineAttr = function (name,get,set) {
            const alias = typeof get === 'string' ? get : name;
            if (typeof get === 'function' && typeof set === 'function') {
                this.__attrs__[name] = {get,set};
            } else {
                const apply = typeof get === 'function' ? get : set;
                this.__attrs__[name] = {get:()=>this[alias], set:(view,key,value,setter) => {
                    this[alias] = value;
                    if (apply) apply.call(this,view,key,value,setter);
                }};
            }
        };
        Widget.prototype.hasAttr = function (name) { return !!this.__attrs__[name]; };
        Widget.prototype.getAttr = function (view,name,get) { return this.__attrs__[name].get.call(this,view,name,get); };
        Widget.prototype.setAttr = function (view,name,value,set) { this.__attrs__[name].set.call(this,view,name,value,set); };
        g.ui.Widget = Widget;
        g.ui.registerWidget = function (tag,ctor) {
            if (!/^[a-zA-Z_][\w.-]*$/.test(tag) || typeof ctor !== 'function') throw new TypeError('需要组件名和构造函数');
            widgets.set(String(tag),ctor);
        };
        function attributes(source) {
            const result = new Map();
            const rest = source.replace(/([\w:.-]+)\s*=\s*("[^"]*"|'[^']*')/g, (_,key,quoted) => {
                result.set(key,quoted);
                return '';
            });
            if (rest.trim()) throw new Error('无法解析组件属性: ' + rest);
            return result;
        }
        for (const name of ['layout','inflate']) {
            const original = g.ui[name];
            if (!original) continue;
            g.ui[name] = function (xml,...args) {
                if (!widgets.size || typeof xml !== 'string') return original(xml,...args);
                const hooks = [];
                const source = xml.replace(/<!--[\s\S]*?-->|<([\w.-]+)((?:[^"'>]|"[^"]*"|'[^']*')*?)\s*\/>/g,
                    (raw,tag,attrs) => {
                        if (!widgets.has(tag)) return raw;
                        const widget = new (widgets.get(tag))();
                        const template = String(widget.render()).trim();
                        const root = /^<([\w.-]+)((?:[^"'>]|"[^"]*"|'[^']*')*?)(\/?)>/.exec(template);
                        if (!root) throw new TypeError('组件 render() 需要返回单根 XML');
                        const values = attributes(root[2]), custom = new Map();
                        for (const [key,quoted] of attributes(attrs)) {
                            if (widget.hasAttr && widget.hasAttr(key)) custom.set(key,quoted.slice(1,-1));
                            else values.set(key,quoted);
                        }
                        if (!values.has('id')) values.set('id','"qjs_widget_' + (++nextWidget) + '"');
                        const id = values.get('id').slice(1,-1).replace(/^@\+?id\//,'');
                        hooks.push({widget,id,custom});
                        const text = Array.from(values,([key,value])=>key + '=' + value).join(' ');
                        return '<' + root[1] + ' ' + text + root[3] + '>' + template.slice(root[0].length);
                    });
                const result = original(source,...args);
                if (hooks.length) g.ui.run(function () {
                    for (const {widget,id,custom} of hooks) {
                        const view = name === 'layout' ? g.ui.findView(id) : g.ui.findByStringId(result,id);
                        if (!view) throw new Error('组件创建后找不到控件: ' + id);
                        widget.view = view;
                        if (widget.onViewCreated) widget.onViewCreated(view);
                        for (const [key,value] of custom) {
                            widget.setAttr(view,key,value,(key,val) => {
                                if (!view.attr) throw new Error('未挂载 View 请使用原生 setter');
                                view.attr(key,val);
                            });
                        }
                        if (widget.onFinishInflation) widget.onFinishInflation(view);
                    }
                });
                return result;
            };
        }
        g.ui.setContentView = function (view) {
            if (typeof view === 'string') return g.ui.layout(view);
            const token = bridge().stageUiRoot(view);
            try { return g.ui.layout(token); } finally { bridge().discardUiRoot(token); }
        };
        g.ui.useAndroidResources = function () {
            const resources = bridge().projectResources(), table = Object.create(null);
            for (const type of resources.types()) {
                const entries = table[type] = Object.create(null);
                for (const name of resources.names(type)) entries[name] = resources.idOf(type,name);
            }
            g.ui.R = table;
            return table;
        };
    }
    function buildRequest(url, opts = {}) {
        const type = name => g.Java.type('okhttp3.' + name);
        const req = new (type('Request$Builder'))();
        req.url(/^https?:\/\//i.test(url) ? url : 'http://' + url);
        for (const key of Object.keys(opts.headers || {})) {
            for (const value of [].concat(opts.headers[key])) req.addHeader(key,String(value));
        }
        let body = null;
        if (opts.files) {
            const form = new (type('MultipartBody$Builder'))();
            form.setType(type('MultipartBody').FORM);
            for (const key of Object.keys(opts.files)) {
                const value = opts.files[key];
                if (typeof value === 'string') { form.addFormDataPart(key,value); continue; }
                const tuple = Array.isArray(value);
                const path = g.files.path(tuple ? value[value.length-1] : value.getPath());
                const file = bridge().fileBody(path, tuple && value.length > 2 ? value[1] : null);
                form.addFormDataPart(key, (tuple && value[0]) || path.split('/').pop(), file);
            }
            body = form.build();
        } else if (opts.body != null) {
            const mime = type('MediaType').parse(opts.contentType || 'text/plain; charset=utf-8');
            body = opts.body.__javaHandle ? opts.body : type('RequestBody').create(mime, String(opts.body));
        }
        req.method(String(opts.method || (body ? 'POST' : 'GET')).toUpperCase(),body);
        return req.build();
    }
    g.http = extend(g.http, {
        client: () => bridge().httpClient(), buildRequest,
        postMultipart(url, fields, opts, callback) {
            if (typeof opts === 'function') { callback = opts; opts = {}; }
            let result;
            try {
                const request = buildRequest(url,Object.assign({},opts,{method:'POST', files:fields}));
                const response = bridge().httpClient().newCall(request).execute();
                try {
                    const text = response.body().string();
                    result = {statusCode:response.code(),statusMessage:response.message(),headers:response.headers(),
                        body:{string:()=>text,json:()=>JSON.parse(text)}};
                } finally { response.close(); }
            } catch (err) {
                if (!callback) throw err;
                return callback(null,err);
            }
            return callback ? callback(result,null) : result;
        }
    });
    g.sensors = extend(g.sensors,{on(name, callback, delay) {
        if (typeof callback !== 'function') throw new TypeError('listener must be a function');
        const sensor = g.sensors.register(name,delay);
        if (!sensor) throw new Error('设备不支持传感器: ' + name);
        sensor.on('change',callback);
        return sensor;
    }});
    g.requestScreenCaptureAsync = g.images.requestScreenCaptureAsync;
    g.util = extend(g.util, {
        inspect(value,opts = {}) {
            const seen = new Set();
            const text = JSON.stringify(value, (key,item) => {
                if (typeof item === 'bigint') return String(item) + 'n';
                if (item && typeof item === 'object') {
                    if (item.__javaHandle) return String(item);
                    if (seen.has(item)) return '[Circular]';
                    seen.add(item);
                }
                return item;
            }, opts.compact === false ? 2 : 0);
            return text === undefined ? String(value) : text;
        }
    });
    let runtimeConsole;
    const loaders = {
        loadJar:path=>runtime().loadJar(g.files.path(path)), loadDex:path=>runtime().loadDex(g.files.path(path)),
        get console() { return runtimeConsole || (runtimeConsole = runtime().console); }
    };
    // The native bootstrap assigns its frozen runtime immediately after evaluating these assets.
    if (g.runtime === undefined) Object.defineProperty(g,'runtime',{
        configurable:true, set(value) {
            Object.defineProperty(g,'runtime',{configurable:true, enumerable:true, writable:true, value:extend(value,loaders)});
        }
    });
    else g.runtime = extend(g.runtime,loaders);
    for (const name of ['RootAutomator','selector','continuation','app','auto','automator','colors','console','crypto','debug','engines','events','files',
            'http','images','media','notifications','power_manager','sensors','shell','sqlite','threads',
            'timers','ui','util','web','work_manager','zip']) {
        if (g[name] !== undefined) g['$' + name] = g[name];
    }
    g.$notifications = {build: function (input) {
        const Builder = g.Java.type('android.app.Notification$Builder');
        const api = g.Java.type('android.os.Build$VERSION').SDK_INT;
        var opts = input || {};
        var context = g.context;
        var service = context.getSystemService('notification');
        var channel = String(opts.channelId || 'script_notifications');
        var builder = api >= 26 ? new Builder(context, channel)
            : new Builder(context);
        var id = opts.id == null ? null : notificationId(opts.id);
        function notificationId(value) {
            if (typeof value !== 'number' || (value | 0) !== value) throw new TypeError('通知 ID 需要整数');
            return value;
        }
        var setters = {
            title:'setContentTitle', contentTitle:'setContentTitle', content:'setContentText',
            text:'setContentText', contentText:'setContentText', subText:'setSubText',
            ticker:'setTicker', smallIcon:'setSmallIcon', largeIcon:'setLargeIcon',
            priority:'setPriority', autoCancel:'setAutoCancel', ongoing:'setOngoing',
            onlyAlertOnce:'setOnlyAlertOnce', when:'setWhen', showWhen:'setShowWhen',
            contentIntent:'setContentIntent', deleteIntent:'setDeleteIntent', color:'setColor',
            category:'setCategory', visibility:'setVisibility', number:'setNumber'
        };
        builder.setSmallIcon(context.getApplicationInfo().icon || g.Java.type('android.R$drawable').ic_dialog_info);
        function apply(name, value) {
            if (!Object.prototype.hasOwnProperty.call(setters, name)) throw new Error('不支持的通知属性 ' + name);
            if (name === 'color' && typeof value === 'string') value = g.Java.type('android.graphics.Color').parseColor(value);
            builder[setters[name]](value);
        }
        Object.keys(opts).forEach(function (key) {
            if (key !== 'id' && key !== 'channelId' && key !== 'channelName') apply(key, opts[key]);
        });
        return {
            set: function (name, value) { apply(name, value); return this; },
            build: function () { return builder.build(); },
            notify: function (value) {
                if (value != null) id = notificationId(value);
                if (id == null) id = Number(g.Java.type('android.os.SystemClock').uptimeMillis()) & 0x7fffffff;
                if (api >= 24 && !service.areNotificationsEnabled()) throw new Error('应用通知未开启');
                if (api >= 26) {
                    var existing = service.getNotificationChannel(channel);
                    if (!existing) service.createNotificationChannel(new (g.Java.type('android.app.NotificationChannel'))(
                        channel, String(opts.channelName || '脚本通知'), 3));
                    else if (existing.getImportance() === 0) throw new Error('通知渠道已关闭');
                }
                service.notify(id, builder.build());
                return id;
            },
            cancel: function () { if (id != null) service.cancel(id); }
        };
    }};
    // The bootstrap built-in table captured the original objects before this
    // compatibility layer extended them. Publish the final instances to both
    // global require() and the local require() of CommonJS child modules.
    for (const name of ['automator', 'rawInput', 'util', 'crypto']) {
        if (g[name] != null) modules[name] = g[name];
    }
    if (g.opencv) modules.opencv = modules['@autojs/opencv'] = g.opencv;
})(globalThis);
