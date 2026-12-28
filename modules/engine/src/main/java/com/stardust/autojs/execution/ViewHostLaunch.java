package com.stardust.autojs.execution;

import androidx.annotation.Keep;

import com.stardust.autojs.ScriptEngineService;
import com.stardust.autojs.engine.ScriptEngine;

import java.lang.ref.WeakReference;

/** One controller-owned execution in :script, including the proxy for a Node slot.
 * Never retain an Activity/engine after it has unregistered or select by script path. */
@Keep
public final class ViewHostLaunch {
    private static final String TICKET = "aijs_viewhost_ticket";
    private final String ticket;
    private final int id;
    private final WeakReference<ScriptExecution> original;

    private ViewHostLaunch(String ticket, ScriptExecution execution) {
        this.ticket = ticket;
        id = execution.getId();
        original = new WeakReference<>(execution);
    }

    public static ViewHostLaunch capture(String ticket) {
        ScriptEngineService service = ScriptEngineService.getInstance();
        return service == null ? null : find(ticket, service.getScriptExecutions());
    }

    private static boolean owns(String ticket, ScriptExecution execution) {
        ExecutionConfig config = execution == null ? null : execution.getConfig();
        return config != null && "1".equals(config.getArgument("viewhost_headless"))
                && ticket.equals(config.getArgument(TICKET));
    }

    static ViewHostLaunch find(String ticket, Iterable<ScriptExecution> executions) {
        if (ticket == null || ticket.isEmpty()) return null;
        ViewHostLaunch match = null;
        for (ScriptExecution execution : executions) {
            if (!owns(ticket, execution)) continue;
            if (match != null) return null;
            match = new ViewHostLaunch(ticket, execution);
        }
        return match;
    }

    boolean matches(ScriptExecution current) {
        return current != null && current == original.get() && owns(ticket, current);
    }

    /** Only count removal of this exact execution from the service registry.
     * A reused numeric id does not refer to the original launch. */
    public boolean isReleased() {
        ScriptEngineService service = ScriptEngineService.getInstance();
        if (service == null) return false;
        ScriptExecution current = service.getScriptExecution(id);
        return current == null || current != original.get();
    }

    /** Called on the controller thread after the view has been restored. A true
     * result means a stop request was sent, not that engine teardown has completed. */
    public boolean requestStop() {
        ScriptEngineService service = ScriptEngineService.getInstance();
        if (service == null) throw new IllegalStateException("Script service unavailable");
        ScriptExecution execution = service.getScriptExecution(id);
        if (execution == null || execution != original.get()) return false;
        if (!matches(execution)) throw new IllegalStateException("ViewHost launch changed");
        if (execution instanceof ScriptExecuteActivity.ActivityScriptExecution) {
            ((ScriptExecuteActivity.ActivityScriptExecution) execution).viewHostStopRequested = true;
        }
        if (!service.stopExecution(execution)) {
            ScriptEngine engine = execution.getEngine();
            if (engine == null) return false;
            engine.forceStop();
        }
        return true;
    }
}
