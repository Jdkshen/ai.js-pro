// Shared API v1 adapters. ES5 syntax is intentional: this asset also runs in Rhino.
(function (g) {
    'use strict';
    var node = typeof process === 'object' && process.versions && process.versions.node;
    var quick = !node && g.Java && typeof g.Java.type === 'function';
    function type(name) {
        if (node) return g.$autojs.java.findClass(name);
        if (quick) return g.Java.type(name);
        var value = g.Packages;
        name.split('.').forEach(function (part) { value = value[part]; });
        return value;
    }
    function context() { return node ? g.$autojs.androidContext : g.context; }
    function array(value) {
        var result = [];
        if (value == null) return result;
        if (typeof value.length === 'undefined') {
            var reflection = type('java.lang.reflect.Array');
            var length = Number(reflection.getLength(value));
            for (var n = 0; n < length; n++) result.push(reflection.get(value, n));
            return result;
        }
        for (var i = 0; i < Number(value.length); i++) result.push(value[i]);
        return result;
    }
    function missing(target, name, fn) {
        if (typeof target[name] === 'undefined') target[name] = fn;
    }
    function forward(target, name, provider) {
        target[name] = function () {
            var object = provider();
            return object[name].apply(object, arguments);
        };
    }
    if (quick) {
        // Resolve lazily so non-settings scripts don't need a Java bridge call.
        var settingsHost;
        function scriptSettings() {
            if (!settingsHost) settingsHost = type('com.stardust.autojs.core.pref.ScriptSettings').getHost();
            return settingsHost;
        }
        g.settings = g.$settings = {
            isEnabled: function (key) {
                if (typeof key !== 'string') throw new TypeError('settings key must be a string');
                return scriptSettings().isEnabled(key);
            },
            setEnabled: function (key, value) {
                if (typeof key !== 'string') throw new TypeError('settings key must be a string');
                if (typeof value !== 'boolean') throw new TypeError('settings value must be boolean');
                scriptSettings().setEnabled(key, value);
            }
        };
    }
    var backingFiles;
    function nativeFiles() {
        if (!backingFiles) {
            if (!node && !quick) backingFiles = g.runtime.files;
            else {
                var Files = type('com.stardust.autojs.runtime.api.Files');
                backingFiles = new Files(context(), String(node ? (g.__ajsProjectDir || process.cwd()) : g.files.cwd()));
            }
        }
        return backingFiles;
    }
    var files = node ? require('files') : Object.create(g.files);
    var fileMethods = ['append', 'appendBytes', 'copy', 'create', 'createIfNotExists',
        'createWithDirs', 'cwd', 'dirname', 'ensureDir', 'exists', 'getExtension',
        'getHumanReadableSize', 'getName', 'getNameWithoutExtension', 'getSdcardPath',
        'getSimplifiedPath', 'isDir', 'isEmptyDir', 'isFile', 'move', 'open', 'path',
        'read', 'readAssets', 'readBytes', 'remove', 'removeDir', 'rename',
        'renameWithoutExtension', 'write', 'writeBytes'];
    fileMethods.forEach(function (name) {
        if (node || typeof files[name] === 'undefined') forward(files, name, nativeFiles);
    });
    if (quick) {
        // Native QuickJS text/open helpers historically ignored the encoding argument.
        // Copy frozen properties as configurable own properties before overriding them.
        var quickFiles = {};
        Object.keys(g.files).forEach(function (name) { quickFiles[name] = g.files[name]; });
        Object.keys(files).forEach(function (name) { quickFiles[name] = files[name]; });
        files = quickFiles;
        var quickStat = files.stat;
        files.stat = function (path) {
            var value = quickStat(path);
            value.readable = value.isReadable();
            value.writable = value.isWritable();
            value.executable = value.isExecutable();
            value.hidden = value.isHidden();
            return value;
        };
        ['read', 'write', 'append', 'open'].forEach(function (name) { forward(files, name, nativeFiles); });
        ['writeBytes', 'appendBytes'].forEach(function (name) {
            files[name] = function (path, bytes) {
                var values = array(bytes).map(function (value) { value = Number(value) & 255; return value > 127 ? value - 256 : value; });
                nativeFiles()[name](String(path), g.Java.array('byte', values));
            };
        });
    }
    if (node) {
        // Java varargs/filter callbacks need a JS adapter, rather than a fake Func1 proxy.
        files.join = function (base) {
            var path = require('node:path');
            return path.join.apply(path, array(arguments));
        };
        files.listDir = function (path, filter) {
            var result = array(nativeFiles().listDir(String(path)));
            if (filter !== undefined && typeof filter !== 'function') throw new TypeError('filter must be a function');
            return filter ? result.filter(filter) : result;
        };
        files.stat = function (path) {
            var value = nativeFiles().stat(String(path));
            var snapshot = {path: value.getPath(), size: Number(value.getSize()), lastModified: Number(value.getLastModified()),
                readable: value.isReadable(), writable: value.isWritable(), executable: value.isExecutable(), hidden: value.isHidden(),
                exists: files.exists(path), isFile: files.isFile(path), isDirectory: files.isDir(path)};
            Object.defineProperties(snapshot, {
                isReadable: {value: function () { return snapshot.readable; }},
                isWritable: {value: function () { return snapshot.writable; }},
                isExecutable: {value: function () { return snapshot.executable; }},
                isHidden: {value: function () { return snapshot.hidden; }}
            });
            return snapshot;
        };
        files.observe = function (path) {
            var absolute = files.path(String(path));
            function host(action, token) {
                return g.__ajsHostValue({kind: 'files', action: action, args: {path: absolute, token: token}});
            }
            var token = host('observe');
            var emitter = new (require('node:events').EventEmitter)();
            var watching = true;
            var hold = setInterval(function () {}, 1000);
            var eventName = 'file_observer:' + token;
            function receive(event) {
                if (!watching) return;
                emitter.emit(event.event, event.path);
                emitter.emit('any', event.event, event.path);
            }
            g.__autojsOn(eventName, receive);
            emitter.startWatching = function () {
                if (watching) return;
                host('startWatching', token);
                watching = true;
                g.__autojsOn(eventName, receive);
                hold = setInterval(function () {}, 1000);
            };
            emitter.stopWatching = function () {
                if (!watching) return;
                host('stopWatching', token);
                watching = false;
                clearInterval(hold);
                g.__autojsOff(eventName, receive);
            };
            emitter.isWatching = function () { return watching; };
            emitter.getPath = function () { return absolute; };
            return emitter;
        };
    }
    if (node || quick) {
        files.open = function () {
            var stream = nativeFiles().open.apply(nativeFiles(), arguments);
            if (stream == null) return null;
            var file = {}, closed = false;
            ['read', 'readline', 'write', 'writeline', 'writelines', 'flush', 'getPath'].forEach(function (name) {
                if (typeof stream[name] === 'function') file[name] = function () { return stream[name].apply(stream, arguments); };
            });
            if (typeof stream.readlines === 'function') file.readlines = function () { return array(stream.readlines()).map(String); };
            file.close = function () { stream.close(); closed = true; };
            file.isClosed = function () { return closed; };
            file.path = String(stream.getPath());
            return file;
        };
    }
    missing(files, 'list', function (path, filter) { return files.listDir(path, filter); });
    if (typeof files.sdcardPath === 'undefined') Object.defineProperty(files, 'sdcardPath', {
        enumerable: true, configurable: true, get: function () { return files.getSdcardPath(); }
    });
    missing(files, 'mkdir', function (path) { return Boolean(new (type('java.io.File'))(files.path(path)).mkdirs()) || files.isDir(path); });
    missing(files, 'readText', function (path, encoding) { return encoding === undefined ? files.read(path) : files.read(path, encoding); });
    missing(files, 'writeText', function (path, text, encoding) {
        files.ensureDir(path);
        if (encoding === undefined) files.write(path, String(text)); else files.write(path, String(text), encoding);
        return true;
    });
    // Named storage has the same JSON contract and persistent namespace in all engines.
    // Node's older flat string API is kept on require('storages')/$autojs.storages.
    var spannedClass;
    function isStyledText(item) {
        // Rhino converts Spanned in __json2__ before invoking the replacer.
        // Java proxies in QuickJS and Node would otherwise persist only handles.
        if (!(quick && typeof item.__javaHandle === 'number') &&
                !(node && item.__ajsJavaObject__ === true)) return false;
        if (typeof item.getClass !== 'function') return false;
        if (!spannedClass) spannedClass = quick
            ? type('java.lang.Class').forName('android.text.Spanned')
            : type('android.text.Spanned');
        return spannedClass.isInstance(item);
    }

    // Old Rhino builds stored Gson snapshots of Android text. Recognize only
    // the concrete shapes we can restore without guessing. Never rewrite on read.
    function restoreStyledText(key, item) {
        if (!item || !Array.isArray(item.mSpans)) return item;
        var count = item.mSpanCount;
        if (typeof count !== 'number' || count < 0 || count > item.mSpans.length ||
                Math.floor(count) !== count) return item;
        var text = item.mText;
        if (typeof text === 'string' && Array.isArray(item.mSpanData) &&
                item.mSpanData.length >= count * 3 && Object.keys(item).length === 4) return text;
        if (!Array.isArray(text) || !Array.isArray(item.mSpanStarts) ||
                !Array.isArray(item.mSpanEnds) || !Array.isArray(item.mSpanFlags) ||
                item.mSpanStarts.length < count || item.mSpanEnds.length < count ||
                item.mSpanFlags.length < count || Object.keys(item).length !== 8) return item;
        var start = item.mGapStart, gap = item.mGapLength;
        if (typeof start !== 'number' || typeof gap !== 'number' ||
                Math.floor(start) !== start || Math.floor(gap) !== gap ||
                start < 0 || gap < 0 || start + gap > text.length) return item;
        // SpannableStringBuilder stores the live UTF-16 units on either side of a gap.
        for (var i = 0; i < text.length; i++) {
            if (i >= start && i < start + gap) continue;
            if (typeof text[i] !== 'string' || text[i].length !== 1) return item;
        }
        return text.slice(0, start).join('') + text.slice(start + gap).join('');
    }

    function createStorage(name) {
        if (typeof name !== 'string' || !name) throw new TypeError('storage name must be a non-empty string');
        var LocalStorage = type('com.stardust.autojs.core.storage.LocalStorage');
        var storage = new LocalStorage(context(), name);
        return {
            put: function (key, value) {
                if (value === undefined) throw new TypeError('value cannot be undefined');
                var parents = [];
                var json = JSON.stringify(value, function (key, item) {
                    if (item !== null && typeof item === 'object') {
                        if (isStyledText(item)) return String(item);
                        while (parents.length && parents[parents.length - 1] !== this) parents.pop();
                        if (parents.indexOf(item) >= 0) throw new TypeError('cyclic storage value');
                        if (parents.length >= 256) throw new RangeError('storage value is too deeply nested');
                        parents.push(item);
                    }
                    return item;
                });
                if (json === undefined) throw new TypeError('value must be JSON serializable');
                storage.put(String(key), json);
            },
            get: function (key, fallback) {
                var value = storage.getString(String(key), null);
                if (value === null) return fallback;
                var json = String(value);
                return json.indexOf('"mSpanCount"') < 0 ? JSON.parse(json) : JSON.parse(json, restoreStyledText);
            },
            contains: function (key) { return Boolean(storage.contains(String(key))); },
            remove: function (key) { storage.remove(String(key)); },
            clear: function () { storage.clear(); }
        };
    }
    var storages = {create: createStorage, remove: function (name) { createStorage(name).clear(); }};
    if (node) {
        require('storages').create = createStorage;
        require('storages').removeStorage = storages.remove;
    }
    var device;
    var nativeDeviceValue;
    function nativeDevice() {
        if (!nativeDeviceValue) nativeDeviceValue = new (type('com.stardust.autojs.runtime.api.Device'))(context());
        return nativeDeviceValue;
    }
    var deviceMethods = ['getIMEI', 'getAndroidId', 'getBrightness', 'getBrightnessMode', 'setBrightness',
        'setBrightnessMode', 'getMusicVolume', 'getNotificationVolume', 'getAlarmVolume',
        'getMusicMaxVolume', 'getNotificationMaxVolume', 'getAlarmMaxVolume', 'setMusicVolume',
        'setAlarmVolume', 'setNotificationVolume', 'getScreenOrientation', 'getScreenRotation',
        'getBattery', 'getTotalMem', 'getAvailMem', 'isCharging', 'keepAwake', 'isScreenOn',
        'wakeUpIfNeeded', 'wakeUp', 'keepScreenOn', 'keepScreenDim', 'cancelKeepingAwake',
        'vibrate', 'cancelVibration', 'getMacAddress'];
    if (node || quick) {
        device = node ? require('device').device : Object.create(g.device);
        deviceMethods.forEach(function (name) {
            if (node || typeof device[name] === 'undefined') forward(device, name, nativeDevice);
        });
        if (quick) {
            // The frozen JNI facade converts null Java strings to "". Shadow only
            // this method so optional identifiers agree with the Java-backed APIs.
            var getIMEI = g.device.getIMEI;
            if (typeof getIMEI === 'function') Object.defineProperty(device, 'getIMEI', {
                configurable: true, enumerable: true, writable: true,
                value: function () { return getIMEI() || null; }
            });
        }
        var deviceFields = ['width', 'height', 'buildId', 'buildDisplay', 'product', 'board', 'brand', 'device', 'model',
            'bootloader', 'hardware', 'fingerprint', 'sdkInt', 'incremental', 'release', 'baseOS',
            'securityPatch', 'codename', 'serial'];
        deviceFields.forEach(function (name) {
            if (node || typeof device[name] === 'undefined') Object.defineProperty(device, name, {
                enumerable: true, configurable: true, get: function () {
                    nativeDevice(); // Refresh dynamic screen dimensions before reading static fields.
                    return type('com.stardust.autojs.runtime.api.Device')[name];
                }
            });
        });
        if (node) {
            var properties = {brightness: 'getBrightness', brightnessMode: 'getBrightnessMode',
                androidId: 'getAndroidId', battery: 'getBattery', imei: 'getIMEI', macAddress: 'getMacAddress',
                screenWidth: 'width', screenHeight: 'height'};
            Object.keys(properties).forEach(function (key) {
                var member = properties[key];
                Object.defineProperty(device, key, {enumerable: true, configurable: true, get: function () {
                    return member === 'width' || member === 'height' ? device[member] : device[member]();
                }});
            });
            Object.defineProperty(device, 'batteryPluggedTypes', {enumerable: true, configurable: true, get: function () {
                var IntentFilter = type('android.content.IntentFilter');
                var intent = context().registerReceiver(null, new IntentFilter('android.intent.action.BATTERY_CHANGED'));
                return intent == null ? 0 : intent.getIntExtra('plugged', 0);
            }});
            process.on('exit', function () { if (nativeDeviceValue) nativeDeviceValue.cancelKeepingAwake(); });
        }
    } else device = g.device;
    g.files = files;
    g.$files = files;
    g.storages = storages;
    g.$storages = storages;
    g.device = device;
    g.$device = device;
    if (quick) {
        g.__aiModernModules.files = files;
        g.__aiModernModules.storages = storages;
    }
    if (node) g.open = function () { return files.open.apply(files, arguments); };
    if (g.io) {
        // QuickJS freezes io around its original files object; keep the alias current.
        var io = {};
        Object.keys(g.io).forEach(function (key) { io[key] = g.io[key]; });
        io.files = files;
        io.open = function () { return files.open.apply(files, arguments); };
        g.io = io;
        if (g.$io !== undefined) g.$io = io;
        if (quick) g.__aiModernModules.io = io;
    }
    // This lists adapters only, never claims full Pro conformance.
    g.__aijsCommonApi = {revision: 1, files: fileMethods.concat(['join', 'listDir', 'stat', 'observe', 'list', 'mkdir', 'readText', 'writeText']),
        device: deviceMethods, storages: ['create', 'remove']};

    // ==================================================================
    // P1-3 引擎建议 + 引擎能力表
    //   依据：.artifacts/三引擎找色性能-建议.md（2026-11-15 三引擎实测）
    //     engines.suggestEngine(source) → {engine, reason, score, ...} 静态分析
    //     engines.capabilities(engine?) → 可用清单：当前引擎**现场探测**；
    //                                     非当前引擎只列「源码可证」的项，证不了 = 'unknown'
    // 只新增方法，不改任何既有引擎行为。ES5（Rhino 也要跑这一段）。
    // ==================================================================
    var ADVISOR_REVISION = 2;
    var ADVISOR_BACKTICK = String.fromCharCode(96);

    /* -------- 文本预处理：去掉注释（字符串保留，require('fs') 之类要靠它） -------- */
    function advStripComments(code) {
        var out = [], i = 0, n = code.length, quote = null, inLine = false, inBlock = false;
        while (i < n) {
            var ch = code.charAt(i), next = code.charAt(i + 1);
            if (inLine) { if (ch === '\n') { inLine = false; out.push(ch); } i++; continue; }
            if (inBlock) { if (ch === '*' && next === '/') { inBlock = false; i += 2; } else { if (ch === '\n') out.push(ch); i++; } continue; }
            if (quote) {
                out.push(ch);
                if (ch === '\\') { out.push(next); i += 2; continue; }
                if (ch === quote) quote = null;
                i++; continue;
            }
            if (ch === '"' || ch === "'" || ch === ADVISOR_BACKTICK) { quote = ch; out.push(ch); i++; continue; }
            if (ch === '/' && next === '/') { inLine = true; i += 2; continue; }
            if (ch === '/' && next === '*') { inBlock = true; i += 2; continue; }
            out.push(ch); i++;
        }
        return out.join('');
    }
    function advCount(code, source) {
        var re = new RegExp(source, 'g');
        return (code.match(re) || []).length;
    }
    function advRegex() {
        return {
            loops: '\\bfor\\s*\\(|\\bfor\\s+[A-Za-z_$][\\w$]*\\s+(?:of|in)\\b|\\bwhile\\s*\\(|\\bdo\\s*\\{',
            typed: '\\b(?:Uint8Clamped|Uint8|Int8|Uint16|Int16|Uint32|Int32|Float32|Float64)Array\\b|\\bArrayBuffer\\b|\\bDataView\\b',
            pixel: '\\breadPixels\\b|\\bgetPixels\\b|\\bexportPixels\\b|\\bpixelBuffer\\b|\\.getBitmap\\s*\\(|\\bimages\\.pixel\\s*\\(|\\bgetPixel\\s*\\(|\\.pixel\\s*\\(',
            nativeImage: '\\bimages\\.(?:findColor|findMultiColors|findImage|matchTemplate|matchFeatures|detectAndComputeFeatures|detectColors|detectsMultiColors|findColors)\\b|\\b(?:findColor|findMultiColors|findImage|matchTemplate)\\s*\\(',
            rhinoOnly: '^\\s*["\']ui["\']\\s*;|\\bui\\.layout\\s*\\(|\\bui\\.inflate\\s*\\(|\\bimportClass\\s*\\(|\\bPackages\\.|\\bE4X\\b|cx\\.newXML',
            nodeOnly: '\\brequire\\s*\\(\\s*["\'](?:fs|path|child_process|zlib|node:)|\\.(?:tsx?|mjs|node)["\']|\\bprocess\\.(?:argv|env|exit|platform|versions)\\b|\\bmodule\\.exports\\b',
            autoJs: '\\b(?:auto|click|swipe|press|gesture|toast|sleep|app|device|threads|events|floaty|http|storages|shell|ocr|plugins|yolo|engines|files)\\s*[.(]'
        };
    }

    /* -------- 当前引擎名：与引擎侧判据同源 --------
       Rhino  → init 时挂 __engine__（RhinoJavaScriptEngine.kt:220）
       QuickJS→ Java.type 兼容层（pro-modern-platform.js:8-11 同判据）
       Node   → process.versions.node（本文件第 4 行同判据）                     */
    function advCurrentEngine() {
        if (node) return 'nodejs';
        if (quick) return 'quickjs';
        return 'rhino';
    }
    function advNormalizeName(name) {
        if (name === null || name === undefined) return null;
        var key = String(name).toLowerCase().replace(/\s+/g, '');
        if (key === 'qjs' || key.indexOf('quickjs') >= 0) return 'quickjs';
        if (key === 'node' || key === 'nodejs' || key === 'node24' || key === 'v8' || key.indexOf('node') >= 0) return 'nodejs';
        if (key === 'rhino' || key.indexOf('rhino') >= 0) return 'rhino';
        return 'unknown';
    }

    var ADV_DEFAULT_RANK = ['rhino', 'quickjs', 'nodejs'];

    function advSuggest(source) {
        if (typeof source !== 'string') {
            throw new TypeError('engines.suggestEngine(source)：source 必须是脚本文本（字符串）');
        }
        var code = advStripComments(source);
        var re = advRegex();
        var loops = advCount(code, re.loops);
        var typed = advCount(code, re.typed);
        var pixel = advCount(code, re.pixel);
        var nativeImage = advCount(code, re.nativeImage);
        var rhinoOnly = advCount(code, re.rhinoOnly);
        var nodeOnly = advCount(code, re.nodeOnly);
        var autoJs = advCount(code, re.autoJs);
        var hot = (typed + pixel) > 0 && loops > 0;
        // 「纯计算」= 没有 Auto.js/Rhino 专属 API、也没有原生图像调用 ⇒ 只靠自己算
        var pure = nativeImage === 0 && rhinoOnly === 0 && autoJs === 0;
        var current = advCurrentEngine();
        var scores = {rhino: 0, quickjs: 0, nodejs: 0};
        var signals = {
            loops: loops, typedArrays: typed, pixelAccess: pixel, nativeImageApi: nativeImage,
            rhinoOnlyApi: rhinoOnly, nodeOnlyApi: nodeOnly, autoJsApi: autoJs,
            hotLoop: hot, pureCompute: pure, chars: source.length
        };

        // 权重只表达「证据强度」，不是百分比；具体数值依据见 reason。
        if (hot) { scores.quickjs += 50; scores.nodejs += pure ? 25 : 0; scores.rhino += 3; }
        if (typed > 0) { scores.nodejs += 15; scores.quickjs += 10; }
        if (autoJs > 0) { scores.rhino += 20; scores.quickjs += 18; scores.nodejs += 6; }
        if (nativeImage > 0) { scores.rhino += 45; scores.quickjs += 10; scores.nodejs -= 20; }
        if (rhinoOnly > 0) { scores.rhino += 60; scores.quickjs -= 60; scores.nodejs -= 60; }
        if (nodeOnly > 0) { scores.nodejs += 50; scores.rhino -= 40; }
        if (pure && loops > 0) { scores.nodejs += 30; }

        // 只有这些信号算「有明确依据」；没有依据就保持当前引擎，别乱迁（理由与 engine 必须一致）。
        var decisive = hot || rhinoOnly > 0 || nativeImage > 0 || nodeOnly > 0 || (pure && loops > 0);
        signals.decisive = decisive;
        var engine = ADV_DEFAULT_RANK[0], best = -1e9, i;
        for (i = 0; i < ADV_DEFAULT_RANK.length; i++) {
            var candidate = ADV_DEFAULT_RANK[i];
            if (scores[candidate] > best) { best = scores[candidate]; engine = candidate; }
        }
        if (!decisive || best <= 0) { engine = current; }

        var reason, confidence, migrationHint = null;
        if (rhinoOnly > 0 && hot) {
            reason = '源码含 Rhino 专属写法（"ui"; / ui.layout( / importClass( / Packages. / E4X，命中 ' + rhinoOnly
                + ' 处）⇒ 整个脚本迁不走。但又有 ' + loops + ' 处循环碰类型化数组/像素（' + (typed + pixel)
                + ' 处）：Rhino 的 Uint8Array 写入 ≈383 ns/次、92 万 px 全图 746 ms，QuickJS 70 ms（报告 §1.1/§1.3）'
                + '⇒ 建议把这段循环拆成子脚本，子脚本首行加 // @engine quickjs。';
            migrationHint = '把像素/类型化数组那段循环拆成独立子脚本，用 // @engine quickjs 跑，宿主脚本继续用 Rhino。';
            confidence = 'high';
        } else if (hot) {
            reason = '源码有 ' + loops + ' 处循环 × ' + (typed + pixel) + ' 处类型化数组/像素访问：'
                + 'Rhino 的 Uint8Array 单次写 ≈383 ns（368 万次写 1412 ms），92 万 px 纯 JS 找色 746 ms；'
                + 'QuickJS 分别 ≈99 ns / 366 ms / 70 ms；Node(V8) ≈9 ns / 34 ms / 3 ms（报告 §1.1、§1.3）'
                + (pure ? '⇒ 这份脚本不依赖 Auto.js 专属 API，纯计算就给 V8。'
                        : '⇒ 需要 Auto.js API 且要跑像素循环，QuickJS 是收益/风险比最高的一档。');
            confidence = 'high';
        } else if (nativeImage > 0) {
            reason = '只用原生 images.findColor / findMultiColors 一类调用（' + nativeImage + ' 处），没有像素循环：'
                + '原生走同一份 JNI 快路径（ColorFinder.nativeFindMultiColorsByBuffer，355 万 px 4–12 ms，报告 §1.2），'
                + '两个 host 的差异属 ART 预热噪声 ⇒ 换引擎没有可见收益，保持 Rhino（兼容性最好）。';
            confidence = 'medium';
        } else if (rhinoOnly > 0) {
            reason = '源码含 Rhino 专属写法（' + rhinoOnly + ' 处：ui.layout / importClass / Packages / E4X）'
                + '且没有像素循环信号 ⇒ 只能在 Rhino 跑，不做迁移建议。';
            confidence = 'high';
        } else if (nodeOnly > 0) {
            reason = '源码用了 Node/CommonJS 专属写法（require("fs") / process.* / module.exports，' + nodeOnly
                + ' 处）⇒ 按 Node 引擎的能力表写（注意：Node 侧图像模块叫 require("image")，没有全局 images，'
                + '见 engines.capabilities("nodejs")）。';
            confidence = 'medium';
        } else if (pure && loops > 0) {
            reason = '源码有 ' + loops + ' 处循环但没有 Auto.js/原生图像调用 ⇒ 纯计算；V8 的 5M 次循环 6 ms，'
                + 'QuickJS 87 ms，Rhino 1074 ms（报告 §1.3）⇒ 建议 Node。迁移前先核对要用到的模块名（见 capabilities）。';
            confidence = 'medium';
        } else {
            reason = '没发现像素循环 / 纯计算 / 原生找色任一类明确特征 ⇒ 保持当前引擎（' + current
                + '）最省事；真要选，先跑 .artifacts/三引擎找色性能-建议.md 里的 bench 脚本量一遍。';
            confidence = 'low';
        }

        return {
            engine: engine,
            reason: reason,
            score: scores[engine],
            confidence: confidence,
            scores: scores,
            signals: signals,
            currentEngine: current,
            migrationHint: migrationHint,
            basis: '报告 §1.1（JS 找色）/§1.2（原生找色）/§1.3（引擎基础能力）/§2.2（optimizeLevel 无效）'
        };
    }

    /* -------------------- 能力表（capabilities） -------------------- */
    var ADV_KEYS = ['images', 'images.findColor', 'images.findMultiColors', 'images.findImage',
        'images.matchTemplate', 'images.pixel', 'images.readPixels', 'images.pixelBuffer',
        'images.findMultiColorsAll', 'images.findMultiColorsAllPacked',
        'java', 'ui', 'device', 'app', 'automator', 'engines.execScript', 'threads', 'events',
        'floaty', 'http', 'storages', 'shell', 'ocr', 'yolo', 'sjbc', 'typedArrays'];

    // 现场探测用的候选路径（第一个能取到的算命中）。多命名是各引擎的真实差异，不是猜。
    var ADV_PROBES = {
        'images': ['images', '$autojs.image'],
        'images.findColor': ['images.findColor', 'images.findColorSync', '$autojs.image.findColor', '$autojs.image.findColorSync'],
        'images.findMultiColors': ['images.findMultiColors', 'images.findMultiColorsSync', '$autojs.image.findMultiColors', '$autojs.image.findMultiColorsSync'],
        'images.findMultiColorsAll': ['images.findMultiColorsAll', '$autojs.image.findMultiColorsAllSync'],
        'images.findMultiColorsAllPacked': ['images.findMultiColorsAllPacked', '$autojs.image.findMultiColorsAllPackedSync'],
        'images.findImage': ['images.findImage', 'images.findImageSync', '$autojs.image.findImage', '$autojs.image.findImageSync'],
        'images.matchTemplate': ['images.matchTemplate', 'images.matchTemplateSync', '$autojs.image.matchTemplate', '$autojs.image.matchTemplateSync'],
        'images.pixel': ['images.pixel', 'images.pixelSync', '$autojs.image.pixel'],
        'images.readPixels': ['images.readPixels'],
        'images.pixelBuffer': ['images.pixelBuffer'],
        'java': ['java', '$autojs.java'],
        'ui': ['ui'],
        'device': ['device', '$autojs.device'],
        'app': ['app', '$autojs.app'],
        'automator': ['automator', 'auto'],
        'engines.execScript': ['engines.execScript', '$autojs.engines.execScript'],
        'threads': ['threads', '$autojs.threads'],
        'events': ['events', '$autojs.events'],
        'floaty': ['floaty', '$autojs.floating_window', 'floating_window'],
        'http': ['http', '$autojs.axios', 'axios'],
        'storages': ['storages', '$autojs.storages'],
        'shell': ['shell', '$autojs.shell'],
        'ocr': ['ocr', '$ocr'],
        'yolo': ['yolo', '$autojs.yolo'],
        'sjbc': ['sjbc'],
        'typedArrays': [undefined]
    };

    function advReadPath(path) {
        if (!path) return undefined;
        var parts = String(path).split('.'), cursor = g, i;
        for (i = 0; i < parts.length; i++) {
            if (cursor === null || cursor === undefined) return undefined;
            try { cursor = cursor[parts[i]]; } catch (error) { return undefined; }
        }
        return cursor;
    }
    function advProbe() {
        var apis = {}, resolved = {}, i;
        for (i = 0; i < ADV_KEYS.length; i++) {
            var key = ADV_KEYS[i];
            if (key === 'typedArrays') {
                apis[key] = (typeof Uint8Array === 'function' && typeof Float64Array === 'function') ? true : 'unknown';
                resolved[key] = 'Uint8Array/Float64Array';
                continue;
            }
            var candidates = ADV_PROBES[key] || [], hit = null, value;
            for (var c = 0; c < candidates.length; c++) {
                value = advReadPath(candidates[c]);
                if (typeof value === 'function' || (typeof value === 'object' && value !== null)) { hit = candidates[c]; break; }
            }
            apis[key] = hit ? true : false;
            resolved[key] = hit || null;
        }
        return {apis: apis, resolvedPaths: resolved};
    }

    var ADV_STATIC = {
        rhino: {
            apis: {
                'images': true, 'images.findColor': true, 'images.findMultiColors': true, 'images.findImage': true,
                'images.matchTemplate': true, 'images.pixel': true, 'images.readPixels': true, 'images.pixelBuffer': true,
                'images.findMultiColorsAll': true, 'images.findMultiColorsAllPacked': true,
                'java': true, 'ui': true, 'device': true, 'app': true, 'automator': true, 'engines.execScript': true,
                'threads': true, 'events': true, 'floaty': true, 'http': true, 'storages': true, 'shell': true,
                'ocr': 'unknown', 'yolo': true, 'sjbc': true, 'typedArrays': 'partial'
            },
            names: {'images': 'images（全局）', 'java': 'java.* / Packages / importClass'},
            evidence: [
                'init.js:114-121：Rhino 模块清单（app/automator/console/dialogs/io/selector/shell/web/ui/images/threads/events/engines/RootAutomator/http/storages/floaty/sensors/media/plugins/yolo/ocr/continuation/shizuku）',
                'modules/engine/src/main/assets/modules/__images__.js：images.* 的 Rhino 实现',
                'modules/engine/src/main/assets/modules/__globals__.js:84-97：sjbc 全局挂载',
                'modules/engine/src/main/assets/init.js:227-230：common-api/common-device/common-color/common-lang 也加载'
            ],
            notes: [
                'images.readPixels 在本仓库的签名是 readPixels(path)（__images__.js:633），247604e0 起对 NativeFrame 后端走「PNG 编码→解码」兜底，不是零拷贝。',
                'images.pixelBuffer 已接 ImageWrapper 的像素视图：MediaImage 按 rowStride 零拷贝，Bitmap/Mat 返回拷贝。',
                'typedArrays = partial：类型化数组能用，但元素写入 ≈383 ns/次（报告 §1.3），拿它遍历像素必然慢。',
                'ocr 取决于打包是否带 ppocr/mlkit（optimization.removeOcr=true 会被移出）⇒ unknown，不要当常量。'
            ]
        },
        quickjs: {
            apis: {
                'images': true, 'images.findColor': true, 'images.findMultiColors': true, 'images.findImage': true,
                'images.matchTemplate': true, 'images.pixel': true, 'images.readPixels': 'unknown', 'images.pixelBuffer': false,
                'images.findMultiColorsAll': true, 'images.findMultiColorsAllPacked': true,
                'java': true, 'ui': true, 'device': true, 'app': true, 'automator': 'unknown', 'engines.execScript': 'unknown',
                'threads': 'unknown', 'events': true, 'floaty': 'unknown', 'http': 'unknown', 'storages': true,
                'shell': 'unknown', 'ocr': 'unknown', 'yolo': 'unknown', 'sjbc': true, 'typedArrays': true
            },
            names: {'images': 'images（C++ bootstrap 全局）', 'java': 'Java.type / Java.array（兼容层，6.3 µs/次，报告 P1-2）'},
            evidence: [
                'modules/engine/src/main/assets/modules/pro-modern-compat.js:195-242：直接调用 g.images.findColor/findMultiColors/findImage/matchTemplate/pixel/clip/…',
                'modules/engine/src/main/assets/modules/qjs-touch-capture.js:6,29：g.images / g.$images 由 C++ bootstrap 提供',
                'modules/engine/src/main/assets/modules/qjs-canvas.js:164-166：g.ui 存在（被 Proxy 包一层）',
                'modules/engine/src/main/assets/modules/pro-modern-platform.js:8-11：g.Java.type 是 Java 互操作入口',
                'modules/engine/src/main/assets/modules/common-api.js:198-240：device/storages/files 适配层对 quick 生效',
                'modules/engine/src/main/assets/modules/qjs-sjbc.js：sjbc 走 QuickJsHostBridge.sjbcCall'
            ],
            notes: [
                '未在本次会话真机验证：上面除 sjbc（上一轮真机验过）以外都是「源码调用点/注册点」级证据，拿不准的项已写 unknown。',
                'images.readPixels 在 QuickJS 侧的可用性本仓库未取证（报告 §2.4 记录 Pro 的 QuickJS 会抛错）⇒ unknown，别当 true 用。',
                'QuickJS 尚未暴露 images.pixelBuffer；Rhino 已实现该接口。',
                'java.* 兼容层单次调用 6.3 µs（报告 P1-2）⇒ 每像素一次 Java 调用的写法不要写。'
            ]
        },
        nodejs: {
            apis: {
                'images.findMultiColorsAll': true, 'images.findMultiColorsAllPacked': true,
                'images': true, 'images.findColor': true, 'images.findMultiColors': true, 'images.findImage': true,
                'images.matchTemplate': true, 'images.pixel': true, 'images.readPixels': 'unknown', 'images.pixelBuffer': false,
                'java': 'partial', 'ui': true, 'device': true, 'app': true, 'automator': 'partial', 'engines.execScript': true,
                'threads': true, 'events': true, 'floaty': true, 'http': true, 'storages': true, 'shell': true,
                'ocr': 'unknown', 'yolo': true, 'sjbc': false, 'typedArrays': true
            },
            names: {
                'images': "images / require('images') / $autojs.images（同步）；require('image') / $autojs.image（异步与 *Sync）",
                'java': '$autojs.java.findClass（没有 java.* 全局）',
                'floaty': "$autojs.floating_window / require('floating_window')",
                'http': "$autojs.axios / require('axios')"
            },
            evidence: [
                'modules/engine/src/main/assets/node24/prelude.js:6756-6786：__ajsBuiltinModules 清单（image/engines/device/app/threads/events/storages/shell/floating_window/axios/yolo/sensors/…）',
                'modules/engine/src/main/assets/node24/prelude.js:4264-4333：imageModule（findColor/findMultiColors/findImage/matchTemplate/pixel/getPixels/exportPixels…，异步 + *Sync 两套）',
                'modules/engine/src/main/java/org/autojs/source/engine/android/Node24Prelude.java:44-58：MODULE_ASSETS 加载顺序',
                'modules/engine/src/main/assets/node24/modules/legacy-runtime.js:640-647：globalThis.engines = enginesModule（含 execScript）',
                'modules/engine/src/main/assets/node24/prelude.js:6815：globalThis.yolo'
            ],
            notes: [
                'Node 同步 images 门面与 Rhino/QuickJS 对齐；原 image 模块仍保留 Promise 与 *Sync 两种接口。',
                'java = partial：只有 $autojs.java.findClass 这类显式入口；报告 §1.4 记录的 Pro 桥「不接受类名」问题在本仓库未复测。',
                'sjbc = false：node24 资产与 __ajsBuiltinModules 清单里都没有 sjbc（与文档里「Node24 无 sjbc 入口」的记录一致）。',
                'node24/modules/images.js 已由 Node24Prelude 加载，注册全局 images、require(images) 与 $autojs.images。',
                'typedArrays = true：V8 原生（9 ns/次写，34 ms/368 万次，报告 §1.3），是三者里最快。'
            ]
        }
    };

    function advCloneApis(source) {
        var copy = {}, key;
        for (key in source) { if (source.hasOwnProperty(key)) copy[key] = source[key]; }
        return copy;
    }
    function advCapabilities(engineName) {
        var requested = (engineName === null || engineName === undefined) ? null : advNormalizeName(engineName);
        var current = advCurrentEngine();
        var target = requested === null ? current : requested;
        var result = {
            engine: target,
            requested: engineName === undefined ? null : String(engineName),
            currentEngine: current,
            isCurrent: target === current,
            mode: 'unknown',
            apis: {},
            unknown: [],
            notes: [],
            evidence: [],
            advisorRevision: ADVISOR_REVISION
        };
        if (target === 'unknown') {
            result.error = 'engines.capabilities(engine)：不认识的引擎名 ' + String(engineName)
                + '（可用 rhino / quickjs / nodejs）';
            return result;
        }
        if (target === current) {
            var live = advProbe();
            result.mode = 'live';
            result.apis = live.apis;
            result.resolvedPaths = live.resolvedPaths;
            result.evidence = ['实物探测：本次会话在 ' + current + ' 引擎里 typeof 各入口（见 resolvedPaths）'];
            result.notes = [
                'live 结果 = 绑定/模块存在，不代表底层库一定可用（例：ocr 还取决于打包是否带 ppocr/mlkit）。'
            ];
        } else {
            var table = ADV_STATIC[target];
            result.mode = 'static';
            result.apis = advCloneApis(table.apis);
            result.names = advCloneApis(table.names || {});
            result.evidence = table.evidence.slice();
            result.notes = table.notes.slice();
        }
        var key;
        for (key in result.apis) {
            if (result.apis.hasOwnProperty(key) && result.apis[key] === 'unknown') result.unknown.push(key);
        }
        result.optimizeLevel = {
            switchable: false,
            note: '本仓库没有 optimizeLevel 开关：RhinoJavaScriptEngine.kt:265 硬编码 optimizationLevel = -1，'
                + '全仓 getEngineArg 命中 0（脚本层传 optimizeLevel 参数也不会生效）。'
                + '报告 §2.2 实测 opt 9 零收益、720p 找色还慢 2% ⇒ 它只是兼容用途，不是性能开关。'
        };
        result.capabilityKeys = ADV_KEYS.slice();
        return result;
    }

    /* -------------------- 安装到 engines（含冻结对象兜底） -------------------- */
    function advTarget() {
        if (g.engines && typeof g.engines === 'object') return g.engines;
        if (g.$autojs && g.$autojs.engines) return g.$autojs.engines;
        if (g.__ajsBuiltinModules && g.__ajsBuiltinModules.engines) return g.__ajsBuiltinModules.engines;
        if (g.__aiModernModules && g.__aiModernModules.engines) return g.__aiModernModules.engines;
        return null;
    }
    function advInstall() {
        var api = {suggestEngine: advSuggest, capabilities: advCapabilities};
        var target = advTarget();
        var state = 'unavailable', merged = null;
        if (target) {
            try { target.suggestEngine = api.suggestEngine; target.capabilities = api.capabilities; } catch (error) { /* 冻结对象 */ }
            if (target.suggestEngine === api.suggestEngine) {
                state = 'patched';
            } else {
                // QuickJS 的原生全局可能不可扩展：建原型链 + 自有属性副本再换全局（io 也用过同样手法，见本文件 242-250）。
                try {
                    merged = Object.create(target);
                    Object.keys(target).forEach(function (name) {
                        try { Object.defineProperty(merged, name, {enumerable: true, configurable: true, value: target[name]}); } catch (error) { }
                    });
                    merged.suggestEngine = api.suggestEngine;
                    merged.capabilities = api.capabilities;
                    g.engines = merged;
                    if (g.$engines === target) g.$engines = merged;
                    if (g.$autojs && g.$autojs.engines === target) g.$autojs.engines = merged;
                    if (g.__ajsBuiltinModules && g.__ajsBuiltinModules.engines === target) g.__ajsBuiltinModules.engines = merged;
                    if (g.__aiModernModules && g.__aiModernModules.engines === target) g.__aiModernModules.engines = merged;
                    if (g.engines && g.engines.suggestEngine === api.suggestEngine) state = 'replaced';
                } catch (error) { state = 'unavailable'; }
            }
        }
        // 即使挂不到全局也有兜底入口：__aijsEngineAdvisor.suggestEngine / .capabilities
        g.__aijsEngineAdvisor = {
            revision: ADVISOR_REVISION,
            state: state,
            currentEngine: advCurrentEngine(),
            suggestEngine: api.suggestEngine,
            capabilities: api.capabilities
        };
        return state;
    }
    try { advInstall(); } catch (advisorError) {
        // 安装失败不许拖垮引擎初始化：留一条可查的痕迹。
        try { g.__aijsEngineAdvisorError = String(advisorError); } catch (ignored) { }
    }
})(typeof globalThis === 'object' ? globalThis : global);
