// PDF §2.22 OCR（第 182~185 页）：$ocr.create([options]) / OCR.detect(image[, options]) / OCR.release()
//
// 两个后端（结果结构完全一致，脚本可无缝切换）：
//   - 默认：文件组件提供的 PP-OCR（离线）
//   - {backend:'mlkit'}：同一组件提供的 ML Kit 后端（是否可用以真实会话为准）
// 因此文档里的 models / labelsFile / cpuPowerMode / 线程数等 PaddleOCR 参数，在 ppocr 后端上
// **真的生效**（ML Kit 后端接受但不改变引擎）。
module.exports = function (runtime, global) {
    var Ocr = com.stardust.autojs.runtime.api.Ocr;
    // 三引擎 OCR 使用文件组件；缺组件时明确报错，不再读取安装式 APK。
    var PPOcr = com.stardust.autojs.runtime.api.PPOcr;
// >>> OCR-AVAILABILITY-BLOCK v1 (const only)
// task-105：与 Java OcrAvailability.NOT_PACKAGED_MESSAGE 逐字一致（三引擎同源）。
var OCR_NOT_PACKAGED = 'OCR 能力未随包：libppocr.so / libmlkit* 与识别模型未就绪；请在“组件”页下载或修复 OCR 组件包，无需安装独立 APK。';
// <<< OCR-AVAILABILITY-BLOCK
    var ocr = {};

    // 探针用：当前进程内未释放的 OCR 会话数（脚本忘 release() 时应该在下个脚本里看到 0）
    ocr.liveCount = function () {
        return Ocr.liveCount() + PPOcr.liveCount();
    };

    /**
     * OCRResult（Java）→ 纯 JS 对象。字段与 PDF 文档一致：text / confidence / bounds / rotation /
     * rotationConfidence；`bounds` 附 x/y/width/height 便于直接用。原始 javaObject 不放进数据字段
     * （会把 app 对象图带进 console.log/JSON），需要时用 raw() 取。
     */

    // task-147: ONE session wrapper used by BOTH the builtin backends and the plugin-provided session.
    // Builtin sessions and the plugin session must be indistinguishable to scripts (same detect(image[, options])).
    function wrapSession(session, backend, requestedBackend, degradedFrom, degradeReason) {
        // task-149: two-stage probe at the TRUE first line (a property access on a Java wrapper may throw,
        // and a single try would swallow the whole log).
        console.info('[OCR] session shape: typeof session=' + (typeof session));
        try {
            console.info('[OCR] session shape: detect=' + typeof session.detect + '/'
                    + (session.detect ? session.detect.length : 'n/a') + ' release=' + typeof session.release
                    + ' backend=' + backend);
        } catch (shapeLogError) {
            console.info('[OCR] session shape: property probe threw: ' + shapeLogError);
        }
        // task-149 (B): Rhino resolves the 4-arg call to the more specific detect(ImageWrapper, ...) overload
        // and then fails ("Can't find method PPOcr.detect(ImageWrapper)"). First try the direct call (keeps the
        // builtin path byte-identical); if it throws during resolution, fall back to invoking the
        // detect(Object, int, boolean, int[]) overload reflectively (no ambiguity in Java reflection).
        function callDetect(image, max, detectRotation, region) {
            try {
                return session.detect(image, max, detectRotation, region);
            } catch (directError) {
                try {
                    var methods = session.getClass().getMethods();
                    for (var mi = 0; mi < methods.length; mi++) {
                        var params = methods[mi].getParameterTypes();
                        if (methods[mi].getName() === 'detect' && params.length === 4
                                && String(params[0].getName()) === 'java.lang.Object') {
                            console.info('[OCR] detect via reflection: ' + methods[mi]);
                            return methods[mi].invoke(session, [image, max, detectRotation, region]);
                        }
                    }
                } catch (reflectError) {
                    console.warn('[OCR] detect reflection failed: ' + reflectError);
                }
                throw directError;
            }
        }
        function callNoArg(name) {
            try {
                return session[name]();
            } catch (directError) {
                try {
                    return session.getClass().getMethod(name).invoke(session, []);
                } catch (reflectError) {
                    throw directError;
                }
            }
        }
        return {
            backend: backend,
            requestedBackend: requestedBackend,
            degraded: degradedFrom !== null && degradedFrom !== undefined,
            degradedFrom: degradedFrom === undefined ? null : degradedFrom,
            degradeReason: degradeReason === undefined ? null : degradeReason,
            detect: function (image, detectOptions) {
                detectOptions = detectOptions || {};
                var max = detectOptions.max == undefined ? 1000 : parseInt(detectOptions.max);
                var detectRotation = detectOptions.detectRotation === true;
                var javaResults = callDetect(image, max, detectRotation, toIntArray(detectOptions.region));
                var results = [];
                for (var i = 0; i < javaResults.length; i++) {
                    results.push(toPlainResult(javaResults[i]));
                }
                return results;
            },
            release: function () {
                callNoArg('release');
            },
            isReleased: function () {
                return callNoArg('isReleased');
            }
        };
    }

    function toPlainResult(javaResult) {
        var text = '';
        var confidence = 0;
        var rotation = 0;
        var rotationConfidence = 0;
        var bounds = null;
        try { text = javaResult.getText(); } catch (ignoreText) {}
        if (text == null) { text = ''; }
        try { confidence = Number(javaResult.getConfidence()); } catch (ignoreConfidence) {}
        try { rotation = Number(javaResult.getRotation()); } catch (ignoreRotation) {}
        try { rotationConfidence = Number(javaResult.getRotationConfidence()); } catch (ignoreRotationConfidence) {}
        try {
            var rect = javaResult.getBounds();
            if (rect != null) {
                bounds = {
                    left: rect.left, top: rect.top, right: rect.right, bottom: rect.bottom,
                    x: rect.left, y: rect.top, width: rect.width(), height: rect.height()
                };
            }
        } catch (ignoreBounds) {}
        return {
            text: String(text),
            confidence: confidence,
            bounds: bounds,
            rotation: rotation,
            rotationConfidence: rotationConfidence,
            /** 原始 Java 对象（方法而非字段：不会被 JSON/console.log 序列化）。 */
            raw: function () { return javaResult.getJavaObject(); }
        };
    }

    function toIntArray(array) {
        if (array == undefined || array == null) {
            return null;
        }
        if (typeof array.length != 'number') {
            throw new TypeError('region 必须是数组');
        }
        var out = [];
        for (var i = 0; i < array.length; i++) {
            out.push(parseInt(array[i]));
        }
        return out;
    }

    // 文档：根据给定选项创建 OCR 对象（每次调用都是一个新对象）
    ocr.create = function (options) {
        options = options || {};
        var backend = String(options.backend == undefined ? "ppocr" : options.backend).toLowerCase();
        if (backend === "paddle" || backend === "paddleocr") backend = "ppocr";
        if (backend !== "ppocr" && backend !== "mlkit") throw new Error("不支持的 OCR backend：" + backend);
        var Bridge = Packages.com.stardust.autojs.components.ComponentOcrBridge;
        var models = options.models == undefined || options.models == null || String(options.models).charAt(0) !== "/"
                ? null : String(options.models);
        function numberOption(value, fallback) {
            var parsed = Number(value);
            return value == undefined || isNaN(parsed) ? fallback : parsed;
        }
        var session = Bridge.createOcrSession(runtime, context, "ocr", backend, models,
                numberOption(options.cpuPowerMode, 0),
                numberOption(options.threads == undefined ? options.parallelThreads : options.threads, 0),
                numberOption(options.minScore, 0), numberOption(options.targetSize, 0),
                options.useFp16 === true, numberOption(options.recMaxWidth, 0));
        return wrapSession(session, backend, backend, null, null);
    };

    return ocr;
};
