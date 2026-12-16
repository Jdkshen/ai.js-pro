package com.stardust.autojs.engine.node24;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public final class ViewHostPngTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private final byte[] old = {1,2}, bytes = {3,4,5};

    private File dest() { return new File(folder.getRoot(), "shot.png"); }

    private void failed(boolean replace, BooleanSupplier valid, ViewHostPng.Encoder encoder) {
        try {
            ViewHostPng.writeFile(dest(),replace,valid,encoder);
            fail("unexpected success");
        } catch (IOException expected) { /* expected */ }
        assertEquals(dest().exists()?1:0, folder.getRoot().list().length);
    }

    @Test public void publishOnlyAfterCompletingOutput() throws Exception {
        long count=ViewHostPng.writeFile(dest(),false,()->true,out->{
            out.write(bytes);
            assertFalse(dest().exists());
            return true;
        });
        assertEquals(bytes.length,count);
        assertArrayEquals(bytes, Files.readAllBytes(dest().toPath()));
        assertEquals(1,folder.getRoot().list().length);
    }

    @Test public void shortWriteOrExceptionLeavesNoPartialImage() {
        failed(false,()->true,out->{out.write(1);return false;});
        failed(false,()->true,out->{out.write(1);throw new IOException("disk full");});
        failed(false,()->true,out->true);
        assertFalse(dest().exists());
    }

    @Test public void expiredAfterEncodingKeepsLastCompletedPrivateImage() throws Exception {
        Files.write(dest().toPath(),old);
        AtomicBoolean live = new AtomicBoolean(true);
        failed(true,live::get,out->{out.write(bytes); live.set(false);return true;});
        assertArrayEquals(old,Files.readAllBytes(dest().toPath()));
    }

    @Test public void laterPublicDestinationCannotBeOverwritten() throws Exception {
        failed(false,()->true,out->{out.write(bytes); Files.write(dest().toPath(),old);return true;});
        assertArrayEquals(old,Files.readAllBytes(dest().toPath()));
    }

    @Test public void cancelledBeforeEncodingSkipsAllWrites() {
        failed(false,()->false,out->{fail("encoder called");return true;});
        assertFalse(dest().exists());
    }
}
