package com.jdkshen.aijspro.ui.editor;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.ArrayList;

import static org.junit.Assert.*;

public class StudioProjectGraphTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private File file(String name, String text) throws IOException {
        File f = new File(temp.getRoot(), name);
        Files.createDirectories(f.getParentFile().toPath());
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return f.getCanonicalFile();
    }

    private static List<File> paths(StudioProjectGraph.Result result) {
        List<File> files = new ArrayList<>();
        for (StudioProjectGraph.Source source : result.sources) files.add(source.file);
        return files;
    }

    @Test public void floatyLogEntryAndFolderResolveActualCaseAndKeepSource() throws IOException {
        File config = file("日志悬浮窗/project.json", "\ufeff{\"main\":\"main.js\"}");
        String code = "const float = require(\"./Modules/FloatyLog\");\r\nfloat.show();";
        File main = file("日志悬浮窗/main.js", code);
        String body = "module.exports = (()=>{ const view=$floaty.rawWindow(<vertical/>);})();";
        File panel = file("日志悬浮窗/modules/FloatyLog.js", body);
        File root = config.getParentFile();
        file("日志悬浮窗/unused.js", "require('../outside');");
        for (File active : Arrays.asList(config, main, root)) {
            StudioProjectGraph.Result result = StudioProjectGraph.scan(active, null, null);
            assertEquals(root, result.root);
            assertEquals(main, result.entry);
            assertEquals(Arrays.asList(main, panel), paths(result));
            assertEquals(code, result.sources.get(0).text);
            assertEquals(body, result.sources.get(1).text);
            assertTrue(result.warnings.toString(), result.warnings.isEmpty());
        }
    }

    @Test public void currentModuleAndUnsavedBuffersArePreferredAcrossCycles() throws IOException {
        File config = file("project.json", "{\"main\":\"invalid.js\"}");
        File main = file("src/run.js", "require('./nothing')");
        File view = file("src/view.js", "old view");
        File detail = file("detail.js", "detail");
        Map<File, String> drafts = new HashMap<>();
        drafts.put(config, "{\"main\":\"./src/run\"}");
        drafts.put(main, "import './view'");
        drafts.put(view, "outdated buffer");
        StudioProjectGraph.Result result = StudioProjectGraph.scan(view, "require('../detail')", temp.getRoot(), drafts);
        assertEquals(main, result.entry);
        assertEquals(Arrays.asList(view, main, detail), paths(result));
        assertEquals("require('../detail')", result.sources.get(0).text);
        assertEquals("import './view'", result.sources.get(1).text);
        assertTrue(result.warnings.toString(), result.warnings.isEmpty());
    }

    @Test public void aliasesUseOneRealSpellingAndTheOpenEditorsBuffer() throws IOException {
        File config = file("logs/project.json", "{\"main\":\"MAIN.js\"}");
        File main = file("logs/main.js", "require('./Modules/FloatyLog'); require('./modules/floatylog.js');");
        File panel = file("logs/modules/FloatyLog.js", "disk");
        Map<File, String> buffers = Collections.singletonMap(panel, "draft");
        StudioProjectGraph.Result result = StudioProjectGraph.scan(config, null, null, buffers);
        assertEquals(main.getPath(), result.entry.getPath());
        assertEquals(2, result.sources.size());
        // java.io.File.equals is case insensitive on Windows and would hide a bad layoutId.
        assertEquals(panel.getPath(), result.sources.get(1).file.getPath());
        assertEquals("draft", result.sources.get(1).text);
        File alias = new File(config.getParentFile(), "Modules/floatylog.js");
        result = StudioProjectGraph.scan(alias.exists() ? alias : panel, "live", null, buffers);
        assertEquals(panel.getPath(), result.sources.get(0).file.getPath());
        assertEquals("live", result.sources.get(0).text);
        assertEquals(2, result.sources.size());
    }

    @Test public void esmReexportsDirectoryEntriesAndDynamicLiteralImport() throws IOException {
        File pkg = file("pkg/package.json", "{\"main\":\"src/main.mjs\"}");
        File main = file("pkg/src/main.mjs", "import { screen as a } from './ui';"
                + "export * from './util';\nimport( \u0060../modal\u0060 ); import './ui'; require('./ui')");
        File ui = file("pkg/src/ui/index.js", "require('../../src/main.mjs')");
        file("pkg/src/util/package.json", "{\"main\":\"entry.cjs\"}");
        File lib = file("pkg/src/util/entry.cjs", "const a = require('../ui/index')");
        File modal = file("pkg/modal.qjs", "import x from './src/util'");
        StudioProjectGraph.Result result = StudioProjectGraph.scan(pkg, null, null);
        assertEquals(Arrays.asList(main, ui, lib, modal), paths(result));
        assertTrue(result.warnings.toString(), result.warnings.isEmpty());
    }

    @Test public void skipStringsCommentsRegexMembersAndReportDynamicDependencies() throws IOException {
        File f = file("main.js", "// require('./ghost1')\n/*import './ghost2'*/\n"
                + "const x = \"export * from './ghost3'\"; a.require('./ghost4');"
                + "let re = /require('.\\/ghost5')/; require('fs'); require('./config.json');"
                + "require('./' + variable); import(`./${id}`); require( /* ok */ './real' );");
        File target = file("real.js", "require('./main')");
        StudioProjectGraph.Result result = StudioProjectGraph.scan(f, null, null);
        assertEquals(Arrays.asList(f, target), paths(result));
        assertEquals(result.warnings.toString(), 1, result.warnings.size());
        assertTrue(result.warnings.toString().contains("动态"));
    }

    @Test public void standaloneScriptDoesNotIncludeUnrelatedMain() throws IOException {
        File active = file("work/panel.js", "require('./ui')");
        File ui = file("work/ui.js", "module.exports = {}");
        File unrelated = file("work/main.js", "");
        StudioProjectGraph.Result result = StudioProjectGraph.scan(active, null, null);
        assertEquals(active, result.entry);
        assertEquals(Arrays.asList(active, ui), paths(result));
        assertEquals(unrelated, StudioProjectGraph.scan(active.getParentFile(), null, null).entry);
    }

    @Test public void refusesEscapesAndLimitsProjectRoots() throws IOException {
        File outer = file("project.json", "{\"main\":\"outside.js\"}");
        File outside = file("outside.js", "private");
        File active = file("work/main.js", "require('../outside'); require('./node_modules/local');");
        file("work/node_modules/local.js", "");
        File root = active.getParentFile();
        StudioProjectGraph.Result result = StudioProjectGraph.scan(active, null, root);
        assertEquals(Collections.singletonList(active), paths(result));
        assertEquals(root, result.root);
        assertEquals(2, result.warnings.size());
        assertThrows(IOException.class, () -> StudioProjectGraph.scan(outside, null, root));
        assertThrows(IOException.class, () -> StudioProjectGraph.scan(outer, null, root));
        File unsafe = file("work/project.json", "{\"main\":\"../outside.js\"}");
        assertThrows(IOException.class, () -> StudioProjectGraph.scan(unsafe, null, root));
    }

    @Test public void depthIsBoundedAndCycleTerminates() throws IOException {
        File main = file("main.js", "require('./a1')");
        for (int i = 1; i <= 20; i++) {
            file("a" + i + ".js", "require('./main'); require('./a" + (i + 1) + "')");
        }
        StudioProjectGraph.Result result = StudioProjectGraph.scan(main, null, null);
        assertEquals(17, result.sources.size());
        assertTrue(result.warnings.toString().contains("深度"));
    }

    @Test public void oversizedBrokenAndMissingImportsDoNotLoseOtherSources() throws IOException {
        File main = file("main.js", "require('./bad');require('./missing');require('./huge'); require('./ok');");
        File bad = file("bad.js", "");
        Files.write(bad.toPath(), new byte[]{(byte)0xff});
        file("huge.js", new String(new char[524289]));
        File good = file("ok.js", "ui.layout('<vertical/>')");
        StudioProjectGraph.Result result = StudioProjectGraph.scan(main, null, null);
        assertEquals(Arrays.asList(main, good), paths(result));
        assertEquals(3, result.warnings.size());
    }
}
