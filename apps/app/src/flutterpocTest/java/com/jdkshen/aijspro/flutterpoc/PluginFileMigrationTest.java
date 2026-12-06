package com.jdkshen.aijspro.flutterpoc;

import org.junit.Test;
import static org.junit.Assert.*;

public class PluginFileMigrationTest {
    @Test public void builtinsCannotBeReintroducedByOldCatalogsOrAliases() {
        for (String[] names : new String[][] {
                {"ocr", "org.autojs.autojspro.plugin.ocr"},
                {"apkbuilder", "com.jdkshen.apkbuilder.plugin"},
                {"xiangqi", "com.jdkshen.xiangqi.plugin"}}) {
            assertTrue(PluginBridge.isFileOnlyComponent(names[0], null));
            assertTrue(PluginBridge.isFileOnlyComponent(names[1], null));
            assertTrue(PluginBridge.isFileOnlyComponent("custom-catalog-id", names[1]));
        }
    }
    @Test public void unrelatedApkPluginsKeepTheirExistingInstallPath() {
        assertFalse(PluginBridge.isFileOnlyComponent("third-party", "org.example.plugin"));
        assertFalse(PluginBridge.isFileOnlyComponent(null, null));
        assertFalse(PluginBridge.isFileOnlyComponent("", ""));
    }
}
