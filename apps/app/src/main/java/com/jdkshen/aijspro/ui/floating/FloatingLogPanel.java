package com.jdkshen.aijspro.ui.floating;

import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.afollestad.materialdialogs.MaterialDialog;
import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.autojs.AutoJs;
import com.jdkshen.aijspro.log.LogClipboard;
import com.jdkshen.aijspro.log.UnifiedConsoleLogBridge;
import com.jdkshen.aijspro.log.UnifiedConsoleLogBridge.Line;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.stardust.autojs.core.console.ConsoleLogStyle;
import com.stardust.autojs.core.console.ConsoleView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Live console shared by the host and all script engines. */
final class FloatingLogPanel extends LinearLayout implements UnifiedConsoleLogBridge.Listener {
    private static final String[] LEVELS = {"全部级别", "调试及以上", "信息及以上", "警告及以上", "错误及以上", "致命"};
    private static final int MAX_LINES = 400;
    private static final int REFRESH_DELAY_MS = 120;

    private final AppThemePalette colors;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable update = this::render;
    private final LogAdapter adapter = new LogAdapter();
    private final ListView list;
    private final TextView empty;
    private final TextView copy;
    private final ConsoleView legacy;
    private int minimumLevel = 2;
    private String query = "";
    private boolean active;
    private boolean refreshPosted;

    FloatingLogPanel(Context context) {
        super(context);
        colors = FloatingUiStyle.palette(context);
        setOrientation(VERTICAL);
        setPadding(dp(16), 0, dp(16), dp(4));
        // Opening the console leaves the keyboard hidden until the filter is tapped.
        setFocusableInTouchMode(true);
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);

        int room = getResources().getDisplayMetrics().heightPixels - dp(226);
        int height = Math.max(dp(96), Math.min(dp(340), room));
        if (!UnifiedConsoleLogBridge.isAvailable()) {
            addView(copyAllButton(context), new LayoutParams(dp(48), dp(48)));
            legacy = new ConsoleView(context);
            legacy.setInputEnabled(false);
            addView(legacy, new LayoutParams(-1, height));
            list = null;
            empty = null;
            copy = null;
            return;
        }
        legacy = null;

        EditText search = new EditText(context);
        search.setSingleLine(true);
        search.setTextSize(FloatingUiStyle.BODY_SP);
        search.setTextColor(colors.textPrimary);
        search.setHintTextColor(colors.textSecondary);
        search.setHint("搜索日志或脚本名");
        search.setPadding(dp(12), 0, dp(12), 0);
        search.setBackground(FloatingUiStyle.surface(context, colors.surfaceSecondary, 12));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                query = value.toString().trim().toLowerCase(Locale.ROOT);
                requestUpdate();
            }
            @Override public void afterTextChanged(Editable value) { }
        });
        LinearLayout searchRow = new LinearLayout(context);
        searchRow.addView(search, new LayoutParams(0, -1, 1));
        searchRow.addView(copyAllButton(context), new LayoutParams(dp(48), -1));
        addView(searchRow, new LayoutParams(-1, dp(48)));

        LinearLayout actions = new LinearLayout(context);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        TextView level = action("全部级别", actions);
        level.setOnClickListener(view -> chooseLevel(level));
        copy = action("复制所示", actions);
        copy.setContentDescription("复制显示日志");
        copy.setOnClickListener(view -> copyVisible());
        action("最新", actions).setOnClickListener(view -> scrollToEnd());
        action("清空", actions).setOnClickListener(view -> confirmClear());
        addView(actions, new LayoutParams(-1, dp(48)));

        FrameLayout output = new FrameLayout(context);
        output.setBackground(FloatingUiStyle.surface(context, colors.surfaceSecondary, 12));
        output.setClipToOutline(true);
        list = new ListView(context);
        list.setDivider(null);
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setPadding(dp(4), dp(6), dp(4), dp(6));
        list.setAdapter(adapter);
        list.setOnItemLongClickListener((parent, row, position, id) -> {
            LogClipboard.copyText(getContext(), adapter.getItem(position).formatted());
            return true;
        });
        output.addView(list, new FrameLayout.LayoutParams(-1, -1));
        empty = new TextView(context);
        empty.setTextColor(colors.textSecondary);
        empty.setTextSize(FloatingUiStyle.BODY_SP);
        empty.setGravity(Gravity.CENTER);
        output.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(empty);
        addView(output, new LayoutParams(-1, height));
    }

    void start() {
        if (legacy != null) {
            legacy.setConsole(AutoJs.getInstance().getGlobalConsole());
            return;
        }
        active = true;
        UnifiedConsoleLogBridge.ensureMainTap();
        UnifiedConsoleLogBridge.addListener(this);
        render();
    }

    void stop() {
        active = false;
        main.removeCallbacks(update);
        refreshPosted = false;
        if (legacy == null) UnifiedConsoleLogBridge.removeListener(this);
    }

    @Override public void onLine(Line line) { requestUpdate(); }

    @Override public void onClear(long generation) { requestUpdate(); }

    private void requestUpdate() {
        if (!active || refreshPosted) return;
        refreshPosted = true;
        main.postDelayed(update, REFRESH_DELAY_MS);
    }

    private void render() {
        refreshPosted = false;
        if (!active) return;
        boolean follow = !list.canScrollVertically(1);
        List<Line> snapshot = UnifiedConsoleLogBridge.snapshot(MAX_LINES);
        List<Line> matches = new ArrayList<>(snapshot.size());
        for (Line line : snapshot) {
            if (line.level >= minimumLevel && (query.isEmpty() || containsQuery(line))) matches.add(line);
        }
        String hint = snapshot.isEmpty() ? "还没有运行日志" : "没有符合筛选条件的日志";
        if (!hint.contentEquals(empty.getText())) empty.setText(hint);
        boolean changed = adapter.replace(matches);
        copy.setEnabled(!matches.isEmpty());
        copy.setAlpha(matches.isEmpty() ? 0.45f : 1f);
        if (changed && follow) scrollToEnd();
    }

    private boolean containsQuery(Line line) {
        return line.name.toLowerCase(Locale.ROOT).contains(query)
                || line.text.toLowerCase(Locale.ROOT).contains(query);
    }

    private void scrollToEnd() {
        int count = adapter.getCount();
        if (count > 0) list.setSelection(count - 1);
    }

    private void chooseLevel(TextView control) {
        MaterialDialog dialog = FloatingUiStyle.dialogBuilder(getContext()).title("日志级别").items(LEVELS)
                .itemsCallbackSingleChoice(minimumLevel - 2, (d, view, index, text) -> {
                    minimumLevel = index + 2;
                    control.setText(text);
                    requestUpdate();
                    return true;
                }).positiveText("确定").negativeText("取消").build();
        showPrompt(dialog);
    }

    private void confirmClear() {
        MaterialDialog dialog = FloatingUiStyle.dialogBuilder(getContext()).title("清空运行日志？")
                .content("会清空编辑器和日志页共享的运行日志。")
                .positiveText("清空").negativeText("取消")
                .onPositive((d, button) -> UnifiedConsoleLogBridge.clear()).build();
        showPrompt(dialog);
    }

    private void showPrompt(MaterialDialog dialog) {
        // These belong to the existing overlay dialog, so they close with its window.
        if (dialog.getWindow() == null || getWindowToken() == null) return;
        WindowManager.LayoutParams params = dialog.getWindow().getAttributes();
        params.type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG;
        params.token = getWindowToken();
        dialog.getWindow().setAttributes(params);
        FloatingUiStyle.prepareDialog(dialog);
        FloatingUiStyle.applyDialog(dialog);
        dialog.show();
    }

    private TextView action(String text, LinearLayout parent) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(FloatingUiStyle.BODY_SP);
        view.setTextColor(FloatingUiStyle.accentText(colors));
        view.setGravity(Gravity.CENTER);
        view.setBackground(FloatingUiStyle.actionBackground(getContext(), Color.TRANSPARENT, 10));
        parent.addView(view, new LayoutParams(0, -1, 1));
        return view;
    }

    private View copyAllButton(Context context) {
        ImageView button = new ImageView(context);
        button.setImageResource(R.drawable.ic_content_copy_white_24dp);
        button.setColorFilter(FloatingUiStyle.accentText(colors));
        button.setBackground(FloatingUiStyle.actionBackground(context, Color.TRANSPARENT, 10));
        button.setPadding(dp(12), dp(12), dp(12), dp(12));
        button.setContentDescription("复制全部日志");
        button.setTooltipText("复制全部日志");
        button.setOnClickListener(view -> LogClipboard.copyAll(getContext()));
        return button;
    }

    private void copyVisible() {
        LogClipboard.copyRows(getContext(), adapter.rows);
    }

    private int dp(float value) { return FloatingUiStyle.dp(getContext(), value); }

    private final class LogAdapter extends BaseAdapter {
        private List<Line> rows = new ArrayList<>();

        boolean replace(List<Line> lines) {
            // A snapshot may wrap the same immutable entries in new Line objects.
            if (rows.size() == lines.size()) {
                int i = 0;
                while (i < lines.size() && rows.get(i).seq == lines.get(i).seq) i++;
                if (i == lines.size()) return false;
            }
            rows = lines;
            notifyDataSetChanged();
            return true;
        }

        @Override public int getCount() { return rows.size(); }
        @Override public Line getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return rows.get(position).seq; }
        @Override public boolean hasStableIds() { return true; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            TextView row = (TextView) recycled;
            if (row == null) {
                row = new TextView(getContext());
                row.setPadding(dp(8), dp(3), dp(8), dp(3));
                row.setTextSize(15f);
            }
            Line line = getItem(position);
            row.setTextColor(ConsoleLogStyle.color(line.level, colors.isDark));
            row.setText(line.formatted());
            return row;
        }
    }
}
