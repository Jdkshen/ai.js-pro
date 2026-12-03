import com.stardust.autojs.components.ComponentApkTemplate;
import com.stardust.autojs.components.ComponentArchive;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * task-152：APK 打包组件「宿主侧模板取数」的<b>纯 JVM</b> 用例集（不 build / 不装机 / 不碰设备）。
 *
 * <p>被测对象是 {@code modules/engine/src/main/java/com/stardust/autojs/components/ComponentApkTemplate.java}
 * （纯 java.io，不 import android.* —— 这正是把它与 {@code ComponentApkBuildBridge} 拆开的原因）：
 * <ul>
 *   <li>清单 {@code template} 段的解析与容错（路径/bytes/sha256/minBytes 缺省与非法值）；</li>
 *   <li>{@code files/components/<id>/<version>/{component.json,READY,assets/template.apk}} 的路径解析；</li>
 *   <li>「能不能原地交给 ApkBuilder」的四条判据（存在 / zip 魔数 / 大小下限与声明值 / 中央目录里至少一条 lib/**.so）；</li>
 *   <li>回落判定（未装 / 装了但模板不在 / 瘦身模板 / 坏文件 ⇒ 一律 usable=false 且**点名**原因）；</li>
 *   <li>两条源码钉：① minBytes 与宿主两处常量同口径；② 桥与模板类里**没有任何拷贝代码**（78 MB 不复制这条不变量）。</li>
 * </ul>
 *
 * <p>不覆盖（JVM 上做不到，属真机边界）：{@code Context.getFilesDir()} 真实路径、{@code ApkBuilder} 反射构造、
 * 真实 78 MB 模板的整包 sha256 复核耗时、打包产物能不能装。这些在交付说明的「未验证边界」里逐条写死。
 *
 * <p>退出码：0 = 全过；1 = 有断言失败；2 = 用法/环境问题。
 */
public final class ApkBuildTemplateCheck {

    private static int passed = 0;
    private static int failed = 0;
    private static int skipped = 0;
    private static String repoRoot = ".";
    private static File workRoot;

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            repoRoot = args[0];
        }
        workRoot = new File(System.getProperty("java.io.tmpdir"),
                "apkbuilder-template-check-" + System.nanoTime());
        System.out.println("APKBUILD_ROOT " + workRoot.getAbsolutePath());
        if (!workRoot.mkdirs() && !workRoot.isDirectory()) {
            System.out.println("APKBUILD_FATAL 无法创建临时目录：" + workRoot.getAbsolutePath());
            System.exit(2);
        }
        try {
            declarationChecks();
            pathAndUsabilityChecks();
            fallbackChecks();
            neverThrowsChecks();
            realTemplateChecks();
            sourcePinChecks();
            w14ArtifactChecks();
        } finally {
            deleteTree(workRoot);
        }
        System.out.println("APKBUILD_SUMMARY passed=" + passed + " failed=" + failed + " skipped=" + skipped);
        System.exit(failed == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ 1) 清单 template 段

    private static void declarationChecks() throws Exception {
        // 1.1 没有 template 段 ⇒ 缺省 assets/template.apk
        File root = newRoot();
        makeVersion(root, "apkbuilder", "1.0.0", null, true, true);
        ComponentApkTemplate.Resolution resolution = ComponentApkTemplate.resolve(root, "apkbuilder");
        expect("default_asset_relative", resolution.declaration.assetRelative, ComponentApkTemplate.DEFAULT_TEMPLATE_RELATIVE);
        expect("default_min_bytes", String.valueOf(resolution.declaration.minBytes),
                String.valueOf(20L * 1024 * 1024));
        check("default_no_declared_bytes", resolution.declaration.declaredBytes == 0L,
                "declaredBytes=" + resolution.declaration.declaredBytes);

        // 1.2 正常声明（与 task-151 组件包同形）
        root = newRoot();
        String declared = "\"template\":{\"asset\":\"assets/tpl/full.apk\",\"present\":true,"
                + "\"bytes\":1234,\"sha256\":\"1FC6D82DA6473A3FF19964B8165E6B5594F88C4FDEAF4BEFD3407B02197D67C2\","
                + "\"minBytes\":1024,\"templateVersion\":\"1.0.2-265\","
                + "\"templateManifest\":\"assets/template-manifest.json\"}";
        File versionDir = makeVersion(root, "apkbuilder", "1.0.0", declared, true, true);
        ComponentApkTemplate.Resolution full = ComponentApkTemplate.resolve(root, "apkbuilder");
        expect("manifest_asset_honored", full.declaration.assetRelative, "assets/tpl/full.apk");
        expect("manifest_bytes_honored", String.valueOf(full.declaration.declaredBytes), "1234");
        expect("manifest_sha_lowercased", full.declaration.declaredSha256,
                "1fc6d82da6473a3ff19964b8165e6b5594f88c4fdeaf4befd3407b02197d67c2");
        expect("manifest_min_bytes_honored", String.valueOf(full.declaration.minBytes), "1024");
        expect("manifest_template_version", full.declaration.templateVersion, "1.0.2-265");
        expect("manifest_template_manifest", full.declaration.templateManifest, "assets/template-manifest.json");
        check("manifest_min_bytes_below_default_warns", full.declaration.warnings.size() == 1,
                "warnings=" + full.declaration.warnings);

        // 1.3 非法路径 / 非法 sha / 非正 minBytes / 负数 bytes ⇒ 回退或忽略 + 逐条 warning，不抛
        root = newRoot();
        String broken = "\"template\":{\"asset\":\"../../escape.apk\",\"present\":true,\"bytes\":-5,"
                + "\"sha256\":\"not-a-sha\",\"minBytes\":0}";
        makeVersion(root, "apkbuilder", "1.0.0", broken, true, true);
        ComponentApkTemplate.Resolution brokenResolution = ComponentApkTemplate.resolve(root, "apkbuilder");
        expect("unsafe_asset_falls_back", brokenResolution.declaration.assetRelative,
                ComponentApkTemplate.DEFAULT_TEMPLATE_RELATIVE);
        expect("bad_sha_ignored", brokenResolution.declaration.declaredSha256, "");
        expect("negative_bytes_ignored", String.valueOf(brokenResolution.declaration.declaredBytes), "0");
        expect("nonpositve_min_bytes_falls_back", String.valueOf(brokenResolution.declaration.minBytes),
                String.valueOf(ComponentApkTemplate.DEFAULT_MIN_TEMPLATE_BYTES));
        check("broken_declaration_has_4_warnings", brokenResolution.declaration.warnings.size() == 4,
                "warnings=" + brokenResolution.declaration.warnings);

        // 1.4 兼容顶层 templateFile 写法
        root = newRoot();
        makeVersion(root, "apkbuilder", "1.0.0", "\"templateFile\":\"assets/legacy.apk\"", true, true);
        ComponentApkTemplate.Resolution legacy = ComponentApkTemplate.resolve(root, "apkbuilder");
        expect("legacy_templateFile_honored", legacy.declaration.assetRelative, "assets/legacy.apk");
        check("legacy_templateFile_warns", legacy.declaration.warnings.size() == 1,
                "warnings=" + legacy.declaration.warnings);

        // 1.5 component.json 缺失 / 坏 JSON 也不抛
        root = newRoot();
        File versionDir2 = makeVersion(root, "apkbuilder", "1.0.0", null, true, true);
        File manifest = new File(versionDir2, "component.json");
        writeText(manifest, "{ not json");
        ComponentApkTemplate.Declaration badJson = ComponentApkTemplate.declarationOf(versionDir2);
        expect("bad_json_manifest_falls_back", badJson.assetRelative, ComponentApkTemplate.DEFAULT_TEMPLATE_RELATIVE);
        check("bad_json_manifest_warns", badJson.warnings.size() == 1, "warnings=" + badJson.warnings);
    }

    // ------------------------------------------------------------------ 2) 路径与四条可用性判据

    private static void pathAndUsabilityChecks() throws Exception {
        // 2.1 装了 + 模板不在（task-151 默认发行形态 present=false）
        File root = newRoot();
        makeVersion(root, "apkbuilder", "1.0.0",
                "\"template\":{\"asset\":\"assets/template.apk\",\"present\":false}", true, true);
        ComponentApkTemplate.Resolution missing = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("installed_true_when_active", missing.installed, "installed=" + missing.installed);
        check("missing_template_not_present", !missing.present, "present=" + missing.present);
        check("missing_template_not_usable", !missing.usable, "usable=" + missing.usable);
        expect("missing_template_decision", missing.decision(), "host-chain");
        expectContains("missing_template_reason", missing.reason, "[APKBUILD_TEMPLATE_MISSING]");
        expectContains("missing_template_reason_names_present_false", missing.reason, "present=false");
        check("missing_template_path_points_at_expected",
                missing.templateFile != null && missing.templateFile.getAbsolutePath().replace('\\', '/')
                        .endsWith("apkbuilder/1.0.0/assets/template.apk"),
                "templateFile=" + missing.templateFile);

        // 2.2 瘦身模板（无 lib/**.so）被点名拒绝
        //    夹具要先把「大小」这一关过掉（声明 minBytes=1024），否则先命中的是 TOO_SMALL 而不是 SLIM ——
        //    真实瘦身模板 15,935,039 B 命中的是 TOO_SMALL（见 real_slim_template_rejected），两条都要有。
        root = newRoot();
        File versionDir = makeVersion(root, "apkbuilder", "1.0.0",
                "\"template\":{\"present\":true,\"minBytes\":1024}", true, true);
        writeZip(new File(versionDir, "assets/template.apk"), new String[]{"assets/init.js"}, 4096);
        ComponentApkTemplate.Resolution slim = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("slim_template_not_usable", !slim.usable, "usable=" + slim.usable + " reason=" + slim.reason);
        expectContains("slim_template_reason", slim.reason, "APKBUILD_TEMPLATE_SLIM");
        check("slim_template_lib_count_zero",
                ComponentApkTemplate.countNativeLibEntries(new File(versionDir, "assets/template.apk")) == 0,
                "libCount=" + ComponentApkTemplate.countNativeLibEntries(new File(versionDir, "assets/template.apk")));

        // 2.3 完整模板 + 合法声明 ⇒ 可用（minBytes 用声明值，夹具才能做小）
        root = newRoot();
        File versionDir3 = makeVersion(root, "apkbuilder", "1.0.0",
                "\"template\":{\"asset\":\"assets/template.apk\",\"present\":true,\"minBytes\":1024}", true, true);
        File template = new File(versionDir3, "assets/template.apk");
        writeZip(template, new String[]{"assets/init.js", "lib/arm64-v8a/libfake.so"}, 4096);
        ComponentApkTemplate.Resolution usable = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("full_template_usable", usable.usable, "usable=" + usable.usable + " reason=" + usable.reason);
        expect("full_template_decision", usable.decision(), "component");
        check("full_template_should_use", usable.shouldUseComponent(), "shouldUseComponent=false");
        check("full_template_bytes", usable.bytes == template.length(), "bytes=" + usable.bytes + " len=" + template.length());
        check("full_template_lib_count",
                ComponentApkTemplate.countNativeLibEntries(template) == 1,
                "libCount=" + ComponentApkTemplate.countNativeLibEntries(template));

        // 2.4 非 zip（魔数不对）被点名拒绝
        root = newRoot();
        File versionDir4 = makeVersion(root, "apkbuilder", "1.0.0",
                "\"template\":{\"present\":true,\"minBytes\":16}", true, true);
        File garbage = new File(versionDir4, "assets/template.apk");
        writeText(garbage, "this is not a zip file, it is a decoy ........................");
        ComponentApkTemplate.Resolution notZip = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("garbage_not_usable", !notZip.usable, "usable=" + notZip.usable);
        expectContains("garbage_reason", notZip.reason, "APKBUILD_TEMPLATE_NOT_ZIP");
        check("garbage_lib_count_negative", ComponentApkTemplate.countNativeLibEntries(garbage) < 0,
                "libCount=" + ComponentApkTemplate.countNativeLibEntries(garbage));

        // 2.5 小于 minBytes 被点名拒绝（这里用缺省 20 MiB，夹具必然小于它）
        root = newRoot();
        File versionDir5 = makeVersion(root, "apkbuilder", "1.0.0", null, true, true);
        writeZip(new File(versionDir5, "assets/template.apk"),
                new String[]{"assets/init.js", "lib/arm64-v8a/libfake.so"}, 1024);
        ComponentApkTemplate.Resolution tooSmall = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("too_small_not_usable", !tooSmall.usable, "usable=" + tooSmall.usable);
        expectContains("too_small_reason", tooSmall.reason, "APKBUILD_TEMPLATE_TOO_SMALL");

        // 2.6 声明 bytes 与实际不符被点名拒绝
        root = newRoot();
        File versionDir6 = makeVersion(root, "apkbuilder", "1.0.0",
                "\"template\":{\"present\":true,\"bytes\":999999,\"minBytes\":1024}", true, true);
        writeZip(new File(versionDir6, "assets/template.apk"),
                new String[]{"assets/init.js", "lib/arm64-v8a/libfake.so"}, 4096);
        ComponentApkTemplate.Resolution mismatch = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("bytes_mismatch_not_usable", !mismatch.usable, "usable=" + mismatch.usable);
        expectContains("bytes_mismatch_reason", mismatch.reason, "APKBUILD_TEMPLATE_SIZE_MISMATCH");
        check("bytes_mismatch_warns", mismatch.warnings.size() >= 1, "warnings=" + mismatch.warnings);

        // 2.7 声明 bytes 与实际一致 ⇒ 可用
        root = newRoot();
        File versionDir7 = makeVersion(root, "apkbuilder", "1.0.0", null, true, true);
        File template7 = new File(versionDir7, "assets/template.apk");
        writeZip(template7, new String[]{"assets/init.js", "lib/arm64-v8a/libfake.so"}, 4096);
        writeText(new File(versionDir7, "component.json"),
                manifestJson("apkbuilder", "1.0.0", "\"template\":{\"present\":true,\"minBytes\":1024,\"bytes\":"
                        + template7.length() + "}"));
        ComponentApkTemplate.Resolution bytesOk = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("bytes_match_usable", bytesOk.usable, "usable=" + bytesOk.usable + " reason=" + bytesOk.reason);

        // 2.8 声明的 sha256 只「交出去」不自己算；显式入口 matchesDeclaredSha256 才真算
        String sha = sha256Hex(template7);
        writeText(new File(versionDir7, "component.json"),
                manifestJson("apkbuilder", "1.0.0", "\"template\":{\"present\":true,\"minBytes\":1024,"
                        + "\"bytes\":" + template7.length() + ",\"sha256\":\"" + sha.toUpperCase(Locale.ROOT) + "\"}"));
        ComponentApkTemplate.Resolution shaResolution = ComponentApkTemplate.resolve(root, "apkbuilder");
        expect("declared_sha_lowercased", shaResolution.declaration.declaredSha256, sha);
        check("explicit_sha_check_true",
                ComponentApkTemplate.matchesDeclaredSha256(template7, sha), "matchesDeclaredSha256=false");
        String wrongSha = (sha.charAt(0) == 'a' ? "b" : "a") + sha.substring(1);
        check("explicit_sha_check_rejects_wrong",
                !ComponentApkTemplate.matchesDeclaredSha256(template7, wrongSha),
                "wrong sha 被判成通过：sha=" + sha + " wrong=" + wrongSha);
    }

    // ------------------------------------------------------------------ 3) 回落判定

    private static void fallbackChecks() throws Exception {
        // 3.1 未安装（空根目录）
        File root = newRoot();
        ComponentApkTemplate.Resolution notInstalled = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("empty_root_not_installed", !notInstalled.installed, "installed=" + notInstalled.installed);
        check("empty_root_not_usable", !notInstalled.usable, "usable=" + notInstalled.usable);
        expect("empty_root_decision", notInstalled.decision(), "host-chain");
        expectContains("empty_root_reason", notInstalled.reason, "COMPONENT_NOT_INSTALLED");

        // 3.2 有版本目录但没有 active 标记（装上了没激活）
        root = newRoot();
        makeVersion(root, "apkbuilder", "1.0.0", null, true, false);
        ComponentApkTemplate.Resolution noActive = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("no_active_not_installed", !noActive.installed, "installed=" + noActive.installed);

        // 3.3 没有 READY（安装未完成）
        root = newRoot();
        makeVersion(root, "apkbuilder", "1.0.0", null, false, true);
        ComponentApkTemplate.Resolution notReady = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("no_ready_not_installed", !notReady.installed, "installed=" + notReady.installed);
        expectContains("no_ready_reason", notReady.reason, "COMPONENT_NOT_READY");

        // 3.4 目录名 id 与清单 id 不一致（被拒，不猜）
        root = newRoot();
        makeVersion(root, "otherapk", "1.0.0", null, true, true);
        File wrong = new File(new File(root, "apkbuilder"), "1.0.0");
        // 使用合法 READY，让夹具触发组件目录名与清单 id 不一致的分支。
        writeText(new File(wrong, "READY"), "1.0.0|arm64-v8a|3|zip");
        writeText(new File(wrong, "component.json"), manifestJson("otherapk", "1.0.0", null));
        File active = new File(new File(root, "apkbuilder"), "active");
        writeText(active, "1.0.0");
        ComponentApkTemplate.Resolution idMismatch = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("id_mismatch_not_installed", !idMismatch.installed, "installed=" + idMismatch.installed);
        expectContains("id_mismatch_reason", idMismatch.reason, "COMPONENT_ID_MISMATCH");

        // 3.5 装了但没有模板目录（assets/ 不存在）
        root = newRoot();
        makeVersion(root, "apkbuilder", "1.0.0", null, true, true);
        ComponentApkTemplate.Resolution noAssets = ComponentApkTemplate.resolve(root, "apkbuilder");
        check("no_assets_dir_not_usable", !noAssets.usable, "usable=" + noAssets.usable);

        // 3.6 describe JSON 字段齐全（宿主面板/日志同源）
        String json = noAssets.toJson();
        JSONObject parsed = new JSONObject(json);
        expect("describe_decision_field", parsed.optString("decision"), "host-chain");
        check("describe_has_channel_relation", parsed.optString("channelRelation").contains("二选一"),
                "channelRelation=" + parsed.optString("channelRelation"));
        check("describe_has_template_file", parsed.optString("templateFile").length() > 0,
                "templateFile=" + parsed.optString("templateFile"));
        check("describe_has_warnings_array", parsed.optJSONArray("warnings") != null, "warnings 缺失");
        check("describe_has_declaration", parsed.optJSONObject("templateDeclaration") != null,
                "templateDeclaration 缺失");
    }

    // ------------------------------------------------------------------ 4) 永不抛

    private static void neverThrowsChecks() {
        String[] names = {"resolve(null,null)", "resolveVersionDir(null)", "declarationOf(null)"};
        Object[] results = new Object[names.length];
        boolean threw = false;
        String error = "";
        try {
            results[0] = ComponentApkTemplate.resolve(null, null);
            results[1] = ComponentApkTemplate.resolveVersionDir(null);
            results[2] = ComponentApkTemplate.declarationOf(null);
        } catch (Throwable problem) {
            threw = true;
            error = String.valueOf(problem);
        }
        check("never_throws_on_null", !threw, "抛了：" + error);
        if (!threw) {
            check("null_root_resolution_not_installed",
                    results[0] instanceof ComponentApkTemplate.Resolution
                            && !((ComponentApkTemplate.Resolution) results[0]).installed,
                    "resolution=" + results[0]);
            expect("null_root_uses_default_id",
                    ((ComponentApkTemplate.Resolution) results[0]).id, ComponentApkTemplate.DEFAULT_APKBUILDER_ID);
        }
        // 不存在的目录 / 文件当目录
        File missingRoot = new File(workRoot, "does-not-exist");
        ComponentApkTemplate.Resolution notThere = ComponentApkTemplate.resolve(missingRoot, "apkbuilder");
        check("missing_root_not_installed", !notThere.installed, "installed=" + notThere.installed);
        check("missing_root_reason_not_empty", notThere.reason.length() > 0, "reason 为空");
        // id 为空/空白 ⇒ 用缺省 id
        expect("blank_id_uses_default",
                ComponentApkTemplate.resolve(missingRoot, "   ").id, ComponentApkTemplate.DEFAULT_APKBUILDER_ID);
    }

    // ------------------------------------------------------------------ 5) 真模板（仓库里那两个文件，只读）

    private static void realTemplateChecks() {
        File full = new File(repoRoot,
                "plugins/apkbuilder-plugin/src/main/assets/template.apk");
        File slim = new File(repoRoot,
                "apps/app/src/main/assets/template.apk");
        if (!full.isFile() || !slim.isFile()) {
            skip("real_template_checks", "仓库里没有 plugins/apkbuilder-plugin/.../template.apk 或 apps/app/.../template.apk");
            return;
        }
        int fullLibs = ComponentApkTemplate.countNativeLibEntries(full);
        int slimLibs = ComponentApkTemplate.countNativeLibEntries(slim);
        check("real_full_template_has_libs", fullLibs > 0, "libCount=" + fullLibs);
        check("real_slim_template_has_no_libs", slimLibs == 0, "libCount=" + slimLibs);
        check("real_full_template_zip_magic", ComponentApkTemplate.hasZipMagic(full), "hasZipMagic=false");
        String fullReason = ComponentApkTemplate.unusableReason(full, null);
        check("real_full_template_usable", fullReason.isEmpty(),
                "full template 被判不可用：" + fullReason);
        String slimReason = ComponentApkTemplate.unusableReason(slim, null);
        check("real_slim_template_rejected", slimReason.contains("APKBUILD_TEMPLATE_TOO_SMALL"),
                "slim 被判：" + slimReason);
        System.out.println("APKBUILD_REAL full=" + full.length() + "B libs=" + fullLibs
                + " | slim=" + slim.length() + "B libs=" + slimLibs);
    }

    // ------------------------------------------------------------------ 6) 源码钉（防漂移）

    private static void sourcePinChecks() throws Exception {
        // 6.1 minBytes 三处同口径
        check("min_bytes_constant_value", ComponentApkTemplate.DEFAULT_MIN_TEMPLATE_BYTES == 20L * 1024 * 1024,
                "DEFAULT_MIN_TEMPLATE_BYTES=" + ComponentApkTemplate.DEFAULT_MIN_TEMPLATE_BYTES);
        String helper = readRepoFile("apps/app/src/main/java/com/jdkshen/aijspro/build/ApkBuilderPluginHelper.java");
        String plugin = readRepoFile("plugins/apkbuilder-plugin/src/main/java/com/jdkshen/apkbuilder/plugin/ApkBuilderPlugin.java");
        if (helper == null || plugin == null) {
            skip("min_bytes_source_pin", "宿主侧两处源码不在（apps/app 或 plugins/apkbuilder-plugin 未检出）");
        } else {
            check("host_helper_min_bytes_same", helper.contains("TEMPLATE_MIN_BYTES = 20L * 1024 * 1024"),
                    "ApkBuilderPluginHelper 的 TEMPLATE_MIN_BYTES 变了（本类 DEFAULT_MIN_TEMPLATE_BYTES 需同步）");
            check("plugin_min_bytes_same", plugin.contains("TEMPLATE_MIN_BYTES = 20L * 1024 * 1024"),
                    "ApkBuilderPlugin 的 TEMPLATE_MIN_BYTES 变了（本类 DEFAULT_MIN_TEMPLATE_BYTES 需同步）");
        }
        // 6.2 「78 MB 不复制」这条不变量：两个新文件里不许有拷贝代码
        String templateSource = readRepoFile(
                "modules/engine/src/main/java/com/stardust/autojs/components/ComponentApkTemplate.java");
        String bridgeSource = readRepoFile(
                "modules/engine/src/main/java/com/stardust/autojs/components/ComponentApkBuildBridge.java");
        if (templateSource == null || bridgeSource == null) {
            skip("no_copy_source_pin", "两个新源文件不在（不在仓库根运行？）");
        } else {
            check("template_no_file_copy", !hasCopyCode(templateSource),
                    "ComponentApkTemplate 里出现了拷贝代码（违反「原地读、不复制」）");
            check("bridge_no_file_copy", !hasCopyCode(bridgeSource),
                    "ComponentApkBuildBridge 里出现了拷贝代码（违反「原地读、不复制」）");
            check("bridge_never_throws_shape", bridgeSource.contains("catch (Throwable error)"),
                    "桥里没有 catch(Throwable) ⇒「永不抛」不成立");
            check("bridge_opens_component_file_directly", bridgeSource.contains("new FileInputStream(template)"),
                    "桥没有直接打开组件目录里的模板文件");
            check("bridge_builder_ctor_shape", bridgeSource.contains("getConstructor(File.class, File.class, String.class)"),
                    "桥没有按 (File,File,String) 反射建 ApkBuilder");
        }
    }

    // ------------------------------------------------------------------ 7) 与 task-151 组件包的收敛（可选）

    private static void w14ArtifactChecks() throws Exception {
        File withTemplate = new File(repoRoot,
                ".artifacts/apkbuilder-component-pack-withtemplate-20261116/apkbuilder-component-1.0.1.zip");
        File defaultPack = new File(repoRoot,
                ".artifacts/apkbuilder-component-pack-20261116/apkbuilder-component-1.0.1.zip");
        if (!defaultPack.isFile()) {
            skip("w14_artifact_convergence", "没有 task-151 的组件包产物（.artifacts/apkbuilder-component-pack-20261116）");
            return;
        }
        JSONObject defaultDeclaration = declarationInside(defaultPack);
        check("w14_default_pack_has_template_section", defaultDeclaration != null, "component.json 里没有 template 段");
        if (defaultDeclaration != null) {
            expect("w14_default_present_false", String.valueOf(defaultDeclaration.optBoolean("present", true)), "false");
            expect("w14_default_asset", defaultDeclaration.optString("asset"), "assets/template.apk");
            expect("w14_default_bytes", String.valueOf(defaultDeclaration.optLong("bytes", 0L)), "77977852");
            expect("w14_default_min_bytes", String.valueOf(defaultDeclaration.optLong("minBytes", 0L)), "20971520");
            check("w14_default_sha256_is_hex64",
                    defaultDeclaration.optString("sha256").matches("[0-9a-f]{64}"),
                    "sha256=" + defaultDeclaration.optString("sha256"));
        }
        if (withTemplate.isFile()) {
            JSONObject withTemplateDeclaration = declarationInside(withTemplate);
            if (withTemplateDeclaration != null) {
                expect("w14_withtemplate_present_true",
                        String.valueOf(withTemplateDeclaration.optBoolean("present", false)), "true");
                expect("w14_withtemplate_asset", withTemplateDeclaration.optString("asset"), "assets/template.apk");
            }
        } else {
            skip("w14_withtemplate_pack", "带模板形态的组件包不在（--include-template 形态未产出）");
        }
    }

    /** 从组件 zip 里读 component.json → template 段（不解压模板本身，78 MB 不进内存）。 */
    private static JSONObject declarationInside(File zip) {
        try {
            byte[] bytes = ComponentArchive.readZipEntry(zip, "component.json", 64 * 1024);
            JSONObject root = new JSONObject(new String(bytes, Charset.forName("UTF-8")));
            return root.optJSONObject("template");
        } catch (Throwable error) {
            System.out.println("APKBUILD_NOTE 读 " + zip.getPath() + " 的 component.json 失败：" + error);
            return null;
        }
    }

    // ------------------------------------------------------------------ 夹具

    private static File newRoot() throws IOException {
        File root = new File(workRoot, "root-" + System.nanoTime());
        if (!root.mkdirs() && !root.isDirectory()) {
            throw new IOException("无法创建夹具根目录：" + root.getAbsolutePath());
        }
        return root;
    }

    /**
     * 造一个「已安装」的组件版本目录：{@code <root>/<id>/<version>/{component.json,READY}}（+ {@code active}）。
     *
     * @param extraManifestKeys 塞进 component.json 顶层的片段（可 null），例如 {@code "template":{...}}
     */
    private static File makeVersion(File root, String id, String version, String extraManifestKeys,
                                    boolean ready, boolean active) throws IOException {
        File versionDir = new File(new File(root, id), version);
        File assets = new File(versionDir, "assets");
        if (!assets.isDirectory() && !assets.mkdirs()) {
            throw new IOException("无法创建夹具目录：" + assets.getAbsolutePath());
        }
        writeText(new File(versionDir, "dex/classes.dex"), "template fixture");
        writeText(new File(versionDir, "component.json"), manifestJson(id, version, extraManifestKeys));
        if (ready) {
            writeText(new File(versionDir, "READY"), version + "|arm64-v8a|3|zip");
        }
        if (active) {
            File idDir = new File(root, id);
            writeText(new File(idDir, "active"), version);
        }
        return versionDir;
    }

    private static String manifestJson(String id, String version, String extraManifestKeys) {
        StringBuilder json = new StringBuilder(256);
        json.append("{\n  \"schema\": 1,\n  \"id\": \"").append(id).append("\",\n  \"version\": \"")
                .append(version).append("\",\n  \"entry\": {\"dex\": \"dex/classes.dex\", \"class\": \"com.example.Entry\",")
                .append(" \"method\": \"loadDefault\"},\n  \"native\": {\"load\": \"none\", \"libraries\": []}");
        if (extraManifestKeys != null && !extraManifestKeys.isEmpty()) {
            json.append(",\n  ").append(extraManifestKeys);
        }
        json.append("\n}\n");
        return json.toString();
    }

    /**
     * 写一个最小 zip 夹具：{@code .so} 条目写 4 字节 ELF 魔数，其它条目写 {@code padBytes} 字节填充。
     *
     * <p>条目一律用 **STORED**（不压缩）：夹具要能精确撑到「声明 minBytes 之上」，
     * deflate 会把 4 KB 的重复填充压到 100 B 级，那样大小判据就测不准了。
     */
    private static void writeZip(File file, String[] entries, int padBytes) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("无法创建目录：" + parent.getAbsolutePath());
        }
        byte[] pad = new byte[padBytes];
        for (int i = 0; i < pad.length; i++) {
            pad[i] = (byte) ('a' + (i % 26));
        }
        FileOutputStream output = new FileOutputStream(file);
        ZipOutputStream zip = new ZipOutputStream(output);
        try {
            for (String name : entries) {
                byte[] data = name.endsWith(".so") ? new byte[]{0x7f, 'E', 'L', 'F'} : pad;
                ZipEntry entry = new ZipEntry(name);
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(data.length);
                entry.setCompressedSize(data.length);
                entry.setCrc(crc32(data));
                zip.putNextEntry(entry);
                zip.write(data);
                zip.closeEntry();
            }
        } finally {
            try {
                zip.close();
            } catch (IOException ignored) {
                // 夹具写失败会由调用方的断言暴露
            }
        }
    }

    /** CRC-32（IEEE），STORED 条目必须提供；自己实现是为了不依赖 java.util.zip.CRC32 的额外 import 噪音。 */
    private static long crc32(byte[] data) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(data, 0, data.length);
        return crc.getValue();
    }

    private static void writeText(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("无法创建目录：" + parent.getAbsolutePath());
        }
        FileOutputStream output = new FileOutputStream(file);
        try {
            output.write(text.getBytes(Charset.forName("UTF-8")));
        } finally {
            output.close();
        }
    }

    private static String sha256Hex(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        InputStream input = new FileInputStream(file);
        try {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        } finally {
            input.close();
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest.digest()) {
            hex.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        }
        return hex.toString();
    }

    private static String readRepoFile(String relative) {
        File file = new File(repoRoot, relative);
        if (!file.isFile()) {
            return null;
        }
        try {
            byte[] bytes = new byte[(int) file.length()];
            InputStream input = new FileInputStream(file);
            try {
                int offset = 0;
                while (offset < bytes.length) {
                    int read = input.read(bytes, offset, bytes.length - offset);
                    if (read <= 0) {
                        break;
                    }
                    offset += read;
                }
            } finally {
                input.close();
            }
            return new String(bytes, Charset.forName("UTF-8"));
        } catch (Throwable error) {
            return null;
        }
    }

    /**
     * 「不复制」的机械判据：两个新文件里不许出现这些符号。
     *
     * <p><b>先剥注释再判</b>：两个类的 Javadoc 里恰好写着「本类<b>没有</b>任何 {@code FileOutputStream}/拷贝代码」
     * 这句自证的注释（第一版就是这么误报的）—— 判据要判<b>代码</b>，不是判注释里的字面量。
     */
    private static boolean hasCopyCode(String source) {
        String code = stripComments(source);
        String[] forbidden = {"FileOutputStream", "Files.copy", ".copyTo(", "copyFile(", "IOUtils.copy"};
        for (String token : forbidden) {
            if (code.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /** 去掉 {@code /* … *}{@code /} 块注释与 {@code //} 行注释（判据只看代码）。 */
    private static String stripComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int index = 0;
        int length = source.length();
        while (index < length) {
            char current = source.charAt(index);
            if (current == '/' && index + 1 < length && source.charAt(index + 1) == '*') {
                int end = source.indexOf("*/", index + 2);
                index = end < 0 ? length : end + 2;
                continue;
            }
            if (current == '/' && index + 1 < length && source.charAt(index + 1) == '/') {
                int end = source.indexOf('\n', index + 2);
                index = end < 0 ? length : end + 1;
                continue;
            }
            out.append(current);
            index++;
        }
        return out.toString();
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        file.delete();
    }

    // ------------------------------------------------------------------ 断言

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("APKBUILD_OK " + name);
        } else {
            failed++;
            System.out.println("APKBUILD_FAIL " + name + " :: " + detail);
        }
    }

    private static void expect(String name, String actual, String expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        check(name, ok, "expected=[" + expected + "] actual=[" + actual + "]");
    }

    private static void expectContains(String name, String actual, String needle) {
        boolean ok = actual != null && needle != null && actual.contains(needle);
        check(name, ok, "expected 含 [" + needle + "] actual=[" + actual + "]");
    }

    private static void skip(String name, String why) {
        skipped++;
        System.out.println("APKBUILD_SKIP " + name + " :: " + why);
    }
}
