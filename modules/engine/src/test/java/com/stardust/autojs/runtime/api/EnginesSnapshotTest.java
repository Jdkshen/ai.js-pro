package com.stardust.autojs.runtime.api;

import com.stardust.autojs.runtime.ScriptBridges;

import org.junit.Test;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class EnginesSnapshotTest {
    @Test
    public void removalWhileBridgeIteratesDoesNotInvalidateTheSnapshot() {
        Set<Object> engines = new LinkedHashSet<Object>() {
            @Override public Object[] toArray() {
                assertTrue("Take the snapshot under the registry lock", Thread.holdsLock(this));
                return super.toArray();
            }
        };
        Object first = new Object();
        Object second = new Object();
        engines.add(first);
        engines.add(second);

        Object result = Engines.toScriptArray(engines, new ScriptBridges() {
            @Override public Object toArray(Iterable source) {
                assertFalse("Never hold the registry lock across JS", Thread.holdsLock(engines));
                Iterator<?> iterator = source.iterator();
                assertSame(first, iterator.next());
                FutureTask<Boolean> exit = new FutureTask<>(() -> {
                    synchronized (engines) {
                        return engines.remove(second);
                    }
                });
                new Thread(exit).start();
                try {
                    assertTrue(exit.get(5, TimeUnit.SECONDS));
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                assertSame(second, iterator.next());
                assertFalse(iterator.hasNext());
                return this;
            }
        });
        assertTrue(result instanceof ScriptBridges);
        assertEquals(1, engines.size());
    }
}
