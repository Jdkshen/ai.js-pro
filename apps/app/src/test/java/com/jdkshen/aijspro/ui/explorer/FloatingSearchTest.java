package com.jdkshen.aijspro.ui.explorer;

import org.junit.Test;

import static org.junit.Assert.*;

public class FloatingSearchTest {
    private final ExplorerView.FloatingSearch search = new ExplorerView.FloatingSearch();
    private int closed;

    @Test public void enteringAndLeavingDirectoryClearSearchBeforeTextWatcherRuns() {
        search.onReset = () -> {
            closed++;
            assertFalse("Clearing the input must not filter the previous list", search.update(""));
        };
        assertTrue(search.update("VH1812"));
        search.changeDirectory("/scripts", "/scripts/VH1812");
        assertEquals("", search.query);
        assertEquals(1, closed);

        assertTrue(search.update("quick.js"));
        search.changeDirectory("/scripts/VH1812", "/scripts");
        assertEquals("", search.query);
        assertEquals(2, closed);
    }

    @Test public void sameDirectoryRefreshKeepsTheSearchOpenAndFiltered() {
        search.onReset = () -> fail("Same directory closed search");
        assertTrue(search.update(" VH1812 "));
        search.changeDirectory("/scripts", "/scripts");
        assertEquals("vh1812", search.query);
        assertFalse(search.update("vh1812"));
        assertTrue(search.update(""));
    }

    @Test public void directoryChangeClosesEvenAnEmptySearchField() {
        search.onReset = () -> closed++;
        assertFalse(search.update(" "));
        search.changeDirectory("/scripts", "/scripts/folder");
        assertEquals(1, closed);
    }
}
