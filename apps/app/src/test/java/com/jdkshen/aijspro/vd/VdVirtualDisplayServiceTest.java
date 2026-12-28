package com.jdkshen.aijspro.vd;

import android.os.Bundle;
import org.json.JSONObject;
import org.junit.Test;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** Tests the actual Binder implementation on the JVM without allocating Android displays. */
public class VdVirtualDisplayServiceTest {
    private final VdVirtualDisplayService root = new VdVirtualDisplayService(null, new Bundle());

    @Test public void slotsAreStableBoundedAndNotRecursive() throws Exception {
        assertEquals(3, IVdVirtualDisplay.MAX_SCREENS);
        assertSame(root, root.screen(1));
        VdVirtualDisplayService second = (VdVirtualDisplayService) root.screen(2);
        VdVirtualDisplayService third = (VdVirtualDisplayService) root.screen(3);
        assertNotSame(root, second);
        assertNotSame(root, third);
        assertNotSame(second, third);
        assertEquals(1, new JSONObject(root.status()).getInt("slot"));
        assertEquals(2, new JSONObject(second.status()).getInt("slot"));
        assertEquals(3, new JSONObject(third.status()).getInt("slot"));
        assertThrows(IllegalArgumentException.class, () -> root.screen(0));
        assertThrows(IllegalArgumentException.class, () -> root.screen(4));
        assertThrows(IllegalArgumentException.class, () -> second.screen(3));
        assertThrows(IllegalArgumentException.class, () -> third.screen(1));
    }

    @Test public void simultaneousClientsShareOneChild() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Future<?> a = pool.submit(() -> root.screen(3));
            Future<?> b = pool.submit(() -> root.screen(3));
            assertSame(a.get(3, TimeUnit.SECONDS), b.get(3, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test public void normalStopRetainsSlotsButServiceDestroyRevokesAll() {
        VdVirtualDisplayService second = (VdVirtualDisplayService) root.screen(2);
        VdVirtualDisplayService third = (VdVirtualDisplayService) root.screen(3);
        assertEquals("ERR VD_DISPLAY_CHANGED", second.stopOnDisplay(0));
        assertEquals("ERR VD_DISPLAY_CHANGED", second.stopOnDisplay(50));
        assertEquals("OK", second.stop());
        assertEquals("OK", root.stop());
        assertSame(second, root.screen(2));
        assertSame(third, root.screen(3));
        root.destroy();
        root.destroy();
        assertThrows(IllegalStateException.class, () -> root.screen(1));
        assertEquals("ERR VD_SERVICE_DESTROYED", second.start());
        assertEquals("ERR VD_SERVICE_DESTROYED", third.start());
    }
}
