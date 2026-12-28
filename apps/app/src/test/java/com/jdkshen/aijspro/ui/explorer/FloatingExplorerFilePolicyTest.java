package com.jdkshen.aijspro.ui.explorer;

import org.junit.Test;

import java.text.DateFormat;
import java.time.Instant;
import java.util.Locale;
import java.util.TimeZone;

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
    }

    @Test public void hostedRunOnlyOffersJavascriptFilesAndProjectDirectories() {
        for (String name : new String[]{"main.js", "编程.JS", "native.node.js", "page.MJS"}) {
            assertTrue(name, FloatingExplorerFilePolicy.hostable(name, false, false));
            assertFalse(name, FloatingExplorerFilePolicy.hostable(name, true, false));
        }
        for (String name : new String[]{"layout.xml", "record.auto", "project.json", "main.js.bak", "README.md"}) {
            assertFalse(name, FloatingExplorerFilePolicy.hostable(name, false, false));
        }
        assertTrue(FloatingExplorerFilePolicy.hostable("项目", true, true));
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

    @Test public void descriptionShowsDirectoryCategoryOrFileSize() {
        assertEquals("文件夹", FloatingExplorerFilePolicy.description(true, false, 0));
        assertEquals("项目", FloatingExplorerFilePolicy.description(true, true, 0));
        assertEquals("1.5 KB", FloatingExplorerFilePolicy.description(false, false, 1536));
        assertEquals("0 B", FloatingExplorerFilePolicy.description(false, false, 0));
        assertEquals("1.0 MB", FloatingExplorerFilePolicy.size(1024 * 1024));
    }

    @Test public void modificationTimeUsesLocalHoursAndSecondsAndOmitsUnknownValues() {
        DateFormat dates = FloatingExplorerFilePolicy.modifiedDateFormat(Locale.CHINA);
        dates.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        long itemTime = Instant.parse("2026-11-17T01:02:03Z").toEpochMilli();
        assertEquals("2026-11-17 09:02:03", FloatingExplorerFilePolicy.modifiedDate(itemTime, dates));
        assertEquals("", FloatingExplorerFilePolicy.modifiedDate(0, dates));
        assertEquals("", FloatingExplorerFilePolicy.modifiedDate(-1, dates));
    }

    @Test public void sourceCodeUsesTheWorkspaceEditableSet() {
        for (String name : new String[]{"main.cpp", "library.hpp", "panel.vue", ".gitignore", "build.gradle", "state.yaml"}) {
            assertTrue(name, FloatingExplorerFilePolicy.editable(name));
        }
        assertFalse(FloatingExplorerFilePolicy.editable("source.cpp.zip"));
    }
}
