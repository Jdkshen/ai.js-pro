package com.jdkshen.aijspro.vd;

import com.jdkshen.aijspro.vd.VdFrameMetadata.Disposition;
import com.jdkshen.aijspro.vd.VdFrameMetadata.Source;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class VdFrameMetadataTest {
    @Test public void retainingAStaticImagePreservesItsIdentityAndObservation() {
        VdFrameMetadata frame = new VdFrameMetadata("reader-epoch", 7, 12, Source.IMAGE_READER,
                90, 9_007_199_254_740_993L);

        Map<String, Object> fresh = frame.fields(Disposition.UPDATED_AVAILABLE);
        Map<String, Object> cached = frame.fields(Disposition.CACHED_NO_NEW_BUFFER);
        assertEquals("reader-epoch:7", fresh.get("frameId"));
        assertEquals(fresh.get("frameId"), cached.get("frameId"));
        assertEquals(12, cached.get("displayId"));
        assertEquals(90L, cached.get("observedUptimeMs"));
        assertEquals("IMAGE_ACQUIRED", cached.get("observation"));
        assertEquals("9007199254740993", cached.get("sourceTimestampNanos"));
        assertEquals(false, fresh.get("cached"));
        assertEquals(true, cached.get("cached"));

        String headers = frame.httpHeaders(Disposition.CACHED_NO_NEW_BUFFER);
        assertTrue(headers.contains("X-VD-Frame-Id: " + cached.get("frameId") + "\r\n"));
        assertTrue(headers.contains("X-VD-Frame-Disposition: " + cached.get("disposition") + "\r\n"));
        assertTrue(headers.contains("X-VD-Frame-Source-Timestamp-Nanos: "
                + cached.get("sourceTimestampNanos") + "\r\n"));
    }

    @Test public void pixelCopyHasAnObservationTimeWithoutAProducerTimestamp() {
        VdFrameMetadata frame = new VdFrameMetadata("surface-epoch", 3, 15, Source.PIXEL_COPY,
                123, 999);

        Map<String, Object> copied = frame.fields(Disposition.PIXEL_COPY_COMPLETED);
        Map<String, Object> httpCached = frame.fields(Disposition.EXTERNAL_CACHED);
        assertEquals("PIXEL_COPY_CALLBACK", copied.get("observation"));
        assertEquals("PIXEL_COPY", copied.get("source"));
        assertEquals(123L, copied.get("observedUptimeMs"));
        assertFalse(copied.containsKey("sourceTimestampNanos"));
        assertEquals(copied.get("frameId"), httpCached.get("frameId"));
        assertEquals(false, copied.get("cached"));
        assertEquals(true, httpCached.get("cached"));

        String headers = frame.httpHeaders(Disposition.EXTERNAL_CACHED);
        assertTrue(headers.contains("X-VD-Frame-Cached: true\r\n"));
        assertTrue(headers.contains("X-VD-Frame-Observed-Uptime-Ms: 123\r\n"));
        assertFalse(headers.contains("X-VD-Frame-Source-Timestamp-Nanos:"));
    }

    @Test public void previewReceiptRejectsAnOldFrameOrDifferentSourceEpoch() {
        VdFrameMetadata frame = new VdFrameMetadata("current-surface", 10, 15, Source.PIXEL_COPY,
                222, 0);

        assertTrue(frame.isAtLeast("current-surface", 10));
        assertTrue(frame.isAtLeast("current-surface", 9));
        assertFalse(frame.isAtLeast("current-surface", 11));
        assertFalse(frame.isAtLeast("retired-surface", 1));
        assertFalse(frame.isAtLeast("current-surface", 0));
    }
}
