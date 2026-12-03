package com.stardust.autojs.core.image;

import com.stardust.autojs.core.image.ImageApiSpec.Engine;
import com.stardust.autojs.core.image.ImageApiSpec.Entry;
import com.stardust.autojs.core.image.ImageApiSpec.Param;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 按 {@link ImageApiSpec} 表生成引擎侧注册代码的「通用粘合层」（task-141 / 报告 §3 P0-2-2）。
 *
 * <p>报告要求「三引擎各写约 20 行适配器，从这张表生成注册代码」。这里的做法是：
 * <b>把真正与引擎无关的循环/过滤/描述逻辑集中在本类</b>（一次），三个引擎各自只剩
 * 一个约 20 行的 {@link Surface} 实现 + 一次 {@link #installInto} 调用
 * （见 {@code ImageApiSpecRhinoAdapter} / {@code ImageApiSpecQuickJsAdapter} /
 * {@code ImageApiSpecNode24Adapter}）。这样以后加 API 只改表，三引擎都不用动。
 *
 * <p>为什么不是「三份 20 行各有各的名单」：那正是报告 §2.3 里 7 + 14 项漂移的成因 ——
 * 每份名单都能编译、都能跑，只是三份不一样。
 */
public final class ImageApiSpecBinder {

    /** 表版本：表结构/条目有语义变更时 +1，手艺（各引擎注册）可据此对表。 */
    public static final int SPEC_VERSION = 1;

    private ImageApiSpecBinder() {
    }

    /**
     * 引擎侧的注册面。实现方（~20 行）只需要把表的条目变成自己桥上的函数：
     * <ul>
     *   <li>Rhino：{@code ScriptableObject.putProperty(scope, entry.name, new FunctionObject(...))}
     *       或直接调用 {@code com.stardust.autojs.runtime.api.Images} 的同名方法；</li>
     *   <li>QuickJS：把名字 + 原生函数指针塞进 C++ 侧的注册段
     *       （{@code modules/engine/src/main/cpp/quickjs_jni.cpp} 的 {@code images} 对象）；</li>
     *   <li>Node24：{@code __autojsRegisterModule('image', bridge)} 时按名字挂 module 成员。</li>
     * </ul>
     * 注意：<b>实现方只应安装本表 ACTIVE 且 {@link Entry#requiredIn} 含本引擎的条目</b>
     * —— {@link #installInto} 已经替你过滤好了，别自己再写名单。
     */
    public interface Surface {
        /**
         * 给某个引擎注册一个成员。
         *
         * @return true 表示这次真的注册了（false 表示引擎侧已有/跳过，例如别名已存在）
         */
        boolean install(Entry entry);

        /** 注册后引擎侧可见的成员名（自查用；拿不到就返回 null，一致性检查会跳过 unknown 方向）。 */
        Set<String> names();
    }

    /** 该引擎<b>应该被注册</b>的条目（ACTIVE + requiredIn 含该引擎）。 */
    public static List<Entry> planned(Engine engine) {
        List<Entry> planned = new ArrayList<Entry>();
        for (Entry entry : ImageApiSpec.all()) {
            if (entry.requiredIn(engine)) {
                planned.add(entry);
            }
        }
        return planned;
    }

    /**
     * 把表里属于该引擎的条目逐个注册上去（约 6 行有效逻辑 + 计数）。
     *
     * @return 实际注册成功的条数（{@link Surface#install} 返回 true 的个数）
     */
    public static int installInto(Surface surface, Engine engine) {
        if (surface == null || engine == null) {
            return 0;
        }
        int installed = 0;
        for (Entry entry : planned(engine)) {
            if (surface.install(entry)) {
                installed++;
            }
        }
        return installed;
    }

    /** 一次注册多个引擎（同一进程里三引擎共存时用）。 */
    public static int installInto(Surface surface, Engine... engines) {
        int installed = 0;
        if (engines != null) {
            for (Engine engine : engines) {
                installed += installInto(surface, engine);
            }
        }
        return installed;
    }

    /** 表里登记过的、该引擎可以有的全部名字（ACTIVE∪WHITELIST），用于跑一致性检查的「期望」基线。 */
    public static Set<String> expectedNames(Engine engine) {
        Set<String> names = new TreeSet<String>();
        for (Entry entry : ImageApiSpec.all()) {
            if (entry.requiredIn(engine) || entry.whitelistedFor(engine)) {
                names.add(entry.name);
            }
        }
        return names;
    }

    /** 一行文档：{@code findColor(img: Image, color: number|string, options?: object = {}) -> POINT}。 */
    public static String describe(Entry entry) {
        if (entry == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(entry.name).append('(');
        for (int i = 0; i < entry.params.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            Param param = entry.params.get(i);
            sb.append(param.name).append(": ").append(param.type);
            if (!param.required) {
                sb.append(" = ").append(param.defaultValue == null ? "undefined" : param.defaultValue);
            }
        }
        sb.append(") -> ").append(entry.returns);
        if (entry.multiValue) {
            sb.append("[]");
        }
        return sb.toString();
    }

    /**
     * 报告 §3 P2「{@code engines.capabilities(engine)} 返回真实可用 API 清单，别再靠试」的数据源。
     *
     * <p>手写 JSON（不依赖 org.json），避免在纯 JVM 单测里踩 android stub。
     */
    public static String capabilitiesJson(Engine engine) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"specVersion\":").append(SPEC_VERSION);
        sb.append(",\"engine\":\"").append(engine.id).append('"');
        sb.append(",\"implemented\":").append(stringArray(ImageApiSpec.implementedNames(engine)));
        sb.append(",\"required\":").append(stringArray(ImageApiSpec.requiredNames(engine)));
        sb.append(",\"gaps\":").append(stringArray(ImageApiSpec.gaps(engine)));
        sb.append(",\"whitelist\":").append(stringArray(collectWhitelisted(engine)));
        sb.append(",\"apis\":[");
        boolean first = true;
        for (Entry entry : ImageApiSpec.all()) {
            if (entry.status == ImageApiSpec.Status.TODO) {
                continue;
            }
            if (!entry.requiredIn(engine) && !entry.whitelistedFor(engine)) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"name\":\"").append(entry.name).append('"')
                    .append(",\"returns\":\"").append(entry.returns).append('"')
                    .append(",\"multi\":").append(entry.multiValue)
                    .append(",\"signature\":\"").append(escape(describe(entry))).append('"')
                    .append(",\"available\":").append(entry.implementedIn(engine))
                    .append(",\"status\":\"").append(entry.status).append('"')
                    .append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static List<String> collectWhitelisted(Engine engine) {
        List<String> names = new ArrayList<String>();
        for (Entry entry : ImageApiSpec.all()) {
            if (entry.whitelistedFor(engine)) {
                names.add(entry.name);
            }
        }
        return names;
    }

    private static String stringArray(Collection<String> values) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String value : values) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(escape(value)).append('"');
        }
        return sb.append(']').toString();
    }

    private static String escape(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }
}
