package com.jdkshen.aijspro.vd;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class VdJpegFileTest {
    @Rule public final TemporaryFolder directory = new TemporaryFolder();
    private final Object serviceLock = new Object();

    @Test public void createsParentsAndChecksTheFileBeforeReturningItsFullPath() throws IOException {
        File target = new File(directory.getRoot(), "项目 子目录/预览/画面 1.jpg");
        byte[] jpeg = {1, 3, 5};
        String saved = VdJpegFile.write(target.getAbsolutePath(), jpeg, serviceLock, () -> {
            assertTrue(Thread.holdsLock(serviceLock));
            return true;
        });
        assertEquals(target.getAbsolutePath(), saved);
        assertArrayEquals(jpeg, Files.readAllBytes(target.toPath()));
        VdJpegFile.write(saved, new byte[]{4}, serviceLock, () -> true);
        assertArrayEquals(new byte[]{4}, Files.readAllBytes(target.toPath()));
        assertArrayEquals(new String[]{target.getName()}, target.getParentFile().list());
    }

    @Test public void staleEpochCannotOverwriteAnEarlierExportOrLeaveATemporaryFile() throws IOException {
        File target = directory.newFile("old.jpg");
        Files.write(target.toPath(), new byte[]{1, 2});
        IOException error = assertThrows(IOException.class, () ->
                VdJpegFile.write(target.getAbsolutePath(), new byte[]{3}, serviceLock, () -> false));
        assertEquals("VD_FRAME_SOURCE_CHANGED", error.getMessage());
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(target.toPath()));
        assertArrayEquals(new String[]{target.getName()}, directory.getRoot().list());
    }

    @Test public void badOutputCannotBeReportedAsSaved() throws IOException {
        File output = directory.newFile("file");
        assertThrows(IOException.class, () -> VdJpegFile.write("x.jpg", new byte[]{1}, serviceLock, () -> true));
        assertThrows(IOException.class, () ->
                VdJpegFile.write(new File(output, "x.jpg").getAbsolutePath(), new byte[]{1}, serviceLock, () -> true));
        assertThrows(IOException.class, () ->
                VdJpegFile.write(output.getAbsolutePath(), new byte[0], serviceLock, () -> true));
        assertArrayEquals(new String[]{output.getName()}, directory.getRoot().list());
    }

    @Test public void failedMoveLeavesTheExistingDirectoryIntact() throws IOException {
        File output = directory.newFolder("x.jpg");
        assertThrows(IOException.class, () ->
                VdJpegFile.write(output.getAbsolutePath(), new byte[]{1}, serviceLock, () -> true));
        assertTrue(output.isDirectory());
        assertArrayEquals(new String[]{output.getName()}, directory.getRoot().list());
    }
}
