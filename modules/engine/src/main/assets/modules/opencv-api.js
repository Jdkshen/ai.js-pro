// Shared opencv4nodejs-style API. Loading this module does not load an OpenCV native library.
(function (scope) {
    'use strict';
    function install(g) {
        var node = !!g.__ajsBuiltinModules, quick = !node && g.Java && typeof g.Java.type === 'function';
        var bridge, slice = Array.prototype.slice;
        function api() {
            if (bridge) return bridge;
            var name = 'com.stardust.autojs.runtime.api.OpenCvJs';
            var host = node ? g.$autojs.java.findClass(name) : quick ? g.Java.type(name)
                : g.Packages.com.stardust.autojs.runtime.api.OpenCvJs;
            host.initialize();
            bridge = host;
            return host;
        }

        // Numeric constants from the bundled OpenCV Java SDK. CV_*Cn remains
        // encoded as in OpenCV 4 for projects storing the type in scripts/files.
        var cv = {
            CV_8U: 0, CV_8S: 1, CV_16U: 2, CV_16S: 3, CV_32S: 4, CV_32F: 5, CV_64F: 6, ADAPTIVE_THRESH_GAUSSIAN_C: 1,
            ADAPTIVE_THRESH_MEAN_C: 0, BORDER_CONSTANT: 0, BORDER_DEFAULT: 4, BORDER_ISOLATED: 16,
            BORDER_REFLECT: 2, BORDER_REFLECT_101: 4, BORDER_REPLICATE: 1, BORDER_TRANSPARENT: 5, BORDER_WRAP: 3,
            CC_STAT_AREA: 4, CC_STAT_HEIGHT: 3, CC_STAT_LEFT: 0, CC_STAT_MAX: 5, CC_STAT_TOP: 1, CC_STAT_WIDTH: 2,
            CHAIN_APPROX_NONE: 1, CHAIN_APPROX_SIMPLE: 2, CHAIN_APPROX_TC89_KCOS: 4, CHAIN_APPROX_TC89_L1: 3,
            COLOR_BGR2BGR555: 22, COLOR_BGR2BGR565: 12, COLOR_BGR2BGRA: 0, COLOR_BGR2GRAY: 6, COLOR_BGR2HLS: 52,
            COLOR_BGR2HLS_FULL: 68, COLOR_BGR2HSV: 40, COLOR_BGR2HSV_FULL: 66, COLOR_BGR2Lab: 44, COLOR_BGR2Luv: 50,
            COLOR_BGR2RGB: 4, COLOR_BGR2RGBA: 2, COLOR_BGR2XYZ: 32, COLOR_BGR2YCrCb: 36, COLOR_BGR2YUV: 82,
            COLOR_BGR2YUV_I420: 128, COLOR_BGR2YUV_IYUV: 128, COLOR_BGR2YUV_YV12: 132, COLOR_BGR5552BGR: 24,
            COLOR_BGR5552BGRA: 28, COLOR_BGR5552GRAY: 31, COLOR_BGR5552RGB: 25, COLOR_BGR5552RGBA: 29,
            COLOR_BGR5652BGR: 14, COLOR_BGR5652BGRA: 18, COLOR_BGR5652GRAY: 21, COLOR_BGR5652RGB: 15,
            COLOR_BGR5652RGBA: 19, COLOR_BGRA2BGR: 1, COLOR_BGRA2BGR555: 26, COLOR_BGRA2BGR565: 16,
            COLOR_BGRA2GRAY: 10, COLOR_BGRA2RGB: 3, COLOR_BGRA2RGBA: 5, COLOR_BGRA2YUV_I420: 130, COLOR_BGRA2YUV_IYUV: 130,
            COLOR_BGRA2YUV_YV12: 134, COLOR_BayerBG2BGR: 46, COLOR_BayerBG2BGR_EA: 135, COLOR_BayerBG2BGR_VNG: 62,
            COLOR_BayerBG2GRAY: 86, COLOR_BayerBG2RGB: 48, COLOR_BayerBG2RGB_EA: 137, COLOR_BayerBG2RGB_VNG: 64,
            COLOR_BayerGB2BGR: 47, COLOR_BayerGB2BGR_EA: 136, COLOR_BayerGB2BGR_VNG: 63, COLOR_BayerGB2GRAY: 87,
            COLOR_BayerGB2RGB: 49, COLOR_BayerGB2RGB_EA: 138, COLOR_BayerGB2RGB_VNG: 65, COLOR_BayerGR2BGR: 49,
            COLOR_BayerGR2BGR_EA: 138, COLOR_BayerGR2BGR_VNG: 65, COLOR_BayerGR2GRAY: 89, COLOR_BayerGR2RGB: 47,
            COLOR_BayerGR2RGB_EA: 136, COLOR_BayerGR2RGB_VNG: 63, COLOR_BayerRG2BGR: 48, COLOR_BayerRG2BGR_EA: 137,
            COLOR_BayerRG2BGR_VNG: 64, COLOR_BayerRG2GRAY: 88, COLOR_BayerRG2RGB: 46, COLOR_BayerRG2RGB_EA: 135,
            COLOR_BayerRG2RGB_VNG: 62, COLOR_COLORCVT_MAX: 155, COLOR_GRAY2BGR: 8, COLOR_GRAY2BGR555: 30,
            COLOR_GRAY2BGR565: 20, COLOR_GRAY2BGRA: 9, COLOR_GRAY2RGB: 8, COLOR_GRAY2RGBA: 9, COLOR_HLS2BGR: 60,
            COLOR_HLS2BGR_FULL: 72, COLOR_HLS2RGB: 61, COLOR_HLS2RGB_FULL: 73, COLOR_HSV2BGR: 54, COLOR_HSV2BGR_FULL: 70,
            COLOR_HSV2RGB: 55, COLOR_HSV2RGB_FULL: 71, COLOR_LBGR2Lab: 74, COLOR_LBGR2Luv: 76, COLOR_LRGB2Lab: 75,
            COLOR_LRGB2Luv: 77, COLOR_Lab2BGR: 56, COLOR_Lab2LBGR: 78, COLOR_Lab2LRGB: 79, COLOR_Lab2RGB: 57,
            COLOR_Luv2BGR: 58, COLOR_Luv2LBGR: 80, COLOR_Luv2LRGB: 81, COLOR_Luv2RGB: 59, COLOR_RGB2BGR: 4,
            COLOR_RGB2BGR555: 23, COLOR_RGB2BGR565: 13, COLOR_RGB2BGRA: 2, COLOR_RGB2GRAY: 7, COLOR_RGB2HLS: 53,
            COLOR_RGB2HLS_FULL: 69, COLOR_RGB2HSV: 41, COLOR_RGB2HSV_FULL: 67, COLOR_RGB2Lab: 45, COLOR_RGB2Luv: 51,
            COLOR_RGB2RGBA: 0, COLOR_RGB2XYZ: 33, COLOR_RGB2YCrCb: 37, COLOR_RGB2YUV: 83, COLOR_RGB2YUV_I420: 127,
            COLOR_RGB2YUV_IYUV: 127, COLOR_RGB2YUV_YV12: 131, COLOR_RGBA2BGR: 3, COLOR_RGBA2BGR555: 27,
            COLOR_RGBA2BGR565: 17, COLOR_RGBA2BGRA: 5, COLOR_RGBA2GRAY: 11, COLOR_RGBA2RGB: 1, COLOR_RGBA2YUV_I420: 129,
            COLOR_RGBA2YUV_IYUV: 129, COLOR_RGBA2YUV_YV12: 133, COLOR_RGBA2mRGBA: 125, COLOR_XYZ2BGR: 34,
            COLOR_XYZ2RGB: 35, COLOR_YCrCb2BGR: 38, COLOR_YCrCb2RGB: 39, COLOR_YUV2BGR: 84, COLOR_YUV2BGRA_I420: 105,
            COLOR_YUV2BGRA_IYUV: 105, COLOR_YUV2BGRA_NV12: 95, COLOR_YUV2BGRA_NV21: 97, COLOR_YUV2BGRA_UYNV: 112,
            COLOR_YUV2BGRA_UYVY: 112, COLOR_YUV2BGRA_Y422: 112, COLOR_YUV2BGRA_YUNV: 120, COLOR_YUV2BGRA_YUY2: 120,
            COLOR_YUV2BGRA_YUYV: 120, COLOR_YUV2BGRA_YV12: 103, COLOR_YUV2BGRA_YVYU: 122, COLOR_YUV2BGR_I420: 101,
            COLOR_YUV2BGR_IYUV: 101, COLOR_YUV2BGR_NV12: 91, COLOR_YUV2BGR_NV21: 93, COLOR_YUV2BGR_UYNV: 108,
            COLOR_YUV2BGR_UYVY: 108, COLOR_YUV2BGR_Y422: 108, COLOR_YUV2BGR_YUNV: 116, COLOR_YUV2BGR_YUY2: 116,
            COLOR_YUV2BGR_YUYV: 116, COLOR_YUV2BGR_YV12: 99, COLOR_YUV2BGR_YVYU: 118, COLOR_YUV2GRAY_420: 106,
            COLOR_YUV2GRAY_I420: 106, COLOR_YUV2GRAY_IYUV: 106, COLOR_YUV2GRAY_NV12: 106, COLOR_YUV2GRAY_NV21: 106,
            COLOR_YUV2GRAY_UYNV: 123, COLOR_YUV2GRAY_UYVY: 123, COLOR_YUV2GRAY_Y422: 123, COLOR_YUV2GRAY_YUNV: 124,
            COLOR_YUV2GRAY_YUY2: 124, COLOR_YUV2GRAY_YUYV: 124, COLOR_YUV2GRAY_YV12: 106, COLOR_YUV2GRAY_YVYU: 124,
            COLOR_YUV2RGB: 85, COLOR_YUV2RGBA_I420: 104, COLOR_YUV2RGBA_IYUV: 104, COLOR_YUV2RGBA_NV12: 94,
            COLOR_YUV2RGBA_NV21: 96, COLOR_YUV2RGBA_UYNV: 111, COLOR_YUV2RGBA_UYVY: 111, COLOR_YUV2RGBA_Y422: 111,
            COLOR_YUV2RGBA_YUNV: 119, COLOR_YUV2RGBA_YUY2: 119, COLOR_YUV2RGBA_YUYV: 119, COLOR_YUV2RGBA_YV12: 102,
            COLOR_YUV2RGBA_YVYU: 121, COLOR_YUV2RGB_I420: 100, COLOR_YUV2RGB_IYUV: 100, COLOR_YUV2RGB_NV12: 90,
            COLOR_YUV2RGB_NV21: 92, COLOR_YUV2RGB_UYNV: 107, COLOR_YUV2RGB_UYVY: 107, COLOR_YUV2RGB_Y422: 107,
            COLOR_YUV2RGB_YUNV: 115, COLOR_YUV2RGB_YUY2: 115, COLOR_YUV2RGB_YUYV: 115, COLOR_YUV2RGB_YV12: 98,
            COLOR_YUV2RGB_YVYU: 117, COLOR_YUV420p2BGR: 99, COLOR_YUV420p2BGRA: 103, COLOR_YUV420p2GRAY: 106,
            COLOR_YUV420p2RGB: 98, COLOR_YUV420p2RGBA: 102, COLOR_YUV420sp2BGR: 93, COLOR_YUV420sp2BGRA: 97,
            COLOR_YUV420sp2GRAY: 106, COLOR_YUV420sp2RGB: 92, COLOR_YUV420sp2RGBA: 96, COLOR_mRGBA2RGBA: 126,
            COLORMAP_AUTUMN: 0, COLORMAP_BONE: 1, COLORMAP_JET: 2, COLORMAP_WINTER: 3, COLORMAP_RAINBOW: 4,
            COLORMAP_OCEAN: 5, COLORMAP_SUMMER: 6, COLORMAP_SPRING: 7, COLORMAP_COOL: 8, COLORMAP_HSV: 9,
            COLORMAP_PINK: 10, COLORMAP_HOT: 11, COLORMAP_PARULA: 12, DCT_INVERSE: 1, DCT_ROWS: 4,
            DFT_COMPLEX_OUTPUT: 16, DFT_INVERSE: 1, DFT_REAL_OUTPUT: 32, DFT_ROWS: 4, DFT_SCALE: 2,
            DIST_C: 3, DIST_FAIR: 5, DIST_HUBER: 7, DIST_L1: 1, DIST_L12: 4, DIST_L2: 2, DIST_LABEL_CCOMP: 0,
            DIST_LABEL_PIXEL: 1, DIST_MASK_3: 3, DIST_MASK_5: 5, DIST_MASK_PRECISE: 0, DIST_USER: -1,
            DIST_WELSCH: 6, FILLED: -1, FLOODFILL_FIXED_RANGE: 65536, FLOODFILL_MASK_ONLY: 131072,
            FM_7POINT: 1, FM_8POINT: 2, FM_LMEDS: 4, FM_RANSAC: 8, FONT_HERSHEY_COMPLEX: 3, FONT_HERSHEY_COMPLEX_SMALL: 5,
            FONT_HERSHEY_DUPLEX: 2, FONT_HERSHEY_PLAIN: 1, FONT_HERSHEY_SCRIPT_COMPLEX: 7, FONT_HERSHEY_SCRIPT_SIMPLEX: 6,
            FONT_HERSHEY_SIMPLEX: 0, FONT_HERSHEY_TRIPLEX: 4, FONT_ITALIC: 16, GC_BGD: 0, GC_EVAL: 2,
            GC_FGD: 1, GC_INIT_WITH_MASK: 1, GC_INIT_WITH_RECT: 0, GC_PR_BGD: 2, GC_PR_FGD: 3, HISTCMP_BHATTACHARYYA: 3,
            HISTCMP_CHISQR: 1, HISTCMP_CHISQR_ALT: 4, HISTCMP_CORREL: 0, HISTCMP_HELLINGER: 3, HISTCMP_INTERSECT: 2,
            HISTCMP_KL_DIV: 5, HOUGH_GRADIENT: 3, HOUGH_MULTI_SCALE: 2, HOUGH_PROBABILISTIC: 1, HOUGH_STANDARD: 0,
            INTER_AREA: 3, INTER_CUBIC: 2, INTER_LANCZOS4: 4, INTER_LINEAR: 1, INTER_MAX: 7, INTER_NEAREST: 0,
            KMEANS_PP_CENTERS: 2, KMEANS_RANDOM_CENTERS: 0, KMEANS_USE_INITIAL_LABELS: 1, LINE_4: 4,
            LINE_8: 8, LINE_AA: 16, LMEDS: 4, MORPH_BLACKHAT: 6, MORPH_CLOSE: 3, MORPH_CROSS: 1, MORPH_DILATE: 1,
            MORPH_ELLIPSE: 2, MORPH_ERODE: 0, MORPH_GRADIENT: 4, MORPH_HITMISS: 7, MORPH_OPEN: 2, MORPH_RECT: 0,
            MORPH_TOPHAT: 5, NORM_HAMMING: 6, NORM_HAMMING2: 7, NORM_INF: 1, NORM_L1: 2, NORM_L2: 4,
            NORM_L2SQR: 5, NORM_MINMAX: 32, NORM_RELATIVE: 8, RANSAC: 8, RETR_CCOMP: 2, RETR_EXTERNAL: 0,
            RETR_FLOODFILL: 4, RETR_LIST: 1, RETR_TREE: 3, RHO: 16, ROTATE_180: 1, ROTATE_90_CLOCKWISE: 0,
            ROTATE_90_COUNTERCLOCKWISE: 2, SOLVEPNP_AP3P: 3, SOLVEPNP_EPNP: 1, SOLVEPNP_ITERATIVE: 0,
            SOLVEPNP_MAX_COUNT: 7, SOLVEPNP_P3P: 2, THRESH_BINARY: 0, THRESH_BINARY_INV: 1, THRESH_MASK: 7,
            THRESH_OTSU: 8, THRESH_TOZERO: 3, THRESH_TOZERO_INV: 4, THRESH_TRIANGLE: 16, THRESH_TRUNC: 2,
            TM_CCOEFF: 4, TM_CCOEFF_NORMED: 5, TM_CCORR: 2, TM_CCORR_NORMED: 3, TM_SQDIFF: 0, TM_SQDIFF_NORMED: 1,
            WARP_FILL_OUTLIERS: 8, WARP_INVERSE_MAP: 16, IMREAD_UNCHANGED: -1, IMREAD_GRAYSCALE: 0,
            IMREAD_COLOR: 1, IMREAD_ANYDEPTH: 2, IMREAD_ANYCOLOR: 4, IMREAD_LOAD_GDAL: 8, IMWRITE_JPEG_QUALITY: 1,
            IMWRITE_JPEG_PROGRESSIVE: 2, IMWRITE_JPEG_OPTIMIZE: 3, IMWRITE_JPEG_RST_INTERVAL: 4, IMWRITE_JPEG_LUMA_QUALITY: 5,
            IMWRITE_JPEG_CHROMA_QUALITY: 6, IMWRITE_PNG_COMPRESSION: 16, IMWRITE_PNG_STRATEGY: 17,
            IMWRITE_PNG_BILEVEL: 18, IMWRITE_PXM_BINARY: 32, IMWRITE_WEBP_QUALITY: 64, IMWRITE_PNG_STRATEGY_DEFAULT: 0,
            IMWRITE_PNG_STRATEGY_FILTERED: 1, IMWRITE_PNG_STRATEGY_HUFFMAN_ONLY: 2, IMWRITE_PNG_STRATEGY_RLE: 3,
            IMWRITE_PNG_STRATEGY_FIXED: 4, IMREAD_REDUCED_GRAYSCALE_2: 16, IMREAD_REDUCED_COLOR_2: 17,
            IMREAD_REDUCED_GRAYSCALE_4: 32, IMREAD_REDUCED_COLOR_4: 33, IMREAD_REDUCED_GRAYSCALE_8: 64,
            IMREAD_REDUCED_COLOR_8: 65, IMREAD_IGNORE_ORIENTATION: 128, IMWRITE_PAM_TUPLETYPE: 128,
            IMWRITE_PAM_FORMAT_NULL: 0, IMWRITE_PAM_FORMAT_BLACKANDWHITE: 1, IMWRITE_PAM_FORMAT_GRAYSCALE: 2,
            IMWRITE_PAM_FORMAT_GRAYSCALE_ALPHA: 3, IMWRITE_PAM_FORMAT_RGB: 4, IMWRITE_PAM_FORMAT_RGB_ALPHA: 5,
            BORDER_REFLECT101: 4, NORM_TYPE_MASK: 7, IMREAD_COLOR_BGR: 1, IMREAD_COLOR_RGB: 256, COLOR_RGB2YUV_UYVY: 143,
            COLOR_BGR2YUV_UYVY: 144, COLOR_RGB2YUV_Y422: 143, COLOR_BGR2YUV_Y422: 144, COLOR_RGB2YUV_UYNV: 143,
            COLOR_BGR2YUV_UYNV: 144, COLOR_RGBA2YUV_UYVY: 145, COLOR_BGRA2YUV_UYVY: 146, COLOR_RGBA2YUV_Y422: 145,
            COLOR_BGRA2YUV_Y422: 146, COLOR_RGBA2YUV_UYNV: 145, COLOR_BGRA2YUV_UYNV: 146, COLOR_RGB2YUV_YUY2: 147,
            COLOR_BGR2YUV_YUY2: 148, COLOR_RGB2YUV_YVYU: 149, COLOR_BGR2YUV_YVYU: 150, COLOR_RGB2YUV_YUYV: 147,
            COLOR_BGR2YUV_YUYV: 148, COLOR_RGB2YUV_YUNV: 147, COLOR_BGR2YUV_YUNV: 148, COLOR_RGBA2YUV_YUY2: 151,
            COLOR_BGRA2YUV_YUY2: 152, COLOR_RGBA2YUV_YVYU: 153, COLOR_BGRA2YUV_YVYU: 154, COLOR_RGBA2YUV_YUYV: 151,
            COLOR_BGRA2YUV_YUYV: 152, COLOR_RGBA2YUV_YUNV: 151, COLOR_BGRA2YUV_YUNV: 152, INTER_LINEAR_EXACT: 5,
            INTER_NEAREST_EXACT: 6, INTER_BITS: 5, INTER_BITS2: 10, INTER_TAB_SIZE: 32, INTER_TAB_SIZE2: 1024,
            MORPH_DIAMOND: 3, THRESH_DRYRUN: 128, CV_CONTOURS_MATCH_I1: 1, CV_CONTOURS_MATCH_I2: 2,
            CV_CONTOURS_MATCH_I3: 3, NORM_const_MASK: 7,
            // API/backend IDs do not imply the Android build includes that driver.
            CALIB_CB_ADAPTIVE_THRESH: 1, CALIB_CB_ASYMMETRIC_GRID: 2, CALIB_CB_CLUSTERING: 4,
            CALIB_CB_FAST_CHECK: 8, CALIB_CB_FILTER_QUADS: 4, CALIB_CB_NORMALIZE_IMAGE: 2,
            CALIB_CB_SYMMETRIC_GRID: 1, CALIB_FIX_ASPECT_RATIO: 2, CALIB_FIX_FOCAL_LENGTH: 16,
            CALIB_FIX_INTRINSIC: 256, CALIB_FIX_K1: 32, CALIB_FIX_K2: 64,
            CALIB_FIX_K3: 128, CALIB_FIX_K4: 2048, CALIB_FIX_K5: 4096,
            CALIB_FIX_K6: 8192, CALIB_FIX_PRINCIPAL_POINT: 4, CALIB_FIX_S1_S2_S3_S4: 65536,
            CALIB_FIX_TANGENT_DIST: 2097152, CALIB_FIX_TAUX_TAUY: 524288, CALIB_RATIONAL_MODEL: 16384,
            CALIB_SAME_FOCAL_LENGTH: 512, CALIB_THIN_PRISM_MODEL: 32768, CALIB_TILTED_MODEL: 262144,
            CALIB_USE_INTRINSIC_GUESS: 1, CALIB_USE_LU: 131072, CALIB_USE_QR: 1048576,
            CALIB_ZERO_DISPARITY: 1024, CALIB_ZERO_TANGENT_DIST: 8, CAP_ANDROID: 1000,
            CAP_ANY: 0, CAP_ARAVIS: 2100, CAP_AVFOUNDATION: 1200,
            CAP_CMU1394: 300, CAP_DC1394: 300, CAP_DSHOW: 700,
            CAP_FFMPEG: 1900, CAP_FIREWIRE: 300, CAP_GIGANETIX: 1300,
            CAP_GPHOTO2: 1700, CAP_GSTREAMER: 1800, CAP_IEEE1394: 300,
            CAP_IMAGES: 2000, CAP_INTELPERC: 1500, CAP_MODE_BGR: 0,
            CAP_MODE_GRAY: 2, CAP_MODE_RGB: 1, CAP_MODE_YUYV: 3,
            CAP_MSMF: 1400, CAP_OPENNI: 900, CAP_OPENNI2: 1600,
            CAP_OPENNI2_ASUS: 1610, CAP_OPENNI_ASUS: 910, CAP_PROP_AUTOFOCUS: 39,
            CAP_PROP_AUTO_EXPOSURE: 21, CAP_PROP_BACKLIGHT: 32, CAP_PROP_BRIGHTNESS: 10,
            CAP_PROP_BUFFERSIZE: 38, CAP_PROP_CONTRAST: 11, CAP_PROP_CONVERT_RGB: 16,
            CAP_PROP_EXPOSURE: 15, CAP_PROP_FOCUS: 28, CAP_PROP_FORMAT: 8,
            CAP_PROP_FOURCC: 6, CAP_PROP_FPS: 5, CAP_PROP_FRAME_COUNT: 7,
            CAP_PROP_FRAME_HEIGHT: 4, CAP_PROP_FRAME_WIDTH: 3, CAP_PROP_GAIN: 14,
            CAP_PROP_GAMMA: 22, CAP_PROP_GUID: 29, CAP_PROP_HUE: 13,
            CAP_PROP_IRIS: 36, CAP_PROP_ISO_SPEED: 30, CAP_PROP_MODE: 9,
            CAP_PROP_MONOCHROME: 19, CAP_PROP_PAN: 33, CAP_PROP_POS_AVI_RATIO: 2,
            CAP_PROP_POS_FRAMES: 1, CAP_PROP_POS_MSEC: 0, CAP_PROP_RECTIFICATION: 18,
            CAP_PROP_ROLL: 35, CAP_PROP_SATURATION: 12, CAP_PROP_SETTINGS: 37,
            CAP_PROP_SHARPNESS: 20, CAP_PROP_TEMPERATURE: 23, CAP_PROP_TILT: 34,
            CAP_PROP_TRIGGER: 24, CAP_PROP_TRIGGER_DELAY: 25, CAP_PROP_WHITE_BALANCE_BLUE_U: 17,
            CAP_PROP_WHITE_BALANCE_RED_V: 26, CAP_PROP_ZOOM: 27, CAP_PVAPI: 800,
            CAP_QT: 500, CAP_UNICAP: 600, CAP_V4L: 200,
            CAP_V4L2: 200, CAP_VFW: 200, CAP_WINRT: 1410,
            CAP_XIAPI: 1100, MIXED_CLONE: 2, MONOCHROME_TRANSFER: 3,
            NORMAL_CLONE: 1, VIDEOWRITER_PROP_FRAMEBYTES: 2, VIDEOWRITER_PROP_NSTRIPES: 3,
            VIDEOWRITER_PROP_QUALITY: 1, INPAINT_NS: 0, INPAINT_TELEA: 1,
            CAP_OPENCV_MJPEG: 2200, CAP_PROP_BACKEND: 42
        };
        ['8U','8S','16U','16S','32S','32F','64F'].forEach(function (depth, index) {
            for (var i=1; i<=4; i++) cv['CV_' + depth + 'C' + i] = index + (i-1)*8;
        });
        cv.version = {major: 5, minor: 0};
        cv.xmodules = {dnn: true, face: false, tracking: true, text: false, xfeatures2d: false, ximgproc: false};
        cv.termCriteria = {COUNT: 1, MAX_ITER: 1, EPS: 2};
        function choose(value, fallback) { return value === undefined ? fallback : value; }
        function num(x) {
            if (typeof x !== 'number' || !isFinite(x)) throw new TypeError('OpenCV 需要有限数字');
            return x;
        }
        function int(x) {
            if (Math.floor(num(x)) !== x || x < -2147483648 || x > 2147483647)
                throw new RangeError('OpenCV 需要 32 位整数');
            return x;
        }
        function index(x, length) {
            if (int(x) < 0 || x >= length) throw new RangeError('OpenCV 索引越界');
            return x;
        }
        function parse(s) { return JSON.parse(String(s)); }
        function list(v) {
            if (Array.isArray(v)) return v.map(num);
            if (v instanceof Vec || v instanceof Point) return v._values;
            return [num(v)];
        }
        function xy(v) { return [num(v.x),num(v.y)]; }
        function wh(v) { return [int(v.width),int(v.height)]; }
        function anchor(v) { return v ? xy(v) : [-1,-1]; }
        function color(v) { return list(choose(v,[255,255,255,255])); }
        function Point() {}
        function Vec() {}
        function vector(Parent, names) {
            function Value() {
                var values = Array.isArray(arguments[0]) ? arguments[0] : arguments;
                if (values.length !== names.length) throw new TypeError('Expected ' + names.length + ' values');
                var items = slice.call(values).map(num);
                Object.defineProperty(this, '_values', {value: items});
                for (var i=0; i<names.length; i++) Object.defineProperty(this,names[i],{value:items[i],enumerable:true});
            }
            Value.prototype = Object.create(Parent.prototype);
            Value.prototype.constructor = Value;
            return Value;
        }
        cv.Point = Point;
        cv.Vec = Vec;
        cv.Point2 = vector(Point,'xy'); cv.Point3 = vector(Point,'xyz');
        cv.Vec2 = vector(Vec,'xy'); cv.Vec3 = vector(Vec,'xyz'); cv.Vec4 = vector(Vec,'wxyz');
        cv.Vec6 = vector(Vec,'uvwxyz');
        [Point, Vec].forEach(function (Base) {
            var proto = Base.prototype;
            proto.at = function (i) { return this._values[index(i,this._values.length)]; };
            proto.norm = function () { return Math.sqrt(this._values.reduce(function (s,x) { return s+x*x; },0)); };
            function binary(fn) {
                return function (v) {
                    var values = typeof v === 'number' ? null : list(v);
                    if (values && values.length !== this._values.length) throw new TypeError('向量维度不同');
                    return new this.constructor(this._values.map(function (x,i) { return fn(x,values ? values[i] : v); }));
                };
            }
            proto.add = binary(function (x,y) {return x+y;});
            proto.sub = binary(function (x,y) {return x-y;});
            proto.mul = binary(function (x,y) {return x*y;});
            proto.div = binary(function (x,y) {return x/y;});
            if (Base === Vec) {
                proto.absdiff = binary(function (x,y) {return Math.abs(x-y);});
                proto.hDiv = proto.div; proto.hMul = proto.mul;
                proto.exp = function () {return new this.constructor(this._values.map(Math.exp));};
                proto.sqrt = function () {return new this.constructor(this._values.map(Math.sqrt));};
                proto.cross = function (b) {
                    return new cv.Vec3(this.y*b.z - this.z*b.y,this.z*b.x-this.x*b.z,this.x*b.y-this.y*b.x);
                };
            }
        });
        function asVec(v) { return v.length === 1 ? v[0] : new cv['Vec'+v.length](v); }
        cv.Size = function Size(w,h) {
            this.width = arguments.length ? num(w) : 0;
            this.height = arguments.length ? num(h) : 0;
        };
        cv.TermCriteria = function TermCriteria(type,count,eps) {
            if (!arguments.length) type=count=eps=0;
            this.type = int(type); this.maxCount = int(count); this.epsilon = num(eps);
        };
        cv.Rect = node && g.__ajsBuiltinModules['@autojs/opencv'] && g.__ajsBuiltinModules['@autojs/opencv'].Rect ||
            function Rect(x,y,w,h) {
                if (arguments.length === 0) x = y = w = h = 0;
                this.x = int(x); this.y = int(y); this.width = int(w); this.height = int(h);
            };
        function rect(x,y,w,h) { return new cv.Rect(Math.round(x),Math.round(y),Math.round(w),Math.round(h)); }
        cv.RotatedRect=function RotatedRect(center,size,angle) {
            this.center=center||new cv.Point2(0,0);
            this.size=size||new cv.Size();
            this.angle=num(choose(angle,0));
        };
        cv.RotatedRect.prototype.boundingRect=function () {
            var a=this.angle*Math.PI/180,s=Math.abs(Math.sin(a)),c=Math.abs(Math.cos(a));
            var dx=(this.size.width*c+this.size.height*s)/2,dy=(this.size.width*s+this.size.height*c)/2;
            var x=Math.floor(this.center.x-dx),y=Math.floor(this.center.y-dy);
            return rect(x,y,Math.ceil(this.center.x+dx)-x+1,Math.ceil(this.center.y+dy)-y+1);
        };
        var rp = cv.Rect.prototype;
        rp.and = function (v) {
            var x = Math.max(this.x,v.x), y = Math.max(this.y,v.y);
            var w = Math.min(this.x+this.width,v.x+v.width)-x, h = Math.min(this.y+this.height,v.y+v.height)-y;
            return w<=0 || h<=0 ? new cv.Rect() : rect(x,y,w,h);
        };
        rp.or = function (v) {
            var x = Math.min(this.x,v.x), y = Math.min(this.y,v.y);
            return rect(x,y,Math.max(this.x+this.width,v.x+v.width)-x,Math.max(this.y+this.height,v.y+v.height)-y);
        };
        rp.rescale = function (f) { return rect(this.x*f,this.y*f,this.width*f,this.height*f); };
        rp.toSquare = function () {
            var w = Math.max(this.width,this.height);
            return rect(this.x+(this.width-w)/2,this.y+(this.height-w)/2,w,w);
        };
        rp.pad = function (f) {
            var w = typeof f === 'number' ? f*this.width : f.width, h = typeof f === 'number' ? f*this.height : f.height;
            return rect(this.x-w,this.y-h,this.width+2*w,this.height+2*h);
        };

        function file(path) {
            if (typeof path !== 'string' || !path || path.indexOf('\x00') >= 0) throw new TypeError('OpenCV 需要文件路径');
            if (path.indexOf('file://')===0) path = path.slice(7);
            if (path.charAt(0)==='/') return path;
            return String(node ? g.__ajsBuiltinModules.files.path(path) : g.files.path(path));
        }
        var alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
        function to64(buf) {
            if (node) return g.Buffer.from(buf).toString('base64');
            var str = '', n=buf.length;
            for (var i=0; i<n; i+=3) {
                var bits = ((buf[i]&255)<<16) | ((buf[i+1]&255)<<8) | (buf[i+2]&255);
                str += alphabet.charAt(bits>>18) + alphabet.charAt((bits>>12)&63)
                    + (i+1<n ? alphabet.charAt((bits>>6)&63) : '=') + (i+2<n ? alphabet.charAt(bits&63) : '=');
            }
            return str;
        }
        function from64(value) {
            value = String(value);
            if (node) return g.Buffer.from(value,'base64');
            var data = new Uint8Array(value.length/4*3 - (value.slice(-2)==='==' ? 2 : value.slice(-1)==='=' ? 1 : 0));
            for (var i=0, j=0; i<value.length; i+=4) {
                var bits = (alphabet.indexOf(value[i])<<18) | (alphabet.indexOf(value[i+1])<<12)
                    | (Math.max(0,alphabet.indexOf(value[i+2]))<<6) | Math.max(0,alphabet.indexOf(value[i+3]));
                data[j++] = bits>>16;
                if (j<data.length) data[j++] = (bits>>8)&255;
                if (j<data.length) data[j++] = bits&255;
            }
            return data;
        }
        function nativeMat(m) {
            if (!(m instanceof Mat)) throw new TypeError('OpenCV 需要 Mat');
            if (!m._mat) throw new Error('Mat 已释放');
            return m._mat;
        }
        function opt(m) { return m == null ? null : nativeMat(m); }
        function describe(m) {
            var fields = parse(api().info(nativeMat(m)));
            if (watchMat && !fields[7]) metrics.observe(nativeMat(m));
            m.rows=fields[0]; m.cols=fields[1]; m.depth=fields[2]; m.channels=fields[3];
            m.type=m.depth+8*(m.channels-1); m.dims=fields[4]; m.step=fields[5]; m.elemSize=fields[6]; m.empty=fields[7];
            m.sizes=m.dims===2 ? [m.rows,m.cols] : [];
            for (var i=0; i<m.dims && m.dims!==2; i++) m.sizes.push(Number(m._mat.size(i)));
            return m;
        }
        function wrap(raw) {
            var m=Object.create(Mat.prototype);
            Object.defineProperty(m,'_mat',{value:raw,writable:true});
            try {return describe(m);} catch (error) {raw.release(); throw error;}
        }
        function Mat(rows,cols,type,fill) {
            if (!(this instanceof Mat)) throw new TypeError('请用 new cv.Mat() 创建矩阵');
            if (!arguments.length) return wrap(api().create(0,0,0,'[0]'));
            if (Array.isArray(rows) && rows[0] instanceof Mat) {
                if (rows.length>4) throw new RangeError('Mat supports at most 4 planes');
                rows.forEach(nativeMat);
                return wrap(api().merge(nativeMat(rows[0]),opt(rows[1]),opt(rows[2]),opt(rows[3])));
            }
            var data=null, bytes=null;
            if (Array.isArray(rows)) {
                data=rows; type=cols; rows=data.length; cols=rows && data[0].length;
                if (!cols) throw new TypeError('Mat 需要非空二维或三维数组');
            } else if (rows && typeof rows==='object' && typeof rows.length==='number') {
                bytes=rows; rows=cols; cols=type; type=choose(fill,cv.CV_8UC1); fill=undefined;
            }
            var m = wrap(api().create(int(rows),int(cols),int(type),JSON.stringify(list(choose(fill,0)))));
            try {
                if (bytes) api().loadData(m._mat,to64(bytes));
                if (data) for (var r=0;r<rows;r++) {
                    if (!Array.isArray(data[r]) || data[r].length!==cols) throw new RangeError('Mat 数据行宽不一致');
                    var row=[];
                    for (var c=0;c<cols;c++) {
                        var pixel=list(data[r][c]);
                        if (pixel.length!==m.channels) throw new RangeError('Mat 数据通道数不一致');
                        Array.prototype.push.apply(row,pixel);
                    }
                    api().putValues(m._mat,r,0,JSON.stringify(row));
                }
                return m;
            } catch (e) {m.release();throw e;}
        }
        cv.Mat=Mat;
        var mp=Mat.prototype;
        Mat.eye=function (r,c,type) { return wrap(api().create(int(r),int(c),int(type),'eye')); };
        Mat.zeros=function (r,c,type) { return new Mat(r,c,type,0); };
        Mat.ones=function (r,c,type) { return new Mat(r,c,type,1); };
        mp.release=function () {
            if (this._mat) this._mat.release();
            this._mat=null; this.empty=true; this.rows=this.cols=0; this.sizes=[];
        };
        mp.getData=function () {return from64(api().data(nativeMat(this)));};
        mp.getDataAsArray=function () {
            var raw=this.getData(), buffer=new DataView(raw.buffer,raw.byteOffset||0,raw.byteLength);
            var getter=['getUint8','getInt8','getUint16','getInt16','getInt32','getFloat32','getFloat64'][this.depth];
            var out=[],offset=0;
            for (var r=0; r<this.rows; r++) {
                var row=[];
                for (var c=0; c<this.cols; c++) {
                    var values=[];
                    for (var n=0; n<this.channels; n++,offset+=this.elemSize/this.channels)
                        values.push(buffer[getter](offset,true));
                    row.push(values.length===1 ? values[0] : values);
                }
                out.push(row);
            }
            return out;
        };
        mp.atRaw=function (y,x) {
            var v=Array.isArray(y) ? parse(api().readAt(nativeMat(this),JSON.stringify(y.map(int))))
                : parse(api().readPixel(nativeMat(this),index(y,this.rows),index(x,this.cols)));
            return v.length===1 ? v[0] : v;
        };
        mp.at=function (y,x) {var v=this.atRaw(y,x);return Array.isArray(v)?asVec(v):v;};
        mp.set=function (y,x,v) {
            var a=list(v);
            if (a.length!==this.channels) throw new RangeError('Mat 通道数不一致');
            api().putValues(nativeMat(this),index(y,this.rows),index(x,this.cols),JSON.stringify(a));
        };
        function apply(op,m,p,b,mask) {
            return wrap(api().transformMat(op,opt(m),opt(b),opt(mask),JSON.stringify(p||[])));
        }
        function write(op,m,p,b,mask) {api().write(op,nativeMat(m),opt(b),opt(mask),JSON.stringify(p||[]));}
        function query(op,m,p,mask) {return parse(api().measure(op,opt(m),opt(mask),JSON.stringify(p||[])));}
        mp.getRegion=function (r) {return apply('roi',this,xy(r).concat(wh(r)));};
        mp.setTo=function (v,mask) {write('setTo',this,list(v),null,mask);return this;};
        mp.copy=function (mask) {return apply('copy',this,[],null,mask);};
        mp.copyTo=function (dst,mask) {nativeMat(dst);write('copyTo',this,[],dst,mask);return describe(dst);};
        mp.cvtColor=function (code,channels) {return apply('color',this,[int(code),choose(channels,0)]);};
        mp.bgrToGray=function () {return this.cvtColor(cv.COLOR_BGR2GRAY);};
        mp.convertTo=function (type,alpha,beta) {return apply('convert',this,[int(type),choose(alpha,1),choose(beta,0)]);};
        mp.convertScaleAbs=function (alpha,beta) {return apply('abs',this,[choose(alpha,1),choose(beta,0)]);};
        mp.resize=function (rows,cols,fx,fy,interp) {
            if (typeof rows==='object') {
                interp=fy;fy=fx;fx=cols;cols=rows.width;rows=rows.height;
            }
            return apply('resize',this,[int(cols),int(rows),choose(fx,0),choose(fy,0),choose(interp,cv.INTER_LINEAR)]);
        };
        mp.rescale=function (s) {return this.resize(Math.round(this.rows*s),Math.round(this.cols*s));};
        mp.resizeToMax=function (n) {return this.rescale(n/Math.max(this.rows,this.cols));};
        mp.threshold=function (v,max,type) {return apply('threshold',this,[num(v),num(max),int(type)]);};
        mp.adaptiveThreshold=function (max,method,type,size,c) {return apply('adaptive',this,[max,method,type,size,c]);};
        mp.inRange=function (lo,hi) {return apply('inRange',this,[list(lo),list(hi)]);};
        mp.blur=function (s,anchorPoint,border) {return apply('blur',this,wh(s).concat(anchor(anchorPoint),choose(border,4)));};
        mp.gaussianBlur=function (s,sx,sy,border) {return apply('gaussian',this,wh(s).concat(num(sx),choose(sy,0),choose(border,4)));};
        mp.medianBlur=function (s) {return apply('median',this,[int(s)]);};
        mp.bilateralFilter=function (d,sc,ss,border) {return apply('bilateral',this,[d,sc,ss,choose(border,4)]);};
        mp.morphologyEx=function (kernel,op,point,iter,border) {
            nativeMat(kernel);
            return apply('morph',this,[int(op)].concat(anchor(point),choose(iter,1),choose(border,0)),kernel);
        };
        mp.erode=function (k,p,i,b) {return this.morphologyEx(k,0,p,i,b);};
        mp.dilate=function (k,p,i,b) {return this.morphologyEx(k,1,p,i,b);};
        mp.sobel=function (d,dx,dy,k,s,delta,b) {return apply('sobel',this,[d,dx,dy,choose(k,3),choose(s,1),choose(delta,0),choose(b,4)]);};
        mp.laplacian=function (d,k,s,delta,b) {return apply('laplacian',this,[d,choose(k,1),choose(s,1),choose(delta,0),choose(b,4)]);};
        mp.canny=function (a,b,k,l2) {return apply('canny',this,[a,b,choose(k,3),!!l2]);};
        mp.matchTemplate=function (t,method,mask) {nativeMat(t);return apply('match',this,[int(method)],t,mask);};
        mp.flip=function (n) {return apply('flip',this,[int(n)]);};
        mp.rotate=function (n) {return apply('rotate',this,[int(n)]);};
        mp.copyMakeBorder=function (top,bottom,left,right,type,value) {
            return apply('border',this,[top,bottom,left,right,type,list(choose(value,0))]);
        };
        ['pyrDown','pyrUp'].forEach(function (op) {
            mp[op]=function (s,b) {return apply(op,this,(s?wh(s):[0,0]).concat(choose(b,4)));};
        });
        ['warpAffine','warpPerspective'].forEach(function (op) {
            mp[op]=function (transform,s,flags,border,value) {
                nativeMat(transform);
                return apply(op==='warpAffine'?'affine':'perspective',this,
                    (s?wh(s):[this.cols,this.rows]).concat(choose(flags,1),choose(border,0),[list(choose(value,0))]),transform);
            };
        });
        ['add','sub','and','or','xor','absdiff','transform'].forEach(function (op) {
            mp[op]=function (m) {nativeMat(m);return apply(op,this,[],m);};
        });
        mp.bitwiseAnd=mp.and;mp.bitwiseOr=mp.or;mp.bitwiseXor=mp.xor;
        mp.abs=function () {return apply('absolute',this);};
        mp.bitwiseNot=function () {return apply('not',this);};
        mp.transpose=function () {return apply('transpose',this);};
        mp.equalizeHist=function () {return apply('equalizeHist',this);};
        mp.perspectiveTransform=function (m) {nativeMat(m);return apply('perspectiveTransform',this,[],m);};
        mp.scharr=function (depth,dx,dy,scale,delta,border) {
            return apply('scharr',this,[depth,dx,dy,choose(scale,1),choose(delta,0),choose(border,4)]);
        };
        ['dct','idct','dft','idft'].forEach(function (op) {
            mp[op]=function (flags,rows) {return apply(op,this,[choose(flags,0),choose(rows,0)]);};
        });
        mp.mul=function (s) {return apply('mul',this,[num(s)]);};
        mp.div=function (s) {return this.mul(1/num(s));};
        mp.addWeighted=function (alpha,m,beta,gamma,type) {nativeMat(m);return apply('weighted',this,[alpha,beta,gamma,choose(type,-1)],m);};
        mp.reduce=function (dim,rtype,dtype) {return apply('reduce',this,[dim,rtype,choose(dtype,-1)]);};
        mp.mulSpectrums=function (m,dftRows,conjB) {nativeMat(m);return apply('mulSpectrums',this,[!!dftRows,!!conjB],m);};
        mp.normalize=function (alpha,beta,normType,type,mask) {
            return apply('normalize',this,[choose(alpha,1),choose(beta,0),choose(normType,cv.NORM_L2),choose(type,-1)],null,mask);
        };
        mp.norm=function (a,b,c) {
            return Number(a instanceof Mat ? api().norm(nativeMat(this),nativeMat(a),choose(b,cv.NORM_L2),opt(c))
                : api().norm(nativeMat(this),null,choose(a,cv.NORM_L2),opt(b)));
        };
        mp.countNonZero=function () {return Number(api().countNonZero(nativeMat(this)));};
        mp.mean=function (mask) {return asVec(query('mean',this,[],mask));};
        mp.sum=function () {return asVec(query('sum',this).slice(0,this.channels));};
        mp.minMaxLoc=function (mask) {
            var v=query('minMaxLoc',this,[],mask);
            return {minVal:v[0],maxVal:v[1],minLoc:new cv.Point2(v[2],v[3]),maxLoc:new cv.Point2(v[4],v[5])};
        };
        mp.findNonZero=function () {return query('findNonZero',this).map(function (pt) {return new cv.Point2(pt);});};
        mp.split=mp.splitChannels=function () {
            var out=[];
            try {
                for (var i=0; i<this.channels; i++) out.push(apply('extract',this,[i]));
                return out;
            } catch (err) {out.forEach(function (v) {v.release();});throw err;}
        };

        function pair(op,a,b,degrees) {
            var first=new Mat(), second=new Mat();
            try {
                api().pair(op,nativeMat(a),opt(b),nativeMat(first),nativeMat(second),!!degrees);
                describe(first); describe(second);
                if (op==='meanStdDev') return {mean:first,stddev:second};
                if (op==='polarToCart') return {x:first,y:second};
                return {magnitude:first,angle:second};
            } catch (err) { first.release();second.release();throw err; }
        }
        mp.meanStdDev=function (mask) {return pair('meanStdDev',this,mask);};
        cv.cartToPolar=function (x,y,degrees) {nativeMat(y);return pair('cartToPolar',x,y,degrees);};
        cv.polarToCart=function (mag,angle,degrees) {nativeMat(angle);return pair('polarToCart',mag,angle,degrees);};
        mp.drawCircle=function (center,r,c,thick,line,shift) {
            write('circle',this,xy(center).concat(r,[color(c)],choose(thick,1),choose(line,8),choose(shift,0)));
        };
        function draw(op) {
            return function (a,b,c,thick,line,shift,tip) {
                if (op==='rect' && a.width!==undefined) {
                    shift=line;line=thick;thick=c;c=b;
                    b={x:a.x+a.width-1,y:a.y+a.height-1};
                }
                write(op,this,xy(a).concat(xy(b),[color(c)],choose(thick,1),choose(line,8),choose(shift,0),choose(tip,0.1)));
            };
        }
        mp.drawLine=draw('line');
        mp.drawArrowedLine=draw('arrow');
        mp.drawRectangle=draw('rect');
        mp.putText=function (text,pt,font,scale,c,thick,line,bottom) {
            write('text',this,[String(text),pt.x,pt.y,font,scale,color(c),choose(thick,1),choose(line,8),!!bottom]);
        };
        cv.getTextSize=function (text,font,scale,thick) {
            var v=query('getTextSize',null,[String(text),font,scale,choose(thick,1)]);
            return {size:new cv.Size(v[0],v[1]),baseLine:v[2]};
        };
        ['accumulate','accumulateSquare'].forEach(function (op) {
            mp[op]=function (src,mask) {nativeMat(src);write(op,this,[],src,mask);return this;};
            cv[op]=function (src,dst,mask) {dst[op](src,mask);};
        });
        mp.accumulateWeighted=function (src,alpha,mask) {
            nativeMat(src);write('accumulateWeighted',this,[num(alpha)],src,mask);return this;
        };
        mp.accumulateProduct=function (a,b,mask) {
            api().accumulateProduct(nativeMat(a),nativeMat(b),nativeMat(this),opt(mask));return this;
        };
        cv.accumulateWeighted=function (src,dst,alpha,mask) {dst.accumulateWeighted(src,alpha,mask);};
        cv.accumulateProduct=function (a,b,dst,mask) {dst.accumulateProduct(a,b,mask);};
        ('addWeighted blur convertScaleAbs countNonZero findNonZero gaussianBlur mean meanStdDev medianBlur '+
         'minMaxLoc mulSpectrums reduce split sum transform threshold cvtColor resize matchTemplate inRange')
            .split(' ').forEach(function (op) {
                cv[op]=function (m) {nativeMat(m);return mp[op].apply(m,slice.call(arguments,1));};
            });
        cv.canny=function (x,y,a,b,l2) {
            if (typeof y==='number') return x.canny(y,a,b,l2);
            nativeMat(y);return apply('canny',x,[a,b,3,!!l2],y);
        };
        cv.eigen=function (m) {nativeMat(m);return apply('eigen',m);};
        mp.eigen=function () {return cv.eigen(this);};
        cv.applyColorMap=function (src,map) {
            nativeMat(src);
            return typeof map==='number' ? apply('colormap',src,[int(map)]) : apply('colormap',src,[],map);
        };
        cv.getRotationMatrix2D=function (pt,angle,scale) {
            return apply('rotation',null,xy(pt).concat(num(angle),choose(scale,1)));
        };
        cv.getStructuringElement=function (shape,size,pt) {
            return apply('kernel',null,[shape].concat(wh(size),anchor(pt)));
        };
        cv.blobFromImages=function (images,factor,size,mean,swap,crop,depth) {
            if (!Array.isArray(images) || !images.length) throw new TypeError('需要非空 Mat[]');
            var listOfImages=api().imageList();
            images.forEach(function (m) {listOfImages.add(nativeMat(m));});
            return wrap(api().blobFromImages(listOfImages,JSON.stringify([choose(factor,1)].concat(size?wh(size):[0,0],
                [list(choose(mean,[0,0,0]))],!!swap,!!crop,choose(depth,5)))));
        };
        cv.blobFromImage=function (image,factor,size,mean,swap,crop,depth) {
            nativeMat(image);
            return apply('blob',image,[choose(factor,1)].concat(size?wh(size):[0,0],
                [list(choose(mean,[0,0,0]))],!!swap,!!crop,choose(depth,5)));
        };
        ['getAffineTransform','getPerspectiveTransform'].forEach(function (op) {
            cv[op]=function (a,b) {
                return wrap(api().matrixTransform(JSON.stringify(a.map(xy)),JSON.stringify(b.map(xy)),op==='getPerspectiveTransform'));
            };
        });
        cv.imread=function (path,flags) {return wrap(api().decode(file(path),choose(flags,1),true));};
        cv.imdecode=function (bytes,flags) {return wrap(api().decode(to64(bytes),choose(flags,1),false));};
        cv.imencode=function (ext,m,flags) {return from64(api().encode(ext,nativeMat(m),JSON.stringify(flags||[]),false));};
        cv.imwrite=function (path,m,flags) {api().encode(file(path),nativeMat(m),JSON.stringify(flags||[]),true);};
        cv.getBuildInformation=function () {return String(api().getBuildInformation());};
        cv.getNumThreads=function () {return Number(api().getNumThreads());};
        cv.setNumThreads=function (n) {api().setNumThreads(int(n));};
        cv.getThreadNum=function () {return Number(api().getThreadNum());};

        cv.fitLine=function (points,type,param,reps,aeps) {
            var values=points.map(function (p) {return p.z===undefined ? xy(p) : xy(p).concat(num(p.z));});
            return parse(api().fitLine(JSON.stringify(values),int(type),num(param),num(reps),num(aeps)));
        };
        cv.HistAxes=function HistAxes(options) {
            this.channel=int(options.channel);
            this.bins=int(options.bins);
            this.ranges=[num(options.ranges[0]),num(options.ranges[1])];
        };
        cv.calcHist=function (image,axes,mask) {
            nativeMat(image);
            return apply('calcHist',image,axes.map(function (axis) {
                return [int(axis.channel),int(axis.bins),num(axis.ranges[0]),num(axis.ranges[1])];
            }),null,mask);
        };
        cv.solve=function (a,b,flags) {
            nativeMat(a); nativeMat(b);
            return apply('solve',a,[choose(flags,0)],b);
        };
        cv.perspectiveTransform=function (a,b) {
            nativeMat(a); nativeMat(b);
            return apply('perspectiveTransform',a,[],b);
        };
        cv.goodFeaturesToTrack=function (m,n,q,distance,mask,block,gradient,harris,k) {
            nativeMat(m);
            return query('goodFeaturesToTrack',m,[n,q,distance,choose(block,3),choose(gradient,3),!!harris,choose(k,0.04)],mask)
                .map(function (pt) {return new cv.Point2(pt);});
        };
        ['estimateAffine2D','estimateAffinePartial2D','findHomography'].forEach(function (op) {
            var homography=op==='findHomography';
            cv[op]=function (a,b,method,error,maxIters,confidence,refine) {
                var params=[a.map(xy),b.map(xy),choose(method,homography?0:8),choose(error,3),
                    choose(maxIters,2000),choose(confidence,homography?0.995:0.99),choose(refine,10)];
                var mask=new Mat(), out;
                try {
                    out=wrap(api().estimate(op,JSON.stringify(params),nativeMat(mask)));
                    describe(mask);
                    return homography ? {homography:out,mask:mask} : {out:out,inliers:mask};
                } catch (err) {if (out) out.release(); mask.release();throw err;}
            };
        });
        cv.NMSBoxes=function (boxes,scores,scoreThreshold,nmsThreshold) {
            var rects=boxes.map(function (r) {return xy(r).concat(wh(r));});
            return parse(api().nms(JSON.stringify([rects,scores,num(scoreThreshold),num(nmsThreshold)])));
        };
        cv.Net=function Net() {throw new TypeError('请用 readNet 打开模型');};
        cv.Net.prototype.setInput=function (blob,name) {this._net.setInput(nativeMat(blob),choose(name,''));};
        cv.Net.prototype.forward=function (names) {
            if (!Array.isArray(names)) return wrap(this._net.forward(choose(names,'')));
            var result=api().forward(this._net,JSON.stringify(names)), values=[];
            try {
                for (var i=0,n=Number(result.size());i<n;i++) values.push(wrap(result.get(i)));
                return values;
            } catch (err) {values.forEach(function (v) {v.release();});throw err;}
        };
        ['readNet','readNetFromTensorflow'].forEach(function (name) {
            cv[name]=function (path) {
                var net=Object.create(cv.Net.prototype);
                net._net=api().readNetwork(file(path),name==='readNetFromTensorflow');
                return net;
            };
        });

        cv.KeyPoint=function KeyPoint(pt,size,angle,response,octave,classId) {
            this.pt=pt;this.size=size;this.angle=choose(angle,-1);this.response=choose(response,0);
            this.octave=choose(octave,0);this.class_id=choose(classId,-1);this.localId=-1;
        };
        cv.KeyPointDetector=function KeyPointDetector() {throw new TypeError('请使用具体检测器');};
        cv.KeyPointDetector.prototype.detect=function (image) {
            return parse(api().detect(this._detector,nativeMat(image))).map(function (v,i) {
                var k=new cv.KeyPoint(new cv.Point2(v[0],v[1]),v[2],v[3],v[4],v[5],v[6]);
                k.localId=i;
                return k;
            });
        };
        cv.FeatureDetector=function FeatureDetector() {throw new TypeError('请使用具体特征检测器');};
        cv.FeatureDetector.prototype=Object.create(cv.KeyPointDetector.prototype);
        cv.FeatureDetector.prototype.constructor=cv.FeatureDetector;
        cv.FeatureDetector.prototype.compute=function (image,points) {
            var keys=points.map(function (k) {return [k.pt.x,k.pt.y,k.size,k.angle,k.response,k.octave,k.class_id];});
            return wrap(api().compute(this._detector,nativeMat(image),JSON.stringify(keys)));
        };
        function detector(name,features,keys,defaults) {
            function Detector(options) {
                var args=arguments,self=this;
                var values=keys.split(' ').map(function (key,i) {
                    var v=options && typeof options==='object' ? options[key] : args[i];
                    return self[key]=choose(v,defaults[i]);
                });
                if (name==='SIFT') this.nfeatures=this.nFeatures;
                this._detector=api().detector(name,JSON.stringify(values));
            }
            Detector.prototype=Object.create((features?cv.FeatureDetector:cv.KeyPointDetector).prototype);
            Detector.prototype.constructor=Detector;
            cv[name+'Detector']=Detector;
        }
        detector('ORB',true,'maxFeatures scaleFactor nLevels edgeThreshold firstLevel WTA_K scoreType patchSize fastThreshold',
            [500,1.2,8,31,0,2,0,31,20]);
        detector('SIFT',true,'nFeatures nOctaveLayers contrastThreshold edgeThreshold sigma',[0,3,0.04,10,1.6]);
        detector('FAST',false,'threshold nonmaxSuppression type',[10,true,2]);
        detector('GFTT',false,'maxFeatures qualityLevel minDistance blockSize harrisDetector k',[1000,0.01,1,3,false,0.04]);
        cv.DescriptorMatch=function DescriptorMatch(query,train,distance) {
            this.queryIdx=query;this.trainIdx=train;this.distance=distance;
        };
        function matches(a,b,norm,cross,k) {
            var raw=parse(api().match(nativeMat(a),nativeMat(b),norm,cross,k));
            function row(v) {return new cv.DescriptorMatch(v[0],v[1],v[2]);}
            return k===0 ? raw.map(row) : raw.map(function (r) {return r.map(row);});
        }
        function count(k) {
            if (int(k)<1) throw new RangeError('匹配数量至少为 1');
            return k;
        }
        cv.BFMatcher=function BFMatcher(norm,cross) {
            if (norm && typeof norm==='object') {cross=norm.crossCheck;norm=norm.normType;}
            this.normType=int(choose(norm,4)); this.crossCheck=!!cross;
        };
        cv.BFMatcher.prototype.match=function (a,b) {return matches(a,b,this.normType,this.crossCheck,0);};
        cv.BFMatcher.prototype.knnMatch=function (a,b,k) {return matches(a,b,this.normType,this.crossCheck,count(k));};
        var norms={BruteForce:4,BruteForceHamming:6,BruteForceHammingLut:6,BruteForceL1:2,BruteForceSL2:5,FlannBased:-1};
        Object.keys(norms).forEach(function (name) {
            cv['match'+name]=function (a,b) {return matches(a,b,norms[name],false,0);};
            cv['matchKnn'+name]=function (a,b,k) {return matches(a,b,norms[name],false,count(k));};
        });

        // The engines expose Java classes differently. Resolve optional adapters
        // only at the first operation, after the OpenCV runtime has initialized.
        var hosts={};
        function hostClass(simple) {
            if (hosts[simple]) return hosts[simple];
            api();
            var path='com.stardust.autojs.runtime.api.'+simple;
            return hosts[simple]=node ? g.$autojs.java.findClass(path) : quick ? g.Java.type(path)
                : g.Packages.com.stardust.autojs.runtime.api[simple];
        }

        // OpenCV statistical model constants.
        cv.ml={COL_SAMPLE:1,ROW_SAMPLE:0,VAR_CATEGORICAL:1,VAR_NUMERICAL:0,VAR_ORDERED:0,
            SVM:{CUSTOM:-1,LINEAR:0,POLY:1,RBF:2,SIGMOID:3,CHI2:4,INTER:5,C:0,GAMMA:1,P:2,NU:3,COEF:4,DEGREE:5}};
        cv.statModel={COMPRESSED_INPUT:2,PREPROCESSED_INPUT:4,RAW_OUTPUT:1,UPDATE_MODEL:1};
        function extras() {return hostClass('OpenCvExtrasJs');}
        cv.kmeans=function (data,k,attempts,criteria,flags) {
            var args=data.map(list);
            criteria=criteria || new cv.TermCriteria(3,100,0.001);
            var result=parse(extras().clusters(JSON.stringify(args),int(k),int(choose(attempts,1)),
                int(criteria.type),int(criteria.maxCount),num(criteria.epsilon),int(choose(flags,cv.KMEANS_PP_CENTERS))));
            return {labels:result[0],centers:result[1].map(function (v) {
                return v.length===2 ? new cv.Point2(v) : new cv.Point3(v);
            })};
        };
        cv.partition=function (data,equivalent) {
            if (!Array.isArray(data) || typeof equivalent!=='function') throw new TypeError('partition 需要数组和比较函数');
            var ids=[],labels=[],map={},n=0,i,j;
            function root(i) {
                while (i!==ids[i]) {ids[i]=ids[ids[i]];i=ids[i];}
                return i;
            }
            for (i=0;i<data.length;i++) {
                ids[i]=i;
                for (j=0;j<i;j++) if (equivalent(data[i],data[j])) ids[root(i)]=root(j);
            }
            for (i=0;i<data.length;i++) {
                var key=root(i);
                if (map[key]===undefined) map[key]=n++;
                labels.push(map[key]);
            }
            return {labels:labels,numLabels:n};
        };
        ['KNN','MOG2'].forEach(function (type) {
            var knn=type==='KNN',key=knn?'dist2Threshold':'varThreshold';
            function Subtractor(history,threshold,shadows) {
                if (!(this instanceof Subtractor)) throw new TypeError('请使用 new 创建背景模型');
                this.history=int(choose(history,500));
                this[key]=num(choose(threshold,knn?400:16));
                this.detectShadows=!!choose(shadows,true);
                this._model=extras().subtractor(knn,this.history,this[key],this.detectShadows);
            }
            Subtractor.prototype.apply=function (frame,rate) {
                if (!this._model) throw new Error('背景模型已释放');
                return wrap(extras().foreground(this._model,nativeMat(frame),num(choose(rate,-1))));
            };
            Subtractor.prototype.release=function () {this._model=null;};
            cv['BackgroundSubtractor'+type]=Subtractor;
        });
        cv.inpaint=function (src,mask,radius,flags) {
            return wrap(extras().restore(nativeMat(src),nativeMat(mask),null,'inpaint',JSON.stringify([num(radius),int(flags)])));
        };
        cv.fastNlMeansDenoisingColored=function (src,h,chroma,block,search) {
            var p=[num(choose(h,3)),num(choose(chroma,3)),int(choose(block,7)),int(choose(search,21))];
            return wrap(extras().restore(nativeMat(src),null,null,'denoise',JSON.stringify(p)));
        };
        cv.seamlessClone=function (src,dst,mask,center,flags) {
            return wrap(extras().restore(nativeMat(src),nativeMat(mask),nativeMat(dst),'clone',
                JSON.stringify(xy(center).concat(int(flags)))));
        };
        cv.SimpleBlobDetectorParams=function SimpleBlobDetectorParams() {
            this.thresholdStep=10; this.minThreshold=50; this.maxThreshold=220;
            this.minRepeatability=2; this.minDistBetweenBlobs=10;
            this.filterByColor=true; this.blobColor=0;
            this.filterByArea=true; this.minArea=25; this.maxArea=5000;
            this.filterByCircularity=false; this.minCircularity=0.8;
            this.filterByInertia=true; this.minInertiaRatio=0.1;
            this.filterByConvexity=true; this.minConvexity=0.95;
            this.maxCircularity=this.maxConvexity=this.maxInertiaRatio=3.4028234663852886e38;
        };
        cv.SimpleBlobDetector=function SimpleBlobDetector(params) {
            var p=new cv.SimpleBlobDetectorParams();
            if (params) Object.keys(p).forEach(function (k) {
                if (params[k]!==undefined) p[k]=typeof p[k]==='number'?num(params[k]):!!params[k];
            });
            this._detector=extras().blob(JSON.stringify(p));
        };
        cv.SimpleBlobDetector.prototype=Object.create(cv.KeyPointDetector.prototype);
        cv.SimpleBlobDetector.prototype.constructor=cv.SimpleBlobDetector;
        function keyRows(points) {
            return points.map(function (k) {return xy(k.pt).concat(num(k.size),choose(k.angle,-1),
                choose(k.response,0),choose(k.octave,0),choose(k.class_id,-1));});
        }
        cv.drawKeyPoints=function (img,points) {
            return wrap(extras().draw(nativeMat(img),null,JSON.stringify([keyRows(points)])));
        };
        cv.drawMatches=function (a,b,first,second,matches) {
            var links=matches.map(function (m) {return [int(m.queryIdx),int(m.trainIdx),num(m.distance)];});
            return wrap(extras().draw(nativeMat(a),nativeMat(b),JSON.stringify([keyRows(first),keyRows(second),links])));
        };
        cv.plot1DHist=function (hist,img,ink,line,thickness,shift) {
            if (hist.channels!==1 || (hist.cols!==1 && hist.rows!==1)) throw new TypeError('需要单通道一维直方图');
            var data=hist.getDataAsArray(),max=0,values=[];
            data.forEach(function (row) {row.forEach(function (v) {max=Math.max(max,v);values.push(v);});});
            var factor=Math.pow(2,int(choose(shift,0))),prev;
            values.forEach(function (v,i) {
                var pt=new cv.Point2(Math.round(i*(img.cols-1)/Math.max(1,values.length-1)*factor),
                    Math.round((img.rows-1)*(max?1-v/max:1)*factor));
                img.drawLine(prev||pt,pt,ink,choose(thickness,1),choose(line,8),choose(shift,0));
                prev=pt;
            });
            return img;
        };
        cv.drawDetection=function (img,r,opts) {
            opts=opts||{};
            var f=num(choose(opts.segmentFraction,0.25));
            if (f<0 || f>1 || r.width<=0 || r.height<=0) throw new RangeError('无效检测框或边长比例');
            var ink=choose(opts.color,[0,255,0]),weight=choose(opts.thickness,2),type=choose(opts.lineType,8);
            if (!f || f>=0.5) img.drawRectangle(r,ink,weight,type);
            else for (var i=0;i<4;i++) {
                var dx=i&1?-1:1,dy=i&2?-1:1;
                var pt=new cv.Point2(r.x+(dx<0?r.width-1:0),r.y+(dy<0?r.height-1:0));
                img.drawLine(pt,new cv.Point2(pt.x+dx*Math.round(f*(r.width-1)),pt.y),ink,weight,type);
                img.drawLine(pt,new cv.Point2(pt.x,pt.y+dy*Math.round(f*(r.height-1))),ink,weight,type);
            }
            return r;
        };
        cv.drawTextBox=function (img,origin,lines,alpha) {
            var opacity=num(choose(alpha,0.6)),y=origin.y+4,w=0;
            if (opacity<0 || opacity>1) throw new RangeError('透明度需要 0..1');
            var layout=lines.map(function (row) {
                var font=choose(row.fontType,0),scale=choose(row.fontSize,0.5),thick=choose(row.thickness,1);
                var size=cv.getTextSize(row.text,font,scale,thick);
                w=Math.max(w,size.size.width);
                y+=size.size.height;
                var item=[row.text,new cv.Point2(origin.x+4,y),font,scale,color(row.color),thick,choose(row.lineType,8)];
                y+=size.baseLine+4;
                return item;
            });
            if (!layout.length) return img;
            var box=img.getRegion(rect(origin.x,origin.y,w+8,y-origin.y).and(rect(0,0,img.cols,img.rows)));
            var dark;
            try {dark=box.mul(1-opacity);dark.copyTo(box);}
            finally {if (dark) dark.release();box.release();}
            layout.forEach(function (args) {img.putText.apply(img,args);});
            return img;
        };


        // Geometry uses the same OpenCV 5 ABI as Mat. Keep an owning JS wrapper
        // for each output and release it on failure, including empty results.
        (function cameraGeometry() {
            var nativeGeometry;
            function geometry() {
                if (!nativeGeometry) nativeGeometry=hostClass('OpenCvGeometryJs');
                return nativeGeometry;
            }
            function v2(p) {
                if (!Array.isArray(p)) return xy(p);
                if (p.length!==2) throw new TypeError('需要二维坐标');
                return p.map(num);
            }
            function v3(p) {
                if (!Array.isArray(p)) return [num(p.x),num(p.y),num(p.z)];
                if (p.length!==3) throw new TypeError('需要三维坐标');
                return p.map(num);
            }
            function pair(a,b,count) {
                if (!Array.isArray(a) || !Array.isArray(b) || a.length!==b.length || a.length<count)
                    throw new RangeError('需要至少 '+count+' 对一一对应的点');
            }
            function square(m) {
                var ref=nativeMat(m);
                if (m.rows!==3 || m.cols!==3 || m.channels!==1) throw new TypeError('需要 3×3 单通道矩阵');
                return ref;
            }
            function coeffs(d) {
                if (d==null) return [];
                if (d instanceof Mat) {
                    if (d.empty) return [];
                    if (d.channels!==1 || (d.cols!==1 && d.rows!==1)) throw new TypeError('畸变系数应为向量');
                    var a=[];
                    for (var i=0;i<Math.max(d.cols,d.rows);i++) a.push(d.atRaw(d.rows===1?0:i,d.cols===1?0:i));
                    d=a;
                }
                if (!Array.isArray(d) || [0,4,5,8,12,14].indexOf(d.length)<0)
                    throw new RangeError('畸变系数数量应为 0、4、5、8、12 或 14');
                return d.map(num);
            }
            function principal(p) {return p==null ? [0,0] : v2(p);}
            function focalLength(f) {
                f=num(choose(f,1));
                if (f<=0) throw new RangeError('焦距必须为正数');
                return f;
            }
            function point2(p) {return new cv.Point2(p);}
            function vec3(p) {return new cv.Vec3(p);}
            function releaseAll(mats) {mats.forEach(function (m) {m.release();});}

            cv.composeRT=function (r1,t1,r2,t2) {
                var raw=parse(geometry().compose(JSON.stringify([v3(r1),v3(t1),v3(r2),v3(t2)])));
                var result={rvec3:vec3(raw[0]),tvec3:vec3(raw[1])}, allocated=[];
                try {
                    ['dr3dr1','dr3dt1','dr3dr2','dr3dt2','dt3dr1','dt3dt1','dt3dr2','dt3dt2'].forEach(function (key,i) {
                        result[key]=new Mat(raw[i+2],cv.CV_64F);
                        allocated.push(result[key]);
                    });
                    return result;
                } catch (e) {releaseAll(allocated); throw e;}
            };
            cv.projectPoints=function (objects,images,r,t,camera,dist,aspect) {
                // Both declaration variants exist: one names a redundant output
                // array before rvec, the other returns imagePoints directly.
                if (t instanceof Mat) {
                    aspect=dist;dist=camera;camera=t;t=r;r=images;
                } else if (images!=null && !Array.isArray(images)) throw new TypeError('imagePoints 应为数组');
                if (!Array.isArray(objects) || !objects.length) throw new TypeError('需要空间点数组');
                var args=[objects.map(v3),v3(r),v3(t),coeffs(dist),num(choose(aspect,0))];
                var jac=new Mat();
                try {
                    var points=parse(geometry().project(JSON.stringify(args),square(camera),nativeMat(jac)));
                    return {imagePoints:points.map(point2),jacobian:describe(jac)};
                } catch (e) {jac.release(); throw e;}
            };
            cv.undistortPoints=function (points,camera,dist) {
                if (!Array.isArray(points) || !points.length) throw new TypeError('需要图像点数组');
                var mat=dist instanceof Mat;
                return parse(geometry().undistort(JSON.stringify([points.map(v2),mat?[]:coeffs(dist)]),
                    square(camera),mat?nativeMat(dist):null)).map(point2);
            };

            cv.solveP3P=function (objects,images,camera,dist,flags) {
                pair(objects,images,3);
                if (objects.length>4) throw new RangeError('solveP3P 只接受 3 或 4 对点');
                flags=int(choose(flags,cv.SOLVEPNP_P3P));
                if (flags!==cv.SOLVEPNP_P3P && flags!==cv.SOLVEPNP_AP3P) throw new RangeError('需要 P3P 或 AP3P');
                var params=[objects.map(v3),images.map(v2),coeffs(dist),flags];
                var solutions=parse(geometry().p3p(JSON.stringify(params),square(camera)));
                var rotations=[],translations=[];
                function column(row) {return new Mat([[row[0]],[row[1]],[row[2]]],cv.CV_64F);}
                try {
                    solutions.forEach(function (s) { rotations.push(column(s[0])); translations.push(column(s[1])); });
                    return {returnValue:solutions.length>0,rvecs:rotations,tvecs:translations};
                } catch (e) {releaseAll(rotations); releaseAll(translations); throw e;}
            };
            function pose(objects,images,camera,dist,initial,robust,flags,iters,error,confidence) {
                var guess=initial!=null && initial!==false;
                if (guess && (!initial.rvec || !initial.tvec))
                    throw new TypeError('初值请传 {rvec,tvec}，仅 true 无法指定旋转和平移');
                pair(objects,images,guess && !robust ? 3 : 4);
                var args=[objects.map(v3),images.map(v2),coeffs(dist),int(choose(flags,cv.SOLVEPNP_ITERATIVE)),
                    guess?v3(initial.rvec):null,guess?v3(initial.tvec):null];
                if (robust) {
                    iters=int(choose(iters,100));error=num(choose(error,8));confidence=num(choose(confidence,0.99));
                    if (iters<=0 || error<=0 || confidence<=0 || confidence>=1)
                        throw new RangeError('需要正迭代次数及误差，置信度在 0 和 1 之间');
                    args.push(iters,error,confidence);
                }
                var result=parse(geometry().solve(JSON.stringify(args),square(camera)));
                var out={returnValue:result[0],rvec:result[0]?vec3(result[1]):null,tvec:result[0]?vec3(result[2]):null};
                if (robust) out.inliers=result[3]||[];
                return out;
            }
            cv.solvePnP=function (objects,images,camera,dist,initial,flags) {
                if (arguments.length>6) return cv.solvePnPRansac.apply(null,arguments);
                return pose(objects,images,camera,dist,initial,false,flags);
            };
            cv.solvePnPRansac=function (objects,images,camera,dist,initial,iters,error,confidence,flags) {
                return pose(objects,images,camera,dist,initial,true,flags,iters,error,confidence);
            };
            cv.estimateAffine3D=function (a,b,error,confidence) {
                if (a && a.length && (Array.isArray(a[0]) ? a[0].length===2 : a[0].z===undefined))
                    return cv.estimateAffine2D.apply(null,arguments);
                pair(a,b,4);
                var params=[a.map(v3),b.map(v3),num(choose(error,3)),num(choose(confidence,0.99))];
                var result=new Mat(), mask;
                try {
                    mask=new Mat();
                    var ok=geometry().affine3D(JSON.stringify(params),nativeMat(result),nativeMat(mask));
                    return {returnValue:Number(ok),out:describe(result),inliers:describe(mask)};
                } catch (e) {result.release();if (mask) mask.release();throw e;}
            };
            function epipolar(a,b,method,distance,confidence,intrinsics) {
                var essential=!!intrinsics;
                pair(a,b,essential?5:7);
                var params=[a.map(v2),b.map(v2),int(method),num(distance),num(confidence)];
                if (essential) params=params.concat(intrinsics);
                var mask=new Mat(),out;
                try {
                    out=wrap(geometry().fitEpipolar(JSON.stringify(params),essential,nativeMat(mask)));
                    describe(mask);
                    return essential ? {E:out,mask:mask} : {F:out,mask:mask};
                } catch (e) {mask.release();if (out) out.release();throw e;}
            }
            cv.findEssentialMat=function (a,b,focal,pp,method,prob,threshold) {
                return epipolar(a,b,choose(method,cv.RANSAC),choose(threshold,1),choose(prob,0.999),
                    [focalLength(focal),principal(pp)]);
            };
            cv.findFundamentalMat=function (a,b,method,param1,param2) {
                return epipolar(a,b,choose(method,cv.FM_RANSAC),choose(param1,3),choose(param2,0.99));
            };
            cv.recoverPose=function (essential,a,b,focal,pp,mask) {
                pair(a,b,1);
                var params=[a.map(v2),b.map(v2),focalLength(focal),principal(pp)], rotation=new Mat();
                try {
                    var out=parse(geometry().recover(JSON.stringify(params),square(essential),opt(mask),nativeMat(rotation)));
                    if (mask) describe(mask);
                    return {returnValue:out[0],R:describe(rotation),T:vec3(out[1])};
                } catch (e) {rotation.release();throw e;}
            };
            cv.computeCorrespondEpilines=function (points,which,F) {
                if (which!==1 && which!==2) throw new RangeError('whichImage 需要 1 或 2');
                if (!Array.isArray(points) || !points.length) throw new TypeError('需要图像点数组');
                return parse(geometry().epilines(JSON.stringify(points.map(v2)),which,square(F))).map(vec3);
            };
            cv.sampsonDistance=function (a,b,F) {
                return Number(geometry().sampson(JSON.stringify([v2(a).concat(1),v2(b).concat(1)]),square(F)));
            };
            // OpenCV 5 no longer bundles the stereo helper. Compute the valid
            // matching-block centers from each ROI and the largest disparity.
            cv.getValidDisparityROI=function (a,b,minDisparity,count,windowSize) {
                function roi(r) {
                    if (Array.isArray(r) && r.length===1) r=r[0];
                    int(r.x);int(r.y);wh(r);
                    if (r.width<0 || r.height<0) throw new RangeError('ROI 宽高不能为负');
                    return r;
                }
                a=roi(a);b=roi(b);
                if (int(count)<=0 || int(windowSize)<=0) throw new RangeError('视差数量和窗口尺寸应为正');
                var pad=Math.floor(windowSize/2);
                var left=Math.max(a.x,b.x+int(minDisparity)+count-1)+pad,top=Math.max(a.y,b.y)+pad;
                var w=Math.min(a.x+a.width,b.x+b.width)-pad-left,h=Math.min(a.y+a.height,b.y+b.height)-pad-top;
                return w>0 && h>0 ? rect(left,top,w,h) : rect(0,0,0,0);
            };

            // A single flat point array is one view. Multiple views use nested
            // arrays; don't flatten them into one image during calibration.
            function views(values,convert) {
                if (!Array.isArray(values) || !values.length) throw new TypeError('标定需要非空点集');
                var head=values[0];
                if (!Array.isArray(head) || typeof head[0]==='number') values=[values];
                return values.map(function (points) {
                    if (!Array.isArray(points) || !points.length) throw new TypeError('每个视角都需要点集');
                    return points.map(convert);
                });
            }
            function sizeOf(size) {
                var dims=wh(size);
                if (dims[0]<=0 || dims[1]<=0) throw new RangeError('标定图像宽高必须为正');
                return dims;
            }
            function corresponding(world,images) {
                var pixels=views(images,v2);
                if (world.length!==pixels.length) throw new RangeError('标定视角数不匹配');
                world.forEach(function (a,i) { pair(a,pixels[i],4); });
                return pixels;
            }
            function calibrationViews(objects,images,size) {
                var world=views(objects,v3);
                return [world,corresponding(world,images),sizeOf(size)];
            }
            function stopCriteria(criteria,stereo) {
                if (!criteria) return [3,30,stereo?1e-6:2.220446049250313e-16];
                return [int(criteria.type),int(criteria.maxCount),num(criteria.epsilon)];
            }
            cv.initCameraMatrix2D=function (objects,images,size,aspect) {
                var args=calibrationViews(objects,images,size);
                args.push(num(choose(aspect,1)));
                return wrap(geometry().initCamera(JSON.stringify(args)));
            };
            function calibrate(extended,objects,images,size,camera,dist,flags,criteria) {
                var args=calibrationViews(objects,images,size);
                args.push(coeffs(dist),int(choose(flags,0)),stopCriteria(criteria,false));
                var intrinsic,extrinsic;
                try {
                    if (extended) { intrinsic=new Mat();extrinsic=new Mat(); }
                    var values=parse(geometry().calibrate(JSON.stringify(args),nativeMat(camera),opt(intrinsic),opt(extrinsic)));
                    describe(camera);
                    var result={returnValue:values[0],rvecs:values[1].map(vec3),tvecs:values[2].map(vec3),
                        distCoeffs:values[3]};
                    if (extended) {
                        result.stdDeviationsIntrinsics=describe(intrinsic);
                        result.stdDeviationsExtrinsics=describe(extrinsic);
                        result.perViewErrors=values[4];
                    }
                    return result;
                } catch (e) {
                    if (intrinsic) intrinsic.release();
                    if (extrinsic) extrinsic.release();
                    throw e;
                }
            }
            cv.calibrateCamera=function (objects,images,size,camera,dist,flags,criteria) {
                return calibrate(false,objects,images,size,camera,dist,flags,criteria);
            };
            cv.calibrateCameraExtended=function (objects,images,size,camera,dist,flags,criteria) {
                return calibrate(true,objects,images,size,camera,dist,flags,criteria);
            };
            cv.stereoCalibrate=function (objects,first,second,camera1,d1,camera2,d2,size,flags,criteria) {
                var args=calibrationViews(objects,first,size);
                args.push(corresponding(args[0],second),coeffs(d1),coeffs(d2),int(choose(flags,cv.CALIB_FIX_INTRINSIC)),
                    stopCriteria(criteria,true));
                var r=new Mat(),e,f;
                try {
                    e=new Mat();f=new Mat();
                    var values=parse(geometry().stereo(JSON.stringify(args),nativeMat(camera1),nativeMat(camera2),
                        nativeMat(r),nativeMat(e),nativeMat(f)));
                    describe(camera1);describe(camera2);
                    return {returnValue:values[0],R:describe(r),T:[vec3(values[1])],E:describe(e),F:describe(f),
                        distCoeffs1:values[2],distCoeffs2:values[3]};
                } catch (failure) {
                    r.release();
                    if (e) e.release();
                    if (f) f.release();
                    throw failure;
                }
            };
            cv.stereoRectifyUncalibrated=function (a,b,f,size,threshold) {
                pair(a,b,1);
                var args=[a.map(v2),b.map(v2),sizeOf(size),num(choose(threshold,5))];
                var h1=new Mat(),h2;
                try {
                    h2=new Mat();
                    var ok=geometry().rectify(JSON.stringify(args),square(f),nativeMat(h1),nativeMat(h2));
                    return {returnValue:!!ok,H1:describe(h1),H2:describe(h2)};
                } catch (e) {h1.release();if (h2) h2.release();throw e;}
            };
        })();

        // Snapshots survive release of the source Mat. Native contour buffers
        // only live for one bridge call and are released in OpenCvContourJs.
        (function () {
            var nextTree=1;
            function host() { return hostClass('OpenCvContourJs'); }
            var fields=('m00 m10 m01 m20 m11 m02 m30 m21 m12 m03 mu20 mu11 mu02 mu30 mu21 mu12 mu03 '+
                'nu20 nu11 nu02 nu30 nu21 nu12 nu03').split(' ');
            cv.Moments=function Moments(values) {
                if (!(this instanceof cv.Moments)) throw new TypeError('请用 new cv.Moments()');
                for (var i=0;i<fields.length;i++) Object.defineProperty(this,fields[i],{
                    enumerable:true,value:values ? num(values[i]) : 0
                });
                Object.defineProperty(this,'_hu',{value:values ? values[i].slice() : [0,0,0,0,0,0,0]});
            };
            cv.Moments.prototype.huMoments=function () {return this._hu.slice();};
            mp.moments=function (binary) {return new cv.Moments(parse(host().moments(nativeMat(this),!!binary)));};

            function points(flat) {
                var out=[];
                for (var i=0;i<flat.length;i+=2) out.push(new cv.Point2(flat[i],flat[i+1]));
                return out;
            }
            function measure(contour,op,args) {
                if (!contour.numPoints) throw new RangeError(op+' 需要非空轮廓');
                return parse(host().measureContour(op,JSON.stringify(contour._points),JSON.stringify(args||[])));
            }
            function init(c,flat,links,tree,id) {
                var shape;
                function stats() {return shape||(shape=flat.length?measure(c,'shape'):[0,false]);}
                Object.defineProperties(c,{
                    _points:{value:Object.freeze(flat)}, _tree:{value:tree}, _index:{value:id},
                    numPoints:{value:flat.length/2,enumerable:true},
                    hierarchy:{value:new cv.Vec4(links||[-1,-1,-1,-1]),enumerable:true},
                    area:{get:function () {return stats()[0];},enumerable:true},
                    isConvex:{get:function () {return stats()[1];},enumerable:true}
                });
                return c;
            }
            cv.Contour=function Contour(pts) {
                if (!(this instanceof cv.Contour)) throw new TypeError('请用 new cv.Contour()');
                pts=choose(pts,[]);
                if (!Array.isArray(pts)) throw new TypeError('Contour 需要 Point2[] 或数值坐标数组');
                var flat=[];
                for (var i=0;i<pts.length;i++) {
                    var pt=Array.isArray(pts[i])?pts[i]:xy(pts[i]);
                    if (pt.length!==2) throw new TypeError('轮廓点需要 x,y 两个坐标');
                    flat.push(int(pt[0]),int(pt[1]));
                }
                init(this,flat);
            };
            var cp=cv.Contour.prototype;
            cp.getPoints=function () {return points(this._points);};
            cp.approxPolyDP=function (epsilon,closed) {
                if (num(epsilon)<0) throw new RangeError('epsilon 必须非负');
                return this.numPoints?points(measure(this,'approxPolyDP',[epsilon,!!closed])):[];
            };
            cp.approxPolyDPContour=function (epsilon,closed) {return new cv.Contour(this.approxPolyDP(epsilon,closed));};
            cp.arcLength=function (closed) {return this.numPoints?measure(this,'arcLength',[!!closed]):0;};
            cp.boundingRect=function () {return this.numPoints?rect.apply(null,measure(this,'boundingRect')):new cv.Rect(0,0,0,0);};
            cp.convexHullIndices=function (clockwise) {
                return this.numPoints?measure(this,'convexHullIndices',[!!clockwise]):[];
            };
            cp.convexHull=function (clockwise) {
                var p=this._points;
                return new cv.Contour(this.convexHullIndices(clockwise).map(function (i) {return [p[2*i],p[2*i+1]];}));
            };
            cp.convexityDefects=function (indices) {
                if (!Array.isArray(indices)) throw new TypeError('凸包索引需要数组');
                var n=this.numPoints;
                indices.forEach(function (i) {index(i,n);});
                if (n<4 || indices.length<3) return [];
                var flat=measure(this,'convexityDefects',indices),out=[];
                for (var i=0;i<flat.length;i+=4) out.push(new cv.Vec4(flat.slice(i,i+4)));
                return out;
            };
            function rotated(c,op) {
                var v=measure(c,op);
                return new cv.RotatedRect(new cv.Point2(v[0],v[1]),new cv.Size(v[2],v[3]),v[4]);
            }
            cp.fitEllipse=function () {
                if (this.numPoints<5) throw new RangeError('拟合椭圆至少需要 5 个点');
                return rotated(this,'fitEllipse');
            };
            cp.minAreaRect=function () {return rotated(this,'minAreaRect');};
            cp.minEnclosingCircle=function () {
                var v=measure(this,'minEnclosingCircle');
                return {center:new cv.Point2(v[0],v[1]),radius:v[2]};
            };
            cp.minEnclosingTriangle=function () {return points(measure(this,'minEnclosingTriangle'));};
            cp.matchShapes=function (other,method) {
                if (!(other instanceof cv.Contour) || !other.numPoints) throw new TypeError('需要非空轮廓');
                return measure(this,'matchShapes',[other._points,int(method)]);
            };
            cp.moments=function () {return new cv.Moments(this.numPoints?measure(this,'moments'):null);};
            cp.pointPolygonTest=function (pt,distance) {return measure(this,'pointPolygonTest',xy(pt).concat(!!distance));};
            mp.findContours=function (mode,method,offset) {
                var p=offset?xy(offset):[0,0],tree=nextTree++;
                return parse(host().findContours(nativeMat(this),int(mode),int(method),int(p[0]),int(p[1])))
                    .map(function (row,i) {return init(Object.create(cp),row[0],row[1],tree,i);});
            };
            mp.drawContours=function (contours,ink,idx,level,offset,line,thickness,shift) {
                if (!Array.isArray(contours)) throw new TypeError('drawContours 需要 Contour[]');
                idx=int(choose(idx,-1));
                if (idx!==-1) index(idx,contours.length);
                level=int(choose(level,2147483647));
                if (level<0) throw new RangeError('maxLevel 需要非负整数');
                var p=offset?xy(offset):[0,0],map={};
                contours.forEach(function (c,i) {
                    if (!(c instanceof cv.Contour)) throw new TypeError('drawContours 需要 Contour[]');
                    if (c._tree) map[c._tree+':'+c._index]=i;
                });
                // Hierarchy indices refer to the original findContours output.
                // A caller may pass a subset, reorder it, or combine several trees.
                var paths=contours.filter(function (c,i) {
                    if (idx===-1 && level===2147483647) return true;
                    for (var depth=0;depth<=level && depth<contours.length;depth++) {
                        if (i===idx) return true;
                        i=map[c._tree+':'+c.hierarchy.at(3)];
                        if (i===undefined) return idx===-1;
                        c=contours[i];
                    }
                    return false;
                }).map(function (c) {return c._points;});
                host().drawContours(nativeMat(this),JSON.stringify(paths),JSON.stringify([color(ink),
                    int(p[0]),int(p[1]),int(choose(line,8)),int(choose(thickness,1)),int(choose(shift,0))]));
            };
        })();

        // File-only OpenCV videoio. Keep the same handle for reads, seeks and release.
        (function videoIO() {
            var nativeVideo;
            function backend() {
                if (!nativeVideo) nativeVideo=hostClass('OpenCvVideoJs');
                return nativeVideo;
            }
            function local(path) {
                if (typeof path==='number') throw new TypeError('此构建仅支持本地视频文件，不支持摄像头端口');
                if (typeof path!=='string' || !path || (/^[a-z][a-z0-9+.-]*:/i.test(path) && !/^file:\/\/\//.test(path)))
                    throw new TypeError('需要本地视频文件路径');
                return file(path);
            }
            function handle(self) {
                if (!self._video) throw new Error('视频对象已释放');
                return self._video;
            }
            function property(id) {return Number(handle(this).get(int(id)));}
            function change(id, value) {return !!handle(this).set(int(id),num(value));}
            function release() {
                if (this._video) {
                    this._video.release();
                    this._video=null;
                }
            }
            function deferred(method) {
                return function () {
                    var self=this,args=arguments;
                    return Promise.resolve().then(function () {return method.apply(self,args);});
                };
            }

            cv.VideoCapture=function VideoCapture(path) {
                if (!(this instanceof VideoCapture)) throw new TypeError('请用 new cv.VideoCapture() 打开视频');
                var filename=local(path);
                this._video=backend().openCapture(filename);
            };
            var capture=cv.VideoCapture.prototype;
            capture.get=property;
            capture.set=change;
            capture.read=function () {return wrap(handle(this).read());};
            capture.reset=function () {handle(this).reset();};
            capture.release=release;

            cv.VideoWriter=function VideoWriter(path,code,fps,frameSize,isColor) {
                if (!(this instanceof VideoWriter)) throw new TypeError('请用 new cv.VideoWriter() 创建视频');
                var filename=local(path), dims=wh(frameSize);
                if (isColor!==undefined && typeof isColor!=='boolean') throw new TypeError('isColor 需要布尔值');
                this._video=backend().openWriter(filename,int(code),num(fps),dims[0],dims[1],choose(isColor,true));
            };
            cv.VideoWriter.fourcc=function (code) {
                if (typeof code!=='string' || !/^[\x20-\x7e]{4}$/.test(code))
                    throw new TypeError('fourcc 需要四个 ASCII 字符');
                return code.charCodeAt(0)|(code.charCodeAt(1)<<8)|(code.charCodeAt(2)<<16)|(code.charCodeAt(3)<<24);
            };
            var writer=cv.VideoWriter.prototype;
            writer.get=property;
            writer.set=change;
            writer.write=function (img) {handle(this).write(nativeMat(img));};
            writer.release=release;
            if (typeof Promise==='function') {
                capture.readAsync=deferred(capture.read);
                capture.setAsync=deferred(capture.set);
                writer.writeAsync=deferred(writer.write);
            }
        })();

        // Legacy names use OpenCV 5 algorithm handles. Mat addresses never enter JavaScript.
        function legacyHandle() {
            var Host=hostClass('OpenCvLegacyJs');
            return new Host();
        }
        function legacyCall(handle,op,options,inputs,outputs) {
            inputs=inputs||[]; outputs=outputs||[];
            if (inputs.length>8 || outputs.length>4) throw new RangeError('OpenCV 矩阵数量超出限制');
            var result=handle.call(op,JSON.stringify(options||{}),
                opt(inputs[0]),opt(inputs[1]),opt(inputs[2]),opt(inputs[3]),
                opt(inputs[4]),opt(inputs[5]),opt(inputs[6]),opt(inputs[7]),
                opt(outputs[0]),opt(outputs[1]),opt(outputs[2]),opt(outputs[3]));
            outputs.forEach(function (m) {if(m) describe(m);});
            return parse(result);
        }

        (function cascades() {
            function models(prefix, names) {
                names.split(' ').forEach(function (key) {
                    var path=prefix+'cascade_'+key+'.xml';
                    var name=(prefix+'_'+key).toUpperCase().replace('LICENSE_PLATE','LICENCE_PLATE');
                    Object.defineProperty(cv,name,{enumerable:true,get:function () {
                        return String(hostClass('OpenCvLegacyJs').model(path));
                    }});
                });
            }
            models('haar','eye eye_tree_eyeglasses frontalcatface frontalcatface_extended frontalface_alt frontalface_alt2 frontalface_alt_tree frontalface_default fullbody lefteye_2splits license_plate_rus_16stages lowerbody profileface righteye_2splits russian_plate_number smile upperbody');
            models('lbp','frontalcatface frontalface frontalface_improved profileface silverware');
            cv.CascadeClassifier=function CascadeClassifier(xml) {
                if (!(this instanceof CascadeClassifier)) throw new TypeError('请用 new cv.CascadeClassifier()');
                var path=file(xml);
                this._handle=legacyHandle();
                try {legacyCall(this._handle,'cascade.load',{path:path});}
                catch (e) {this._handle.close();this._handle=null;throw e;}
            };
            var cp=cv.CascadeClassifier.prototype;
            cp.release=function () {
                if (this._handle) this._handle.close();
                this._handle=null;
            };
            function detect(reject) {
                return function (img,scale,neighbors,flags,min,max) {
                    if (!this._handle) throw new Error('级联分类器已释放');
                    var p={scale:num(choose(scale,1.1)),neighbors:int(choose(neighbors,3)),flags:int(choose(flags,0)),
                        min:min?wh(min):[0,0],max:max?wh(max):[0,0]};
                    var r=legacyCall(this._handle,reject?'cascade.reject':'cascade.detect',p,[img]);
                    var objects=r[0].map(function (b) {return rect(b[0],b[1],b[2],b[3]);});
                    return reject?{objects:objects,rejectLevels:r[1],levelWeights:r[2]}:{objects:objects,numDetections:r[1]};
                };
            }
            cp.detectMultiScale=detect(false);
            cp.detectMultiScaleWithRejectLevels=detect(true);
        })();

        (function machineLearning() {
            var params=['c','coef0','degree','gamma','nu','p','kernelType','classWeights','svmType'];
            function invoke(self,op,args,input,output) {
                if (!self._handle) throw new Error('SVM 已释放');
                return legacyCall(self._handle,'svm.'+op,args || {},input || [],output || []);
            }
            function ParamGrid(minVal,maxVal,logStep) {
                if (!(this instanceof ParamGrid)) throw new TypeError('请用 new cv.ParamGrid()');
                if (arguments.length===1) {
                    var handle=legacyHandle(), grid;
                    try { grid=legacyCall(handle,'svm.grid',{id:index(minVal,6)},[],[]); }
                    finally { handle.close(); }
                    minVal=grid[0];maxVal=grid[1];logStep=grid[2];
                }
                this.minVal=num(minVal);this.maxVal=num(maxVal);this.logStep=num(logStep);
                if (logStep>1 && (minVal<=0 || maxVal<minVal)) throw new RangeError('ParamGrid 搜索区间无效');
            }
            function vector(v,check) {
                if (v==null) return [];
                if (!Array.isArray(v)) throw new TypeError('TrainData 参数需要数组');
                return v.map(check);
            }
            function indices(v,n) {
                var seen={};
                return vector(v,function (id) {
                    index(id,n);
                    if (seen[id]) throw new RangeError('TrainData 索引不能重复');
                    seen[id]=true;
                    return id;
                });
            }
            function TrainData(samples,layout,responses,varIdx,sampleIdx,sampleWeights,varType) {
                if (!(this instanceof TrainData)) throw new TypeError('请用 new cv.TrainData()');
                nativeMat(samples);nativeMat(responses);
                this.samples=samples;this.layout=index(layout,2);this.responses=responses;
                var count=layout===cv.ml.ROW_SAMPLE?samples.rows:samples.cols;
                var vars=layout===cv.ml.ROW_SAMPLE?samples.cols:samples.rows;
                if (!count || !vars || samples.channels!==1 || samples.dims!==2 ||
                    responses.rows*responses.cols!==count || (responses.rows!==1 && responses.cols!==1) ||
                    (responses.type!==cv.CV_32F && responses.type!==cv.CV_32S))
                    throw new RangeError('TrainData 每个样本需要一个 CV_32S 分类或 CV_32F 数值响应');
                this.varIdx=indices(varIdx,vars);
                this.sampleIdx=indices(sampleIdx,count);
                this.sampleWeights=vector(sampleWeights,num);
                if (this.sampleWeights.length && this.sampleWeights.length!==count)
                    throw new RangeError('TrainData 样本权重数量不符');
                this.varType=vector(varType,function (v) {return index(v,2);});
                if (!this.varType.length) {
                    for(var i=0;i<vars;i++) this.varType.push(cv.ml.VAR_ORDERED);
                    this.varType.push(responses.type===cv.CV_32S?cv.ml.VAR_CATEGORICAL:cv.ml.VAR_ORDERED);
                }
                if (this.varType.length!==vars+1) throw new RangeError('TrainData 变量类型应包括全部特征和响应');
            }
            function dataArgs(data) {
                if (!(data instanceof TrainData)) throw new TypeError('需要 cv.TrainData');
                nativeMat(data.samples);nativeMat(data.responses);
                var args={layout:data.layout,varType:data.varType};
                ['varIdx','sampleIdx','sampleWeights'].forEach(function (key) {
                    if (data[key].length) args[key]=data[key];
                });
                return args;
            }
            function configure(self,op,argv) {
                var opts=argv.length===1 && argv[0] && typeof argv[0]==='object'?argv[0]:null;
                var args={},input=[];
                params.forEach(function (key,i) {
                    var v=opts?opts[key]:argv[i];
                    if (v===undefined) return;
                    if (key==='classWeights') {
                        nativeMat(v);input.push(v);args.weights=1;
                    } else args[key]=(key==='kernelType' || key==='svmType')?int(v):num(v);
                });
                invoke(self,op,args,input);
            }
            function SVM() {
                if (!(this instanceof SVM)) throw new TypeError('请用 new cv.SVM()');
                Object.defineProperty(this,'_handle',{value:legacyHandle(),writable:true});
                try {configure(this,'init',arguments);}
                catch (e) {this.release();throw e;}
            }
            var p=SVM.prototype;
            p.release=function () {
                if (this._handle) this._handle.close();
                this._handle=null;
            };
            p.setParams=function () {configure(this,'set',arguments);};
            params.concat(['varCount','isTrained']).forEach(function (key) {
                Object.defineProperty(p,key,{get:function () {
                    if (key==='classWeights') return oneOutput(this,'weights');
                    return invoke(this,'info')[key];
                }});
            });
            p.train=function (data,layout,labels) {
                if (data instanceof Mat) data=new TrainData(data,layout,labels);
                else if (int(choose(layout,0))!==0) throw new RangeError('OpenCV SVM 不支持增量训练标志');
                return invoke(this,'train',dataArgs(data),[data.samples,data.responses]);
            };
            p.trainAuto=function (data,folds,c,gamma,pGrid,nu,coef,degree,balanced) {
                var args=dataArgs(data);
                args.folds=int(choose(folds,10));
                if (balanced!==undefined && typeof balanced!=='boolean') throw new TypeError('balanced 需要布尔值');
                args.balanced=balanced?1:0;
                [c,gamma,pGrid,nu,coef,degree].forEach(function (grid,i) {
                    if (grid==null) return;
                    if (!(grid instanceof ParamGrid)) throw new TypeError('搜索参数需要 cv.ParamGrid');
                    args['grid'+i]=[num(grid.minVal),num(grid.maxVal),num(grid.logStep)];
                });
                return invoke(this,'trainAuto',args,[data.samples,data.responses]);
            };
            if (typeof Promise==='function') {
                ['train','trainAuto'].forEach(function (name) {
                    p[name+'Async']=function () {
                        var self=this,args=arguments;
                        return Promise.resolve().then(function () {return self[name].apply(self,args);});
                    };
                });
            }
            p.predict=function (samples,flags) {
                var single=Array.isArray(samples);
                flags=int(choose(flags,0));
                if (flags!==0 && flags!==cv.statModel.RAW_OUTPUT) throw new RangeError('SVM 不支持该预测标志');
                if (single) samples=new Mat([samples.map(num)],cv.CV_32F);
                else nativeMat(samples);
                try {
                    var values=invoke(this,'predict',{flags:flags},[samples]);
                    return single?values[0]:values;
                } finally { if (single) samples.release(); }
            };
            p.load=function (path) {invoke(this,'load',{path:file(path)});};
            p.save=function (path) {invoke(this,'save',{path:file(path)});};
            function oneOutput(self,op) {
                var out=new Mat();
                try {invoke(self,op,{},[],[out]);return out;}
                catch(e) {out.release();throw e;}
            }
            p.getSupportVectors=function () {return oneOutput(this,'support');};
            p.getDecisionFunction=function (id) {
                var args={index:int(choose(id,0))},alpha=new Mat(),svidx=new Mat();
                try {
                    var rho=invoke(this,'function',args,[],[alpha,svidx]);
                    return {rho:rho,alpha:alpha,svidx:svidx};
                } catch (e) {alpha.release();svidx.release();throw e;}
            };
            p.calcError=function (data,test) {
                var args=dataArgs(data);
                if (typeof test!=='boolean') throw new TypeError('calcError 需要布尔参数 test');
                args.test=test?1:0;
                var out=new Mat();
                try {
                    var error=invoke(this,'error',args,[data.samples,data.responses],[out]);
                    return {error:error,responses:out};
                } catch (e) {out.release();throw e;}
            };
            var kinds=['C_SVC','NU_SVC','ONE_CLASS','EPS_SVR','NU_SVR'];
            kinds.forEach(function (name,i) {cv.ml.SVM[name]=100+i;});
            Object.keys(cv.ml.SVM).forEach(function (key) {SVM[key]=cv.ml.SVM[key];});
            cv.SVM=SVM;
            cv.TrainData=TrainData;
            cv.ParamGrid=ParamGrid;
        })();

        (function featureExtensions() {
            function call(self,op,args,input,output) {
                if (!self._handle) throw new Error('检测器已释放');
                return legacyCall(self._handle,'feature.'+op,args||{},input||[],output||[]);
            }
            function release() {
                if (this._handle) this._handle.close();
                this._handle=null;
                this._generation=null;
            }
            function open(self,type,names,defaults,args) {
                var options=args[0], config={kind:type};
                if (!options || typeof options!=='object' ||
                    (type==='HOG' && options.width!==undefined)) options=null;
                names.forEach(function (name,i) {
                    var v=choose(options?options[name]:args[i],defaults[i]);
                    if (defaults[i] instanceof cv.Size) {
                        config[name]=wh(v);
                        self[name]=new cv.Size(v.width,v.height);
                    } else if (typeof defaults[i]==='boolean') {
                        if (typeof v!=='boolean' && v!==0 && v!==1) throw new TypeError(name+' 需要布尔值');
                        config[name]=v?1:0;
                        self[name]=!!v;
                    } else self[name]=config[name]=num(v);
                });
                self._handle=legacyHandle();
                try {call(self,'create',config);}
                catch (e) {release.call(self); throw e;}
            }
            function asyncMethods(proto,names) {
                if (typeof Promise!=='function') return;
                names.split(' ').forEach(function (key) {
                    proto[key+'Async']=function () {
                        var self=this,args=arguments;
                        return Promise.resolve().then(function () {return self[key].apply(self,args);});
                    };
                });
            }
            function point(v) {return new cv.Point2(v[0],v[1]);}
            function box(v) {return rect(v[0],v[1],v[2],v[3]);}
            function detect(image) {
                var result=call(this,'detect',{},[image]),generation=this._generation={};
                return result.map(function (v,i) {
                    var key=new cv.KeyPoint(point(v),v[2],v[3],v[4],v[5],v[6]);
                    key.localId=i;
                    Object.defineProperty(key,'_featureGeneration',{value:generation});
                    return key;
                });
            }
            function compute(image,points) {
                var current=this._generation;
                var ids=points.map(function (p) {
                    if (!current || p._featureGeneration!==current)
                        throw new TypeError('compute 需要此检测器最近一次 detect 返回的关键点');
                    return int(p.localId);
                });
                var result=new cv.Mat();
                try {call(this,'compute',{ids:ids},[image],[result]); return result;}
                catch (e) {result.release();throw e;}
            }
            function register(kind,features,keys,defaults) {
                var names=keys.split(' ');
                function Detector() {
                    if (!(this instanceof Detector)) throw new TypeError('请用 new 创建检测器');
                    open(this,kind,names,defaults,arguments);
                }
                var proto=Detector.prototype=Object.create(
                    (features?cv.FeatureDetector:cv.KeyPointDetector).prototype);
                proto.constructor=Detector;
                proto.release=release;
                proto.detect=detect;
                if (features) proto.compute=compute;
                asyncMethods(proto,features?'detect compute':'detect');
                cv[kind+'Detector']=Detector;
            }
            register('AGAST',false,'threshold nonmaxSuppression type',[10,true,3]);
            register('BRISK',true,'thresh octaves patternScale',[30,3,1]);
            register('SURF',true,'hessianThreshold nOctaves nOctaveLayers extended upright',[100,4,3,false,false]);
            register('AKAZE',true,'descriptorType descriptorSize descriptorChannels threshold nOctaves nOctaveLayers diffusivity',
                [5,0,3,0.001,4,4,1]);
            register('KAZE',true,'extended upright threshold nOctaves nOctaveLayers diffusivity',
                [false,false,0.001,4,4,1]);
            register('MSER',false,'delta minArea maxArea maxVariation minDiversity maxEvolution areaThreshold minMargin edgeBlurSize',
                [5,60,14400,0.25,0.2,200,1.01,0.003,5]);
            cv.MSERDetector.prototype.detectRegions=function (image) {
                var v=call(this,'regions',{},[image]);
                return {msers:v[0].map(function (pts) {return pts.map(point);}),bboxes:v[1].map(box)};
            };
            asyncMethods(cv.MSERDetector.prototype,'detectRegions');

            cv.DetectionROI=function DetectionROI() {
                this.scale=1;
                this.locations=[];
                this.confidences=[];
            };
            var hogKeys=('winSize blockSize blockStride cellSize nbins derivAperture winSigma '+
                'histogramNormType L2HysThreshold gammaCorrection nlevels signedGradient').split(' ');
            cv.HOGDescriptor=function HOGDescriptor() {
                if (!(this instanceof HOGDescriptor)) throw new TypeError('请用 new cv.HOGDescriptor()');
                open(this,'HOG',hogKeys,[new cv.Size(64,128),new cv.Size(16,16),new cv.Size(8,8),
                    new cv.Size(8,8),9,1,-1,0,0.2,true,64,false],arguments);
            };
            function searchArgs(hit,stride,padding,locations) {
                var cfg={hit:num(choose(hit,0)),padding:padding?wh(padding):[0,0],
                    locations:(locations||[]).map(xy)};
                if (stride && (stride.width || stride.height)) cfg.stride=wh(stride);
                return cfg;
            }
            var hp=cv.HOGDescriptor.prototype;
            hp.release=release;
            hp.checkDetectorSize=function () {return call(this,'check');};
            hp.getDefaultPeopleDetector=function () {return call(this,'defaultPeople');};
            hp.getDaimlerPeopleDetector=function () {return call(this,'daimlerPeople');};
            hp.setSVMDetector=function (weights) {
                call(this,'setWeights',{weights:Array.prototype.map.call(weights,num)});
            };
            hp.load=function (path) {
                var v=call(this,'load',{path:file(path)}),self=this;
                hogKeys.forEach(function (key,i) {
                    self[key]=i<4?new cv.Size(v[2*i],v[2*i+1]):
                        (key==='signedGradient'||key==='gammaCorrection'?!!v[i+4]:v[i+4]);
                });
            };
            hp.save=function (path) {call(this,'save',{path:file(path)});};
            hp.compute=function (img,stride,padding,locations) {
                return call(this,'hogCompute',searchArgs(0,stride,padding,locations),[img]);
            };
            hp.computeGradient=function (img,tl,br) {
                var grad=new cv.Mat(),angle=new cv.Mat();
                try {
                    call(this,'gradient',{padding:tl?wh(tl):[0,0],paddingBR:br?wh(br):[0,0]},[img],[grad,angle]);
                    return {grad:grad,angleOfs:angle};
                } catch (e) {grad.release();angle.release();throw e;}
            };
            hp.detect=function (img,hit,stride,padding,locations) {
                var v=call(this,'hogDetect',searchArgs(hit,stride,padding,locations),[img]);
                return {foundLocations:v[0].map(point),weights:v[1]};
            };
            hp.detectROI=function (img,locations,hit,stride,padding) {
                var v=call(this,'roi',searchArgs(hit,stride,padding,locations),[img]);
                return {foundLocations:v[0].map(point),confidences:v[1]};
            };
            hp.detectMultiScale=function (img,hit,stride,padding,scale,group,mean) {
                var args=searchArgs(hit,stride,padding);
                args.scale=num(choose(scale,1.05));
                args.group=num(choose(group,2));
                args.mean=mean?1:0;
                var v=call(this,'multi',args,[img]);
                return {foundLocations:v[0].map(box),foundWeights:v[1]};
            };
            hp.detectMultiScaleROI=function (img,hit,group) {
                var args=searchArgs(hit);
                args.group=int(choose(group,0));
                return call(this,'multiROI',args,[img]).map(box);
            };
            hp.groupRectangles=function (rects,weights,group,eps) {
                return call(this,'group',{rects:rects.map(function (r) {
                    return [int(r.x),int(r.y),int(r.width),int(r.height)];
                }),weights:weights.map(num),group:int(group),eps:num(eps)}).map(box);
            };
            asyncMethods(hp,'compute computeGradient detect detectROI detectMultiScale detectMultiScaleROI groupRectangles');
        })();

        (function legacyTracking() {
            var fields={
                KCF:['sigma','lambda','interp_factor','output_sigma_factor','pca_learning_rate','resize',
                    'split_coeff','wrap_kernel','compress_feature','max_patch_size','compressed_size',
                    'desc_pca','desc_npca','detect_thresh'],
                Boosting:['numClassifiers','samplerOverlap','samplerSearchFactor','iterationInit','featureSetNumFeatures']
            },defaults={};
            function parameters(name,out,options) {
                if (options===undefined) options={};
                if (!options || typeof options!=='object' || Array.isArray(options))
                    throw new TypeError('Tracker'+name+' 需要参数对象');
                var keys=fields[name],opts=defaults[name];
                Object.keys(options).forEach(function (key) {
                    if (keys.indexOf(key)<0) throw new TypeError('Tracker'+name+' 未知参数 '+key);
                });
                if (!opts) {
                    var h=legacyHandle();
                    try {opts=defaults[name]=legacyCall(h,'tracker.defaults',{name:name},[],[]);}
                    finally {h.close();}
                }
                keys.forEach(function (key,i) {
                    var v=options[key];
                    if (name==='KCF' && i>=5 && i<=8) {
                        if (v===undefined) v=!!opts[i];
                        if (typeof v!=='boolean') throw new TypeError('TrackerKCF '+key+' 需要布尔值');
                        out[key]=v;
                    } else {
                        if (name==='Boosting' && i===4 && v===undefined)
                            v=out.numClassifiers*10+out.iterationInit;
                        var integral=name==='Boosting'?(i===0 || i>=3):(i>=9 && i<=12);
                        out[key]=(integral?int:num)(choose(v,opts[i]));
                    }
                });
            }
            cv.TrackerKCFParams=function TrackerKCFParams(opts) {
                if (!(this instanceof TrackerKCFParams)) throw new TypeError('请用 new cv.TrackerKCFParams()');
                parameters('KCF',this,opts);
            };
            cv.TrackerBoostingParams=function TrackerBoostingParams(opts) {
                if (!(this instanceof TrackerBoostingParams)) throw new TypeError('请用 new cv.TrackerBoostingParams()');
                parameters('Boosting',this,opts);
            };
            function setup(self,name,options) {
                var args={name:name};
                if (fields[name]) {
                    var opts=new cv['Tracker'+name+'Params'](options);
                    fields[name].forEach(function (key) {
                        var v=opts[key];
                        args[key]=typeof v==='boolean'?(v?1:0):v;
                    });
                } else if (name==='MedianFlow' && options!==undefined) {
                    args.pointsInGrid=int(options);
                    if (args.pointsInGrid<2 || args.pointsInGrid>32)
                        throw new RangeError('TrackerMedianFlow 网格边长需要在 2 至 32 之间');
                }
                Object.defineProperty(self,'_args',{value:args});
                Object.defineProperty(self,'_handle',{value:null,writable:true});
            }
            cv.TrackerKCF=function TrackerKCF(opts) {
                if (!(this instanceof TrackerKCF)) throw new TypeError('请用 new cv.TrackerKCF()');
                setup(this,'KCF',opts);
            };
            cv.TrackerBoosting=function TrackerBoosting(opts) {
                if (!(this instanceof TrackerBoosting)) throw new TypeError('请用 new cv.TrackerBoosting()');
                setup(this,'Boosting',opts);
            };
            cv.TrackerMedianFlow=function TrackerMedianFlow(pointsInGrid) {
                if (!(this instanceof TrackerMedianFlow)) throw new TypeError('请用 new cv.TrackerMedianFlow()');
                setup(this,'MedianFlow',pointsInGrid);
            };
            cv.TrackerTLD=function TrackerTLD() {
                if (!(this instanceof TrackerTLD)) throw new TypeError('请用 new cv.TrackerTLD()');
                setup(this,'TLD');
            };
            function init(frame,box) {
                nativeMat(frame);
                if (!box) throw new TypeError('需要跟踪区域 Rect');
                var args={x:int(box.x),y:int(box.y),width:int(box.width),height:int(box.height)};
                var params=this._args;
                Object.keys(params).forEach(function (key) {args[key]=params[key];});
                var candidate=legacyHandle();
                try {
                    if (!legacyCall(candidate,'tracker.init',args,[frame],[])) return false;
                    this.clear();
                    this._handle=candidate;
                    candidate=null;
                    return true;
                } finally {if (candidate) candidate.close();}
            }
            function update(frame) {
                if (!this._handle) throw new Error('请先初始化 Tracker'+this._args.name);
                nativeMat(frame);
                var b=legacyCall(this._handle,'tracker.update',{},[frame],[]);
                return rect(b[0],b[1],b[2],b[3]);
            }
            function clear() {
                if (this._handle) this._handle.close();
                this._handle=null;
            }
            [cv.TrackerKCF,cv.TrackerBoosting,cv.TrackerMedianFlow,cv.TrackerTLD].forEach(function (ctor) {
                ctor.prototype.init=init;
                ctor.prototype.update=update;
                ctor.prototype.clear=clear;
            });
        })();

        (function superpixelSegmentation() {
            function run(self,op,params,images,outputs) {
                if (!self._handle) throw new Error('超像素检测器已释放');
                return legacyCall(self._handle,'superpixel.'+op,params||{},images||[],outputs||[]);
            }
            function release() {
                if (this._handle) this._handle.close();
                this._handle=null;
                this.image=null;
            }
            function snapshot(self,op) {
                // Each read returns an independently owned Mat. Its contents
                // remain valid after another iteration or detector.release().
                var output=new cv.Mat();
                try {run(self,op,{},[],[output]); return output;}
                catch (e) {output.release(); throw e;}
            }
            function register(kind,names,defaults,iterations) {
                function Superpixel(image) {
                    if (!(this instanceof Superpixel)) throw new TypeError('请用 new 创建超像素检测器');
                    nativeMat(image);
                    var args=arguments,options=args[1],cfg={kind:kind},self=this;
                    if (!options || typeof options!=='object') options=null;
                    names.forEach(function (name,i) {
                        var v=choose(options?options[name]:args[i+1],defaults[i]);
                        if (name==='doubleStep') {
                            if (typeof v!=='boolean' && v!==0 && v!==1) throw new TypeError('doubleStep 需要布尔值');
                            self[name]=!!v;
                            cfg[name]=v?1:0;
                        } else {
                            if (v===undefined) throw new TypeError('Superpixel'+kind+' 缺少 '+name);
                            self[name]=cfg[name]=num(v);
                        }
                    });
                    this.image=image;
                    this._handle=legacyHandle();
                    try {this.numCalculatedSuperpixels=run(this,'create',cfg,[image]);}
                    catch (e) {release.call(this); throw e;}
                }
                var proto=Superpixel.prototype;
                proto.iterate=function (n) {
                    this.numCalculatedSuperpixels=run(this,'iterate',{iterations:int(choose(n,iterations))});
                };
                proto.release=release;
                Object.defineProperty(proto,'labels',{get:function () {return snapshot(this,'labels');}});
                Object.defineProperty(proto,'labelContourMask',{get:function () {return snapshot(this,'contour');}});
                cv['Superpixel'+kind]=Superpixel;
            }
            cv.SLIC=100;
            cv.SLICO=101;
            cv.MSLIC=102;
            register('SLIC',['algorithm','regionSize','ruler'],[cv.SLICO,10,10],10);
            register('LSC',['regionSize','ratio'],[10,0.075],10);
            register('SEEDS',['num_superpixels','num_levels','prior','histogramBins','doubleStep'],
                [undefined,undefined,2,5,false],4);
            cv.xmodules.ximgproc=true;
        })();

        // Android HighGUI. Java constructors are tracked by ScriptJavaResources
        // in all three engines, so each execution owns and closes its windows.
        (function () {
            var windows;
            function session() {
                if (!windows) {
                    var Host=hostClass('OpenCvWindowJs');
                    var engines=node ? g.__ajsBuiltinModules.engines : g.engines;
                    windows=new Host(int(Number(engines.myEngine().id)),node ? 'node' : quick ? 'quickjs' : 'rhino');
                }
                return windows;
            }
            function title(value) {
                if (typeof value!=='string' || !value.trim()) throw new TypeError('OpenCV 窗口名需要非空字符串');
                return value;
            }
            cv.imshow=function (name,image) {
                var id=title(name), mat=nativeMat(image);
                session().show(id,mat);
            };
            cv.imshowWait=function (name,image) {
                var id=title(name), mat=nativeMat(image);
                session().showAndWait(id,mat);
            };
            cv.moveWindow=function (name,x,y) {
                var id=title(name);
                session().move(id,int(x),int(y));
            };
            cv.destroyWindow=function (name) {
                var id=title(name);
                if (windows) windows.destroy(id);
            };
            cv.destroyAllWindows=function () {if (windows) windows.destroyAll();};
            cv.waitKeyEx=function (delay) {
                var ms=int(choose(delay,0));
                return windows ? Number(windows.readKey(ms)) : -1;
            };
            cv.waitKey=function (delay) {
                var key=cv.waitKeyEx(delay);
                return key<0 ? -1 : key&255;
            };
        })();

        // MIL uses the main video module. MultiTracker also accepts legacy trackers.
        (function milTracking() {
            var bridge,defaults;
            var fields=['samplerInitInRadius','samplerSearchWinSize','samplerTrackInRadius',
                'samplerInitMaxNegNum','samplerTrackMaxPosNum','samplerTrackMaxNegNum','featureSetNumFeatures'];
            function backend() {
                if (!bridge) bridge=hostClass('OpenCvVideoJs');
                return bridge;
            }
            cv.TrackerMILParams=function TrackerMILParams(options) {
                if (!(this instanceof TrackerMILParams)) throw new TypeError('请用 new cv.TrackerMILParams()');
                if (options===undefined) options={};
                if (!options || typeof options!=='object' || Array.isArray(options)) throw new TypeError('MIL 需要参数对象');
                Object.keys(options).forEach(function (k) {
                    if (fields.indexOf(k)===-1) throw new TypeError('未知 MIL 参数 '+k);
                });
                if (!defaults) defaults=parse(backend().milDefaults());
                for (var i=0;i<fields.length;i++) {
                    var k=fields[i],value=choose(options[k],defaults[i]);
                    this[k]=i<3 ? num(value) : int(value);
                }
            };
            cv.TrackerMIL=function TrackerMIL(options) {
                if (!(this instanceof TrackerMIL)) throw new TypeError('请用 new cv.TrackerMIL()');
                var p=new cv.TrackerMILParams(options);
                this._mil=backend().createMil(p.samplerInitInRadius,p.samplerSearchWinSize,p.samplerTrackInRadius,
                    p.samplerInitMaxNegNum,p.samplerTrackMaxPosNum,p.samplerTrackMaxNegNum,p.featureSetNumFeatures);
            };
            cv.TrackerMIL.prototype.init=function (frame,box) {
                this._mil.init(nativeMat(frame),int(box.x),int(box.y),int(box.width),int(box.height));
                return true;
            };
            cv.TrackerMIL.prototype.update=function (frame) {
                var box=parse(this._mil.update(nativeMat(frame)));
                return rect(box[0],box[1],box[2],box[3]);
            };
            cv.TrackerMIL.prototype.clear=function () {this._mil.clear();};
            cv.MultiTracker=function MultiTracker() {
                if (!(this instanceof MultiTracker)) throw new TypeError('请用 new cv.MultiTracker()');
                this._targets=[];
            };
            function checkFrame(self,frame) {
                nativeMat(frame);
                if (self._targets.length && (frame.rows!==self._rows || frame.cols!==self._cols))
                    throw new RangeError('MultiTracker 跟踪帧尺寸须与初始帧一致');
            }
            var multi=cv.MultiTracker.prototype;
            var names={BOOSTING:'TrackerBoosting',KCF:'TrackerKCF',MEDIANFLOW:'TrackerMedianFlow',TLD:'TrackerTLD',Mil:'TrackerMIL'};
            Object.keys(names).forEach(function (algorithm) {
                multi['add'+algorithm]=function (frame,box) {
                    checkFrame(this,frame);
                    if (this._targets.length>=8) throw new RangeError('MultiTracker 最多同时跟踪 8 个目标');
                    var tracker=new cv[names[algorithm]]();
                    if (!tracker.init(frame,box)) return false;
                    this._targets.push(tracker);
                    this._rows=frame.rows;
                    this._cols=frame.cols;
                    return true;
                };
            });
            multi.update=function (frame) {
                checkFrame(this,frame);
                return this._targets.map(function (tracker) {return tracker.update(frame);});
            };
            multi.clear=function () {
                this._targets.forEach(function (tracker) {tracker.clear();});
                this._targets.length=0;
            };
        })();

(function faceRecognizers() {
            function ready(self) {
                if (!self._face) throw new Error('FaceRecognizer 已释放');
                return self._face;
            }
            function initialize(self,params,threshold) {
                if (threshold!==undefined) params.threshold=num(threshold);
                var h=legacyHandle();
                try {legacyCall(h,'face.create',params);}
                catch (e) {h.close();throw e;}
                Object.defineProperty(self,'_face',{value:h,writable:true});
                Object.defineProperty(self,'_faceOptions',{value:params});
            }
            function FaceRecognizer() {
                if (!(this instanceof FaceRecognizer)) throw new TypeError('请用 new cv.FaceRecognizer()');
                // Generic load selects the saved type. Training a base instance uses OpenCV's standard LBPH.
                initialize(this,{kind:'auto'});
            }
            function EigenFaceRecognizer(components,threshold) {
                if (!(this instanceof EigenFaceRecognizer)) throw new TypeError('请用 new cv.EigenFaceRecognizer()');
                initialize(this,{kind:'eigen',num_components:int(choose(components,0))},threshold);
            }
            function FisherFaceRecognizer(components,threshold) {
                if (!(this instanceof FisherFaceRecognizer)) throw new TypeError('请用 new cv.FisherFaceRecognizer()');
                initialize(this,{kind:'fisher',num_components:int(choose(components,0))},threshold);
            }
            function LBPHFaceRecognizer(radius,neighbors,gridX,gridY,threshold) {
                if (!(this instanceof LBPHFaceRecognizer)) throw new TypeError('请用 new cv.LBPHFaceRecognizer()');
                initialize(this,{kind:'lbph',radius:int(choose(radius,1)),neighbors:int(choose(neighbors,8)),
                    grid_x:int(choose(gridX,8)),grid_y:int(choose(gridY,8))},threshold);
            }
            var p=FaceRecognizer.prototype;
            [EigenFaceRecognizer,FisherFaceRecognizer,LBPHFaceRecognizer].forEach(function (ctor) {
                ctor.prototype=Object.create(p);
                Object.defineProperty(ctor.prototype,'constructor',{value:ctor});
            });
            p.release=function () {
                if (this._face) this._face.close();
                this._face=null;
            };
            p.save=function (path) {legacyCall(ready(this),'face.save',{path:file(path)});};
            p.load=function (path) {
                var args={path:file(path)}, opts=this._faceOptions;
                Object.keys(opts).forEach(function (name) {args[name]=opts[name];});
                legacyCall(ready(this),'face.load',args);
            };
            p.predict=function (image) {
                return legacyCall(ready(this),'face.predict',{},[image]);
            };
            p.train=function (images,labels) {
                var old=ready(this);
                if (!Array.isArray(images) || !Array.isArray(labels) || !images.length ||
                    images.length!==labels.length || images.length>512)
                    throw new RangeError('FaceRecognizer 需要逐张对应的训练图和标签，范围为 1 到 512');
                // Keep the last usable model if a later batch is invalid or training fails.
                var candidate=legacyHandle();
                try {
                    legacyCall(candidate,'face.create',this._faceOptions);
                    for (var i=0;i<images.length;i+=8) {
                        var batch=images.slice(i,i+8);
                        legacyCall(candidate,'face.add',{labels:labels.slice(i,i+8).map(int)},batch);
                    }
                    legacyCall(candidate,'face.train',{});
                    this._face=candidate;
                    candidate=null;
                    old.close();
                } finally {if (candidate) candidate.close();}
            };
            if (typeof Promise==='function') {
                ['predict','train'].forEach(function (key) {
                    p[key+'Async']=function () {
                        var self=this,args=arguments;
                        return Promise.resolve().then(function () {return p[key].apply(self,args);});
                    };
                });
            }
            cv.FaceRecognizer=FaceRecognizer;
            cv.EigenFaceRecognizer=EigenFaceRecognizer;
            cv.FisherFaceRecognizer=FisherFaceRecognizer;
            cv.LBPHFaceRecognizer=LBPHFaceRecognizer;
            cv.xmodules.face=true;
        })();

        // OCRHMM uses the contrib text module and model files supplied by the caller.
        (function ocrHMM() {
            function alphabet(v) {
                if (typeof v!=='string' || !v.length || v.length>62 || /[^\x20-\x7e]/.test(v))
                    throw new TypeError('OCRHMM 需要 1 至 62 个可打印的 ASCII 字符');
                for (var i=0;i<v.length;i++) if (v.indexOf(v.charAt(i))!==i)
                    throw new TypeError('OCRHMM 字符表不能有重复字符');
                return v;
            }
            function asyncMethods(proto,methods) {
                if (typeof Promise!=='function') return;
                methods.forEach(function (name) {
                    proto[name+'Async']=function () {
                        var self=this, args=arguments;
                        return Promise.resolve().then(function () {return self[name].apply(self,args);});
                    };
                });
            }
            cv.createOCRHMMTransitionsTable=function (vocabulary,lexicon) {
                alphabet(vocabulary);
                if (!Array.isArray(lexicon) || !lexicon.length || lexicon.length>100000)
                    throw new TypeError('OCRHMM 词典必须为非空字符串数组');
                lexicon.forEach(function (word) {
                    if (typeof word!=='string' || !word.length)
                        throw new TypeError('OCRHMM 不接受空单词');
                    for (var j=0;j<word.length;j++) if (vocabulary.indexOf(word.charAt(j))<0)
                        throw new TypeError('OCRHMM 词典含有字符表之外的字符');
                });
                var result=new Mat(), h=legacyHandle();
                try {
                    legacyCall(h,'ocr.transitions',{vocabulary:vocabulary,lexicon:lexicon},[],[result]);
                    return result;
                } catch(e) {result.release();throw e;}
                finally {h.close();}
            };
            function session(owner) {
                if (!owner || !owner._ocr || owner._ocr.owners<=0)
                    throw new Error('OCRHMM 实例未加载或已释放');
                return owner._ocr;
            }
            function retain(owner,ref) {
                ref.owners++;
                Object.defineProperty(owner,'_ocr',{value:ref,writable:true});
            }
            function release() {
                var ref=this._ocr;
                if (!ref) return;
                this._ocr=null;
                if (--ref.owners===0) ref.handle.close();
            }
            function config(classifier,vocabulary,transitions,emissions,mode) {
                if (!(classifier instanceof OCRHMMClassifier)) throw new TypeError('需要 OCRHMMClassifier');
                if (int(choose(mode,0))!==0) throw new RangeError('仅支持 OCR_DECODER_VITERBI');
                var ref=session(classifier);
                legacyCall(ref.handle,'ocr.config',{vocabulary:alphabet(vocabulary)},[transitions,emissions]);
                return ref;
            }
            function OCRHMMClassifier(classifier,vocabulary,transitions,emissions,mode) {
                if (!(this instanceof OCRHMMClassifier)) throw new TypeError('请使用 new cv.OCRHMMClassifier()');
                retain(this,config(classifier,vocabulary,transitions,emissions,mode));
            }
            ['NM','CNN'].forEach(function (kind) {
                cv['loadOCRHMMClassifier'+kind]=function (path) {
                    var source=file(path), result=Object.create(OCRHMMClassifier.prototype), h=legacyHandle();
                    try {
                        legacyCall(h,'ocr.load'+kind,{path:source});
                        retain(result,{handle:h,owners:0});
                        return result;
                    } catch(e) {h.close();throw e;}
                };
            });
            var p=OCRHMMClassifier.prototype;
            p.release=release;
            p.eval=function (img) {
                var pairs=legacyCall(session(this).handle,'ocr.eval',{},[img]);
                return {classes:pairs.map(function (v) {return v[0];}),
                    confidences:pairs.map(function (v) {return v[1];})};
            };
            asyncMethods(p,['eval']);
            function OCRHMMDecoder(classifier,vocabulary,transitions,emissions,mode) {
                if (!(this instanceof OCRHMMDecoder)) throw new TypeError('请使用 new cv.OCRHMMDecoder()');
                var ref=config(classifier,vocabulary,transitions,emissions,mode);
                this._vocabulary=vocabulary;
                this._transitions=transitions.copy();
                try {this._emissions=emissions.copy();}
                catch (e) {this._transitions.release();throw e;}
                retain(this,ref);
            }
            var dp=OCRHMMDecoder.prototype;
            dp.release=function () {
                if (!this._ocr) return;
                try {this._transitions.release();this._emissions.release();}
                finally {release.call(this);}
            };
            dp.runWithInfo=function (img,mask,level) {
                if (typeof mask==='number' && level===undefined) {level=mask;mask=null;}
                if (int(choose(level,0))!==0) throw new RangeError('OCRHMM 仅支持 OCR_LEVEL_WORD');
                var raw=legacyCall(session(this).handle,'ocr.run',
                    {vocabulary:this._vocabulary,masked:mask==null?0:1},
                    [this._transitions,this._emissions,img,mask]);
                var info={outputText:raw[0],rects:[],words:[],confidences:[]};
                raw[1].forEach(function (r) {
                    info.rects.push(rect(r[0],r[1],r[2],r[3]));
                    info.words.push(r[4]);info.confidences.push(r[5]);
                });
                return info;
            };
            dp.run=function (img,mask,level) {return this.runWithInfo(img,mask,level).outputText;};
            asyncMethods(dp,['run','runWithInfo']);
            cv.OCRHMMClassifier=OCRHMMClassifier;
            cv.OCRHMMDecoder=OCRHMMDecoder;
            cv.OCR_DECODER_VITERBI=0;
            cv.OCR_LEVEL_WORD=0;
            cv.xmodules.text=true;
        })();

        (function caffeCompat() {
            // Caffe importer extends the OpenCV 5 DNN backend. Preserve the legacy JS Net API.
            var proto=Object.create(cv.Net.prototype);
            function name(v) {
                if (v===undefined) return '';
                if (typeof v!=='string' || v.indexOf('\x00')!==-1) throw new TypeError('Caffe 层名需要字符串');
                return v;
            }
            function invoke(self,action,args,inputs,outputs) {
                if (!self._handle) throw new Error('Caffe 网络已释放');
                return legacyCall(self._handle,'caffe.'+action,args,inputs,outputs);
            }
            function params(txt,bin) {
                return {txt:file(txt),bin:bin===undefined || bin===''?'':file(bin)};
            }
            cv.readNetFromCaffe=function (txt,bin) {
                var opts=params(txt,bin);
                var net=Object.create(proto);
                net._handle=legacyHandle();
                try {invoke(net,'load',opts);return net;}
                catch (e) {net.release();throw e;}
            };
            proto.release=function () {
                if (this._handle) this._handle.close();
                this._handle=null;
            };
            proto.setInput=function (blob,inputName) {
                var raw=nativeMat(blob), info={name:name(inputName),shape:blob.sizes};
                if (blob.empty || blob.channels!==1 || (blob.depth!==cv.CV_8U && blob.depth!==cv.CV_32F))
                    throw new TypeError('Caffe 需要 CV_8U 或 CV_32F 单通道 blob');
                var flat=wrap(hostClass('OpenCvLegacyJs').flattenBlob(raw));
                try {invoke(this,'input',info,[flat]);}
                finally {flat.release();}
            };
            proto.forward=function (names) {
                var many=Array.isArray(names);
                var args=many?{names:names.map(name)}:{name:name(names)};
                var sizes=invoke(this,'forward',args), result=[];
                try {
                    for (var i=0; i<sizes.length; i++) {
                        var flat=new cv.Mat();
                        try {
                            invoke(this,'output',{index:i},[],[flat]);
                            result.push(wrap(hostClass('OpenCvLegacyJs').reshapeBlob(nativeMat(flat),JSON.stringify(sizes[i]))));
                        } finally {flat.release();}
                    }
                    return many?result:result[0];
                } catch (error) {result.forEach(function (m) {m.release();});throw error;}
            };
            if (typeof Promise==='function') {
                ['setInput','forward'].forEach(function (key) {
                    proto[key+'Async']=function () {
                        var self=this,args=arguments;
                        return Promise.resolve().then(function () {return self[key].apply(self,args);});
                    };
                });
            }

            cv.TrackerGOTURN=function TrackerGOTURN(txt,bin) {
                if (!(this instanceof TrackerGOTURN)) throw new TypeError('请用 new cv.TrackerGOTURN()');
                if (txt && typeof txt==='object') {bin=txt.modelBin;txt=txt.modelTxt;}
                this._model=params(choose(txt,'goturn.prototxt'),choose(bin,'goturn.caffemodel'));
                this._handle=null;
            };
            var tp=cv.TrackerGOTURN.prototype;
            tp.init=function (frame,box) {
                nativeMat(frame);
                var o=this._model;
                var args={txt:o.txt,bin:o.bin,x:int(box.x),y:int(box.y),w:int(box.width),h:int(box.height)};
                var candidate=legacyHandle();
                try {
                    if (!legacyCall(candidate,'caffe.trackInit',args,[frame])) return false;
                    this.clear();
                    this._handle=candidate;
                    candidate=null;
                    return true;
                } finally {if (candidate) candidate.close();}
            };
            tp.update=function (frame) {
                if (!this._handle) throw new Error('请先初始化 TrackerGOTURN');
                nativeMat(frame);
                var v=invoke(this,'trackUpdate',{},[frame]);
                return rect(v[0],v[1],v[2],v[3]);
            };
            tp.clear=proto.release;
        })();

        // The accounting delegate is shared within a process. Closeable leases
        // keep concurrent scripts from restoring the standard allocator too soon.
        var metrics, watchMat=false;
        function metricsHost() {
            if (!metrics) {
                var Host=hostClass('OpenCvMatMetricsJs');
                metrics=new Host();
            }
            return metrics;
        }
        cv.isCustomMatAllocatorEnabled=function () {return !!metricsHost().active();};
        cv.dangerousEnableCustomMatAllocator=function () {
            watchMat=!!metricsHost().enable();
            return watchMat;
        };
        cv.dangerousDisableCustomMatAllocator=function () {
            var restored=!!metricsHost().disable();
            watchMat=false;
            return restored;
        };
        cv.getMemMetrics=function () {
            var m=parse(metricsHost().read());
            return {TotalAlloc:m[0],TotalKnownByJS:m[1],NumAllocations:m[2],NumDeAllocations:m[3]};
        };

        // Old OpenCV DLS/UPNP both dispatch to EPNP. Their old numeric
        // values collide with the new OpenCV 5 pose methods.
        cv.SOLVEPNP_DLS=cv.SOLVEPNP_EPNP;
        cv.SOLVEPNP_UPNP=cv.SOLVEPNP_EPNP;
        cv.REGULAR=1;
        cv.xmodules.xfeatures2d=true;

        // Promise variants defer work to the engine job queue (same engine thread).
        if (typeof Promise==='function') {
            [cv,mp,rp,cv.Net.prototype,cv.KeyPointDetector.prototype,cv.FeatureDetector.prototype,cv.BFMatcher.prototype,cv.CascadeClassifier.prototype].forEach(function (obj) {
                Object.keys(obj).forEach(function (key) {
                    if (/^(HAAR|LBP)_/.test(key)) return; // Keep bundled models lazy.
                    var fn=obj[key];
                    if (typeof fn!=='function' || (!/^[a-z]/.test(key) && key!=='NMSBoxes') || key==='constructor' || key==='release') return;
                    obj[key+'Async']=function () {
                        var self=this, args=arguments;
                        return Promise.resolve().then(function () {return fn.apply(self,args);});
                    };
                });
            });
        }
        g.opencv=g.$opencv=cv;
        if (node) {
            g.__ajsBuiltinModules['@autojs/opencv']=cv;
            g.__ajsBuiltinModules.opencv=cv;
        } else if (g.__aiModernModules) g.__aiModernModules.opencv=cv;
        return cv;
    }
    if (scope.__ajsBuiltinModules || (scope.Java && typeof scope.Java.type==='function' && scope.images)) install(scope);
    else if (typeof module!=='undefined' && module.exports) module.exports=install;
})(typeof globalThis!=='undefined'?globalThis:this);
