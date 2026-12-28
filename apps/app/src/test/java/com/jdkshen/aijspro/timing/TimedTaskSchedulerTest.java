package com.jdkshen.aijspro.timing;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TimedTaskSchedulerTest {
    @Test public void pathOnlySubmissionMustNotDropLoopsOrDelays() {
        TimedTask task = new TimedTask();
        assertTrue(TimedTaskScheduler.canRunByPath(task));
        task.setLoopTimes(0);
        assertFalse("continuous loop", TimedTaskScheduler.canRunByPath(task));
        task.setLoopTimes(3);
        assertFalse(TimedTaskScheduler.canRunByPath(task));
        task.setLoopTimes(1);
        task.setDelay(100);
        assertFalse(TimedTaskScheduler.canRunByPath(task));
        task.setDelay(0);
        task.setInterval(100);
        assertFalse(TimedTaskScheduler.canRunByPath(task));
    }
}
