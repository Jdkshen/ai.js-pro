package com.jdkshen.xiangqi.plugin;

/** Selection is independent of Android APIs so failure paths can be tested. */
final class NativeLibraryLoader {
    interface Access {
        void load(String name);
        boolean supportsDotprod();
        int apiRevision();
        String compiledVariant();
    }
    static final class Result {
        final boolean loaded, dotprodSupported, restartRequired;
        final String library, variant, error, warning;
        Result(boolean loaded, boolean dotprod, boolean restart, String library,
               String variant, String error, String warning) {
            this.loaded = loaded; this.dotprodSupported = dotprod; this.restartRequired = restart;
            this.library = library; this.variant = variant; this.error = error; this.warning = warning;
        }
    }
    static Result load(Access access) {
        boolean dotprod = false;
        String warning = "";
        try { access.load("xiangqi_cpu"); dotprod = access.supportsDotprod(); }
        catch (Throwable failure) { warning = "CPU probe unavailable: " + failure; }
        String library = dotprod ? "xiangqi_engine_dotprod" : "xiangqi_engine";
        try { access.load(library); }
        catch (Throwable failure) {
            if (!dotprod) return new Result(false, false, false, library, "unavailable", failure.toString(), warning);
            warning = "dotprod load failed; using baseline: " + failure;
            library = "xiangqi_engine";
            try { access.load(library); }
            catch (Throwable baseline) {
                return new Result(false, true, false, library, "unavailable", baseline.toString(), warning);
            }
        }
        // Do not load a second engine after a successful load with missing entry
        // points: a host may have cached an older JNI library. Require a restart.
        try {
            int revision = access.apiRevision();
            String variant = access.compiledVariant();
            String expected = library.endsWith("_dotprod") ? "armv8-dotprod" : "armv8-neon";
            if (revision != 4 || !expected.equals(variant))
                throw new IllegalStateException("cached/incompatible JNI: revision=" + revision + ", variant=" + variant);
            return new Result(true, dotprod, false, library, variant, "", warning);
        } catch (Throwable failure) {
            return new Result(false, dotprod, true, library, "unavailable", "Restart AI.js Pro: " + failure, warning);
        }
    }
    private NativeLibraryLoader() { }
}
