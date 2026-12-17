package com.jdkshen.aijspro.flutterpoc;

import com.jdkshen.aijspro.flutterpoc.nativeproc.NativeProjectDetector;
import com.stardust.autojs.project.ProjectConfig;
import com.stardust.autojs.script.JavaScriptFileSource;
import com.stardust.autojs.script.JavaScriptSource;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class ProjectEngineMetadataTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private File write(File dir, String path, String content) throws Exception {
        File file = new File(dir, path);
        File parent = file.getParentFile();
        assertTrue(parent.isDirectory() || parent.mkdirs());
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file.getCanonicalFile();
    }

    private JSONObject config(String main) throws Exception {
        return new JSONObject().put("name", "EngineProbe")
                .put("packageName", "com.example.aijs.engineprobe")
                .put("versionName", "1.0.0").put("versionCode", 1).put("main", main);
    }

    /** What the IDE run path would select after applying PocPackaging.preferredEngine. */
    private String runSelection(File dir, JSONObject cfg, File entry) throws Exception {
        String preferred = PocPackaging.preferredEngine(dir, cfg, entry);
        JavaScriptFileSource source = new JavaScriptFileSource(entry);
        if (!preferred.isEmpty()) source.setPreferredEngine(preferred);
        return source.getEngineName();
    }

    private static String packaged(String engineName) {
        if (JavaScriptSource.ENGINE_NODE24.equals(engineName)) return "nodejs";
        if (JavaScriptSource.ENGINE_QUICKJS.equals(engineName)) return "quickjs";
        if (JavaScriptSource.ENGINE_RHINO.equals(engineName)) return "rhino";
        return "";
    }

    @Test public void explicitEngineHasTheSamePrecedenceAsPackagedExecution() throws Exception {
        assertEquals("quickjs", PocPackaging.projectEngine(new JSONObject("{\"engine\":\"quickjs\",\"type\":\"normal\"}")));
        assertEquals("rhino", PocPackaging.projectEngine(new JSONObject("{\"engine\":\"rhino\",\"type\":\"node\"}")));
    }
    @Test public void legacyProjectsKeepTypeBasedDefaults() throws Exception {
        assertEquals("node", PocPackaging.projectEngine(new JSONObject("{\"type\":\"node\"}")));
        assertEquals("rhino", PocPackaging.projectEngine(new JSONObject("{}")));
    }

    @Test public void acceptanceMatrixSelectsTheSameEngineForIdeRunAndPackage() throws Exception {
        // A1: main.js has no directive, project engine=quickjs -> QuickJS on both paths.
        File a1 = temp.newFolder("a1");
        File a1main = write(a1, "main.js", "console.log(\"probe\");\n");
        JSONObject a1cfg = config("main.js").put("engine", "quickjs");
        assertEquals("quickjs", PocPackaging.preferredEngine(a1, a1cfg, a1main));
        assertEquals(JavaScriptSource.ENGINE_QUICKJS, runSelection(a1, a1cfg, a1main));
        assertEquals("quickjs", PocPackaging.projectEngine(a1, a1cfg));

        // A2: scripts["src/main.js"].engine=rhino overrides the project engine.
        File a2 = temp.newFolder("a2");
        File a2main = write(a2, "src/main.js", "console.log(\"probe\");\n");
        JSONObject a2cfg = config("src/main.js").put("engine", "quickjs")
                .put("scripts", new JSONObject().put("src/main.js",
                        new JSONObject().put("engine", "rhino")));
        assertEquals("rhino", PocPackaging.preferredEngine(a2, a2cfg, a2main));
        assertEquals(JavaScriptSource.ENGINE_RHINO, runSelection(a2, a2cfg, a2main));
        assertEquals("rhino", PocPackaging.projectEngine(a2, a2cfg));

        // A3: first-line // @engine nodejs still beats the configured script/project engine.
        File a3 = temp.newFolder("a3");
        File a3main = write(a3, "src/main.js", "// @engine nodejs\nconsole.log(\"probe\");\n");
        JSONObject a3cfg = config("src/main.js").put("engine", "quickjs")
                .put("scripts", new JSONObject().put("src/main.js",
                        new JSONObject().put("engine", "rhino")));
        assertEquals("rhino", PocPackaging.preferredEngine(a3, a3cfg, a3main));
        assertEquals(JavaScriptSource.ENGINE_NODE24, runSelection(a3, a3cfg, a3main));
        assertEquals("nodejs", PocPackaging.projectEngine(a3, a3cfg));

        // A4: no explicit engine, project type=node -> Node.js 24.
        File a4 = temp.newFolder("a4");
        File a4main = write(a4, "main.js", "console.log(\"probe\");\n");
        JSONObject a4cfg = config("main.js").put("type", "node");
        assertEquals("node", PocPackaging.preferredEngine(a4, a4cfg, a4main));
        assertEquals(JavaScriptSource.ENGINE_NODE24, runSelection(a4, a4cfg, a4main));
        assertEquals("nodejs", PocPackaging.projectEngine(a4, a4cfg));

        // A5: explicit quickjs beats type=node.
        File a5 = temp.newFolder("a5");
        File a5main = write(a5, "main.js", "console.log(\"probe\");\n");
        JSONObject a5cfg = config("main.js").put("type", "node").put("engine", "quickjs");
        assertEquals("quickjs", PocPackaging.preferredEngine(a5, a5cfg, a5main));
        assertEquals(JavaScriptSource.ENGINE_QUICKJS, runSelection(a5, a5cfg, a5main));
        assertEquals("quickjs", PocPackaging.projectEngine(a5, a5cfg));

        // A6: loose scripts without project config: .node.js suffix -> Node, .js -> Rhino.
        File a6 = temp.newFolder("a6");
        File nodeLoose = write(a6, "demo.node.js", "1+1");
        File jsLoose = write(a6, "main.js", "1+1");
        JSONObject none = new JSONObject();
        assertEquals("", PocPackaging.preferredEngine(a6, none, nodeLoose));
        assertEquals(JavaScriptSource.ENGINE_NODE24, runSelection(a6, none, nodeLoose));
        assertEquals(JavaScriptSource.ENGINE_RHINO, runSelection(a6, none, jsLoose));
        assertEquals("nodejs", PocPackaging.projectEngine(
                a6, new JSONObject().put("main", "demo.node.js")));
        assertEquals("rhino", PocPackaging.projectEngine(
                a6, new JSONObject().put("main", "main.js")));
    }

    @Test public void nativeProjectStillUsesTheProjectEngineAndUiFlagIsPreserved() throws Exception {
        // A7: a non-UI project carrying native libs selects the same QuickJS entry (host is :native).
        File a7 = temp.newFolder("a7");
        File a7main = write(a7, "main.js", "console.log(\"probe\");\n");
        write(a7, "libs/arm64-v8a/libprobe.so", "native");
        JSONObject a7cfg = config("main.js").put("engine", "quickjs");
        assertTrue(NativeProjectDetector.isNativeProject(a7));
        assertEquals("quickjs", PocPackaging.preferredEngine(a7, a7cfg, a7main));
        assertEquals(JavaScriptSource.ENGINE_QUICKJS, runSelection(a7, a7cfg, a7main));
        assertEquals("quickjs", PocPackaging.projectEngine(a7, a7cfg));

        // A8: a "ui"; entry keeps its execution mode and explicit project engine.
        File a8 = temp.newFolder("a8");
        File a8main = write(a8, "main.js", "\"ui\";\nconsole.log(\"ui\");\n");
        JSONObject a8cfg = config("main.js").put("engine", "quickjs");
        JavaScriptFileSource source = new JavaScriptFileSource(a8main);
        String preferred = PocPackaging.preferredEngine(a8, a8cfg, a8main);
        source.setPreferredEngine(preferred);
        assertEquals(JavaScriptSource.ENGINE_QUICKJS, source.getEngineName());
        assertEquals(JavaScriptSource.EXECUTION_MODE_UI,
                source.getExecutionMode() & JavaScriptSource.EXECUTION_MODE_UI);
        assertEquals("quickjs", PocPackaging.projectEngine(a8, a8cfg));
    }

    @Test public void developmentNodeEntryStillUsesTheConfiguredMainEngineKey() throws Exception {
        File dir = temp.newFolder("devnode");
        File dev = write(dir, "main.node.js", "1+1");
        write(dir, "package.json", "{}");
        JSONObject cfg = config("dist/main.node.js").put("engine", "quickjs")
                .put("scripts", new JSONObject()
                        .put("build-apk-pre-prepare", "sh build.sh")
                        .put("dist/main.node.js", new JSONObject().put("engine", "rhino")));
        File resolved = PocProjectEntry.resolve(dir, cfg);
        assertEquals(dev, resolved);
        // The configured main path is the key shared with packaging, even though the dev entry differs.
        assertEquals("rhino", PocPackaging.preferredEngine(cfg, "dist/main.node.js"));
        JavaScriptFileSource source = new JavaScriptFileSource(resolved);
        source.setPreferredEngine(PocPackaging.preferredEngine(cfg, "dist/main.node.js"));
        assertEquals(JavaScriptSource.ENGINE_RHINO, source.getEngineName());
        // G4 normalization keeps the configured main as the key (never the dev fallback file name).
        assertEquals("dist/main.node.js", PocPackaging.entryKey(dir, "dist/main.node.js"));
        write(dir, "project.json", cfg.toString());
        assertEquals("rhino", PocPackaging.preferredEngineForScript(resolved));
    }

    @Test public void dotSlashMainSelectsTheSameEngineEverywhere() throws Exception {
        File dir = temp.newFolder("dotslash");
        File main = write(dir, "main.js", "console.log(\"probe\");\n");
        JSONObject cfg = config("./main.js").put("engine", "quickjs")
                .put("scripts", new JSONObject().put("main.js",
                        new JSONObject().put("engine", "rhino")));
        write(dir, "project.json", cfg.toString());
        // runProject / preflight / direct run / packaging key all normalize ./main.js -> main.js.
        assertEquals("main.js", PocPackaging.entryKey(dir, "./main.js"));
        assertEquals("rhino", PocPackaging.preferredEngine(cfg, "./main.js"));
        assertEquals("rhino", PocPackaging.preferredEngine(dir, cfg, main));
        assertEquals("rhino", PocPackaging.projectEngine(dir, cfg));
        assertEquals("rhino", PocPackaging.preferredEngineForScript(main));
        // Packaging-side key (ApkBuilder / AssetsProjectLauncher call normalizeEntryKey).
        assertEquals("main.js", ProjectConfig.normalizeEntryKey("./main.js"));
        ProjectConfig project = ProjectConfig.fromJson(cfg.toString());
        assertNotNull(project);
        assertEquals("rhino", project.getEngine(
                PocPackaging.entryKey(dir, cfg.getString("main"))));
        assertEquals("rhino", project.getEngine(
                ProjectConfig.normalizeEntryKey(cfg.getString("main"))));

        // Backslash main: same key everywhere too.
        File srcDir = temp.newFolder("backslash");
        File srcMain = write(srcDir, "src/main.js", "console.log(\"probe\");\n");
        JSONObject bcfg = config("src\\main.js").put("engine", "quickjs")
                .put("scripts", new JSONObject().put("src/main.js",
                        new JSONObject().put("engine", "rhino")));
        write(srcDir, "project.json", bcfg.toString());
        assertEquals("src/main.js", PocPackaging.entryKey(srcDir, "src\\main.js"));
        assertEquals("rhino", PocPackaging.preferredEngine(bcfg, "src\\main.js"));
        assertEquals("rhino", PocPackaging.projectEngine(srcDir, bcfg));
        assertEquals("rhino", PocPackaging.preferredEngineForScript(srcMain));

        // A normal main must keep selecting exactly what it did before.
        File plainDir = temp.newFolder("plainmain");
        File plainMain = write(plainDir, "main.js", "console.log(\"probe\");\n");
        JSONObject plainCfg = config("main.js").put("engine", "quickjs");
        write(plainDir, "project.json", plainCfg.toString());
        assertEquals("main.js", PocPackaging.entryKey(plainDir, "main.js"));
        assertEquals("quickjs", PocPackaging.preferredEngine(plainDir, plainCfg, plainMain));
        assertEquals("quickjs", PocPackaging.projectEngine(plainDir, plainCfg));
    }

    @Test public void directMainEntryAppliesProjectEngineButLooseSiblingsDoNot() throws Exception {
        File dir = temp.newFolder("direct");
        File main = write(dir, "main.js", "console.log(\"probe\");\n");
        File other = write(dir, "other.js", "console.log(\"other\");\n");
        File nested = write(dir, "src/app.js", "console.log(\"nested\");\n");
        JSONObject cfg = config("main.js").put("engine", "quickjs");
        write(dir, "project.json", cfg.toString());
        assertEquals("quickjs", PocPackaging.preferredEngineForScript(main));
        assertNull(PocPackaging.preferredEngineForScript(other));
        assertNull(PocPackaging.preferredEngineForScript(nested));

        // scripts["main.js"] applies to the direct main.js entry through the same relative path.
        JSONObject overridden = config("main.js").put("engine", "quickjs")
                .put("scripts", new JSONObject().put("main.js",
                        new JSONObject().put("engine", "rhino")));
        write(dir, "project.json", overridden.toString());
        assertEquals("rhino", PocPackaging.preferredEngineForScript(main));

        // Malformed project.json must not break a direct main.js run: fall back to script rules.
        write(dir, "project.json", "{not-json");
        assertNull(PocPackaging.preferredEngineForScript(main));
    }

    @Test public void incompleteMetadataAndUnknownEngineStayCompatible() throws Exception {
        File dir = temp.newFolder("minimal");
        File main = write(dir, "main.js", "console.log(\"probe\");\n");
        // Missing name/package/version: ProjectConfig.fromJson returns null, but the engine
        // fallback still honours scripts override -> project engine -> type=node.
        JSONObject minimal = new JSONObject().put("main", "main.js").put("engine", "quickjs");
        assertNull(ProjectConfig.fromJson(minimal.toString()));
        assertEquals("quickjs", PocPackaging.preferredEngine(dir, minimal, main));
        assertEquals(JavaScriptSource.ENGINE_QUICKJS, runSelection(dir, minimal, main));
        JSONObject minimalScripts = new JSONObject(minimal.toString())
                .put("scripts", new JSONObject().put("main.js",
                        new JSONObject().put("engine", "rhino")));
        assertEquals("rhino", PocPackaging.preferredEngine(dir, minimalScripts, main));
        JSONObject legacy = new JSONObject().put("main", "main.js").put("type", "node");
        assertEquals("node", PocPackaging.preferredEngine(dir, legacy, main));
        assertEquals(JavaScriptSource.ENGINE_NODE24, runSelection(dir, legacy, main));

        // Unknown engine names keep the existing JavaScriptSource rejection (no crash in preview).
        JSONObject unknown = config("main.js").put("engine", "v8");
        assertEquals("v8", PocPackaging.preferredEngine(dir, unknown, main));
        try {
            new JavaScriptFileSource(main).setPreferredEngine("v8");
            fail("JavaScriptSource must reject an unsupported engine name");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("Unsupported JavaScript engine"));
        }
        assertEquals("", PocPackaging.projectEngine(dir, unknown));

        // A staged copy outside the original project root must never be used for scripts lookup.
        File staged = temp.newFile("staged-main.js");
        Files.write(staged.toPath(), "console.log(\"probe\");\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("", PocPackaging.preferredEngine(dir, minimal, staged));
    }
}
