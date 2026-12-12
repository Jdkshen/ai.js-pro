package com.jdkshen.aijspro.vd;

import java.util.LinkedHashMap;
import java.util.Map;

/** Identity and observation time of the specific JPEG being exported. */
final class VdFrameMetadata {
    enum Source {
        IMAGE_READER("IMAGE_ACQUIRED"),
        PIXEL_COPY("PIXEL_COPY_CALLBACK"),
        EXTERNAL_JPEG("EXTERNAL_PUSH");

        final String observation;

        Source(String observation) {
            this.observation = observation;
        }
    }

    enum Disposition {
        UPDATED_AVAILABLE(false),
        CACHED_NO_NEW_BUFFER(true),
        PIXEL_COPY_COMPLETED(false),
        EXTERNAL_CACHED(true);

        final boolean cached;

        Disposition(boolean cached) {
            this.cached = cached;
        }
    }

    final String epoch;
    final long sequence;
    private final int displayId;
    private final Source source;
    private final long observedUptimeMs;
    private final long rawSourceTimestampNanos;

    VdFrameMetadata(String epoch, long sequence, int displayId, Source source,
                    long observedUptimeMs, long rawSourceTimestampNanos) {
        this.epoch = epoch;
        this.sequence = sequence;
        this.displayId = displayId;
        this.source = source;
        this.observedUptimeMs = observedUptimeMs;
        this.rawSourceTimestampNanos = rawSourceTimestampNanos;
    }

    boolean isAtLeast(String expectedEpoch, long minimumSequence) {
        return epoch.equals(expectedEpoch) && minimumSequence > 0 && sequence >= minimumSequence;
    }

    Map<String, Object> fields(Disposition disposition) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("frameId", epoch + ":" + sequence);
        fields.put("epoch", epoch);
        fields.put("sequence", sequence);
        fields.put("displayId", displayId);
        fields.put("source", source.name());
        fields.put("disposition", disposition.name());
        fields.put("cached", disposition.cached);
        // Device uptime of acquisition / copy callback / legacy push, never a render timestamp.
        fields.put("observedUptimeMs", observedUptimeMs);
        fields.put("observation", source.observation);
        if (source == Source.IMAGE_READER && rawSourceTimestampNanos > 0) {
            // Producer-clock timestamp: keep the exact integer and do not compare against uptime.
            fields.put("sourceTimestampNanos", Long.toString(rawSourceTimestampNanos));
        }
        return fields;
    }

    String httpHeaders(Disposition disposition) {
        StringBuilder headers = new StringBuilder()
                .append("X-VD-Frame-Id: ").append(epoch).append(':').append(sequence).append("\r\n")
                .append("X-VD-Frame-Epoch: ").append(epoch).append("\r\n")
                .append("X-VD-Frame-Sequence: ").append(sequence).append("\r\n")
                .append("X-VD-Display-Id: ").append(displayId).append("\r\n")
                .append("X-VD-Frame-Source: ").append(source).append("\r\n")
                .append("X-VD-Frame-Disposition: ").append(disposition).append("\r\n")
                .append("X-VD-Frame-Cached: ").append(disposition.cached).append("\r\n")
                .append("X-VD-Frame-Observed-Uptime-Ms: ").append(observedUptimeMs).append("\r\n")
                .append("X-VD-Frame-Observation: ").append(source.observation).append("\r\n");
        if (source == Source.IMAGE_READER && rawSourceTimestampNanos > 0) {
            headers.append("X-VD-Frame-Source-Timestamp-Nanos: ").append(rawSourceTimestampNanos).append("\r\n");
        }
        return headers.toString();
    }
}
