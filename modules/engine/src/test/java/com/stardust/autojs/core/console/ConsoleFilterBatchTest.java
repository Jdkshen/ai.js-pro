package com.stardust.autojs.core.console;

import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import static org.junit.Assert.*;

public class ConsoleFilterBatchTest {
    private ArrayList<ConsoleImpl.LogEntry> sample() {
        ArrayList<ConsoleImpl.LogEntry> items = new ArrayList<>();
        items.add(new ConsoleImpl.LogEntry(1, 3, "中文\n\uD83C\uDF19", true, 123));
        items.add(new ConsoleImpl.LogEntry(2, 5, "warning", true, 456));
        return items;
    }

    @Test public void oneRequestPerBatchAndPerView() throws Exception {
        ConsoleFilterBatch b = new ConsoleFilterBatch();
        assertNotEquals(b.token, new ConsoleFilterBatch().token);
        assertEquals("", b.poll());
        b.offer(sample());
        Runnable callback = () -> {};
        b.listen(callback);
        assertSame(callback, b.notification());
        JSONObject data = new JSONObject(b.poll());
        assertEquals("", b.poll());
        assertNull(b.notification());
        JSONObject first = data.getJSONArray("items").getJSONObject(0);
        assertEquals("DEBUG", first.getString("level"));
        assertEquals("中文\n\uD83C\uDF19", first.getString("content"));
        assertEquals(123, first.getLong("time"));
        String id = data.getString("batch");
        assertFalse(b.answer(id, "1"));
        assertFalse(b.answer(id, "1x"));
        assertTrue(b.answer(id, "01"));
        assertFalse(b.answer(id, "11"));
        ArrayList<ConsoleImpl.LogEntry> out = new ArrayList<>();
        assertTrue(b.drainTo(out));
        assertEquals(1, out.size());
        assertEquals("warning", out.get(0).content);
        assertFalse(b.busy());
    }

    @Test public void reloadInvalidatesRepliesAndFailureDoesNotExposeRows() throws Exception {
        ConsoleFilterBatch b = new ConsoleFilterBatch();
        b.offer(sample());
        String old = new JSONObject(b.poll()).getString("batch");
        b.reset();
        b.offer(sample());
        String current = new JSONObject(b.poll()).getString("batch");
        assertFalse(b.answer(old, "11"));
        assertTrue(b.answer(current, "!"));
        ArrayList<ConsoleImpl.LogEntry> out = new ArrayList<>();
        assertFalse(b.drainTo(out));
        assertTrue(out.isEmpty());
        assertFalse(b.busy());
    }
}
