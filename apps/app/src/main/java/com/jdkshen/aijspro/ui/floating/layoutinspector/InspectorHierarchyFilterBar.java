package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;
import com.stardust.view.accessibility.NodeInfo;

import java.util.Locale;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** Fixed inline filter controls. Queries work against one captured tree at a time. */
final class InspectorHierarchyFilterBar extends LinearLayout {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LayoutHierarchyView tree;
    private final Function<Runnable, Future<?>> submit;
    private final EditText query;
    private final TextView count;
    private final ImageButton clear;
    private final Runnable request = this::filterOnWorker;
    private Consumer<String> queryChanged;
    private Consumer<InspectorHierarchyFilter<NodeInfo>> filterChanged;
    private NodeInfo root;
    private Future<?> task;
    private long generation;
    private int total = -1;

    InspectorHierarchyFilterBar(Context context, AppThemePalette palette, LayoutHierarchyView tree,
                                Function<Runnable, Future<?>> submit) {
        super(context);
        this.tree = tree;
        this.submit = submit;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPaddingRelative(dp(12), 0, dp(2), 0);
        setMinimumHeight(dp(48));
        setBackground(FloatingUiStyle.rounded(context, palette.surfaceSecondary, FloatingUiStyle.ROW_RADIUS_DP));
        setClipToOutline(true);

        query = new EditText(context);
        query.setSingleLine(true);
        query.setInputType(InputType.TYPE_CLASS_TEXT);
        query.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        query.setTextSize(14);
        query.setTextColor(palette.textPrimary);
        query.setHintTextColor(palette.textSecondary);
        query.setHint("筛选类名 / 文本 / ID / 描述");
        query.setContentDescription("筛选布局节点");
        query.setPaddingRelative(0, 0, dp(4), 0);
        query.setBackground(null);
        query.setOnEditorActionListener((view, action, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            if (action != EditorInfo.IME_ACTION_DONE && !enter) return false;
            hideKeyboard();
            return true;
        });
        addView(query, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));

        count = new TextView(context);
        count.setGravity(Gravity.CENTER);
        count.setPaddingRelative(dp(4), 0, dp(4), 0);
        count.setSingleLine(true);
        count.setTextSize(12);
        count.setTextColor(palette.textSecondary);
        addView(count, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

        clear = new ImageButton(context);
        clear.setImageResource(R.drawable.ic_close_white_48dp);
        clear.setImageTintList(ColorStateList.valueOf(palette.iconPrimary));
        clear.setScaleType(ImageView.ScaleType.FIT_CENTER);
        clear.setBackground(FloatingUiStyle.actionBackground(context, palette.surfaceSecondary, FloatingUiStyle.ROW_RADIUS_DP));
        clear.setPadding(dp(14), dp(14), dp(14), dp(14));
        clear.setContentDescription("清除节点筛选");
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(view -> query.setText(""));
        addView(clear, new LayoutParams(dp(48), LayoutParams.MATCH_PARENT));

        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                clear.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                if (queryChanged != null) queryChanged.accept(s.toString());
                scheduleFilter();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        tree.setFilterRootListener(newRoot -> {
            root = newRoot;
            total = -1;
            count.setText("");
            scheduleFilter();
        });
    }

    String getQuery() { return query.getText().toString(); }

    void setQuery(String value) {
        if (value == null || value.equals(getQuery())) return;
        query.setText(value);
        query.setSelection(query.length());
    }

    void setOnQueryChanged(Consumer<String> listener) { queryChanged = listener; }

    void setOnFilterChanged(Consumer<InspectorHierarchyFilter<NodeInfo>> listener) {
        filterChanged = listener;
    }

    boolean hasEditorFocus() { return query.hasFocus(); }

    void hideKeyboard() {
        if (!query.hasFocus()) return;
        InputMethodManager keyboard = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(query.getWindowToken(), 0);
        query.clearFocus();
    }

    void close() {
        cancelFilter();
        tree.setFilterRootListener(null);
        filterChanged = null;
        root = null;
    }

    private void scheduleFilter() {
        cancelFilter();
        if (root == null) return;
        if (getQuery().trim().isEmpty()) {
            applyFilter(root, null);
            if (total >= 0) {
                displayCount(total, false);
                return;
            }
        }
        main.postDelayed(request, 120);
    }

    private void cancelFilter() {
        ++generation;
        main.removeCallbacks(request);
        if (task != null) task.cancel(true);
        task = null;
    }

    private void filterOnWorker() {
        NodeInfo snapshot = root;
        if (snapshot == null) return;
        long ticket = generation;
        String input = getQuery().trim().toLowerCase(Locale.ROOT);
        boolean filtering = !input.isEmpty();
        Predicate<NodeInfo> match = filtering ? node -> matches(node, input) : null;
        task = submit.apply(() -> {
            InspectorHierarchyFilter<NodeInfo> result =
                    InspectorHierarchyFilter.build(snapshot, NodeInfo::getChildren, match);
            if (result == null) return;
            main.post(() -> {
                if (ticket != generation || root != snapshot) return;
                task = null;
                total = result.total();
                if (filtering) applyFilter(snapshot, result);
                displayCount(result.matchCount(), filtering);
            });
        });
    }

    private void applyFilter(NodeInfo snapshot, InspectorHierarchyFilter<NodeInfo> filter) {
        tree.applyHierarchyFilter(snapshot, filter);
        if (filterChanged != null) filterChanged.accept(filter);
    }

    private void displayCount(int matches, boolean filtering) {
        count.setText(filtering ? matches + " / " + total : total + " 个");
        count.setContentDescription(filtering ? "匹配 " + matches + " 个，共 " + total + " 个节点"
                : "共 " + total + " 个节点");
    }

    private static boolean matches(NodeInfo node, String input) {
        return InspectorHierarchyFilter.contains(node.getClassName(), input)
                || InspectorHierarchyFilter.contains(node.getText(), input)
                || InspectorHierarchyFilter.contains(node.getFullId(), input)
                || InspectorHierarchyFilter.contains(node.getId(), input)
                || InspectorHierarchyFilter.contains(node.getDesc(), input);
    }

    private int dp(int value) { return FloatingUiStyle.dp(getContext(), value); }
}
