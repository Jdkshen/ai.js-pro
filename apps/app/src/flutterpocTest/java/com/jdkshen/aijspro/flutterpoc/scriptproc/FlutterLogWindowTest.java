package com.jdkshen.aijspro.flutterpoc.scriptproc;

import com.jdkshen.aijspro.log.ConsoleLogBuffer;
import com.jdkshen.aijspro.flutterpoc.scriptproc.HostConsoleSink.Entry;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class FlutterLogWindowTest {
    private final ConsoleLogBuffer<Entry> log = new ConsoleLogBuffer<>(100, row -> row.seq);

    private void append(int count) {
        char[] text = new char[65536];
        Arrays.fill(text, '\u0001');
        String line = new String(text);
        for (int i = 0; i < count; i++) {
            log.append(seq -> new Entry("script:1", "测试", line, 4, 0, seq));
        }
    }

    @Test public void longInitialAndResetPagesKeepNewestRowsAndSignalTruncation() {
        append(20);
        FlutterLogWindow tail = new FlutterLogWindow(log.page(0, 100, null, -1), 0, true);
        assertTrue(tail.truncated);
        assertFalse(tail.more);
        assertEquals(20, tail.entries.get(tail.entries.size() - 1).seq);
        assertEquals(20, tail.version);
        log.clear();
        append(10);
        FlutterLogWindow reset = new FlutterLogWindow(log.page(20, 100, null, 0), 20, true);
        assertTrue(reset.truncated);
        assertFalse(reset.more);
        assertEquals(30, reset.entries.get(reset.entries.size() - 1).seq);
    }

    @Test public void escapedStructuredRowsCanBeDrainedWithoutCursorGaps() {
        append(12);
        long cursor = 1;
        int pages = 0;
        FlutterLogWindow batch;
        do {
            batch = new FlutterLogWindow(log.page(cursor, 100, null, 0), cursor, false);
            assertFalse(batch.truncated);
            assertFalse(batch.entries.isEmpty());
            for (Entry row : batch.entries) assertEquals(++cursor, row.seq);
            assertEquals(cursor, batch.version);
            pages++;
        } while (batch.more);
        assertTrue(pages > 1);
        assertEquals(12, cursor);
    }
}
