package com.jdkshen.aijspro.vd;

import org.junit.Test;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import static org.junit.Assert.*;

public class VdTouchQueueTest {
    private static final class ManualExecutor implements Executor {
        final ArrayDeque<Runnable> work = new ArrayDeque<>();
        @Override public void execute(Runnable command) { work.add(command); }
        void run() { while (!work.isEmpty()) work.remove().run(); }
    }

    @Test public void slowInjectionCoalescesMovesWithoutReorderingGestureEdges() {
        ManualExecutor executor = new ManualExecutor(); List<String> seen = new ArrayList<>();
        VdTouchQueue queue = new VdTouchQueue(executor, (o,a,d,x,y,t) -> seen.add(a+":"+x+":"+t));
        queue.offer(VdTouchQueue.DOWN, 9, 1, 2, 100);
        for (int i=0;i<1000;i++) queue.offer(VdTouchQueue.MOVE, 9, i, 2, 101+i);
        queue.offer(VdTouchQueue.UP, 9, 1001, 2, 1200);
        queue.offer(VdTouchQueue.DOWN, 9, 4, 2, 1300);
        queue.offer(VdTouchQueue.CANCEL, 9, 4, 2, 1400);
        assertEquals(1, executor.work.size()); executor.run();
        assertEquals(java.util.Arrays.asList("0:1:100","2:999:1100","1:1001:1200","0:4:1300","3:4:1400"), seen);
    }

    @Test public void inputFailureDoesNotStrandReleaseAndCloseRejectsNewInput() {
        ManualExecutor executor = new ManualExecutor(); List<Integer> seen = new ArrayList<>();
        VdTouchQueue queue = new VdTouchQueue(executor, (o,a,d,x,y,t) -> {
            seen.add(a); if (a==VdTouchQueue.MOVE) throw new IllegalStateException("target gone");
        });
        queue.offer(VdTouchQueue.DOWN, 9, 0, 0, 1);
        queue.offer(VdTouchQueue.MOVE, 9, 1, 0, 2);
        queue.offer(VdTouchQueue.CANCEL, 9, 2, 0, 3); queue.close();
        queue.offer(VdTouchQueue.DOWN, 9, 3, 0, 4); executor.run();
        assertEquals(java.util.Arrays.asList(0,2,3),seen);
    }

    @Test public void aMoveAcceptedDuringInjectionIsDeliveredBeforeTheNewRelease() {
        ManualExecutor executor = new ManualExecutor(); List<Integer> seen = new ArrayList<>();
        final VdTouchQueue[] ref = new VdTouchQueue[1];
        ref[0] = new VdTouchQueue(executor, (o,a,d,x,y,t) -> {
            seen.add(a);
            if (a==VdTouchQueue.DOWN) { ref[0].offer(VdTouchQueue.MOVE,d,10,0,2); ref[0].offer(VdTouchQueue.UP,d,10,0,3); }
        });
        ref[0].offer(VdTouchQueue.DOWN,9,0,0,1); executor.run();
        assertEquals(java.util.Arrays.asList(0,2,1),seen);
        assertTrue(executor.work.isEmpty());
    }
    @Test public void queuedEventsRetainTheirSurfaceLease() {
        ManualExecutor executor=new ManualExecutor(); List<String> owners=new ArrayList<>();
        VdTouchQueue queue=new VdTouchQueue(executor,(o,a,d,x,y,t) -> owners.add(o));
        queue.offer("old",VdTouchQueue.DOWN,9,0,0,1);
        queue.offer("old",VdTouchQueue.MOVE,9,1,0,2);
        queue.offer("new",VdTouchQueue.MOVE,9,2,0,3);
        queue.offer("new",VdTouchQueue.UP,9,2,0,4); executor.run();
        assertEquals(java.util.Arrays.asList("old","old","new","new"),owners);
    }

}
