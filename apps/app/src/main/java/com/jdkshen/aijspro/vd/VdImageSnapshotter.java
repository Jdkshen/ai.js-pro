package com.jdkshen.aijspro.vd;

import android.graphics.Bitmap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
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
  // Owner-only state. A full immutable transport can also back the JPEG snapshot.
  private static final long SCRATCH_IDLE_MS = 2_000;
  private final VdFramePixels pixels = new VdFramePixels();
  private final Runnable trimScratch = pixels::clear;
  private Bitmap encodedPixels;
  private VdFrameReply.Shared<Bitmap> encodedShared;
  private byte[] encodedBytes;
  // A single read-only, reader-local transport, never an ImageReader buffer.
  private VdFrameReply.Shared<Bitmap> preview;
  // Only successive changes to the same region need a reusable staging bitmap.
  private Bitmap changing;
  private int stableReads;
  private int previewX, previewY;
  private long previewSequence;
  private final Runnable trimPreview = this::releasePreview;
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

  /** An owned bitmap, a Binder lease, or metadata if the caller has the pixels. */
  static final class Raw {
    final Bitmap bitmap;
    final long sequence;
    final long observed;
    final String error;
    final long compareNs;
    final long transportNs;
    final VdFrameReply.Shared<Bitmap> shared;
    final boolean transportHit;

    private Raw(Bitmap bitmap, long sequence, long observed, String error) {
      this(bitmap, sequence, observed, error, null, false, -1L, -1L);
    }

    private Raw(Bitmap bitmap, long sequence, long observed, String error,
                VdFrameReply.Shared<Bitmap> shared, boolean transportHit, long compareNs, long transportNs) {
      this.bitmap = bitmap;
      this.sequence = sequence;
      this.observed = observed;
      this.error = error;
      this.transportNs = transportNs;
      this.shared = shared;
      this.transportHit = transportHit;
      if (shared != null) shared.retain();
      this.compareNs = compareNs;
    }

    static Raw error(String code) { return new Raw(null, 0, 0, code); }
    void release() {
      if (shared != null) shared.release();
      else if (bitmap != null) bitmap.recycle();
    }
  }

  /** Drain once on owner without flushing or postponing the ordinary JPEG path. */
  Raw readRaw(int x, int y, int width, int height, long knownSequence, boolean compare,
              long timeoutMs, boolean binderReply) {
    if (closed.get()) return Raw.error("VD_FRAME_SOURCE_CHANGED");
    if (timeoutMs <= 0) return Raw.error("VD_FRAME_TIMEOUT");
    Looper caller = Looper.myLooper();
    if (caller != null && caller == Looper.getMainLooper()) return Raw.error("VD_FRAME_MAIN_THREAD_WAIT");
    if (caller == owner.getLooper()) return Raw.error("VD_FRAME_OWNER_THREAD_WAIT");
    if (readers.incrementAndGet() > options.maxConcurrentReads) {
      readers.decrementAndGet();
      return Raw.error("VD_FRAME_BUSY");
    }
    CountDownLatch done = new CountDownLatch(1);
    AtomicReference<Raw> result = new AtomicReference<>();
    Raw abandoned = Raw.error("VD_FRAME_TIMEOUT");
    Runnable request = () -> {
      if (result.get() != null) return;
      Raw value;
      try {
        value = rawOnOwner(x, y, width, height, knownSequence, compare, binderReply);
      } catch (RuntimeException | OutOfMemoryError error) {
        value = Raw.error("VD_FRAME_COPY_FAILED");
      }
      if (!result.compareAndSet(null, value)) value.release();
      done.countDown();
    };
    try {
      if (!owner.post(request)) return Raw.error("VD_FRAME_SCHEDULER_STOPPED");
      if (!done.await(Math.min(timeoutMs, options.readTimeoutMillis), TimeUnit.MILLISECONDS)) {
        return abandoned;
      }
      if (closed.get()) return Raw.error("VD_FRAME_SOURCE_CHANGED");
      return result.getAndSet(abandoned);
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      return Raw.error("VD_FRAME_INTERRUPTED");
    } finally {
      // A timeout may win after copying began or between publication and countDown().
      Raw left = result.getAndSet(abandoned);
      if (left != null) left.release();
      owner.removeCallbacks(request);
      readers.decrementAndGet();
    }
  }

  private Raw rawOnOwner(int x, int y, int width, int height, long knownSequence, boolean compare,
                         boolean binderReply) {
    if (closed.get()) return Raw.error("VD_FRAME_SOURCE_CHANGED");
    int w = width == 0 && height == 0 ? reader.getWidth() : width;
    int h = width == 0 && height == 0 ? reader.getHeight() : height;
    if (!VdFramePixels.validRegion(reader.getWidth(), reader.getHeight(), x, y, w, h)) {
      return Raw.error("VD_FRAME_INVALID_REGION");
    }
    if ((long) w * h > VdFramePixels.MAX_RAW_BYTES / 4) return Raw.error("VD_FRAME_TOO_LARGE");
    drain();
    if (acquireFailure != null) return Raw.error(acquireFailure);
    Raw pending = pump.readPending((image, sequence, observed) -> {
      if (sequence == knownSequence) return new Raw(null, sequence, observed, null);
      if (binderReply && Build.VERSION.SDK_INT >= 31 && VdNativePixels.isEnabled()) {
        return transport(image, sequence, observed, x, y, w, h, knownSequence, compare);
      }
      return new Raw(copy(image, x, y, w, h, null), sequence, observed, null);
    });
    if (pending != null) return pending;
    LatestFramePump.Failure failure = pump.failure();
    if (failure != null) return Raw.error(failure.code);
    LatestFramePump.Snapshot snapshot = pump.peek();
    if (snapshot == null) return Raw.error("VD_FRAME_NO_FRAME");
    Bitmap owned = null;
    if (knownSequence != snapshot.sequence) {
      if (encodedPixels == null) return Raw.error("VD_FRAME_RAW_NOT_AVAILABLE");
      if (binderReply && Build.VERSION.SDK_INT >= 31 && VdNativePixels.isEnabled()) {
        return transport(null, snapshot.sequence, snapshot.observedUptimeMillis,
            x, y, w, h, knownSequence, compare);
      }
      owned = Bitmap.createBitmap(encodedPixels, x, y, w, h);
      if (owned == encodedPixels) owned = encodedPixels.copy(Bitmap.Config.ARGB_8888, false);
      if (owned == null) return Raw.error("VD_FRAME_COPY_FAILED");
    }
    return new Raw(owned, snapshot.sequence, snapshot.observedUptimeMillis, null);
  }

  private void releasePreview() {
    releaseChanging();
    dropTransport();
  }

  private void releaseChanging() {
    if (changing != null) changing.recycle();
    changing = null;
    stableReads = 0;
  }

  private void dropTransport() {
    if (preview != null) preview.release();
    preview = null;
    previewSequence = 0;
  }

  private void armExpiry() {
    owner.removeCallbacks(trimPreview);
    if (!owner.postDelayed(trimPreview, SCRATCH_IDLE_MS)) releasePreview();
  }

  private boolean matchesRegion(int x, int y, int w, int h) {
    return preview != null && previewX == x && previewY == y
        && preview.value.getWidth() == w && preview.value.getHeight() == h;
  }

  private int matches(Image image, int x, int y, Bitmap expected) {
    int w = expected.getWidth(), h = expected.getHeight();
    Image.Plane plane = image.getPlanes()[0];
    ByteBuffer data = plane.getBuffer();
    int stride = plane.getRowStride();
    int start = VdFramePixels.checkedOffset(data, stride, plane.getPixelStride(),
        image.getWidth(), image.getHeight(), x, y, w, h);
    return VdNativePixels.matches(data, start, data.limit(), stride, w, h, expected);
  }

  // image == null means the JPEG tick consumed the Image. In that case the
  // snapshot's uncompressed pixels, never a decoded JPEG, are the source.
  @androidx.annotation.RequiresApi(31)
  private Raw transport(Image image, long seq, long observed, int x, int y, int w, int h,
                        long known, boolean compare) {
    long ns = -1, transportNs = -1;
    try {
      boolean sameRegion = matchesRegion(x, y, w, h);
      if (sameRegion) {
        boolean acknowledged = compare && known > 0 && known == previewSequence;
        long start = SystemClock.elapsedRealtimeNanos();
        int equal = seq == previewSequence ? 1 : image != null
            ? matches(image, x, y, preview.value)
            : VdNativePixels.matches(encodedPixels, x, y, preview.value);
        if (seq != previewSequence && equal >= 0) {
          long cost = SystemClock.elapsedRealtimeNanos() - start;
          if (acknowledged) ns = cost;
          else transportNs = cost;
        }
        if (equal == 1) {
          previewSequence = seq;
          if (changing != null && ++stableReads >= 3) releaseChanging();
          // Transport reuse is independent of cursor matching. A missing/old
          // cursor or compare=off still gets a new, independently owned parcel.
          if (acknowledged) return new Raw(null, seq, observed, null, null, false, ns, -1);
          return new Raw(preview.value, seq, observed, null, preview, true, -1, transportNs);
        }
      }
      if (!sameRegion) releaseChanging();
      dropTransport();
      stableReads = 0;
      boolean full = w == reader.getWidth() && h == reader.getHeight();
      boolean useEncoded = full && image == null;
      // On entry or a region switch, avoid allocating another full work bitmap
      // if the currently published JPEG already has exactly these raw pixels.
      if (full && image != null && !sameRegion && encodedPixels != null) {
        long start = SystemClock.elapsedRealtimeNanos();
        useEncoded = matches(image, 0, 0, encodedPixels) == 1;
        transportNs = SystemClock.elapsedRealtimeNanos() - start;
      }
      boolean reused = false;
      if (useEncoded && encodedShared != null) {
        encodedShared.retain();
        preview = encodedShared;
        reused = true;
      } else if (useEncoded) {
        preview = new VdFrameReply.Shared<>(encodedPixels.asShared(), Bitmap::recycle);
        useEncodedShared(preview);
      } else {
        Bitmap work = image == null ? Bitmap.createBitmap(encodedPixels, x, y, w, h)
            : changing != null ? changing : Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
          if (image != null && direct(image.getPlanes()[0], image, x, y, w, h, work, false) < 0)
            copy(image, x, y, w, h, work);
          preview = new VdFrameReply.Shared<>(work.asShared(), Bitmap::recycle);
          if (image != null && sameRegion && work != preview.value) changing = work;
        } finally {
          if (work != encodedPixels && work != changing && (preview == null || work != preview.value))
            work.recycle();
        }
      }
      previewX = x;
      previewY = y;
      previewSequence = seq;
      return new Raw(preview.value, seq, observed, null, preview, reused, ns, transportNs);
    } finally {
      if (preview != null) armExpiry();
      else releaseChanging();
    }
  }

  private void releaseEncoded() {
    if (encodedShared != null) encodedShared.release();
    else if (encodedPixels != null) encodedPixels.recycle();
    encodedShared = null;
    encodedPixels = null;
  }

  private void useEncodedShared(VdFrameReply.Shared<Bitmap> frame) {
    if (encodedShared == frame) return;
    frame.retain();
    releaseEncoded();
    encodedShared = frame;
    encodedPixels = frame.value;
  }

  /** Must be called before the service switches reader/surface; the handler must still be alive. */
  @Override public void close() {
    if (!closed.compareAndSet(false, true)) return;
    pump.invalidate(); // prevents publication from an old epoch even during an encode.
    Runnable cleanup = () -> {
      try {
        reader.setOnImageAvailableListener(null, null);
      } finally {
        try {
          pump.closeOnOwner();
          releaseEncoded();
          encodedBytes = null;
          owner.removeCallbacks(trimScratch);
          pixels.clear();
          owner.removeCallbacks(trimPreview);
          releasePreview();
        }
        finally { reader.close(); }
      }
    };
    if (Looper.myLooper() == owner.getLooper()) cleanup.run();
    else if (!owner.post(cleanup)) {
      // Do NOT close an Image/reader concurrently with a live encode, or claim teardown succeeded.
      Log.e("VdSnapshot", "VD_FRAME_CLEANUP_REJECTED: owner must outlive snapshotter");
    }
  }

  private int direct(Image.Plane plane, Image image, int x, int y, int width, int height,
                     Bitmap bitmap, boolean compare) {
    ByteBuffer data = plane.getBuffer();
    int stride = plane.getRowStride();
    int start = VdFramePixels.checkedOffset(data, stride, plane.getPixelStride(),
        image.getWidth(), image.getHeight(), x, y, width, height);
    return VdNativePixels.copy(data, start, data.limit(), stride, width, height, bitmap, compare);
  }

  private Bitmap copy(Image image, int x, int y, int width, int height, Bitmap destination) {
    Image.Plane plane = image.getPlanes()[0];
    Bitmap bitmap = destination != null ? destination
        : Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    try {
      bitmap.copyPixelsFromBuffer(pixels.pack(plane.getBuffer(), plane.getRowStride(),
          plane.getPixelStride(), image.getWidth(), image.getHeight(), x, y, width, height));
      return bitmap;
    } catch (RuntimeException | OutOfMemoryError error) {
      if (destination == null) bitmap.recycle();
      throw error;
    } finally {
      // Padded 1080p frames can otherwise allocate a 10 MiB direct buffer per request.
      // One idle callback drops only the scratch, never the final static snapshot.
      if (pixels.hasScratch()) {
        owner.removeCallbacks(trimScratch);
        if (!owner.postDelayed(trimScratch, SCRATCH_IDLE_MS)) pixels.clear();
      }
    }
  }

  private byte[] encode(Image image, int quality) {
    byte[] previous = encodedBytes;
    encodedBytes = null;
    int w = image.getWidth(), h = image.getHeight();
    // Share a full transport with the JPEG path only after proving equality.
    // Never overwrite a parcel in flight, or replace the last JPEG's raw
    // snapshot with an unencoded pending frame.
    if (matchesRegion(0, 0, w, h) && matches(image, 0, 0, preview.value) == 1) {
      boolean unchanged = previous != null && (encodedShared == preview
          || VdNativePixels.matches(encodedPixels, 0, 0, preview.value) == 1);
      useEncodedShared(preview);
      encodedBytes = unchanged ? previous : compress(encodedPixels, quality);
      return encodedBytes;
    }
    if (encodedShared != null) {
      if (previous != null && encodedShared != preview && matches(image, 0, 0, encodedPixels) == 1) {
        encodedBytes = previous;
        return previous;
      }
      releaseEncoded();
      previous = null;
    }
    Bitmap bitmap = encodedPixels;
    // Use the stride-aware path on the first image too, without allocating a
    // full-size packed buffer for padded rows. Java packing remains the fallback.
    if (bitmap == null) bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    try {
      int state = VdNativePixels.isEnabled()
          ? direct(image.getPlanes()[0], image, 0, 0, w, h, bitmap, previous != null) : -1;
      if (state == 1 && previous != null) {
        // Same pixels, same reader and quality. Publish this Image's metadata on schedule.
        encodedBytes = previous;
        return previous;
      }
      if (state < 0) copy(image, 0, 0, w, h, bitmap);
      byte[] output = compress(bitmap, quality);
      if (bitmap.getAllocationByteCount() <= VdFramePixels.MAX_RAW_BYTES) encodedPixels = bitmap;
      if (output.length > 0 && bitmap == encodedPixels) encodedBytes = output;
      return output;
    } finally {
      if (bitmap != encodedPixels) bitmap.recycle();
    }
  }

  private final VdJpegEncoder encoder = new VdJpegEncoder();
  private byte[] compress(Bitmap bitmap, int quality) { return encoder.encode(bitmap, quality); }
}
