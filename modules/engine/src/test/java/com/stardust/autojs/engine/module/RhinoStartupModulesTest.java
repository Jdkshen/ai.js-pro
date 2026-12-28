package com.stardust.autojs.engine.module;

import org.junit.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.commonjs.module.ModuleScript;
import org.mozilla.javascript.commonjs.module.ModuleScriptProvider;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class RhinoStartupModulesTest {
    private final AtomicInteger loads = new AtomicInteger();
    private final Object assets = new Object();
    private final ModuleScriptProvider bundled = (cx, id, uri, base, paths) -> {
        loads.incrementAndGet();
        return new ModuleScript(cx.compileString("exports.n = 0;", "helper.js", 1, null),
                URI.create("file:///android_asset/modules/helper.js"),
                URI.create("file:///android_asset/modules"));
    };

    private static Context enter() {
        Context cx = Context.enter();
        cx.setOptimizationLevel(-1);
        cx.setLanguageVersion(Context.VERSION_ES6);
        return cx;
    }

    private int startEngine() {
        Context cx = enter();
        try {
            Scriptable scope = cx.initStandardObjects();
            RhinoStartupModules modules = new RhinoStartupModules(bundled, assets);
            new PathAwareRequire(cx, scope, modules).install(scope);
            Object n = cx.evaluateString(scope, "require('helper').n++; ++require('helper').n", "init", 1, null);
            modules.finishStartup();
            return ((Number) n).intValue();
        } finally {
            Context.exit();
        }
    }

    @Test public void concurrentEnginesReuseCompilationButNotExports() {
        assertEquals(2, startEngine());
        CompletableFuture<Integer> second = CompletableFuture.supplyAsync(this::startEngine);
        assertEquals(2, startEngine());
        assertEquals(2, second.join().intValue());
        assertEquals(1, loads.get());
    }

    @Test public void restrictsReuseToBootAndSameBundleAndCompilerMode() throws Exception {
        Context cx = enter();
        try {
            RhinoStartupModules p = new RhinoStartupModules(bundled, assets);
            ModuleScript first = p.getModuleScript(cx, "helper", null, null, null);
            assertSame(first, p.getModuleScript(cx, "helper", null, null, null));
            assertNotSame(first, new RhinoStartupModules(bundled, new Object())
                    .getModuleScript(cx, "helper", null, null, null));
            assertNotSame(first, p.getModuleScript(cx, "helper", URI.create("file:/project/helper.js"), null, null));
            cx.setGeneratingDebug(!cx.isGeneratingDebug());
            assertNotSame(first, p.getModuleScript(cx, "helper", null, null, null));
            cx.setGeneratingDebug(!cx.isGeneratingDebug());
            p.finishStartup();
            assertNotSame(first, p.getModuleScript(cx, "helper", null, null, null));
        } finally { Context.exit(); }
    }

    @Test public void bundledStartupScriptsHaveNoTaggedTemplateSites() throws Exception {
        // Rhino 1.7 stores tagged-template call sites in InterpreterData. Such
        // modules must be excluded from this cache before adding those literals.
        try (java.util.stream.Stream<Path> files = Files.list(Path.of("src/main/assets/modules"))) {
            for (Path path : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".js"))::iterator) {
                for (String line : Files.readAllLines(path)) {
                    String text = line.trim();
                    if (text.startsWith("//") || text.startsWith("/*") || text.startsWith("*")) continue;
                    assertFalse("Check template sharing in " + path, text.contains("`"));
                }
            }
        }
    }

    @Test public void projectFallbackCannotSeedBundle() throws Exception {
        Context cx = enter();
        try {
            ModuleScript local = new ModuleScript(cx.compileString("exports.n = 9;", "helper.js", 1, null),
                    URI.create("file:/project/helper.js"), URI.create("file:/project/"));
            new RhinoStartupModules((c,id,uri,base,paths) -> local, assets)
                    .getModuleScript(cx, "helper", null, null, null);
            assertNotSame(local, new RhinoStartupModules(bundled, assets)
                    .getModuleScript(cx, "helper", null, null, null));
        } finally { Context.exit(); }
    }
}
