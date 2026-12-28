
module.exports = function (runtime, scope) {
    const ResultAdapter = require("result_adapter");

    var MatchingResult = (function () {
        var comparators = {
            "left": (l, r) => l.point.x - r.point.x,
            "top": (l, r) => l.point.y - r.point.y,
            "right": (l, r) => r.point.x - l.point.x,
            "bottom": (l, r) => r.point.y - l.point.y
        }
        function MatchingResult(list) {
            if (Array.isArray(list)) {
                this.matches = list;
            } else {
                this.matches = runtime.bridges.bridges.toArray(list);
            }
            this.__defineGetter__("points", () => {
                if (typeof (this.__points__) == 'undefined') {
                    this.__points__ = this.matches.map(m => m.point);
                }
                return this.__points__;
            });
        }
        MatchingResult.prototype.first = function () {
            if (this.matches.length == 0) {
                return null;
            }
            return this.matches[0];
        }
        MatchingResult.prototype.last = function () {
            if (this.matches.length == 0) {
                return null;
            }
            return this.matches[this.matches.length - 1];
        }
        MatchingResult.prototype.findMax = function (cmp) {
            if (this.matches.length == 0) {
                return null;
            }
            var target = this.matches[0];
            this.matches.forEach(m => {
                if (cmp(target, m) > 0) {
                    target = m;
                }
            });
            return target;
        }
        MatchingResult.prototype.leftmost = function () {
            return this.findMax(comparators.left);
        }
        MatchingResult.prototype.topmost = function () {
            return this.findMax(comparators.top);
        }
        MatchingResult.prototype.rightmost = function () {
            return this.findMax(comparators.right);
        }
        MatchingResult.prototype.bottommost = function () {
            return this.findMax(comparators.bottom);
        }
        MatchingResult.prototype.worst = function () {
            return this.findMax((l, r) => l.similarity - r.similarity);
        }
        MatchingResult.prototype.best = function () {
            return this.findMax((l, r) => r.similarity - l.similarity);
        }
        MatchingResult.prototype.sortBy = function (cmp) {
            var comparatorFn = null;
            if (typeof (cmp) == 'string') {
                cmp.split("-").forEach(direction => {
                    var buildInFn = comparators[direction];
                    if (!buildInFn) {
                        throw new Error("unknown direction '" + direction + "' in '" + cmp + "'");
                    }
                    (function (fn) {
                        if (comparatorFn == null) {
                            comparatorFn = fn;
                        } else {
                            comparatorFn = (function (comparatorFn, fn) {
                                return function (l, r) {
                                    var cmpValue = comparatorFn(l, r);
                                    if (cmpValue == 0) {
                                        return fn(l, r);
                                    }
                                    return cmpValue;
                                }
                            })(comparatorFn, fn);
                        }
                    })(buildInFn);
                });
            } else {
                comparatorFn = cmp;
            }
            var clone = this.matches.slice();
            clone.sort(comparatorFn);
            return new MatchingResult(clone);
        }
        return MatchingResult;
    })();

    function images() {
    }
    if (android.os.Build.VERSION.SDK_INT >= 21) {
        util.__assignFunctions__(runtime.images, images, ['captureScreen', 'read', 'copy', 'load', 'clip', 'pixel'])
        // Dispatch an options object explicitly: Rhino otherwise coerces it to
        // the String path overload. Keep the existing path and (boolean,long) APIs.
        var capture = images.captureScreen;
        images.captureScreen = function (options) {
            if (arguments.length !== 1 || !options || typeof options !== 'object'
                    || Object.prototype.toString.call(options) !== '[object Object]') {
                return capture.apply(images, arguments);
            }
            if (options.fresh != null && typeof options.fresh !== 'boolean') throw new TypeError('fresh 必须是布尔值');
            var timeout = options.timeout == null ? options.timeoutMillis : options.timeout;
            if (timeout == null) {
                if (options.fresh !== true) return capture();
                timeout = 2000;
            }
            timeout = Number(timeout);
            if (!isFinite(timeout) || timeout < 0 || timeout > 5000) throw new RangeError('timeout 必须在 0..5000 ms 之间');
            return capture(options.fresh === true, Math.round(timeout));
        };
    }
    images.opencvImporter = JavaImporter(
        org.opencv.core.Point,
        org.opencv.core.Point3,
        org.opencv.core.Rect,
        org.opencv.core.Algorithm,
        org.opencv.core.Scalar,
        org.opencv.core.Size,
        org.opencv.core.Core,
        org.opencv.core.CvException,
        org.opencv.core.CvType,
        org.opencv.core.TermCriteria,
        org.opencv.core.RotatedRect,
        org.opencv.core.Range,
        org.opencv.imgproc.Imgproc,
        com.stardust.autojs.core.opencv
    );
    with (images.opencvImporter) {
        const defaultColorThreshold = 4;

        var colors = Object.create(runtime.colors);
        colors.alpha = function (color) {
            color = parseColor(color);
            return color >>> 24;
        }
        colors.red = function (color) {
            color = parseColor(color);
            return (color >> 16) & 0xFF;
        }
        colors.green = function (color) {
            color = parseColor(color);
            return (color >> 8) & 0xFF;
        }
        colors.blue = function (color) {
            color = parseColor(color);
            return color & 0xFF;
        }

        var ColorDetector = com.stardust.autojs.core.image.ColorDetector;
        function compareColors(expected, actual, threshold, algorithm) {
            if (algorithm === "equal") return ((expected ^ actual) & 0xffffff) === 0;
            if (algorithm === "hs") return ColorDetector.matchesHS(expected, actual | 0, threshold);
            return ColorDetector.matches(expected, actual | 0, threshold, algorithm);
        }

        colors.isSimilar = function (c1, c2, threshold, algorithm) {
            threshold = threshold == undefined ? 4 : threshold;
            algorithm = algorithm == undefined ? "diff" : algorithm;
            return compareColors(parseColor(c1), parseColor(c2), threshold, algorithm);
        }

        var javaImages = runtime.getImages();
        images.openFrameStream = function (options) {
            var id = options && options.displayId != null ? options.displayId : 0;
            if (typeof id !== 'number' || id < 0 || id > 2147483647 || Math.floor(id) !== id)
                throw new RangeError('VD_INVALID_DISPLAY');
            var stream = javaImages.openFrameStream(id);
            var closed = false;
            return {
                read: function (opts) {
                    var result = stream.read(new org.json.JSONObject(JSON.stringify(opts || {})));
                    var answer = JSON.parse(String(result.json));
                    if (result.bitmap != null) {
                        try {
                            answer.image = com.stardust.autojs.core.image.ImageWrapper.ofBitmap(result.bitmap);
                        } catch (e) {
                            result.bitmap.recycle();
                            throw e;
                        }
                    }
                    return answer;
                },
                stats: function () { return JSON.parse(String(stream.stats())); },
                close: function () {
                    if (closed) return false;
                    closed = true;
                    javaImages.closeFrameStream(stream);
                    return true;
                }
            };
        };

        var colorFinder = javaImages.colorFinder;

        // 对齐 Pro：images 也是 EventEmitter（`images.on("screen_capture", ...)`），
        // 事件底座与 events 模块相同（runtime.events.emitter()）。
        var imagesEventEmitter = runtime.events.emitter();
        ['on', 'once', 'emit', 'removeListener', 'removeAllListeners', 'listenerCount', 'eventNames',
            'addListener', 'prependListener', 'prependOnceListener', 'setMaxListeners', 'getMaxListeners',
            'listeners'].forEach(function (name) {
            if (images[name] === undefined && imagesEventEmitter[name] !== undefined) {
                images[name] = imagesEventEmitter[name].bind(imagesEventEmitter);
            }
        });

        // 与 Pro 一致：支持 requestScreenCapture([landscape]) / (options) / (width, height)；
        // 自研扩展：options.mode = 'accessibility' | 'auto'（旧行为保留）
        images.__requestScreenCapture__ = function (landscape) {
            let ScreenCapturer = com.stardust.autojs.core.image.capture.ScreenCapturer;
            var options = {
                orientation: ScreenCapturer.ORIENTATION_AUTO,
                width: -1,
                height: -1,
                async: false
            };
            if (arguments.length == 1) {
                if (typeof (arguments[0]) === 'boolean') {
                    options.orientation = arguments[0] ? ScreenCapturer.ORIENTATION_LANDSCAPE : ScreenCapturer.ORIENTATION_PORTRAIT;
                } else if (arguments[0] && typeof (arguments[0]) === 'object') {
                    var source = arguments[0];
                    for (var key in source) {
                        options[key] = source[key];
                    }
                }
            } else if (arguments.length == 2) {
                options.orientation = -1;
                options.width = arguments[0];
                options.height = arguments[1];
            }
            if (runtime.scriptDisplay != null) {
                // No MediaProjection consent or pending result for the existing virtual display.
                return javaImages.requestScreenCaptureBlocking(options.orientation, options.width, options.height, !!options.async);
            }
            if (options.mode === 'accessibility') {
                return javaImages.requestAccessibilityScreenCapture();
            }
            if (options.mode === 'auto') {
                return javaImages.requestAutoScreenCapture(options.orientation);
            }
            var result = javaImages.requestScreenCapture(options.orientation, options.width, options.height, !!options.async);
            if (options.async) {
                javaImages.setImageCaptureCallback(function (image) {
                    images.emit("screen_capture", image);
                });
            }
            return result;
        };

        images.requestScreenCaptureAsync = function () {
            var result = images.__requestScreenCapture__.apply(this, arguments);
            // 自研扩展通道（accessibility/auto）返回 boolean，不做 promise 包装
            if (typeof result === 'boolean') {
                return result;
            }
            return ResultAdapter.promise(result);
        };

        images.requestScreenCapture = function () {
            var result = images.__requestScreenCapture__.apply(this, arguments);
            if (typeof result === 'boolean') {
                return result;
            }
            return ResultAdapter.wait(result);
        };

        images.isWindowCaptureAvailable = function () { return javaImages.isWindowCaptureAvailable(); };
        images.listCaptureWindows = function () { return JSON.parse(String(javaImages.listCaptureWindows())); };
        images.captureWindow = function (options) {
            options = options || {};
            if (options.size != null && Number(options.size) !== 0)
                throw new Error('captureWindow size is currently available in QuickJS only');
            var timeout = options.timeout == null ? 2000 : Number(options.timeout);
            var windowId = options.windowId == null ? -1 : Number(options.windowId);
            if (!isFinite(timeout) || timeout <= 0 || timeout > 5000 || Math.floor(timeout) !== timeout)
                throw new RangeError('captureWindow timeout must be an integer in 1..5000 ms');
            if (!isFinite(windowId) || windowId < -1 || windowId > 2147483647 || Math.floor(windowId) !== windowId)
                throw new RangeError('captureWindow windowId must be a nonnegative integer');
            var frame = javaImages.captureWindow(windowId, String(options.packageName || ''), timeout, options.screenCoordinates === true);
            var result = JSON.parse(String(frame.metadata));
            result.image = frame.image;
            return result;
        };

        images.save = function (img, path, format, quality) {
            format = format || "png";
            quality = quality == undefined ? 100 : quality;
            return javaImages.save(img, path, format, quality);
        }

        // PDF §2.18.2（Pro 8.8.12 新增）：获取/释放截图权限
        images.getScreenCaptureOptions = function () {
            return javaImages.getScreenCaptureOptions();
        }

        images.stopScreenCapture = function () {
            javaImages.stopScreenCapture();
        }

        images.shareScreenCapture = function () {
            return String(javaImages.shareScreenCapture());
        };
        images.useSharedScreenCapture = function (token) {
            if (typeof token !== 'string' || !token) throw new TypeError('需要有效的共享截图凭据');
            return javaImages.useSharedScreenCapture(token);
        };

        // PDF §2.18.4：images.select() —— 弹出系统图片选择器，返回 EventEmitter
        // （成功时依次触发 process(Uri) 与 result(ImageWrapper)，取消/失败时 result 为 null）
        images.select = function () {
            return javaImages.select();
        }

        // PDF §2.18.1：images.getSimilarity(img1, img2, options)，type 支持 MSSIM（默认）/ PNSR
        images.getSimilarity = function (img1, img2, options) {
            var type = (options && options.type) ? String(options.type) : "MSSIM";
            return javaImages.getSimilarity(img1, img2, type);
        }

        // PDF §2.18.2：images.detectsMultiColors(img, x, y, firstColor, colors, options)
        images.detectsMultiColors = function (img, x, y, firstColor, colors, options) {
            options = options || {};
            var threshold;
            if (options.similarity !== undefined) {
                threshold = parseInt(255 * (1 - options.similarity));
            } else {
                threshold = options.threshold == undefined ? defaultColorThreshold : options.threshold;
            }
            var points = [];
            for (var i = 0; i < colors.length; i++) {
                points.push(colors[i][0], colors[i][1], parseColor(colors[i][2]));
            }
            return colorFinder.detectsMultiColors(img, x, y, parseColor(firstColor), threshold, points);
        }

        images.saveImage = images.save;

        images.grayscale = function (img, dstCn) {
            initIfNeeded();
            // ImageWrapper uses RGB/RGBA (Bitmap -> Mat), matching pixel().
            // BGR weights darken red/brown surfaces and break brightness gates.
            var channels = img.mat.channels();
            if (channels === 1) return images.copy(img);
            return images.cvtColor(img, channels === 4 ? "RGBA2GRAY" : "RGB2GRAY", dstCn);
        }

        images.threshold = function (img, threshold, maxVal, type) {
            initIfNeeded();
            var mat = new Mat();
            type = type || "BINARY";
            type = Imgproc["THRESH_" + type];
            Imgproc.threshold(img.mat, mat, threshold, maxVal, type);
            return images.matToImage(mat);
        }

        images.inRange = function (img, lowerBound, upperBound) {
            initIfNeeded();
            var lb = new Scalar(colors.red(lowerBound), colors.green(lowerBound),
                colors.blue(lowerBound), colors.alpha(lowerBound));
            var ub = new Scalar(colors.red(upperBound), colors.green(upperBound),
                colors.blue(upperBound), colors.alpha(lowerBound))
            var bi = new Mat();
            Core.inRange(img.mat, lb, ub, bi);
            return images.matToImage(bi);
        }

        images.interval = function (img, color, threshold) {
            initIfNeeded();
            var lb = new Scalar(colors.red(color) - threshold, colors.green(color) - threshold,
                colors.blue(color) - threshold, colors.alpha(color));
            var ub = new Scalar(colors.red(color) + threshold, colors.green(color) + threshold,
                colors.blue(color) + threshold, colors.alpha(color));
            var bi = new Mat();
            Core.inRange(img.mat, lb, ub, bi);
            return images.matToImage(bi);
        }

        images.adaptiveThreshold = function (img, maxValue, adaptiveMethod, thresholdType, blockSize, C) {
            initIfNeeded();
            var mat = new Mat();
            adaptiveMethod = Imgproc["ADAPTIVE_THRESH_" + adaptiveMethod];
            thresholdType = Imgproc["THRESH_" + thresholdType];
            Imgproc.adaptiveThreshold(img.mat, mat, maxValue, adaptiveMethod, thresholdType, blockSize, C);
            return images.matToImage(mat);

        }
        images.blur = function (img, size, point, type) {
            initIfNeeded();
            var mat = new Mat();
            size = newSize(size);
            type = Core["BORDER_" + (type || "DEFAULT")];
            if (point == undefined) {
                Imgproc.blur(img.mat, mat, size);
            } else {
                Imgproc.blur(img.mat, mat, size, new Point(point[0], point[1]), type);
            }
            return images.matToImage(mat);
        }

        images.medianBlur = function (img, size) {
            initIfNeeded();
            var mat = new Mat();
            Imgproc.medianBlur(img.mat, mat, size);
            return images.matToImage(mat);
        }


        images.gaussianBlur = function (img, size, sigmaX, sigmaY, type) {
            initIfNeeded();
            var mat = new Mat();
            size = newSize(size);
            sigmaX = sigmaX == undefined ? 0 : sigmaX;
            sigmaY = sigmaY == undefined ? 0 : sigmaY;
            type = Core["BORDER_" + (type || "DEFAULT")];
            Imgproc.GaussianBlur(img.mat, mat, size, sigmaX, sigmaY, type);
            return images.matToImage(mat);
        }

        images.cvtColor = function (img, code, dstCn) {
            initIfNeeded();
            var mat = new Mat();
            code = Imgproc["COLOR_" + code];
            if (dstCn == undefined) {
                Imgproc.cvtColor(img.mat, mat, code);
            } else {
                Imgproc.cvtColor(img.mat, mat, code, dstCn);
            }
            return images.matToImage(mat);
        }

        images.findCircles = function (grayImg, options) {
            initIfNeeded();
            options = options || {};
            var dp = options.dp == undefined ? 1 : options.dp;
            var minDst = options.minDst == undefined ? grayImg.height / 8 : options.minDst;
            var param1 = options.param1 == undefined ? 100 : options.param1;
            var param2 = options.param2 == undefined ? 100 : options.param2;
            var minRadius = options.minRadius == undefined ? 0 : options.minRadius;
            var maxRadius = options.maxRadius == undefined ? 0 : options.maxRadius;
            var regionMat = null;
            var resultMat = new Mat();
            try {
                if (options.region != undefined) {
                    regionMat = new Mat(grayImg.mat, buildRegion(options.region, grayImg));
                }
                Imgproc.HoughCircles(regionMat || grayImg.mat, resultMat, Imgproc.HOUGH_GRADIENT,
                    dp, minDst, param1, param2, minRadius, maxRadius);
                var result = [];
                for (var i = 0; i < resultMat.rows(); i++) {
                    for (var j = 0; j < resultMat.cols(); j++) {
                        var d = resultMat.get(i, j);
                        result.push({
                            x: d[0],
                            y: d[1],
                            radius: d[2]
                        });
                    }
                }
                return result;
            } finally {
                if (regionMat) regionMat.release();
                resultMat.release();
            }
        }

        images.resize = function (img, size, interpolation) {
            initIfNeeded();
            var mat = new Mat();
            interpolation = Imgproc["INTER_" + (interpolation || "LINEAR")];
            Imgproc.resize(img.mat, mat, newSize(size), 0, 0, interpolation);
            return images.matToImage(mat);
        }

        images.scale = function (img, fx, fy, interpolation) {
            initIfNeeded();
            var mat = new Mat();
            interpolation = Imgproc["INTER_" + (interpolation || "LINEAR")];
            Imgproc.resize(img.mat, mat, newSize([0, 0]), fx, fy, interpolation);
            return images.matToImage(mat);
        }

        images.rotate = function (img, degree, x, y) {
            initIfNeeded();
            if (x == undefined) {
                x = img.width / 2;
            }
            if (y == undefined) {
                y = img.height / 2;
            }
            return javaImages.rotate(img, x, y, degree);
        }

        images.concat = function (img1, img2, direction) {
            initIfNeeded();
            direction = direction || "right";
            return javaImages.concat(img1, img2, android.view.Gravity[direction.toUpperCase()]);
        }

        images.detectsColor = function (img, color, x, y, threshold, algorithm) {
            initIfNeeded();
            color = parseColor(color);
            algorithm = algorithm || "diff";
            threshold = threshold == undefined ? defaultColorThreshold : threshold;
            return compareColors(color, images.pixel(img, x, y), threshold, algorithm);
        }

        images.findColor = function (img, color, options) {
            initIfNeeded();
            color = parseColor(color);
            options = options || {};
            var region = options.region || [];
            if (options.similarity !== undefined) {
                var threshold = parseInt(255 * (1 - options.similarity));
            } else {
                var threshold = options.threshold === undefined ? defaultColorThreshold : options.threshold;
            }
            if (options.region) {
                return colorFinder.findColor(img, color, threshold, buildRegion(options.region, img));
            } else {
                return colorFinder.findColor(img, color, threshold, null);
            }
        }

        images.findColorInRegion = function (img, color, x, y, width, height, threshold) {
            return findColor(img, color, {
                region: [x, y, width, height],
                threshold: threshold
            });
        }

        images.findColorEquals = function (img, color, x, y, width, height) {
            // The exact-color pixel backend does not need OpenCV initialization.
            return colorFinder.findColorEquals(img, parseColor(color), buildRegion([x, y, width, height], img));
        }

        images.findAllPointsForColor = function (img, color, options) {
            initIfNeeded();
            color = parseColor(color);
            options = options || {};
            if (options.similarity !== undefined) {
                var threshold = parseInt(255 * (1 - options.similarity));
            } else {
                var threshold = options.threshold === undefined ? defaultColorThreshold : options.threshold;
            }
            if (options.region) {
                return toPointArray(colorFinder.findAllPointsForColor(img, color, threshold, buildRegion(options.region, img)));
            } else {
                return toPointArray(colorFinder.findAllPointsForColor(img, color, threshold, null));
            }
        }

        images.findMultiColors = function (img, firstColor, paths, options) {
            initIfNeeded();
            options = options || {};
            firstColor = parseColor(firstColor);
            var list = java.lang.reflect.Array.newInstance(java.lang.Integer.TYPE, paths.length * 3);
            for (var i = 0; i < paths.length; i++) {
                var p = paths[i];
                list[i * 3] = p[0];
                list[i * 3 + 1] = p[1];
                list[i * 3 + 2] = parseColor(p[2]);
            }
            var region = options.region ? buildRegion(options.region, img) : null;
            var threshold = options.threshold === undefined ? defaultColorThreshold : options.threshold;
            return colorFinder.findMultiColors(img, firstColor, threshold, region, list);
        }

        images.findImage = function (img, template, options) {
            initIfNeeded();
            options = options || {};
            var threshold = templateThreshold(options.threshold, 0.9, "threshold");
            var maxLevel = -1;
            if (typeof (options.level) == 'number') {
                maxLevel = options.level;
            }
            var weakThreshold = templateThreshold(options.weakThreshold, 0.6, "weakThreshold");
            if (options.region) {
                return javaImages.findImage(img, template, weakThreshold, threshold, buildRegion(options.region, img), maxLevel);
            } else {
                return javaImages.findImage(img, template, weakThreshold, threshold, null, maxLevel);
            }
        }

        images.matchTemplate = function (img, template, options) {
            initIfNeeded();
            options = options || {};
            var threshold = templateThreshold(options.threshold, 0.9, "threshold");
            var maxLevel = -1;
            if (typeof (options.level) == 'number') {
                maxLevel = options.level;
            }
            var max = options.max === undefined ? 5 : Number(options.max);
            if (!isFinite(max) || max < 1 || max > 1000) {
                throw new RangeError("max must be between 1 and 1000");
            }
            max = Math.floor(max);
            var weakThreshold = templateThreshold(options.weakThreshold, 0.6, "weakThreshold");
            // 对齐 Pro：options.transparentMask = true 时，模板 alpha <= 127 的像素不参与匹配
            var useTransparentMask = !!options.transparentMask;
            var result;
            if (options.region) {
                result = javaImages.matchTemplate(img, template, weakThreshold, threshold, buildRegion(options.region, img), maxLevel, max, useTransparentMask);
            } else {
                result = javaImages.matchTemplate(img, template, weakThreshold, threshold, null, maxLevel, max, useTransparentMask);
            }
            return new MatchingResult(result);
        }


        // PDF §2.18.2（第 164 页，v9.2 新增）：计算图片特征，返回 ImageFeatures（不用时要 recycle()）
        images.detectAndComputeFeatures = function (img, options) {
            initIfNeeded();
            options = options || {};
            // scale <= 0 表示让 Java 侧按文档默认（宽*高 > 1000000 → 0.5，否则 1）
            var scale = options.scale === undefined ? -1 : Number(options.scale);
            if (!isFinite(scale)) {
                throw new TypeError("scale must be a finite number");
            }
            var grayscale = options.grayscale === false ? false : true;
            var method = options.method === undefined ? "SIFT" : String(options.method);
            var region = options.region === undefined ? null : buildRegion(options.region, img);
            return javaImages.detectAndComputeFeatures(img, scale, grayscale, method, region);
        }

        // PDF §2.18.2（第 165 页，v9.2 新增）：特征匹配，返回 ObjectFrame（四边形）或 null
        images.matchFeatures = function (scene, object, options) {
            initIfNeeded();
            options = options || {};
            var matcher = options.matcher === undefined ? "FLANNBASED" : String(options.matcher);
            // 文档写的是 thredshold（原文拼写），兼容 threshold
            var raw = options.thredshold === undefined ? options.threshold : options.thredshold;
            var ratio = raw === undefined ? 0.7 : Number(raw);
            if (!isFinite(ratio)) {
                throw new TypeError("thredshold must be a finite number");
            }
            var drawPath = (options.drawMatches === undefined || options.drawMatches === null)
                ? null : files.path(String(options.drawMatches));
            return javaImages.matchFeatures(scene, object, matcher, drawPath, ratio);
        }

        images.findImageInRegion = function (img, template, x, y, width, height, threshold) {
            return images.findImage(img, template, {
                region: [x, y, width, height],
                threshold: threshold
            });
        }

        images.fromBase64 = function (base64) {
            return javaImages.fromBase64(base64);
        }

        images.toBase64 = function (img, format, quality) {
            format = format || "png";
            quality = quality == undefined ? 100 : quality;
            return javaImages.toBase64(img, format, quality);
        }

        images.fromBytes = function (bytes) {
            return javaImages.fromBytes(bytes);
        }

        images.toBytes = function (img, format, quality) {
            format = format || "png";
            quality = quality == undefined ? 100 : quality;
            return javaImages.toBytes(img, format, quality);
        }

        /**
         * 解析 pixelBuffer / readPixels 的图片参数：ImageWrapper（images.read / captureScreen /
         * clip 的返回值）或图片路径。返回 { img, owned }，owned=true 表示图是我们读进来的、用完要回收。
         */
        function resolvePixelImage(source, funcName) {
            if (source === undefined || source === null) {
                throw new TypeError(funcName + ": 图片参数为空（需要 ImageWrapper 或图片路径）");
            }
            if (typeof source === "string") {
                var loaded = images.read(source);
                if (loaded === null || loaded === undefined) {
                    throw new Error(funcName + ": 无法读取图片：" + source);
                }
                return { img: loaded, owned: true };
            }
            // Java ImageWrapper：三种后端都有 readPixels/getPixelBuffer（见 ImageWrapper.java）
            if (typeof source.getPixelBuffer !== "function" && typeof source.readPixels !== "function") {
                throw new TypeError(funcName + ": 需要 ImageWrapper（images.read / captureScreen / clip 的返回值）或图片路径，"
                    + "实际收到 " + typeof source);
            }
            return { img: source, owned: false };
        }

        /** 解析 [x, y, width, height] / {x, y, width, height}，缺省是整图；越界与非法值提前报错。 */
        function resolvePixelRegion(rect, image, funcName) {
            var imgWidth = Number(image.getWidth());
            var imgHeight = Number(image.getHeight());
            var x = 0, y = 0, width = imgWidth, height = imgHeight;
            if (rect !== undefined && rect !== null) {
                if (typeof rect === "object" && rect.width !== undefined) {
                    x = rect.x; y = rect.y; width = rect.width; height = rect.height;
                } else if (typeof rect === "object" && rect.length === 4) {
                    x = rect[0]; y = rect[1]; width = rect[2]; height = rect[3];
                } else {
                    throw new TypeError(funcName + ": rect 需要 [x, y, width, height] 或 {x, y, width, height}");
                }
                x = Number(x); y = Number(y); width = Number(width); height = Number(height);
            }
            if (!isFinite(x) || !isFinite(y) || !isFinite(width) || !isFinite(height)
                || Math.floor(x) !== x || Math.floor(y) !== y
                || Math.floor(width) !== width || Math.floor(height) !== height) {
                throw new TypeError(funcName + ": rect 必须是整数 [x, y, width, height]，实际是 ["
                    + [x, y, width, height] + "]");
            }
            if (width <= 0 || height <= 0) {
                throw new RangeError(funcName + ": 区域宽高必须为正数，实际是 " + width + "x" + height);
            }
            if (x < 0 || y < 0 || x + width > imgWidth || y + height > imgHeight) {
                throw new RangeError(funcName + ": 区域越界，region = [" + [x, y, width, height]
                    + "], image.size = [" + [imgWidth, imgHeight] + "]");
            }
            return [x, y, width, height];
        }

        function releasePixelImage(resolved) {
            if (resolved && resolved.owned) {
                resolved.owned = false;
                try { resolved.img.recycle(); } catch (e) { }
            }
        }

        /**
         * 零拷贝像素视图（三引擎找色性能实测报告 §3 P0-1）。
         *
         * 返回值字段（**rowStride 必须用，不能按 width 猜行宽**）：
         *   buffer      像素缓冲区（Java ByteBuffer 切片，绝对下标从区域左上角算起）
         *   width       区域宽度（像素）
         *   height      区域高度（像素）
         *   rowStride   **每行字节数**（ImageReader 按硬件对齐，通常 > width * pixelStride）
         *   pixelStride 每像素字节数（RGBA_8888 / ARGB_8888 都是 4）
         *   format      "RGBA_8888"（MediaImage 原生帧）或 "ARGB_8888"（Bitmap/Mat 后端拷贝）
         *   isCopy      false = 零拷贝视图（MediaImage 后端）；true = 拷贝（Bitmap/Mat 后端）
         *   pixelAt(x, y) / offsetOf(x, y) / release()
         *
         * 第 (x, y) 个像素的字节偏移：offset = y * rowStride + x * pixelStride（相对 buffer 起点）。
         * 视图生命周期绑在来源图片上：img.recycle() 之后 buffer 即失效（会抛可读错误，不会读已释放帧）。
         *
         * 性能口径（报告 §1.3 / §3 P0-1）：QuickJS 99 ns/px、Node 9 ns/px、Rhino ≈383 ns/px。
         * Rhino 下这里只暴露 ByteBuffer（Rhino 没有把 direct ByteBuffer 零拷贝包成 TypedArray 的公开
         * 途径）；要做像素循环请把脚本放到 QuickJS / Node（引擎侧包 Uint8Array / Buffer 是后续 TODO）。
         *
         * 读法提醒（Rhino）：
         *   - RGBA_8888（isCopy=false）：逐字节读要 `buffer.get(i) & 0xFF`（Java byte 是有符号的）；
         *   - ARGB_8888（isCopy=true，Bitmap/Mat 后端）：按 int 读更自然，`buffer.asIntBuffer().get(n)`；
         *   - 两种情况下第 (x, y) 个像素都从 `y * rowStride + x * pixelStride` 开始，别用 width*4。
         *
         * 传图片路径时会自己 images.read 并负责回收：Bitmap 后端（isCopy=true）立刻回收；
         * MediaImage 后端（isCopy=false）视图还指着那帧，用完**必须**调 release()。
         *
         * @param img  ImageWrapper（images.read / captureScreen / clip 的返回值）或图片路径
         * @param rect 可选 [x, y, width, height] 或 {x, y, width, height}，缺省整图
         */
        /**
         * 找色：返回**全部**命中点（报告 §3 P0-2-4 / P1-1）。
         * 原生 findMultiColors 只回首个点；多点巡检要 N 次全图扫描，这里一次扫完回数组。
         * @param img ImageWrapper 或图片路径
         * @param color int 颜色
         * @param options {threshold?:number, region?:[x,y,width,height]}
         * @returns Point[] 每项 {x, y}（帧/图像坐标，可直接喂 vdtap）
         */
        images.findColors = function (img, color, options) {
            initIfNeeded();
            options = options || {};
            var resolved = resolvePixelImage(img, "images.findColors");
            var wrapper = resolved.img;
            var threshold = (options.threshold === undefined || options.threshold === null) ? 4 : options.threshold;
            try {
                var region = __findColorsRegion(options.region, wrapper);
                var list = com.stardust.autojs.core.image.ImageColorScan
                    .findColorsPacked(wrapper, parseColor(color) | 0, threshold | 0, region, colorFinder);
                var out = [];
                for (var i = 0; i < list.length; i += 2) out.push({ x: list[i], y: list[i + 1] });
                return out;
            } finally { releasePixelImage(resolved); }
        };

        /** 同 findColors，但返回扁平 int[] [x0,y0,x1,y1,…]，少一层对象分配。 */
        images.findColorsPacked = function (img, color, options) {
            initIfNeeded();
            options = options || {};
            var resolved = resolvePixelImage(img, "images.findColorsPacked");
            var wrapper = resolved.img;
            var threshold = (options.threshold === undefined || options.threshold === null) ? 4 : options.threshold;
            try {
                return com.stardust.autojs.core.image.ImageColorScan
                    .findColorsPacked(wrapper, parseColor(color) | 0, threshold | 0, __findColorsRegion(options.region, wrapper), colorFinder);
            } finally { releasePixelImage(resolved); }
        };

        function __findColorsRegion(raw, img) {
            if (raw == null) return null;
            if (raw instanceof Array) return buildRegion(raw, img);
            if (raw.left !== undefined) return new org.opencv.core.Rect(raw.left, raw.top, raw.right - raw.left, raw.bottom - raw.top);
            if (raw.x !== undefined) return buildRegion([raw.x, raw.y, raw.width, raw.height], img);
            throw new TypeError("region must be [x,y,width,height] or a rectangle");
        }

        images.findMultiColorsAllPacked = function (img, firstColor, paths, options) {
            options = options || {};
            if (!(paths instanceof Array) || paths.length > 4096) throw new TypeError("paths must contain at most 4096 [dx,dy,color] entries");
            var max = options.max == null ? 20000 : options.max;
            if (typeof max !== "number") throw new TypeError("max must be a number");
            if (!isFinite(max) || Math.floor(max) !== max || max < 1 || max > 1000000) throw new RangeError("max must be 1..1000000");
            var threshold = options.threshold == null ? 4 : options.threshold;
            if (typeof threshold !== "number" || !isFinite(threshold)) throw new TypeError("threshold must be finite");
            var points = [];
            for (var i = 0; i < paths.length; i++) {
                var item = paths[i];
                if (!(item instanceof Array) || item.length < 3)
                    throw new TypeError("paths entries must be [dx,dy,color]");
                var dx = item[0], dy = item[1];
                if (typeof dx !== "number" || typeof dy !== "number") throw new TypeError("offsets must be numbers");
                if (!isFinite(dx) || !isFinite(dy) || Math.floor(dx) !== dx || Math.floor(dy) !== dy
                    || dx < -2147483648 || dx > 2147483647 || dy < -2147483648 || dy > 2147483647)
                    throw new TypeError("offsets must be signed 32-bit integers");
                points.push(dx, dy, parseColor(item[2]) | 0);
            }
            var resolved = resolvePixelImage(img, "images.findMultiColorsAllPacked");
            try {
                return com.stardust.autojs.core.image.ImageColorScan.findMultiColorsPacked(resolved.img,
                    parseColor(firstColor) | 0, Math.max(0, Math.min(255, threshold)),
                    __findColorsRegion(options.region, resolved.img), points, max, colorFinder);
            } finally { releasePixelImage(resolved); }
        };
        images.findMultiColorsAll = function (img, firstColor, paths, options) {
            var flat = images.findMultiColorsAllPacked(img, firstColor, paths, options), points = [];
            for (var i = 0; i < flat.length; i += 2) points.push({x: flat[i], y: flat[i + 1]});
            return points;
        };

        images.pixelBuffer = function (img, rect) {
            var resolved = resolvePixelImage(img, "images.pixelBuffer");
            var image = resolved.img;
            var region;
            try {
                region = resolvePixelRegion(rect, image, "images.pixelBuffer");
            } catch (e) {
                releasePixelImage(resolved);
                throw e;
            }
            var pixelBuffer;
            try {
                pixelBuffer = image.getPixelBuffer(region[0], region[1], region[2], region[3]);
            } catch (e) {
                releasePixelImage(resolved);
                throw e;
            }
            // 元数据一次取出缓存到 JS 局部变量：JS 循环里每像素再跨一次 Java 取 rowStride 会把
            // 「零拷贝」这点收益吃回去（报告 §1.3：java.* 兼容层调用 6.3 µs/次）。
            var rowStride = pixelBuffer.getRowStride();
            var pixelStride = pixelBuffer.getPixelStride();
            var formatName = pixelBuffer.getFormatName();
            var formatCode = pixelBuffer.getFormat();
            var byteLength = pixelBuffer.getLength();
            var isCopy = pixelBuffer.isCopy();
            // Bitmap/Mat 后端是拷贝：视图不依赖来源图片，路径输入可以立刻回收，避免泄漏。
            if (isCopy) {
                releasePixelImage(resolved);
            }
            var result = {
                buffer: pixelBuffer.getBuffer(),
                width: region[2],
                height: region[3],
                rowStride: rowStride,
                pixelStride: pixelStride,
                format: formatName,
                formatCode: formatCode,
                byteLength: byteLength,
                byteWidth: region[2] * pixelStride,
                isCopy: isCopy,
                offsetOf: function (x, y) {
                    return y * rowStride + x * pixelStride;
                },
                pixelAt: function (x, y) {
                    return pixelBuffer.pixel(Number(x), Number(y));
                },
                release: function () {
                    pixelBuffer.release();
                    releasePixelImage(resolved);
                },
                toString: function () {
                    return "PixelBuffer(" + result.width + "x" + result.height
                        + ", rowStride=" + rowStride + ", pixelStride=" + pixelStride
                        + ", format=" + formatName + ", isCopy=" + isCopy + ")";
                },
                __pixelBuffer__: pixelBuffer
            };
            return result;
        };

        /**
         * 读像素（返回 { data: int[] ARGB, width, height }）。
         *
         * 三引擎找色实测（2026-11-15）发现的老问题：captureScreen / clip 出来的图是
         * NativeFrame / MediaImage 后端，getBitmap() 拿不到像素，于是直接抛错。
         * 现在优先走 ImageWrapper.readPixels（MediaImage 后端零拷贝，按 rowStride 逐行读，
         * 不再整帧转 Bitmap/PNG）；只有拿不到像素时才退回 dev-1604 的「PNG 编码 -> 解码」兜底。
         *
         * 兼容旧签名 readPixels(path)；也接受 ImageWrapper，并可传第二参数 rect。
         * 想做逐像素循环请用 images.pixelBuffer（更省）。
         */
        images.readPixels = function (img, rect) {
            var resolved = resolvePixelImage(img, "images.readPixels");
            var image = resolved.img;
            var region;
            try {
                region = resolvePixelRegion(rect, image, "images.readPixels");
            } catch (e) {
                releasePixelImage(resolved);
                throw e;
            }
            var data = null;
            var cause = null;
            try {
                if (typeof image.readPixels === "function") {
                    data = image.readPixels(region[0], region[1], region[2], region[3]);
                }
            } catch (e) {
                data = null;
                cause = e;
            }
            if (data === null || data === undefined) {
                // 最后兜底（dev-1604）：PNG 编码 -> BitmapFactory 解码 -> getPixels。
                var bitmap = images.__bitmapFromImage(image);
                if (bitmap !== null && bitmap !== undefined) {
                    var pixels = util.java.array("int", region[2] * region[3]);
                    bitmap.getPixels(pixels, 0, region[2], region[0], region[1], region[2], region[3]);
                    try { bitmap.recycle(); } catch (e2) { }
                    data = pixels;
                }
            }
            releasePixelImage(resolved);
            if (data === null || data === undefined) {
                throw cause || new Error("readPixels: 无法从该图取得像素（后端既无 pixelBuffer 也无法编码）");
            }
            return {
                data: data,
                width: region[2],
                height: region[3]
            };
        };


        /**
         * 零拷贝截屏（MediaImage / ImageReader 后端，自研扩展 API，报告 §3 P0-1）。
         *
         * 返回 ImageWrapper，像素用 images.pixelBuffer(img) 直接取（isCopy=false、rowStride 来自
         * ImageReader 的 planes[0]），不经过 Bitmap / PNG 往返。
         *
         * <b>帧归截图会话所有</b>：本包装是「借用」语义，不会 Image.close()；下一次
         * images.captureScreen()/captureScreenPlane() 会把这个帧关掉，那时旧的 pixelBuffer 视图
         * 会抛「截图帧已失效」而不是读到已释放内存 ⇒ **一次只持有一帧**，用完请 img.recycle()。
         *
         * 只适用于 MediaProjection 截图通道；无障碍截图 / 共享截图 / 隔离进程没有 ImageReader 帧，
         * 会明确报错（此时请用 images.captureScreen()，它给的是 Bitmap 后端）。
         *
         * @param options 可选 { fresh: true 等最新帧, timeout: 毫秒 }
         */
        images.captureScreenPlane = function (options) {
            options = options || {};
            var rawImage;
            try {
                rawImage = (options.fresh === undefined && options.timeout === undefined)
                    ? javaImages.captureScreenRaw()
                    : javaImages.captureScreenRaw(options.fresh === true, Number(options.timeout));
            } catch (e) {
                throw new Error("captureScreenPlane: 当前截图通道没有 ImageReader 原始帧（需要用录屏授权后的普通截图；"
                    + "无障碍/共享截图请改用 images.captureScreen()）：" + (e && e.message ? e.message : e));
            }
            if (rawImage === null || rawImage === undefined) {
                throw new Error("captureScreenPlane: 截图通道没有返回 ImageReader 帧");
            }
            return com.stardust.autojs.core.image.ImageWrapper.ofBorrowedImagePlane(rawImage);
        };

        /** 把只有 NativeFrame 后端的图变成 Bitmap：PNG 编码 -> BitmapFactory 解码。 */
        images.__bitmapFromImage = function (img) {
            try {
                var bytes = images.toBytes(img, "png", 100);
                if (bytes == null) return null;
                var BitmapFactory = android.graphics.BitmapFactory;
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            } catch (e) {
                return null;
            }
        }

        images.matToImage = function (img) {
            initIfNeeded();
            return Image.ofMat(img);
        }






        function toPointArray(points) {
            var arr = [];
            for (var i = 0; i < points.length; i++) {
                arr.push(points[i]);
            }
            return arr;
        }

        function buildRegion(region, img) {
            if (region == undefined) {
                region = [];
            }
            var x = region[0] === undefined ? 0 : region[0];
            var y = region[1] === undefined ? 0 : region[1];
            var width = region[2] === undefined ? img.getWidth() - x : region[2];
            var height = region[3] === undefined ? (img.getHeight() - y) : region[3];
            var r = new org.opencv.core.Rect(x, y, width, height);
            if (x < 0 || y < 0 || x + width > img.width || y + height > img.height) {
                throw new Error("out of region: region = [" + [x, y, width, height] + "], image.size = [" + [img.width, img.height] + "]");
            }
            return r;
        }

        function templateThreshold(value, fallback, name) {
            value = value === undefined ? fallback : Number(value);
            if (!isFinite(value)) {
                throw new TypeError(name + " must be a finite number");
            }
            if (value < 0 || value > 1) {
                throw new RangeError(name + " must be between 0 and 1");
            }
            return value;
        }

        function parseColor(color) {
            if (typeof (color) == 'string') {
                color = colors.parseColor(color);
            }
            return color;
        }

        function newSize(size) {
            if (!Array.isArray(size)) {
                size = [size, size];
            }
            if (size.length == 1) {
                size = [size[0], size[0]];
            }
            return new Size(size[0], size[1]);
        }

        function initIfNeeded() {
            javaImages.initOpenCvIfNeeded();
        }

        scope.__asGlobal__(images, ['requestScreenCapture', 'captureScreen', 'findImage', 'findImageInRegion', 'findColor', 'findColorInRegion', 'findColorEquals', 'findMultiColors']);

        scope.colors = colors;

        require('sift-api')(images, scope, javaImages);
        return images;
    }
}
