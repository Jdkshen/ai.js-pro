package com.stardust.autojs.engine;

import org.junit.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.Script;
import org.mozilla.javascript.ScriptableObject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class RhinoModernCompilerTest {
    @Test
    public void lowersClassesParametersSpreadAndIterationInTheBundledRhino() {
        RhinoModernCompiler.Result result = compile("class Base { constructor(n = 2) { this.n = n; } }\n"
                + "class Child extends Base { value() { return this.n + 1; } }\n"
                + "const values = [...[new Child().value()], 4];\n"
                + "const data = {...{ sum: 1 }};\n"
                + "for (const value of values) { data.sum += value; }\n"
                + "var answer = data.sum + Math.max(...values);");
        assertFalse(result.module);
        assertEquals("12", execute(result, ""));
    }

    @Test
    public void preservesStandardUiLiteralsWhileLoweringAsyncFunctions() {
        RhinoModernCompiler.Result result = compile("var answer;\n"
                + "async function render() {\n"
                + "    const title = await Promise.resolve('ready');\n"
                + "    return <vertical><text>{title}</text></vertical>.text.toString();\n"
                + "}\n"
                + "render().then(value => { answer = value; });");
        assertFalse(result.module);
        assertEquals("ready", execute(result, ""));
    }

    @Test
    public void identifiesModulesAndEmitsCommonJsForRhinoRequire() {
        String source = "import {value} from './dependency';\n"
                + "export default class Entry { get() { return value + 3; } }\n"
                + "var answer = new Entry().get();";
        RhinoModernCompiler.Result result = compile(source);
        assertTrue(result.module);
        assertEquals("8", execute(result,
                "var exports = {}; function require(id) { return {value: id === './dependency' ? 5 : 0}; }"));
        assertSame(result, compile(source));
    }

    @Test
    public void retainsDiagnosticLineNumbersWithoutExecutingSource() {
        RhinoModernCompiler.Result result = compile("class Scene {}\n\n"
                + "const name = 'play';\nthrow new Error(name);");
        assertTrue(result.code.split("\n", -1)[3].contains("throw new Error(name)"));
    }

    private static RhinoModernCompiler.Result compile(String source) {
        return RhinoModernCompiler.transform(source, "scenario.js", () -> {
            Path asset = Paths.get("src", "main", "assets", RhinoModernCompiler.ASSET_PATH);
            if (!Files.isRegularFile(asset)) {
                asset = Paths.get("modules", "engine").resolve(asset);
            }
            return Files.newBufferedReader(asset);
        });
    }

    private static String execute(RhinoModernCompiler.Result result, String prelude) {
        return new ContextFactory().call(context -> {
            context.setLanguageVersion(Context.VERSION_ES6);
            context.setOptimizationLevel(-1);
            ScriptableObject scope = context.initSafeStandardObjects();
            context.evaluateString(scope, prelude, "prelude.js", 1, null);
            Script script = context.compileString(result.code, "scenario.js", 1, null);
            context.executeScriptWithContinuations(script, scope);
            context.processMicrotasks();
            return Context.toString(ScriptableObject.getProperty(scope, "answer"));
        });
    }
}
