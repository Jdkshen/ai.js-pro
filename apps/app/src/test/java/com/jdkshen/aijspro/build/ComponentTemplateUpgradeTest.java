package com.jdkshen.aijspro.build;

import org.junit.Test;
import static org.junit.Assert.*;

public class ComponentTemplateUpgradeTest {
    @Test public void oldTemplateCannotHideTheHostsCurrentBundledRuntime() {
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(0));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(3));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(4));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(5));
        assertTrue(ApkBuilderPluginHelper.isCompatibleComponentTemplate(6));
        assertTrue(ApkBuilderPluginHelper.isCompatibleComponentTemplate(7));
    }
}
