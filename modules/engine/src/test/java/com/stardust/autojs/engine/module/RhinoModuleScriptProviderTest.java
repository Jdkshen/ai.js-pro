package com.stardust.autojs.engine.module;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.EvaluatorException;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.commonjs.module.ModuleScript;
import org.mozilla.javascript.commonjs.module.provider.ModuleSource;
import org.mozilla.javascript.commonjs.module.provider.ModuleSourceProvider;
import org.mozilla.javascript.commonjs.module.provider.UrlModuleSourceProvider;

import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class RhinoModuleScriptProviderTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void nestedModulesCompileXmlTemplatesAndPreserveCaching() throws Exception {
        Path root = temporary.newFolder("Rhino 引擎").toPath();
        Files.createDirectories(root.resolve("sub dir"));
        Files.write(root.resolve("parent.js"),
                "module.exports = require('./sub dir/utils');".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("sub dir/utils.js"),
                ("var name = 'board'; module.exports = { xml: `<relative>\n"
                        + "<canvas id=\"${name}\" w=\"*\" h=\"*\"/>\n</relative>` };")
                        .getBytes(StandardCharsets.UTF_8));
        Context cx = Context.enter();
        try {
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setOptimizationLevel(-1);
            Scriptable scope = cx.initStandardObjects();
            installRequire(cx, scope, root, RhinoModuleScriptProviderTest::unexpectedTransform);
            assertEquals("<relative>\n<canvas id=\"board\" w=\"*\" h=\"*\"/>\n</relative>",
                    Context.toString(cx.evaluateString(scope, "require('parent').xml", "test", 1, null)));
            assertEquals("true", Context.toString(cx.evaluateString(scope,
                    "require('parent') === require('parent')", "test", 1, null)));
        } finally {
            Context.exit();
        }
    }

    @Test
    public void preservesMetadataAndClosesOriginalReader() throws Exception {
        final boolean[] closed = {false};
        StringReader reader = new StringReader("export default 'value';") {
            @Override public void close() { closed[0] = true; super.close(); }
        };
        Object validator = new Object();
        URI uri = URI.create("file:/modules/utils.js");
        URI base = URI.create("file:/modules/");
        AtomicInteger loads = new AtomicInteger();
        ModuleSourceProvider source = new ModuleSourceProvider() {
            @Override public ModuleSource loadSource(String id, Scriptable paths, Object current) {
                if (loads.incrementAndGet() == 1) {
                    assertNull(current);
                    return new ModuleSource(reader, null, uri, base, validator);
                }
                assertSame(validator, current);
                return NOT_MODIFIED;
            }
            @Override public ModuleSource loadSource(URI id, URI root, Object current) {
                throw new AssertionError("Expected named module lookup");
            }
        };
        Context cx = Context.enter();
        try {
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setOptimizationLevel(-1);
            RhinoModuleScriptProvider provider = new RhinoModuleScriptProvider(source, (text, name) -> {
                assertEquals(uri.toString(), name);
                assertTrue(closed[0]);
                return "exports.default = 'value';";
            });
            ModuleScript result = provider.getModuleScript(cx, "utils", null, null, null);
            assertEquals(uri, result.getUri());
            assertEquals(base, result.getBase());
            assertEquals(1, loads.get());
            assertSame(result.getScript(), provider.getModuleScript(cx, "utils", null, null, null)
                    .getScript());
            assertEquals(2, loads.get());
        } finally {
            Context.exit();
        }
    }

    @Test
    public void retainsOriginalModuleSyntaxErrorIfTransformationFails() throws Exception {
        Path root = temporary.newFolder("invalid modules").toPath();
        write(root.resolve("invalid.js"), "module.exports = ;");
        Context cx = Context.enter();
        try {
            cx.setLanguageVersion(Context.VERSION_ES6);
            RhinoModuleScriptProvider provider = new RhinoModuleScriptProvider(
                    new UrlModuleSourceProvider(Collections.singletonList(root.toUri()), null),
                    (source, name) -> { throw new IllegalArgumentException("Invalid source"); });
            try {
                provider.getModuleScript(cx, "invalid", null, null, null);
                fail("Invalid module compiled");
            } catch (EvaluatorException original) {
                assertTrue(original.sourceName().endsWith("invalid.js"));
                assertEquals(1, original.lineNumber());
                assertEquals(1, original.getSuppressed().length);
            }
            assertNull(provider.getModuleScript(cx, "absent", null, null, null));
        } finally {
            Context.exit();
        }
    }

    @Test
    public void requiredModulesSupportObjectAndMethodShorthand() throws Exception {
        Path root = temporary.newFolder("object methods").toPath();
        Files.write(root.resolve("utils.js"),
                "var drawMatches='path'; module.exports={drawMatches, get(){return this.drawMatches;}};"
                        .getBytes(StandardCharsets.UTF_8));
        Context cx = Context.enter();
        try {
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setOptimizationLevel(-1);
            Scriptable scope = cx.initStandardObjects();
            installRequire(cx, scope, root, RhinoModuleScriptProviderTest::unexpectedTransform);
            assertEquals("path", Context.toString(cx.evaluateString(scope,
                    "require('utils').get()", "test", 1, null)));
        } finally { Context.exit(); }
    }

    @Test
    public void transformedModulesUseNativeExportsAndResolveRelativeDependencies() throws Exception {
        Path root = temporary.newFolder("modern modules").toPath();
        Files.createDirectories(root.resolve("sub dir"));
        write(root.resolve("main.js"),
                "import { read } from './sub dir/read.js'; export default read();");
        write(root.resolve("sub dir/read.js"),
                "const value = require('./value'); export function read() { return value?.answer; }");
        write(root.resolve("sub dir/value.js"), "module.exports = { answer: 42, xml: <text/> };");
        AtomicInteger transforms = new AtomicInteger();
        Context cx = Context.enter();
        try {
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setOptimizationLevel(-1);
            Scriptable scope = cx.initStandardObjects();
            installRequire(cx, scope, root, (source, name) -> {
                transforms.incrementAndGet();
                if (name.endsWith("main.js")) {
                    return "exports.default = require('./sub dir/read.js').read();";
                }
                assertTrue(name.endsWith("read.js"));
                return "var value = require('./value'); exports.read = function() { return value.answer; };";
            });
            Object result = cx.evaluateString(scope, "require('main').default", "test", 1, null);
            assertEquals(42, (int) Context.toNumber(result));
            cx.evaluateString(scope, "require('main')", "test", 1, null);
            assertEquals(2, transforms.get());
        } finally {
            Context.exit();
        }
    }

    private static String unexpectedTransform(String source, String name) {
        throw new AssertionError("Modern transform was called for " + name);
    }

    private static void write(Path target, String source) throws Exception {
        Files.write(target, source.getBytes(StandardCharsets.UTF_8));
    }

    private static void installRequire(Context cx, Scriptable scope, Path root,
                                       RhinoModuleScriptProvider.SourceTransform transform) {
        ModuleSourceProvider source = new UrlModuleSourceProvider(Collections.singletonList(root.toUri()), null);
        new PathAwareRequire(cx, scope, new RhinoModuleScriptProvider(source, transform)).install(scope);
    }
}
