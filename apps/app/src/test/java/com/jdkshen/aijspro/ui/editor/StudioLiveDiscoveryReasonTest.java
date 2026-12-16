package com.jdkshen.aijspro.ui.editor;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** MCP runtimeRules 与手机 chooseWindow 共用同一份 discoveryStatus 说明。 */
public class StudioLiveDiscoveryReasonTest {
    @Test public void fiveDiscoveryStatusesHaveDistinctActionableReasons() {
        String[] statuses = {"READY", "NO_ENDPOINT", "NO_WINDOW", "WINDOW_NOT_READY", "UNAVAILABLE"};
        Set<String> reasons = new HashSet<>();
        for (String status : statuses) {
            String reason = StudioLiveChannel.DiscoveryReason.reason(status);
            assertFalse(reason.isEmpty());
            reasons.add(reason);
        }
        assertEquals(statuses.length, reasons.size());
        assertTrue(StudioLiveChannel.DiscoveryReason.reason("NO_ENDPOINT").contains("未发现运行进程"));
        assertTrue(StudioLiveChannel.DiscoveryReason.reason("WINDOW_NOT_READY").contains("未完成测量"));
    }

    @Test public void missingOrUnknownStatusUsesSafeFallback() {
        String fallback = StudioLiveChannel.DiscoveryReason.reason(null);
        assertEquals(fallback, StudioLiveChannel.DiscoveryReason.reason(""));
        assertEquals(fallback, StudioLiveChannel.DiscoveryReason.reason("SOMETHING_NEW"));
        assertTrue(fallback.contains("未发现运行窗口"));
    }
}
