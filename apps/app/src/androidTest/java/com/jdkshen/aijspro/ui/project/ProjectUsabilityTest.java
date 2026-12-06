package com.jdkshen.aijspro.ui.project;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;

import androidx.test.platform.app.InstrumentationRegistry;

import com.jdkshen.aijspro.model.script.ScriptFile;
import com.jdkshen.aijspro.ui.common.ScriptOperations;
import com.jdkshen.aijspro.ui.terminal.EmbeddedTerminalActivity;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeNoException;

public class ProjectUsabilityTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private Activity activity;
    private File root;

    @Before public void setUp() throws IOException {
        File parent = new File(instrumentation.getTargetContext().getFilesDir(), "flutter-single-file");
        Files.createDirectories(parent.toPath());
        root = Files.createTempDirectory(parent.toPath(), "project-ui-qa-").toFile();
    }

    @After public void tearDown() throws IOException {
        if (activity != null) instrumentation.runOnMainSync(activity::finish);
        if (root != null) {
            try (Stream<Path> paths = Files.walk(root.toPath())) {
                Path[] entries = paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new);
                for (Path entry : entries) Files.deleteIfExists(entry);
            }
        }
    }

    @Test public void packagingRejectsAFileAsProjectDirectoryWithoutWriting() throws Exception {
        File file = new File(root, "file.js");
        byte[] source = "// preserve me\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file.toPath(), source);
        expectIoError("projectLoad", pathArgs(file), "项目目录不存在");
        assertArrayEquals(source, Files.readAllBytes(file.toPath()));
    }

    @Test public void switchingProjectsLoadsOnlyTheSelectedLaunchConfiguration() throws Exception {
        File first = createProject("first", "first splash");
        File second = createProject("second", null);
        JSONObject firstConfig = callPackaging("projectLoad", pathArgs(first)).getJSONObject("config");
        JSONObject secondConfig = callPackaging("projectLoad", pathArgs(second)).getJSONObject("config");

        assertEquals("first splash", firstConfig.getJSONObject("launchConfig").getString("splashText"));
        assertEquals("second", secondConfig.getString("name"));
        assertEquals("AI.js Pro", secondConfig.getJSONObject("launchConfig").getString("splashText"));
    }

    @Test public void missingFolderIsReportedRatherThanOpenedAsEmpty() throws Exception {
        File missing = new File(root, "missing");
        expectIoError("projectLoad", pathArgs(missing), "项目目录不存在");
        assertFalse(missing.exists());
    }

    @Test public void existingFolderWithoutProjectConfigCannotBeOpenedForPackaging() throws Exception {
        File folder = new File(root, "plain");
        assertTrue(folder.mkdir());
        expectIoError("prepareSingleFile", pathArgs(folder), "缺少 project.json");
        assertFalse(new File(folder, "project.json").exists());
    }

    @Test public void staleProjectSaveCannotOverwriteTheLatestRevision() throws Exception {
        File project = createProject("original", null);
        String revision = callPackaging("projectLoad", pathArgs(project)).getString("revision");
        JSONObject originalRequest = pathArgs(project).put("revision", revision);
        JSONObject saved = callPackaging("projectSave",
                new JSONObject(originalRequest.toString())
                        .put("value", new JSONObject().put("name", "saved")));
        assertEquals("saved", saved.getJSONObject("config").getString("name"));

        expectIoError("projectSave", originalRequest
                .put("value", new JSONObject().put("name", "stale")), "请刷新后再试");
        JSONObject reloaded = callPackaging("projectLoad", pathArgs(project));
        assertEquals("saved", reloaded.getJSONObject("config").getString("name"));
        assertEquals(saved.getString("revision"), reloaded.getString("revision"));
    }

    @Test public void deletionRemovesFileAndNestedFolderFromDisk() throws Exception {
        Activity host = launch();
        File file = new File(root, "file.js");
        File folder = new File(root, "folder");
        File child = new File(folder, "nested.js");
        assertTrue(folder.mkdir());
        assertTrue(file.createNewFile());
        assertTrue(child.createNewFile());
        ScriptOperations operations = new ScriptOperations(host, null, new ScriptFile(root.getPath()));

        instrumentation.runOnMainSync(() -> operations.deleteWithoutConfirm(new ScriptFile(file.getPath())));
        awaitRemoval(file);
        instrumentation.runOnMainSync(() -> operations.deleteWithoutConfirm(new ScriptFile(folder.getPath())));
        awaitRemoval(folder);
        assertFalse(child.exists());
    }

    private File createProject(String name, String splash) throws Exception {
        File project = new File(root, name);
        assertTrue(project.mkdir());
        JSONObject config = new JSONObject().put("name", name).put("packageName", "com.example.qa")
                .put("versionName", "1.0").put("versionCode", 1).put("main", "main.js");
        if (splash != null) config.put("launchConfig", new JSONObject().put("splashText", splash));
        Files.write(new File(project, "project.json").toPath(),
                config.toString().getBytes(StandardCharsets.UTF_8));
        return project;
    }

    private static JSONObject pathArgs(File path) throws Exception {
        return new JSONObject().put("path", path.getAbsolutePath());
    }

    private void expectIoError(String method, JSONObject args, String message) throws Exception {
        try {
            callPackaging(method, args);
            fail("Expected packaging to reject " + args.getString("path"));
        } catch (IOException error) {
            assertTrue(error.getMessage(), error.getMessage().contains(message));
        }
    }

    private JSONObject callPackaging(String method, JSONObject args) throws Exception {
        Class<?> bridge;
        try {
            bridge = Class.forName("com.jdkshen.aijspro.flutterpoc.PocPackaging");
        } catch (ClassNotFoundException error) {
            assumeNoException("Requires a Flutter application variant", error);
            throw new AssertionError(error);
        }
        Method execute = bridge.getDeclaredMethod("execute", Activity.class, String.class, JSONObject.class);
        execute.setAccessible(true);
        try {
            return (JSONObject) execute.invoke(null, launch(), method, args);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception) throw (Exception) error.getCause();
            throw new AssertionError(error.getCause());
        }
    }

    private Activity launch() {
        if (activity == null) {
            activity = instrumentation.startActivitySync(new Intent(instrumentation.getTargetContext(),
                    EmbeddedTerminalActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        return activity;
    }

    private static void awaitRemoval(File file) {
        long deadline = SystemClock.uptimeMillis() + 5000;
        while (file.exists() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50);
        assertFalse("File still exists: " + file, file.exists());
    }
}
