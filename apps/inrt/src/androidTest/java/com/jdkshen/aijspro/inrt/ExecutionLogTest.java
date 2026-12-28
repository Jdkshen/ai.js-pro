package com.jdkshen.aijspro.inrt;

import androidx.test.runner.AndroidJUnit4;

import com.stardust.autojs.ScriptEngineService;
import com.stardust.autojs.core.console.ConsoleImpl;
import com.stardust.autojs.execution.ExecutionConfig;
import com.stardust.autojs.execution.RunnableScriptExecution;
import com.stardust.autojs.execution.ScriptExecution;
import com.stardust.autojs.execution.SimpleScriptExecutionListener;
import com.stardust.autojs.script.StringScriptSource;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Exercise the template Application's real listener registrations, including engine cleanup. */
@RunWith(AndroidJUnit4.class)
public class ExecutionLogTest {
    @Test public void oneFinishPerRunAcrossEngines() throws Exception {
        for (String engine : new String[]{"rhino", "quickjs", "nodejs"}) {
            ScriptEngineService service = ScriptEngineService.getInstance();
            ConsoleImpl console = (ConsoleImpl) service.getGlobalConsole();
            String name = "finish-" + engine + "-" + UUID.randomUUID();
            StringScriptSource source = new StringScriptSource(name, "// @engine " + engine + "\n1 + 1;");
            AtomicReference<Throwable> failure = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            ExecutionConfig config = new ExecutionConfig();
            config.setLaunchOrigin(com.jdkshen.runtime.contract.RunRequest.Origin.STANDALONE);
            RunnableScriptExecution run = (RunnableScriptExecution) service.execute(source,
                    new SimpleScriptExecutionListener() {
                        @Override public void onException(ScriptExecution execution, Throwable error) {
                            failure.set(error);
                        }
                    }, config);
            run.whenRunFinished(done::countDown);
            try {
                assertTrue(engine, done.await(30, TimeUnit.SECONDS));
            } finally {
                if (done.getCount() != 0 && run.getEngine() != null) run.getEngine().forceStop();
            }
            assertNull(engine, failure.get());
            int starts = 0;
            int ends = 0;
            for (ConsoleImpl.LogEntry entry : console.snapshotLogs()) {
                String text = entry.content.toString();
                if (text.contains("开始运行[" + source + "]")) starts++;
                if (text.contains("[" + source + "]运行结束，用时")) ends++;
            }
            assertEquals(engine, 1, starts);
            assertEquals(engine, 1, ends);
        }
    }
}
