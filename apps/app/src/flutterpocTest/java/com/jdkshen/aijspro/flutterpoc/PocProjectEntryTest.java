package com.jdkshen.aijspro.flutterpoc;

import com.stardust.autojs.execution.ExecutionConfig;
import com.stardust.autojs.script.JavaScriptFileSource;
import com.stardust.autojs.script.JavaScriptSource;
import com.stardust.autojs.script.SequenceScriptSource;
import com.stardust.autojs.script.StringScriptSource;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PocProjectEntryTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private File file(String path) throws IOException {
        File file = new File(temp.getRoot(), path);
        assertTrue(file.getParentFile().isDirectory() || file.getParentFile().mkdirs());
        Files.write(file.toPath(), "// fixture".getBytes(StandardCharsets.UTF_8));
        return file.getCanonicalFile();
    }

    private JSONObject frontend() throws Exception {
        return new JSONObject().put("main", "dist/main.node.js")
                .put("scripts", new JSONObject().put("build-apk-pre-prepare", "sh build.sh"));
    }

    private void writeProject(File root, JSONObject config) throws IOException {
        Files.write(new File(root, "project.json").toPath(),
                config.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void missing(JSONObject config) throws Exception {
        try { PocProjectEntry.resolve(temp.getRoot(), config); fail("Must reject a missing entry"); }
        catch (IOException expected) { assertTrue(expected.getMessage().contains("入口文件不存在")); }
    }

    @Test public void runsDeclaredBundleWhenPresent() throws Exception {
        File bundle = file("dist/main.node.js");
        file("main.node.js"); file("package.json");
        assertEquals(bundle, PocProjectEntry.resolve(temp.getRoot(), frontend()));
    }

    @Test public void runsFrontendSourceBeforeApkBuildAndPreservesConfig() throws Exception {
        File source = file("main.node.js"); file("package.json");
        JSONObject config = frontend();
        assertEquals(source, PocProjectEntry.resolve(temp.getRoot(), config));
        assertEquals("dist/main.node.js", config.getString("main"));
    }

    @Test public void keepsOrdinaryAndNestedEntries() throws Exception {
        File ordinary = file("main.js");
        assertEquals(ordinary, PocProjectEntry.resolve(temp.getRoot(), new JSONObject()));
        File nested = file("src/start.js");
        assertEquals(nested, PocProjectEntry.resolve(temp.getRoot(), new JSONObject().put("main", "src/start.js")));
    }

    @Test public void timedAndIntentSourcesKeepProjectPreferenceAndExecutionArguments() throws Exception {
        File main = file("src/entry.js");
        File sibling = file("src/other.js");
        writeProject(temp.getRoot(), new JSONObject().put("main", "./src/entry.js").put("engine", "node")
                .put("scripts", new JSONObject().put("src/entry.js", new JSONObject().put("engine", "quickjs"))));
        ExecutionConfig config = new ExecutionConfig();
        config.setWorkingDirectory(main.getParent());
        config.setLoopTimes(0);
        config.setDelay(55L);
        config.setArgument("intent", "marker");
        JavaScriptFileSource loose = new JavaScriptFileSource(sibling);
        PocProjectEntry.configure(sibling, loose, config);
        assertEquals(main.getParent(), config.getWorkingDirectory());
        assertEquals(JavaScriptSource.ENGINE_RHINO, loose.getEngineName());

        for (JavaScriptSource source : new JavaScriptSource[] {new JavaScriptFileSource(main),
                new SequenceScriptSource("prelude", new StringScriptSource("var x = 1;\n"),
                        new JavaScriptFileSource(main))}) {
            PocProjectEntry.configure(main, source, config);
            assertEquals(JavaScriptSource.ENGINE_QUICKJS, source.getEngineName());
            assertEquals(temp.getRoot().getCanonicalPath(), config.getWorkingDirectory());
            assertEquals(0, config.getLoopTimes());
            assertEquals(55L, config.getDelay());
            assertEquals("marker", config.getArguments().get("intent"));
        }

        Files.write(main.toPath(), "\"rhino\";\n".getBytes(StandardCharsets.UTF_8));
        JavaScriptFileSource explicit = new JavaScriptFileSource(main);
        PocProjectEntry.configure(main, explicit, config);
        assertEquals(JavaScriptSource.ENGINE_RHINO, explicit.getEngineName());
    }

    @Test public void doesNotGuessMainJsForMissingNodeSource() throws Exception {
        file("main.js"); file("package.json");
        missing(frontend());
    }

    @Test public void requiresBuildHookAndNodeProject() throws Exception {
        file("main.node.js");
        missing(frontend());
        file("package.json");
        missing(frontend().put("scripts", new JSONObject()));
    }

    @Test public void doesNotSubstituteAnotherNodeEntryOrRhinoSource() throws Exception {
        file("main.node.js"); file("main.js"); file("package.json");
        missing(frontend().put("main", "dist/other.node.js"));
        missing(frontend().put("main", "dist/main.js"));
    }

    @Test public void rejectsBlankOrNonStringMain() throws Exception {
        file("main.js");
        for (Object main : new Object[]{"", 12, new JSONObject()}) {
            try { PocProjectEntry.resolve(temp.getRoot(), new JSONObject().put("main", main)); fail(); }
            catch (IOException expected) { assertTrue(expected.getMessage().contains("非空字符串")); }
        }
    }

    @Test public void doesNotStartDevelopmentForAnIncompleteRelease() throws Exception {
        file("main.node.js"); file("package.json");
        for (String key : new String[]{"isRelease", "is_release", "release"}) {
            missing(frontend().put("buildInfo", new JSONObject().put(key, true)));
        }
    }

    @Test public void nestedEntryUsesItsProjectRelativePathForEngineLookup() throws Exception {
        File entry = file("src/main.js");
        JSONObject config = new JSONObject().put("name", "EngineProbe")
                .put("packageName", "com.example.aijs.engineprobe")
                .put("versionName", "1.0.0").put("versionCode", 1)
                .put("main", "src/main.js").put("engine", "quickjs")
                .put("scripts", new JSONObject().put("src/main.js",
                        new JSONObject().put("engine", "rhino")));
        File resolved = PocProjectEntry.resolve(temp.getRoot(), config);
        assertEquals(entry, resolved);
        assertEquals("rhino", PocPackaging.preferredEngine(temp.getRoot(), config, resolved));
    }

    @Test public void nestedDirectEntryUsesProjectEngine() throws Exception {
        File root = temp.getRoot().getCanonicalFile();
        File entry = file("src/main.js");
        File looseSibling = file("src/loose.js");
        File staleRootMain = file("main.js");
        JSONObject config = new JSONObject().put("name", "EngineProbe")
                .put("packageName", "com.example.aijs.engineprobe")
                .put("versionName", "1.0.0").put("versionCode", 1)
                .put("main", "src/main.js").put("engine", "quickjs")
                .put("scripts", new JSONObject().put("src/main.js",
                        new JSONObject().put("engine", "rhino")));
        writeProject(root, config);

        // Directly running the declared nested entry finds the project root and its preferred engine.
        assertEquals(root, PocProjectEntry.findProjectRoot(entry));
        assertEquals("rhino", PocPackaging.preferredEngineForScript(entry));
        // A loose sibling or a stale root main.js is NOT the declared entry and must stay loose.
        assertNull(PocProjectEntry.findProjectRoot(looseSibling));
        assertNull(PocProjectEntry.findProjectRoot(staleRootMain));
        assertNull(PocPackaging.preferredEngineForScript(looseSibling));
        assertNull(PocPackaging.preferredEngineForScript(staleRootMain));

        // Without a script override the nested entry picks up the project engine.
        writeProject(root, config.put("scripts", new JSONObject())
                .put("main", "src/main.js").put("engine", "quickjs"));
        assertEquals("quickjs", PocPackaging.preferredEngineForScript(entry));
    }

    @Test public void findProjectRootRejectsMalformedAndMissingDeclaredEntries() throws Exception {
        File root = temp.getRoot().getCanonicalFile();
        File nested = file("src/main.js");
        File rootMain = file("main.js");
        writeProject(root, new JSONObject().put("name", "EngineProbe")
                .put("packageName", "com.example.aijs.engineprobe")
                .put("versionName", "1.0.0").put("versionCode", 1)
                .put("main", "src/main.js").put("engine", "quickjs"));
        assertEquals(root, PocProjectEntry.findProjectRoot(nested));
        assertNull(PocProjectEntry.findProjectRoot(rootMain));

        Files.write(new File(root, "project.json").toPath(),
                "{not-json".getBytes(StandardCharsets.UTF_8));
        assertNull(PocProjectEntry.findProjectRoot(nested));
    }

    @Test public void everyBundledProjectHasARunnableIdeEntry() throws Exception {
        File samples = new File("src/main/assets/sample");
        assertTrue(samples.isDirectory());
        try (Stream<Path> paths = Files.walk(samples.toPath())) {
            List<Path> configs = paths.filter(path -> path.getFileName().toString().equals("project.json"))
                    .collect(Collectors.toList());
            assertTrue(!configs.isEmpty());
            for (Path path : configs) {
                JSONObject config = new JSONObject(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
                assertTrue(path.toString(), PocProjectEntry.resolve(path.getParent().toFile(), config).isFile());
            }
        }
    }
}
