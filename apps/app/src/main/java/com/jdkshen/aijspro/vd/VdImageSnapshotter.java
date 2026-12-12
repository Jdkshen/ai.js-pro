package com.jdkshen.aijspro.vd;

import android.graphics.Bitmap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Android adapter for the ImageReader path ONLY. It owns the reader supplied to it. */
public final class VdImageSnapshotter implements AutoCloseable {
  public static final class Options {
    public static final long DEFAULT_INTERVAL_MILLIS = 700L;
    public static final long DEFAULT_READ_TIMEOUT_MILLIS = 2500L;
    public static final int DEFAULT_JPEG_QUALITY = 70;
    public static final int DEFAULT_MAX_CONCURRENT_READS = 16;

    public final long intervalMillis;
    public final long readTimeoutMillis;
    public final int jpegQuality;
    public final int maxConcurrentReads;
    public Options(long intervalMillis, long readTimeoutMillis, int jpegQuality,
        int maxConcurrentReads) {
      if (intervalMillis < 0 || readTimeoutMillis <= 0 || jpegQuality < 0 || jpegQuality > 100
          || maxConcurrentReads < 1) throw new IllegalArgumentException("invalid snapshot options");
      this.intervalMillis = intervalMillis;
      this.readTimeoutMillis = readTimeoutMillis;
      this.jpegQuality = jpegQuality;
      this.maxConcurrentReads = maxConcurrentReads;
    }
  }

  public static final class Read {
    public final String error;
    public final String disposition;
    public final LatestFramePump.Snapshot snapshot;
    private Read(String error, String disposition, LatestFramePump.Snapshot snapshot) {
      this.error = error;
      this.disposition = disposition;
      this.snapshot = snapshot;
    }
    private static Read error(String code) { return new Read(code, null, null); }
  }

  private final Handler owner;
  private final ImageReader reader;
  private final Options options;
  private final LatestFramePump<Image> pump;
  private final AtomicBoolean closed = new AtomicBoolean();
  private final AtomicInteger readers = new AtomicInteger();
  private volatile String acquireFailure;

  public VdImageSnapshotter(String epoch, ImageReader reader, Handler owner, Options options) {
    this(epoch, reader, owner, options, snapshot -> {});
  }

  public VdImageSnapshotter(String epoch, ImageReader reader, Handler owner, Options options,
      LatestFramePump.Published published) {
    this.reader = Objects.requireNonNull(reader);
    this.owner = Objects.requireNonNull(owner);
    this.options = Objects.requireNonNull(options);
    if (owner.getLooper() == Looper.getMainLooper()) {
      throw new IllegalArgumentException("snapshot owner must not be the UI looper");
    }
    this.pump = new LatestFramePump<>(epoch, options.intervalMillis,
        new LatestFramePump.Loop() {
          @Override public void checkOwner() {
            if (Looper.myLooper() != VdImageSnapshotter.this.owner.getLooper()) {
              throw new IllegalStateException("VD_FRAME_WRONG_OWNER");
            }
          }
          @Override public long uptimeMillis() { return SystemClock.uptimeMillis(); }
          @Override public boolean postDelayed(Runnable r, long delay) {
            return VdImageSnapshotter.this.owner.postDelayed(r, delay);
          }
          @Override public void remove(Runnable r) {
            VdImageSnapshotter.this.owner.removeCallbacks(r);
          }
        }, image -> encode(image, options.jpegQuality),
        (code, error) -> Log.w("VdSnapshot", code, error), published);
    reader.setOnImageAvailableListener(source -> {
      if (!closed.get() && source == this.reader) drain();
    }, owner);
  }

  private void drain() {
    Image image = null;
    try {
      if (closed.get()) return;
      image = reader.acquireLatestImage();
      if (image == null) return;
      long sourceTimestamp = image.getTimestamp();
      Image owned = image;
      image = null; // offer() takes ownership, including scheduler rejection and invalidation.
      pump.offer(owned, sourceTimestamp);
      acquireFailure = null;
    } catch (Exception | OutOfMemoryError e) {
      acquireFailure = "VD_FRAME_ACQUIRE_FAILED";
      Log.w("VdSnapshot", acquireFailure, e);
    } finally {
      if (image != null) image.close();
    }
  }

  /**
   * One bounded queue drain + flush, not a polling loop and not a UI-completion fence.
   * No new buffer on a static screen returns the cached snapshot with an explicit disposition.
   * Timeout/interruption/encode error never silently falls back to the old JPEG.
   */
  public Read readLatest() {
    if (closed.get()) return Read.error("VD_FRAME_SOURCE_CHANGED");
    Looper caller = Looper.myLooper();
    if (caller != null && caller == Looper.getMainLooper()) return Read.error("VD_FRAME_MAIN_THREAD_WAIT");
    if (caller == owner.getLooper()) return Read.error("VD_FRAME_OWNER_THREAD_WAIT");
    if (readers.incrementAndGet() > options.maxConcurrentReads) {
      readers.decrementAndGet();
      return Read.error("VD_FRAME_BUSY");
    }
    LatestFramePump.Snapshot before = pump.peek();
    final long beforeSequence = before == null ? 0 : before.sequence;
    CountDownLatch done = new CountDownLatch(1);
    AtomicBoolean cancelled = new AtomicBoolean();
    AtomicReference<Read> result = new AtomicReference<>();
    Runnable request = () -> {
      try {
        if (cancelled.get()) return;
        if (closed.get()) { result.set(Read.error("VD_FRAME_SOURCE_CHANGED")); return; }
        drain();
        pump.flush();
        if (closed.get()) { result.set(Read.error("VD_FRAME_SOURCE_CHANGED")); return; }
        if (acquireFailure != null) { result.set(Read.error(acquireFailure)); return; }
        LatestFramePump.Failure failure = pump.failure();
        if (failure != null) { result.set(Read.error(failure.code)); return; }
        LatestFramePump.Snapshot snapshot = pump.peek();
        result.set(snapshot == null ? Read.error("VD_FRAME_NO_FRAME") : new Read(null,
            snapshot.sequence > beforeSequence ? "UPDATED_AVAILABLE" : "CACHED_NO_NEW_BUFFER",
            snapshot));
      } finally {
        done.countDown();
      }
    };
    try {
      if (!owner.post(request)) return Read.error("VD_FRAME_SCHEDULER_STOPPED");
      if (!done.await(options.readTimeoutMillis, TimeUnit.MILLISECONDS)) {
        return Read.error("VD_FRAME_TIMEOUT");
      }
      if (closed.get()) return Read.error("VD_FRAME_SOURCE_CHANGED");
      Read completed = result.get();
      return completed == null ? Read.error("VD_FRAME_INTERNAL") : completed;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Read.error("VD_FRAME_INTERRUPTED");
    } finally {
      cancelled.set(true);
      owner.removeCallbacks(request);
      readers.decrementAndGet();
    }
  }

  public LatestFramePump.Snapshot peek() { return closed.get() ? null : pump.peek(); }

  /** Must be called before the service switches reader/surface; the handler must still be alive. */
  @Override public void close() {
    if (!closed.compareAndSet(false, true)) return;
    pump.invalidate(); // prevents publication from an old epoch even during an encode.
    Runnable cleanup = () -> {
      try {
        reader.setOnImageAvailableListener(null, null);
      } finally {
        try { pump.closeOnOwner(); }
        finally { reader.close(); }
      }
    };
    if (Looper.myLooper() == owner.getLooper()) cleanup.run();
    else if (!owner.post(cleanup)) {
      // Do NOT close an Image/reader concurrently with a live encode, or claim teardown succeeded.
      Log.e("VdSnapshot", "VD_FRAME_CLEANUP_REJECTED: owner must outlive snapshotter");
    }
  }

  private static int checkedInt(long value) {
    if (value < 0 || value > Integer.MAX_VALUE) throw new IllegalArgumentException("RGBA overflow");
    return (int) value;
  }

  private static byte[] encode(Image image, int quality) throws Exception {
    Image.Plane plane = image.getPlanes()[0];
    int width = image.getWidth();
    int height = image.getHeight();
    int rowBytes = checkedInt((long) width * 4);
    int totalBytes = checkedInt((long) rowBytes * height);
    if (plane.getPixelStride() != 4 || plane.getRowStride() < rowBytes) {
      throw new IllegalArgumentException("unsupported RGBA strides");
    }
    ByteBuffer source = plane.getBuffer().duplicate();
    int base = source.position();
    long needed = (long) base + (long) (height - 1) * plane.getRowStride() + rowBytes;
    if (needed > source.limit()) throw new IllegalArgumentException("short RGBA buffer");
    ByteBuffer pixels;
    if (plane.getRowStride() == rowBytes) {
      source.limit(checkedInt((long) base + totalBytes));
      pixels = source.slice();
    } else {
      // Last row need not include padding: avoid copyPixelsFromBuffer on a padded bitmap.
      pixels = ByteBuffer.allocateDirect(totalBytes);
      for (int y = 0; y < height; y++) {
        int start = checkedInt((long) base + (long) y * plane.getRowStride());
        ByteBuffer row = source.duplicate();
        row.position(start);
        row.limit(checkedInt((long) start + rowBytes));
        pixels.put(row);
      }
      pixels.flip();
    }
    Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    try {
      bitmap.copyPixelsFromBuffer(pixels);
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bytes)) {
        throw new IllegalStateException("JPEG compression returned false");
      }
      return bytes.toByteArray();
    } finally {
      bitmap.recycle();
    }
  }
}
