package com.jdkshen.aijspro.ui.floating;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.graphics.ColorUtils;

import com.afollestad.materialdialogs.MaterialDialog;
import com.jdkshen.aijspro.external.HostScripts;
import com.jdkshen.aijspro.external.foreground.RunningTaskState;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.stardust.app.DialogUtils;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/** The floating task list displays the same live executions as the host task manager. */
final class FloatingTaskPanel {
    private static final int REFRESH_INTERVAL_MS = 500;
    private static final int STOP_RETRY_MS = 2500;
    private static final String TAG = "FloatingTaskPanel";
    private static final AtomicBoolean STOP_ALL_QUEUED = new AtomicBoolean();
    private static final Executor WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "floating-script-tasks");
        thread.setDaemon(true);
        return thread;
    });

    private final Context context;
    private final AppThemePalette colors;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final RunningTaskState taskState = new RunningTaskState();
    private final Map<String, Long> stopRequests = new HashMap<>();
    private final Set<String> batchTokens = new HashSet<>();
    private final Runnable refresh = this::refresh;
    private final TaskAdapter adapter = new TaskAdapter();
    private List<RunningTaskState.Task> rows = Collections.emptyList();
    private TextView summary;
    private TextView emptyTasks;
    private TextView stopAll;
    private ListView list;
    private boolean visible;
    private boolean refreshing;

    private FloatingTaskPanel(Context context) {
        this.context = FloatingUiStyle.context(context);
        colors = FloatingUiStyle.palette(this.context);
    }

    static MaterialDialog show(Context context, Runnable onDismiss, Runnable launchFiles) {
        return new FloatingTaskPanel(context).open(onDismiss, launchFiles);
    }

    static void stopAll(Context context) {
        if (!STOP_ALL_QUEUED.compareAndSet(false, true)) return;
        Context application = context.getApplicationContext();
        Context target = application == null ? context : application;
        WORKER.execute(() -> {
            String message;
            try {
                List<RunningTaskState.Task> tasks = liveTasks(HostScripts.runningNotificationTasks());
                int notStopped = stopTasks(tasks, HostScripts::stopNotificationTask).size();
                message = stopSummary(tasks.size(), notStopped);
            } catch (RuntimeException error) {
                Log.w(TAG, "悬浮菜单停止请求失败", error);
                message = "停止请求失败，请重试";
            } finally {
                STOP_ALL_QUEUED.set(false);
            }
            String result = message;
            new Handler(Looper.getMainLooper()).post(() -> toast(target, result));
        });
    }

    static int stopSnapshot(JSONArray snapshot, Predicate<String> stop) {
        return stopTasks(liveTasks(snapshot), stop).size();
    }

    private static List<RunningTaskState.Task> liveTasks(JSONArray snapshot) {
        return new RunningTaskState().update(snapshot, System.currentTimeMillis());
    }

    private static Set<String> stopTasks(List<RunningTaskState.Task> snapshot, Predicate<String> stop) {
        // Only request the captured execution tokens. The host removes each record after the run ends.
        Set<String> notStopped = new HashSet<>();
        for (RunningTaskState.Task task : snapshot) {
            try {
                if (!stop.test(task.token)) notStopped.add(task.token);
            } catch (RuntimeException error) {
                Log.w(TAG, "停止脚本请求失败", error);
                notStopped.add(task.token);
            }
        }
        return notStopped;
    }

    static String stopSummary(int total, int notStopped) {
        if (total == 0) return "没有正在运行的脚本";
        if (notStopped == 0) return "已请求停止 " + total + " 个脚本";
        if (notStopped == total) return "未能提交停止请求，请重试";
        return "已请求停止 " + (total - notStopped) + " 个脚本，" + notStopped + " 个未提交";
    }

    private MaterialDialog open(Runnable onDismiss, Runnable launchFiles) {
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(12));

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout heading = new LinearLayout(context);
        heading.setOrientation(LinearLayout.VERTICAL);
        TextView title = label("运行任务", FloatingUiStyle.TITLE_SP, colors.textPrimary);
        title.setTypeface(null, Typeface.BOLD);
        heading.addView(title);
        summary = label("", FloatingUiStyle.SECONDARY_SP, colors.textSecondary);
        summary.setVisibility(View.GONE);
        heading.addView(summary);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        TextView close = action("关闭", colors.surfaceSecondary, colors.textPrimary);
        close.setContentDescription("关闭任务窗口");
        header.addView(close, new LinearLayout.LayoutParams(dp(54), dp(48)));
        content.addView(header);

        list = new ListView(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int room = getResources().getDisplayMetrics().heightPixels - dp(136);
                int limit = Math.max(1, Math.min(dp(320), room));
                if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
                    limit = Math.min(limit, MeasureSpec.getSize(heightSpec));
                }
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            }
        };
        list.setAdapter(adapter);
        list.setDivider(new ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(dp(6));
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        LinearLayout.LayoutParams listLayout = new LinearLayout.LayoutParams(-1, -2);
        listLayout.topMargin = dp(8);
        content.addView(list, listLayout);
        emptyTasks = label("正在读取任务…", FloatingUiStyle.SECONDARY_SP, colors.textSecondary);
        emptyTasks.setGravity(Gravity.CENTER);
        emptyTasks.setMinHeight(dp(64));
        content.addView(emptyTasks, new LinearLayout.LayoutParams(-1, -2));
        list.setEmptyView(emptyTasks);

        LinearLayout footer = new LinearLayout(context);
        footer.setPadding(0, dp(8), 0, 0);
        TextView files = action("脚本文件", colors.accent, FloatingUiStyle.onColor(colors.accent));
        footer.addView(files, new LinearLayout.LayoutParams(0, dp(48), 1));
        stopAll = action("全部停止", colors.danger, FloatingUiStyle.onColor(colors.danger));
        setActionEnabled(stopAll, false);
        stopAll.setOnClickListener(view -> requestStop(rows, true));
        LinearLayout.LayoutParams stopLayout = new LinearLayout.LayoutParams(0, dp(48), 1);
        stopLayout.setMarginStart(dp(8));
        footer.addView(stopAll, stopLayout);
        content.addView(footer);

        MaterialDialog dialog = FloatingUiStyle.dialogBuilder(context).customView(content, false).build();
        FloatingUiStyle.prepareDialog(dialog);
        FloatingUiStyle.applyDialog(dialog, 360);
        close.setOnClickListener(view -> dialog.dismiss());
        files.setOnClickListener(view -> {
            dialog.dismiss();
            launchFiles.run();
        });
        dialog.setOnShowListener(ignored -> {
            visible = true;
            refresh();
        });
        dialog.setOnDismissListener(ignored -> {
            visible = false;
            main.removeCallbacks(refresh);
            onDismiss.run();
        });
        return DialogUtils.showDialog(dialog);
    }

    private void refresh() {
        if (!visible || refreshing) return;
        refreshing = true;
        WORKER.execute(() -> {
            List<RunningTaskState.Task> latest = taskState.update(HostScripts.runningNotificationTasks(),
                    System.currentTimeMillis());
            main.post(() -> {
                refreshing = false;
                if (!visible) return;
                int pendingBefore = stopRequests.size();
                int stillRunning = expireStopRequests(latest);
                boolean requestsChanged = pendingBefore != stopRequests.size();
                boolean changed = requestsChanged || hasRowsChanged(latest);
                rows = latest;
                if (changed) adapter.notifyDataSetChanged();
                else updateElapsedTimes();
                updateActions();
                if (stillRunning > 0) {
                    toast(context, stillRunning == 1 ? "脚本仍在运行，可重试停止"
                            : "有 " + stillRunning + " 个脚本仍在运行，可重试停止");
                }
                main.postDelayed(refresh, REFRESH_INTERVAL_MS);
            });
        });
    }

    private void updateActions() {
        boolean hasRows = !rows.isEmpty();
        if (!hasRows) updateText(emptyTasks, "没有正在运行的脚本");
        summary.setVisibility(hasRows ? View.VISIBLE : View.GONE);
        if (hasRows) {
            int stopping = stopRequests.size();
            updateText(summary, rows.size() + " 个脚本运行中"
                    + (stopping == 0 ? "" : " · " + stopping + " 个正在停止"));
        }
        boolean stoppingAll = !batchTokens.isEmpty();
        updateText(stopAll, stoppingAll ? "正在停止…" : "全部停止");
        setActionEnabled(stopAll, !stoppingAll && rows.size() > stopRequests.size());
    }

    private void updateElapsedTimes() {
        long now = System.currentTimeMillis();
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            if (child instanceof TaskRow) ((TaskRow) child).updateElapsed(now);
        }
    }

    private boolean hasRowsChanged(List<RunningTaskState.Task> latest) {
        if (rows.size() != latest.size()) return true;
        for (int i = 0; i < rows.size(); i++) {
            RunningTaskState.Task old = rows.get(i);
            RunningTaskState.Task current = latest.get(i);
            if (!old.token.equals(current.token) || !old.name.equals(current.name)
                    || !old.engine.equals(current.engine) || old.startedAt != current.startedAt) return true;
        }
        return false;
    }

    private int expireStopRequests(List<RunningTaskState.Task> latest) {
        if (stopRequests.isEmpty()) return 0;
        long now = SystemClock.uptimeMillis();
        Set<String> active = new HashSet<>();
        for (RunningTaskState.Task task : latest) active.add(task.token);
        int timedOut = 0;
        Iterator<Map.Entry<String, Long>> entries = stopRequests.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<String, Long> entry = entries.next();
            boolean running = active.contains(entry.getKey());
            if (!running || now >= entry.getValue()) {
                batchTokens.remove(entry.getKey());
                entries.remove();
                if (running) timedOut++;
            }
        }
        return timedOut;
    }

    private void requestStop(List<RunningTaskState.Task> tasks, boolean all) {
        if (all && !batchTokens.isEmpty()) return;
        List<RunningTaskState.Task> targets = new ArrayList<>();
        for (RunningTaskState.Task task : tasks) {
            if (stopRequests.putIfAbsent(task.token, Long.MAX_VALUE) == null) targets.add(task);
        }
        if (targets.isEmpty()) return;
        if (all) {
            for (RunningTaskState.Task task : tasks) batchTokens.add(task.token);
        }
        adapter.notifyDataSetChanged();
        updateActions();
        WORKER.execute(() -> {
            Set<String> notStopped = stopTasks(targets, HostScripts::stopNotificationTask);
            main.post(() -> {
                if (!visible) return;
                long now = SystemClock.uptimeMillis();
                for (RunningTaskState.Task task : targets) {
                    if (stopRequests.containsKey(task.token)) {
                        stopRequests.put(task.token, notStopped.contains(task.token) ? now : now + STOP_RETRY_MS);
                    }
                }
                main.removeCallbacks(refresh);
                refresh();
            });
        });
    }

    private int dp(int value) {
        return FloatingUiStyle.dp(context, value);
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(context);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private TextView action(String text, int background, int foreground) {
        TextView view = label(text, FloatingUiStyle.BODY_SP, foreground);
        view.setGravity(Gravity.CENTER);
        view.setFocusable(true);
        view.setBackground(FloatingUiStyle.actionBackground(context, background, FloatingUiStyle.ROW_RADIUS_DP));
        return view;
    }

    private static void setActionEnabled(View view, boolean enabled) {
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : .55f);
    }

    private static void updateText(TextView view, String text) {
        if (!TextUtils.equals(view.getText(), text)) view.setText(text);
    }

    private static void toast(Context context, String message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }

    private final class TaskAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public RunningTaskState.Task getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            TaskRow row = convertView instanceof TaskRow ? (TaskRow) convertView : new TaskRow();
            row.bind(getItem(position));
            return row;
        }
    }

    private final class TaskRow extends LinearLayout {
        private final TextView name;
        private final TextView engine;
        private final TextView elapsed;
        private final TextView stop;
        private long startedAt;

        TaskRow() {
            super(FloatingTaskPanel.this.context);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(12), dp(6), dp(6), dp(6));
            GradientDrawable card = FloatingUiStyle.rounded(context, colors.rowBackground, FloatingUiStyle.ROW_RADIUS_DP);
            card.setStroke(dp(1), colors.divider);
            setBackground(card);
            LinearLayout labels = new LinearLayout(context);
            labels.setOrientation(LinearLayout.VERTICAL);
            name = label("", FloatingUiStyle.BODY_SP, colors.textPrimary);
            name.setTypeface(null, Typeface.BOLD);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            engine = label("", FloatingUiStyle.SECONDARY_SP, colors.textSecondary);
            engine.setSingleLine(true);
            engine.setEllipsize(TextUtils.TruncateAt.END);
            engine.setPadding(dp(6), dp(1), dp(6), dp(1));
            GradientDrawable badge = FloatingUiStyle.rounded(context, colors.surfaceSecondary, 6);
            engine.setBackground(badge);
            labels.addView(name);
            LinearLayout details = new LinearLayout(context);
            details.setGravity(Gravity.CENTER_VERTICAL);
            details.addView(engine, new LayoutParams(-2, -2));
            elapsed = label("", FloatingUiStyle.SECONDARY_SP, colors.textSecondary);
            elapsed.setSingleLine(true);
            LayoutParams elapsedLayout = new LayoutParams(-2, -2);
            elapsedLayout.setMarginStart(dp(8));
            details.addView(elapsed, elapsedLayout);
            LayoutParams detailsLayout = new LayoutParams(-2, -2);
            detailsLayout.topMargin = dp(4);
            labels.addView(details, detailsLayout);
            addView(labels, new LayoutParams(0, -2, 1));
            int stopSurface = ColorUtils.blendARGB(colors.rowBackground, colors.danger, colors.isDark ? .18f : .10f);
            stop = action("停止并移除", stopSurface, FloatingUiStyle.textAccent(colors.danger, stopSurface));
            stop.setPadding(dp(10), 0, dp(10), 0);
            LayoutParams stopLayout = new LayoutParams(-2, dp(48));
            stopLayout.setMarginStart(dp(8));
            addView(stop, stopLayout);
        }

        void bind(RunningTaskState.Task task) {
            name.setText(task.name);
            engine.setText(task.engine);
            startedAt = task.startedAt;
            updateElapsed(System.currentTimeMillis());
            boolean stopping = stopRequests.containsKey(task.token);
            stop.setText(stopping ? "正在停止" : "停止并移除");
            stop.setContentDescription((stopping ? "正在停止 " : "停止并移除 ") + task.name);
            setActionEnabled(stop, !stopping);
            stop.setOnClickListener(view -> requestStop(Collections.singletonList(task), false));
        }

        void updateElapsed(long now) {
            updateText(elapsed, RunningTaskState.elapsed(now - startedAt));
        }
    }
}
