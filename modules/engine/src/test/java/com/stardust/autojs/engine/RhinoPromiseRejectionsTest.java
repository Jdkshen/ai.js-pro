package com.stardust.autojs.engine;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.JavaScriptException;
import org.mozilla.javascript.ScriptableObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.*;

public class RhinoPromiseRejectionsTest {
    private Context context;
    private ScriptableObject scope;

    private static Path asset(String file) {
        Path path = Paths.get("src/main/assets").resolve(file);
        return Files.isRegularFile(path) ? path : Paths.get("modules/engine").resolve(path);
    }

    @Before public void enter() throws IOException {
        context = Context.enter();
        context.setLanguageVersion(Context.VERSION_ES6);
        context.setOptimizationLevel(-1);
        scope = context.initStandardObjects();
        // init.js installs this module over Rhino's built-in Promise. Its scheduler
        // uses a timer, so the test needs a queue in addition to native microtasks.
        run("var timers=[], errors=[], module={exports:{}}, exports=module.exports;" +
                "var runtime={console:{error:function(message){errors.push(message);}}};" +
                "function setTimeout(callback){ timers.push(callback); }" +
                "function drain(){ while(timers.length) timers.shift()(); }");
        String module = new String(Files.readAllBytes(asset("modules/promise.js")), StandardCharsets.UTF_8);
        context.evaluateString(scope, module, "promise.js", 1, null);
        run("this.Promise = module.exports;");
    }

    @After public void leave() {
        Context.exit();
    }

    private String run(String code) {
        Object result = context.executeScriptWithContinuations(
                context.compileString(code, "entry.js", 1, null), scope);
        context.processMicrotasks();
        return Context.toString(result);
    }

    @Test public void waitsForSameTurnHandlersAndReportsOnlyOnce() {
        assertEquals("0", run("Promise.reject('caught').catch(function() {});" +
                "var p = Promise.reject('same-turn');" +
                "Promise.resolve().then(function(){ p.catch(function(){}); });" +
                "Promise.resolve().then(function(){ throw new Error('async failed'); });" +
                "errors.length;"));
        assertEquals("1", run("drain(); drain(); errors.length;"));
        String error = run("errors[0];");
        assertTrue(error, error.contains("async failed"));
        assertTrue(error, error.contains("entry.js"));
    }

    @Test public void promiseCombinatorsAndAdoptionDoNotMisreport() {
        assertEquals("", run("function caught(){};" +
                "Promise.all([Promise.reject('all')]).catch(caught);" +
                "Promise.race([Promise.reject('race')]).catch(caught);" +
                "Promise.resolve().then(function(){return Promise.reject('adopt');}).catch(caught);" +
                "var reject; new Promise(function(_,r){reject=r;}).catch(caught); reject('early');" +
                "drain(); errors.join();"));
    }

    @Test public void handlesRejectionInsideTimersAndPreservesDistinctFailures() {
        assertEquals("3", run("setTimeout(function(){Promise.reject(null); Promise.reject(null);" +
                "Promise.reject({toString:function(){return 'original';}," +
                " get stack(){throw Error('secondary');}});}); drain(); errors.length;"));
        assertTrue(run("errors.join();").contains("original"));
    }

    @Test public void loweredAsyncFunctionUsesTheInstalledPromise() {
        RhinoModernCompiler.Result result = RhinoModernCompiler.transform(
                "async function fail(){ await 1; throw new Error('after await'); }\n" +
                        "var task = fail(); fail().catch(function(){});", "entry.js",
                () -> Files.newBufferedReader(asset(RhinoModernCompiler.ASSET_PATH)));
        run(result.code);
        assertEquals("true", run("task instanceof Promise;"));
        assertEquals("1", run("drain(); errors.length;"));
        assertTrue(run("errors[0];").contains("after await"));
    }

    @Test public void synchronousFailureStillPropagates() {
        try {
            run("throw new Error('sync failed');");
            fail("expected script exception");
        } catch (JavaScriptException error) {
            assertTrue(error.getMessage().contains("sync failed"));
        }
        assertEquals("0", run("errors.length;"));
    }
}
