package com.stardust.autojs.core.image.capture;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/** Protects a capture frame while a caller synchronously copies its pixels. */
public final class ScreenCaptureFrameLease<T> implements AutoCloseable {
    private final Consumer<T> disposal;
    private T frame;
    private boolean exposed;

    public ScreenCaptureFrameLease(T frame, Consumer<T> disposal) {
        this.frame = Objects.requireNonNull(frame);
        this.disposal = Objects.requireNonNull(disposal);
    }

    /** The callback must finish using the frame and its buffers before it returns. */
    public synchronized <R> R read(Function<T, R> reader) {
        if (frame == null) {
            throw new IllegalStateException("Screen capture frame has been retired");
        }
        return reader.apply(frame);
    }

    public synchronized boolean isClosed() {
        return frame == null;
    }

    /** Hand out the legacy raw frame. Its buffers can now change outside of a read. */
    public synchronized T expose() {
        return read(value -> {
            exposed = true;
            return value;
        });
    }

    public synchronized boolean isExposed() {
        return exposed;
    }

    /** Only the owner closes the lease. Any in-progress read completes first. */
    @Override
    public synchronized void close() {
        T current = frame;
        if (current != null) {
            frame = null;
            disposal.accept(current);
        }
    }
}
