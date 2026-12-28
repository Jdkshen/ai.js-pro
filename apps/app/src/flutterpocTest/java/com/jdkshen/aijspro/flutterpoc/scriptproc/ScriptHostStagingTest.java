package com.jdkshen.aijspro.flutterpoc.scriptproc;

import android.content.Context;
import android.content.ContextWrapper;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ScriptHostStagingTest {
    @Rule public final TemporaryFolder workspace = new TemporaryFolder();

    private File file(String path, String contents) throws IOException {
        File file = new File(workspace.getRoot(), path).getCanonicalFile();
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), contents.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private boolean stage(File script, File project) throws IOException {
        return ScriptHostStaging.isProjectExecution(script, project, workspace.getRoot()::getPath);
    }

    @Test public void onlyDeclaredEntryGetsAPrivateCopyAndProjectCwd() throws IOException {
        File privateDir = workspace.newFolder("files").getCanonicalFile();
        Context context = new ContextWrapper(null) {
            @Override public File getFilesDir() { return privateDir; }
        };
        File root = file("project/project.json", "{\"main\":\"src/start.js\"}").getParentFile();
        File loose = file("project/src/test.js", "");
        File start = file("project/src/start.js", "");
        ScriptHostStaging.Staged direct = ScriptHostStaging.stageIfNeeded(context, loose, root);
        assertFalse(direct.copied);
        assertEquals(loose, direct.scriptFile);
        assertEquals(loose.getParentFile(), direct.workingDirectory);
        assertFalse(new File(privateDir, ScriptHostStaging.STAGING_DIR_NAME).exists());

        ScriptHostStaging.Staged entry = ScriptHostStaging.stageIfNeeded(context, start, root);
        assertTrue(entry.copied);
        assertEquals(new File(entry.workingDirectory, "src/start.js"), entry.scriptFile);
        assertTrue(new File(entry.workingDirectory, "project.json").isFile());
        ScriptHostStaging.Staged again = ScriptHostStaging.stageIfNeeded(
                context, entry.scriptFile, entry.workingDirectory);
        assertFalse(again.copied);
        assertEquals(entry.scriptFile, again.scriptFile);
        assertEquals(entry.workingDirectory, again.workingDirectory);
    }

    @Test public void looseMainDoesNotStageTheEntireWorkspace() throws IOException {
        File main = file("main.js", "");
        File other = file("other.js", "");
        file("lib/index.js", "");
        file("helper.dex", "");
        file("neighbor/lib/arm64-v8a/libfixture.so", "");
        assertFalse(stage(main, main.getParentFile()));
        assertFalse(stage(other, other.getParentFile()));

        // An explicit declaration wins even if the workspace itself is a project.
        file("project.json", "{}");
        assertTrue(stage(main, main.getParentFile()));
        assertFalse(stage(other, other.getParentFile()));
    }

    @Test public void siblingProjectsDoNotMakeMainNative() throws IOException {
        File main = file("flat/main.js", "");
        file("flat/neighbor/libs/foo.dex", "");
        file("flat/neighbor/lib/arm64-v8a/libfixture.so", "");
        file("flat/lib/project.json", "{}");
        file("flat/lib/main.js", "");
        file("flat/lib/foo.so", "");
        assertFalse(stage(main, main.getParentFile()));
    }

    @Test public void stageOnlyTheDeclaredEntryEvenWithNativeLibraries() throws IOException {
        File manifest = file("project/project.json", "{\"main\":\"./src/start.js\"}");
        File root = manifest.getParentFile();
        File start = file("project/src/start.js", "");
        file("project/lib/arm64-v8a/libfixture.so", "");
        assertTrue(stage(start, root));
        assertFalse(stage(file("project/src/test.js", ""), root));
        assertFalse(stage(file("project/main.js", ""), root));
        assertFalse(stage(file("project/test.js", ""), root));
    }

    @Test public void invalidOrMissingEntryDoesNotBlockDirectRuns() throws IOException {
        File main = file("project/main.js", "");
        file("project/project.json", "{");
        assertFalse(stage(main, main.getParentFile()));
        file("project/project.json", "{\"main\":\"missing.js\"}");
        assertFalse(stage(main, main.getParentFile()));
    }

    @Test public void nodeDevEntryFollowsTheProjectResolver() throws IOException {
        File dev = file("node/main.node.js", "");
        File root = dev.getParentFile();
        file("node/package.json", "{}");
        file("node/project.json", "{\"main\":\"dist/main.node.js\","
                + "\"scripts\":{\"build-apk-pre-prepare\":\"sh build.sh\"}}");
        assertTrue(stage(dev, root));
        File bundle = file("node/dist/main.node.js", "");
        assertFalse(stage(dev, root));
        assertTrue(stage(bundle, root));
    }

    @Test public void conventionalNativeProjectsStillStageTheirMain() throws IOException {
        String[] libraries = {"lib/index.js", "libs/fixture.dex", "jniLibs/arm64-v8a/libfixture.so",
                "dex/foo.dex", "arm64-v8a/libfoo.so", "foo.DEX", "libfoo.SO"};
        for (int i = 0; i < libraries.length; i++) {
            String dir = "legacy" + i + "/";
            File main = file(dir + "main.js", "");
            file(dir + libraries[i], "");
            assertTrue(libraries[i], stage(main, main.getParentFile()));
            assertFalse(libraries[i], stage(file(dir + "other.js", ""), main.getParentFile()));
        }
    }
}
