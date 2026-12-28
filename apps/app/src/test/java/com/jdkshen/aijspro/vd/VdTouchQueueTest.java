package com.jdkshen.aijspro.vd;

import org.junit.Test;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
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
        VdTouchQueue queue = new VdTouchQueue(executor, (o,e) -> seen.add(e.action+":"+e.xs[0]+":"+e.time));
        queue.offer(VdTouchQueue.DOWN, 9, 1, 2, 100);
        for (int i=0;i<1000;i++) queue.offer(VdTouchQueue.MOVE, 9, i, 2, 101+i);
        queue.offer(VdTouchQueue.UP, 9, 1001, 2, 1200);
        queue.offer(VdTouchQueue.DOWN, 9, 4, 2, 1300);
        queue.offer(VdTouchQueue.CANCEL, 9, 4, 2, 1400);
        assertEquals(1, executor.work.size()); executor.run();
        assertEquals(Arrays.asList("0:1:100","2:999:1100","1:1001:1200","0:4:1300","3:4:1400"), seen);
    }

    @Test public void inputFailureDoesNotStrandReleaseAndCloseRejectsNewInput() {
        ManualExecutor executor = new ManualExecutor(); List<Integer> seen = new ArrayList<>();
        VdTouchQueue queue = new VdTouchQueue(executor, (o,e) -> {
            seen.add(e.action); if (e.action==VdTouchQueue.MOVE) throw new IllegalStateException("target gone");
        });
        queue.offer(VdTouchQueue.DOWN, 9, 0, 0, 1);
        queue.offer(VdTouchQueue.MOVE, 9, 1, 0, 2);
        queue.offer(VdTouchQueue.CANCEL, 9, 2, 0, 3); queue.close();
        queue.offer(VdTouchQueue.DOWN, 9, 3, 0, 4); executor.run();
        assertEquals(Arrays.asList(0,2,3),seen);
    }

    @Test public void aMoveAcceptedDuringInjectionIsDeliveredBeforeTheNewRelease() {
        ManualExecutor executor = new ManualExecutor(); List<Integer> seen = new ArrayList<>();
        final VdTouchQueue[] ref = new VdTouchQueue[1];
        ref[0] = new VdTouchQueue(executor, (o,e) -> {
            seen.add(e.action);
            if (e.action==VdTouchQueue.DOWN) { ref[0].offer(VdTouchQueue.MOVE,9,10,0,2); ref[0].offer(VdTouchQueue.UP,9,10,0,3); }
        });
        ref[0].offer(VdTouchQueue.DOWN,9,0,0,1); executor.run();
        assertEquals(Arrays.asList(0,2,1),seen);
        assertTrue(executor.work.isEmpty());
    }
    @Test public void queuedEventsRetainTheirSurfaceLease() {
        ManualExecutor executor=new ManualExecutor(); List<String> owners=new ArrayList<>();
        VdTouchQueue queue=new VdTouchQueue(executor,(o,e) -> owners.add(o));
        queue.offer("old",VdTouchQueue.DOWN,9,0,0,1);
        queue.offer("old",VdTouchQueue.MOVE,9,1,0,2);
        queue.offer("new",VdTouchQueue.MOVE,9,2,0,3);
        queue.offer("new",VdTouchQueue.UP,9,2,0,4); executor.run();
        assertEquals(Arrays.asList("old","old","new","new"),owners);
    }

    // ---- FLT-04: complete pointer snapshots instead of a single (x,y) pair ----

    @Test public void pointerSnapshotEdgesKeepEveryPointerAndTheirActionIndex() {
        ManualExecutor executor = new ManualExecutor(); List<String> seen = new ArrayList<>();
        VdTouchQueue queue = new VdTouchQueue(executor, (o,e) -> seen.add(e.action + "/" + e.actionIndex + "/"
                + Arrays.toString(e.pointerIds) + "/" + Arrays.toString(e.xs) + "/" + Arrays.toString(e.ys)
                + "/" + e.time));
        queue.offer("lease", VdTouchQueue.DOWN, 9, 0, new int[]{0}, new int[]{10}, new int[]{20}, 100);
        queue.offer("lease", VdTouchQueue.POINTER_DOWN, 9, 1, new int[]{0,1}, new int[]{10,30}, new int[]{20,40}, 110);
        queue.offer("lease", VdTouchQueue.MOVE, 9, 0, new int[]{0,1}, new int[]{12,32}, new int[]{22,42}, 120);
        queue.offer("lease", VdTouchQueue.MOVE, 9, 0, new int[]{0,1}, new int[]{13,33}, new int[]{23,43}, 130);
        queue.offer("lease", VdTouchQueue.POINTER_UP, 9, 0, new int[]{0,1}, new int[]{14,34}, new int[]{24,44}, 140);
        queue.offer("lease", VdTouchQueue.MOVE, 9, 0, new int[]{1}, new int[]{35}, new int[]{45}, 150);
        queue.offer("lease", VdTouchQueue.UP, 9, 0, new int[]{1}, new int[]{35}, new int[]{45}, 160);
        executor.run();
        assertEquals(Arrays.asList(
                "0/0/[0]/[10]/[20]/100",
                "4/1/[0, 1]/[10, 30]/[20, 40]/110",
                "2/0/[0, 1]/[13, 33]/[23, 43]/130",
                "5/0/[0, 1]/[14, 34]/[24, 44]/140",
                "2/0/[1]/[35]/[45]/150",
                "1/0/[1]/[35]/[45]/160"), seen);
    }

    @Test public void movesWithDifferentPointerSetsNeverCoalesce() {
        ManualExecutor executor = new ManualExecutor(); List<String> seen = new ArrayList<>();
        VdTouchQueue queue = new VdTouchQueue(executor, (o,e) -> seen.add(Arrays.toString(e.pointerIds)));
        queue.offer("lease", VdTouchQueue.MOVE, 9, 0, new int[]{0,1}, new int[]{1,2}, new int[]{3,4}, 10);
        queue.offer("lease", VdTouchQueue.MOVE, 9, 0, new int[]{0}, new int[]{5}, new int[]{6}, 11);
        queue.offer("lease", VdTouchQueue.MOVE, 9, 0, new int[]{0}, new int[]{7}, new int[]{8}, 12);
        executor.run();
        assertEquals(Arrays.asList("[0, 1]", "[0]"), seen);
    }

    @Test public void pointerSnapshotsAreCopiedSoCallerReuseCannotMutateQueuedEdges() {
        ManualExecutor executor = new ManualExecutor(); List<VdTouchQueue.Event> seen = new ArrayList<>();
        VdTouchQueue queue = new VdTouchQueue(executor, (o,e) -> seen.add(e));
        int[] ids = {0, 1}, xs = {3, 4}, ys = {5, 6};
        queue.offer("lease", VdTouchQueue.POINTER_DOWN, 9, 1, ids, xs, ys, 10);
        ids[0] = 7; xs[1] = 70; ys[0] = 80;
        executor.run();
        assertEquals(1, seen.size());
        assertArrayEquals(new int[]{0, 1}, seen.get(0).pointerIds);
        assertArrayEquals(new int[]{3, 4}, seen.get(0).xs);
        assertArrayEquals(new int[]{5, 6}, seen.get(0).ys);
        assertEquals(2, seen.get(0).pointerCount());
    }
}
