package com.jdkshen.xiangqi.plugin;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class NativeLibraryLoaderTest {
    private static final class Fake implements NativeLibraryLoader.Access {
        final List<String> loads = new ArrayList<>();
        final Set<String> failures = new HashSet<>();
        boolean dotprod; int revision = 4; String engine;
        public void load(String name) {
            loads.add(name);
            if (failures.contains(name)) throw new UnsatisfiedLinkError(name);
            if (!name.equals("xiangqi_cpu")) engine = name;
        }
        public boolean supportsDotprod() { return dotprod; }
        public int apiRevision() { return revision; }
        public String compiledVariant() { return engine.endsWith("_dotprod") ? "armv8-dotprod" : "armv8-neon"; }
    }
    @Test public void unsupportedCpuNeverLoadsOptimizedLibrary() {
        Fake f = new Fake(); NativeLibraryLoader.Result r = NativeLibraryLoader.load(f);
        assertTrue(r.loaded); assertEquals("armv8-neon", r.variant);
        assertEquals(Arrays.asList("xiangqi_cpu", "xiangqi_engine"), f.loads);
    }
    @Test public void supportedCpuSelectsDotprod() {
        Fake f = new Fake(); f.dotprod = true; NativeLibraryLoader.Result r = NativeLibraryLoader.load(f);
        assertTrue(r.loaded); assertEquals("armv8-dotprod", r.variant);
        assertEquals(Arrays.asList("xiangqi_cpu", "xiangqi_engine_dotprod"), f.loads);
    }
    @Test public void failedProbeUsesBaseline() {
        Fake f = new Fake(); f.failures.add("xiangqi_cpu"); NativeLibraryLoader.Result r = NativeLibraryLoader.load(f);
        assertTrue(r.loaded); assertEquals("armv8-neon", r.variant); assertFalse(r.warning.isEmpty());
    }
    @Test public void missingOptimizedLibraryFallsBack() {
        Fake f = new Fake(); f.dotprod = true; f.failures.add("xiangqi_engine_dotprod");
        NativeLibraryLoader.Result r = NativeLibraryLoader.load(f);
        assertTrue(r.loaded); assertTrue(r.dotprodSupported); assertEquals("armv8-neon", r.variant);
        assertTrue(r.warning.contains("using baseline"));
    }
    @Test public void missingBothLibrariesReportsFailure() {
        Fake f = new Fake(); f.dotprod = true;
        f.failures.addAll(Arrays.asList("xiangqi_engine_dotprod", "xiangqi_engine"));
        NativeLibraryLoader.Result r = NativeLibraryLoader.load(f);
        assertFalse(r.loaded); assertFalse(r.error.isEmpty());
    }
    @Test public void cachedOldRevisionRequiresRestartWithoutLoadingSecondEngine() {
        Fake f = new Fake(); f.dotprod = true; f.revision = 2;
        NativeLibraryLoader.Result r = NativeLibraryLoader.load(f);
        assertFalse(r.loaded); assertTrue(r.restartRequired);
        assertFalse(f.loads.contains("xiangqi_engine"));
    }
}
