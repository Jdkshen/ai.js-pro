package com.jdkshen.aijspro.flutterpoc;

import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;

import androidx.test.platform.app.InstrumentationRegistry;

import com.jdkshen.aijspro.autojs.build.ApkBuilder;
import com.jdkshen.aijspro.build.ApkBuilderPluginHelper;
import com.jdkshen.aijspro.build.ApkTemplateInspector;
import com.jdkshen.aijspro.ui.project.PermissionCatalog;
import com.stardust.autojs.project.ProjectConfig;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.zip.ZipFile;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Opt in with -e fcqa1880 all|rhino|quickjs|node. Retains only the signed test APKs in a
 * unique external-cache directory for the operator. Never installs them or grants permissions.
 * -e fcCompile true exercises the compiler. -e fcTemplate <absolute API host external-cache file>
 * requires -e fcSha256 <digest> and never changes component selection in the installed app.
 */
public class FloatingControllerPackagingTest {
    private static final String OVERLAY = "android.permission.SYSTEM_ALERT_WINDOW";
    private static final String TAG = "FCQA1880";
    private static final String[] ENGINES = {"rhino", "quickjs", "node"};
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private final Bundle args = InstrumentationRegistry.getArguments();

    @Test public void packageControllerSamples() throws Exception {
        String selected = args.getString("fcqa1880", "");
        assumeTrue("opt-in device fixtures", !selected.isEmpty());
        assertTrue("invalid fcqa1880", "all".equals(selected) || Arrays.asList(ENGINES).contains(selected));
        File cache = context.getExternalCacheDir();
        assertNotNull("external cache unavailable", cache);
        Path external = cache.getCanonicalFile().toPath();
        Path work = Files.createTempDirectory(context.getCacheDir().getCanonicalFile().toPath(), "fcqa1880-");
        report("work", work.toString());
        try {
            File template = prepareTemplate(work, external);
            PackageInfo manifest = context.getPackageManager().getPackageArchiveInfo(
                    template.getPath(), PackageManager.GET_PERMISSIONS);
            assertNotNull("invalid runtime APK", manifest);
            Path output = Files.createTempDirectory(external, "fcqa1880-");
            report("output", output.toString());
            try {
                for (String engine : ENGINES) {
                    if (selected.equals("all") || selected.equals(engine)) {
                        build(engine, work, template, manifest, output);
                    }
                }
            } finally {
                if (output.toFile().equals(output.toFile().getCanonicalFile())
                        && output.toFile().list() != null && output.toFile().list().length == 0) Files.delete(output);
            }
        } finally {
            cleanup(work);
        }
    }

    private File prepareTemplate(Path work, Path external) throws Exception {
        Path snapshot = work.resolve("template.apk");
        String override = args.getString("fcTemplate", "");
        String expected = args.getString("fcSha256", "");
        if (override.isEmpty()) {
            // Same component as the project UI, explicitly skipping legacy full APK overrides.
            try (ApkBuilderPluginHelper.TemplateSelection selection =
                         ApkBuilderPluginHelper.openTemplateSelection(context, true)) {
                report("component", selection.componentVersion + " " + selection.info.path);
                Files.copy(selection.input, snapshot);
                if (expected.isEmpty()) expected = selection.info.sha256;
            }
        } else {
            Path source = new File(override).getCanonicalFile().toPath();
            assertTrue("only use a staged file under the host external cache", source.startsWith(external));
            assertTrue(Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS));
            assertTrue("pin fcTemplate with fcSha256", expected.matches("(?i)[0-9a-f]{64}"));
            Files.copy(source, snapshot);
        }
        ApkTemplateInspector.Info info = ApkTemplateInspector.inspect(snapshot.toFile(), "fcqa1880");
        assertTrue(info.inspectError, info.available && info.inspectError.isEmpty());
        assertTrue("unexpected template digest " + info.sha256, expected.equalsIgnoreCase(info.sha256));
        report("template", info.sha256);
        return snapshot.toFile();
    }

    private void build(String id, Path work, File template, PackageInfo manifest, Path output) throws Exception {
        String engine = "node".equals(id) ? "nodejs" : id;
        String pkg = "com.jdkshen.fcqa1880." + id;
        boolean compile = Boolean.parseBoolean(args.getString("fcCompile", "false"));
        Path project = Files.createDirectory(work.resolve(id));
        JSONObject projectJson = new JSONObject()
                .put("name", "FC1880 " + id).put("main", "main.js").put("packageName", pkg)
                .put("versionCode", 1880).put("versionName", "1.0.0").put("engine", engine)
                .put("abis", new JSONArray().put("arm64-v8a"))
                .put("encryptLevel", 0).put("scriptStorage", "assets")
                .put("launchConfig", new JSONObject().put("displaySplash", false).put("hideLogs", false)
                        .put("requestPermissions", new JSONArray()))
                .put("permissionConfig", new JSONObject().put("manifestPermissions", new JSONArray().put(OVERLAY))
                        .put("requestListOnStartup", new JSONArray()));
        Files.write(project.resolve("project.json"), projectJson.toString().getBytes(StandardCharsets.UTF_8));
        Files.write(project.resolve("main.js"), sample(engine).getBytes(StandardCharsets.UTF_8));
        ProjectConfig config = ProjectConfig.fromJson(projectJson.toString());
        assertNotNull(config);
        // As in the packaging UI, retain internal service declarations outside the editable list.
        ArrayList<String> remove = new ArrayList<>(PermissionCatalog.INSTANCE.getTEMPLATE_DEFAULTS());
        remove.remove(OVERLAY);
        boolean alreadyDeclared = manifest.requestedPermissions != null
                && Arrays.asList(manifest.requestedPermissions).contains(OVERLAY);
        ApkBuilder.AppConfig options = ApkBuilder.AppConfig.fromProjectConfig(project.toString(), config)
                .setEngine(engine).setCompileSource(compile).setIncludeAccessibility(false)
                .setPermissionsToAdd(alreadyDeclared ? Collections.emptyList() : Collections.singletonList(OVERLAY))
                .setPermissionsToRemove(remove).setRequestPermissions(Collections.emptyList());
        File apk = work.resolve(id + ".apk").toFile();
        try (InputStream input = Files.newInputStream(template.toPath())) {
            new ApkBuilder(input, apk, work.resolve("workspace-" + id).toString())
                    .setArscPackageName(pkg).prepare().withConfig(options).build().sign();
        }
        PackageInfo result = context.getPackageManager().getPackageArchiveInfo(apk.getPath(),
                PackageManager.GET_PERMISSIONS | PackageManager.GET_SIGNATURES);
        assertNotNull(result);
        assertEquals(pkg, result.packageName);
        assertNotNull(result.signatures);
        assertTrue(result.signatures.length > 0);
        assertNotNull(result.requestedPermissions);
        assertTrue(Arrays.asList(result.requestedPermissions).contains(OVERLAY));
        try (ZipFile zip = new ZipFile(apk)) {
            assertNotNull(zip.getEntry("assets/project/main.js"));
            assertNotNull(zip.getEntry("assets/project/project.json"));
        }
        Path target = output.resolve(id + ".apk");
        try {
            Files.copy(apk.toPath(), target);
            assertEquals(apk.length(), Files.size(target));
        } catch (Exception error) {
            Files.deleteIfExists(target);
            throw error;
        }
        report(id, pkg + " " + apk.length() + " " + target);
    }

    // The packaged entry's display name may be "main". Resolve the actual filename in its cwd.
    private static String sample(String engine) {
        return "\"" + engine + "\";\n"
                + "(function(){\n"
                + "  var me=engines.myEngine(), args=me.execArgv||{}, tag='FCQA1880 " + engine + " ';\n"
                + "  var expected='" + engine + "';\n"
                + "  var matched=expected==='rhino' ? me instanceof Packages.com.stardust.autojs.engine.RhinoJavaScriptEngine\n"
                + "      : expected==='quickjs' ? String(me.engineName).toLowerCase().indexOf('quickjs')>=0\n"
                + "      : typeof process!=='undefined' && !!process.versions.node;\n"
                + "  if(!matched) throw Error(tag+'engine mismatch');\n"
                + "  if(args.fcWorker===true || String(args.fcWorker)==='true'){\n"
                + "    if(String(args.label)!=='单文件') throw Error('controller arguments missing');\n"
                + "    console.log(tag+'WORKER_START '+me.id);\n"
                + "    var n=0, timer=setInterval(function(){\n"
                + "      console.log(tag+'TICK '+(++n));\n"
                + "      if(n>=60){clearInterval(timer); console.log(tag+'TIME_LIMIT');}\n"
                + "    },1000);\n"
                + "    return;\n"
                + "  }\n"
                + "  var api=expected==='quickjs' ? engines : $engines;\n"
                + "  api.startFloatingController('./main.js',{arguments:{fcWorker:true,label:'单文件'}});\n"
                + "  console.log(tag+'CONTROLLER_OPEN');\n"
                + "})();\n";
    }

    private void report(String key, String value) {
        Log.i(TAG, key + "=" + value);
        Bundle data = new Bundle();
        data.putString("fcqa_" + key, value);
        instrumentation.sendStatus(0, data);
    }

    private static void cleanup(Path work) throws Exception {
        assertEquals(work.toFile(), work.toFile().getCanonicalFile());
        ArrayList<Path> entries = new ArrayList<>();
        try (java.util.stream.Stream<Path> paths = Files.walk(work)) {
            paths.forEach(path -> {
                assertTrue(path.startsWith(work));
                assertFalse(Files.isSymbolicLink(path));
                entries.add(path);
            });
        }
        for (int i = entries.size() - 1; i >= 0; i--) Files.delete(entries.get(i));
        assertFalse(Files.exists(work, LinkOption.NOFOLLOW_LINKS));
    }
}
