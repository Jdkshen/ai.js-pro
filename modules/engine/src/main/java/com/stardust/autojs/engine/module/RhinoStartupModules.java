package com.stardust.autojs.engine.module;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.commonjs.module.ModuleScript;
import org.mozilla.javascript.commonjs.module.ModuleScriptProvider;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.regex.Pattern;

/**
 * Share only the compiled, scope-free scripts loaded by APK init.js. Each engine
 * still runs every module through its own Require, with new exports and globals.
 * The wrapper stops looking at this cache before user code runs.
 */
public final class RhinoStartupModules implements ModuleScriptProvider {
    private static final Pattern SIMPLE = Pattern.compile("[a-zA-Z0-9_-]+(?:\\.js)?");
    private static final URI BASE = URI.create("file:///android_asset/modules");
    private static final URI ROOT = URI.create("file:///android_asset/modules/");
    private static final Map<Object, Map<String, ModuleScript>> BUNDLES = new WeakHashMap<>();
    private final ModuleScriptProvider delegate;
    private volatile Map<String, ModuleScript> startup;

    public RhinoStartupModules(ModuleScriptProvider delegate, Object assets) {
        this.delegate = delegate;
        synchronized (BUNDLES) {
            startup = BUNDLES.computeIfAbsent(assets, ignored -> new HashMap<>());
        }
    }

    public void finishStartup() {
        startup = null;
    }

    @Override
    public ModuleScript getModuleScript(Context cx, String id, URI uri, URI base,
                                        Scriptable paths) throws Exception {
        Map<String, ModuleScript> scripts = startup;
        if (scripts == null || uri != null || base != null || paths != null || id == null
                || cx.getDebugger() != null || !cx.isGeneratingSource()
                || cx.getOptimizationLevel() != -1
                || cx.getLanguageVersion() != Context.VERSION_ES6 || !SIMPLE.matcher(id).matches()) {
            return delegate.getModuleScript(cx, id, uri, base, paths);
        }
        String key = cx.isGeneratingDebug() ? "debug:" + id : id;
        synchronized (scripts) {
            ModuleScript cached = scripts.get(key);
            if (cached != null) return cached;
        }
        // Don't hold a lock during I/O or compilation. In particular, the UI
        // engine must not block on a background engine starting concurrently.
        ModuleScript result = delegate.getModuleScript(cx, id, null, null, null);
        if (result != null && BASE.equals(result.getBase())
                && ROOT.resolve(id.endsWith(".js") ? id : id + ".js").equals(result.getUri())) {
            synchronized (scripts) {
                if (scripts.size() < 80) scripts.put(key, result);
            }
        }
        return result;
    }
}
