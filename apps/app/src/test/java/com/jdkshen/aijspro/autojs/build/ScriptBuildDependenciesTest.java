package com.jdkshen.aijspro.autojs.build;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.LinkedHashSet;

import static org.junit.Assert.*;

public class ScriptBuildDependenciesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private File file(String path, String body) throws Exception {
        File f = new File(temp.getRoot(), path);
        Files.createDirectories(f.getParentFile().toPath());
        Files.write(f.toPath(), body.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private ScriptBuildDependencies plan(String entry) throws IOException {
        return ScriptBuildDependencies.analyze(new File(temp.getRoot(), "scripts"), entry);
    }

    @Test public void legacyOcrUsesBundledComponentUnlessManuallyDisabled() throws Exception {
        File root = file("scripts/main.js",
                "$plugins.load('org.autojs.autojspro.plugin.mlkit.ocr');").getParentFile();
        ScriptBuildDependencies scan = plan("main.js");
        assertTrue(scan.inferredComponents().contains("ocr"));
        assertTrue(scan.usesImages());
        assertTrue(FileComponentPackaging.select(root, scan).ids.contains("ocr"));
        file("scripts/project.json", new JSONObject().put("features",
                new JSONObject().put("builtInOCR", "disabled")).toString());
        assertTrue(FileComponentPackaging.select(root, scan).ids.isEmpty());
    }

    @Test public void explicitOcrModelsRequestComponentEvenWithoutStaticReference() throws Exception {
        File root = file("scripts/main.js", "log(1)").getParentFile();
        file("scripts/project.json", new JSONObject().put("features",
                new JSONObject().put("builtInOCR", "with-default-models")).toString());
        assertTrue(FileComponentPackaging.select(root, plan("main.js")).ids.contains("ocr"));
    }

    @Test public void scopedApiNamesRetainLibrariesAndPlugins() throws Exception {
        file("scripts/main.js", "const c=require('@autojs/opencv');"
                + "require('@autojs/plugins').load('org.autojs.plugin.ffmpeg');");
        ScriptBuildDependencies scan = plan("main.js");
        assertTrue(scan.usesImages());
        assertTrue(scan.inferredComponents().contains("ffmpeg"));
    }

    @Test public void importsFollowCyclesAndOnlyRelatedFilesAreCopied() throws Exception {
        file("scripts/start.js", "\"ui\";require('./ui'); images.read('./icons/icon.png');");
        file("scripts/ui/index.js", "require('../start');require('../settings.json');$plugins.load('ffmpeg')");
        file("scripts/settings.json", "{\"enabled\":true}");
        file("scripts/icons/icon.png", "image");
        file("scripts/project.json", "{\"name\":\"other\"}");
        file("scripts/other.js", "require('ocr')");
        file("scripts/author.jks", "unrelated");
        ScriptBuildDependencies result = plan("start.js");
        assertEquals(2, result.summary().getInt("scriptCount"));
        assertEquals(2, result.summary().getInt("resourceCount"));
        assertEquals("[\"ffmpeg\"]", result.summary().getJSONArray("components").toString());
        File out = temp.newFolder("dest");
        result.copyTo(out);
        for (String path : new String[]{"ui/index.js","start.js","settings.json","icons/icon.png"}) {
            assertTrue(path, new File(out, path).isFile());
        }
        assertFalse(new File(out, "other.js").exists());
        assertFalse(new File(out, "project.json").exists());
        assertFalse(new File(out, "author.jks").exists());
    }

    @Test public void nodeAndQuickjsShareEsmCjsAndPackageMainResolution() throws Exception {
        file("scripts/entry.mjs", "import lib from 'lib'; import('./lazy.cjs');export * from './sub.mjs';");
        file("scripts/lazy.cjs", "plugins . load ( 'xiangqi' );");
        file("scripts/sub.mjs", "import o from 'ocr';");
        file("scripts/node_modules/lib/package.json", "{\"main\":\"dist/run\"}");
        file("scripts/node_modules/lib/dist/run.js", "const name='org.autojs.plugin.ffmpeg';plugins.load(name);");
        ScriptBuildDependencies result = plan("./entry.mjs");
        assertEquals(4, result.summary().getInt("scriptCount"));
        assertEquals(1, result.summary().getInt("resourceCount"));
        assertEquals(new LinkedHashSet<>(Arrays.asList("xiangqi","ocr","ffmpeg")), result.inferredComponents());
        assertTrue(result.summary().getJSONArray("missing").length() == 0);
    }

    @Test public void ignoresCommentsRegexUnrelatedLoadersAndDynamicExpressions() throws Exception {
        file("scripts/a.js", "// plugins.load('ocr')\n/*require('./bad')*/\nconst r=/require('ocr')/;"
                + "const url='https://example.invalid/';var s=\"require('ocr')\";"
                + "cache.load('ffmpeg'); myplugins.load('xiangqi');require('./mods/'+id);"
                + "images.read('https://example.invalid/i.png');");
        ScriptBuildDependencies result = plan("a.js");
        assertFalse(result.complete());
        assertTrue(result.inferredComponents().isEmpty());
        assertEquals(0, result.summary().getJSONArray("missing").length());
        assertEquals(0, result.summary().getInt("resourceCount"));
    }

    @Test public void declaredMissingPackagesAreDistinctFromBuiltins() throws Exception {
        file("scripts/main.js", "require('fs');require('node:path');require('@group/dep/subpath');require('ui');");
        file("scripts/package.json", "{\"type\":\"commonjs\",\"dependencies\":{\"@group/dep\":\"1\"}}");
        JSONObject summary = plan("main.js").summary();
        assertEquals(1, summary.getInt("resourceCount"));
        assertEquals(1, summary.getJSONArray("missing").length());
        assertTrue(summary.getJSONArray("missing").getString(0).contains("node_modules/@group/dep"));
    }

    @Test public void missingReferenceGivesOriginAndDoesNotCollectOutsideTheProject() throws Exception {
        file("scripts/main.js", "require('./missing'); require('../unrelated.js');files.read('../keystore.jks');");
        file("unrelated.js", "plugins.load('ocr')");
        file("keystore.jks", "outside");
        ScriptBuildDependencies result = plan("main.js");
        JSONObject summary = result.summary();
        assertEquals(2, summary.getJSONArray("missing").length());
        assertTrue(summary.toString().contains("main.js → ./missing"));
        assertEquals(0, summary.getInt("resourceCount"));
        assertTrue(result.inferredComponents().isEmpty());
        try {
            plan("../unrelated.js");
            fail("outside entry");
        } catch (IOException ok) {
            assertTrue(ok.getMessage().contains("入口"));
        }
    }

    @Test public void plainRhinoIgnoresUnusedScriptsStringsAndComments() throws Exception {
        file("scripts/main.js", "/* images.read('x') */ console.log('org.autojs.plugin.ffmpeg');"
                + "const example='plugins.load(ocr)'; require('./ui');");
        file("scripts/ui.js", "const s = 'captureScreen()';");
        file("scripts/demo.node.js", "$ocr.create();");
        ScriptBuildDependencies result = plan("main.js");
        assertTrue(result.complete());
        assertFalse(result.usesImages());
        assertFalse(result.usesNode());
        assertFalse(result.usesQuickJs());
        assertTrue(result.inferredComponents().isEmpty());
    }

    @Test public void pluginImportsAliasesAndComponentIdsAreResolvedAtCalls() throws Exception {
        file("scripts/main.node.js", "import media from 'plugins'; const id='ffmpeg'; media.load(id);"
                + "const sdk = require('plugins'); sdk.load('xiangqi');"
                + "require('plugins').load('org.autojs.autojspro.plugin.ocr');"
                + "$plugins['load']('apkbuilder'); plugins.load('org.example.external');");
        ScriptBuildDependencies plan = plan("main.node.js");
        assertTrue(plan.usesNode());
        assertTrue(plan.usesImages());
        assertEquals(new LinkedHashSet<>(Arrays.asList("ffmpeg", "xiangqi", "ocr", "apkbuilder")),
                plan.inferredComponents());
        assertEquals("org.example.external", plan.summary().getJSONArray("externalPlugins").getString(0));
    }

    @Test public void projectEntryChildScriptsAndHostModulesContributeFeatures() throws Exception {
        file("scripts/project.json", "{\"main\":\"entry.js\",\"scripts\":{\"entry.js\":{\"engine\":\"quickjs\"}}}");
        file("scripts/entry.js", "engines.execScriptFile('./tasks/child.js');");
        file("scripts/tasks/child.js", "'nodejs'; const { findImage } = require('image'); require('../other');");
        file("scripts/other.js", "ocr.create();");
        ScriptBuildDependencies plan = plan("entry.js");
        assertTrue(plan.usesQuickJs());
        assertTrue(plan.usesNode());
        assertTrue(plan.usesImages());
        assertTrue(plan.complete());
        assertEquals(3, plan.entries().length());
        assertTrue(plan.inferredComponents().contains("ocr"));
    }

    @Test public void dynamicLoadsPreventUnsafePruningWithoutGuessingAComponent() throws Exception {
        file("scripts/a.js", "// @engine quickjs\nconst name='ocr'+suffix; $plugins.load(name); engines.execScriptFile(path);");
        ScriptBuildDependencies plan = plan("a.js");
        assertTrue(plan.usesQuickJs());
        assertFalse(plan.complete());
        assertTrue(plan.inferredComponents().isEmpty());
    }

    @Test public void imageAliasesAreDetectedInNestedLocalModules() throws Exception {
        file("scripts/main.js", "require('./helper');");
        for (String source : Arrays.asList("$images.read('./img.png')", "require('media_projection')",
                "require('image')", "importClass('org.opencv.core.Mat')", "findMultiColors(img, 0, [])")) {
            file("scripts/helper.js", source);
            assertTrue(source, plan("main.js").usesImages());
        }
    }

    @Test public void dynamicDataDoesNotRequireExtraEnginesButExpressionsStillCount() throws Exception {
        file("scripts/main.js", "const msg = `images.read('ignored') ${x}`; files.read(path);");
        ScriptBuildDependencies plain = plan("main.js");
        assertTrue(plain.complete());
        assertFalse(plain.usesImages());
        file("scripts/main.js", "log(`${ $autojs.image.readImage(path) } ${plugins.load('ffmpeg')}`);");
        ScriptBuildDependencies active = plan("main.js");
        assertTrue(active.usesImages());
        assertTrue(active.inferredComponents().contains("ffmpeg"));
        assertTrue(active.complete());
    }
}
