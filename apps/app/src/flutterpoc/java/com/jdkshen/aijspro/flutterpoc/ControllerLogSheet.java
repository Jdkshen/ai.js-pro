package com.jdkshen.aijspro.flutterpoc;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.jdkshen.aijspro.flutterpoc.scriptproc.HostConsoleSink;
import com.jdkshen.aijspro.log.UnifiedLogNavigation;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;
import com.stardust.autojs.core.console.ConsoleLogStyle;

import java.util.Collections;
import java.util.List;

/** Main-thread overlay. The same log stream as the full log page, without taking console ownership. */
final class ControllerLogSheet {
    private static ControllerLogSheet active;
    private final Context app;
    private final WindowManager windows;
    private Panel panel;

    ControllerLogSheet(Context context) {
        app = context.getApplicationContext();
        windows = app.getSystemService(WindowManager.class);
    }

    boolean isShowing() { return panel != null; }

    boolean toggle() {
        if (isShowing()) {
            dismiss();
            return false;
        }
        if (active != null) active.dismiss();
        Panel next = new Panel();
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                PocFloatingBar.BuildVersion.overlayType(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.BOTTOM;
        params.setTitle("运行日志");
        windows.addView(next, params);
        panel = next;
        active = this;
        return true;
    }

    void dismiss() {
        Panel old = panel;
        if (old == null) return;
        try {
            windows.removeViewImmediate(old);
        } catch (IllegalArgumentException alreadyRemoved) {
            if (old.getParent() != null) throw alreadyRemoved;
        } finally {
            old.release();
        }
    }

    private int dp(int value) {
        return Math.round(value * app.getResources().getDisplayMetrics().density);
    }

    private final class Panel extends LinearLayout implements HostConsoleSink.Listener {
        private final AppThemeRepository themes = AppThemeRepository.get(app);
        private final AppThemeRepository.ThemeListener themeListener = ignored -> applyTheme();
        private final LinearLayout sheet;
        private final LinearLayout header;
        private final TextView title;
        private final TextView empty;
        private final ListView list;
        private final Rows rows = new Rows();
        private final Runnable refresh = this::refreshRows;
        private AppThemePalette palette;
        private boolean pending;
        private long clearedThrough;

        Panel() {
            super(FloatingUiStyle.context(app));
            setOrientation(VERTICAL);
            // Consume the dismissal tap so it cannot activate a control in the app behind the sheet.
            View outside = new View(getContext());
            outside.setContentDescription("收起运行日志");
            outside.setOnClickListener(v -> dismiss());
            addView(outside, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
            sheet = new LinearLayout(getContext());
            sheet.setOrientation(VERTICAL);
            sheet.setPadding(dp(10), dp(6), dp(10), dp(8));
            addView(sheet, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 3));
            header = new LinearLayout(getContext());
            header.setGravity(Gravity.CENTER_VERTICAL);
            title = new TextView(getContext());
            title.setText("运行日志");
            title.setTextSize(17);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setPadding(dp(6), 0, 0, 0);
            header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            action("复制", "复制日志", v -> copy());
            action("清屏", "仅清空此面板", v -> {
                clearedThrough = HostConsoleSink.version();
                refreshRows();
            });
            action("展开", "打开完整日志", v -> {
                if (UnifiedLogNavigation.open(app)) dismiss();
                else toast("无法打开完整日志");
            });
            action("×", "关闭运行日志", v -> dismiss()).setTextSize(24);
            sheet.addView(header, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            list = new ListView(getContext());
            list.setDivider(null);
            list.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);
            list.setAdapter(rows);
            empty = new TextView(getContext());
            empty.setGravity(Gravity.CENTER);
            empty.setText("暂无日志");
            sheet.addView(empty, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
            sheet.addView(list, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
            list.setEmptyView(empty);
            applyTheme();
        }

        private TextView action(String text, String description, OnClickListener callback) {
            TextView view = new TextView(getContext());
            view.setGravity(Gravity.CENTER);
            view.setText(text);
            view.setTextSize(14);
            view.setContentDescription(description);
            view.setOnClickListener(callback);
            header.addView(view, dp(48), dp(48));
            return view;
        }

        private void applyTheme() {
            palette = FloatingUiStyle.palette(app);
            setBackgroundColor(palette.scrim);
            GradientDrawable background = new GradientDrawable();
            background.setColor(palette.surfaceElevated);
            float r = dp(22);
            background.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
            sheet.setBackground(background);
            title.setTextColor(palette.textPrimary);
            empty.setTextColor(palette.textSecondary);
            for (int i = 1; i < header.getChildCount(); i++) {
                TextView button = (TextView) header.getChildAt(i);
                button.setTextColor(FloatingUiStyle.accentText(palette));
                button.setBackground(FloatingUiStyle.actionBackground(getContext(), 0, 14));
            }
            rows.notifyDataSetChanged();
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            themes.addListener(themeListener);
            HostConsoleSink.addListener(this);
            refreshRows();
            if (!rows.entries.isEmpty()) list.setSelection(rows.getCount() - 1);
        }

        @Override protected void onDetachedFromWindow() {
            release();
            super.onDetachedFromWindow();
        }

        private void release() {
            themes.removeListener(themeListener);
            HostConsoleSink.removeListener(this);
            removeCallbacks(refresh);
            if (panel == this) {
                panel = null;
                if (active == ControllerLogSheet.this) active = null;
            }
        }

        @Override public void onConsoleLine(HostConsoleSink.Entry entry) {
            if (!pending && isAttachedToWindow()) {
                pending = true;
                postDelayed(refresh, 65);
            }
        }

        @Override public void onConsoleCleared(long generation) {
            clearedThrough = 0;
            refreshRows();
        }

        private void refreshRows() {
            removeCallbacks(refresh);
            pending = false;
            List<HostConsoleSink.Entry> all = HostConsoleSink.snapshot(HostConsoleSink.MAX_BUFFER_LINES);
            int start = 0;
            while (start < all.size() && all.get(start).seq <= clearedThrough) start++;
            rows.entries = all.subList(start, all.size());
            rows.notifyDataSetChanged();
        }

        private void copy() {
            refreshRows();
            if (rows.entries.isEmpty()) {
                toast("暂无日志");
                return;
            }
            StringBuilder text = new StringBuilder();
            for (HostConsoleSink.Entry entry : rows.entries) {
                if (text.length() > 0) text.append('\n');
                text.append(HostConsoleSink.formatLine(entry));
                if (text.length() > 256 * 1024) {
                    toast("日志过长，请展开完整日志后导出");
                    return;
                }
            }
            try {
                app.getSystemService(ClipboardManager.class)
                        .setPrimaryClip(ClipData.newPlainText("运行日志", text.toString()));
                if (android.os.Build.VERSION.SDK_INT < 33) toast("已复制日志");
            } catch (RuntimeException unavailable) {
                toast("无法写入剪贴板");
            }
        }

        private void toast(String message) {
            Toast.makeText(app, message, Toast.LENGTH_SHORT).show();
        }

        private final class Rows extends BaseAdapter {
            List<HostConsoleSink.Entry> entries = Collections.emptyList();
            @Override public int getCount() { return entries.size(); }
            @Override public HostConsoleSink.Entry getItem(int i) { return entries.get(i); }
            @Override public long getItemId(int i) { return getItem(i).seq; }
            @Override public boolean hasStableIds() { return true; }
            @Override public boolean isEnabled(int i) { return false; }
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public View getView(int i, View recycled, ViewGroup parent) {
                TextView line = recycled instanceof TextView ? (TextView) recycled : new TextView(getContext());
                line.setPadding(dp(6), dp(1), dp(6), dp(1));
                line.setTextSize(13);
                line.setIncludeFontPadding(false);
                HostConsoleSink.Entry entry = getItem(i);
                line.setTextColor(ConsoleLogStyle.color(entry.level, palette.isDark));
                line.setText(HostConsoleSink.formatLine(entry));
                return line;
            }
        }
    }
}
