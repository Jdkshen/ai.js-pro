package com.jdkshen.aijspro.vd;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * L-03：脚本截图 pipe 的写端必须有界。
 *
 * openScriptFrame 的 3 个许可不能永久绑定在“读端拿到 fd 不读不关”的写线程上：
 * 写线程超过 {@link #DEFAULT_TIMEOUT_MILLIS} 仍没写完，就关闭 pipe 两端（阻塞的 write 立刻失败），
 * 并释放该许可恰好一次。写线程正常完成、写失败、超时回收三条路径谁先到谁释放，晚到的路径不会再 release。
 */
final class VdScriptFrameWrite {
    static final long DEFAULT_TIMEOUT_MILLIS = 8_000L;

    /** 一个信号量许可的幂等释放令牌：无论多少条回收路径竞争，semaphore.release() 至多调用一次。 */
    static final class Permit {
        private final java.util.concurrent.Semaphore semaphore;
        private final AtomicBoolean released = new AtomicBoolean();

        Permit(java.util.concurrent.Semaphore semaphore) {
            this.semaphore = semaphore;
        }

        void releaseOnce() {
            if (released.compareAndSet(false, true)) semaphore.release();
        }

        boolean isReleased() {
            return released.get();
        }
    }

    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "vd-script-frame-timeout");
        thread.setDaemon(true);
        return thread;
    });

    private VdScriptFrameWrite() { }

    /**
     * 起一个写线程并启动 deadline。
     *
     * @param out         pipe 写端；本方法接管它的关闭（写线程退出时 close）
     * @param closeBoth   超时/写失败时关闭 pipe 两端；可能是超时线程与写线程先后/同时调用
     * @param permit      该次写入占用的许可；本方法保证至多释放一次（启动失败时也会释放）
     * @return 写线程
     */
    static Thread start(String name, OutputStream out, byte[] payload, Runnable closeBoth,
                        Permit permit, long timeoutMillis) {
        // 超时回收与写线程退出可能同时发生：用同一把 closeGate 串行化“关闭写端”，
        // 避免两个线程同时 close 同一个 ParcelFileDescriptor。
        final Object closeGate = new Object();
        AtomicBoolean closed = new AtomicBoolean();
        Runnable closeBothOnce = () -> {
            synchronized (closeGate) {
                if (!closed.compareAndSet(false, true)) return;
                try { closeBoth.run(); } catch (RuntimeException ignored) { }
            }
        };
        AtomicBoolean finished = new AtomicBoolean();
        AtomicReference<ScheduledFuture<?>> deadline = new AtomicReference<>();
        Runnable finish = () -> {
            if (!finished.compareAndSet(false, true)) return;
            ScheduledFuture<?> pending = deadline.getAndSet(null);
            if (pending != null) pending.cancel(false);
            permit.releaseOnce();
        };
        Thread writer = new Thread(() -> {
            try {
                out.write(payload);
                // 数据已经全部交给 pipe：取消 deadline，之后不会再回收一个正在正常读取的 fd。
                ScheduledFuture<?> pending = deadline.getAndSet(null);
                if (pending != null) pending.cancel(false);
            } catch (IOException | RuntimeException failed) {
                // 读端先关，或超时回收关闭了两端：把 peer 也收掉，随后释放许可。
                closeBothOnce.run();
            } finally {
                // 超时/写失败已经通过 closeBoth 关掉写端时不再重复 close；正常写完才 close 写端。
                synchronized (closeGate) {
                    if (!closed.get()) {
                        try { out.close(); } catch (IOException | RuntimeException ignored) { }
                    }
                }
                finish.run();
            }
        }, name);
        writer.setDaemon(true);
        try {
            ScheduledFuture<?> scheduled = TIMER.schedule(() -> {
                closeBothOnce.run();
                finish.run();
            }, timeoutMillis, TimeUnit.MILLISECONDS);
            deadline.set(scheduled);
            writer.start();
            return writer;
        } catch (Throwable failed) {
            ScheduledFuture<?> scheduled = deadline.getAndSet(null);
            if (scheduled != null) scheduled.cancel(false);
            closeBothOnce.run();
            finish.run();
            throw failed;
        }
    }
}
