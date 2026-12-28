package com.stardust.autojs.runtime.api.shizuku;

import com.jdkshen.aijspro.adbkeepalive.IdlePolicy;
import com.jdkshen.aijspro.adbkeepalive.KeepAliveMode;
import java.util.function.LongSupplier;

/**
 * One idle deadline per dedicated service process. Acquire before creating a display
 * or admitting a command. Neither observing a display nor querying status is work.
 * The last release starts a new grace period. Closing cannot race a new admission.
 */
public final class ShellIdleGate {
    public static final long TIMEOUT_MS = 30_000L;
    private final IdlePolicy policy;

    public ShellIdleGate() { this(android.os.SystemClock::elapsedRealtime); }
    ShellIdleGate(LongSupplier clock) { policy = new IdlePolicy(clock); }

    void configure(String mode, boolean script) { policy.configure(KeepAliveMode.parse(mode), script); }
    public boolean acquire() { return policy.acquire(); }
    public void release() { policy.release(); }
    public boolean retireIfIdle() { return policy.retireIfIdle(); }
}
