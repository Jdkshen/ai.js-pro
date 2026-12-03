package com.stardust.autojs.components;

import org.junit.Test;
import java.io.File;
import java.nio.file.Files;
import java.util.Collection;
import static org.junit.Assert.*;

public class ComponentNativeLookupTest {
    private static class DeclaringBase extends ClassLoader {
        File directory;
        private void addNativePath(Collection<String> paths) { directory=new File(paths.iterator().next()); }
        @Override public String findLibrary(String name) {
            return directory==null ? null : new File(directory,System.mapLibraryName(name)).getAbsolutePath();
        }
    }
    public static final class InheritedLoader extends DeclaringBase { }
    public static final class VendorLoader extends ClassLoader {
        File directory;
        boolean ignored;
        public void addNativePath(Collection<String> paths) { if (!ignored) directory = new File(paths.iterator().next()); }
        @Override public String findLibrary(String name) {
            return directory == null ? null : new File(directory, System.mapLibraryName(name)).getAbsolutePath();
        }
    }

    @Test public void sdkShortNameResolvesToTheVerifiedFileComponent() throws Exception {
        File directory = Files.createTempDirectory("mlkit-native").toFile();
        File library = new File(directory, System.mapLibraryName("mlkit_google_ocr_pipeline"));
        assertTrue(library.createNewFile());
        try {
            VendorLoader sdk = new VendorLoader();
            assertNull(sdk.findLibrary("mlkit_google_ocr_pipeline"));
            ComponentRuntime.ensureNativeLookup(sdk, directory, "mlkit_google_ocr_pipeline");
            assertEquals(library.getCanonicalPath(), sdk.findLibrary("mlkit_google_ocr_pipeline"));
        } finally { library.delete(); directory.delete(); }
    }

    @Test public void refusedSearchPathIsAnErrorRatherThanFakeReadiness() throws Exception {
        File directory = Files.createTempDirectory("mlkit-native-refused").toFile();
        File library = new File(directory, System.mapLibraryName("mlkit_google_ocr_pipeline"));
        assertTrue(library.createNewFile());
        try {
            VendorLoader sdk = new VendorLoader(); sdk.ignored = true;
            try { ComponentRuntime.ensureNativeLookup(sdk, directory, "mlkit_google_ocr_pipeline"); fail("unresolved SDK library must fail"); }
            catch (java.io.IOException expected) { assertTrue(expected.getMessage().contains("findLibrary")); }
        } finally { library.delete(); directory.delete(); }
    }

    @Test public void anOlderResolvedSdkPathRequiresProcessRestart() throws Exception {
        File directory = Files.createTempDirectory("mlkit-native-new").toFile();
        File library = new File(directory, System.mapLibraryName("mlkit_google_ocr_pipeline"));
        assertTrue(library.createNewFile());
        try {
            VendorLoader sdk = new VendorLoader(); sdk.directory = new File(directory,"old-version");
            try { ComponentRuntime.ensureNativeLookup(sdk,directory,"mlkit_google_ocr_pipeline"); fail("old SDK lookup must not silently win"); }
            catch (ComponentException expected) { assertEquals("COMPONENT_RESTART_REQUIRED",expected.code); }
        } finally { library.delete(); directory.delete(); }
    }

    @Test public void declaredBaseLookupWorksWhenInheritedPublicDiscoveryCannotSeeTheMethod() throws Exception {
        File directory=Files.createTempDirectory("mlkit-native-inherited").toFile();
        File library=new File(directory,System.mapLibraryName("mlkit_google_ocr_pipeline"));
        assertTrue(library.createNewFile());
        try {
            InheritedLoader sdk=new InheritedLoader();
            try { sdk.getClass().getMethod("addNativePath",Collection.class); fail("fixture must hide inherited public discovery"); }
            catch(NoSuchMethodException expected) { }
            ComponentRuntime.ensureNativeLookup(sdk,directory,"mlkit_google_ocr_pipeline");
            assertEquals(library.getCanonicalPath(),sdk.findLibrary("mlkit_google_ocr_pipeline"));
        } finally { library.delete(); directory.delete(); }
    }
}
