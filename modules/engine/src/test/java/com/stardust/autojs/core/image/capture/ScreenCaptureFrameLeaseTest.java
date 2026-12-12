package com.stardust.autojs.core.image.capture;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.autojs.source.engine.android.JvmTestAssertions.assertThrows;

public class ScreenCaptureFrameLeaseTest {

    @Test
    public void rawExposureRemainsVisibleForTheLifetimeOfThatFrameOnly() {
        FakeFrame frame = new FakeFrame(7);
        ScreenCaptureFrameLease<FakeFrame> lease = new ScreenCaptureFrameLease<>(frame, FakeFrame::dispose);
        assertEquals(Integer.valueOf(7), lease.read(FakeFrame::getPixel));
        assertFalse(lease.isExposed());
        assertSame(frame, lease.expose());
        assertTrue(lease.read(ignored -> lease.isExposed()));
        lease.close();
        assertThrows(IllegalStateException.class, lease::expose);

        ScreenCaptureFrameLease<FakeFrame> replacement = new ScreenCaptureFrameLease<>(
                new FakeFrame(8), FakeFrame::dispose);
        assertFalse(replacement.isExposed());
        replacement.close();
    }

    @Test
    public void retiringFrameWaitsForConcurrentPixelRead() throws Exception {
        FakeFrame frame = new FakeFrame(7);
        ScreenCaptureFrameLease<FakeFrame> lease = new ScreenCaptureFrameLease<>(frame, FakeFrame::dispose);
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch finishReading = new CountDownLatch(1);
        CountDownLatch retiring = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> pixels = executor.submit(() -> lease.read(current -> {
                reading.countDown();
                await(finishReading);
                return current.getPixel();
            }));
            await(reading);
            Future<?> retirement = executor.submit(() -> {
                retiring.countDown();
                lease.close();
            });
            await(retiring);

            try {
                retirement.get(150, TimeUnit.MILLISECONDS);
                fail("Retirement completed during an active pixel read");
            } catch (TimeoutException expected) {
                assertEquals(0, frame.disposalCount.get());
            }

            finishReading.countDown();
            assertEquals(Integer.valueOf(7), pixels.get(5, TimeUnit.SECONDS));
            retirement.get(5, TimeUnit.SECONDS);
            assertTrue(lease.isClosed());
            assertEquals(1, frame.disposalCount.get());
        } finally {
            finishReading.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void resizingRetiresTheOldFrameAndKeepsTheReplacementReadable() {
        FakeFrame first = new FakeFrame(7);
        FakeFrame replacement = new FakeFrame(8);
        ScreenCaptureFrameLease<FakeFrame> oldLease = new ScreenCaptureFrameLease<>(first, FakeFrame::dispose);
        ScreenCaptureFrameLease<FakeFrame> newLease = new ScreenCaptureFrameLease<>(replacement, FakeFrame::dispose);

        assertEquals(Integer.valueOf(7), oldLease.read(FakeFrame::getPixel));
        oldLease.close();
        oldLease.close();

        assertTrue(oldLease.isClosed());
        assertEquals(1, first.disposalCount.get());
        assertThrows(IllegalStateException.class, () -> oldLease.read(frame -> {
            fail("A retired lease invoked the pixel reader");
            return null;
        }));
        assertFalse(newLease.isClosed());
        assertEquals(Integer.valueOf(8), newLease.read(FakeFrame::getPixel));

        newLease.close();
        assertEquals(1, replacement.disposalCount.get());
    }

    @Test
    public void pixelReadFailureLeavesFrameUsableAndReleasable() {
        FakeFrame frame = new FakeFrame(7);
        ScreenCaptureFrameLease<FakeFrame> lease = new ScreenCaptureFrameLease<>(frame, FakeFrame::dispose);
        IllegalArgumentException readFailure = new IllegalArgumentException("Invalid sample coordinate");

        try {
            lease.read(ignored -> { throw readFailure; });
            fail("Expected the read failure to propagate");
        } catch (IllegalArgumentException error) {
            assertSame(readFailure, error);
        }

        assertFalse(lease.isClosed());
        assertEquals(Integer.valueOf(7), lease.read(FakeFrame::getPixel));
        lease.close();
        assertEquals(1, frame.disposalCount.get());
    }

    @Test
    public void disposalFailureStillPermanentlyRetiresTheFrame() {
        FakeFrame frame = new FakeFrame(7);
        IllegalStateException closeFailure = new IllegalStateException("Frame backend failed during disposal");
        ScreenCaptureFrameLease<FakeFrame> lease = new ScreenCaptureFrameLease<>(frame, current -> {
            current.dispose();
            throw closeFailure;
        });

        try {
            lease.close();
        } catch (IllegalStateException error) {
            assertSame(closeFailure, error);
        }
        assertTrue(lease.isClosed());
        assertThrows(IllegalStateException.class, () -> lease.read(FakeFrame::getPixel));
        lease.close();
        assertEquals(1, frame.disposalCount.get());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue("Timed out waiting for the other thread", latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }

    private static final class FakeFrame {
        private final int pixel;
        private final AtomicInteger disposalCount = new AtomicInteger();

        FakeFrame(int pixel) {
            this.pixel = pixel;
        }

        int getPixel() {
            assertEquals("Frame was disposed during a read", 0, disposalCount.get());
            return pixel;
        }

        void dispose() {
            disposalCount.incrementAndGet();
        }
    }
}
