package com.jdkshen.aijspro.flutterpoc;

import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Keep one share in flight until the UI has actually consumed its prepared chooser. */
final class ApkShare {
    private final AtomicBoolean busy = new AtomicBoolean();

    void submit(Executor worker, Executor main, Callable<Runnable> prepare, Consumer<Throwable> done) {
        if (!busy.compareAndSet(false, true)) {
            done.accept(new IllegalStateException("正在校验 APK，请勿重复分享"));
            return;
        }
        try {
            worker.execute(() -> {
                final Runnable open;
                try {
                    open = prepare.call();
                } catch (Throwable error) {
                    main.execute(() -> finish(done, error));
                    return;
                }
                main.execute(() -> {
                    Throwable failure = null;
                    try {
                        open.run();
                    } catch (Throwable error) {
                        failure = error;
                    }
                    finish(done, failure);
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException error) {
            finish(done, error);
        }
    }

    private void finish(Consumer<Throwable> done, Throwable error) {
        busy.set(false);
        done.accept(error);
    }
}
