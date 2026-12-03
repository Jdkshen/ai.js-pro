package com.stardust.autojs.components;

/**
 * 文件形态组件的统一失败类型（task-150 生产侧新增）。
 *
 * <p>PoC（task-148）里 4 个类各带自己的嵌套异常（{@code ComponentManifest.InvalidManifestException} /
 * {@code ComponentArchive.ArchiveException} / {@code ComponentEntryProbe.ProbeException}），那 4 个类
 * **已冻结**；生产侧把安装器/装配器/GC/OCR 桥的失败收敛成这一种，理由有三：
 * <ol>
 *   <li>脚本侧（{@code $ocr} 回落判定）只需要 {@code catch (IllegalStateException)} 一处；</li>
 *   <li>{@link #code} 与 PoC 的失败码表同名（{@code COMPONENT_NOT_INSTALLED}/{@code DEX_MISSING}/
 *       {@code NATIVE_ABI_MISMATCH}...），日志/文档共用一张表，不出现第二份口径；</li>
 *   <li>{@link #id} / {@link #path} 把「是哪个组件、哪个绝对路径」结构化成字段，不再靠人眼从 message 里抠
 *       （本仓库既有教训：失败必须点名路径 + 原因，不静默）。</li>
 * </ol>
 *
 * <p>message 的构造规则：{@code "[CODE] 原因（组件=<id>）（路径=<绝对路径>）"} —— 调用方把可执行指引写进原因，
 * decorate 只负责把 code/id/path 摆到固定位置，保证 logcat 里可 grep。
 */
public class ComponentException extends IllegalStateException {

    /** 步骤码；与 PoC 失败码表同源（见 tools/fixtures/file-component/README.md §5）。 */
    public final String code;
    /** 组件 id；非组件级失败时为 null。 */
    public final String id;
    /** 相关绝对路径；没有具体路径时为 null。 */
    public final String path;

    public ComponentException(String code, String message) {
        this(code, null, null, message, null);
    }

    public ComponentException(String code, String message, Throwable cause) {
        this(code, null, null, message, cause);
    }

    public ComponentException(String code, String id, String path, String message) {
        this(code, id, path, message, null);
    }

    public ComponentException(String code, String id, String path, String message, Throwable cause) {
        super(decorate(code, id, path, message), cause);
        this.code = code == null ? "" : code;
        this.id = id;
        this.path = path;
    }

    /** 结构化摘要（日志用；与 {@link #getMessage()} 同文，保留同名方法便于调用方显式取）。 */
    public String describe() {
        return getMessage();
    }

    private static String decorate(String code, String id, String path, String message) {
        StringBuilder text = new StringBuilder(64);
        text.append('[').append(code == null || code.isEmpty() ? "COMPONENT_ERROR" : code).append("] ");
        text.append(message == null ? "" : message);
        if (id != null && !id.isEmpty()) {
            text.append("（组件=").append(id).append('）');
        }
        if (path != null && !path.isEmpty()) {
            text.append("（路径=").append(path).append('）');
        }
        return text.toString();
    }
}
