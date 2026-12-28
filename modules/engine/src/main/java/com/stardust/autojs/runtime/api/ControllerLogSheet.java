package com.stardust.autojs.runtime.api;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.stardust.autojs.core.console.ConsoleImpl;
import com.stardust.autojs.core.console.ConsoleImpl.LogEntry;
import com.stardust.autojs.core.console.ConsoleLogStyle;
import com.stardust.autojs.execution.ScriptUiDisplay;
import com.stardust.autojs.overlay.OverlayRegistry;
import com.stardust.enhancedfloaty.util.WindowTypeCompat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** An in-place log viewer for one controller's child execution. UI mutations run on main. */
final class ControllerLogSheet {
    private static final int MAX_ROWS = 2000;
    private static final int MAX_CLIP_CHARS = 256 * 1024;
    private static final SparseArray<ControllerLogSheet> ACTIVE = new SparseArray<>();
    private final Context visual;
    private final ScriptUiDisplay display;
    private final int ownerId;
    private final WindowManager windows;
    private final int displayId;
    private volatile Panel panel;
    private ConsoleImpl console;
    private boolean dark;

    ControllerLogSheet(Context visual, ScriptUiDisplay display, int ownerId) {
        // Preserve the bar's display and theme. An application context would target the phone.
        this.visual = visual;
        this.display = display;
        this.ownerId = ownerId;
        windows = visual.getSystemService(WindowManager.class);
        displayId = display == null ? windows.getDefaultDisplay().getDisplayId() : display.getId();
        dark = (visual.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    void setDark(boolean value) {
        dark = value;
        if (panel != null) panel.applyTheme();
    }

    void setConsole(Console child) {
        ConsoleImpl next = child instanceof ConsoleImpl ? (ConsoleImpl) child : null;
        if (next == console) return;
        if (panel != null && console != null) console.removeLogListener(panel);
        console = next;
        if (panel != null) panel.bind();
    }

    boolean isShowing() { return panel != null; }

    boolean toggle() {
        if (isShowing()) {
            dismiss();
            return false;
        }
        if (display != null) display.checkAvailable(visual);
        if (windows.getDefaultDisplay().getDisplayId() != displayId) {
            throw new IllegalStateException("无法将运行日志绑定到指定虚拟屏");
        }
        ControllerLogSheet previous = ACTIVE.get(displayId);
        if (previous != null) previous.dismiss();
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                WindowTypeCompat.getWindowType(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.BOTTOM;
        params.setTitle("运行日志");
        Panel next = new Panel();
        windows.addView(next, params);
        panel = next;
        try {
            ACTIVE.put(displayId, this);
            OverlayRegistry.register(ownerId, "floating-controller-log", "local",
                    OverlayRegistry.Kind.OTHER, next, windows, true);
            next.bind();
            if (display != null) display.confirm(visual, next);
            return true;
        } catch (RuntimeException error) {
            dismiss();
            throw error;
        }
    }

    void dismiss() {
        Panel old = panel;
        if (old == null) return;
        try {
            windows.removeViewImmediate(old);
        } catch (IllegalArgumentException gone) {
            Log.d("ControllerLogSheet", "Window already detached", gone);
        } finally {
            old.release();
        }
    }

    private int dp(int size) {
        return Math.round(size * visual.getResources().getDisplayMetrics().density);
    }

    private static String format(LogEntry entry) {
        return ConsoleLogStyle.format(entry.time, entry.level, "",
                entry.content == null ? "" : entry.content.toString());
    }

    private final class Panel extends LinearLayout implements ConsoleImpl.LogListener {
        private final Handler main = new Handler(Looper.getMainLooper());
        private final AtomicBoolean pending = new AtomicBoolean();
        private final LinearLayout sheet = new LinearLayout(visual);
        private final LinearLayout header = new LinearLayout(visual);
        private final TextView title = new TextView(visual);
        private final TextView empty = new TextView(visual);
        private final ListView list = new ListView(visual);
        private final Rows rows = new Rows();
        private final View outside = new View(visual);
        private final Runnable resetTitle = () -> title.setText("运行日志");
        private int clearedThrough = -1;

        Panel() {
            super(visual);
            setOrientation(VERTICAL);
            outside.setContentDescription("收起运行日志");
            outside.setOnClickListener(v -> dismiss());
            addView(outside, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
            sheet.setOrientation(VERTICAL);
            sheet.setPadding(dp(10), dp(6), dp(10), dp(8));
            addView(sheet, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 3));
            header.setGravity(Gravity.CENTER_VERTICAL);
            resetTitle.run();
            title.setTextSize(17);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setPadding(dp(6), 0, 0, 0);
            header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            action("复制", "复制本面板日志", v -> {
                refresh(false);
                copy(rows.entries);
            });
            action("清屏", "仅清空此面板", v -> {
                refresh(false);
                if (rows.getCount() > 0) clearedThrough = rows.getItem(rows.getCount() - 1).id;
                refresh(false);
            });
            action("展开", "全屏查看日志", v -> {
                boolean expand = outside.getVisibility() == VISIBLE;
                outside.setVisibility(expand ? GONE : VISIBLE);
                ((TextView) v).setText(expand ? "还原" : "展开");
                v.setContentDescription(expand ? "还原日志面板" : "全屏查看日志");
            });
            action("×", "关闭运行日志", v -> dismiss()).setTextSize(24);
            sheet.addView(header, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            list.setDivider(null);
            list.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);
            list.setAdapter(rows);
            list.setOnItemLongClickListener((p, v, position, id) -> {
                copy(Collections.singletonList(rows.getItem(position)));
                return true;
            });
            empty.setGravity(Gravity.CENTER);
            empty.setText("暂无日志");
            sheet.addView(empty, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
            sheet.addView(list, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
            list.setEmptyView(empty);
            applyTheme();
        }

        private TextView action(String label, String description, OnClickListener click) {
            TextView view = new TextView(visual);
            view.setText(label);
            view.setTextSize(14);
            view.setGravity(Gravity.CENTER);
            view.setContentDescription(description);
            view.setOnClickListener(click);
            header.addView(view, dp(48), dp(48));
            return view;
        }

        private void applyTheme() {
            setBackgroundColor(dark ? 0x66000000 : 0x44000000);
            GradientDrawable surface = new GradientDrawable();
            surface.setColor(dark ? 0xff202429 : 0xfffafbfc);
            float r = dp(22);
            surface.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
            sheet.setBackground(surface);
            title.setTextColor(dark ? 0xfff2f5f6 : 0xff212629);
            empty.setTextColor(dark ? 0xffbdc6cc : 0xff5a666b);
            for (int i = 1; i < header.getChildCount(); i++) {
                TextView action = (TextView) header.getChildAt(i);
                action.setTextColor(dark ? 0xff80cbc4 : 0xff00695c);
                action.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3666aba7), null, null));
            }
            rows.notifyDataSetChanged();
        }

        void bind() {
            clearedThrough = -1;
            if (console != null) console.addLogListener(this);
            refresh(true);
        }

        @Override public void onNewLog(LogEntry entry) {
            if (panel == this && pending.compareAndSet(false, true)) {
                main.postDelayed(() -> {
                    pending.set(false);
                    if (panel == this) refresh(false);
                }, 65);
            }
        }

        @Override public void onLogClear() { onNewLog(null); }

        private void refresh(boolean initial) {
            List<LogEntry> entries = Collections.emptyList();
            if (console != null) {
                // Same lock as ConsoleImpl.printLine(). Never copy an unbounded script history.
                List<LogEntry> logs = console.getAllLogs();
                synchronized (logs) {
                    int start = Math.max(0, logs.size() - MAX_ROWS);
                    while (start < logs.size() && logs.get(start).id <= clearedThrough) start++;
                    entries = new ArrayList<>(logs.subList(start, logs.size()));
                }
            }
            rows.entries = entries;
            rows.notifyDataSetChanged();
            if (initial && !entries.isEmpty()) list.setSelection(entries.size() - 1);
        }

        private void copy(List<LogEntry> entries) {
            if (entries.isEmpty()) {
                feedback("暂无日志");
                return;
            }
            StringBuilder text = new StringBuilder();
            for (LogEntry entry : entries) {
                if (text.length() > 0) text.append('\n');
                text.append(format(entry));
                if (text.length() > MAX_CLIP_CHARS) {
                    feedback("请长按单行复制");
                    return;
                }
            }
            try {
                visual.getSystemService(ClipboardManager.class)
                        .setPrimaryClip(ClipData.newPlainText("运行日志", text.toString()));
                feedback("已复制");
            } catch (RuntimeException denied) {
                feedback("复制失败");
            }
        }

        private void feedback(String text) {
            // A system toast could show on the phone when this sheet is on another display.
            title.setText(text);
            main.removeCallbacks(resetTitle);
            main.postDelayed(resetTitle, 1800);
        }

        @Override protected void onDetachedFromWindow() {
            release();
            super.onDetachedFromWindow();
        }

        void release() {
            if (panel != this) return;
            panel = null;
            if (ACTIVE.get(displayId) == ControllerLogSheet.this) ACTIVE.remove(displayId);
            if (console != null) console.removeLogListener(this);
            main.removeCallbacksAndMessages(null);
            OverlayRegistry.unregister(this);
        }

        private final class Rows extends BaseAdapter {
            List<LogEntry> entries = Collections.emptyList();
            @Override public int getCount() { return entries.size(); }
            @Override public LogEntry getItem(int i) { return entries.get(i); }
            @Override public long getItemId(int i) { return getItem(i).id; }
            @Override public boolean hasStableIds() { return true; }
            @Override public View getView(int i, View reuse, ViewGroup parent) {
                TextView row;
                if (reuse instanceof TextView) {
                    row = (TextView) reuse;
                } else {
                    row = new TextView(visual);
                    row.setPadding(dp(6), dp(1), dp(6), dp(1));
                    row.setTextSize(13);
                    row.setIncludeFontPadding(false);
                }
                LogEntry entry = getItem(i);
                row.setTextColor(ConsoleLogStyle.color(entry.level, dark));
                row.setText(format(entry));
                return row;
            }
        }
    }
}
