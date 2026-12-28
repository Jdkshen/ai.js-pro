package com.jdkshen.aijspro.vd;

import java.util.Objects;

/**
 * One-slot, trailing-edge encoder. All methods except invalidate(), peek() and failure() run
 * on one owner event loop. This class owns every frame passed to offer(), including on rejection.
 * There is no periodic polling: a pending frame schedules at most one one-shot callback.
 */
public final class LatestFramePump<F extends AutoCloseable> {
  public interface Loop {
    void checkOwner();
    long uptimeMillis();
    boolean postDelayed(Runnable action, long delayMillis);
    void remove(Runnable action);
  }

  public interface Encoder<T> {
    byte[] encode(T frame) throws Exception;
  }

  interface PendingReader<T, R> {
    R read(T frame, long sequence, long observedUptimeMillis);
  }

  public interface Errors {
    void report(String code, Throwable error);
  }

  /** Optional short callback to update legacy service counters; never perform disk/Binder work. */
  public interface Published {
    void accept(Snapshot snapshot);
  }

  /** Immutable, atomic pixels + metadata. sourceTimestampNanos is opaque, NOT an uptime fence. */
  public static final class Snapshot {
    public final String epoch;
    public final long sequence;
    public final long observedUptimeMillis;
    public final long sourceTimestampNanos;
    public final long encodedUptimeMillis;
    private final byte[] jpeg;

    private Snapshot(String epoch, long sequence, long observed, long source, long encoded,
        byte[] bytes, Snapshot previous) {
      this.epoch = epoch;
      this.sequence = sequence;
      this.observedUptimeMillis = observed;
      this.sourceTimestampNanos = source;
      this.encodedUptimeMillis = encoded;
      // This storage never leaves the snapshot. Even an encoder reusing or
      // modifying the same byte[] cannot mutate an earlier observation.
      this.jpeg = previous != null && java.util.Arrays.equals(previous.jpeg, bytes)
          ? previous.jpeg : bytes.clone();
    }

    public byte[] copyJpeg() { return jpeg.clone(); }
    public int jpegBytes() { return jpeg.length; }
  }

  public static final class Failure {
    public final long sequence;
    public final String code;
    Failure(long sequence, String code) { this.sequence = sequence; this.code = code; }
  }

  private final String epoch;
  private final long intervalMillis;
  private final Loop loop;
  private final Encoder<F> encoder;
  private final Errors errors;
  private final Published published;
  private volatile boolean invalidated;
  private volatile Snapshot latest;
  private volatile Failure lastFailure;
  private F pending;
  private long pendingSequence;
  private long pendingObserved;
  private long pendingSourceTimestamp;
  private long sequence;
  private boolean attempted;
  private long lastAttempt;
  private boolean scheduled;
  private final Runnable tick = new Runnable() {
    @Override public void run() {
      loop.checkOwner();
      scheduled = false;
      encodePending();
    }
  };

  public LatestFramePump(String epoch, long intervalMillis, Loop loop, Encoder<F> encoder,
      Errors errors) {
    this(epoch, intervalMillis, loop, encoder, errors, snapshot -> {});
  }

  public LatestFramePump(String epoch, long intervalMillis, Loop loop, Encoder<F> encoder,
      Errors errors, Published published) {
    if (intervalMillis < 0) throw new IllegalArgumentException("intervalMillis < 0");
    this.epoch = Objects.requireNonNull(epoch);
    this.intervalMillis = intervalMillis;
    this.loop = Objects.requireNonNull(loop);
    this.encoder = Objects.requireNonNull(encoder);
    this.errors = Objects.requireNonNull(errors);
    this.published = Objects.requireNonNull(published);
  }

  public void offer(F frame, long sourceTimestampNanos) {
    loop.checkOwner();
    Objects.requireNonNull(frame);
    if (invalidated) { release(frame); return; }
    F replaced = pending;
    pending = frame;
    pendingSequence = ++sequence;
    pendingObserved = loop.uptimeMillis();
    pendingSourceTimestamp = sourceTimestampNanos;
    release(replaced);
    if (scheduled) return; // Do NOT keep pushing the deadline forward during animations.
    long elapsed = attempted ? loop.uptimeMillis() - lastAttempt : intervalMillis;
    long delay = Math.max(0L, intervalMillis - elapsed);
    scheduled = true;
    if (!loop.postDelayed(tick, delay)) {
      scheduled = false;
      fail(pendingSequence, "VD_FRAME_SCHEDULER_STOPPED", null);
      F rejected = pending;
      pending = null;
      release(rejected);
    }
  }

  /**
   * Owner-only, synchronous borrow. The reader must neither retain nor release the frame.
   * In particular it must leave the trailing JPEG and its original deadline intact.
   */
  <R> R readPending(PendingReader<F, R> reader) {
    loop.checkOwner();
    if (invalidated || pending == null) return null;
    return reader.read(pending, pendingSequence, pendingObserved);
  }

  /** Explicit screenshot bypasses JPEG throttle, but does not manufacture a new source buffer. */
  public void flush() {
    loop.checkOwner();
    if (scheduled) { loop.remove(tick); scheduled = false; }
    encodePending();
  }

  private void encodePending() {
    if (invalidated) { discardPending(); return; }
    F frame = pending;
    if (frame == null) return;
    long seq = pendingSequence;
    long observed = pendingObserved;
    long source = pendingSourceTimestamp;
    pending = null;
    attempted = true;
    lastAttempt = loop.uptimeMillis();
    try {
      byte[] bytes = encoder.encode(frame);
      if (bytes == null || bytes.length == 0) {
        fail(seq, "VD_FRAME_ENCODE_FAILED", null);
        return;
      }
      Snapshot completed = new Snapshot(epoch, seq, observed, source, loop.uptimeMillis(), bytes, latest);
      // invalidate() may race with encoding on another Binder thread. Readers also check it.
      if (!invalidated) {
        latest = completed;
        lastFailure = null;
        try {
          published.accept(completed);
        } catch (RuntimeException | OutOfMemoryError e) {
          fail(seq, "VD_FRAME_PUBLISH_FAILED", e);
        }
      }
    } catch (Exception | OutOfMemoryError e) {
      fail(seq, "VD_FRAME_ENCODE_FAILED", e);
    } finally {
      release(frame);
    }
  }

  private void fail(long seq, String code, Throwable error) {
    if (!invalidated) lastFailure = new Failure(seq, code);
    errors.report(code, error);
  }

  private void release(F frame) {
    if (frame == null) return;
    try { frame.close(); }
    catch (Exception e) { errors.report("VD_FRAME_CLOSE_FAILED", e); }
  }

  private void discardPending() {
    F frame = pending;
    pending = null;
    release(frame);
  }

  /** Immediate cross-thread revocation; teardown of resources still happens on the owner loop. */
  public void invalidate() {
    invalidated = true;
    latest = null;
  }

  public void closeOnOwner() {
    loop.checkOwner();
    invalidate();
    if (scheduled) { loop.remove(tick); scheduled = false; }
    discardPending();
  }

  public Snapshot peek() { return invalidated ? null : latest; }
  public Failure failure() { return invalidated ? null : lastFailure; }
}
