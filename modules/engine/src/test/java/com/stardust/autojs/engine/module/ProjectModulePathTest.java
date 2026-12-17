package com.stardust.autojs.engine.module;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.commonjs.module.provider.ModuleSource;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;

import static org.junit.Assert.*;

/** Regression for a project copied from shared storage to case-sensitive script-staging. */
public class ProjectModulePathTest {
    @Rule public final TemporaryFolder tmp = new TemporaryFolder();

    @Test public void exactSpellingWinsEvenIfTwoEarlierEntriesDifferOnlyInCase() {
        assertEquals("modules", ProjectModulePath.match("modules",
                new String[]{"Modules", "MODULES", "modules"}));
        assertEquals("FloatyLog.js", ProjectModulePath.match("floatylog.js",
                new String[]{"helpers.js", "FloatyLog.js"}));
        assertNull(ProjectModulePath.match("missing.js", new String[]{"missing.jsx", "missing"}));
    }

    @Test public void ambiguousSpellingNeverDependsOnDirectoryOrder() {
        // Directory entries are explicit so this is exercised on Windows too.
        for (String[] names : new String[][]{{"Modules", "modules"}, {"modules", "Modules"}}) {
            try {
                ProjectModulePath.match("MODULES", names);
                fail("A case-insensitive match must be unique");
            } catch (IllegalArgumentException expected) {
                // Picking either entry could run unrelated code.
            }
        }
    }

    @Test public void originalProjectImportUsesOneCachedModule() throws Exception {
        Path root = tmp.newFolder("日志悬浮窗 1").getCanonicalFile().toPath();
        write(root, "modules/FloatyLog.js",
                "global.loads++; module.exports = { title:'浮窗' };");
        assertEquals("浮窗,true,1", run(root,
                "global.loads=0; var a=require('./Modules/FloatyLog');"
                + "var b=require('./modules/FloatyLog.js');"
                + "[a.title,a===b,global.loads].join(',')"));
    }

    @Test public void nestedImportsResolveFromTheRequiringFileAndKeepTheirCache() throws Exception {
        Path root = tmp.newFolder("nested").getCanonicalFile().toPath();
        write(root, "lib/feature/main.js",
                "var a=require('../Sub Dir/Value');"
                + "var b=require('../sub dir/Value.js');"
                + "module.exports={value:a.value, same:a===b};");
        write(root, "lib/sub dir/Value.js", "module.exports={value:'nested'};");
        write(root, "sub dir/Value.js", "throw Error('resolved from wrong directory');");
        assertEquals("nested,true", run(root,
                "var result=require('./lib/feature/main'); [result.value,result.same].join(',')"));
    }

    @Test public void missingRelativeFileStillFailsAtTheProjectEntry() throws Exception {
        Path root = tmp.newFolder("missing").getCanonicalFile().toPath();
        write(root, "modules/FloatyLog.js", "throw Error('wrong module selected');");
        assertEquals("MODULE_NOT_FOUND", run(root,
                "var reason='unexpected success';"
                + "try {require('./Modules/FloatLog');} catch(e) {reason=String(e.code);}"
                + "reason;"));
    }

    @Test public void compatibilitySearchDoesNotEscapeToSiblingOrAcceptAbsoluteIds() throws Exception {
        Path root = tmp.newFolder("app").getCanonicalFile().toPath();
        Path sibling = tmp.newFolder("app-other").getCanonicalFile().toPath();
        write(sibling, "modules/FloatyLog.js", "throw Error('not part of the project');");
        write(root, "modules/FloatyLog.js", "module.exports={};");
        String base = root.toString();
        Path local = root.resolve("modules/FloatyLog.js");
        assertEquals(local.toString(), ProjectModulePath.resolve(base, base, "./Modules/FloatyLog"));
        assertEquals(local.toString(), ProjectModulePath.resolve(base, base, "./Modules/FloatyLog.JS"));
        assertNull(ProjectModulePath.resolve(base, base, "../app-other/Modules/FloatyLog"));
        assertNull(ProjectModulePath.resolve(base, sibling.toString(), "./Modules/FloatyLog"));
        assertNull(ProjectModulePath.resolve(base, base, local.toString()));
        assertNull(ProjectModulePath.resolve(base, base, local.toUri().toString()));
        assertNull(ProjectModulePath.resolve(base, base, "modules/FloatyLog"));
    }

    @Test public void symlinkOutsideProjectIsNeverACaseFallback() throws Exception {
        Path root = tmp.newFolder("project").getCanonicalFile().toPath();
        Path sibling = tmp.newFolder("outside").getCanonicalFile().toPath();
        write(sibling, "FloatyLog.js", "throw Error('outside');");
        String base = root.toString();
        // Windows hosts without the symbolic-link privilege still check the direct traversal.
        assertNull(ProjectModulePath.resolve(base, base, "../outside/FloatyLog"));
        Path alias = root.resolve("modules");
        if (link(alias, sibling)) {
            try {
                assertNull(ProjectModulePath.resolve(base, base, "./Modules/FloatyLog"));
            } finally {
                Files.delete(alias);
            }
        }
        Path fileAlias = root.resolve("alias.js");
        if (link(fileAlias, sibling.resolve("FloatyLog.js"))) {
            try {
                assertNull(ProjectModulePath.resolve(base, base, "./Alias"));
            } finally {
                Files.delete(fileAlias);
            }
        }
    }

    private static boolean link(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            if (File.separatorChar != '\\') throw unavailable;
            return false;
        }
    }

    private static void write(Path root, String relative, String source) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, source.getBytes(StandardCharsets.UTF_8));
    }

    private static String run(Path root, String program) throws Exception {
        Context cx = Context.enter();
        try {
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setOptimizationLevel(-1);
            Scriptable scope = cx.initStandardObjects();
            ScriptableObject.putProperty(scope, "testRoot", root.toString());
            UrlModuleSourceProvider source = new UrlModuleSourceProvider(
                    Collections.singletonList(root.toUri()), null) {
                @Override protected String getCharacterEncoding(URLConnection connection) {
                    // AssetAndUrlModuleSourceProvider reads project scripts as UTF-8 on Android.
                    return StandardCharsets.UTF_8.name();
                }

                @Override protected ModuleSource loadFromPrivilegedLocations(String id, Object validator)
                        throws IOException, URISyntaxException {
                    // Absolute filesystem paths (Windows drive paths and POSIX paths with
                    // spaces) need file: URI notation at the URL loader after require chose
                    // its cache key; otherwise Rhino percent-encodes spaces and the sandbox
                    // root check rejects the module (seen on Linux CI).
                    if (new File(id).isAbsolute()) {
                        URI file = new File(id.replace("%20", " ")).toURI();
                        return loadFromUri(file, root.toFile().toURI(), validator);
                    }
                    return super.loadFromPrivilegedLocations(id, validator);
                }
            };
            PathAwareRequire nativeRequire = new PathAwareRequire(cx, scope,
                    new RhinoModuleScriptProvider(source, (code, name) -> {
                        throw new AssertionError("Unexpected syntax transform for " + name);
                    }));
            nativeRequire.setBaseDir(root.toString());
            nativeRequire.install(scope);
            cx.evaluateString(scope, "var global=this; var files={"
                    + "cwd:function(){return testRoot;},"
                    + "join:function(a,b){return String(new java.io.File(a,b));},"
                    + "exists:function(p){return new java.io.File(p).exists();},"
                    + "listDir:function(p){return new java.io.File(p).list();}};",
                    "test-env", 1, null);
            String loader = new String(Files.readAllBytes(
                    Paths.get("src/main/assets/modules/jvm-npm.js")), StandardCharsets.UTF_8);
            cx.evaluateString(scope, loader, "jvm-npm.js", 1, null);
            return Context.toString(cx.evaluateString(scope, program, "main.js", 1, null));
        } finally {
            Context.exit();
        }
    }
}
