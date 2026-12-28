package com.stardust.autojs.components;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 组件私有目录的<b>唯一</b>布局知识与事实层（扫目录 → 索引；不装任何东西、不加载任何东西）。
 *
 * <p>布局就是 PoC 冻结的那套（task-148，一处不改）：
 * <pre>
 * &lt;filesDir&gt;/components/                        root
 *   .install.lock                               跨进程安装锁（FileLock 的载体）
 *   &lt;id&gt;/active                                一行文本：当前生效 version
 *   &lt;id&gt;/&lt;version&gt;/component.json             清单（唯一事实来源）
 *   &lt;id&gt;/&lt;version&gt;/READY                      安装完成标记：version|abi|files|source
 *   &lt;id&gt;/&lt;version&gt;/dex/*.dex|*.jar            DexClassLoader 的 dexPath
 *   &lt;id&gt;/&lt;version&gt;/lib/&lt;abi&gt;/*.so             组件自带 native 库（依赖在前）
 *   &lt;id&gt;/&lt;version&gt;/assets/**                  普通文件资产（不用 AssetManager）
 *   &lt;id&gt;/&lt;version&gt;/data/                      组件自己的可写目录（ComponentContext.getFilesDir）
 *   &lt;id&gt;/.tmp-&lt;version&gt;-&lt;rand&gt;/                安装临时目录（提交时原子改名成 &lt;version&gt;）
 *   &lt;id&gt;/.trash-&lt;name&gt;-&lt;rand&gt;/                替换安装时旧目录的暂存（最后删除）
 * </pre>
 *
 * <p><b>扫描不抛异常</b>：一个坏组件不能把整个列表打挂（组件管理页/OCR 桥要能「列出能用的、
 * 同时点名坏掉的那个」）。坏条目进 {@link ScanResult#problems}，逐条带绝对路径与原因。
 *
 * <p>纯 {@code java.io}：不 import android.*，因此扫描/版本选择/active 判定都能在 JVM 上跑用例。
 */
public final class ComponentStore {

    /** 私有根目录名（与 PoC {@code FileComponentLoader.ROOT_DIR} 同名）。 */
    public static final String ROOT_DIR = "components";
    /** 当前生效版本标记（与 PoC 同名）。 */
    public static final String ACTIVE_MARKER = "active";
    /** 安装完成标记（与 PoC / PluginNativeLoader 同风格）。 */
    public static final String READY_MARKER = "READY";
    /** 跨进程安装锁文件（放在 root 下，所有组件共用一个锁；安装是低频操作，粒度粗一点更好推理）。 */
    public static final String LOCK_FILE = ".install.lock";
    /** 安装临时目录前缀（不以 '.' 开头的目录才会被当成版本目录）。 */
    public static final String TMP_PREFIX = ".tmp-";
    /** 替换安装时旧版本目录的暂存前缀。 */
    public static final String TRASH_PREFIX = ".trash-";

    private ComponentStore() { }

    // ------------------------------------------------------------------ 路径

    /** 组件根：{@code <filesDir>/components}（不 mkdirs；扫描/安装各自决定要不要建）。 */
    public static File root(File filesDir, String rootDirName) {
        String name = rootDirName == null || rootDirName.isEmpty() ? ROOT_DIR : rootDirName;
        return new File(filesDir, name);
    }

    public static File idDir(File root, String id) {
        return new File(root, id);
    }

    public static File versionDir(File root, String id, String version) {
        return new File(new File(root, id), version);
    }

    public static File activeFile(File root, String id) {
        return new File(new File(root, id), ACTIVE_MARKER);
    }

    public static File lockFile(File root) {
        return new File(root, LOCK_FILE);
    }

    /** 读 {@code <id>/active}，没有/内容不安全/读失败都返回 null（不抛）。 */
    public static String activeVersionOrNull(File root, String id) {
        return activeVersionOrNull(root, id, null);
    }

    /**
     * 读 {@code <id>/active}；异常原因写进 {@code problems}（可为 null）。
     *
     * @return 安全且非空的 version 文本；否则 null
     */
    public static String activeVersionOrNull(File root, String id, List<String> problems) {
        String version = ComponentTransaction.snapshot(root).version(id);
        return version != null ? version : markerVersion(root, id, problems);
    }

    static String markerVersion(File root, String id, List<String> problems) {
        File marker = activeFile(root, id);
        if (!marker.isFile()) {
            return null;
        }
        String text;
        try {
            text = ComponentArchive.readText(marker).trim();
        } catch (IOException error) {
            if (problems != null) {
                problems.add("[COMPONENT_ACTIVE_UNREADABLE] 读 " + marker.getAbsolutePath() + " 失败：" + error);
            }
            return null;
        }
        if (text.isEmpty()) {
            if (problems != null) {
                problems.add("[COMPONENT_ACTIVE_EMPTY] " + marker.getAbsolutePath() + " 是空文件");
            }
            return null;
        }
        if (!ComponentMetadata.isSafeName(text)) {
            if (problems != null) {
                problems.add("[COMPONENT_ACTIVE_UNSAFE] " + marker.getAbsolutePath()
                        + " 内容不安全（只允许 [A-Za-z0-9._-]、不许含 ..）：" + text);
            }
            return null;
        }
        return text;
    }

    /** 当前生效的版本目录；没装/标记坏了返回 null（不抛）。 */
    public static File activeDirOrNull(File root, String id) {
        String version = activeVersionOrNull(root, id);
        if (version == null) {
            return null;
        }
        File dir = versionDir(root, id, version);
        return dir.isDirectory() ? dir : null;
    }

    /**
     * 当前生效的组件描述（失败点名抛 {@link ComponentException}）。
     *
     * <p>与 PoC {@code FileComponentLoader.probe} 的「组件未安装」口径对齐：错误消息里给出期望的
     * active 绝对路径，排障时不用猜。
     */
    public static ComponentDescriptor requireActive(File root, String id) {
        String version = activeVersionOrNull(root, id);
        if (version == null) {
            throw new ComponentException("COMPONENT_NOT_INSTALLED", id,
                    activeFile(root, id).getAbsolutePath(),
                    "组件未安装（" + root.getAbsolutePath() + " 下没有可用的 " + id + "/" + ACTIVE_MARKER
                            + " 标记）；可下载组件包后用 ComponentInstaller 安装");
        }
        File dir = versionDir(root, id, version);
        if (!dir.isDirectory()) {
            throw new ComponentException("COMPONENT_ACTIVE_MISSING_DIR", id, dir.getAbsolutePath(),
                    "active 标记指向 " + version + "，但该版本目录不存在");
        }
        return ComponentDescriptor.read(dir);
    }

    /** 当前生效的组件描述；未安装返回 null（用于「优先文件形态、否则回落 APK」的判定）。 */
    public static ComponentDescriptor activeOrNull(File root, String id) {
        try {
            return requireActive(root, id);
        } catch (ComponentException error) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 扫描

    /** 扫描结果：能用的索引 + 坏条目清单（损坏不抛异常）。 */
    public static final class ScanResult {
        /** id → 当前生效的组件（按目录名排序，稳定）。 */
        public final Map<String, ComponentDescriptor> activeById;
        /** 逐条问题（带绝对路径与 code），给人看/给日志看。 */
        public final List<String> problems;
        /** 被跳过的目录名（{@code .tmp-*} / {@code .trash-*} 之类）。 */
        public final List<String> ignored;

        ScanResult(Map<String, ComponentDescriptor> activeById, List<String> problems, List<String> ignored) {
            this.activeById = Collections.unmodifiableMap(activeById);
            this.problems = Collections.unmodifiableList(problems);
            this.ignored = Collections.unmodifiableList(ignored);
        }

        public int size() {
            return activeById.size();
        }

        public ComponentDescriptor get(String id) {
            return activeById.get(id);
        }

        public List<String> ids() {
            return new ArrayList<String>(activeById.keySet());
        }

        public String summary() {
            return "components=" + activeById.size() + " problems=" + problems.size() + " ignored=" + ignored.size();
        }
    }

    /**
     * 扫描 {@code <filesDir>/components/*&#47;active} 建索引。
     *
     * <p>判据（逐条对应「为什么这个目录不算可用组件」）：
     * <ul>
     *   <li>目录名以 '.' 开头 ⇒ 跳过并记 {@code ignored}（安装临时/垃圾桶目录）；</li>
     *   <li>没有 {@code active} ⇒ 若有版本目录则记 {@code COMPONENT_NO_ACTIVE_MARKER}（装上了但没激活），否则静默；</li>
     *   <li>{@code active} 内容不安全/为空/读失败 ⇒ {@code COMPONENT_ACTIVE_*}</li>
     *   <li>版本目录不存在 ⇒ {@code COMPONENT_ACTIVE_MISSING_DIR}</li>
     *   <li>没有 {@code READY} ⇒ {@code COMPONENT_NOT_READY}（安装中断）</li>
     *   <li>清单非法 / id 与目录名不一致 / version 与目录名不一致 ⇒ {@code COMPONENT_MANIFEST_INVALID} 等</li>
     * </ul>
     */
    public static ScanResult scan(File root) {
        Map<String, ComponentDescriptor> active = new LinkedHashMap<String, ComponentDescriptor>();
        List<String> problems = new ArrayList<String>();
        List<String> ignored = new ArrayList<String>();
        ComponentTransaction.Snapshot group;
        try {
            group = ComponentTransaction.snapshot(root);
        } catch (ComponentException bad) {
            problems.add(bad.getMessage());
            return new ScanResult(active, problems, ignored);
        }
        File[] children = root == null ? null : root.listFiles();
        if (children == null) return new ScanResult(active, problems, ignored);
        List<String> ids = new ArrayList<String>();
        for (File child : children) {
            if (!child.isDirectory()) {
                continue;
            }
            if (child.getName().startsWith(".")) {
                ignored.add(child.getName());
                continue;
            }
            ids.add(child.getName());
        }
        for (String id : group.current.keySet()) if (!ids.contains(id)) ids.add(id);
        Collections.sort(ids);
        for (String id : ids) {
            File idDir = new File(root, id);
            String version = group.version(id);
            if (version == null) version = markerVersion(root, id, problems);
            if (version == null) {
                if (versionNames(root, id).size() > 0) {
                    problems.add("[COMPONENT_NO_ACTIVE_MARKER] " + idDir.getAbsolutePath()
                            + " 下有版本目录但没有 " + ACTIVE_MARKER + " 标记（安装未提交）");
                }
                continue;
            }
            File dir = new File(idDir, version);
            if (!dir.isDirectory()) {
                problems.add("[COMPONENT_ACTIVE_MISSING_DIR] " + activeFile(root, id).getAbsolutePath()
                        + " 指向 " + version + "，但目录不存在：" + dir.getAbsolutePath());
                continue;
            }
            try {
                active.put(id, ComponentDescriptor.read(dir));
            } catch (ComponentException error) {
                problems.add(error.getMessage());
            }
        }
        return new ScanResult(active, problems, ignored);
    }

    // ------------------------------------------------------------------ 版本

    /** {@code <id>/} 下所有版本目录名（排除 {@code .tmp-*}/{@code .trash-*}），升序。 */
    public static List<String> versionNames(File root, String id) {
        List<String> names = new ArrayList<String>();
        File[] children = idDir(root, id).listFiles();
        if (children == null) {
            return names;
        }
        for (File child : children) {
            if (!child.isDirectory()) {
                continue;
            }
            String name = child.getName();
            if (name.startsWith(".") || !ComponentMetadata.isSafeName(name)) {
                continue;
            }
            names.add(name);
        }
        Collections.sort(names, VERSION_ORDER);
        return names;
    }

    /** 已装好的版本描述（有 component.json 且 READY），升序。 */
    public static List<ComponentDescriptor> installedVersions(File root, String id) {
        List<ComponentDescriptor> versions = new ArrayList<ComponentDescriptor>();
        for (String name : versionNames(root, id)) {
            File dir = versionDir(root, id, name);
            if (!ComponentDescriptor.isReadyDir(dir)) {
                continue;
            }
            try {
                versions.add(ComponentDescriptor.read(dir));
            } catch (ComponentException ignored) {
                // 坏版本不进列表；同一个目录的坏原因会由 scan() 的 problems 报出
            }
        }
        Collections.sort(versions, DESCRIPTOR_ORDER);
        return versions;
    }

    /** 磁盘上最新（版本最高）的已装好版本；没有返回 null。 */
    public static ComponentDescriptor newestInstalled(File root, String id) {
        List<ComponentDescriptor> versions = installedVersions(root, id);
        return versions.isEmpty() ? null : versions.get(versions.size() - 1);
    }

    /**
     * 「新版本已下载，重启 App 生效」判据：磁盘最新版本 ≠ 本进程已加载版本 ⇒ 返回磁盘最新版本；
     * 否则 null。
     *
     * <p>为什么必须重启：已 {@code System.load} 的 .so 无法卸载（Android 无 dlclose 公开 API），
     * 且同一个 .so 不能被两个 classloader 各开一份（真机原文：{@code already opened by ClassLoader …}）。
     * ⇒ 新版本目录里的同名库在本进程不会生效，强行加载会被 linker 拒绝。
     */
    public static String pendingUpgrade(File root, String id, String loadedVersion) {
        ComponentDescriptor newest = newestInstalled(root, id);
        if (newest == null) {
            return null;
        }
        if (loadedVersion != null && loadedVersion.equals(newest.version())) {
            return null;
        }
        return newest.version();
    }

    // ------------------------------------------------------------------ 卸载 / 版本比较

    /**
     * 卸载 = 删 {@code <id>/active}（立刻不可见）。
     *
     * <p>目录**不在这里删**：已加载的 .so 仍映射在进程里，删目录会让「还在用的路径消失」；
     * 实际回收交给 {@link ComponentGc} 在下次进程启动时按 maps 判定。
     */
    public static boolean deactivate(File root, String id) {
        if (root == null || !root.isDirectory() || !ComponentMetadata.isSafeName(id) || id.startsWith(".")) return false;
        return ComponentInstaller.withInstallLock(root, () -> {
            if (ComponentTransaction.snapshot(root).current.containsKey(id)) {
                ComponentTransaction.removeLocked(root, id);
                return true;
            }
            File marker = activeFile(root, id);
            return marker.isFile() && (marker.delete() || !marker.exists());
        });
    }

    /** 语义化版本比较（{@code 1.0.10 > 1.0.9}、{@code 2.0 > 1.10}、{@code 1.0 < 1.0.1}）。 */
    public static int compareVersions(String left, String right) {
        String a = left == null ? "" : left.trim();
        String b = right == null ? "" : right.trim();
        if (a.equals(b)) {
            return 0;
        }
        String[] as = a.split("[^0-9A-Za-z]+");
        String[] bs = b.split("[^0-9A-Za-z]+");
        int count = Math.max(as.length, bs.length);
        for (int i = 0; i < count; i++) {
            // 缺的段按 0 补：1.0 == 1.0.0（发布侧常省尾零），同时 1.0 < 1.0.1 仍成立
            String partA = i < as.length ? as[i] : "0";
            String partB = i < bs.length ? bs[i] : "0";
            int compared = compareToken(partA, partB);
            if (compared != 0) {
                return compared;
            }
        }
        return 0;
    }

    private static int compareToken(String left, String right) {
        boolean leftNumeric = isDigits(left);
        boolean rightNumeric = isDigits(right);
        if (leftNumeric && rightNumeric) {
            String a = stripLeadingZeros(left);
            String b = stripLeadingZeros(right);
            if (a.length() != b.length()) {
                return a.length() < b.length() ? -1 : 1;
            }
            return a.compareTo(b) == 0 ? 0 : (a.compareTo(b) < 0 ? -1 : 1);
        }
        int compared = left.compareToIgnoreCase(right);
        return compared == 0 ? 0 : (compared < 0 ? -1 : 1);
    }

    private static boolean isDigits(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String stripLeadingZeros(String value) {
        int index = 0;
        while (index < value.length() - 1 && value.charAt(index) == '0') {
            index++;
        }
        return value.substring(index);
    }

    /** 版本排序：优先 versionCode（都 > 0 时），否则比 version 字符串。 */
    public static int compareDescriptors(ComponentDescriptor left, ComponentDescriptor right) {
        int leftCode = left.metadata().versionCode();
        int rightCode = right.metadata().versionCode();
        if (leftCode > 0 && rightCode > 0 && leftCode != rightCode) {
            return leftCode < rightCode ? -1 : 1;
        }
        return compareVersions(left.version(), right.version());
    }

    private static final Comparator<String> VERSION_ORDER = new Comparator<String>() {
        @Override
        public int compare(String left, String right) {
            return compareVersions(left, right);
        }
    };

    private static final Comparator<ComponentDescriptor> DESCRIPTOR_ORDER =
            new Comparator<ComponentDescriptor>() {
                @Override
                public int compare(ComponentDescriptor left, ComponentDescriptor right) {
                    return compareDescriptors(left, right);
                }
            };

    /** 诊断 JSON（组件管理页/日志同源；坏条目也在里面，不静默）。 */
    public static String toJson(File root) {
        ScanResult result = scan(root);
        try {
            JSONObject json = new JSONObject();
            json.put("root", root == null ? "" : root.getAbsolutePath());
            JSONArray components = new JSONArray();
            for (ComponentDescriptor descriptor : result.activeById.values()) {
                components.put(new JSONObject(descriptor.toJson()));
            }
            json.put("active", components);
            JSONArray problems = new JSONArray();
            for (String problem : result.problems) {
                problems.put(problem);
            }
            json.put("problems", problems);
            return json.toString();
        } catch (JSONException error) {
            return "{\"root\":\"" + (root == null ? "" : root.getAbsolutePath())
                    + "\",\"error\":\"toJson failed\"}";
        }
    }
}
