package com.stardust.autojs.core.console;

import android.content.Context;
import android.content.res.TypedArray;
import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import androidx.cardview.widget.CardView;
import androidx.core.graphics.ColorUtils;
import androidx.core.util.Predicate;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import android.util.AttributeSet;
import android.util.Log;
import android.util.SparseArray;
import android.util.SparseIntArray;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.stardust.enhancedfloaty.ResizableExpandableFloatyWindow;
import com.stardust.autojs.R;
import com.stardust.autojs.runtime.api.Console;
import com.stardust.util.MapBuilder;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Created by Stardust on 2017/5/2.
 * <p>
 * TODO: 优化为无锁形式
 */
public class ConsoleView extends FrameLayout implements ConsoleImpl.LogListener {

    private static final Map<Integer, Integer> ATTRS = new MapBuilder<Integer, Integer>()
            .put(R.styleable.ConsoleView_color_verbose, Log.VERBOSE)
            .put(R.styleable.ConsoleView_color_debug, Log.DEBUG)
            .put(R.styleable.ConsoleView_color_info, Log.INFO)
            .put(R.styleable.ConsoleView_color_warn, Log.WARN)
            .put(R.styleable.ConsoleView_color_error, Log.ERROR)
            .put(R.styleable.ConsoleView_color_assert, Log.ASSERT)
            .build();

    private static SparseIntArray defaultColors() {
        SparseIntArray colors = new SparseIntArray(6);
        colors.append(Log.VERBOSE, 0xdfc0c0c0);
        colors.append(Log.DEBUG, 0xdfffffff);
        colors.append(Log.INFO, 0xff64dd17);
        colors.append(Log.WARN, 0xff2962ff);
        colors.append(Log.ERROR, 0xffd50000);
        colors.append(Log.ASSERT, 0xffff534e);
        return colors;
    }

    private SparseIntArray mColors = defaultColors();
    private volatile ConsoleImpl mConsole;
    private volatile ConsoleFilterBatch mBatch;
    private RecyclerView mLogListRecyclerView;
    private ColorDrawable mDefaultBackground;
    private int mThemeBackground;
    private boolean mUseParentSurface;
    private boolean mHasScriptColors;
    private boolean mHasAssertColor;
    private final Runnable mRefreshColors = () -> {
        updateEmbeddedBackground();
        mLogListRecyclerView.getAdapter().notifyDataSetChanged();
    };
    private EditText mEditText;
    private ResizableExpandableFloatyWindow mWindow;
    private LinearLayout mInputContainer;
    private boolean mShouldStopRefresh = false;
    private final ArrayList<ConsoleImpl.LogEntry> mFilteredEntries = new ArrayList<>();
    private volatile String mSearchQuery = "";
    private int mSeenLogCount = 0;
    private volatile int mMinimumLogLevel = Log.VERBOSE;
    private volatile Predicate<LogItem> mLogFilter;
    private final AtomicBoolean mReloadPending = new AtomicBoolean();
    private boolean mFilterFailed;
    /** 0 表示用布局默认字号（见 setTextSize）。 */
    private float mTextSizeSp = 0f;
    private final AtomicBoolean mRefreshPending = new AtomicBoolean();
    private final Runnable mRefresh = () -> {
        mRefreshPending.set(false);
        if (!mShouldStopRefresh) refreshLog();
    };

    public ConsoleView(Context context) {
        super(context);
        init(null);
    }

    public ConsoleView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(attrs);
    }

    public ConsoleView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(attrs);
    }

    public void setColors(SparseArray<Integer> colors) {
        // Existing scripts may pass only a subset of the six levels.
        SparseIntArray values = defaultColors();
        if (colors != null) {
            for (int i = 0; i < colors.size(); i++) {
                Integer color = colors.valueAt(i);
                if (color != null) values.put(colors.keyAt(i), color);
            }
        }
        applyLevelColors(values);
    }

    public void setLevelColors(SparseIntArray colors) {
        applyLevelColors(colors == null ? defaultColors() : colors.clone());
    }

    private void applyLevelColors(SparseIntArray colors) {
        mColors = colors;
        mHasAssertColor = colors.indexOfKey(Log.ASSERT) >= 0;
        mHasScriptColors = true;
        updateEmbeddedBackground();
        if (mLogListRecyclerView != null && mLogListRecyclerView.getAdapter() != null) {
            mLogListRecyclerView.getAdapter().notifyDataSetChanged();
        }
    }

    private void init(AttributeSet attrs) {
        inflate(getContext(), R.layout.console_view, this);
        boolean dark = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        try {
            Class<?> theme = Class.forName("com.jdkshen.aijspro.theme.AppThemeRepository");
            Object repository = theme.getMethod("get", Context.class).invoke(null, getContext());
            Object palette = theme.getMethod("getPalette").invoke(repository);
            dark = palette.getClass().getField("isDark").getBoolean(palette);
        } catch (ReflectiveOperationException ignored) {
            // Standalone runtimes use the Android theme.
        }
        for (int level = Log.VERBOSE; level <= Log.ASSERT; level++) {
            mColors.put(level, ConsoleLogStyle.color(level, dark));
        }
        if (attrs != null) {
            TypedArray typedArray = getContext().obtainStyledAttributes(attrs, R.styleable.ConsoleView);
            for (Map.Entry<Integer, Integer> attr : ATTRS.entrySet()) {
                int styleable = attr.getKey();
                int logLevel = attr.getValue();
                if (logLevel == Log.ASSERT && typedArray.hasValue(styleable)) mHasAssertColor = true;
                mColors.put(logLevel, typedArray.getColor(styleable, mColors.get(logLevel)));
            }
            typedArray.recycle();
        }
        mLogListRecyclerView = findViewById(R.id.log_list);
        // A background supplied by the script must not be covered by an opaque child.
        if (getBackground() == null) {
            mThemeBackground = dark ? 0xff14181d : 0xfff5f7f9;
            mDefaultBackground = new ColorDrawable(mThemeBackground);
            setBackground(mDefaultBackground);
        }
        LinearLayoutManager manager = new LinearLayoutManager(getContext());
        mLogListRecyclerView.setLayoutManager(manager);
        mLogListRecyclerView.setAdapter(new Adapter());
        initEditText();
        initSubmitButton();
    }

    private void initSubmitButton() {
        final Button submit = findViewById(R.id.submit);
        submit.setOnClickListener(v -> {
            CharSequence input = mEditText.getText();
            submitInput(input);
        });
    }

    private void submitInput(CharSequence input) {
        if (android.text.TextUtils.isEmpty(input)) {
            return;
        }
        if (mConsole.submitInput(input)) {
            mEditText.setText("");
        }
    }

    private void initEditText() {
        mEditText = findViewById(R.id.input);
        mEditText.setFocusableInTouchMode(true);
        mInputContainer = findViewById(R.id.input_container);
        OnClickListener listener = v -> {
            if (mWindow != null) {
                mWindow.requestWindowFocus();
                mEditText.requestFocus();
            }
        };
        mEditText.setOnClickListener(listener);
        mInputContainer.setOnClickListener(listener);
    }

    public void setConsole(ConsoleImpl console) {
        if (mConsole != null && mConsole != console) mConsole.removeLogListener(this);
        mConsole = console;
        mConsole.setConsoleView(this);
        onLogClear();
    }

    /**
     * AI.js Pro 的 {@code ui.console.setConsole(runtime.console)}。
     *
     * <p>形参写成接口 {@link Console} 而不是实现类：Rhino / QuickJS 拿到的 Java 对象
     * （{@code runtime.console}）能按声明类型正确转换过来。注意脚本里那个全局 {@code console}
     * 是 JS 包装对象（见 {@code __console__.js}），要用 {@code runtime.console}。
     * 不匹配实现类时保持原样 —— 总比整个脚本抛异常好。
     */
    public void setConsole(Console console) {
        if (console instanceof ConsoleImpl) {
            setConsole((ConsoleImpl) console);
        }
    }

    /** The log list itself, excluding the input row. Keep the View return type for FileConsoleView callers. */
    @Keep
    public View getContentView() {
        return mLogListRecyclerView;
    }

    /** AI.js Pro 的 {@code ui.console.input}：底部那个输入框。 */
    public EditText getInput() {
        return mEditText;
    }

    /** AI.js Pro 的 {@code setInputEnabled(false)}：只用来看日志时把输入区收起来。 */
    public void setInputEnabled(final boolean enabled) {
        post(() -> mInputContainer.setVisibility(enabled ? VISIBLE : GONE));
    }

    /**
     * AI.js Pro 的 {@code ui.console.clear()} / {@code ui.globalconsole.clear()}：
     * 清掉这块控制台绑定的那份日志（列表随之清空）。
     *
     * <p>两块控制台绑的不是同一份日志：{@code <console>} 绑脚本自己的 {@code runtime.console}，
     * {@code <globalconsole>} 绑全局控制台，所以要清哪块就对哪块调用。
     */
    public void clear() {
        if (mConsole != null) {
            mConsole.clear();
        }
    }

    /** XML textColor sets the base ink. Per-level setColor calls can then override it. */
    @Keep
    public void setTextColor(int color) {
        if (getBackground() == mDefaultBackground) setBackground(null);
        for (int level = Log.VERBOSE; level <= Log.ASSERT; level++) {
            mColors.put(level, color);
        }
        post(() -> mLogListRecyclerView.getAdapter().notifyDataSetChanged());
    }

    /** AI.js Pro 的 {@code setColor("V", "#bdbdbd")}：按日志级别改颜色。 */
    @Keep
    public void setColor(String level, String color) {
        if (android.text.TextUtils.isEmpty(color)) {
            return;
        }
        final int parsed;
        try {
            parsed = android.graphics.Color.parseColor(color.trim());
        } catch (IllegalArgumentException e) {
            return;
        }
        setColor(level, parsed);
    }

    @Keep
    public void setColor(String level, int color) {
        Integer logLevel = logLevelOf(level);
        if (logLevel == null) return;
        mColors.put(logLevel, color);
        if (logLevel == Log.ASSERT) mHasAssertColor = true;
        mHasScriptColors = true;
        removeCallbacks(mRefreshColors);
        post(mRefreshColors);
    }

    // A script may style the enclosing card and use setColor for each level.
    // Only let that surface show through if it fixes low contrast for the log
    // palette. Never replace an explicit console background or change the ink.
    private void updateEmbeddedBackground() {
        if (!mHasScriptColors || mDefaultBackground == null || getBackground() != mDefaultBackground
                || mDefaultBackground.getColor() != (mUseParentSurface ? Color.TRANSPARENT : mThemeBackground)) return;
        int surface = Color.TRANSPARENT;
        if (getParent() instanceof CardView) {
            surface = ((CardView) getParent()).getCardBackgroundColor().getDefaultColor();
        } else if (getParent() instanceof View && ((View) getParent()).getBackground() instanceof ColorDrawable) {
            surface = ((ColorDrawable) ((View) getParent()).getBackground()).getColor();
        }
        boolean inherit = Color.alpha(surface) == 255 && minimumContrast(mThemeBackground) < 3.0
                && minimumContrast(surface) >= 4.5;
        if (inherit != mUseParentSurface) {
            mUseParentSurface = inherit;
            mDefaultBackground.setColor(inherit ? Color.TRANSPARENT : mThemeBackground);
            if (!mHasAssertColor) {
                boolean dark = ColorUtils.calculateLuminance(inherit ? surface : mThemeBackground) < 0.5;
                mColors.put(Log.ASSERT, ConsoleLogStyle.color(Log.ASSERT, dark));
            }
        }
    }

    private double minimumContrast(int background) {
        double contrast = Double.MAX_VALUE;
        int lastLevel = mHasAssertColor ? Log.ASSERT : Log.ERROR;
        for (int level = Log.VERBOSE; level <= lastLevel; level++) {
            int ink = mColors.get(level, mColors.get(Log.DEBUG, Color.WHITE));
            contrast = Math.min(contrast, ColorUtils.calculateContrast(ink, background));
        }
        return contrast;
    }

    /** AI.js Pro 的 {@code setTextSize(12)}（单位 sp）；≤0 表示不管。 */
    public void setTextSize(float sizeSp) {
        mTextSizeSp = sizeSp > 0 ? sizeSp : 0f;
        post(() -> {
            if (mLogListRecyclerView != null && mLogListRecyclerView.getAdapter() != null) {
                mLogListRecyclerView.getAdapter().notifyDataSetChanged();
            }
        });
    }

    private static Integer logLevelOf(String level) {
        if (level == null || level.trim().isEmpty()) {
            return null;
        }
        switch (Character.toUpperCase(level.trim().charAt(0))) {
            case 'V': return Log.VERBOSE;
            case 'D': return Log.DEBUG;
            case 'I': return Log.INFO;
            case 'W': return Log.WARN;
            case 'E': return Log.ERROR;
            case 'A': return Log.ASSERT;
            default: return null;
        }
    }

    /** Script API shared by console, globalconsole and FileConsoleView. */
    @Keep
    public void setLogLevel(String level) {
        Integer minimum = level != null && level.length() == 1 ? logLevelOf(level) : null;
        if (minimum == null) throw new IllegalArgumentException("未知日志级别：" + level);
        setMinimumLogLevel(minimum);
    }

    /** Filters the embedded console without deleting entries from the global console. */
    public void setMinimumLogLevel(int level) {
        mMinimumLogLevel = level;
        reload();
    }

    /** Filters the visible log entries by a plain-text keyword (display only). */
    public void setSearchQuery(String query) {
        mSearchQuery = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        reload();
    }

    /** A script filter belongs to this view, never to the shared log source. */
    @Keep
    public synchronized void setLogFilter(@Nullable Predicate<LogItem> filter) {
        mBatch = null;
        mLogFilter = filter;
        reload();
    }

    @Keep
    @Nullable
    public Predicate<LogItem> getLogFilter() {
        return mLogFilter;
    }

    public boolean hasConsole() { return mConsole != null; }
    public boolean usesConsole(ConsoleImpl source) { return mConsole == source; }

    @Keep
    public synchronized String beginLogFilter() {
        ConsoleFilterBatch batch = new ConsoleFilterBatch();
        mLogFilter = null;
        mBatch = batch;
        reload();
        return batch.token;
    }

    private ConsoleFilterBatch batchFor(String token) {
        ConsoleFilterBatch b = mBatch;
        return b != null && b.token.equals(token) ? b : null;
    }

    @Keep
    public void setLogFilterReadyListener(String token, Runnable listener) {
        ConsoleFilterBatch batch = batchFor(token);
        if (batch == null) return;
        post(() -> {
            if (batch != mBatch) return;
            batch.listen(listener);
            notifyBatch(batch);
        });
    }

    private void notifyBatch(ConsoleFilterBatch batch) {
        Runnable ready = batch.notification();
        if (ready == null || batch != mBatch || mReloadPending.get() || mShouldStopRefresh) return;
        try {
            ready.run();
        } catch (RuntimeException e) {
            batch.reset();
            mFilterFailed = true;
            Log.w("ConsoleView", "Log filter listener unavailable", e);
        }
    }

    @Keep
    @Nullable
    public String pollLogFilter(String token) {
        ConsoleFilterBatch batch = batchFor(token);
        return batch == null ? null : batch.poll();
    }

    @Keep
    public boolean applyLogFilter(String token, String id, String mask) {
        ConsoleFilterBatch batch = batchFor(token);
        if (batch == null || !batch.answer(id, mask)) return false;
        onNewLog(null);
        return true;
    }

    @Keep
    public synchronized void endLogFilter(String token) {
        if (batchFor(token) != null) setLogFilter(null);
    }

    @Keep
    public void reload() {
        mReloadPending.set(true);
        ConsoleFilterBatch batch = mBatch;
        if (batch != null) batch.reset();
        onNewLog(null);
    }

    @Override
    public void onNewLog(ConsoleImpl.LogEntry logEntry) {
        if (mRefreshPending.compareAndSet(false, true)) postDelayed(mRefresh, 16L);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateEmbeddedBackground();
        mShouldStopRefresh = false;
        if (mConsole != null) mConsole.addLogListener(this);
        removeCallbacks(mRefresh);
        mRefreshPending.set(false);
        reload();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mShouldStopRefresh = true;
        ConsoleFilterBatch batch = mBatch;
        if (batch != null) batch.reset();
        removeCallbacks(mRefresh);
        mRefreshPending.set(false);
        if (mConsole != null) mConsole.removeLogListener(this);
    }


    @Override
    public void onLogClear() {
        reload();
    }

    private void refreshLog() {
        boolean follow = true;
        LinearLayoutManager manager = (LinearLayoutManager) mLogListRecyclerView.getLayoutManager();
        if (manager != null && !mFilteredEntries.isEmpty()) {
            int lastVisible = manager.findLastVisibleItemPosition();
            // 「左下角输出日志不翻滚」根因：notifyDataSetChanged() 之后的一瞬间 RecyclerView 还没布局出
            // 任何子项，findLastVisibleItemPosition() 返回 -1，旧条件 -1 >= size-2 恒为 false，于是 follow
            // 永久 false、日志再不跟到底。这里把 -1（未布局/无可见项）按「跟随」处理。
            follow = lastVisible < 0 || lastVisible >= mFilteredEntries.size() - 2;
        }
        if (mConsole == null) return;
        boolean reload = mReloadPending.getAndSet(false);
        ConsoleFilterBatch batch = mBatch;
        ArrayList<ConsoleImpl.LogEntry> logs = mConsole.getAllLogs();
        int oldVisibleSize = mFilteredEntries.size();
        if (!reload && batch != null) {
            if (!batch.drainTo(mFilteredEntries)) mFilterFailed = true;
            if (batch.busy()) return;
        }
        ArrayList<ConsoleImpl.LogEntry> pending;
        boolean more;
        synchronized (logs) {
            int size = logs.size();
            reload |= mSeenLogCount > size;
            if (reload) {
                mSeenLogCount = 0;
                mFilteredEntries.clear();
                mFilterFailed = false;
                oldVisibleSize = 0;
                if (batch != null) batch.reset();
            }
            int start = mSeenLogCount;
            if (batch == null || mFilterFailed) {
                mSeenLogCount = size;
            } else {
                int chars = 0;
                while (mSeenLogCount < size && mSeenLogCount - start < ConsoleFilterBatch.MAX_ROWS
                        && chars < ConsoleFilterBatch.MAX_CHARS) {
                    CharSequence content = logs.get(mSeenLogCount++).content;
                    if (content != null) chars += content.length();
                }
            }
            pending = new ArrayList<>(logs.subList(start, mSeenLogCount));
            more = mSeenLogCount < size;
        }
        // Only Rhino can run its synchronous Java predicate on the UI thread.
        // Queue other engines' work outside the shared log lock.
        Predicate<LogItem> filter = mLogFilter;
        String query = mSearchQuery;
        int minimum = mMinimumLogLevel;
        ArrayList<ConsoleImpl.LogEntry> candidates = batch == null ? mFilteredEntries : new ArrayList<>();
        for (ConsoleImpl.LogEntry entry : pending) {
            if (mFilterFailed) break;
            if (entry.level < minimum) continue;
            if (!query.isEmpty() && (entry.content == null ||
                    !entry.content.toString().toLowerCase(Locale.ROOT).contains(query))) continue;
            if (batch == null && filter != null) {
                try {
                    if (!filter.test(new LogItem(entry))) continue;
                } catch (RuntimeException error) {
                    mFilterFailed = true;
                    Log.w("ConsoleView", "Log filter failed, paused until reload", error);
                    break;
                }
            }
            candidates.add(entry);
        }
        if (batch != null && !candidates.isEmpty()) {
            batch.offer(candidates);
            notifyBatch(batch);
        } else if (more) {
            onNewLog(null);
        }
        int inserted = mFilteredEntries.size() - oldVisibleSize;
        if (reload) {
            mLogListRecyclerView.getAdapter().notifyDataSetChanged();
        } else if (inserted > 0) {
            mLogListRecyclerView.getAdapter().notifyItemRangeInserted(oldVisibleSize, inserted);
        }
        if ((reload || follow) && inserted > 0) {
            mLogListRecyclerView.scrollToPosition(mFilteredEntries.size() - 1);
        }
    }

    public void setWindow(ResizableExpandableFloatyWindow window) {
        mWindow = window;
    }

    public void showEditText() {
        post(() -> {
            mWindow.requestWindowFocus();
            //mInputContainer.setVisibility(VISIBLE);
            mEditText.requestFocus();
        });
    }

    private class ViewHolder extends RecyclerView.ViewHolder {

        TextView textView;

        public ViewHolder(View itemView) {
            super(itemView);
            textView = (TextView) itemView;
        }
    }

    private class Adapter extends RecyclerView.Adapter<ViewHolder> {

        @Override
        public ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            return new ViewHolder(LayoutInflater.from(getContext()).inflate(R.layout.console_view_item, parent, false));
        }

        @Override
        public void onBindViewHolder(ViewHolder holder, int position) {
            ConsoleImpl.LogEntry logEntry = mFilteredEntries.get(position);
            // A script may have hidden the previous row in its child-attach listener.
            ViewGroup.LayoutParams params = holder.itemView.getLayoutParams();
            if (params.height == 0) params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            holder.textView.setText(logEntry.content);
            holder.textView.setTextColor(mColors.get(logEntry.level, mColors.get(Log.DEBUG, android.graphics.Color.WHITE)));
            if (mTextSizeSp > 0) {
                holder.textView.setTextSize(mTextSizeSp);
            }
            // 长按复制单条日志；悬浮控制台与日志页共用这段逻辑。
            holder.itemView.setOnLongClickListener(v -> copyLogEntry(v.getContext(), logEntry.content));
        }

        @Override
        public int getItemCount() {
            return mFilteredEntries.size();
        }
    }

    /** 长按复制单条日志（悬浮控制台与日志页共用）。 */
    private static boolean copyLogEntry(android.content.Context context, CharSequence content) {
        android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                context.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            return false;
        }
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("log", content));
        android.widget.Toast.makeText(context, "已复制该条日志", android.widget.Toast.LENGTH_SHORT).show();
        return true;
    }
}
