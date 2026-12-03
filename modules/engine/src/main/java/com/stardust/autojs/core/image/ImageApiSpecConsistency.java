package com.stardust.autojs.core.image;

import com.stardust.autojs.core.image.ImageApiSpec.Engine;
import com.stardust.autojs.core.image.ImageApiSpec.Entry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 跨引擎 images 面的一致性检查（task-141 验收项 / 报告 §3 P0-2「验证」）。
 *
 * <p>报告的验收写法是「遍历 ImageApiSpec，断言每个引擎 typeof images[name] 一致（白名单除外）」。
 * 直接这么断言会有一个坑：<b>现状本来就不一致</b>（7 + 14 项漂移），一开始就红的测试没人会留。
 * 所以这里把断言拆成两个方向，保证它<b>既能抓回归、又不会一开始就红</b>：
 *
 * <ol>
 *   <li><b>回归方向</b>：表里说「该引擎现在有」的成员，引擎侧真的必须有；
 *       出现在 {@link Report#unexpectedGaps} 就是<b>新漂移</b>（有人删了/改名了）—— 测试断言必须为空；</li>
 *   <li><b>过期方向</b>：表里说「还没有」的成员，如果引擎侧其实已经有了，
 *       说明表该更新了（{@link Report#staleGaps}）—— 测试断言为空或只报 warning。</li>
 * </ol>
 *
 * <p>另外 {@link Report#undeclared} 列出「引擎有、表里没有」的成员（新加的 API 忘了进表），
 * 这类不失败但必须可见 —— 否则下一次漂移就是这么长出来的。
 */
public final class ImageApiSpecConsistency {

    private ImageApiSpecConsistency() {
    }

    /** 单个引擎的检查结果。 */
    public static final class Report {
        public final Engine engine;
        /** 表说该有、实际没有（严格意义的缺口）。 */
        public final List<String> missingRequired;
        /** 表里已知缺口（{@link Entry#gapIn}），即「现在可以没有」。 */
        public final List<String> expectedGaps;
        /** 新漂移 = missingRequired - expectedGaps。<b>必须为空</b>。 */
        public final List<String> unexpectedGaps;
        /** 表过期 = expectedGaps - missingRequired（表说没有、其实有了）。 */
        public final List<String> staleGaps;
        /** 引擎有、表里没登记的成员（可能是新 API 忘了进表）。 */
        public final List<String> undeclared;
        /** 白名单里在该引擎真实存在的成员（记录用，不参与断言）。 */
        public final List<String> whitelistedPresent;
        /** 引擎侧没给名字（null/空）时为 true —— 此时只在「表内部自检」模式，不比对实际面。 */
        public final boolean surfaceUnknown;

        Report(Engine engine, List<String> missingRequired, List<String> expectedGaps,
               List<String> unexpectedGaps, List<String> staleGaps, List<String> undeclared,
               List<String> whitelistedPresent, boolean surfaceUnknown) {
            this.engine = engine;
            this.missingRequired = Collections.unmodifiableList(missingRequired);
            this.expectedGaps = Collections.unmodifiableList(expectedGaps);
            this.unexpectedGaps = Collections.unmodifiableList(unexpectedGaps);
            this.staleGaps = Collections.unmodifiableList(staleGaps);
            this.undeclared = Collections.unmodifiableList(undeclared);
            this.whitelistedPresent = Collections.unmodifiableList(whitelistedPresent);
            this.surfaceUnknown = surfaceUnknown;
        }

        /** 通过标准：没有新漂移。白名单/TODO/已知缺口都不算失败。 */
        public boolean ok() {
            return unexpectedGaps.isEmpty();
        }

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(engine.displayName).append(": ").append(ok() ? "OK" : "DRIFT");
            sb.append(" | 实际 ").append(surfaceUnknown ? "unknown" : "已探测");
            sb.append(" | missing=").append(missingRequired.size());
            sb.append(" expectedGaps=").append(expectedGaps.size());
            sb.append(" unexpected=").append(unexpectedGaps);
            sb.append(" stale=").append(staleGaps);
            sb.append(" undeclared=").append(undeclared);
            return sb.toString();
        }
    }

    /**
     * 检查一个引擎的实际成员面。
     *
     * @param engine      引擎
     * @param actualNames 引擎侧真实可见的成员名。传 null/空表示「探测不到」（例如非 Android 环境），
     *                    此时只做表内部自检（{@link Report#surfaceUnknown} = true，{@link Report#ok()} 恒 true）。
     */
    public static Report check(Engine engine, Collection<String> actualNames) {
        Set<String> actual = new TreeSet<String>();
        boolean surfaceUnknown = actualNames == null || actualNames.isEmpty();
        if (!surfaceUnknown) {
            actual.addAll(actualNames);
        }
        List<String> missingRequired = new ArrayList<String>();
        List<String> expectedGaps = new ArrayList<String>();
        List<String> unexpectedGaps = new ArrayList<String>();
        List<String> staleGaps = new ArrayList<String>();
        List<String> undeclared = new ArrayList<String>();
        List<String> whitelistedPresent = new ArrayList<String>();

        for (Entry entry : ImageApiSpec.all()) {
            if (entry.status == ImageApiSpec.Status.TODO) {
                continue;
            }
            boolean present = !surfaceUnknown && actual.contains(entry.name);
            if (entry.requiredIn(engine)) {
                boolean expectedGap = entry.gapIn(engine);
                if (expectedGap) {
                    expectedGaps.add(entry.name);
                }
                if (!surfaceUnknown) {
                    if (!present) {
                        missingRequired.add(entry.name);
                        if (!expectedGap) {
                            unexpectedGaps.add(entry.name);
                        }
                    } else if (expectedGap) {
                        staleGaps.add(entry.name);
                    }
                }
            } else if (entry.whitelistedFor(engine) && present) {
                whitelistedPresent.add(entry.name);
            }
        }
        if (!surfaceUnknown) {
            for (String name : actual) {
                if (ImageApiSpec.find(name) == null) {
                    undeclared.add(name);
                }
            }
        }
        Collections.sort(missingRequired);
        Collections.sort(expectedGaps);
        Collections.sort(unexpectedGaps);
        Collections.sort(staleGaps);
        Collections.sort(undeclared);
        Collections.sort(whitelistedPresent);
        return new Report(engine, missingRequired, expectedGaps, unexpectedGaps, staleGaps,
                undeclared, whitelistedPresent, surfaceUnknown);
    }

    /** 三引擎一起查。{@code surfaces} 缺少某个引擎时按「探测不到」处理。 */
    public static Map<Engine, Report> checkAll(Map<Engine, ? extends Collection<String>> surfaces) {
        Map<Engine, Report> reports = new LinkedHashMap<Engine, Report>();
        for (Engine engine : Engine.values()) {
            Collection<String> names = surfaces == null ? null : surfaces.get(engine);
            reports.put(engine, check(engine, names));
        }
        return reports;
    }

    /** 全部通过（没有新漂移）。 */
    public static boolean allOk(Map<Engine, Report> reports) {
        if (reports == null) {
            return false;
        }
        for (Report report : reports.values()) {
            if (!report.ok()) {
                return false;
            }
        }
        return true;
    }

    /** 人读报告（一行一引擎）。 */
    public static String summarize(Map<Engine, Report> reports) {
        StringBuilder sb = new StringBuilder();
        for (Report report : reports.values()) {
            sb.append(report.summary()).append('\n');
        }
        return sb.toString();
    }

    /**
     * 表内部自检（不需要设备/引擎）：表自身有没有自相矛盾。
     * 单测里必跑 —— 它不依赖 Android，纯 JVM 就能过。
     */
    public static List<String> selfCheck() {
        List<String> problems = new ArrayList<String>();
        Set<String> seen = new TreeSet<String>();
        for (Entry entry : ImageApiSpec.all()) {
            if (!seen.add(entry.name)) {
                problems.add("重名条目: " + entry.name);
            }
            if (entry.name == null || entry.name.trim().isEmpty()) {
                problems.add("空名字条目");
            }
            if (entry.status == ImageApiSpec.Status.ACTIVE && entry.requiredIn.isEmpty()) {
                problems.add("ACTIVE 但没有要求任何引擎: " + entry.name);
            }
            if (entry.status == ImageApiSpec.Status.WHITELIST
                    && (entry.implementedIn.isEmpty() || entry.note.isEmpty())) {
                problems.add("WHITELIST 必须写清实现引擎与原因: " + entry.name);
            }
            if (entry.status == ImageApiSpec.Status.TODO
                    && (entry.note.isEmpty() || !entry.implementedIn.isEmpty())) {
                problems.add("TODO 必须有原因、且不能登记实现引擎（不注册占位函数）: " + entry.name);
            }
            if (entry.status == ImageApiSpec.Status.TODO && !entry.requiredIn.isEmpty()) {
                problems.add("TODO 不能有 requiredIn（否则一致性断言会为未实现的东西报漂移）: " + entry.name);
            }
            if (entry.multiValue && entry.returns != ImageApiSpec.Kind.POINTS
                    && entry.returns != ImageApiSpec.Kind.MATCHES
                    && entry.returns != ImageApiSpec.Kind.OBJECT
                    && entry.returns != ImageApiSpec.Kind.BYTES) {
                problems.add("multiValue 但返回类型不是多值型: " + entry.name + " -> " + entry.returns);
            }
        }
        // 报告 §2.3 点名的两项漂移必须在表里可查（防以后有人把条目删了当「修好了」）
        if (ImageApiSpec.find("findColors") == null) {
            problems.add("缺 findColors 条目（报告 §3 P0-2-4）");
        }
        Entry pixelBuffer = ImageApiSpec.find("pixelBuffer");
        if (pixelBuffer == null) {
            problems.add("缺 pixelBuffer 占位条目（等 w3/task-140 定签名）");
        } else if (pixelBuffer.status != ImageApiSpec.Status.TODO) {
            problems.add("pixelBuffer 必须保持 TODO（签名由 w3/task-140 定，先不注册）");
        }
        return problems;
    }
}
