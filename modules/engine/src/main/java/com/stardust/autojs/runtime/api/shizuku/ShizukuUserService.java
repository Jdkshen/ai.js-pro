package com.stardust.autojs.runtime.api.shizuku;

import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.system.Os;
import android.system.OsConstants;
import androidx.annotation.Keep;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs only in Shizuku's separately created shell/root process, never the app process. */
@Keep
public final class ShizukuUserService extends IShizukuUserService.Stub {
    private final Set<Job> jobs = Collections.newSetFromMap(new ConcurrentHashMap<Job, Boolean>());
    private final ScheduledExecutorService idle = Executors.newSingleThreadScheduledExecutor();
    private final ShellIdleGate usage = new ShellIdleGate();
    private final AtomicBoolean closing = new AtomicBoolean();
    private final int allowedAppUid;
    private boolean continuous;
    private FutureTask<IBinder> virtualDisplay;
    @Keep public ShizukuUserService() { this(-1); }

    ShizukuUserService(int allowedAppUid) {
        this.allowedAppUid = allowedAppUid;
        if (allowedAppUid == -1) startExpiry(null);
    }

    /** Start the internal deadline only after the ownership handshake. */
    void startExpiry(android.os.ResultReceiver notice) {
        idle.scheduleWithFixedDelay(() -> {
            synchronized (ShizukuUserService.this) {
                if (closing.get() || !jobs.isEmpty() || !usage.retireIfIdle()) return;
                try {
                    if (notice != null) notice.send(0, null);
                } finally { destroy(); }
            }
        }, ShellIdleGate.TIMEOUT_MS, 1000, TimeUnit.MILLISECONDS);
    }

    @Override public synchronized void configureKeepAlive(String mode, boolean taskActive) {
        enforceCaller();
        if (allowedAppUid < 10000 || closing.get())
            throw new IllegalStateException("仅运行中的内置 ADB 支持保活");
        usage.configure(mode, taskActive);
        continuous = com.jdkshen.aijspro.adbkeepalive.KeepAliveMode.CONTINUOUS.id.equals(mode);
    }

    private void enforceCaller() {
        if (!InternalAdbPolicy.allowsCaller(allowedAppUid, Binder.getCallingUid(), Binder.getCallingPid(), android.os.Process.myPid()))
            throw new SecurityException("内置ADB仅服务启动应用UID");
    }
    /** The app owns the display interface. Never accept a class name, code path or UID over IPC. */
    @Override public IBinder virtualDisplay() {
        enforceCaller();
        if (allowedAppUid < 10_000 || android.os.Process.myUid() != InternalAdbPolicy.SHELL_UID)
            throw new SecurityException("虚拟屏需要已激活的内置 ADB 服务");
        final FutureTask<IBinder> task;
        synchronized (this) {
            if (closing.get()) throw new IllegalStateException("内置 ADB 服务正在停止");
            if (virtualDisplay == null) {
                if (!usage.acquire()) throw new IllegalStateException("服务正在释放");
                // ActivityThread and display services must be initialized on the broker's main looper.
                FutureTask<IBinder> create = new FutureTask<>(() -> {
                    try {
                        Class<?> type = Class.forName("com.jdkshen.aijspro.vd.VdVirtualDisplayService");
                        return (IBinder) type.getMethod("forInternalAdb", int.class, ShellIdleGate.class)
                                .invoke(null, allowedAppUid, usage);
                    } finally { usage.release(); }
                });
                if (!new android.os.Handler(android.os.Looper.getMainLooper()).post(create)) {
                    usage.release();
                    throw new IllegalStateException("内置 ADB 主线程不可用");
                }
                virtualDisplay = create;
            }
            task = virtualDisplay;
        }
        try {
            IBinder result = task.get(8, TimeUnit.SECONDS);
            if (closing.get() || result == null) throw new IllegalStateException("内置 ADB 虚拟屏不可用");
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("内置 ADB 虚拟屏绑定已取消");
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("内置 ADB 虚拟屏初始化超时");
        } catch (java.util.concurrent.ExecutionException e) {
            synchronized (this) { if (virtualDisplay == task) virtualDisplay = null; }
            Throwable cause = e.getCause();
            if (cause instanceof java.lang.reflect.InvocationTargetException && cause.getCause() != null)
                cause = cause.getCause();
            android.util.Log.w("InternalAdb", "Virtual display initialization failed", cause);
            throw new IllegalStateException("内置 ADB 虚拟屏初始化失败 (" + cause.getClass().getSimpleName() + ")");
        }
    }
    private void admit(Job job) throws IOException {
        if (closing.get() || jobs.size() >= 16) throw new IOException("Shizuku执行任务已满或服务正在停止");
        if (!usage.acquire()) throw new IOException("服务正在释放");
        jobs.add(job);
    }
    @Override public synchronized IShizukuProcess start(String[] argv, String[] environment, String directory, boolean merge, IBinder owner) {
        enforceCaller();
        try {
            if (closing.get() || jobs.size() >= 16) throw new IOException("Shizuku执行任务已满或服务正在停止");
            ShizukuCommands.argv(argv);
            ShellJob job = new ShellJob(owner, argv, environment, directory, merge); admit(job); job.begin(); return job;
        } catch (IOException error) { throw new IllegalStateException(error.getMessage(), error); }
    }
    @Override public synchronized IShizukuProcess install(ParcelFileDescriptor[] files, long[] sizes, String[] options, IBinder owner) {
        enforceCaller();
        try {
            if (closing.get() || jobs.size() >= 16) throw new IOException("Shizuku执行任务已满或服务正在停止");
            if (files == null || sizes == null || files.length < 1 || files.length > 128 || sizes.length != files.length)
                throw new IOException("APK文件列表无效");
            List<String> parsed = ShizukuCommands.installOptions(options, Binder.getCallingUid() / 100000);
            long total = 0;
            for (int i = 0; i < files.length; i++) {
                if (files[i] == null || sizes[i] <= 0 || sizes[i] > Long.MAX_VALUE - total) throw new IOException("APK长度无效");
                total += sizes[i];
            }
            InstallJob job = new InstallJob(owner, files, sizes, parsed, total); admit(job); job.begin(); return job;
        } catch (IOException | RuntimeException error) {
            if (files != null) for (ParcelFileDescriptor file : files) close(file);
            throw new IllegalStateException(error.getMessage(), error);
        }
    }
    @Override public synchronized void destroy() {
        enforceCaller();
        shutdown(null);
    }

    /** Only the in-process owner death callback can supply this action. A stop,
     * normal idle expiry or interactive cancellation always terminates directly. */
    synchronized void ownerGone(Runnable replace) {
        shutdown(continuous ? replace : null);
    }

    private void shutdown(Runnable replace) {
        if (!closing.compareAndSet(false, true)) return;
        idle.shutdownNow();
        for (Job job : jobs) job.destroy();
        FutureTask<IBinder> displays = virtualDisplay;
        new Thread(() -> {
            long deadline = System.nanoTime() + 10_000_000_000L;
            // Cleanup must not block the broker's main looper or the calling binder.
            if (displays != null) {
                try {
                    IBinder root = displays.get(2, TimeUnit.SECONDS);
                    // Same-process service, no remotely supplied implementation.
                    root.getClass().getMethod("destroy").invoke(root);
                } catch (Exception ignored) { /* Process exit also releases owned displays. */ }
            }
            while (!jobs.isEmpty() && System.nanoTime() < deadline) try { Thread.sleep(25); } catch (InterruptedException ignored) { break; }
            try {
                if (replace != null && jobs.isEmpty()) replace.run();
            } finally {
                // This is the dedicated UserService process, not Application/Node/MCP.
                System.exit(0);
            }
        }, "shizuku-service-destroy").start();
    }
    private abstract class Job extends IShizukuProcess.Stub {
        final IBinder owner;
        final AtomicBoolean cancelled = new AtomicBoolean();
        final CountDownLatch complete = new CountDownLatch(1);
        final ParcelFileDescriptor[] out = ParcelFileDescriptor.createPipe(), err = ParcelFileDescriptor.createPipe();
        final OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(out[1]);
        final OutputStream error = new ParcelFileDescriptor.AutoCloseOutputStream(err[1]);
        volatile OwnedProcess active;
        volatile int exit = Integer.MIN_VALUE;
        final IBinder.DeathRecipient death = this::destroy;
        Job(IBinder owner) throws IOException {
            if (owner == null) throw new IOException("缺少命令所有者");
            this.owner = owner;
            try { owner.linkToDeath(death, 0); } catch (RemoteException failure) { close(output); close(error); close(out[0]); close(err[0]); throw new IOException("命令所有者已结束", failure); }
        }
        void begin() {
            new Thread(() -> {
                int code = 1;
                try { ensureRunning(); code = run(); }
                catch (Throwable failure) { try { error.write((failure.getMessage() + "\n").getBytes(StandardCharsets.UTF_8)); } catch (IOException ignored) { } }
                finally {
                    OwnedProcess process = active; if (process != null) process.kill();
                    try { cleanup(); } catch (Throwable ignored) {
                        // task-163：清理失败会留下文件/进程残留，而任务结果里看不出来 ⇒ 必须留痕。
                        android.util.Log.w("ShizukuUserService", "cleanup failed (files/process may linger)", ignored);
                    }
                    close(output); close(error); try { owner.unlinkToDeath(death, 0); } catch (Throwable ignored) /* 可吞：进程即将销毁，对 owner 解除死亡通知失败无实际后果（有意留空）。 */ { }
                    exit = cancelled.get() ? 130 : code;
                    complete.countDown();
                    jobs.remove(this);
                    usage.release();
                }
            }, "shizuku-owned-job").start();
        }
        void ensureRunning() throws IOException { if (cancelled.get()) throw new IOException("命令已取消"); }
        abstract int run() throws Exception;
        void cleanup() { }
        @Override public synchronized ParcelFileDescriptor stdout() { enforceCaller(); ParcelFileDescriptor result = out[0]; out[0] = null; return result; }
        @Override public synchronized ParcelFileDescriptor stderr() { enforceCaller(); ParcelFileDescriptor result = err[0]; err[0] = null; return result; }
        @Override public ParcelFileDescriptor stdin() {
            enforceCaller();
            try { return ParcelFileDescriptor.open(new File("/dev/null"), ParcelFileDescriptor.MODE_WRITE_ONLY); }
            catch (IOException failure) { throw new IllegalStateException(failure); }
        }
        @Override public int exitValue() { enforceCaller(); return exit; }
        @Override public int waitFor() { enforceCaller(); try { complete.await(); return exit; } catch (InterruptedException failure) { Thread.currentThread().interrupt(); return 130; } }
        @Override public void destroy() {
            enforceCaller();
            if (!cancelled.compareAndSet(false, true)) return;
            OwnedProcess process = active; if (process != null) process.kill();
            synchronized (this) { close(out[0]); out[0] = null; close(err[0]); err[0] = null; }
        }
        OwnedProcess launch(String[] argv, String[] env, String dir, boolean merge) throws Exception {
            ensureRunning(); OwnedProcess process = new OwnedProcess(argv, env, dir, merge); active = process;
            if (cancelled.get()) { process.kill(); throw new IOException("命令已取消"); }
            return process;
        }
    }
    private final class ShellJob extends Job {
        final String[] argv, environment; final String directory; final boolean merge;
        final ParcelFileDescriptor[] in = ParcelFileDescriptor.createPipe();
        ShellJob(IBinder owner, String[] argv, String[] environment, String directory, boolean merge) throws IOException {
            super(owner); this.argv = argv; this.environment = environment; this.directory = directory; this.merge = merge;
        }
        @Override public synchronized ParcelFileDescriptor stdin() { enforceCaller(); ParcelFileDescriptor result = in[1]; in[1] = null; return result; }
        @Override int run() throws Exception {
            OwnedProcess process = launch(argv, environment, directory, merge);
            Thread input = pump(new ParcelFileDescriptor.AutoCloseInputStream(in[0]), process.process.getOutputStream(), true);
            Thread stdout = pump(process.stdout, output, false), stderr = pump(process.process.getErrorStream(), error, false);
            int code = process.process.waitFor(); process.kill(); close(in[0]);
            stdout.join(2000); stderr.join(2000); input.interrupt(); return code;
        }
        @Override void cleanup() { close(in[0]); close(in[1]); }
        @Override public void destroy() { super.destroy(); if (in != null) close(in[0]); }
    }
    private final class InstallJob extends Job {
        final ParcelFileDescriptor[] files; final long[] sizes; final List<String> options; final long total;
        int session = -1; boolean committed;
        InstallJob(IBinder owner, ParcelFileDescriptor[] files, long[] sizes, List<String> options, long total) throws IOException {
            super(owner); this.files = files; this.sizes = sizes; this.options = options; this.total = total;
        }
        @Override int run() throws Exception {
            List<String> create = new ArrayList<>(); create.add("pm"); create.add("install-create"); create.addAll(options);
            create.add("-S"); create.add(String.valueOf(total));
            CommandResult created = command(create.toArray(new String[0]), null, 0, false);
            Matcher matcher = Pattern.compile("\\[([0-9]+)\\]").matcher(created.text);
            if (created.code != 0 || !matcher.find()) throw new IOException("创建安装会话失败：" + created.text);
            session = Integer.parseInt(matcher.group(1));
            for (int i = 0; i < files.length; i++) {
                ensureRunning();
                try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(files[i])) {
                    CommandResult written = command(new String[]{"pm", "install-write", "-S", String.valueOf(sizes[i]), String.valueOf(session), "part" + i + ".apk", "-"}, input, sizes[i], false);
                    if (written.code != 0) throw new IOException("写入APK失败：" + written.text);
                }
            }
            ensureRunning();
            CommandResult result = command(new String[]{"pm", "install-commit", String.valueOf(session)}, null, 0, false);
            committed = result.code == 0;
            output.write(result.text.getBytes(StandardCharsets.UTF_8));
            return result.code;
        }
        CommandResult command(String[] argv, InputStream input, long expected, boolean abandon) throws Exception {
            OwnedProcess process = abandon ? new OwnedProcess(argv, null, null, true) : launch(argv, null, null, true);
            ByteArrayOutputStream capture = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> { try { drain(process.stdout, capture, 65536); } catch (IOException ignored) { android.util.Log.w("ShizukuUserService", "stdout drain failed (captured output may be truncated)", ignored); } }, "shizuku-pm-output"); reader.start();
            try {
                try (OutputStream target = process.process.getOutputStream()) {
                    if (input != null) {
                        byte[] buffer = new byte[65536]; long copied = 0; int count;
                        while ((count = input.read(buffer)) != -1) { ensureRunning(); target.write(buffer, 0, count); copied += count; }
                        if (copied != expected) throw new IOException("APK写入期间文件长度改变");
                    }
                }
                if (!waitTimed(process.process, abandon ? 5 : 120)) throw new IOException("安装命令超时");
                reader.join(2000);
                return new CommandResult(process.process.exitValue(), new String(capture.toByteArray(), StandardCharsets.UTF_8));
            } finally { process.kill(); reader.join(1000); }
        }
        @Override void cleanup() {
            for (ParcelFileDescriptor file : files) close(file);
            if (session >= 0 && !committed) try { command(new String[]{"pm", "install-abandon", String.valueOf(session)}, null, 0, true); } catch (Exception ignored) { }
        }
    }
    private static final class CommandResult {
        final int code; final String text;
        CommandResult(int code, String text) { this.code = code; this.text = text; }
    }
    private static final class OwnedProcess {
        final Process process; final InputStream stdout; final int group;
        private final AtomicBoolean killed = new AtomicBoolean();
        OwnedProcess(String[] argv, String[] environment, String directory, boolean merge) throws Exception {
            String command = "printf '%s\\n' \"$$\"; exec " + ShizukuCommands.argv(argv);
            ProcessBuilder builder = new ProcessBuilder("/system/bin/setsid", "-w", "/system/bin/sh", "-c", command).redirectErrorStream(merge);
            if (directory != null && !directory.isEmpty()) {
                File dir = new File(directory); if (!dir.isDirectory()) throw new IOException("Shizuku无法访问工作目录：" + directory); builder.directory(dir);
            }
            if (environment != null) {
                if (environment.length > 128) throw new IOException("环境变量过多");
                for (String entry : environment) {
                    int equal = entry.indexOf('=');
                    if (equal < 1 || !entry.substring(0, equal).matches("[A-Za-z_][A-Za-z0-9_]*") || entry.indexOf('\0') >= 0) throw new IOException("环境变量无效");
                    builder.environment().put(entry.substring(0, equal), entry.substring(equal + 1));
                }
            }
            process = builder.start(); stdout = process.getInputStream();
            FutureTask<Integer> handshake = new FutureTask<>(() -> {
                StringBuilder value = new StringBuilder(); int ch;
                while ((ch = stdout.read()) != -1 && ch != '\n' && value.length() < 16) value.append((char) ch);
                return Integer.parseInt(value.toString());
            });
            Thread reader = new Thread(handshake, "shizuku-pgid"); reader.setDaemon(true); reader.start();
            try {
                group = handshake.get(3, TimeUnit.SECONDS);
                if (group <= 1) throw new IOException("Shizuku进程组无效");
                // A short command may already have exited; its group can still contain children.
            } catch (Throwable failure) { process.destroy(); handshake.cancel(true); throw new IOException("Shizuku进程初始化失败", failure); }
        }
        void kill() {
            if (!killed.compareAndSet(false, true)) return;
            try { Os.kill(-group, OsConstants.SIGKILL); } catch (Exception ignored) { }
            try { process.exitValue(); } catch (IllegalThreadStateException running) { process.destroy(); }
            close(process.getOutputStream());
        }
    }
    private static Thread pump(InputStream input, OutputStream output, boolean closeOutput) {
        Thread thread = new Thread(() -> { try { byte[] buffer = new byte[16384]; int count; while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count); }
            catch (IOException ignored) {
                // task-163：pump 失败会让下游读到**静默截断**的输出（分不清「读完」与「出错」）⇒ 留痕。
                android.util.Log.w("ShizukuUserService", "pump failed (output may be truncated)", ignored);
            } finally { close(input); if (closeOutput) close(output); } }, "shizuku-pipe");
        thread.setDaemon(true); thread.start(); return thread;
    }
    private static void drain(InputStream input, ByteArrayOutputStream output, int max) throws IOException {
        byte[] buffer = new byte[4096]; int count;
        while ((count = input.read(buffer)) != -1) { int keep = Math.min(count, max - output.size()); if (keep > 0) output.write(buffer, 0, keep); }
    }
    private static boolean waitTimed(Process process, int seconds) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        do { try { process.exitValue(); return true; } catch (IllegalThreadStateException running) { Thread.sleep(25); } } while (System.nanoTime() < end);
        return false;
    }
    // 可吞：通用 close 工具，关闭失败由调用方语义决定（有意留空）。
    private static void close(Closeable value) { if (value != null) try { value.close(); } catch (IOException ignored) { } }
}
