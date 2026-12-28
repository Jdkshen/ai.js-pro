package com.stardust.autojs.runtime.api;

import com.stardust.autojs.execution.ExecutionConfig;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.*;

public class FloatingControllerConfigTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private static File script(File parent, String name) throws IOException {
        return Files.createFile(new File(parent, name).toPath()).toFile().getCanonicalFile();
    }

    private static ExecutionConfig mapping(File original, File staged) {
        ExecutionConfig config = new ExecutionConfig();
        config.setOriginalProjectDir(original.getPath());
        config.setStagedProjectDir(staged.getPath());
        return config;
    }

    private static void rejects(Runnable action) {
        try {
            action.run();
            fail("Expected invalid controller options or path to be rejected");
        } catch (IllegalArgumentException expected) {
            assertFalse(expected.getMessage().isEmpty());
        }
    }

    @Test public void chineseSingleFileDoesNotRequireProjectMetadata() throws Exception {
        File root = temp.newFolder("独立脚本").getCanonicalFile();
        File target = script(root, "启动 小窗.js");
        assertEquals(target, FloatingControllerConfig.target(root, "./启动 小窗.js", null));
        assertEquals(target, FloatingControllerConfig.target(null, target.getPath(), new ExecutionConfig()));
        File module = script(root, "工具.MJS");
        assertEquals(module, FloatingControllerConfig.target(root, "工具.MJS", null));
    }

    @Test public void rejectsMissingDirectoryAndUnsupportedTargets() throws Exception {
        File root = temp.newFolder("scripts");
        script(root, "main.js.txt");
        temp.newFolder("scripts", "directory.js");
        rejects(() -> FloatingControllerConfig.target(root, null, null));
        rejects(() -> FloatingControllerConfig.target(root, "  ", null));
        rejects(() -> FloatingControllerConfig.target(root, "missing.js", null));
        rejects(() -> FloatingControllerConfig.target(root, "directory.js", null));
        rejects(() -> FloatingControllerConfig.target(root, "main.js.txt", null));
        rejects(() -> FloatingControllerConfig.target(null, "main.js", null));
        rejects(() -> FloatingControllerConfig.target(new File("."), "main.js", null));
    }

    @Test public void resolvesRelativeAndNodeAbsolutePathsAgainstOriginalTree() throws Exception {
        File project = temp.newFolder("原目录", "项目").getCanonicalFile();
        File staged = temp.newFolder("private", "abc").getCanonicalFile();
        File cwd = temp.newFolder("private", "abc", "ui").getCanonicalFile();
        ExecutionConfig caller = mapping(project, staged);
        File target = script(project, "运行.js");
        script(staged, "运行.js");
        assertEquals(target, FloatingControllerConfig.target(cwd, "../运行.js", caller));
        assertEquals(target, FloatingControllerConfig.target(null, new File(cwd, "../运行.js").getPath(), caller));

        // Resolve .. before crossing the project boundary into a different staging slot.
        File sibling = script(project.getParentFile(), "旁边.js");
        script(staged.getParentFile(), "旁边.js");
        assertEquals(sibling, FloatingControllerConfig.target(cwd, "../../旁边.js", caller));
        assertEquals(sibling, FloatingControllerConfig.target(null, new File(staged, "../旁边.js").getPath(), caller));
        File other = script(temp.newFolder("private", "abc2"), "独立.js");
        assertEquals(other, FloatingControllerConfig.target(null, other.getPath(), caller));
    }

    @Test public void resolvesOptionsWithoutMutatingCallerAndRemapsToNewStagingRoot() throws Exception {
        File project = temp.newFolder("项目").getCanonicalFile();
        File staged = temp.newFolder("old").getCanonicalFile();
        File next = temp.newFolder("next").getCanonicalFile();
        File outside = temp.newFolder("项目2").getCanonicalFile();
        String[] paths = {"./lib", outside.getPath()};
        ExecutionConfig options = new ExecutionConfig();
        options.setPath(paths);
        options.setWorkingDirectory("./scripts");
        FloatingControllerConfig.resolveOptions(options, staged, mapping(project, staged));
        assertEquals("./lib", paths[0]);
        assertEquals(new File(project, "scripts").getPath(), options.getWorkingDirectory());
        assertArrayEquals(new String[]{new File(project, "lib").getPath(), outside.getPath()}, options.getPath());

        ExecutionConfig launch = mapping(project, next);
        FloatingControllerConfig.apply(launch, FloatingControllerConfig.encode(options));
        assertEquals(new File(next, "scripts").getPath(), launch.getWorkingDirectory());
        assertArrayEquals(new String[]{new File(next, "lib").getPath(), outside.getPath()}, launch.getPath());
    }

    @Test public void defaultsToFirstLookupPathOrTargetWorkingDirectory() throws Exception {
        File caller = temp.newFolder("caller").getCanonicalFile();
        File target = temp.newFolder("target").getCanonicalFile();
        ExecutionConfig options = new ExecutionConfig();
        FloatingControllerConfig.resolveOptions(options, caller, null);
        assertEquals("", options.getWorkingDirectory());
        ExecutionConfig launch = new ExecutionConfig();
        launch.setWorkingDirectory(target.getPath());
        FloatingControllerConfig.apply(launch, FloatingControllerConfig.encode(options));
        assertEquals(target.getPath(), launch.getWorkingDirectory());
        assertArrayEquals(new String[]{target.getPath()}, launch.getPath());

        options.setPath(new String[]{"../target", "lib"});
        FloatingControllerConfig.resolveOptions(options, caller, null);
        assertEquals(target.getPath(), options.getWorkingDirectory());
        assertArrayEquals(new String[]{target.getPath(), new File(caller, "lib").getPath()}, options.getPath());
    }

    @Test public void roundTripsRunOptionsAndNestedJsonArguments() throws Exception {
        ExecutionConfig options = new ExecutionConfig();
        options.setDelay(321L);
        options.setInterval(4000000000L);
        options.setLoopTimes(7);
        FloatingControllerConfig.readArguments(options,
                "{\"标题\":\"你好\",\"off\":false,\"zero\":0,\"empty\":null,\"data\":{\"items\":[1,true,null]}}");
        assertTrue(options.getArguments().containsKey("empty"));
        assertNull(options.getArgument("empty"));
        String encoded = FloatingControllerConfig.encode(options);
        options.setArgument("标题", "changed");
        ExecutionConfig launch = new ExecutionConfig();
        FloatingControllerConfig.apply(launch, encoded);
        assertEquals(321L, launch.getDelay());
        assertEquals(4000000000L, launch.getInterval());
        assertEquals(7, launch.getLoopTimes());
        assertEquals("你好", launch.getArgument("标题"));
        assertEquals(false, launch.getArgument("off"));
        assertEquals(0, launch.getArgument("zero"));
        assertTrue(launch.getArguments().containsKey("empty"));
        assertNull(launch.getArgument("empty"));
        JSONArray items = ((JSONObject) launch.getArgument("data")).getJSONArray("items");
        assertEquals(1, items.getInt(0));
        assertTrue(items.getBoolean(1));
        assertTrue(items.isNull(2));
    }

    @Test public void rejectsInvalidArgumentsAndOversizedPayload() {
        ExecutionConfig config = new ExecutionConfig();
        rejects(() -> FloatingControllerConfig.readArguments(config, "[]"));
        rejects(() -> FloatingControllerConfig.readArguments(config, "{"));
        char[] payload = new char[65537];
        Arrays.fill(payload, 'x');
        config.setArgument("large", new String(payload));
        rejects(() -> FloatingControllerConfig.encode(config));
    }
}
