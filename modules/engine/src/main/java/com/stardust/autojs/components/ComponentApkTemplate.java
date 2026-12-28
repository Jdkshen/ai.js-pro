package com.stardust.autojs.components;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * APK 打包组件的「模板事实上层」：{@code files/components/apkbuilder/<version>/assets/template.apk}
 * <b>原地读</b>——定位、可用性判定、清单声明的指纹对账，全部是纯 {@code java.io} 逻辑。
 *
 * <p>本类与 {@link ComponentApkBuildBridge} 的分工，与既有的 {@link ComponentStore}（纯逻辑）/
 * {@link ComponentRegistry}（Android 胶水）完全同构：
 * <ul>
 *   <li><b>本类</b>不 import android.*（只依赖 {@code java.io} + {@code java.util.zip} + org.json），
 *       因此「模板路径怎么解析 / 什么算可用 / 清单声明对不上怎么报」这三件事能在<b>纯 JVM</b> 上跑用例
 *       （{@code tools/components/verify/ApkBuildTemplateCheck.java}）；</li>
 *   <li><b>桥</b>只做 Context → 组件根目录的翻译、反射建 {@code ApkBuilder}、日志与 lastError。</li>
 * </ul>
 *
 * <p><b>为什么要有这条路径</b>：今天宿主取打包模板靠 {@code ApkBuilderPluginHelper.openTemplateSelection}
 * （{@code apps/app/src/main/java/com/jdkshen/aijspro/build/ApkBuilderPluginHelper.java:96-140}）的四档：
 * {@code /sdcard/template.apk} → 宿主缓存 {@code files/apk-builder/<hostVersionCode>/template.apk} →
 * 内置瘦身模板合成（{@code :270-327}，合成产物**又写到同一个缓存路径**）→ 反射调 APK 组件的
 * {@code ensureTemplate(File)} 落一份（{@code :377-412}）。文件形态组件不在 {@code PackageManager} 里，
 * 最后那一档整条走不通；而它的「能力」本质就是**交付一个文件**，所以文件形态下最自然的做法是
 * 「直接读组件目录里的那个文件」，连反射都省了（方案 §4.3 的结论）。
 *
 * <p><b>78 MB 不复制</b>（本类最硬的约束，也是设计上的核心取舍）：
 * <ul>
 *   <li>{@link Resolution#templateFile} 给的是<b>绝对路径</b>，调用方用
 *       {@code new ApkBuilder(File, File, String)}（{@code ApkBuilder.java:145-147}，内部只是
 *       {@code new FileInputStream(file)}）或 {@code new FileInputStream(file)} <b>原地打开</b>；</li>
 *   <li>因此本类<b>不</b>走 {@code ApkBuilderPluginHelper.mergedBundledTemplate:270-327} 那条
 *       「解压 + 与宿主 excluded 条目合成 + 写回缓存」的路 —— 那条路必然在
 *       {@code files/apk-builder/<vc>/template.apk} 再落一份 78 MB；</li>
 *   <li>命中本路径时，宿主缓存那一档<b>对本次打包无效</b>（不读也不写）。两者是**二选一**关系，
 *       不是叠加关系 —— 这一点写在 {@link Resolution#toJson()} 的 {@code channelRelation} 字段里，
 *       免得排障时以为「组件装了但缓存还在用」。</li>
 * </ul>
 *
 * <p><b>「完整模板」与「瘦身模板」的判定（实测口径，不是猜）</b>：
 * 宿主今天有<b>两种</b>模板形态，差别就在有没有 {@code lib/**}：
 * <ul>
 *   <li><b>完整模板</b>：{@code plugins/apkbuilder-plugin/src/main/assets/template.apk} = 77,977,852 B，
 *       中央目录里 <b>14 条</b> {@code lib/arm64-v8a/*.so} ⇒ 自带 native，不需要与宿主合成；</li>
 *   <li><b>瘦身模板</b>：{@code apps/app/src/main/assets/template.apk} = 15,935,039 B，{@code lib/*.so}
 *       <b>0 条</b> ⇒ 必须与 {@code excluded-zip-files.json} 声明的宿主条目合成才能产出可用 APK。</li>
 * </ul>
 * 瘦身模板<b>不能</b>走「原地读」：合成产物必须落在宿主可写目录（就回到复制 78 MB 的老问题），
 * 所以 {@link #unusableReason} 明确把它判成「本路径不可用」并让调用方回落原链路。
 * 这条判据是本类比宿主现状<b>多出来</b>的一条（宿主只看 {@code length >= 20 MiB}），
 * 多它的理由：组件是外部输入、且不像 APK 插件那样有 {@code PackageManager} 兜底，
 * 一个「大小像模板但里面没有 lib」的文件会让打包产出**装不上的 APK**（不是立刻失败，是晚失败）。
 *
 * <p><b>指纹从哪来</b>：组件清单 {@code component.json} 的 {@code template} 段（可选、缺省可用），
 * 与 task-151（w14）打出来的组件包逐字对齐：
 * <pre>
 * "template": {
 *   "asset": "assets/template.apk",   // 相对组件版本目录；缺省就是它
 *   "present": false,                 // 模板是否随包（false ⇒ 由宿主其它通道提供，本路径不可用属预期）
 *   "bytes": 77977852,                // 期望精确字节数（&gt;0 才校验）
 *   "sha256": "1fc6d82d…",            // 期望整包 sha256（本类只**交出**，不自己算，见下）
 *   "minBytes": 20971520,             // 下限（缺省 20 MiB）
 *   "templateVersion": "1.0.2-265",
 *   "templateManifest": "assets/template-manifest.json"
 * }
 * </pre>
 * 这些是 {@link ComponentMetadata} <b>刻意不认识</b>的组件类型专属字段（它只认文档化的通用可选字段，
 * 且不认识的多余键一律忽略 ⇒ 加这一层不需要改它，也就没碰现有 12 个类）。
 *
 * <p><b>整车 sha256 为什么不在本类算</b>：宿主侧 {@code ApkTemplateInspector.inspect(File, source)}
 * （{@code :101-130}）**本来就会**流式算一遍整包 sha256 并给出 {@code info.sha256}；本类再算一遍等于
 * 每次打包多读 78 MB。所以本类只把 {@link Declaration#declaredSha256} **交出去**给宿主对账
 * （两行字符串比较），并把 {@link #matchesDeclaredSha256} 作为显式入口留给「要独立验」的场合。
 */
public final class ComponentApkTemplate {

    public static final String TAG = "ComponentApkTemplate";
    /** 文件形态下这个组件的 id（与 {@code plugins.json} / 组件包的 {@code component.json} 一致）。 */
    public static final String DEFAULT_APKBUILDER_ID = "apkbuilder";
    /** 模板在组件版本目录里的约定相对路径（方案 §2.1 的目录契约；今天 APK 插件里也叫 {@code assets/template.apk}）。 */
    public static final String DEFAULT_TEMPLATE_RELATIVE = "assets/template.apk";
    /**
     * 模板大小下限的缺省值：与 {@code ApkBuilderPluginHelper.java:52}（{@code TEMPLATE_MIN_BYTES}）、
     * {@code plugins/apkbuilder-plugin/.../ApkBuilderPlugin.java:35} 逐字一致（三处同口径，
     * JVM 用例里有一条「源码钉」盯着它们不许漂移）。
     */
    public static final long DEFAULT_MIN_TEMPLATE_BYTES = 20L * 1024 * 1024;
    /** {@code component.json} 里本组件专属的那一段。 */
    public static final String MANIFEST_TEMPLATE_KEY = "template";
    /** 模板相对路径的键（{@code template.asset}）；也兼容顶层 {@code templateFile} 写法。 */
    public static final String MANIFEST_ASSET_KEY = "asset";
    public static final String MANIFEST_LEGACY_ASSET_KEY = "templateFile";
    /**
     * 模板来源短名：与 {@code ApkTemplateInspector} 的 {@code SOURCE_*}（{@code sdcard_override}/
     * {@code host_cache}/{@code bundled_assets}/{@code none}）同风格，宿主把它直接塞进
     * {@code TemplateSelection.info.source}（{@code ApkBuilderPluginHelper.java:100-121}）。
     */
    public static final String SOURCE_COMPONENT = "component";
    /** 模板里判定「完整模板」的条目前缀/后缀：{@code lib/<abi>/*.so} 至少一条。 */
    private static final String LIB_ENTRY_PREFIX = "lib/";
    private static final String LIB_ENTRY_SUFFIX = ".so";
    private static final int MAX_MANIFEST_BYTES = 64 * 1024;
    private static final int MAX_SCAN_ENTRIES = 20000;

    private ComponentApkTemplate() { }

    // ------------------------------------------------------------------ 清单声明（component.json 的 template 段）

    /**
     * 组件对模板的<b>声明</b>（全部可选；一个字段都没有时也能正常工作）。
     *
     * <p>{@link #warnings} 记录的是「声明写坏了但我们仍然用了缺省值」这类事——不静默、也不阻断：
     * 一个字段写错不该让整个组件装不上（清单必填字段的校验仍只走 {@link ComponentMetadata}，唯一口径）。
     */
    public static final class Declaration {

        /** 生效的相对路径（非法声明已回退成 {@link #DEFAULT_TEMPLATE_RELATIVE}）。 */
        public final String assetRelative;
        /** 清单自称「模板随包」。仅信息性：真正的判据是文件在不在（{@link Resolution#present}）。 */
        public final boolean declaredPresent;
        /** 期望精确字节数；{@code <= 0} = 不校验。 */
        public final long declaredBytes;
        /** 期望整包 sha256（小写 hex）；空串 = 未声明/非法。 */
        public final String declaredSha256;
        /** 大小下限（缺省 {@link #DEFAULT_MIN_TEMPLATE_BYTES}）。 */
        public final long minBytes;
        /** 模板版本标签（诊断用，例如 {@code 1.0.2-265}）。 */
        public final String templateVersion;
        /** 模板自带的 manifest 相对路径（诊断用；空串 = 未声明）。 */
        public final String templateManifest;
        /** 声明层面的问题（逐条可读，不含绝对路径）。 */
        public final List<String> warnings;

        Declaration(String assetRelative, boolean declaredPresent, long declaredBytes, String declaredSha256,
                    long minBytes, String templateVersion, String templateManifest, List<String> warnings) {
            this.assetRelative = assetRelative;
            this.declaredPresent = declaredPresent;
            this.declaredBytes = declaredBytes;
            this.declaredSha256 = declaredSha256;
            this.minBytes = minBytes;
            this.templateVersion = templateVersion;
            this.templateManifest = templateManifest;
            this.warnings = Collections.unmodifiableList(warnings);
        }

        /** 一行摘要（日志用）。 */
        public String summary() {
            return "asset=" + assetRelative
                    + " present=" + declaredPresent
                    + " bytes=" + declaredBytes
                    + " sha256=" + (declaredSha256.isEmpty() ? "<none>" : declaredSha256.substring(0, 12) + "…")
                    + " minBytes=" + minBytes
                    + (templateVersion.isEmpty() ? "" : " templateVersion=" + templateVersion)
                    + (warnings.isEmpty() ? "" : " warnings=" + warnings.size());
        }

        void putJson(JSONObject json) {
            put(json, "asset", assetRelative);
            put(json, "present", declaredPresent);
            put(json, "bytes", declaredBytes);
            put(json, "sha256", declaredSha256);
            put(json, "minBytes", minBytes);
            put(json, "templateVersion", templateVersion);
            put(json, "templateManifest", templateManifest);
            put(json, "warnings", new JSONArray(warnings));
        }
    }

    // ------------------------------------------------------------------ 解析结果（一次判定的全部事实）

    /**
     * 一次「组件 → 模板」判定的全部事实。{@link #installed} 与 {@link #usable} 是**两个不同的问题**：
     * 前者「文件形态组件装了没」，后者「这份模板能不能直接喂给 ApkBuilder」。宿主打包链路只认后者。
     */
    public static final class Resolution {

        public final String id;
        /** 组件是否已安装且 active 可用（{@link ComponentStore#requireActive} 能读出描述）。 */
        public final boolean installed;
        /** 未安装时为空串。 */
        public final String version;
        /** 未安装时为 null。 */
        public final File versionDir;
        /** 永远非 null（未安装/清单读不出时是缺省声明）。 */
        public final Declaration declaration;
        /** 模板绝对路径；未安装时为 null（装了但文件不在时指向「本该在」的位置，便于点名）。 */
        public final File templateFile;
        /** 文件存在时是字节数，否则 -1。 */
        public final long bytes;
        /** 模板文件存在。 */
        public final boolean present;
        /** 可以直接原地交给 ApkBuilder（== installed &amp;&amp; present &amp;&amp; 各项判据通过）。 */
        public final boolean usable;
        /** 不可用的原因（点名、可执行）；可用时为空串。 */
        public final String reason;
        /** 全部 warning（声明层 + 判定层，逐条）。 */
        public final List<String> warnings;

        Resolution(String id, boolean installed, String version, File versionDir, Declaration declaration,
                   File templateFile, long bytes, boolean present, boolean usable, String reason,
                   List<String> warnings) {
            this.id = id;
            this.installed = installed;
            this.version = version == null ? "" : version;
            this.versionDir = versionDir;
            this.declaration = declaration;
            this.templateFile = templateFile;
            this.bytes = bytes;
            this.present = present;
            this.usable = usable;
            this.reason = reason == null ? "" : reason;
            this.warnings = Collections.unmodifiableList(warnings);
        }

        /** 宿主打包链路的判定入口：true ⇒ 用组件里的模板；false ⇒ 回落原链路（顺序不变）。 */
        public boolean shouldUseComponent() {
            return installed && usable;
        }

        /** 诊断用的短判定名（{@code component} / {@code host-chain}）。 */
        public String decision() {
            return shouldUseComponent() ? SOURCE_COMPONENT : "host-chain";
        }

        /** 一行摘要（logcat 可 grep：{@code C-COMP ComponentApkTemplate: …}）。 */
        public String summary() {
            StringBuilder text = new StringBuilder(128);
            text.append("id=").append(id)
                    .append(" installed=").append(installed)
                    .append(" version=").append(version.isEmpty() ? "<none>" : version)
                    .append(" template=").append(templateFile == null ? "<none>" : templateFile.getAbsolutePath())
                    .append(" present=").append(present)
                    .append(" bytes=").append(bytes)
                    .append(" usable=").append(usable)
                    .append(" decision=").append(decision());
            if (!reason.isEmpty()) {
                text.append(" reason=").append(reason);
            }
            if (!warnings.isEmpty()) {
                text.append(" warnings=").append(warnings.size());
            }
            return text.toString();
        }

        /** 诊断 JSON（{@link ComponentApkBuildBridge#describe} 在其上补桥自身字段）。 */
        public String toJson() {
            // 所有 put 都走本类吞掉 JSONException 的私有 helper（诊断 JSON 的字段不该让整条路径失败），
            // 因此这里没有受检异常要处理 —— 写 try/catch(JSONException) 反而会被 javac 判成「never thrown」。
            JSONObject json = new JSONObject();
            put(json, "id", id);
            put(json, "installed", installed);
            put(json, "version", version);
            put(json, "versionDir", versionDir == null ? "" : versionDir.getAbsolutePath());
            put(json, "templateFile", templateFile == null ? "" : templateFile.getAbsolutePath());
            put(json, "templatePresent", present);
            put(json, "templateBytes", bytes);
            put(json, "templateUsable", usable);
            put(json, "decision", decision());
            put(json, "reason", reason);
            JSONObject jsonDeclaration = new JSONObject();
            declaration.putJson(jsonDeclaration);
            put(json, "templateDeclaration", jsonDeclaration);
            put(json, "warnings", new JSONArray(warnings));
            put(json, "channelRelation", CHANNEL_RELATION);
            return json.toString();
        }
    }

    /**
     * 「与宿主缓存通道的关系」——写进诊断 JSON，避免排障时误读。
     * 两个通道是**二选一**：命中组件时既不读也不写 {@code files/apk-builder/<versionCode>/template.apk}。
     */
    public static final String CHANNEL_RELATION = "命中文件形态组件时，宿主缓存 files/apk-builder/<versionCode>/template.apk "
            + "（以及内置瘦身模板合成步骤）对本次打包不生效：模板原地读组件目录、不复制、不合成；"
            + "两通道是二选一，不是叠加。";

    // ------------------------------------------------------------------ 判定入口

    /** 默认 id（{@value #DEFAULT_APKBUILDER_ID}）的判定。 */
    public static Resolution resolve(File componentRoot) {
        return resolve(componentRoot, DEFAULT_APKBUILDER_ID);
    }

    /**
     * 组件根目录（{@code <filesDir>/components}）+ id → 模板判定。<b>永不抛</b>：任何异常都变成
     * {@code installed=false}/{@code usable=false} + 『点名原因』。
     *
     * @param componentRoot 组件根目录（{@link ComponentStore#root} 的产物）；null 视为不可用
     * @param id            组件 id；null/空用 {@value #DEFAULT_APKBUILDER_ID}
     */
    public static Resolution resolve(File componentRoot, String id) {
        String effectiveId = normalizeId(id);
        if (componentRoot == null) {
            return notInstalled(effectiveId, "组件根目录为 null（拿不到 filesDir），本路径不可用",
                    new ArrayList<String>());
        }
        ComponentDescriptor descriptor;
        try {
            descriptor = ComponentStore.requireActive(componentRoot, effectiveId);
            ComponentTransaction.checkPublisher(componentRoot, effectiveId, descriptor.version());
        } catch (ComponentException error) {
            return notInstalled(effectiveId, error.describe(), new ArrayList<String>());
        } catch (Throwable error) {
            return notInstalled(effectiveId, "[COMPONENT_ACTIVE_UNREADABLE] " + error, new ArrayList<String>());
        }
        return resolveDescriptor(effectiveId, descriptor);
    }

    /**
     * 直接按一个<b>版本目录</b>判定（离线用例/「这个版本目录能不能用」自查）。
     * 与 {@link #resolve(File, String)} 的差别：这里不读 {@code active} 标记，只要求目录里有 {@code READY}。
     */
    public static Resolution resolveVersionDir(File versionDir) {
        List<String> warnings = new ArrayList<String>();
        if (versionDir == null || !versionDir.isDirectory()) {
            return notInstalled(normalizeId(null),
                    "组件版本目录不存在：" + (versionDir == null ? "<null>" : versionDir.getAbsolutePath()),
                    warnings);
        }
        File parent = versionDir.getParentFile();
        String id = parent == null ? normalizeId(null) : normalizeId(parent.getName());
        try {
            return resolveDescriptor(id, ComponentDescriptor.read(versionDir));
        } catch (ComponentException error) {
            return notInstalled(id, error.describe(), warnings);
        } catch (Throwable error) {
            return notInstalled(id, "[COMPONENT_VERSION_DIR_UNREADABLE] " + error, warnings);
        }
    }

    /** 读一个版本目录里 {@code component.json} 的 {@code template} 段（缺省全可用；<b>永不抛</b>）。 */
    public static Declaration declarationOf(File versionDir) {
        List<String> warnings = new ArrayList<String>();
        if (versionDir == null || !versionDir.isDirectory()) {
            return defaults(warnings, "组件版本目录不存在，按缺省模板路径 " + DEFAULT_TEMPLATE_RELATIVE + " 处理");
        }
        JSONObject root;
        try {
            File manifest = new File(versionDir, ComponentManifest.FILE_NAME);
            if (!manifest.isFile()) {
                return defaults(warnings, "组件目录里没有 " + ComponentManifest.FILE_NAME
                        + "，按缺省模板路径处理：" + manifest.getAbsolutePath());
            }
            root = new JSONObject(new String(ComponentArchive.readFile(manifest, MAX_MANIFEST_BYTES), "UTF-8"));
        } catch (Throwable error) {
            return defaults(warnings, "读 " + ComponentManifest.FILE_NAME + " 的 template 段失败（按缺省处理）：" + error);
        }
        JSONObject json = root.optJSONObject(MANIFEST_TEMPLATE_KEY);
        if (json == null) {
            // 兼容另一种写法（顶层 templateFile）——task-151 的组件包用的是 template.asset，这里两条都认。
            String legacy = root.optString(MANIFEST_LEGACY_ASSET_KEY, "").trim();
            if (legacy.isEmpty()) {
                return defaults(warnings, "");
            }
            json = new JSONObject();
            try {
                json.put(MANIFEST_ASSET_KEY, legacy);
            } catch (JSONException ignored) {
                // 不可能失败（键值都是非 null 字符串）
            }
            warnings.add("清单用了顶层 " + MANIFEST_LEGACY_ASSET_KEY + "（建议改成 " + MANIFEST_TEMPLATE_KEY
                    + "." + MANIFEST_ASSET_KEY + "）：" + legacy);
        }
        String asset = safeRelativeOr(json.optString(MANIFEST_ASSET_KEY, "").trim(), DEFAULT_TEMPLATE_RELATIVE,
                MANIFEST_TEMPLATE_KEY + "." + MANIFEST_ASSET_KEY, warnings);
        boolean present = json.optBoolean("present", false);
        long declaredBytes = json.optLong("bytes", 0L);
        if (declaredBytes < 0) {
            warnings.add("清单 " + MANIFEST_TEMPLATE_KEY + ".bytes 是负数（" + declaredBytes + "），按「不校验」处理");
            declaredBytes = 0L;
        }
        String declaredSha256 = json.optString("sha256", "").trim();
        if (!declaredSha256.isEmpty()) {
            if (ComponentMetadata.isSha256Hex(declaredSha256)) {
                declaredSha256 = ComponentMetadata.normalizeSha(declaredSha256);
            } else {
                warnings.add("清单 " + MANIFEST_TEMPLATE_KEY + ".sha256 不是 64 位十六进制（" + declaredSha256
                        + "），按「未声明」处理");
                declaredSha256 = "";
            }
        }
        long minBytes = json.optLong("minBytes", DEFAULT_MIN_TEMPLATE_BYTES);
        if (minBytes <= 0) {
            warnings.add("清单 " + MANIFEST_TEMPLATE_KEY + ".minBytes=" + minBytes + " 非正数，按缺省 "
                    + DEFAULT_MIN_TEMPLATE_BYTES + " 处理");
            minBytes = DEFAULT_MIN_TEMPLATE_BYTES;
        } else if (minBytes < DEFAULT_MIN_TEMPLATE_BYTES) {
            warnings.add("清单 " + MANIFEST_TEMPLATE_KEY + ".minBytes=" + minBytes + " 低于宿主默认 "
                    + DEFAULT_MIN_TEMPLATE_BYTES + "（按声明执行；完整性另有 lib/ 与 bytes 两条判据兜着）");
        }
        String templateVersion = json.optString("templateVersion", "").trim();
        String templateManifest = safeRelativeOr(json.optString("templateManifest", "").trim(), "",
                MANIFEST_TEMPLATE_KEY + ".templateManifest", warnings);
        return new Declaration(asset, present, declaredBytes, declaredSha256, minBytes, templateVersion,
                templateManifest, warnings);
    }

    /** 版本目录里的模板绝对路径（不做任何可用性判断）。 */
    public static File templateFileOf(File versionDir, String relative) {
        if (versionDir == null) {
            return null;
        }
        String effective = ComponentMetadata.isSafeRelativePath(relative) ? relative : DEFAULT_TEMPLATE_RELATIVE;
        return new File(versionDir, effective);
    }

    // ------------------------------------------------------------------ 可用性判据（逐条可点名）

    /** 模板文件能不能<b>原地</b>喂给 {@code ApkBuilder}；返回空串表示可以，否则返回点名原因。 */
    public static String unusableReason(File templateFile, Declaration declaration) {
        Declaration effective = declaration == null ? defaults(new ArrayList<String>(), "") : declaration;
        if (templateFile == null) {
            return "[APKBUILD_TEMPLATE_PATH_MISSING] 模板路径解析不出来（组件版本目录为 null）";
        }
        if (!templateFile.isFile()) {
            return "[APKBUILD_TEMPLATE_MISSING] 组件目录里没有模板文件：" + templateFile.getAbsolutePath()
                    + (effective.declaredPresent
                    ? "（清单 template.present=true 却找不到 ⇒ 组件包残缺，建议重装该组件）"
                    : "（清单 template.present=false ⇒ 属预期：这版组件只声明模板指纹，模板由宿主其它通道提供）");
        }
        if (!hasZipMagic(templateFile)) {
            return "[APKBUILD_TEMPLATE_NOT_ZIP] 模板前 4 字节不是 zip 魔数（PK\\x03\\x04）："
                    + templateFile.getAbsolutePath() + " 不是 APK/zip（下载中断或被别的东西占名？）";
        }
        long length = templateFile.length();
        if (length < effective.minBytes) {
            return "[APKBUILD_TEMPLATE_TOO_SMALL] 模板只有 " + length + " 字节 &lt; minBytes=" + effective.minBytes
                    + "：" + templateFile.getAbsolutePath()
                    + "。瘦身模板（约 15.9 MB，无 lib/）必须与宿主 excluded-zip-files.json 合成才能产出可用 APK，"
                    + "而合成产物只能落宿主可写目录（= 复制一份 78 MB）⇒ 本路径不接管，请回落宿主原链路";
        }
        if (effective.declaredBytes > 0 && length != effective.declaredBytes) {
            return "[APKBUILD_TEMPLATE_SIZE_MISMATCH] 模板 " + length + " 字节与清单声明 "
                    + MANIFEST_TEMPLATE_KEY + ".bytes=" + effective.declaredBytes + " 不一致："
                    + templateFile.getAbsolutePath() + "（文件被截断/替换？）";
        }
        int libCount = countNativeLibEntries(templateFile);
        if (libCount == 0) {
            return "[APKBUILD_TEMPLATE_SLIM] 模板中央目录里没有 " + LIB_ENTRY_PREFIX + "**" + LIB_ENTRY_SUFFIX
                    + " 条目（= 瘦身模板）：" + templateFile.getAbsolutePath()
                    + "。完整模板才有 lib/（实测：插件全量模板 14 条、宿主瘦身模板 0 条）；"
                    + "瘦身模板要合成，不能原地读 ⇒ 本路径不接管，请回落宿主原链路";
        }
        if (libCount < 0) {
            return "[APKBUILD_TEMPLATE_UNREADABLE] 打不开模板的 zip 中央目录（文件损坏/非 zip）："
                    + templateFile.getAbsolutePath();
        }
        return "";
    }

    /** 模板是不是「完整模板」（自带 {@code lib/**}{@code .so}）。读不出来一律 false（保守）。 */
    public static boolean isUsableTemplate(File templateFile) {
        return unusableReason(templateFile, null).isEmpty();
    }

    /** 前 4 字节是不是 zip 魔数（{@code PK\x03\x04} 普通 / {@code PK\x05\x06} 空包 / {@code PK\x07\x08} 分卷）。 */
    public static boolean hasZipMagic(File file) {
        if (file == null || !file.isFile()) {
            return false;
        }
        RandomAccessFile handle = null;
        try {
            handle = new RandomAccessFile(file, "r");
            if (handle.length() < 4) {
                return false;
            }
            int b0 = handle.read();
            int b1 = handle.read();
            int b2 = handle.read();
            int b3 = handle.read();
            if (b0 != 'P' || b1 != 'K') {
                return false;
            }
            return (b2 == 3 && b3 == 4) || (b2 == 5 && b3 == 6) || (b2 == 7 && b3 == 8);
        } catch (Throwable error) {
            return false;
        } finally {
            closeQuietly(handle);
        }
    }

    /**
     * 模板里 {@code lib/**.so} 的条目数（只读中央目录，不解压）。
     *
     * @return 条目数；{@code -1} = 打不开（不是 zip / 文件损坏 / 被占用）
     */
    public static int countNativeLibEntries(File file) {
        if (file == null || !file.isFile()) {
            return -1;
        }
        ZipFile zip = null;
        try {
            zip = new ZipFile(file);
            int count = 0;
            int scanned = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements() && scanned < MAX_SCAN_ENTRIES) {
                ZipEntry entry = entries.nextElement();
                scanned++;
                String name = entry == null ? null : entry.getName();
                if (name == null) {
                    continue;
                }
                if (name.startsWith(LIB_ENTRY_PREFIX) && name.endsWith(LIB_ENTRY_SUFFIX)) {
                    count++;
                }
            }
            return count;
        } catch (Throwable error) {
            return -1;
        } finally {
            closeQuietly(zip);
        }
    }

    /** 显式整车 sha256 校验（**默认不要用**：78 MB 全量读；宿主侧 inspect 已经算过一遍）。 */
    public static boolean matchesDeclaredSha256(File file, String declaredSha256) {
        if (file == null || !file.isFile() || declaredSha256 == null
                || !ComponentMetadata.isSha256Hex(declaredSha256)) {
            return false;
        }
        java.io.InputStream input = null;
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            input = new java.io.FileInputStream(file);
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest.digest()) {
                hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            }
            return hex.toString().equals(ComponentMetadata.normalizeSha(declaredSha256));
        } catch (Throwable error) {
            return false;
        } finally {
            closeQuietly(input);
        }
    }

    // ------------------------------------------------------------------ 内部

    private static Resolution resolveDescriptor(String id, ComponentDescriptor descriptor) {
        List<String> warnings = new ArrayList<String>();
        try {
            File versionDir = descriptor.versionDir();
            Declaration declaration = declarationOf(versionDir);
            warnings.addAll(declaration.warnings);
            File templateFile = templateFileOf(versionDir, declaration.assetRelative);
            boolean present = templateFile != null && templateFile.isFile();
            long bytes = present ? templateFile.length() : -1L;
            String reason = unusableReason(templateFile, declaration);
            boolean usable = reason.isEmpty();
            if (declaration.declaredBytes > 0 && present && bytes != declaration.declaredBytes) {
                warnings.add("模板字节数与清单声明不一致：实际 " + bytes + " / 声明 " + declaration.declaredBytes);
            }
            return new Resolution(id, true, descriptor.version(), versionDir, declaration, templateFile, bytes,
                    present, usable, reason, warnings);
        } catch (Throwable error) {
            return notInstalled(id, "[APKBUILD_TEMPLATE_RESOLVE_FAILED] " + error, warnings);
        }
    }

    private static Resolution notInstalled(String id, String reason, List<String> extraWarnings) {
        List<String> warnings = new ArrayList<String>(extraWarnings);
        return new Resolution(id, false, "", null, defaults(warnings, ""), null, -1L, false, false, reason, warnings);
    }

    private static Declaration defaults(List<String> warnings, String note) {
        if (note != null && !note.isEmpty()) {
            warnings.add(note);
        }
        return new Declaration(DEFAULT_TEMPLATE_RELATIVE, false, 0L, "", DEFAULT_MIN_TEMPLATE_BYTES, "", "",
                warnings);
    }

    private static String safeRelativeOr(String value, String fallback, String field, List<String> warnings) {
        if (value == null || value.isEmpty()) {
            return fallback;
        }
        if (!ComponentMetadata.isSafeRelativePath(value) || value.endsWith("/")) {
            warnings.add("清单 " + field + " 不是组件目录内的相对路径（不含 .. / 绝对路径 / 反斜杠 / 结尾斜杠），"
                    + "已回退成 " + (fallback.isEmpty() ? "<空>" : fallback) + "：实际=" + value);
            return fallback;
        }
        return value;
    }

    private static String normalizeId(String id) {
        String trimmed = id == null ? "" : id.trim();
        return trimmed.isEmpty() ? DEFAULT_APKBUILDER_ID : trimmed;
    }

    private static void put(JSONObject json, String key, Object value) {
        try {
            json.put(key, value == null ? JSONObject.NULL : value);
        } catch (JSONException ignored) {
            // 诊断 JSON 的字段不该让整条路径失败
        }
    }

    private static void closeQuietly(RandomAccessFile file) {
        if (file == null) {
            return;
        }
        try {
            file.close();
        } catch (IOException ignored) {
            // 关闭失败不影响判定
        }
    }

    private static void closeQuietly(ZipFile file) {
        if (file == null) {
            return;
        }
        try {
            file.close();
        } catch (IOException ignored) {
            // 关闭失败不影响判定
        }
    }

    private static void closeQuietly(java.io.InputStream input) {
        if (input == null) {
            return;
        }
        try {
            input.close();
        } catch (IOException ignored) {
            // 关闭失败不影响判定
        }
    }
}
