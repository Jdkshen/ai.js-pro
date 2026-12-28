package com.stardust.autojs.core.console;

import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;

import com.stardust.autojs.R;
import com.stardust.autojs.annotation.ScriptInterface;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.runtime.api.AbstractConsole;
import com.stardust.autojs.runtime.api.Console;
import com.stardust.autojs.runtime.exception.ScriptInterruptedException;
import com.stardust.autojs.util.FloatingPermission;
import com.stardust.enhancedfloaty.FloatyService;
import com.stardust.enhancedfloaty.ResizableExpandableFloatyWindow;
import com.stardust.util.UiHandler;
import com.stardust.util.ViewUtil;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Created by Stardust on 2017/5/2.
 */

public class ConsoleImpl extends AbstractConsole {

    private static final String TAG = "ConsoleImpl";
    private static final long WINDOW_ATTACH_TIMEOUT_MS = 2000;

    public static class LogEntry implements Comparable<LogEntry> {

        public int id;
        public int level;
        public CharSequence content;
        public boolean newLine = false;
        public final long time;

        public LogEntry(int id, int level, CharSequence content) {
            this(id, level, content, false);
        }

        public LogEntry(int id, int level, CharSequence content, boolean newLine) {
            this(id, level, content, newLine, System.currentTimeMillis());
        }

        public LogEntry(int id, int level, CharSequence content, boolean newLine, long time) {
            this.id = id;
            this.level = level;
            this.content = content;
            this.newLine = newLine;
            this.time = time;
        }

        @Override
        public int compareTo(@NonNull LogEntry o) {
            return 0;
        }
    }

    public interface LogListener {
        void onNewLog(LogEntry logEntry);

        void onLogClear();
    }

    private final Object WINDOW_SHOW_LOCK = new Object();
    private final Console mGlobalConsole;
    private final ArrayList<LogEntry> mLogEntries = new ArrayList<>();
    private AtomicInteger mIdCounter = new AtomicInteger(0);
    // The lock guards the pending or attached window. Each attachment gets a new view.
    private ConsoleWindow mFloatyWindow;
    private boolean mShown;
    private CharSequence mTitle;
    private WeakReference<LogListener> mLogListener;
    private final java.util.concurrent.CopyOnWriteArrayList<WeakReference<LogListener>> mObservers =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private final UiHandler mUiHandler;
    private com.stardust.autojs.execution.ScriptUiDisplay display;

    public void bindDisplay(com.stardust.autojs.execution.ScriptUiDisplay target) {
        display = target;
    }
    private BlockingQueue<String> mInput = new ArrayBlockingQueue<>(1);
    private volatile WeakReference<ConsoleView> mConsoleView;
    private int mX, mY;
    /** show() 之前调用的 setSize 也要生效：记住尺寸，窗口创建后补应用（与 setPosition 一致）。 */
    private int mWidth = -1, mHeight = -1;

    /** 这次运行的落盘日志（见 {@link ScriptRunLog}）；null = 不落盘（如全局控制台）。 */
    private volatile ScriptRunLog mRunLog;

    public ConsoleImpl(UiHandler uiHandler) {
        this(uiHandler, null);
    }

    public ConsoleImpl(UiHandler uiHandler, Console globalConsole) {
        mUiHandler = uiHandler;
        mGlobalConsole = globalConsole;
    }

    public synchronized void setConsoleView(ConsoleView consoleView) {
        mConsoleView = new WeakReference<>(consoleView);
        addLogListener(consoleView);
    }


    public void setLogListener(LogListener logListener) {
        mLogListener = new WeakReference<>(logListener);
    }

    /** Views subscribe independently; a new console must not steal another view's updates. */
    public synchronized void addLogListener(LogListener listener) {
        if (listener == null) return;
        for (WeakReference<LogListener> ref : mObservers) {
            LogListener existing = ref.get();
            if (existing == listener) return;
            if (existing == null) mObservers.remove(ref);
        }
        mObservers.add(new WeakReference<>(listener));
    }

    public void removeLogListener(LogListener listener) {
        for (WeakReference<LogListener> ref : mObservers) {
            if (ref.get() == null || ref.get() == listener) mObservers.remove(ref);
        }
    }

    private void notifyLogListeners(LogEntry entry) {
        LogListener legacy = mLogListener == null ? null : mLogListener.get();
        if (legacy != null) {
            notifyLogListener(legacy, entry);
        }
        for (WeakReference<LogListener> ref : mObservers) {
            LogListener listener = ref.get();
            if (listener == null) mObservers.remove(ref);
            else if (listener != legacy) {
                notifyLogListener(listener, entry);
            }
        }
    }

    private static void notifyLogListener(LogListener listener, LogEntry entry) {
        try {
            if (entry == null) listener.onLogClear(); else listener.onNewLog(entry);
        } catch (Throwable error) {
            android.util.Log.w("Console", "log observer failed", error);
        }
    }

    public ArrayList<LogEntry> getAllLogs() {
        return mLogEntries;
    }

    public ArrayList<LogEntry> snapshotLogs() {
        synchronized (mLogEntries) { return new ArrayList<>(mLogEntries); }
    }

    /** 挂上落盘日志；只给「这次运行自己的控制台」挂（见 {@link ScriptRunLog#attach}）。 */
    public void setRunLog(ScriptRunLog runLog) {
        mRunLog = runLog;
    }

    public void printAllStackTrace(Throwable t) {
        println(android.util.Log.ERROR, ScriptRuntime.getStackTrace(t, true));
    }

    public String getStackTrace(Throwable t) {
        return ScriptRuntime.getStackTrace(t, false);
    }

    @Override
    public String println(int level, CharSequence charSequence) {
        return printLine(level, charSequence, System.currentTimeMillis());
    }

    protected String printLine(int level, CharSequence charSequence, long time) {
        ScriptRunLog runLog = mRunLog;
        if (runLog != null) {
            runLog.line(level, charSequence);
        }
        LogEntry logEntry;
        synchronized (mLogEntries) {
            logEntry = new LogEntry(mIdCounter.getAndIncrement(), level, charSequence, true, time);
            mLogEntries.add(logEntry);
        }
        if (mGlobalConsole != null) {
            mGlobalConsole.println(level, charSequence);
        }
        notifyLogListeners(logEntry);
        return null;
    }


    @Override
    public void write(int level, CharSequence charSequence) {
        println(level, charSequence);
    }


    @Override
    public void clear() {
        synchronized (mLogEntries) {
            mLogEntries.clear();
        }
        notifyLogListeners(null);
    }

    @Override
    public void show() {
        final ConsoleWindow window;
        synchronized (WINDOW_SHOW_LOCK) {
            if (mShown) return;
            if (mFloatyWindow != null) {
                window = mFloatyWindow;
            } else if (!FloatingPermission.canDrawOverlays(mUiHandler.getContext())) {
                if (display != null) throw new IllegalStateException("请先在 AI.js Pro 中手动授予悬浮窗权限");
                FloatingPermission.manageDrawOverlays(mUiHandler.getContext());
                mUiHandler.toast(R.string.text_no_floating_window_permission);
                return;
            } else {
                ConsoleFloaty floaty = new ConsoleFloaty(this);
                floaty.setTitle(mTitle);
                window = new ConsoleWindow(floaty);
                mFloatyWindow = window;
                if (!mUiHandler.post(() -> attachWindow(window))) {
                    mFloatyWindow = null;
                    return;
                }
            }
        }
        // Window and service callbacks run on this looper, including the close button.
        if (Looper.myLooper() == mUiHandler.getLooper()) return;

        long deadline = SystemClock.uptimeMillis() + WINDOW_ATTACH_TIMEOUT_MS;
        try {
            synchronized (WINDOW_SHOW_LOCK) {
                while (mFloatyWindow == window && !mShown) {
                    long remaining = deadline - SystemClock.uptimeMillis();
                    if (remaining <= 0) break;
                    WINDOW_SHOW_LOCK.wait(remaining);
                }
            }
        } catch (InterruptedException e) {
            closeWindow(window, true);
            throw new ScriptInterruptedException();
        }
        if (closeWindow(window, true)) Log.w(TAG, "Timed out attaching console window");
    }

    private void attachWindow(ConsoleWindow window) {
        synchronized (WINDOW_SHOW_LOCK) {
            if (mFloatyWindow != window) return;
        }
        try {
            Context context = mUiHandler.getContext();
            if (display != null) {
                Context owner = display.overlayContext(context);
                window.onCreate(owner, owner.getSystemService(WindowManager.class));
                if (window.isCreated()) {
                    FloatyService.registerWindow(window);
                    View root = window.getExpandedView();
                    if (root != null) display.confirm(owner, root);
                }
                return;
            }
            context.startService(FloatyService.getServiceIntent(context));
            FloatyService.addWindow(window);
        } catch (RuntimeException error) {
            closeWindow(window, false);
            Log.w(TAG, "Cannot attach console window", error);
            if (display == null) mUiHandler.toast(R.string.text_no_floating_window_permission);
        }
    }

    @Override
    public void hide() {
        closeWindow(null, false);
    }

    void hide(ResizableExpandableFloatyWindow window) {
        closeWindow(window, false);
    }

    private boolean closeWindow(@Nullable ResizableExpandableFloatyWindow expected,
                                boolean onlyPending) {
        final ConsoleWindow window;
        synchronized (WINDOW_SHOW_LOCK) {
            window = mFloatyWindow;
            if (window == null || (expected != null && window != expected)
                    || (onlyPending && mShown)) return false;
            mFloatyWindow = null;
            mShown = false;
            WINDOW_SHOW_LOCK.notifyAll();
            if (Looper.myLooper() != mUiHandler.getLooper()) {
                mUiHandler.post(() -> detachWindow(window));
                return true;
            }
        }
        detachWindow(window);
        return true;
    }

    private void detachWindow(ConsoleWindow window) {
        // An enqueued window may not have a view yet. Remove it before the service can attach it.
        FloatyService.removeWindow(window);
        View expanded = window.getExpandedView();
        ConsoleView closedView = expanded == null ? null : expanded.findViewById(R.id.console);
        if (closedView != null) {
            removeLogListener(closedView);
            synchronized (this) {
                if (currentConsoleView() == closedView) mConsoleView = null;
            }
        }
        if (window.isCreated()) window.close();
    }

    private final class ConsoleWindow extends ResizableExpandableFloatyWindow {
        private final ConsoleFloaty consoleFloaty;

        ConsoleWindow(ConsoleFloaty floaty) {
            super(floaty);
            consoleFloaty = floaty;
        }

        @Override
        public void onCreate(Context context, WindowManager manager) {
            synchronized (WINDOW_SHOW_LOCK) {
                if (mFloatyWindow != this) {
                    FloatyService.removeWindow(this);
                    return;
                }
            }
            super.onCreate(context, manager);
            expand();
            synchronized (WINDOW_SHOW_LOCK) {
                if (mFloatyWindow == this) {
                    getWindowBridge().updatePosition(mX, mY);
                    mShown = true;
                    WINDOW_SHOW_LOCK.notifyAll();
                }
            }
            mUiHandler.post(() -> applyWindowSize(this));
            mUiHandler.postDelayed(() -> applyWindowSize(this), 100);
        }

        @Override
        public void onServiceDestroy(FloatyService service) {
            if (!closeWindow(this, false)) detachWindow(this);
        }
    }

    public void setSize(int w, int h) {
        synchronized (WINDOW_SHOW_LOCK) {
            mWidth = w;
            mHeight = h;
            final ConsoleWindow window = mFloatyWindow;
            if (mShown) mUiHandler.post(() -> applyWindowSize(window));
        }
    }

    private void applyWindowSize(ConsoleWindow window) {
        synchronized (WINDOW_SHOW_LOCK) {
            if (mFloatyWindow != window || !mShown || mWidth <= 0 || mHeight <= 0) return;
            ViewUtil.setViewMeasure(window.getExpandedView(), mWidth, mHeight);
        }
    }

    public void setPosition(int x, int y) {
        synchronized (WINDOW_SHOW_LOCK) {
            mX = x;
            mY = y;
            final ConsoleWindow window = mFloatyWindow;
            if (mShown) mUiHandler.post(() -> {
                synchronized (WINDOW_SHOW_LOCK) {
                    if (mFloatyWindow == window && mShown) {
                        window.getWindowBridge().updatePosition(mX, mY);
                    }
                }
            });
        }
    }

    @ScriptInterface
    public String rawInput() {
        if (Looper.myLooper() == mUiHandler.getLooper()) {
            throw new IllegalStateException("rawInput() cannot wait on the UI thread");
        }
        ConsoleView view = currentConsoleView();
        if (view == null) {
            show();
            view = currentConsoleView();
            if (view == null) throw new IllegalStateException("Console input view is unavailable");
        }
        view.showEditText();
        try {
            return mInput.take();
        } catch (InterruptedException e) {
            throw new ScriptInterruptedException();
        }
    }

    private ConsoleView currentConsoleView() {
        WeakReference<ConsoleView> view = mConsoleView;
        return view == null ? null : view.get();
    }

    @ScriptInterface
    public String rawInput(Object data, Object... param) {
        log(data, param);
        return rawInput();
    }

    boolean submitInput(@NonNull CharSequence input) {
        return mInput.offer(input.toString());
    }

    @Override
    public void setTitle(CharSequence title) {
        synchronized (WINDOW_SHOW_LOCK) {
            mTitle = title;
            if (mFloatyWindow != null) mFloatyWindow.consoleFloaty.setTitle(title);
        }
    }

    @Override
    public void error(@Nullable Object data, Object... options) {
        if (data instanceof Throwable) {
            data = getStackTrace((Throwable) data);
        }
        if (options != null && options.length > 0) {
            StringBuilder sb = new StringBuilder(data == null ? "" : data.toString());
            ArrayList<Object> newOptions = new ArrayList<>();
            for (Object option : options) {
                if (option instanceof Throwable) {
                    sb.append(getStackTrace((Throwable) option)).append(" ");
                } else {
                    newOptions.add(option);
                }
            }
            data = sb.toString();
            if (newOptions.isEmpty()) {
                super.error(data, newOptions.toArray());
            } else {
                super.error(data);
            }
        } else {
            super.error(data, options);
        }
    }
}
