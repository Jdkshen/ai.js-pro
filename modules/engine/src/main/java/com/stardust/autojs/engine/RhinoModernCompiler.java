package com.stardust.autojs.engine;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Lowers modern JavaScript for the E4X-capable Rhino runtime. */
public final class RhinoModernCompiler {
    // Unmodified @babel/standalone 7.29.0 npm asset. See the adjacent MIT license.
    static final String ASSET_PATH = "rhino-compiler/babel.min.js";
    private static final int MAX_CACHE_ENTRIES = 16;
    private static final int MAX_CACHE_ENTRY_CHARS = 256 * 1024;
    private static final long WORKER_STACK_BYTES = 4L * 1024 * 1024;
    private static final String CONSOLE_STUB =
            "var console = {log:function(){}, warn:function(){}, error:function(){}};\n";
    private static final String TRANSFORM =
            "function(source, name) {"
                    + "var result = Babel.transform(source, {"
                    + "filename: name, sourceType: 'unambiguous',"
                    + "configFile: false, babelrc: false, retainLines: true, comments: false,"
                    + "presets: [['env', {targets: {ie: '11'}, modules: 'commonjs', useBuiltIns: false}]],"
                    + "plugins: ['syntax-jsx', function() { return { pre: function(file) {"
                    + "file.metadata.rhinoModule = file.ast.program.sourceType === 'module';"
                    + "}}; }]"
                    + "});"
                    + "return { code: result.code, module: result.metadata.rhinoModule };"
                    + "}";

    private static final Map<String, Result> CACHE = new LinkedHashMap<String, Result>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };

    // Rhino contexts are thread-bound. Keep compiler objects off script threads, and let the
    // compiler realm be collected when its worker has been idle for one minute.
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(
            0, 1, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
                // Leave room for QuickJS's own stack limit plus the JNI frames on Android.
                Thread thread = new Thread(null, task, "Rhino source compiler", WORKER_STACK_BYTES);
                thread.setDaemon(true);
                return thread;
            });
    private static final ThreadLocal<Realm> REALM = new ThreadLocal<>();
    private static final ThreadLocal<String> NATIVE_ASSET = new ThreadLocal<>();
    private static boolean nativeUnavailable; // Accessed only on the compiler worker.
    private static final ContextFactory CONTEXTS = new ContextFactory() {
        @Override
        protected Context makeContext() {
            Context context = super.makeContext();
            context.setLanguageVersion(Context.VERSION_ES6);
            context.setOptimizationLevel(-1);
            context.setClassShutter(className -> false);
            return context;
        }
    };

    private RhinoModernCompiler() {}

    public static Result transform(android.content.Context androidContext, String source, String sourceName) {
        AssetReader asset = () -> new InputStreamReader(
                androidContext.getAssets().open(ASSET_PATH), StandardCharsets.UTF_8);
        return transform(source, sourceName, (text, name) -> {
            if (!nativeUnavailable) {
                try {
                    return compileWithQuickJs(asset, text, name);
                } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
                    // Some packaging templates and ABIs omit QuickJS.
                    nativeUnavailable = true;
                    NATIVE_ASSET.remove();
                } catch (QuickJsException limited) {
                    // A deeply nested script can exceed the compiler sandbox's native limits.
                    String error = limited.getMessage();
                    if (error == null || (!error.contains("Maximum call stack size exceeded")
                            && !error.contains("out of memory"))) throw limited;
                }
            }
            return CONTEXTS.call(context -> compileWithRhino(context, asset, text, name));
        });
    }

    static Result transform(String source, String sourceName, AssetReader assetReader) {
        return transform(source, sourceName, (text, name) ->
                CONTEXTS.call(context -> compileWithRhino(context, assetReader, text, name)));
    }

    private static Result transform(String source, String sourceName, SourceCompiler compiler) {
        Objects.requireNonNull(source);
        Result cached = cached(source);
        if (cached != null) {
            return cached;
        }
        String name = sourceName == null || sourceName.isEmpty() ? "script.js" : sourceName;
        Future<Result> pending = WORKER.submit(() -> {
            // Another script may have compiled this source while the request was queued.
            Result ready = cached(source);
            if (ready != null) {
                return ready;
            }
            Result result = compiler.compile(source, name);
            if ((long) source.length() + result.code.length() <= MAX_CACHE_ENTRY_CHARS) {
                synchronized (CACHE) {
                    CACHE.put(source, result);
                }
            }
            return result;
        });
        try {
            return pending.get();
        } catch (InterruptedException error) {
            pending.cancel(false);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Rhino 源码转换已中断", error);
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw new IllegalStateException("Rhino 源码转换失败", cause);
        }
    }

    private static Result cached(String source) {
        synchronized (CACHE) {
            return CACHE.get(source);
        }
    }

    private static Result compileWithQuickJs(AssetReader assetReader, String source, String sourceName) {
        String babel = NATIVE_ASSET.get();
        if (babel == null) {
            try (Reader reader = assetReader.open()) {
                StringBuilder script = new StringBuilder(CONSOLE_STUB);
                char[] buffer = new char[8192];
                int read;
                while ((read = reader.read(buffer)) != -1) {
                    script.append(buffer, 0, read);
                }
                babel = script.toString();
                NATIVE_ASSET.set(babel);
            } catch (IOException error) {
                throw new IllegalStateException("Rhino 源码转换器资源无法读取", error);
            }
        }
        String[] output = QuickJsNativeBridge.transformRhinoSource(babel, TRANSFORM, source, sourceName);
        return new Result(output[0], "true".equals(output[1]));
    }

    private static Result compileWithRhino(Context context, AssetReader assetReader, String source, String sourceName) {
        try {
            Realm realm = REALM.get();
            if (realm == null) {
                ScriptableObject scope = context.initSafeStandardObjects();
                context.evaluateString(scope, CONSOLE_STUB,
                        "rhino-compiler-console.js", 1, null);
                try (Reader reader = assetReader.open()) {
                    context.evaluateReader(scope, reader, ASSET_PATH, 1, null);
                }
                realm = new Realm(scope, context.compileFunction(scope, TRANSFORM,
                        "rhino-compiler-transform.js", 1, null));
                REALM.set(realm);
            }
            Scriptable output = (Scriptable) realm.transform.call(context, realm.scope, realm.scope,
                    new Object[]{source, sourceName});
            return new Result(Context.toString(ScriptableObject.getProperty(output, "code")),
                    Context.toBoolean(ScriptableObject.getProperty(output, "module")));
        } catch (IOException error) {
            throw new IllegalStateException("Rhino 源码转换器资源无法读取", error);
        } catch (RhinoException error) {
            throw new IllegalArgumentException(error.details(), error);
        }
    }

    @FunctionalInterface
    interface AssetReader {
        Reader open() throws IOException;
    }

    private interface SourceCompiler {
        Result compile(String source, String sourceName);
    }

    private static final class Realm {
        final ScriptableObject scope;
        final Function transform;

        Realm(ScriptableObject scope, Function transform) {
            this.scope = scope;
            this.transform = transform;
        }
    }

    public static final class Result {
        public final String code;
        public final boolean module;

        private Result(String code, boolean module) {
            this.code = code;
            this.module = module;
        }
    }
}
