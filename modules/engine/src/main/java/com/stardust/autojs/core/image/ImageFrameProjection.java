package com.stardust.autojs.core.image;

import com.stardust.autojs.core.image.ImageApiSpec.Engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

/**
 * 图片句柄（各引擎的「帧」对象）成员投射契约（task-141 / 报告 §3 P0-2-3）。
 *
 * <p>报告 §2.3 的第二个漂移不是 images.* 的函数名单，而是<b>同一个 ImageWrapper 的投射规则</b>：
 *
 * <pre>
 * | 访问方式         | Rhino                        | QuickJS              |
 * | 宽高             | img.getWidth()、img.width     | img.width（无 getWidth）|
 * | img.getBitmap()  | 存在（NativeFrame 后端为 null）| 不存在                |
 * </pre>
 *
 * <p>统一口径（本类的 {@link #members()} 就是契约）：
 * <b>{@code width}/{@code height} 属性与 {@code getWidth()}/{@code getHeight()} 方法并存</b>，
 * 两个方向都可用 —— 老脚本（Pro 风格 {@code img.width}）和新脚本（Java 风格 {@code img.getWidth()}）都不用改。
 *
 * <p>现状：Rhino（Java bean 投射，两者天然都有）与 Node24（prelude.js:2835-2854 属性 + 方法都写了）
 * 已经符合；<b>QuickJS 只差 {@code getWidth()}/{@code getHeight()}</b>，补法就是
 * {@link #quickJsPatchSnippet()} 那几行。
 *
 * <p>⚠ 本任务（P0-2）不改 cpp/quickjs_jni.cpp（归 w1/w3），也不改 ImageWrapper.java /
 * ToolkitImages（归 w3 的 P0-1）。所以这里只给契约 + 片段 + 缺口清单，接线是别人的一行改动。
 */
public final class ImageFrameProjection {

    private ImageFrameProjection() {
    }

    /** 投射形式：属性读 or 方法调用。 */
    public enum Form {
        /** {@code img.name} */
        PROPERTY,
        /** {@code img.name(...)} */
        METHOD
    }

    /** 契约里的一项。 */
    public static final class Member {
        public final String name;
        public final Form form;
        /** 目标：这些引擎都该有。 */
        public final EnumSet<Engine> requiredIn;
        /** 现状：现在真的有。 */
        public final EnumSet<Engine> implementedIn;
        public final String note;

        Member(String name, Form form, EnumSet<Engine> requiredIn, EnumSet<Engine> implementedIn, String note) {
            this.name = name;
            this.form = form;
            this.requiredIn = requiredIn;
            this.implementedIn = implementedIn;
            this.note = note;
        }

        public boolean requiredIn(Engine engine) {
            return requiredIn.contains(engine);
        }

        public boolean implementedIn(Engine engine) {
            return implementedIn.contains(engine);
        }

        public String signature() {
            if (form == Form.PROPERTY) {
                return "img." + name;
            }
            // name 里可能已经带参数表（"getWidth()" / "pixel(x, y)"），别拼成 getWidth()(...)
            return name.indexOf('(') >= 0 ? ("img." + name) : ("img." + name + "(...)");
        }

        @Override
        public String toString() {
            return signature() + (requiredIn.containsAll(EnumSet.allOf(Engine.class)) ? " [必须三引擎]" : " [可选]")
                    + " impl=" + implementedIn;
        }
    }

    private static final EnumSet<Engine> ALL = EnumSet.allOf(Engine.class);

    private static final List<Member> MEMBERS = Collections.unmodifiableList(Arrays.asList(
            new Member("width", Form.PROPERTY, ALL, ALL,
                    "宽度。Rhino=ImageWrapper#getWidth 的 Java bean 投射；QuickJS=Object.defineProperties 只读数据属性；"
                            + "Node24=Image.prototype getter（prelude.js:2837）。三引擎一致，别改。"),
            new Member("height", Form.PROPERTY, ALL, ALL,
                    "高度，同 width。"),
            new Member("getWidth()", Form.METHOD, ALL, EnumSet.of(Engine.RHINO, Engine.NODE24),
                    "与 width 并存的别名方法。Rhino 天生有（Java 方法）；Node24 prelude.js:2853 有；"
                            + "**QuickJS 缺** —— 报告 §2.3 表里「QuickJS 无 getWidth」，补法见 quickJsPatchSnippet()。"),
            new Member("getHeight()", Form.METHOD, ALL, EnumSet.of(Engine.RHINO, Engine.NODE24),
                    "同 getWidth()。Node24 prelude.js:2854。"),
            new Member("pixel(x, y)", Form.METHOD, ALL, ALL,
                    "单像素。Rhino=ImageWrapper#pixel（ImageWrapper.java:129，返回 ARGB int）；"
                            + "QuickJS=NativeFrame.prototype.pixel（quickjs_jni.cpp:5488，返回 number）；"
                            + "Node24=Image.prototype.pixel（prelude.js:2856，返回 Color 对象 —— 已知形态差异，"
                            + "脚本用 .red/.green/.blue 还是位运算要按引擎写，属可接受方言）。"),
            new Member("recycle()", Form.METHOD, ALL, ALL,
                    "释放。Rhino=ImageWrapper#recycle；QuickJS=NativeFrame.prototype.recycle（:5482）；"
                            + "Node24=Image.prototype.recycle（:2944，另有 close() 别名）。"),
            new Member("isRecycled()", Form.METHOD, EnumSet.of(Engine.RHINO, Engine.NODE24),
                    EnumSet.of(Engine.RHINO, Engine.NODE24),
                    "是否已释放。**QuickJS 是属性 img.recycled 而不是方法**（:5504）—— 命名漂移，"
                            + "建议 QuickJS 补一个 isRecycled() 别名方法，属性保留（不破坏既有脚本）。"),
            new Member("recycled", Form.PROPERTY, EnumSet.of(Engine.QUICKJS), EnumSet.of(Engine.QUICKJS),
                    "QuickJS 专有属性形态（:5504）。保留；同时建议补 isRecycled() 别名。"),
            new Member("saveTo(path, format, quality)", Form.METHOD, ALL,
                    EnumSet.of(Engine.RHINO, Engine.QUICKJS),
                    "存盘。Rhino=ImageWrapper#saveTo（PNG）；QuickJS=NativeFrame.prototype.saveTo（:5494）。"
                            + "Node24 缺口：用模块函数 images.writeImage。"),
            new Member("copy()", Form.METHOD, ALL, EnumSet.of(Engine.RHINO, Engine.QUICKJS),
                    "深拷贝。QuickJS=NativeFrame.prototype.copy（:5491）；Rhino 侧是 images.copy(img)/clone()。"
                            + "Node24 缺口。"),
            new Member("getBitmap()", Form.METHOD, EnumSet.noneOf(Engine.class),
                    EnumSet.of(Engine.RHINO),
                    "**不作为统一项**（requiredIn 空）：报告 §2.3 明写 QuickJS 没有它、§2.4 明写 Rhino 在 "
                            + "NativeFrame 后端拿到 null。它是后端细节，不是跨引擎契约；需要像素请用 images.readPixels "
                            + "或（等 w3 的）images.pixelBuffer。"),
            new Member("mat / getMat()", Form.PROPERTY, EnumSet.noneOf(Engine.class),
                    EnumSet.of(Engine.RHINO),
                    "**不作为统一项**：OpenCV Mat 是 Rhino 的 Java 直连红利（img.mat），QuickJS 用 images.toMat。"
                            + "保留各自命名空间（报告 §3 P0-2 风险项）。")
    ));

    /** 契约全表。 */
    public static List<Member> members() {
        return MEMBERS;
    }

    /** 该引擎还缺哪些「必须有」的成员（按契约顺序）。 */
    public static List<String> missingIn(Engine engine) {
        List<String> missing = new ArrayList<String>();
        for (Member member : MEMBERS) {
            if (member.requiredIn(engine) && !member.implementedIn(engine)) {
                missing.add(member.signature());
            }
        }
        return Collections.unmodifiableList(missing);
    }

    /** 三引擎的缺口一览（人读）。 */
    public static String summary() {
        StringBuilder sb = new StringBuilder();
        for (Engine engine : Engine.values()) {
            sb.append(engine.displayName).append(" 缺: ").append(missingIn(engine)).append('\n');
        }
        return sb.toString();
    }

    /**
     * QuickJS 的补齐片段。粘贴到 cpp/quickjs_jni.cpp 里 NativeFrame.prototype 那一段
     * （现有 recycle/copy/saveTo/toString 附近，约 :5482-5503）。
     *
     * <p>⚠ 该文件归 w1/w3，本任务不改；片段与 {@link #missingIn} 一致，改表时请一起改。
     */
    public static String quickJsPatchSnippet() {
        StringBuilder sb = new StringBuilder();
        sb.append("// task-141 / P0-2-3：与 Rhino/Node24 对齐 —— width/height 属性之外再给 getWidth()/getHeight() 别名\n");
        sb.append("NativeFrame.prototype.getWidth = function () {\n");
        sb.append("    return this.width;\n");
        sb.append("};\n");
        sb.append("NativeFrame.prototype.getHeight = function () {\n");
        sb.append("    return this.height;\n");
        sb.append("};\n");
        sb.append("// 可选（同族漂移）：isRecycled() 别名，属性 recycled 保留\n");
        sb.append("NativeFrame.prototype.isRecycled = function () {\n");
        sb.append("    return this.recycled;\n");
        sb.append("};\n");
        return sb.toString();
    }
}
