package com.jdkshen.aijspro.build;

import org.junit.Test;
import static org.junit.Assert.*;

public class ComponentTemplateUpgradeTest {
    @Test public void olderTemplatesCannotOverrideTheUpdatedStandaloneRuntime() {
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(0));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(3));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(4));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(5));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(6));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(19));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(20));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(21));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(22));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(23));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(24));
        assertFalse(ApkBuilderPluginHelper.isCompatibleComponentTemplate(25));
        assertTrue(ApkBuilderPluginHelper.isCompatibleComponentTemplate(26));
    }
}
