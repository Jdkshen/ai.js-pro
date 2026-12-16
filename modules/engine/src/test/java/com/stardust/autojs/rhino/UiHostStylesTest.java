package com.stardust.autojs.rhino;

import org.junit.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class UiHostStylesTest {
    // Only the Android resource table is simulated. Rhino creates the real ProxyObject
    // through Packages in the production asset, including its __proxy__ getter.
    private static final String HOST =
            "var calls = [], host = Object.create(null);\n" +
            "host['Theme.Material3.Light'] = 0x7f130023;\n" +
            "var context = {\n" +
            "  getPackageName: function () { return 'com.jdkshen.aijspro'; },\n" +
            "  getResources: function () { return { getIdentifier: function (name, type, pkg) {\n" +
            "    if (type !== 'style' || pkg !== 'com.jdkshen.aijspro') throw Error('wrong resource lookup');\n" +
            "    calls.push(String(name)); return host[name] || 0;\n" +
            "  }}; }\n" +
            "};\n";

    private static String installFunction() throws IOException {
        String source = new String(Files.readAllBytes(Paths.get("src/main/assets/modules/__ui__.js")),
                StandardCharsets.UTF_8);
        int start = source.indexOf("function installHostStyles(");
        int end = source.indexOf("\n    }", start);
        assertTrue("installHostStyles missing from __ui__.js", start >= 0 && end > start);
        return source.substring(start, end + "\n    }".length());
    }

    private static void check(String project, String assertions, String expected) throws IOException {
        Context cx = Context.enter();
        try {
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setOptimizationLevel(-1);
            Scriptable scope = cx.initStandardObjects();
            Object proxy = cx.evaluateString(scope, HOST + installFunction() + "\nvar R = " + project
                    + ";\ninstallHostStyles(R); Object.getPrototypeOf(R.style);", "__ui__.js", 1, null);
            assertTrue("Expected the real Rhino style proxy", proxy instanceof ProxyObject);
            Object result = cx.evaluateString(scope, assertions, "style-test.js", 1, null);
            assertEquals(expected, Context.toString(result));
        } finally {
            Context.exit();
        }
    }

    @Test public void projectAndExplicitAliasesWinWithoutHostLookups() throws IOException {
        check("{style:{'Theme.Material3.Light':11,'MyTheme.Dark':22,'MyTheme_Dark':33}}",
                "[R.style['Theme.Material3.Light'], R.style.Theme_Material3_Light,"
                        + " R.style['MyTheme.Dark'], R.style.MyTheme_Dark, calls.length].join(',')",
                "11,11,22,33,0");
    }

    @Test public void hostOnlyMaterialStyleResolvesByBothNamesAndCachesReads() throws IOException {
        check("{}", "var initial = calls.length, id = host['Theme.Material3.Light'];"
                        + "var dotted = R.style['Theme.Material3.Light'], alias = R.style.Theme_Material3_Light;"
                        + "var after = calls.length;"
                        + "[initial, dotted === id, alias === id, R.style['Theme.Material3.Light'] === id,"
                        + " R.style.Theme_Material3_Light === id, calls.length === after].join(',')",
                "0,true,true,true,true,true");
    }

    @Test public void aliasWorksOnFirstReadAndHostCacheStaysOutOfProjectKeys() throws IOException {
        check("{style:{'MyTheme.Dark':42}}",
                "var id = R.style.Theme_Material3_Light;"
                        + "[id === host['Theme.Material3.Light'], R.style.MyTheme_Dark,"
                        + " Object.keys(R.style).sort().join('|')].join(',')",
                "true,42,MyTheme.Dark|MyTheme_Dark");
    }

    @Test public void legacyHintStyleFallsBackOnlyWhenMissing() throws IOException {
        check("{}", "host['TextAppearance.Design.Hint'] = 42;"
                        + "var first = R.style.hintAppearence, count = calls.length;"
                        + "[first, R.style.hintAppearence, calls.length === count, R.style.hintAppearance,"
                        + " R.style.otherHint === undefined].join(',')",
                "42,42,true,42,true");
        check("{style:{hintAppearence:71}}", "host.hintAppearance = 82;"
                        + "host['TextAppearance.Design.Hint'] = 42;"
                        + "[R.style.hintAppearence, R.style.hintAppearance, calls.length].join(',')",
                "71,82,1");
        check("{}", "R.style.hintAppearence === undefined", "true");
    }

    @Test public void missingAndInvalidNamesStayUndefinedAndObjectMethodsStillWork() throws IOException {
        check("{style:{}}",
                "var invalid = R.style['@style/Theme.Material3.Light'];"
                        + "var method = typeof R.style.hasOwnProperty, before = calls.length;"
                        + "[typeof invalid, method, before, typeof R.style.Missing,"
                        + " R.style.hasOwnProperty('Missing'), Object.keys(R.style).length].join(',')",
                "undefined,function,0,undefined,false,0");
    }
}
