package com.stardust.autojs.components;

import org.junit.Test;
import static org.junit.Assert.*;

public class ComponentPluginAliasesTest {
    @Test public void builtInPackagesAndShortNamesResolveToTheSameFileComponent() {
        for (String id : new String[]{"ocr", "apkbuilder", "xiangqi"}) {
            String packageName = ComponentPluginAliases.packageForId(id);
            assertNotNull(packageName);
            assertEquals(id, ComponentPluginAliases.idForPackage(packageName));
            assertEquals(id, ComponentPluginAliases.idForPackage(id));
        }
    }

    @Test public void thirdPartyPackagesAreNotHijackedByPrefixOrSubstring() {
        for (String name : new String[]{null, "", "com.other.ocr", "com.hraps.ocr",
                "org.autojs.autojspro.plugin.mlkit.ocr", "com.jdkshen.xiangqi.plugin.extra"}) {
            assertNull(ComponentPluginAliases.idForPackage(name));
        }
        assertNull(ComponentPluginAliases.packageForId("other"));
    }

    @Test public void fileContextSdkVersionFloorsApplyToBothPublicNames() {
        assertEquals(4, ComponentPluginAliases.minimumFileContextSdkVersionCode("apkbuilder"));
        assertEquals(8, ComponentPluginAliases.minimumFileContextSdkVersionCode("xiangqi"));
        for (String name : new String[]{"apkbuilder", ComponentPluginAliases.APKBUILDER_PACKAGE}) {
            assertFalse(ComponentPluginAliases.supportsFileContextSdk(name, 3));
            assertTrue(ComponentPluginAliases.supportsFileContextSdk(name, 4));
            assertTrue(ComponentPluginAliases.supportsFileContextSdk(name, 5));
        }
        for (String name : new String[]{"xiangqi", ComponentPluginAliases.XIANGQI_PACKAGE}) {
            assertFalse(ComponentPluginAliases.supportsFileContextSdk(name, 7));
            assertTrue(ComponentPluginAliases.supportsFileContextSdk(name, 8));
            assertTrue(ComponentPluginAliases.supportsFileContextSdk(name, 9));
        }
    }

    @Test public void missingSdkVersionIsRejectedOnlyForDexSdkComponents() {
        assertFalse(ComponentPluginAliases.supportsFileContextSdk("apkbuilder", 0));
        assertFalse(ComponentPluginAliases.supportsFileContextSdk("xiangqi", 0));
        assertTrue(ComponentPluginAliases.supportsFileContextSdk("ocr", 0));
        assertTrue(ComponentPluginAliases.supportsFileContextSdk(ComponentPluginAliases.OCR_PACKAGE, 0));
        assertTrue(ComponentPluginAliases.supportsFileContextSdk("com.other.sdk", 0));
        assertTrue(ComponentPluginAliases.supportsFileContextSdk(null, 0));
    }
}
