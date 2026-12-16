package com.jdkshen.aijspro.build;

import org.junit.Test;
import static org.junit.Assert.*;

public class ComponentTemplateUpgradeTest {
    @Test public void oldTemplateCannotHideTheHostsOpenCv5Runtime() {
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(0));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(3));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(4));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(5));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(6));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(19));
        assertTrue(ApkBuilderPluginHelper.isCompatibleComponentTemplate(20));
        assertTrue(ApkBuilderPluginHelper.isCompatibleComponentTemplate(21));
    }
}
