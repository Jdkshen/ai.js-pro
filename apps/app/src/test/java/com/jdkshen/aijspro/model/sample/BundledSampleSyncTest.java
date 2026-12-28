package com.jdkshen.aijspro.model.sample;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class BundledSampleSyncTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    private File file(String name) {
        return new File(files.getRoot(), name);
    }

    private static ByteArrayInputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private String read(String name) throws IOException {
        return new String(Files.readAllBytes(file(name).toPath()), StandardCharsets.UTF_8);
    }

    private void edit(String name, String text) throws IOException {
        Files.createDirectories(file(name).getParentFile().toPath());
        Files.write(file(name).toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static BundledSampleSync.AssetLister list(String name) {
        return path -> {
            if ("sample".equals(path)) return new String[]{"示例"};
            if ("sample/示例".equals(path)) return new String[]{name};
            return new String[0];
        };
    }

    private BundledSampleSync.Result sync(String name, String text) throws IOException {
        return BundledSampleSync.sync(files.getRoot(), list(name), path -> {
            assertEquals("sample/示例/" + name, path);
            return stream(text);
        });
    }

    @Test public void onlyRemovesEmptyDirectoriesLeftByRetiredFiles() throws IOException {
        sync("old.js", "retired");
        Files.createDirectories(file("sample/用户/草稿").toPath());
        BundledSampleSync.sync(files.getRoot(), path -> "sample".equals(path)
                ? new String[]{"current.js"} : new String[0], path -> stream("new"));
        assertFalse(file("sample/示例").exists());
        assertTrue(file("sample/用户/草稿").isDirectory());
    }

    @Test public void invalidStateCannotPruneFilesOutsideTheSampleTree() throws IOException {
        edit("user.js", "keep");
        edit("sample-sync-state.txt", "../user.js\told\n");
        assertThrows(IOException.class, () -> sync("example.js", "new"));
        assertEquals("keep", read("user.js"));
    }

    @Test public void keepsEachRevisionAndOnlyBacksUpEditedFiles() throws IOException {
        assertEquals(1, sync("main.js", "v1").created);
        assertEquals(1, sync("main.js", "v2").updated);
        assertFalse(file("sample-backup").exists());
        edit("sample/示例/main.js", "第一次编辑");
        assertEquals(1, sync("main.js", "v3").backedUp);
        edit("sample/示例/main.js", "第二次编辑");
        assertEquals(1, sync("main.js", "v4").backedUp);
        assertEquals("第一次编辑", read("sample-backup/示例/main.js"));
        assertEquals("第二次编辑", read("sample-backup/示例/main.js.1.bak"));
        assertEquals("v4", read("sample/示例/main.js"));
        assertEquals(1, sync("main.js", "v4").unchanged);
    }

    @Test public void backupFailurePreservesEditedFileAndPreviousStateForRetry() throws IOException {
        sync("main.js", "v1");
        edit("sample/示例/main.js", "edited");
        String before = read("sample-sync-state.txt");
        File blocker = files.newFile("sample-backup");
        assertThrows(IOException.class, () -> sync("main.js", "v2"));
        assertEquals("edited", read("sample/示例/main.js"));
        assertEquals(before, read("sample-sync-state.txt"));
        assertTrue(blocker.delete());
        assertEquals(1, sync("main.js", "v2").backedUp);
        assertEquals("edited", read("sample-backup/示例/main.js"));
        assertEquals("v2", read("sample/示例/main.js"));
    }

    @Test public void firstSyncSkipsOccupiedBackupNamesAndPreservesEachCopy() throws IOException {
        edit("sample/示例/main.js", "local");
        edit("sample-backup/示例/main.js", "old");
        edit("sample-backup/示例/main.js.1.bak", "older");
        assertEquals(1, sync("main.js", "bundled").backedUp);
        assertEquals("old", read("sample-backup/示例/main.js"));
        assertEquals("older", read("sample-backup/示例/main.js.1.bak"));
        assertEquals("local", read("sample-backup/示例/main.js.2.bak"));
        assertEquals("bundled", read("sample/示例/main.js"));
    }

    @Test public void removedSampleIsDeletedOnlyAfterBackupAndUserFilesSurvive() throws IOException {
        sync("old.js", "v1");
        edit("sample/示例/old.js", "edited");
        edit("sample/示例/personal.js", "mine");
        File blocker = files.newFile("sample-backup");
        assertThrows(IOException.class, () -> sync("new.js", "v2"));
        assertEquals("edited", read("sample/示例/old.js"));
        assertTrue(blocker.delete());
        BundledSampleSync.Result result = sync("new.js", "v2");
        assertEquals(1, result.removed);
        assertEquals(1, result.backedUp);
        assertFalse(file("sample/示例/old.js").exists());
        assertEquals("edited", read("sample-backup/示例/old.js"));
        assertEquals("mine", read("sample/示例/personal.js"));
    }

    @Test public void legacySampleIsDeletedOnlyAfterBackup() throws IOException {
        edit("sample/QuickJS 新引擎/main.js", "edited");
        File blocker = files.newFile("sample-backup");
        assertThrows(IOException.class, () -> sync("main.js", "v1"));
        assertEquals("edited", read("sample/QuickJS 新引擎/main.js"));
        assertTrue(blocker.delete());
        assertEquals(1, sync("main.js", "v1").backedUp);
        assertEquals("edited", read("sample-backup/legacy/QuickJS 新引擎/main.js"));
        assertFalse(file("sample/QuickJS 新引擎").exists());
    }

    @Test public void incompleteInventoryDoesNotPruneOrAdvanceState() throws IOException {
        sync("main.js", "original");
        String before = read("sample-sync-state.txt");
        assertThrows(IOException.class, () -> BundledSampleSync.sync(files.getRoot(),
                path -> new String[0], path -> stream("unused")));
        assertThrows(IOException.class, () -> BundledSampleSync.sync(files.getRoot(),
                path -> {
                    if ("sample".equals(path)) return new String[]{"示例"};
                    throw new IOException("list error");
                }, path -> stream("unused")));
        assertThrows(IOException.class, () -> BundledSampleSync.sync(files.getRoot(),
                list("main.js"), path -> { throw new IOException("open error"); }));
        assertEquals("original", read("sample/示例/main.js"));
        assertEquals(before, read("sample-sync-state.txt"));
        assertFalse(file("sample-backup").exists());
    }

    @Test public void failedCopyPreservesOriginalAndCleansUpPartialData() throws IOException {
        edit("sample/main.js", "saved");
        InputStream interrupted = new InputStream() {
            int remaining = 100;

            @Override public int read() throws IOException {
                if (remaining-- > 0) return 'X';
                throw new IOException("interrupted");
            }
        };
        File destination = file("sample/main.js");
        assertThrows(IOException.class, () -> SampleFileWriter.write(destination, interrupted, true));
        assertEquals("saved", read("sample/main.js"));
        assertEquals(1, file("sample").list().length);
        SampleFileWriter.write(destination, stream("ignored"), false);
        assertEquals("saved", read("sample/main.js"));
    }
}
