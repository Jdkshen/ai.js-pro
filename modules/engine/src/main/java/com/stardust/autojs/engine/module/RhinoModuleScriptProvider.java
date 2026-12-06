package com.stardust.autojs.engine.module;

import com.stardust.autojs.engine.RhinoModernCompiler;
import com.stardust.autojs.engine.RhinoSyntaxPreprocessor;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.EvaluatorException;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.commonjs.module.ModuleScript;
import org.mozilla.javascript.commonjs.module.provider.ModuleSource;
import org.mozilla.javascript.commonjs.module.provider.ModuleSourceProvider;
import org.mozilla.javascript.commonjs.module.provider.SoftCachingModuleScriptProvider;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Objects;

/** Extends Rhino's cache with syntax retries that reuse the original module source. */
public final class RhinoModuleScriptProvider extends SoftCachingModuleScriptProvider {
    private static final long serialVersionUID = 1L;

    interface SourceTransform {
        String transform(String source, String sourceName);
    }

    private final ReplayableSourceProvider sources;
    private final SourceTransform modernTransform;

    public RhinoModuleScriptProvider(ModuleSourceProvider sources, android.content.Context context) {
        this(sources, (source, sourceName) ->
                RhinoModernCompiler.transform(context, source, sourceName).code);
    }

    RhinoModuleScriptProvider(ModuleSourceProvider sources, SourceTransform modernTransform) {
        this(new ReplayableSourceProvider(sources), modernTransform);
    }

    private RhinoModuleScriptProvider(ReplayableSourceProvider sources, SourceTransform modernTransform) {
        super(sources);
        this.sources = sources;
        this.modernTransform = modernTransform;
    }

    @Override
    public ModuleScript getModuleScript(Context context, String moduleId, URI uri, URI base,
                                        Scriptable paths) throws Exception {
        Load previous = sources.activeLoad.get();
        Load load = new Load();
        sources.activeLoad.set(load);
        try {
            return super.getModuleScript(context, moduleId, uri, base, paths);
        } catch (EvaluatorException originalError) {
            if (load.source == null) throw originalError;

            String legacyCode = RhinoSyntaxPreprocessor.apply(load.originalCode);
            if (!legacyCode.equals(load.originalCode)) {
                load.retryCode = legacyCode;
                try {
                    return super.getModuleScript(context, moduleId, uri, base, paths);
                } catch (EvaluatorException legacyError) {
                    originalError.addSuppressed(legacyError);
                }
            }

            try {
                load.retryCode = modernTransform.transform(load.originalCode,
                        load.source.getUri().toString());
            } catch (RuntimeException transformError) {
                originalError.addSuppressed(transformError);
                throw originalError;
            }
            if (load.retryCode.equals(load.originalCode) || load.retryCode.equals(legacyCode)) {
                throw originalError;
            }
            return super.getModuleScript(context, moduleId, uri, base, paths);
        } finally {
            if (previous == null) sources.activeLoad.remove();
            else sources.activeLoad.set(previous);
        }
    }

    private static final class ReplayableSourceProvider implements ModuleSourceProvider {
        private final ModuleSourceProvider delegate;
        private final ThreadLocal<Load> activeLoad = new ThreadLocal<>();

        ReplayableSourceProvider(ModuleSourceProvider delegate) {
            this.delegate = delegate;
        }

        @Override
        public ModuleSource loadSource(String moduleId, Scriptable paths, Object validator)
                throws IOException, URISyntaxException {
            Load load = activeLoad.get();
            if (load.retryCode != null) return load.replay(validator);
            return load.capture(delegate.loadSource(moduleId, paths, validator), validator);
        }

        @Override
        public ModuleSource loadSource(URI uri, URI base, Object validator)
                throws IOException, URISyntaxException {
            Load load = activeLoad.get();
            if (load.retryCode != null) return load.replay(validator);
            return load.capture(delegate.loadSource(uri, base, validator), validator);
        }
    }

    private static final class Load {
        private ModuleSource source;
        private Object originalValidator;
        private String originalCode;
        private String retryCode;

        ModuleSource capture(ModuleSource loaded, Object validator) throws IOException {
            if (loaded == null || loaded == ModuleSourceProvider.NOT_MODIFIED) return loaded;
            StringBuilder text = new StringBuilder();
            try (Reader reader = loaded.getReader()) {
                char[] buffer = new char[4096];
                int count;
                while ((count = reader.read(buffer)) != -1) {
                    text.append(buffer, 0, count);
                }
            }
            source = loaded;
            originalValidator = validator;
            originalCode = text.toString();
            return withCode(originalCode);
        }

        ModuleSource replay(Object validator) {
            // If another caller cached a newer source, let Rhino return it.
            if (validator != null && !Objects.equals(validator, originalValidator)) {
                return ModuleSourceProvider.NOT_MODIFIED;
            }
            return withCode(retryCode);
        }

        private ModuleSource withCode(String code) {
            return new ModuleSource(new StringReader(code), source.getSecurityDomain(),
                    source.getUri(), source.getBase(), source.getValidator());
        }
    }
}
