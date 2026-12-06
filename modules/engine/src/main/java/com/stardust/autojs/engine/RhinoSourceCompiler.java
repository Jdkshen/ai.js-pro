package com.stardust.autojs.engine;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.EvaluatorException;
import org.mozilla.javascript.Script;

/** Compiles Rhino entry source without changing engines or evaluating user code. */
public final class RhinoSourceCompiler {
    private RhinoSourceCompiler() {}

    public static Result compile(Context context, android.content.Context androidContext,
                                 String source, String name, String prelude) {
        String legacy = RhinoSyntaxPreprocessor.apply(source);
        try {
            return new Result(context.compileString(prelude + legacy, name, 1, null),
                    !legacy.equals(source));
        } catch (EvaluatorException original) {
            // Local JVM callers can check the original parser without Android resources.
            if (androidContext == null) throw original;
            String code;
            try {
                RhinoModernCompiler.Result modern = RhinoModernCompiler.transform(androidContext, source, name);
                code = modern.module ? wrapMainModule(modern.code) : modern.code;
            } catch (RuntimeException transformFailure) {
                original.addSuppressed(transformFailure);
                throw original;
            }
            try {
                return new Result(context.compileString(prelude + code, name, 1, null), true);
            } catch (EvaluatorException transformedError) {
                original.addSuppressed(transformedError);
                throw original;
            }
        }
    }

    /** The entry has a project-relative require but no CommonJS exports object of its own. */
    public static String wrapMainModule(String code) {
        return "(function (exports) { (function (module, exports) {" + code
                + "\n}).call(void 0, {exports: exports}, exports); })({});";
    }

    public static final class Result {
        public final Script script;
        public final boolean preprocessed;

        private Result(Script script, boolean preprocessed) {
            this.script = script;
            this.preprocessed = preprocessed;
        }
    }
}
