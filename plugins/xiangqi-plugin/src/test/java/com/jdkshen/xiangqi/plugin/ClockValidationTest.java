package com.jdkshen.xiangqi.plugin;
import org.junit.Test;
import static org.junit.Assert.*;

public class ClockValidationTest {
    @Test public void acceptsNormalClocksAndBoundaries() {
        assertTrue(XiangqiPlugin.isValidClock(60000, 50000, 1000, 1000, 0, 100, 8000, 1));
        assertTrue(XiangqiPlugin.isValidClock(1, 86400000, 0, 3600000, 1000, 5000, 600000, 8));
    }
    @Test public void rejectsZeroNegativeAndOversizedClocks() {
        assertFalse(XiangqiPlugin.isValidClock(0, 1000, 0, 0, 0, 0, 0, 1));
        assertFalse(XiangqiPlugin.isValidClock(1000, -1, 0, 0, 0, 0, 0, 1));
        assertFalse(XiangqiPlugin.isValidClock(86400001, 1000, 0, 0, 0, 0, 0, 1));
    }
    @Test public void rejectsInvalidIncrementAndOverhead() {
        assertFalse(XiangqiPlugin.isValidClock(1000, 1000, -1, 0, 0, 100, 0, 1));
        assertFalse(XiangqiPlugin.isValidClock(1000, 1000, 0, 3600001, 0, 100, 0, 1));
        assertFalse(XiangqiPlugin.isValidClock(1000, 1000, 0, 0, 0, 5001, 0, 1));
    }
    @Test public void rejectsUnboundedWaitsAndInvalidMultiPv() {
        assertFalse(XiangqiPlugin.isValidClock(1000, 1000, 0, 0, 0, 100, 600001, 1));
        assertFalse(XiangqiPlugin.isValidClock(1000, 1000, 0, 0, 1001, 100, 0, 1));
        assertFalse(XiangqiPlugin.isValidClock(1000, 1000, 0, 0, 0, 100, 0, 9));
    }
}
