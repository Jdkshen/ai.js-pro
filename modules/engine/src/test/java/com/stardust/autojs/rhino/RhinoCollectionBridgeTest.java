package com.stardust.autojs.rhino;

import com.stardust.automator.UiObject;
import com.stardust.automator.UiObjectCollection;

import org.junit.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.WrapFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

public class RhinoCollectionBridgeTest {
    @Test
    public void convertsEmptyCollectionAndPreservesItsJavaClass() throws IOException {
        withCollection(UiObjectCollection.Companion.getEMPTY(), (context, scope) -> {
            assertEquals("0,0,true,false", Context.toString(evaluate(context, scope,
                    "var size = result.size; [result.length, size(), result.empty(), result.nonEmpty()].join(',')")));
            assertEquals(UiObjectCollection.class.getName(), Context.toString(evaluate(context, scope,
                    "result['class'].getName()")));
        });
    }

    @Test
    public void copiesNodesAndKeepsDetachedCollectionMethodsBound() throws IOException {
        // The collection only reads the object reference. No Android node APIs are needed.
        UiObject node = new UiObject(null);
        UiObjectCollection collection = UiObjectCollection.Companion.of(Collections.singletonList(node));
        withCollection(collection, (context, scope) -> {
            assertEquals("1,1,false,true", Context.toString(evaluate(context, scope,
                    "var size = result.size; [result.length, size(), result.empty(), result.nonEmpty()].join(',')")));
            assertSame(node, Context.jsToJava(evaluate(context, scope, "result[0]"), UiObject.class));
            assertSame(node, Context.jsToJava(evaluate(context, scope, "var get = result.get; get(0)"), UiObject.class));
        });
    }

    private static void withCollection(UiObjectCollection collection, Check check) throws IOException {
        String bridge = new String(Files.readAllBytes(Paths.get("src/main/assets/modules/__bridges__.js")),
                StandardCharsets.UTF_8);
        Context context = Context.enter();
        try {
            context.setLanguageVersion(Context.VERSION_ES6);
            context.setOptimizationLevel(-1);
            context.setWrapFactory(new WrapFactory() {
                @Override
                public Object wrap(Context cx, Scriptable scope, Object value, Class<?> staticType) {
                    if (value instanceof Class<?>) return new AijsNativeJavaClass(scope, (Class<?>) value);
                    return super.wrap(cx, scope, value, staticType);
                }
            });
            Scriptable scope = context.initStandardObjects();
            ScriptableObject.putProperty(scope, "nodes", Context.javaToJS(collection, scope));
            evaluate(context, scope, "var module = {};");
            context.evaluateString(scope, bridge, "__bridges__.js", 1, null);
            evaluate(context, scope, "var result = module.exports.asArray(nodes);");
            check.run(context, scope);
        } finally {
            Context.exit();
        }
    }

    private static Object evaluate(Context context, Scriptable scope, String source) {
        return context.evaluateString(scope, source, "collection-bridge-test.js", 1, null);
    }

    private interface Check {
        void run(Context context, Scriptable scope);
    }
}
