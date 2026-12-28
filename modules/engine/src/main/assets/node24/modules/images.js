// SPDX-License-Identifier: MIT
/*
 * Node24 images 模块（task-139；依据《三引擎找色性能-建议》§3 P0-3）
 *
 * 目标：Node 脚本里 typeof images.findMultiColors === 'function'，且找色结果与 QuickJS 逐点一致。
 *
 * 为什么必须宿主内置注册：Node 桥的 java.loadClass 不接受类名（实测报「找不到 Java 类」），
 * 用户脚本无法自己反射图像类 ⇒ 只能由 assets 模块在 prelude 之后注册（Node24Prelude.MODULE_ASSETS）。
 *
 * 本文件**不复制图像实现**：全部转发给 prelude 的 kind:"image"/"projection" 宿主协议
 * （prelude 的 imageModule 是 Node24 宿主协议的唯一定义处：参数归一化、句柄生命周期、错误文案）。
 * 这一层只做「Auto.js/QuickJS 语义适配」：
 *
 *   1) 同步语义：Auto.js/QuickJS 的 images.findColor/findMultiColors/read/clip/pixel/captureScreen
 *      都是**同步**返回；prelude 的 imageModule.findColor 是 Promise 版本，同步版叫 findColorSync。
 *      这里按 QuickJS 语义把它们暴露成同名同步函数（不返回 Promise）。
 *   2) 默认容差：QuickJS quickjs_jni.cpp 的 nativeFindColor/nativeFindMultiColors 默认 threshold=4、
 *       Rhino __images__.js 的 defaultColorThreshold=4；而 prelude imageModule 的默认是 0。
 *      默认值不同会直接导致「默认参数下 Node 与 QuickJS 命中集合不同」，所以这里显式补 4。
 *   3) findColor 的 similarity：Rhino/QuickJS 都是 trunc(255*(1-similarity))，这里照抄；
 *      findMultiColors **不读** similarity（两个参考实现都不读）。
 *   4) 值类型：QuickJS 的 images.pixel 返回 uint32（JS_NewUint32），Rhino 返回 Color 对象。
 *      这里按 QuickJS 返回 uint32（>>> 0），因此与 QuickJS 逐位可比；
 *      prelude 的 Image.prototype.pixel（方法形式）仍返回 Color（Rhino 形状），两者各自保持。
 *   5) 命中点形状：{x, y} + 非枚举 toString()（'{x.0, y.0}'，对齐 QuickJS logicalPointOf/
 *      attachPointToString 与 OpenCV Point.toString），JSON.stringify 结果不变。
 *   6) region 越界/非法仍在 prelude 内先抛 RangeError（与 QuickJS regionOf 同形）；
 *      threshold 按 QuickJS colorThreshold 语义 clamp 到 0..255（不因 300 报错）。
 *
 * 与 QuickJS 逐点一致的依据（Java/C++ 侧同一套判据，非本文件重写）：
 *   - QuickJS：modules/engine/src/main/cpp/native_frame_store.cpp
 *       findColor/findMultiColors 都是「区域行优先扫描 → 首个命中即返回」，
 *       colorMatches = RGB 三通道最大差值 <= threshold（**忽略 alpha**），
 *       多点偏移按整帧边界判断，返回**绝对**坐标。
 *   - Node：modules/engine/src/main/java/org/autojs/source/engine/android/Node24Images.java
 *       findColor/findMultiColors（:872）同样是 getPixels 后行优先扫描 + colorMatches（:3545，
 *       同样忽略 alpha）+ matchesOffsets（:2679，同样按整帧边界），返回绝对坐标。
 *     ⇒ 两边是同一套判据（不是 OpenCV inRange 那条 alpha 敏感的 Rhino 路径），
 *       差异只剩「默认 threshold」（本文件补成 4）与「参数/返回值包装」（本文件对齐）。
 *
 * 未注册（明确留 TODO，别让脚本以为能用）：
 *   - pixelBuffer / readPixels：报告 P0-1 的另一条任务正在做 MediaImage/NativeFrame 的零拷贝视图
 *     （core/image/PixelBuffer.java 尚未落地到 Node24 宿主协议）。宿主 op 出来后在这里补一行注册即可，
 *     现在注册只会给脚本一个必抛的假 API。
 *   - findAllPointsForColor：Node24 宿主没有对应 op（docs/node24-xiangqi shim 也标记为缺）。
 *
 * 用法（Node 脚本）：
 *   var img = images.read('./shot.png');           // 同步，相对路径按脚本所在目录解析
 *   var p = images.findMultiColors(img, '#123456', [[2, 0, '#123457'], [0, 2, '#123458']]);
 *   if (!images.requestScreenCapture()) { exit(); } // 同步，返回 boolean
 *   var frame = images.captureScreen();             // 同步，返回 Image
 *   var c = images.pixel(frame, 10, 20);            // uint32（QuickJS 形状）
 *   frame.recycle(); img.recycle();
 */
(function () {
  'use strict';

  if (typeof globalThis.__ajsRegisterModule !== 'function') {
    throw new Error('[Auto.js] images 模块必须在 Node24 prelude 之后加载（缺少 __ajsRegisterModule）');
  }
  if (typeof globalThis.__ajsHostValue !== 'function') {
    throw new Error('[Auto.js] images 模块需要 Node24 引擎桥 globalThis.__ajsHostValue');
  }

  // 与 QuickJS nativeFindColor/nativeFindMultiColors 的默认值、Rhino __images__.js 的
  // defaultColorThreshold 一致（三处都是 4）。不要改成 0：那会让默认参数下的命中集合与 QuickJS 不同。
  var DEFAULT_COLOR_THRESHOLD = 4;
  // 与 prelude media_projection 的投影 capture 默认超时一致（:capture 的宿主默认同样是 5000ms）。
  var DEFAULT_CAPTURE_TIMEOUT_MS = 5000;
  var MAX_CAPTURE_TIMEOUT_MS = 60000;

  function apiError(message) {
    var error = new Error('[Auto.js] images: ' + message);
    error.name = 'AutoJsImagesError';
    return error;
  }

  function apiTypeError(message) { return new TypeError('[Auto.js] images: ' + message); }
  function apiRangeError(message) { return new RangeError('[Auto.js] images: ' + message); }

  /**
   * prelude 注册的 imageModule（Node24 宿主协议的唯一入口）。
   * 缺它就说明 prelude 版本过旧，直接点名报错，不退化成一堆 undefined 方法。
   */
  function builtinImageModule() {
    var modules = globalThis.__ajsBuiltinModules;
    var image = modules && modules.image;
    if (!image || typeof image.findColorSync !== 'function'
      || typeof image.findMultiColorsSync !== 'function'
      || typeof image.readImageSync !== 'function') {
      throw apiError('缺少 prelude 的 image 模块（Node24 prelude 版本过旧）');
    }
    return image;
  }

  /** kind:"projection" 宿主调用（同步阻塞；envelope 由 __ajsHostValue 解包，失败原样抛错）。 */
  function projectionCall(action, fields) {
    var request = { kind: 'projection', action: action };
    if (fields) {
      for (var key in fields) {
        if (Object.prototype.hasOwnProperty.call(fields, key)) { request[key] = fields[key]; }
      }
    }
    return globalThis.__ajsHostValue(request);
  }

  function finiteNumber(value, label) {
    if (typeof value !== 'number' || !isFinite(value)) {
      throw apiTypeError(label + ' 必须是有限数字（收到 ' + String(value) + '）');
    }
    return value;
  }

  /**
   * 找色 options 归一化：对齐 QuickJS 的 options（region/threshold/similarity）。
   * 数字按 Node24 既有约定解释为 threshold（QuickJS 不接受数字，这里是严格的超集）。
   */
  function searchOptions(options, label) {
    if (options == null) { return {}; }
    if (typeof options === 'number') { return { threshold: options }; }
    if (typeof options !== 'object' || Array.isArray(options)) {
      throw apiTypeError(label + ' 的 options 必须是对象（可含 region/threshold/similarity）或数字 threshold');
    }
    var normalized = {};
    for (var key in options) {
      if (Object.prototype.hasOwnProperty.call(options, key)) { normalized[key] = options[key]; }
    }
    return normalized;
  }

  /**
   * threshold 归一化，语义照抄 QuickJS colorThreshold：
   *   options.threshold ?? fallback，最终 clamp 到 0..255（300 不报错，按 255 用）。
   * similarity 只在 allowSimilarity 为真时生效（findColor），换算式与 Rhino/QuickJS 相同：
   *   trunc(255 * (1 - similarity))。
   */
  function searchThreshold(options, label, allowSimilarity) {
    var threshold;
    if (allowSimilarity && options.similarity != null) {
      var similarity = finiteNumber(options.similarity, label + '.similarity');
      if (similarity < 0 || similarity > 1) {
        throw apiRangeError(label + '.similarity 必须在 0..1 之间（收到 ' + similarity + '）');
      }
      threshold = Math.trunc(255 * (1 - similarity));
    } else if (options.threshold != null) {
      threshold = finiteNumber(options.threshold, label + '.threshold');
    } else {
      threshold = DEFAULT_COLOR_THRESHOLD;
    }
    return Math.max(0, Math.min(255, Math.trunc(threshold)));
  }

  /** 组装发给 prelude 的 options（threshold 永远显式给，region 才有则给）。 */
  function imageSearchOptions(options, threshold) {
    var request = { threshold: threshold };
    if (options.region != null) { request.region = options.region; }
    return request;
  }

  /**
   * 命中点形状对齐 QuickJS logicalPointOf/attachPointToString：
   * {x, y} + 非枚举 toString() → '{100.0, 575.0}'（Object.keys/JSON.stringify 不受影响）。
   */
  function colorPoint(value) {
    if (value == null) { return null; }
    if (typeof value.x !== 'number' || typeof value.y !== 'number') {
      throw apiError('宿主返回了非法命中点：' + String(JSON.stringify(value)));
    }
    var point = { x: value.x, y: value.y };
    Object.defineProperty(point, 'toString', {
      value: function () { return '{' + point.x + '.0, ' + point.y + '.0}'; },
      configurable: true,
      writable: true
    });
    return point;
  }

  /**
   * requestScreenCapture 的参数归一化。
   * 只挑出宿主真正读的 orientation/width/height，取值校验交给 Java
   * （Node24CaptureConsentActivity.normalizeOrientation 同时接受 auto/portrait/landscape 与 -1/0/1/2，
   *  这里再写一份判据只会漂移）。
   */
  function screenCaptureOptions(options) {
    if (options == null) { return null; }
    if (typeof options === 'number') {
      // QuickJS requestScreenCapture(orientation) 语义：数字即方向。
      return { orientation: finiteNumber(options, 'orientation') };
    }
    if (typeof options !== 'object' || Array.isArray(options)) {
      throw apiTypeError('requestScreenCapture 的 options 必须是对象或方向编号');
    }
    if (options.async === true) {
      throw apiError('Node24 的 images.requestScreenCapture 不支持 async 截图流；'
        + '请改用 media_projection.requestScreenCapture({async:true}) 再 nextImage()');
    }
    var mode = options.mode == null ? 'projection' : String(options.mode).toLowerCase();
    if (mode !== 'projection') {
      throw apiError('Node24 的 images.requestScreenCapture 只支持 mode=projection（收到 '
        + String(options.mode) + '）；无障碍/自动通道请用 media_projection 或 auto()');
    }
    var request = {};
    if (options.orientation != null) { request.orientation = options.orientation; }
    if (options.width != null) { request.width = options.width; }
    if (options.height != null) { request.height = options.height; }
    return Object.keys(request).length === 0 ? null : request;
  }

  /**
   * captureScreen 的参数归一化：{fresh, timeout|timeoutMillis}。
   * QuickJS 还支持「快速尺寸」（captureScreen(720) / captureScreen('fast') / {mode:'fast',size}），
   * 那是 Node24 宿主投影协议里没有的参数——**明确报错而不是静默忽略**（否则用户以为拿到了缩略帧）。
   */
  function captureOptions(options) {
    // Synchronous captureScreen shares Rhino/QuickJS latest-available semantics.
    // The asynchronous MediaProjection nextImage API still waits for a new frame.
    var fresh = false;
    var timeoutMillis = DEFAULT_CAPTURE_TIMEOUT_MS;
    if (options == null) { return { fresh: fresh, timeoutMillis: timeoutMillis }; }
    if (typeof options === 'number' || typeof options === 'string') {
      throw apiError('Node24 的 images.captureScreen 不支持 QuickJS 的快速尺寸参数（收到 '
        + String(options) + '）；请传 {fresh, timeout}；要缩小尺寸请先 requestScreenCapture({width, height})');
    }
    if (typeof options !== 'object' || Array.isArray(options)) {
      throw apiTypeError('captureScreen 的 options 必须是对象（可含 fresh/timeout）');
    }
    var mode = options.mode == null ? 'full' : String(options.mode).toLowerCase();
    if (mode !== 'full') {
      throw apiError('Node24 的 images.captureScreen 只支持 mode=full（收到 ' + String(options.mode)
        + '）；缩略帧请先 requestScreenCapture({width, height}) 申请捕获面尺寸');
    }
    if (options.fresh != null) {
      if (typeof options.fresh !== 'boolean') throw apiTypeError('fresh 必须是布尔值');
      fresh = options.fresh;
    }
    var timeout = options.timeout != null ? options.timeout : options.timeoutMillis;
    if (timeout != null) {
      timeoutMillis = finiteNumber(timeout, 'timeout');
      if (timeoutMillis < 1 || timeoutMillis > MAX_CAPTURE_TIMEOUT_MS) {
        throw apiRangeError('captureScreen 的 timeout 必须在 1..' + MAX_CAPTURE_TIMEOUT_MS
          + ' ms 之间（收到 ' + timeoutMillis + '）');
      }
      timeoutMillis = Math.round(timeoutMillis);
    }
    return { fresh: fresh, timeoutMillis: timeoutMillis };
  }

  /**
   * images 门面构造：常规截图同步，虚拟屏帧流使用 prelude 的异步桥。
   * 不在这里做任何像素或颜色运算（唯一实现仍在 Java 侧 Node24Images），避免出现第二套判据。
   */
  function createImages(image) {
    function optionalRegion(img, x, y, width, height) {
      if (x == null && y == null && width == null && height == null) { return null; }
      var size = image.sizeOfSync(img);
      x = x == null ? 0 : x;
      y = y == null ? 0 : y;
      return [x, y, width == null ? size.width - x : width, height == null ? size.height - y : height];
    }
    function findColorInternal(img, color, options, label, allowSimilarity) {
      var normalized = searchOptions(options, label);
      var threshold = searchThreshold(normalized, label, allowSimilarity);
      return colorPoint(image.findColorSync(img, color, imageSearchOptions(normalized, threshold)));
    }

    var images = {
      // ---- 句柄类型（与 prelude 同一 Image 类；id/width/height/recycle 都一致）----
      Image: image.Image,
      openFrameStream: image.openFrameStream,
      captureIndependent: image.captureIndependent,
      startCaptureTrace: image.startCaptureTrace,
      readPixelsInto: image.readPixelsInto,

      // ---- images.read / write（同步；相对路径按脚本所在目录解析，与 Pro 一致）----
      read: function (path) { return image.readImageSync(path); },
      fromBase64: function (str) { return image.decodeImageSync(str, 'base64'); },
      fromBytes: function (data) { return image.decodeImageFromBufferSync(data); },
      toBase64: function (img, format, quality) { return image.encodeImageSync(img, 'base64', format, quality); },
      toBytes: function (img, format, quality) { return image.encodeImageToBufferSync(img, format, quality); },
      findImage: function () { return image.findImageSync.apply(null, arguments); },
      findImageInRegion: function () { return image.findImageInRegionSync.apply(null, arguments); },
      readImage: function (path) { return image.readImageSync(path); },
      write: function (img, path, format, quality) {
        return image.writeImageSync(img, path, format, quality);
      },
      save: function (img, path, format, quality) {
        return image.writeImageSync(img, path, format, quality);
      },

      // ---- 像素 / 裁剪 / 尺寸 ----
      /**
       * 单像素取值。返回 uint32（QuickJS JS_NewUint32 形状），不是 Rhino 的 Color 对象；
       * prelude 的 Image.prototype.pixel 保持 Color（Rhino 形状），两个入口各自不变。
       */
      pixel: function (img, x, y) { return image.pixelSync(img, x, y) >>> 0; },
      clip: function (img, x, y, width, height) {
        // prelude 同时接受 clip(img, x, y, w, h) 与 clip(img, [x,y,w,h] / {x,y,width,height})
        return image.clipSync(img, x, y, width, height);
      },
      sizeOf: function (img) { return image.sizeOfSync(img); },
      recycle: function (img) { return image.recycle(img); },

      // ---- 找色（同步；threshold 默认 4；findColor 支持 similarity）----
      findColor: function (img, color, options) {
        return findColorInternal(img, color, options, 'findColor', true);
      },
      findColorInRegion: function (img, color, x, y, width, height, threshold) {
        var options = { region: optionalRegion(img, x, y, width, height) };
        if (threshold != null) { options.threshold = threshold; }
        return findColorInternal(img, color, options, 'findColorInRegion', false);
      },
      /** images.findColorEquals(img, color, x, y, w, h)：容差 0 的便捷写法（与 Rhino/QuickJS 同义）。 */
      findColorEquals: function (img, color, x, y, width, height) {
        return findColorInternal(img, color, { region: optionalRegion(img, x, y, width, height), threshold: 0 },
          'findColorEquals', false);
      },
      /**
       * 多点找色：paths = [[dx, dy, color], ...]（也接受 {offsetX,offsetY,color} / {firstColor,offsetColors}）。
       * 返回首个命中点 {x,y} 或 null；坐标是**整帧绝对坐标**（与 QuickJS NativeFrameStore 一致）。
       * paths 为空数组时按 QuickJS 语义退化为「只比首色」（QuickJS 允许空偏移表，prelude 会拒绝空数组）。
       */
      findMultiColors: function (img, firstColor, paths, options) {
        var normalized = searchOptions(options, 'findMultiColors');
        var threshold = searchThreshold(normalized, 'findMultiColors', false);
        if (Array.isArray(paths) && paths.length === 0) {
          return colorPoint(image.findColorSync(img, firstColor,
            imageSearchOptions(normalized, threshold)));
        }
        return colorPoint(image.findMultiColorsSync(img, firstColor, paths,
          imageSearchOptions(normalized, threshold)));
      },
      findMultiColorsAllPacked: function (img, firstColor, paths, options) {
        var normalized = searchOptions(options, 'findMultiColorsAll');
        var request = imageSearchOptions(normalized, searchThreshold(normalized, 'findMultiColorsAll', false));
        if (normalized.max != null) request.max = normalized.max;
        return image.findMultiColorsAllPackedSync(img, firstColor, paths, request);
      },
      findMultiColorsAll: function (img, firstColor, paths, options) {
        var flat = images.findMultiColorsAllPacked(img, firstColor, paths, options), points = [];
        for (var i = 0; i < flat.length; i += 2) points.push(colorPoint({x: flat[i], y: flat[i + 1]}));
        return points;
      },

      // ---- 截图（同步；Auto.js 语义是「先 requestScreenCapture 再 captureScreen」）----
      /**
       * 申请屏幕截图授权，同步返回 boolean（用户拒绝返回 false，超时/不可用抛错）。
       * 注意：一个 Node 任务最多成功建立一次投影（宿主 Session.mUsed）；与 prelude 的
       * media_projection.requestScreenCapture 共用同一个 Java 会话，混用会由宿主给明确报错。
       */
      requestScreenCapture: function (options) {
        var normalized = screenCaptureOptions(options);
        var request = {};
        if (normalized) { request.options = normalized; }
        var granted = projectionCall('request', request);
        if (typeof granted !== 'boolean') {
          throw apiError('屏幕截图授权返回值非法：' + String(granted));
        }
        return granted;
      },
      /** 复制一帧屏幕画面（同步），返回新的 Image；用完必须 recycle()。 */
      captureScreen: function (options) {
        var normalized = captureOptions(options);
        var descriptor = projectionCall('capture', {
          fresh: normalized.fresh,
          timeoutMillis: normalized.timeoutMillis
        });
        return new image.Image(descriptor);
      },
      stopScreenCapture: function () {
        var value = projectionCall('stop', {});
        if (value !== true) {
          throw apiError('停止屏幕截图失败：宿主返回 ' + String(value));
        }
        return true;
      },

      // ---- 故意不注册（不定义键，避免 'in' / Object.keys 侧探针误判可用）----
      // TODO(P0-1)：images.pixelBuffer / images.readPixels —— 等 core/image/PixelBuffer 的零拷贝视图
      //   落到 Node24 宿主 op 之后再在这里注册；现在注册只会给脚本一个必抛的假 API。
      // TODO：images.findAllPointsForColor —— Node24 宿主没有该 op。
    };
    return images;
  }

  var image = builtinImageModule();
  var images = createImages(image);

  // require('images') / globalThis.images 都要拿到同一个对象（工厂返回缓存外的同一引用）。
  globalThis.__ajsRegisterModule('images', function () { return images; });
  globalThis.images = images;

  // 与 Rhino __images__.js 的 scope.__asGlobal__ / QuickJS 的 global.* 同一组快捷函数。
  globalThis.captureScreen = images.captureScreen;
  globalThis.requestScreenCapture = images.requestScreenCapture;
  globalThis.findColor = images.findColor;
  globalThis.findColorInRegion = images.findColorInRegion;
  globalThis.findColorEquals = images.findColorEquals;
  globalThis.findMultiColors = images.findMultiColors;

  // $autojs.image 是 Node24 原生异步面（prelude 的 imageModule），这里另挂同步面 $autojs.images。
  var autojs = globalThis.$autojs;
  if (autojs && typeof autojs === 'object') { autojs.images = images; }
})();
