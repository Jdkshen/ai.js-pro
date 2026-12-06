package com.jdkshen.aijspro.ui.explorer;

import org.junit.Test;

import static org.junit.Assert.*;

public class FloatingExplorerFilePolicyTest {
    @Test public void binaryAndTextDocumentsAreNeverMistakenForRunnableScripts() {
        for (String name : new String[]{"photo.png", "music.mp3", "app.apk", "classes.dex", "backup.zip", "README.md", "GUIDE.MARKDOWN", "project.json"}) {
            assertFalse(name, FloatingExplorerFilePolicy.runnable(name));
        }
        assertTrue(FloatingExplorerFilePolicy.editable("README.md"));
        assertTrue(FloatingExplorerFilePolicy.editable("GUIDE.MARKDOWN"));
        assertFalse(FloatingExplorerFilePolicy.editable("app.apk"));
    }

    @Test public void supportedScriptsMatchTheWorkspaceOpenPolicy() {
        assertTrue(FloatingExplorerFilePolicy.runnable("main.node.js"));
        assertTrue(FloatingExplorerFilePolicy.runnable("main.MJS"));
        assertTrue(FloatingExplorerFilePolicy.runnable("layout.xml"));
        assertTrue(FloatingExplorerFilePolicy.runnable("record.auto"));
        assertFalse(FloatingExplorerFilePolicy.editable("record.auto"));
        assertEquals("Node.js", FloatingExplorerFilePolicy.type("main.node.js"));
        assertEquals("XML 布局", FloatingExplorerFilePolicy.type("layout.xml"));
    }

    @Test public void projectStatusComesFromTheDirectoryModelRatherThanItsName() {
        assertEquals(FloatingExplorerFilePolicy.Icon.FOLDER,
                FloatingExplorerFilePolicy.icon("project.js", true, false));
        assertEquals(FloatingExplorerFilePolicy.Icon.PROJECT,
                FloatingExplorerFilePolicy.icon("ordinary-name", true, true));
        assertEquals(FloatingExplorerFilePolicy.Icon.IMAGE,
                FloatingExplorerFilePolicy.icon("photo.PNG", false, false));
        assertEquals(FloatingExplorerFilePolicy.Icon.BINARY,
                FloatingExplorerFilePolicy.icon("classes.dex", false, false));
    }

    @Test public void metadataFitsOneLineAndKeepsUnknownDatesHonest() {
        assertEquals("更新于 2026-11-17", FloatingExplorerFilePolicy.description("folder", true, 0, "2026-11-17"));
        assertEquals("文件夹", FloatingExplorerFilePolicy.description("folder", true, 0, ""));
        assertEquals("JavaScript · 1.5 KB · 2026-11-17",
                FloatingExplorerFilePolicy.description("main.js", false, 1536, "2026-11-17"));
        assertEquals("文件 · 0 B", FloatingExplorerFilePolicy.description("LICENSE", false, 0, ""));
        assertEquals("1.0 MB", FloatingExplorerFilePolicy.size(1024 * 1024));
    }

    @Test public void sourceCodeUsesTheWorkspaceEditableSet() {
        for (String name : new String[]{"main.cpp", "library.hpp", "panel.vue", ".gitignore", "build.gradle", "state.yaml"}) {
            assertTrue(name, FloatingExplorerFilePolicy.editable(name));
        }
        assertFalse(FloatingExplorerFilePolicy.editable("source.cpp.zip"));
    }
}
