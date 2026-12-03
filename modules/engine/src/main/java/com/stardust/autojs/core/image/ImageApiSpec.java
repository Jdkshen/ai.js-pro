package com.stardust.autojs.core.image;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 三引擎（Rhino / QuickJS / Node24）{@code images} API 的<b>唯一真源</b>。
 *
 * <p>背景（task-141 / 报告 {@code .artifacts/三引擎找色性能-建议.md} §2.3 / §3 P0-2）：
 * 三套图像 binding 各自手写，实测已经漂移：
 * <ul>
 *   <li>只有 Rhino：{@code opencvImporter, select, getSimilarity, detectsMultiColors,
 *       detectAndComputeFeatures, matchFeatures, __requestScreenCapture__}（7 项）；</li>
 *   <li>只有 QuickJS：{@code readRaw, gray, compress, countColor, opencv, toMat,
 *       __siftNativeInput, __releaseSiftInput, analyzeXiangqiBoard, detectXiangqiCircles,
 *       on/once/emit/removeListener/removeAllListeners/listenerCount/eventNames}（14+ 项）。</li>
 * </ul>
 *
 * <p>本类只做一件事：<b>把「有哪些成员、什么参数、什么默认值、返回什么、是不是多值、
 * 哪些引擎必须有」写成数据</b>。引擎侧的注册代码不再各写一份名单，而是遍历本表
 * （见 {@link ImageApiSpecBinder}），一致性由 {@link ImageApiSpecConsistency} 断言。
 *
 * <p>改动纪律：
 * <ol>
 *   <li>加/改 API 只改本表，不要在三个引擎里各自加名字（那正是漂移的来源）；</li>
 *   <li>引擎专有 / 内部 / 别名的成员用 {@link #whitelist} 标注并写清原因，
 *       它们<b>不</b>参与跨引擎一致性断言；</li>
 *   <li>还没实现的成员用 {@link #todo} 标注并写清「等谁」，<b>不要</b>先注册占位函数
 *       —— 脚本 {@code typeof images.x === 'function'} 骗得过检测、骗不过用户。</li>
 * </ol>
 *
 * <p>注意本表只描述「脚本可见的成员」，不描述实现细节；实现位置写在 {@link Entry#impl} 里，
 * 便于排障时一步跳到源码。
 *
 * <p>数据来源（2026-11-15 逐文件枚举，不是猜的）：
 * <ul>
 *   <li>Rhino：{@code modules/engine/src/main/assets/modules/__images__.js}（48 个赋值 +
 *       6 个从 {@code Images} 复制 + 13 个 EventEmitter 绑定 + sift-api 2 个）与
 *       {@code com/stardust/autojs/runtime/api/Images.java}；</li>
 *   <li>QuickJS：{@code modules/engine/src/main/cpp/quickjs_jni.cpp} 内嵌 JS 的
 *       {@code const images = {…}} 38 键 + 22 个 {@code images.x = …} 赋值 +
 *       {@code Object.defineProperty(images,'opencv')} = <b>61 个</b>（与报告实测 61 一致）；</li>
 *   <li>Node24：{@code modules/engine/src/main/assets/node24/prelude.js} 的
 *       {@code imageModule}（注意：Node 侧命名空间是单数 {@code autojs.image}，且带
 *       {@code *Sync} 后缀约定）。</li>
 * </ul>
 */
public final class ImageApiSpec {

    private ImageApiSpec() {
    }

    /** 引擎。Node24 即报告里的「Node (V8)」，本仓库里没有独立的 V8 引擎实现。 */
    public enum Engine {
        RHINO("rhino", "Rhino"),
        QUICKJS("quickjs", "QuickJS"),
        NODE24("node24", "Node24");

        public final String id;
        public final String displayName;

        Engine(String id, String displayName) {
            this.id = id;
            this.displayName = displayName;
        }

        /**
         * 按引擎 id 取枚举（{@code "rhino"} / {@code "quickjs"} / {@code "node24"}），
         * 也接受枚举名与 {@code "node"} / {@code "nodejs"} / {@code "v8"} 别名。
         * 认不出返回 {@code null}（不抛：这个入口会被脚本/诊断调用）。
         */
        public static Engine of(String idOrName) {
            if (idOrName == null) {
                return null;
            }
            String key = idOrName.trim().toLowerCase(java.util.Locale.ROOT);
            for (Engine engine : values()) {
                if (engine.id.equals(key) || engine.name().toLowerCase(java.util.Locale.ROOT).equals(key)) {
                    return engine;
                }
            }
            if (key.equals("node") || key.equals("nodejs") || key.equals("v8") || key.equals("node.js")) {
                return NODE24;
            }
            return null;
        }
    }

    /** 成员在跨引擎一致性上的地位。 */
    public enum Status {
        /** 由 {@link Entry#requiredIn} 列出的引擎都必须有；缺一个即漂移（会出现在一致性报告里）。 */
        ACTIVE,
        /** 允许只在部分引擎存在：引擎专有命名空间、内部接口、别名、方言。不参与一致性断言。 */
        WHITELIST,
        /** 尚未实现，留位。不参与一致性断言；{@link Entry#note} 必须写清等谁/为什么。 */
        TODO
    }

    /** 返回类型（给文档/IDE 补全/测试用的粗粒度分类，不是 Java 反射类型）。 */
    public enum Kind {
        /** 图片句柄（各引擎自己的帧对象）。 */
        IMAGE,
        /** 点数组/坐标对的集合 —— {@link Entry#multiValue} 恒为 true。 */
        POINTS,
        /** 单个点或 null。 */
        POINT,
        /** 整数（像素色值、计数、宽高等）。 */
        INT,
        /** 浮点（相似度、阈值回显）。 */
        DOUBLE,
        BOOLEAN,
        STRING,
        /** 字节数组（编码后的图片）。 */
        BYTES,
        /** 多结果模板匹配结果对象（MatchingResult：matches/points/best/worst/leftmost…）。 */
        MATCHES,
        /** 单个匹配结果（{point, similarity}）。 */
        MATCH,
        /** OpenCV Mat（QuickJS 的 mat 桥）。 */
        MAT,
        /** 结构化对象（options 回显、diagnostics、窗口列表…）。 */
        OBJECT,
        /** 无返回值。 */
        VOID,
        /** 颜色值（ARGB int，可能是 Color 对象包装 —— 按引擎）。 */
        COLOR
    }

    /** 一个参数：名字、类型（文档口径）、默认值、是否必填。 */
    public static final class Param {
        public final String name;
        public final String type;
        /** 文档默认值；{@code null} 表示必填。字符串形态便于直接拼文档。 */
        public final String defaultValue;
        public final boolean required;

        public Param(String name, String type, String defaultValue, boolean required) {
            this.name = name;
            this.type = type;
            this.defaultValue = defaultValue;
            this.required = required;
        }

        @Override
        public String toString() {
            return required ? (name + ": " + type) : (name + "?: " + type + " = " + defaultValue);
        }
    }

    /** 表里的一行。 */
    public static final class Entry {
        public final String name;
        public final Kind returns;
        /** 是否返回多值（数组 / 点集）。 */
        public final boolean multiValue;
        public final List<Param> params;
        public final Set<Engine> requiredIn;
        /** 当前源码里<b>真实</b>存在的引擎（不是「目标」）。 */
        public final Set<Engine> implementedIn;
        public final Status status;
        /** 实现位置，排障用。 */
        public final String impl;
        /** 默认值 / 已知漂移 / 白名单原因 / TODO 等谁。 */
        public final String note;

        Entry(String name, Kind returns, boolean multiValue, List<Param> params,
              Set<Engine> requiredIn, Set<Engine> implementedIn, Status status,
              String impl, String note) {
            this.name = name;
            this.returns = returns;
            this.multiValue = multiValue;
            this.params = Collections.unmodifiableList(params);
            this.requiredIn = Collections.unmodifiableSet(requiredIn);
            this.implementedIn = Collections.unmodifiableSet(implementedIn);
            this.status = status;
            this.impl = impl;
            this.note = note;
        }

        /** 该引擎「按表应该有」：状态 ACTIVE 且登记在 requiredIn。 */
        public boolean requiredIn(Engine engine) {
            return status == Status.ACTIVE && requiredIn.contains(engine);
        }

        /** 该引擎「现在真的有」。 */
        public boolean implementedIn(Engine engine) {
            return implementedIn.contains(engine);
        }

        /** 该引擎的已知缺口（应该有、现在没有）。 */
        public boolean gapIn(Engine engine) {
            return requiredIn(engine) && !implementedIn(engine);
        }

        /** 该引擎可以有、但别的引擎没有的成员（不参与一致性断言）。 */
        public boolean whitelistedFor(Engine engine) {
            return status == Status.WHITELIST && implementedIn.contains(engine);
        }

        @Override
        public String toString() {
            return name + " -> " + returns + (multiValue ? "[]" : "")
                    + " [" + status + "] impl=" + implementedIn + " need=" + requiredIn;
        }
    }

    // ---------------------------------------------------------------- 建表 DSL

    // 表里写 .have(RHINO, QUICKJS) 比 EnumSet.of(Engine.RHINO, Engine.QUICKJS) 好读得多；
    // 它们是 Engine 常量的本地别名，改引擎枚举时编译器会立刻指出来。
    private static final Engine RHINO = Engine.RHINO;
    private static final Engine QUICKJS = Engine.QUICKJS;
    private static final Engine NODE24 = Engine.NODE24;

    private static List<Entry> table;

    private static synchronized List<Entry> build() {
        if (table != null) {
            return table;
        }
        final List<B> bs = new ArrayList<B>();
        final EnumSet<Engine> ALL = EnumSet.allOf(Engine.class);

        // ===== 屏幕捕获 / 生命周期 =====
        bs.add(e("requestScreenCapture", Kind.OBJECT)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:169 __requestScreenCapture__ / :215 requestScreenCapture；"
                        + "QuickJS quickjs_jni.cpp:5693 requestScreenCapture；Node24 走 automation 截图（无此函数）")
                .p("landscapeOrOptionsOrWidth", "boolean|object|int", "undefined", false)
                .p("height", "int", "undefined", false)
                .note("Rhino 返回 PromiseAdapter 的等待结果（boolean）；QuickJS 返回 boolean/Promise。"
                        + "Node24 缺口见报告 §3 P0-3（images 模块最小集）。"));
        bs.add(e("requestScreenCaptureAsync", Kind.OBJECT)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:206；QuickJS quickjs_jni.cpp:5694")
                .p("landscapeOrOptionsOrWidth", "boolean|object|int", "undefined", false)
                .note("自研扩展：返回 Promise，不阻塞脚本线程。"));
        bs.add(e("getScreenCaptureOptions", Kind.OBJECT)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:248 → Images#getScreenCaptureOptions（Images.java:257）")
                .note("Pro 8.8.12 / PDF §2.18.2；没申请过截图权限时返回 null。"));
        bs.add(e("stopScreenCapture", Kind.VOID)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:252 → Images#stopScreenCapture（Images.java:346）")
                .note(""));
        bs.add(e("shareScreenCapture", Kind.STRING)
                .need(ALL).have(RHINO)
                .impl("Rhino __images__.js:256 → Images#shareScreenCapture（Images.java:277）")
                .note("自研扩展：跨进程/跨脚本共享同一次投影授权，返回 token。"));
        bs.add(e("useSharedScreenCapture", Kind.BOOLEAN)
                .need(ALL).have(RHINO)
                .impl("Rhino __images__.js:259 → Images#useSharedScreenCapture（Images.java:297）")
                .p("token", "string")
                .note(""));
        bs.add(e("captureScreen", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:104 从 Images 复制 → Images#captureScreen（Images.java:576）；"
                        + "QuickJS quickjs_jni.cpp:5695")
                .p("freshOrPath", "boolean|string", "false", false)
                .p("timeoutMillis", "long", "undefined", false)
                .note("三引擎都缺省走缓存帧；fresh=true 强制新帧。"));
        bs.add(e("isWindowCaptureAvailable", Kind.BOOLEAN)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:223 → Images#isWindowCaptureAvailable（Images.java:528）")
                .note(""));
        bs.add(e("listCaptureWindows", Kind.OBJECT)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:224 → Images#listCaptureWindows（Images.java:532）")
                .note("返回窗口数组（JSON 解析后的对象数组）。"));
        bs.add(e("captureWindow", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:225 → Images#captureWindow（Images.java:536）；"
                        + "QuickJS quickjs_jni.cpp:5697")
                .p("options", "object", "{}")
                .note("options: {windowId=-1, packageName='', timeout=2000, size?（仅 QuickJS）, "
                        + "screenCoordinates=false}；Rhino 收到 size!=0 会显式抛错说明只有 QuickJS 支持。"
                        + "返回帧或 {image, windows…} 复合对象 —— 两引擎形态不同，见各实现。"));
        bs.add(e("select", Kind.OBJECT)
                .need(ALL).have(RHINO)
                .impl("Rhino __images__.js:266 → Images#select（Images.java:356）")
                .note("Pro PDF §2.18.4：系统图片选择器，返回 EventEmitter（process/result 事件）。"
                        + "QuickJS / Node24 缺口：需要宿主 Activity + 事件发射，属已知漂移，见 §2.3。"));
        bs.add(e("getSimilarity", Kind.DOUBLE)
                .need(ALL).have(RHINO)
                .impl("Rhino __images__.js:271 → Images#getSimilarity（Images.java:385）→ ImageMetrics")
                .p("img1", "Image").p("img2", "Image")
                .p("options", "object", "{}")
                .note("options.type: 'MSSIM'（默认）|'PNSR'|'PSNR'；QuickJS / Node24 缺口（§2.3）。"));

        // ===== 读 / 写 / 编码 =====
        bs.add(e("read", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:104 从 Images 复制 → Images#read（Images.java:724）；"
                        + "QuickJS quickjs_jni.cpp:5698")
                .p("path", "string")
                .note("支持绝对路径 / 相对脚本目录；读不出来的后端差异见 readPixels 注释。"));
        bs.add(e("save", Kind.BOOLEAN)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:241 → Images#save（Images.java:667）；QuickJS quickjs_jni.cpp:5706")
                .p("img", "Image").p("path", "string")
                .p("format", "string", "\"png\"").p("quality", "int", "100")
                .note("saveImage 是同一函数的别名（Rhino __images__.js:292 / QuickJS images.saveImage）。"));
        bs.add(e("saveImage", Kind.BOOLEAN)
                .whitelist(Engine.RHINO, Engine.QUICKJS)
                .impl("Rhino __images__.js:292 = images.save；QuickJS images.saveImage")
                .note("白名单：只是 save 的别名，脚本两种写法都常见，保留但不当独立成员断言。"));
        bs.add(e("compress", Kind.BYTES)
                .whitelist(Engine.QUICKJS)
                .impl("QuickJS quickjs_jni.cpp:5726 → _aiNativeCompress")
                .p("img", "Image").p("format", "string", "\"png\"").p("quality", "int", "100")
                .note("白名单：压缩/编码在 QuickJS 叫 compress、Rhino 叫 toBytes、Node24 叫 writeImage —— "
                        + "同一件事三个名字（§2.3 漂移之一）。统一口径是 toBytes（ACTIVE），"
                        + "所以这里<b>不</b>要求 Rhino/Node24 补一个 compress 别名（两个名字做一件事是历史包袱）。"));
        bs.add(e("toBytes", Kind.BYTES)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:617 → Images#toBytes（Images.java:750）；QuickJS images.toBytes")
                .p("img", "Image").p("format", "string", "\"png\"").p("quality", "int", "100")
                .note(""));
        bs.add(e("fromBytes", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:613 → Images#fromBytes（Images.java:760）；QuickJS images.fromBytes")
                .p("bytes", "byte[]")
                .note("QuickJS 走 base64 中转（见实现），语义一致。"));
        bs.add(e("toBase64", Kind.STRING)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:607 → Images#toBase64（Images.java:746）；QuickJS images.toBase64")
                .p("img", "Image").p("format", "string", "\"png\"").p("quality", "int", "100")
                .note(""));
        bs.add(e("fromBase64", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:603 → Images#fromBase64（Images.java:742）；QuickJS images.fromBase64")
                .p("base64", "string")
                .note(""));
        bs.add(e("load", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:104 从 Images 复制 → Images#load（Images.java:777）；QuickJS images.load")
                .p("src", "string")
                .note("load 兼容路径 / base64 data URI。"));
        bs.add(e("readRaw", Kind.IMAGE)
                .whitelist(Engine.QUICKJS)
                .impl("QuickJS quickjs_jni.cpp:3580（原生）")
                .note("白名单：QuickJS 专有 —— 读 {screencap} 写出的原始 RGBA 文件建帧（不加 -p），"
                        + "Rhino 侧没有等价物，也不该有（Rhino 走 Bitmap）。"));
        bs.add(e("readPixels", Kind.OBJECT)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:633（JS 兜底：getBitmap 拿不到就 PNG 往返）；"
                        + "QuickJS quickjs_jni.cpp:6345（JS 循环 BitmapFactory.decodeFile + getPixel）")
                .p("path", "string")
                .note("报告 §2.4 的「批量像素通道不可用」已由 w1/w3 在 JS 侧兜底（能用了，但慢："
                        + "QuickJS 是逐像素 getPixel）。零拷贝 fast path 是 pixelBuffer（见 👇 TODO，等 w3/task-140）。"));
        bs.add(e("pixel", Kind.COLOR)
                .need(ALL).have(RHINO, QUICKJS, NODE24)
                .impl("Rhino __images__.js:104 从 Images 复制 → Images#pixel（Images.java:676）→ ImageWrapper#pixel；"
                        + "QuickJS quickjs_jni.cpp:5705 → _aiNativePixel")
                .p("img", "Image").p("x", "int").p("y", "int")
                .note("返回 ARGB int（Rhino）；QuickJS 返回 number（位运算友好）。越界抛错文案两引擎不同，属可接受差异。"));
        bs.add(e("copy", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:104 从 Images 复制 → Images#copy（Images.java:663）；"
                        + "QuickJS NativeFrame.prototype.copy（quickjs_jni.cpp:5491）")
                .p("img", "Image")
                .note("深拷贝，两个句柄都要 recycle。"));
        bs.add(e("recycle", Kind.BOOLEAN)
                .need(Engine.QUICKJS, Engine.NODE24).have(QUICKJS, NODE24)
                .impl("QuickJS NativeFrame.prototype.recycle（quickjs_jni.cpp:5482）")
                .note("形态有三种：Rhino 是帧方法 {@code img.recycle()}（不经 images 命名空间，"
                        + "所以 Rhino 的 gap 是命名空间差异、不打算补 images.recycle 造成两套写法）；"
                        + "QuickJS 是 {@code img.recycle()} 原型方法；Node24 是模块函数 "
                        + "{@code images.recycle(img)}。跨引擎脚本建议写成 {@code img.recycle()} "
                        + "—— 帧方法的统一契约见 ImageFrameProjection。#recycle 条目的 Rhino gap 是有意的。"));
        bs.add(e("clip", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS, NODE24)
                .impl("Rhino __images__.js:104 从 Images 复制 → Images#clip（Images.java:720）；"
                        + "QuickJS quickjs_jni.cpp:5700")
                .p("img", "Image").p("x", "int").p("y", "int").p("w", "int").p("h", "int")
                .note(""));
        bs.add(e("resize", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS, NODE24)
                .impl("Rhino __images__.js:417；QuickJS quickjs_jni.cpp:5701")
                .p("img", "Image").p("size", "[w,h]|int").p("interpolation", "string", "\"LINEAR\"")
                .note(""));
        bs.add(e("scale", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:425；QuickJS quickjs_jni.cpp:5702")
                .p("img", "Image").p("fx", "double").p("fy", "double").p("interpolation", "string", "\"LINEAR\"")
                .note(""));
        bs.add(e("rotate", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:433 → Images#rotate（Images.java:714）；QuickJS quickjs_jni.cpp:5703")
                .p("img", "Image").p("degree", "double").p("x", "int", "img.width/2").p("y", "int", "img.height/2")
                .note(""));
        bs.add(e("concat", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:444 → Images#concat（Images.java:683）；QuickJS quickjs_jni.cpp:5711")
                .p("img1", "Image").p("img2", "Image").p("direction", "string", "\"right\"")
                .note("direction: right/bottom/left/top。"));
        bs.add(e("grayscale", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS, NODE24)
                .impl("Rhino __images__.js:294；QuickJS quickjs_jni.cpp:5701(grayscale)")
                .p("img", "Image").p("dstCn", "int", "undefined")
                .note(""));
        bs.add(e("gray", Kind.IMAGE)
                .whitelist(Engine.QUICKJS)
                .impl("QuickJS quickjs_jni.cpp:5701(gray)")
                .note("白名单：QuickJS 方言，grayscale 的短别名（§2.3 漂移项）。"));
        bs.add(e("cvtColor", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:375；QuickJS quickjs_jni.cpp:5704")
                .p("img", "Image").p("code", "string").p("dstCn", "int", "undefined")
                .note("code 是 \"COLOR_\" 之后的部分（如 \"RGBA2GRAY\"）。"));
        bs.add(e("threshold", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS, NODE24)
                .impl("Rhino __images__.js:303；QuickJS quickjs_jni.cpp:5707")
                .p("img", "Image").p("threshold", "double").p("maxVal", "double")
                .p("type", "string", "\"BINARY\"")
                .note("type 是 \"THRESH_\" 之后的部分。"));
        bs.add(e("blur", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:343；QuickJS quickjs_jni.cpp:5708")
                .p("img", "Image").p("size", "[w,h]|int").p("point", "[x,y]", "undefined")
                .p("type", "string", "\"DEFAULT\"")
                .note(""));
        bs.add(e("medianBlur", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:356；QuickJS quickjs_jni.cpp:5711(medianBlur)")
                .p("img", "Image").p("size", "int")
                .note(""));
        bs.add(e("gaussianBlur", Kind.IMAGE)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:364；QuickJS quickjs_jni.cpp:5712")
                .p("img", "Image").p("size", "[w,h]|int").p("sigmaX", "double", "0")
                .p("sigmaY", "double", "0").p("type", "string", "\"DEFAULT\"")
                .note(""));
        bs.add(e("inRange", Kind.IMAGE)
                .need(ALL).have(RHINO)
                .impl("Rhino __images__.js:312（Core.inRange）")
                .note("QuickJS 目前没有 inRange（有 interval）—— 已知漂移。"));
        bs.add(e("interval", Kind.IMAGE)
                .need(ALL).have(RHINO)
                .impl("Rhino __images__.js:323（Core.inRange + threshold 展开）")
                .p("img", "Image").p("color", "number|string").p("threshold", "int")
                .note("QuickJS 目前没有 interval —— 已知漂移。"));
        bs.add(e("adaptiveThreshold", Kind.IMAGE)
                .need(ALL).have(RHINO)
                .impl("Rhino __images__.js:334")
                .p("img", "Image").p("maxValue", "double").p("adaptiveMethod", "string")
                .p("thresholdType", "string").p("blockSize", "int").p("C", "double")
                .note("QuickJS 缺口 —— 已知漂移。"));
        bs.add(e("findCircles", Kind.POINTS)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:387（HoughCircles）；QuickJS quickjs_jni.cpp:6311")
                .p("grayImg", "Image").p("options", "object", "{}")
                .multi()
                .note("options: {region, dp=1, minDst=height/8, param1=100, param2=100, minRadius=0, maxRadius=0}；"
                        + "返回 [{x,y,radius}]。"));

        // ===== 找色（报告主体）=====
        bs.add(e("findColor", Kind.POINT)
                .need(ALL).have(RHINO, QUICKJS, NODE24)
                .impl("Rhino __images__.js:460 → ColorFinder#findColor（ColorFinder.java:44）；"
                        + "QuickJS quickjs_jni.cpp:5961")
                .p("img", "Image").p("color", "number|string").p("options", "object", "{}")
                .note("options: {region=[x,y,w,h], threshold=4, similarity}；similarity 时 "
                        + "threshold=parseInt(255*(1-similarity))。未命中返回 null。"));
        bs.add(e("findColorInRegion", Kind.POINT)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:477；QuickJS quickjs_jni.cpp:5969")
                .p("img", "Image").p("color", "number|string")
                .p("x", "int").p("y", "int").p("width", "int").p("height", "int")
                .p("threshold", "int", "4")
                .note(""));
        bs.add(e("findColorEquals", Kind.POINT)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:484（threshold=0）；QuickJS quickjs_jni.cpp:5975")
                .p("img", "Image").p("color", "number|string")
                .p("x", "int").p("y", "int").p("width", "int").p("height", "int")
                .note("严格相等（threshold=0）。"));
        bs.add(e("findAllPointsForColor", Kind.POINTS)
                .need(ALL).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:491 → ColorFinder#findAllPointsForColor（ColorFinder.java:62）；"
                        + "QuickJS quickjs_jni.cpp:5966（返回 int32 x,y 对数组）")
                .p("img", "Image").p("color", "number|string").p("options", "object", "{}")
                .multi()
                .note("Rhino 返回 Point[]（有 .x/.y），QuickJS 返回扁平 int 数组 —— 形态差异属已知漂移。"
                        + "跨引擎新写法请用 findColors（形态统一为点数组）。"));
        bs.add(e("findColors", Kind.POINTS)
                .need(ALL).have()      // Java 实现已落地（ImageColorScan），引擎注册未接线
                .impl("com.stardust.autojs.core.image.ImageColorScan#findColors（本任务新增，Java 单实现）")
                .p("img", "Image").p("color", "number|string").p("options", "object", "{}")
                .multi()
                .note("P0-2 第 4 项：返回<b>全部</b>命中点数组，两引擎此前都没有这个名字（"
                        + "Report §2.3 / §3 P0-2-4）。语义 = findAllPointsForColor 的统一形态，"
                        + "但返回 List<Point>（Rhino Point[] 也兼容）。"
                        + "⚠ 引擎注册待接线：Rhino 在 __images__.js、QuickJS 在 quickjs_jni.cpp "
                        + "—— 两个文件归 w1/w3，本任务不动（见 TODO 结论）。"
                        + "另：多色全命中 findMultiColorsAll 属 P1-1（native 一次扫完），不要用本函数拼。"));
        bs.add(e("findMultiColors", Kind.POINT)
                .need(ALL).have(RHINO, QUICKJS, NODE24)
                .impl("Rhino __images__.js:507 → ColorFinder#findMultiColors（ColorFinder.java:139）；"
                        + "QuickJS quickjs_jni.cpp:5992 → _aiNativeFindMultiColorsByBuffer")
                .p("img", "Image").p("firstColor", "number|string").p("paths", "[[dx,dy,color],…]")
                .p("options", "object", "{}")
                .note("报告 §1.2 的原生快路径（355 万 px 4–12 ms 就是它）。threshold 默认 4；"
                        + "只返回首个命中点（全部命中见 P1-1）。"));
        bs.add(e("detectsColor", Kind.BOOLEAN)
                .need(ALL).have(RHINO, QUICKJS, NODE24)
                .impl("Rhino __images__.js:450；QuickJS quickjs_jni.cpp:5978")
                .p("img", "Image").p("color", "number|string").p("x", "int").p("y", "int")
                .p("threshold", "int", "4").p("algorithm", "string", "\"diff\"")
                .note("algorithm: diff（默认）/rgb/rgb+/hs/equal。"));
        bs.add(e("detectsMultiColors", Kind.BOOLEAN)
                .need(ALL).have(RHINO, NODE24)
                .impl("Rhino __images__.js:277 → ColorFinder#detectsMultiColors（ColorFinder.java:113）")
                .p("img", "Image").p("x", "int").p("y", "int").p("firstColor", "number|string")
                .p("colors", "[[dx,dy,color],…]").p("options", "object", "{}")
                .note("Pro PDF §2.18.2；QuickJS 缺口（只有 detectsColor）—— 已知漂移。"));
        bs.add(e("countColor", Kind.INT)
                .need(ALL).have(QUICKJS, NODE24)
                .impl("QuickJS quickjs_jni.cpp:3997→4010（_aiNativeCountColor，无对象分配）；"
                        + "Node24 prelude.js:3554 countColor")
                .p("img", "Image").p("color", "number|string").p("options", "object", "{}")
                .note("Rhino 缺口 —— 已知漂移（报告 §2.3 列在「只有 QuickJS」里）。"));

        // ===== 模板匹配 / 特征匹配 =====
        bs.add(e("findImage", Kind.POINT)
                .need(ALL).have(RHINO, QUICKJS, NODE24)
                .impl("Rhino __images__.js:523 → Images#findImage（Images.java:856）；QuickJS quickjs_jni.cpp:6031")
                .p("img", "Image").p("template", "Image").p("options", "object", "{}")
                .note("options: {region, threshold=0.9, weakThreshold=0.6, level=-1}。"));
        bs.add(e("findImageInRegion", Kind.POINT)
                .need(ALL).have(RHINO)
                .impl("Rhino __images__.js:596")
                .p("img", "Image").p("template", "Image").p("x", "int").p("y", "int")
                .p("width", "int").p("height", "int").p("threshold", "double", "0.9")
                .note("Rhino 是 JS 语法糖；QuickJS 缺口 —— 已知漂移。"));
        bs.add(e("matchTemplate", Kind.MATCHES)
                .need(ALL).have(RHINO, QUICKJS, NODE24)
                .impl("Rhino __images__.js:539 → Images#matchTemplate（Images.java:975）；"
                        + "QuickJS quickjs_jni.cpp:6058 → _aiNativeMatchTemplate")
                .p("img", "Image").p("template", "Image").p("options", "object", "{}")
                .multi()
                .note("options: {region, threshold=0.9, weakThreshold=0.6, level=-1, max=5, "
                        + "transparentMask=false}；返回 MatchingResult（matches/points/best/worst/leftmost…）。"));
        bs.add(e("detectAndComputeFeatures", Kind.OBJECT)
                .need(ALL).have(RHINO, NODE24)
                .impl("Rhino __images__.js:566 → Images#detectAndComputeFeatures（Images.java:911）")
                .p("img", "Image").p("options", "object", "{}")
                .note("Pro PDF §2.18.2 / v9.2；options: {scale=-1（>1000000 px 自动 0.5）, grayscale=true, "
                        + "method='SIFT', region}。QuickJS 缺口 —— 已知漂移（QuickJS 有 __siftNativeInput 私有通道）。"));
        bs.add(e("matchFeatures", Kind.OBJECT)
                .need(ALL).have(RHINO, NODE24)
                .impl("Rhino __images__.js:581 → Images#matchFeatures（Images.java:933）")
                .p("scene", "Image|ImageFeatures").p("object", "Image|ImageFeatures").p("options", "object", "{}")
                .note("options: {matcher='FLANNBASED', threshold|thredshold=0.7, drawMatches=null}；"
                        + "返回 ObjectFrame（四边形）或 null。QuickJS 缺口 —— 已知漂移。"));
        bs.add(e("matchSift", Kind.OBJECT)
                .whitelist(Engine.RHINO, Engine.NODE24)
                .impl("Rhino sift-api.js:47 → Images#matchSift（Images.java:887）")
                .note("白名单：Rhino 的 sift-api 模块封装 / Node24 的 matchSift（prelude.js:4307）是两条独立实现，"
                        + "QuickJS 只有私有通道 __siftNativeInput。不强制统一（报告 §3 P0-2 允许专有项保留命名空间）。"));
        bs.add(e("createSiftMatcher", Kind.OBJECT)
                .whitelist(Engine.RHINO)
                .impl("Rhino sift-api.js:55 → Images#createSiftMatcher（Images.java:895）")
                .note("白名单：同 matchSift。"));
        bs.add(e("matchTemplateMulti", Kind.MATCHES)
                .whitelist(Engine.NODE24)
                .impl("Node24 prelude.js:4281/2906")
                .note("白名单：Node24 专有（一次宿主调用跑多个模板）。Rhino/QuickJS 可用 matchTemplate 循环替代。"));
        bs.add(e("getPixels", Kind.OBJECT)
                .whitelist(Engine.NODE24)
                .impl("Node24 prelude.js:4285（宿主批量像素，异步）")
                .note("白名单：Node24 专有像素通道（配合 TypedArray 是它的主场景）。"));
        bs.add(e("exportPixels", Kind.OBJECT)
                .whitelist(Engine.NODE24)
                .impl("Node24 prelude.js:4290（导出到文件，脚本自己 fs.readFileSync 构造 TypedArray）")
                .note("白名单：Node24 专有。"));
        bs.add(e("sizeOf", Kind.OBJECT)
                .whitelist(Engine.NODE24)
                .impl("Node24 prelude.js:4301（不分配新句柄）")
                .note("白名单：Node24 专有；Rhino/QuickJS 直接读 frame.width/height。"));
        bs.add(e("diagnostics", Kind.OBJECT)
                .whitelist(Engine.NODE24)
                .impl("Node24 prelude.js:4331（图片句柄/像素用量诊断）")
                .note("白名单：Node24 专有。"));
        bs.add(e("handles", Kind.OBJECT)
                .whitelist(Engine.NODE24)
                .impl("Node24 prelude.js:4332 = diagnostics")
                .note("白名单：Node24 专有别名。"));

        // ===== 事件（images 也是 EventEmitter）=====
        bs.add(e("on", Kind.OBJECT)
                .need(Engine.RHINO, Engine.QUICKJS).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:158-165（runtime.events.emitter() 绑定）；"
                        + "QuickJS quickjs_jni.cpp:5685")
                .p("name", "string").p("listener", "function")
                .note("对齐 Pro：images.on('screen_capture', fn)。Node24 的 images 模块没有事件系统"
                        + "（走 automation 回调），属白名单外差异 —— 见 ImageFrameProjection 结论。"));
        bs.add(e("once", Kind.OBJECT)
                .need(Engine.RHINO, Engine.QUICKJS).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:158；QuickJS quickjs_jni.cpp:5690")
                .p("name", "string").p("listener", "function").note(""));
        bs.add(e("emit", Kind.BOOLEAN)
                .need(Engine.RHINO, Engine.QUICKJS).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:158；QuickJS quickjs_jni.cpp:5699")
                .p("name", "string").p("args", "any[]", "[]").note(""));
        bs.add(e("removeListener", Kind.OBJECT)
                .need(Engine.RHINO, Engine.QUICKJS).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:158；QuickJS quickjs_jni.cpp:5706").note(""));
        bs.add(e("removeAllListeners", Kind.OBJECT)
                .need(Engine.RHINO, Engine.QUICKJS).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:158；QuickJS quickjs_jni.cpp:5715").note(""));
        bs.add(e("listenerCount", Kind.INT)
                .need(Engine.RHINO, Engine.QUICKJS).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:158；QuickJS quickjs_jni.cpp:5720").note(""));
        bs.add(e("eventNames", Kind.POINTS)
                .need(Engine.RHINO, Engine.QUICKJS).have(RHINO, QUICKJS)
                .impl("Rhino __images__.js:158；QuickJS quickjs_jni.cpp:5724")
                .multi().note("返回事件名数组（字符串数组，multiValue 仅表示「返回数组」）。"));
        bs.add(e("addListener", Kind.OBJECT)
                .whitelist(Engine.RHINO)
                .impl("Rhino __images__.js:158（EventEmitter#addListener）")
                .note("白名单：addListener 是 on 的 Node alias；Rhino 的 EventEmitter 有它，QuickJS 只实现核心 7 个 —— 别名不算独立成员。"));
        bs.add(e("prependListener", Kind.OBJECT)
                .whitelist(Engine.RHINO).impl("Rhino __images__.js:158").note("白名单：prependListener 是 on 的「插到队头」变体，只有 Rhino 的 EventEmitter 提供；脚本侧极少用。"));
        bs.add(e("prependOnceListener", Kind.OBJECT)
                .whitelist(Engine.RHINO).impl("Rhino __images__.js:158").note("白名单：prependOnceListener 是 once 的「插到队头」变体，同 prependListener，仅 Rhino 有。"));
        bs.add(e("setMaxListeners", Kind.OBJECT)
                .whitelist(Engine.RHINO).impl("Rhino __images__.js:158").note("白名单：setMaxListeners 是 Node EventEmitter 的告警阈值设置，与图像语义无关；Rhino 借底座自带。"));
        bs.add(e("getMaxListeners", Kind.INT)
                .whitelist(Engine.RHINO).impl("Rhino __images__.js:158").note("白名单：getMaxListeners 与 setMaxListeners 配对，同上：Node 底座能力，不是图像 API。"));
        bs.add(e("listeners", Kind.POINTS)
                .whitelist(Engine.RHINO).impl("Rhino __images__.js:158").multi().note("白名单：listeners(name) 列出某事件的监听器，只有 Rhino 的 EventEmitter 提供；图像侧排障才用得上。"));

        // ===== OpenCV 直连（引擎专有命名空间，报告 §3 P0-2 风险项）=====
        bs.add(e("opencvImporter", Kind.OBJECT)
                .whitelist(Engine.RHINO)
                .impl("Rhino __images__.js:106（JavaImporter over org.opencv.*）")
                .note("白名单（报告 §3 P0-2「风险」明写）：Rhino 的 JavaImporter 是它独有的 OpenCV 直连方式，"
                        + "QuickJS 用 opencv/toMat，Node24 用 Image.prototype —— 保留各自命名空间，不统一。"));
        bs.add(e("opencv", Kind.OBJECT)
                .whitelist(Engine.QUICKJS)
                .impl("QuickJS quickjs_jni.cpp:6163 Object.defineProperty(images,'opencv')")
                .note("白名单：QuickJS 的 OpenCV 类包（对应 Rhino 的 opencvImporter）。"));
        bs.add(e("toMat", Kind.MAT)
                .whitelist(Engine.QUICKJS)
                .impl("QuickJS quickjs_jni.cpp:6169")
                .note("白名单：QuickJS 帧↔Mat 桥（Rhino 侧 img.mat 直接就是 OpenCV Mat）。"));
        bs.add(e("matToImage", Kind.IMAGE)
                .whitelist(Engine.QUICKJS)
                .impl("QuickJS quickjs_jni.cpp:6183；Rhino __images__.js:672（Image.ofMat）")
                .note("白名单：Mat→帧桥（Rhino 侧是 Image.ofMat，不算 images 成员）。"));
        bs.add(e("__siftNativeInput", Kind.OBJECT)
                .whitelist(Engine.QUICKJS)
                .impl("QuickJS quickjs_jni.cpp:6174")
                .note("白名单：内部接口（双下划线），给 sift-api.js 的 QuickJS 分支喂原生 SIFT 输入。"));
        bs.add(e("__releaseSiftInput", Kind.VOID)
                .whitelist(Engine.QUICKJS)
                .impl("QuickJS quickjs_jni.cpp:6179")
                .note("白名单：内部接口，配 __siftNativeInput。"));
        bs.add(e("__requestScreenCapture__", Kind.OBJECT)
                .whitelist(Engine.RHINO)
                .impl("Rhino __images__.js:169")
                .note("白名单：内部接口（Rhino 的 requestScreenCapture 真身，保留给 requestScreenCaptureAsync 复用）。"));
        bs.add(e("__bitmapFromImage", Kind.OBJECT)
                .whitelist(Engine.RHINO)
                .impl("Rhino __images__.js:661（PNG 往返兜底）")
                .note("白名单：内部接口，readPixels 的后端兜底 helper。"));
        bs.add(e("analyzeXiangqiBoard", Kind.OBJECT)
                .whitelist(Engine.QUICKJS, Engine.NODE24)
                .impl("QuickJS quickjs_jni.cpp:5858 → _aiNativeAnalyzeXiangqiBoard；"
                        + "Node24 prelude.js:4312")
                .note("白名单（报告 §3 P0-2「风险」明写）：象棋棋盘专用，保留各自命名空间。"));
        bs.add(e("detectXiangqiCircles", Kind.OBJECT)
                .whitelist(Engine.QUICKJS, Engine.NODE24)
                .impl("QuickJS quickjs_jni.cpp:3914 → _aiNativeDetectXiangqiCircles；"
                        + "Node24 prelude.js:4314")
                .note("白名单（同上）：象棋棋子圆检测。"));
        bs.add(e("matchFeaturesSync", Kind.OBJECT)
                .whitelist(Engine.NODE24)
                .impl("Node24 prelude.js:4317")
                .note("白名单：Node24 的「同步版」命名约定（同族还有 *Sync 若干），不要求别的引擎照抄。"));
        bs.add(e("detectsMultiColorsSync", Kind.OBJECT)
                .whitelist(Engine.NODE24)
                .impl("Node24 prelude.js:4319")
                .note("白名单：同上（Node24 同步/异步双份约定）。"));
        bs.add(e("prepFrame", Kind.OBJECT)
                .whitelist(Engine.NODE24)
                .impl("Node24 prelude.js:4303")
                .note("白名单：Node24 专有预处理帧（给 OCR/YOLO 复用）。"));
        bs.add(e("samplePixels", Kind.OBJECT)
                .whitelist(Engine.NODE24)
                .impl("Node24 prelude.js:4287")
                .note("白名单：Node24 专有（按点采样像素）。"));
        bs.add(e("matchMany", Kind.OBJECT)
                .whitelist(Engine.NODE24)
                .impl("Node24 prelude.js:4283")
                .note("白名单：Node24 专有（多窗口×多模板）。"));

        // ===== 还没实现：留位（不要注册占位函数）=====
        bs.add(e("pixelBuffer", Kind.OBJECT)
                .todo("等 w3（task-140）定签名后再注册 —— 本表先留位，<b>三引擎一律不注册</b>。")
                .impl("待定（报告 §3 P0-1；实现落点 ToolkitImages.readPixels + ImageWrapper）")
                .p("img", "Image").p("rect", "[x,y,w,h]", "undefined", false)
                .note("报告 P0-1 要求返回 {buffer,width,height,rowStride,pixelStride,format} 元数据包并"
                        + "包装成零拷贝视图；<b>rowStride 必须返回</b>（不返回用户一定算错行宽）。"
                        + "⚠ 签名由 w3/task-140 定，本任务（P0-2）只留 status=TODO 条目：在表里占位，"
                        + "但 requiredIn 为空、implementedIn 为空，一致性断言不会因为它报漂移；"
                        + "ImageApiSpecBinder 也不会注册它（谁抢跑谁是错的：脚本 typeof 会骗过检测却拿到 undefined 元数据）。"
                        + "【2026-11-15 23:1x 观察】w3 已在 core/image/PixelBuffer.java + "
                        + "__images__.js:715 落地 Rhino 侧，元数据键为 "
                        + "{buffer,width,height,rowStride,pixelStride,format,formatName,byteLength,isCopy,"
                        + "pixel(x,y),release(),__pixelBuffer__}（isCopy=false 表示 ImageReader 零拷贝，"
                        + "true 表示 Bitmap/Mat 拷贝）。**以 w3/task-140 的收口版本为准**；"
                        + "本表等 w3 收口后再由 Lead 把它改成 ACTIVE 并把 implementedIn 补上，"
                        + "现在不抢先把口径写死（否则两边同时改表必冲突）。"));
        bs.add(e("findMultiColorsAll", Kind.POINTS)
                .todo("等 P1-1 的 native 实现（nativeFindMultiColorsAllByBuffer）落地。")
                .impl("待定（报告 §3 P1-1；ColorFinder 加 native int[] 一次扫完 + maxCount/step）")
                .multi()
                .note("报告 §2.5 指出的缺口：findMultiColors 只返回首个 Point。本任务不实现"
                        + "（需要改 ColorFinder + JNI，属 P1-1 范围）；此处留位避免有人把 findColors 当它用。"));
        bs.add(e("capabilities", Kind.OBJECT)
                .todo("跨引擎能力清单的公共入口（报告 §3 P2「engines.capabilities(engine) 返回真实可用 API 清单」）。")
                .impl("本表已提供 ImageApiSpecConsistency / ImageApiSpecBinder#capabilitiesJson")
                .note("引擎侧还没挂到 {@code engines} 全局对象上；挂点是 engines 模块（不属本任务文件）。"));

        List<Entry> entries = new ArrayList<Entry>(bs.size());
        for (B builder : bs) {
            entries.add(builder.build());
        }
        table = Collections.unmodifiableList(entries);
        return table;
    }

    private static B e(String name, Kind returns) {
        return new B(name, returns);
    }

    private static final class B {
        private final String name;
        private final Kind returns;
        private boolean multi;
        private final List<Param> params = new ArrayList<Param>();
        private final EnumSet<Engine> required = EnumSet.noneOf(Engine.class);
        private final EnumSet<Engine> implemented = EnumSet.noneOf(Engine.class);
        private Status status = Status.ACTIVE;
        private String impl = "";
        private String note = "";

        B(String name, Kind returns) {
            this.name = name;
            this.returns = returns;
        }

        /** 目标面：EnumSet 形态（表里用 ALL 传三引擎）。 */
        B need(EnumSet<Engine> engines) {
            required.clear();
            required.addAll(engines);
            return this;
        }

        /** 目标面：这些引擎必须有。 */
        B need(Engine... engines) {
            required.clear();
            if (engines.length == 0) {
                required.addAll(EnumSet.allOf(Engine.class));
            } else {
                required.addAll(Arrays.asList(engines));
            }
            return this;
        }

        /** 现状：EnumSet 形态。 */
        B have(EnumSet<Engine> engines) {
            implemented.clear();
            if (engines != null) {
                implemented.addAll(engines);
            }
            if (returns == Kind.POINTS) {
                multi = true;
            }
            return this;
        }

        /** 现状：当前源码里真实存在的引擎。 */
        B have(Engine... engines) {
            implemented.clear();
            implemented.addAll(Arrays.asList(engines));
            if (returns == Kind.POINTS) {
                multi = true;
            }
            return this;
        }

        /** 引擎专有 / 内部 / 别名：只登记在给定引擎，不参与一致性断言。 */
        B whitelist(Engine... engines) {
            status = Status.WHITELIST;
            required.clear();
            return have(engines);
        }

        /** 还没有实现：不参与一致性断言。 */
        B todo(String why) {
            status = Status.TODO;
            required.clear();
            implemented.clear();
            note = append(note, why);
            return this;
        }

        B impl(String impl) {
            this.impl = impl;
            return this;
        }

        B note(String note) {
            this.note = append(this.note, note);
            return this;
        }

        /** 必填参数。 */
        B p(String name, String type) {
            params.add(new Param(name, type, null, true));
            return this;
        }

        /** 可选参数（带文档默认值）。 */
        B p(String name, String type, String defaultValue) {
            params.add(new Param(name, type, defaultValue, false));
            return this;
        }

        /** 显式指定是否必填。 */
        B p(String name, String type, String defaultValue, boolean required) {
            params.add(new Param(name, type, defaultValue, required));
            return this;
        }

        B multi() {
            multi = true;
            return this;
        }

        static String append(String a, String b) {
            if (b == null || b.isEmpty()) {
                return a == null ? "" : a;
            }
            if (a == null || a.isEmpty()) {
                return b;
            }
            return a + "；" + b;
        }

        Entry build() {
            return new Entry(name, returns, multi, new ArrayList<Param>(params),
                    EnumSet.copyOf(required.isEmpty() ? EnumSet.noneOf(Engine.class) : required),
                    EnumSet.copyOf(implemented.isEmpty() ? EnumSet.noneOf(Engine.class) : implemented),
                    status, impl, note == null ? "" : note);
        }
    }

    // ---------------------------------------------------------------- 查询 API

    /** 全表（不可变，按声明顺序）。 */
    public static List<Entry> all() {
        return build();
    }

    /** 按名字查；查不到返回 {@code null}。 */
    public static Entry find(String name) {
        if (name == null) {
            return null;
        }
        for (Entry entry : all()) {
            if (entry.name.equals(name)) {
                return entry;
            }
        }
        return null;
    }

    /** 全表登记过的所有名字（含白名单/TODO），用于「真实多出来的成员」比对。 */
    public static Set<String> allNames() {
        Set<String> names = new TreeSet<String>();
        for (Entry entry : all()) {
            names.add(entry.name);
        }
        return Collections.unmodifiableSet(names);
    }

    /** 该引擎按表<b>应该</b>有的名字（指 requiredIn）。 */
    public static Set<String> requiredNames(Engine engine) {
        Set<String> names = new TreeSet<String>();
        for (Entry entry : all()) {
            if (entry.requiredIn(engine)) {
                names.add(entry.name);
            }
        }
        return Collections.unmodifiableSet(names);
    }

    /** 该引擎<b>现在</b>有的名字（按源码枚举，可直接当一致性测试的期望值基线）。 */
    public static Set<String> implementedNames(Engine engine) {
        Set<String> names = new TreeSet<String>();
        for (Entry entry : all()) {
            if (entry.implementedIn(engine)) {
                names.add(entry.name);
            }
        }
        return Collections.unmodifiableSet(names);
    }

    /** 该引擎的已知缺口（应该有、现在没有），按名字排序。 */
    public static List<String> gaps(Engine engine) {
        List<String> gaps = new ArrayList<String>();
        for (Entry entry : all()) {
            if (entry.gapIn(engine)) {
                gaps.add(entry.name);
            }
        }
        Collections.sort(gaps);
        return Collections.unmodifiableList(gaps);
    }

    /** 白名单（引擎专有/内部/别名）成员及其原因。 */
    public static Map<String, String> whitelist() {
        Map<String, String> map = new LinkedHashMap<String, String>();
        for (Entry entry : all()) {
            if (entry.status == Status.WHITELIST) {
                map.put(entry.name, entry.note + "（" + entry.implementedIn + "）");
            }
        }
        return Collections.unmodifiableMap(map);
    }

    /** TODO 条目及原因。 */
    public static Map<String, String> todos() {
        Map<String, String> map = new LinkedHashMap<String, String>();
        for (Entry entry : all()) {
            if (entry.status == Status.TODO) {
                map.put(entry.name, entry.note);
            }
        }
        return Collections.unmodifiableMap(map);
    }

    /** 只统计 ACTIVE 成员（跨引擎一致性断言的分母）。 */
    public static List<Entry> activeEntries() {
        List<Entry> list = new ArrayList<Entry>();
        for (Entry entry : all()) {
            if (entry.status == Status.ACTIVE) {
                list.add(entry);
            }
        }
        return Collections.unmodifiableList(list);
    }

    /** 人读摘要（排障/报告用）。 */
    public static String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append("ImageApiSpec: ").append(all().size()).append(" 条（ACTIVE ")
                .append(activeEntries().size()).append(" / WHITELIST ").append(whitelist().size())
                .append(" / TODO ").append(todos().size()).append("）\n");
        for (Engine engine : Engine.values()) {
            sb.append("  ").append(engine.displayName)
                    .append(": required=").append(requiredNames(engine).size())
                    .append(" implemented=").append(implementedNames(engine).size())
                    .append(" gaps=").append(gaps(engine)).append('\n');
        }
        sb.append("  white: ").append(whitelist().keySet()).append('\n');
        sb.append("  todo : ").append(todos().keySet()).append('\n');
        return sb.toString();
    }

    static Collection<Engine> allEngines() {
        return Collections.unmodifiableList(Arrays.asList(Engine.values()));
    }
}
