package com.stardust.autojs.engine;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class AdbAutoRecordingTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    private static final int WIDTH = 1080, HEIGHT = 2400;

    private static byte[] concat(byte[]... pieces) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (byte[] piece : pieces) b.write(piece);
        return b.toByteArray();
    }

    private static byte[] header() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeInt(0x00b87b6d);
        d.writeInt(1);
        d.writeInt(WIDTH);
        d.writeInt(HEIGHT);
        d.write(new byte[240]);
        return b.toByteArray();
    }

    private static byte[] field(int tag, int value) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeByte(tag);
        d.writeInt(value);
        return b.toByteArray();
    }

    private static byte[] event(int type, int code, int value) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeByte(1);
        d.writeShort(type);
        d.writeShort(code);
        d.writeInt(value);
        return b.toByteArray();
    }

    private static byte[] tracking(int id) throws IOException { return event(3, 0x39, id); }
    private static byte[] touch(int state) throws IOException { return event(1, 0x14a, state); }
    private static byte[] delay(int millis) throws IOException { return field(0, millis); }
    private static byte[] point(int x, int y) throws IOException { return concat(field(3,x), field(4,y)); }
    private static final byte[] SYNC = {2};
    private static byte[] tap(int x, int y, int hold) throws IOException {
        return concat(tracking(7), point(x, y), SYNC, delay(hold), tracking(-1), SYNC);
    }

    private File save(byte[] data) throws IOException {
        File file = temporary.newFile();
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(data); }
        return file;
    }

    private static void reject(File file, int width, int height) {
        try {
            AdbAutoRecording.read(file, width, height);
            fail("Expected rejection, got a replay plan");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains(".auto"));
        }
    }

    private void reject(byte[]... pieces) throws IOException {
        reject(save(concat(pieces)), WIDTH, HEIGHT);
    }

    @Test public void preservesCoordinatesWaitsAndImmutablePlanAcrossSerialization() throws Exception {
        byte[] both = concat(event(3, 0x2f, 0), touch(1), tracking(2), point(300, 450), SYNC,
                delay(60), tracking(-1), touch(0), SYNC);
        byte[] button = concat(point(0, HEIGHT - 1), touch(1), SYNC, delay(1), touch(0), SYNC);
        File f = save(concat(header(), delay(25), tap(WIDTH-1, 0, 150), delay(500), both, delay(880), button));
        List<AdbAutoRecording.Tap> parsed = AdbAutoRecording.read(f, WIDTH, HEIGHT);
        assertEquals(3, parsed.size());
        assertEquals(WIDTH-1, parsed.get(0).x);
        assertEquals(0, parsed.get(0).y);
        assertEquals(25, parsed.get(0).delayMs);
        assertEquals(500, parsed.get(1).delayMs);
        assertEquals(880, parsed.get(2).delayMs);
        try { parsed.clear(); fail(); } catch (UnsupportedOperationException expected) { /* immutable */ }
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(b)) { out.writeObject(parsed); }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(b.toByteArray()))) {
            AdbAutoRecording.Tap second = (AdbAutoRecording.Tap) ((List<?>) in.readObject()).get(1);
            assertEquals(300, second.x);
            assertEquals(450, second.y);
            assertEquals(500, second.delayMs);
        }
    }

    @Test public void emptyMalformedOversizedOrMismatchedHeaderCannotRun() throws Exception {
        reject(header());
        reject(temporary.getRoot(), WIDTH, HEIGHT);
        byte[] valid = concat(header(), tap(0, 0, 65));
        assertEquals(0, AdbAutoRecording.read(save(valid), WIDTH, HEIGHT).get(0).delayMs);
        reject(save(valid), HEIGHT, WIDTH);
        reject(save(valid), WIDTH, 0);
        for (int offset : new int[]{0, 7, 16, 255}) {
            byte[] bad = valid.clone();
            bad[offset] ^= 1;
            reject(bad);
        }
        reject(Arrays.copyOf(valid, 65537));
    }

    @Test public void noPartialPlanForTruncatedOrUnknownTail() throws Exception {
        byte[] valid = concat(header(), tap(20, 42, 60));
        for (int n = 255; n < valid.length; n++) reject(Arrays.copyOf(valid, n));
        reject(valid, new byte[]{(byte) 255});
        reject(valid, delay(500), tap(30, 50, 151));
        reject(valid, delay(500), event(1, 26, 1));
        reject(valid, delay(500));
    }

    @Test public void ambiguousTouchProtocolAndMovementAreRejected() throws Exception {
        byte[] down = concat(tracking(1), point(30, 45));
        byte[] up = concat(delay(75), tracking(-1), SYNC);
        reject(header(), point(30, 45), SYNC, up);
        reject(header(), tracking(0), field(3, 30), SYNC, up);
        reject(header(), down, SYNC, delay(75), touch(0), SYNC);
        reject(header(), down, touch(1), SYNC, up);
        reject(header(), down, event(3, 0x2f, 1), SYNC, up);
        reject(header(), down, tracking(2), SYNC, up);
        reject(header(), down, event(3, 0x3a, 42), SYNC, up);
        reject(header(), down, field(3, 90), SYNC, up);
        reject(header(), down, SYNC, delay(5), point(33, 55), SYNC, up);
        reject(header(), down, SYNC, delay(5), field(4, 45), tracking(-1), SYNC);
        reject(header(), down, SYNC, tracking(-1), SYNC);
        reject(header(), down, delay(2), SYNC, up);
        reject(header(), down, SYNC, SYNC, up);
    }

    @Test public void boundsHoldTimingCountAndTotalDurationAreCapped() throws Exception {
        reject(header(), tap(-1, 0, 100));
        reject(header(), tap(0, -1, 100));
        reject(header(), tap(WIDTH, 0, 100));
        reject(header(), tap(0, HEIGHT, 100));
        for (int value : new int[]{-1, 0, 151, Integer.MAX_VALUE}) reject(header(), tap(0, 0, value));
        byte[] tap = tap(0, 0, 100);
        reject(header(), tap, tap);
        reject(header(), tap, delay(499), tap);
        reject(header(), delay(Integer.MAX_VALUE), tap);
        reject(header(), delay(9500), tap, delay(500), tap);
        byte[] data = concat(header(), tap);
        for (int i = 1; i < 8; i++) data = concat(data, delay(600), tap);
        assertEquals(8, AdbAutoRecording.read(save(data), WIDTH, HEIGHT).size());
        reject(data, delay(600), tap);
    }
}
