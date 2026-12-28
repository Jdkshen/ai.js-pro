package com.jdkshen.aijspro.log;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class LogClipboardTest {
    private static UnifiedConsoleLogBridge.Line log(String name, String text, int level) {
        return new UnifiedConsoleLogBridge.Line("script:1", name, text, level, 0L, 1L);
    }

    @Test public void includesAllLevelsSourcesAndEmbeddedLineBreaksInSnapshotOrder() {
        UnifiedConsoleLogBridge.Line first = log("调试", "首行\n第二行", 2);
        UnifiedConsoleLogBridge.Line second = log("编译", "失败\n位置 42", 6);
        assertEquals(first.formatted() + "\n" + second.formatted(),
                LogClipboard.format(Arrays.asList(first, second)));
        assertEquals("", LogClipboard.format(Collections.emptyList()));
    }

    @Test public void fullSnapshotIsNotLimitedToFloatingViewportOrFormerTailSize() {
        UnifiedConsoleLogBridge.Line row = log("用例", "0123456789 🟡 0123456789 0123456789", 3);
        String text = LogClipboard.format(Collections.nCopies(2000, row));
        assertTrue(text.length() > 96_000);
        assertEquals((row.formatted().length() + 1) * 2000 - 1, text.length());
        assertTrue(text.endsWith(row.formatted()));
    }

    @Test public void countsSeparatorsAndRejectsOversizedLogsWithoutCopyingAPartialTail() {
        int headerLength = log("test", "", 3).formatted().length();
        int body = (LogClipboard.MAX_CHARS / 2) - headerLength;
        UnifiedConsoleLogBridge.Line half = log("test", new String(new char[body]), 3);
        UnifiedConsoleLogBridge.Line rest = log("test", new String(new char[body - 1]), 3);
        assertEquals(LogClipboard.MAX_CHARS, LogClipboard.format(Arrays.asList(half, rest)).length());
        assertNull(LogClipboard.format(Arrays.asList(half, half)));
    }
}
