package com.jdkshen.aijspro.flutterpoc;

import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;

import androidx.test.platform.app.InstrumentationRegistry;

import com.jdkshen.aijspro.autojs.build.ApkBuilder;
import com.jdkshen.aijspro.build.ApkTemplateInspector;
import com.jdkshen.aijspro.ui.project.PermissionCatalog;
import com.stardust.autojs.project.ProjectConfig;
import com.stardust.autojs.project.ScriptProtection;
import com.stardust.autojs.script.EncryptedScriptFileHeader;
import com.stardust.autojs.script.JavaScriptSource;
import com.stardust.autojs.script.ScriptCompiler;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Opt in with -e largeEntry <8 hex digits> -e fcTemplate <external-cache file> -e fcSha256 <digest>.
 * Optional -e protection 0|1|2|3 runs one protection level for all engines with a local module.
 * The caller owns the staged directory. Only the three signed APKs are exported for a launch check.
 */
public class LargeEntryPackagingTest {
    private static final String ENTRY = "中文大脚本_测试版.js";
    private static final String MODULE = "lib/中文.js";
    private static final byte[] LIBRARY = "module.exports = function(n){return n===9000?'中文🚀':'bad';};\n"
            .getBytes(StandardCharsets.UTF_8);
    private static final int COUNT = 9000;
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();

    @Test public void packageLargeEntries() throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        String nonce = args.getString("largeEntry", "");
        assumeTrue("opt-in large entry packaging", !nonce.isEmpty());
        assertTrue(nonce.matches("[0-9a-fA-F]{8}"));
        String digest = args.getString("fcSha256", "");
        assertTrue(digest.matches("[0-9a-fA-F]{64}"));
        Context context = instrumentation.getTargetContext();
        File cache = context.getExternalCacheDir();
        assertNotNull(cache);
        Path external = cache.getCanonicalFile().toPath();
        File input = new File(args.getString("fcTemplate", ""));
        assertTrue(input.isAbsolute());
        Path source = input.getCanonicalFile().toPath();
        assertTrue(source.startsWith(external));
        assertTrue(Files.isRegularFile(input.toPath(), LinkOption.NOFOLLOW_LINKS));
        Path output = source.getParent();
        for (String id : new String[]{"rhino", "quickjs", "node"}) {
            assertTrue(Files.notExists(output.resolve(id + ".apk"), LinkOption.NOFOLLOW_LINKS));
        }
        Path work = Files.createTempDirectory(context.getCacheDir().getCanonicalFile().toPath(), "largeqa-");
        try {
            Path template = Files.copy(source, work.resolve("template.apk"));
            ApkTemplateInspector.Info info = ApkTemplateInspector.inspect(template.toFile(), "largeqa");
            assertTrue(info.inspectError, info.available && info.inspectError.isEmpty());
            assertTrue(info.sha256, digest.equalsIgnoreCase(info.sha256));
            report("template", info.sha256);
            report("output", output.toString());
            String protection = args.getString("protection", "");
            if (protection.isEmpty()) {
                build(work, template, output, nonce, "rhino", COUNT, 1, Scenario.LARGE);
                build(work, template, output, nonce, "quickjs", COUNT, 2, Scenario.LARGE);
                build(work, template, output, nonce, "node", COUNT, 2, Scenario.LARGE);
                build(work, template, output, nonce, "rhino", 3, 1, Scenario.LARGE);
                build(work, template, output, nonce, "rhino", COUNT, 2, Scenario.LARGE);
            } else {
                assertTrue(protection.matches("[0-3]"));
                int level = Integer.parseInt(protection);
                for (String id : new String[]{"rhino", "quickjs", "node"}) {
                    build(work, template, output, nonce, id, COUNT, level, Scenario.PROTECTION);
                }
                if (level == 1) {
                    build(work, template, output, nonce, "rhino", COUNT, level, Scenario.PACK_CONFLICT);
                }
            }
        } finally {
            cleanup(work);
        }
    }

    private enum Scenario { LARGE, PROTECTION, PACK_CONFLICT }

    private void build(Path work, Path template, Path output, String nonce,
                       String id, int count, int level, Scenario scenario) throws Exception {
        boolean rhino = id.equals("rhino");
        boolean modules = scenario != Scenario.LARGE;
        boolean conflict = scenario == Scenario.PACK_CONFLICT;
        boolean compile = !modules || level >= 2;
        boolean activity = modules && level >= 2 && !id.equals("node");
        boolean strict = !modules && rhino && level == 2;
        boolean small = count != COUNT;
        int expectedLevel = small ? 2 : Math.min(level, 2);
        String name = conflict ? "conflict" : strict ? "strict" : small ? "small" : id;
        String engine = id.equals("node") ? "nodejs" : id;
        String pkg = "com.jdkshen.largeqa.t" + nonce + "." + id;
        Path dir = Files.createDirectory(work.resolve(name));
        JSONObject json = new JSONObject().put("name", "Large " + id).put("main", ENTRY)
                .put("packageName", pkg).put("engine", engine)
                .put("versionCode", 1906).put("versionName", "1.0.0")
                .put("abis", new JSONArray().put("arm64-v8a"))
                .put("encryptLevel", level).put("scriptStorage", "assets")
                .put("launchConfig", new JSONObject().put("displaySplash", false).put("hideLogs", false)
                        .put("requestPermissions", new JSONArray()))
                .put("permissionConfig", new JSONObject().put("manifestPermissions", new JSONArray())
                        .put("requestListOnStartup", new JSONArray()));
        byte[] original = sample(nonce, id, engine, count, modules, activity);
        if (!small && !activity) assertTrue(original.length > 100 * 1024);
        byte[] metadata = json.toString().getBytes(StandardCharsets.UTF_8);
        Path manifest = Files.write(dir.resolve("project.json"), metadata);
        Path entry = Files.write(dir.resolve(ENTRY), original);
        Path library = dir.resolve(MODULE);
        Path archive = dir.resolve(ScriptProtection.SCRIPT_PACK_FILE);
        byte[] sentinel = ("original-" + nonce).getBytes(StandardCharsets.UTF_8);
        if (modules) {
            Files.createDirectory(library.getParent());
            Files.write(library, LIBRARY);
        }
        if (conflict) Files.write(archive, sentinel);
        ProjectConfig config = ProjectConfig.fromJson(json.toString());
        assertNotNull(config);
        ApkBuilder.AppConfig options = ApkBuilder.AppConfig.fromProjectConfig(dir.toString(), config)
                .setEngine(engine).setCompileSource(compile).setEncryptLevel(level).setIncludeAccessibility(false)
                .setPermissionsToRemove(new ArrayList<>(PermissionCatalog.INSTANCE.getTEMPLATE_DEFAULTS()))
                .setPermissionsToAdd(Collections.emptyList()).setRequestPermissions(Collections.emptyList());
        File apk = work.resolve(name + ".apk").toFile();
        JSONObject build;
        try (InputStream in = Files.newInputStream(template)) {
            ApkBuilder builder = new ApkBuilder(in, apk, work.resolve("work-" + name).toString());
            try {
                builder.setArscPackageName(pkg).prepare().withConfig(options).build();
            } catch (ScriptCompiler.ClassLimitException limit) {
                if (!strict) throw limit;
                report(name, "rejected class limit");
                return;
            } catch (java.io.IOException problem) {
                if (!conflict || !String.valueOf(problem.getMessage()).contains(ScriptProtection.SCRIPT_PACK_FILE)) {
                    throw problem;
                }
                assertFalse(apk.exists());
                report(name, "rejected scripts.pack collision");
                return;
            }
            assertFalse("reserved scripts.pack name must fail", conflict);
            assertFalse("strict level 2 must never downgrade", strict);
            assertEquals(expectedLevel, builder.getEncryptLevel());
            build = builder.getPackagingReport().optJSONObject("scriptBuild");
            if (compile) {
                assertNotNull(build);
                assertEquals(engine, build.getString("engine"));
                assertEquals(ENTRY, build.getString("entry"));
                assertEquals(expectedLevel, build.getInt("encryptLevel"));
                assertEquals(expectedLevel < 2 ? "ENCRYPTED_TEXT" : rhino ? "RHINO_CLASS" :
                        id.equals("quickjs") ? "QUICKJS_BYTECODE" : "SOURCE_FREE_TEXT", build.getString("payloadKind"));
                if (!modules && rhino && !small) assertEquals("rhino-class-limit", build.getString("fallbackReason"));
                else assertFalse(build.has("fallbackReason"));
            }
            builder.sign();
        } finally {
            assertArrayEquals(original, Files.readAllBytes(entry));
            assertArrayEquals(metadata, Files.readAllBytes(manifest));
            if (modules) assertArrayEquals(LIBRARY, Files.readAllBytes(library));
            if (conflict) assertArrayEquals(sentinel, Files.readAllBytes(archive));
            else assertTrue(Files.notExists(archive, LinkOption.NOFOLLOW_LINKS));
        }
        PackageInfo result = instrumentation.getTargetContext().getPackageManager()
                .getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNATURES);
        assertNotNull(result);
        assertEquals(pkg, result.packageName);
        assertNotNull(result.signatures);
        assertTrue(result.signatures.length > 0);
        try (ZipFile zip = new ZipFile(apk)) {
            JSONObject packed = new JSONObject(new String(read(zip, "project.json"), StandardCharsets.UTF_8));
            assertEquals(ENTRY, packed.getString("main"));
            assertEquals(expectedLevel, packed.getInt("encryptLevel"));
            byte[] body = read(zip, ENTRY);
            EncryptedScriptFileHeader header = EncryptedScriptFileHeader.INSTANCE;
            if (expectedLevel == 0) {
                assertArrayEquals(original, body);
                assertArrayEquals(LIBRARY, read(zip, MODULE));
                assertNull(zip.getEntry("assets/project/" + ScriptProtection.SCRIPT_PACK_FILE));
            } else {
                assertTrue(header.isValidFile(body));
                short flags = header.readFlags(body);
                assertEquals(expectedLevel == 2 && rhino ? EncryptedScriptFileHeader.PAYLOAD_TYPE_RHINO_CLASS :
                                expectedLevel == 2 && id.equals("quickjs") ? EncryptedScriptFileHeader.PAYLOAD_TYPE_QUICKJS_BYTECODE :
                                        EncryptedScriptFileHeader.PAYLOAD_TYPE_TEXT,
                        header.payloadTypeOf(flags));
                assertEquals(activity, (flags & JavaScriptSource.EXECUTION_MODE_ACTIVITY_HOST) != 0);
                if (activity) assertTrue((flags & EncryptedScriptFileHeader.FLAG_EXECUTION_MODE_UI) != 0);
                if (modules) {
                    assertNull(zip.getEntry("assets/project/" + MODULE));
                    byte[] pack = read(zip, ScriptProtection.SCRIPT_PACK_FILE);
                    assertTrue(header.isValidFile(pack));
                    assertEquals(EncryptedScriptFileHeader.PAYLOAD_TYPE_SCRIPT_PACK,
                            header.payloadTypeOf(header.readFlags(pack)));
                }
            }
        }
        report(name + "_build", build != null ? build.toString() : "compileSource=false level=" + expectedLevel);
        if (modules) report(name + "_module", expectedLevel == 0 ? MODULE : ScriptProtection.SCRIPT_PACK_FILE);
        if (small) return;
        Path target = output.resolve(id + ".apk");
        Files.copy(apk.toPath(), target);
        assertEquals(apk.length(), Files.size(target));
        report(id, pkg + " " + apk.length() + " " + target);
    }

    private static byte[] sample(String nonce, String id, String engine, int count,
                                 boolean modules, boolean activity) {
        String check = id.equals("node") ? "typeof process!=='undefined' && !!process.versions.node"
                : id.equals("quickjs") ? "String(engines.myEngine().engineName).toLowerCase().indexOf('quickjs')>=0"
                : "engines.myEngine() instanceof Packages.com.stardust.autojs.engine.RhinoJavaScriptEngine";
        StringBuilder js = new StringBuilder("\"").append(activity ? "ui" : engine).append("\";\nif(!(")
                .append(check).append("))throw Error('unexpected engine');\nfunction countSteps(){var n=0;\n");
        if (activity) js.append("for(var i=0;i<").append(count).append(";i++) n++;\n");
        else for (int i = 0; i < count; i++) js.append("n++; // 中文 🚀\n");
        js.append("return n;}\nvar n=countSteps();\nif(n!==").append(count)
                .append(")throw Error('count mismatch: '+n);\n");
        if (activity) {
            js.append("ui.layout('<vertical><text id=\"qaTitle\" text=\"LargeQA\"/></vertical>');\n")
                    .append("if(String(ui.qaTitle.getText())!=='LargeQA')throw Error('layout mismatch');\n");
        }
        if (modules) {
            if (id.equals("node")) {
                js.append("if(this!==module.exports || arguments.length!==5 || arguments[2]!==require) ")
                        .append("throw Error('CommonJS context mismatch');\n");
            }
            js.append("var marker=require('./").append(MODULE).append("')(n);\n")
                    .append("if(marker!=='中文🚀')throw Error('module mismatch');\n");
        }
        js.append("console.log('BIG1906_").append(nonce).append('_').append(id)
                .append(modules ? "_OK_'+n+'_'+marker);\n" : "_OK_'+n+'_中文🚀');\n");
        return js.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] read(ZipFile zip, String name) throws Exception {
        ZipEntry entry = zip.getEntry("assets/project/" + name);
        assertNotNull(name, entry);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream stream = zip.getInputStream(entry)) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = stream.read(buffer)) != -1) bytes.write(buffer, 0, n);
        }
        return bytes.toByteArray();
    }

    private void report(String key, String value) {
        Bundle data = new Bundle();
        data.putString("large_" + key, value);
        instrumentation.sendStatus(0, data);
    }

    private static void cleanup(Path root) throws Exception {
        assertEquals(root, root.toFile().getCanonicalFile().toPath());
        ArrayList<Path> entries = new ArrayList<>();
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            paths.forEach(path -> {
                assertTrue(path.startsWith(root));
                assertFalse(Files.isSymbolicLink(path));
                entries.add(path);
            });
        }
        Collections.reverse(entries);
        for (Path entry : entries) Files.delete(entry);
        assertFalse(Files.exists(root, LinkOption.NOFOLLOW_LINKS));
    }
}
