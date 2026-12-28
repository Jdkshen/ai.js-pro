package com.jdkshen.aijspro.ui.terminal;

import com.jdkshen.aijspro.R;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.mcp.McpAndroidTerminal;
import com.jdkshen.aijspro.mcp.McpTerminalJobs;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A small, service-free command terminal that works on current Android. */
public final class EmbeddedTerminalActivity extends Activity {

    public static final String EXTRA_WORKING_DIRECTORY = "working_directory";
    public static final String EXTRA_INITIAL_COMMAND = "initial_command";
    public static final String EXTRA_BACKEND = "backend";

    private static final String BACKEND_APP = "app";
    private static final String BACKEND_SHIZUKU = "shizuku";
    private static final String BACKEND_ADB = "adb";

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService mStatusExecutor = Executors.newSingleThreadExecutor();
    private TextView mConsole;
    private EditText mCommand;
    private ScrollView mScrollView;
    private File mWorkingDirectory;
    private McpTerminalJobs mTerminal;
    private volatile String mJobId;
    private volatile boolean mRunning;
    private volatile String mSubmittedBackend = BACKEND_APP;
    private volatile String mExecutionBackend;
    private int mBackendStatusGeneration;
    private Button mStop;
    private Spinner mBackend;
    private TextView mBackendStatus;
    private AppThemePalette mPalette;
    private LinearLayout mRootLayout;
    private TextView mRunStatus;
    private TextView mOutputStatus;
    private android.widget.HorizontalScrollView mQuickBar;
    private Button mClear;
    private Button mCopy;
    private Button mSubmit;
    private LinearLayout mRunControls;
    private Button mHistoryButton;
    private TextView mTitle;
    private final java.util.List<Button> mThemeButtons = new java.util.ArrayList<>();
    /** 控制台是否跟随最新输出（用户上翻时暂停，滚回底部恢复）。 */
    private boolean mFollowTail = true;
    /** 命令历史（↑/↓ 回溯），最多 {@link #HISTORY_LIMIT} 条。 */
    private final java.util.List<String> mHistory = new java.util.ArrayList<>();
    private int mHistoryCursor = -1;
    private String mDraft = "";
    private static final int HISTORY_LIMIT = 50;
    private static final int CONSOLE_MAX_CHARS = 200_000;
    private static final String HISTORY_PREFS = "terminal_history";
    private final android.os.Handler mStatusHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable mRefreshAfterIdle = () -> {
        if (!mRunning && BACKEND_ADB.equals(selectedBackend())) refreshBackendStatus();
    };
    private long mRunStartedAt;
    private java.lang.Runnable mStatusTick;
    private final AppThemeRepository.ThemeListener mThemeListener = this::applyThemePalette;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mPalette = AppThemeRepository.get(this).getPalette();
        getWindow().setStatusBarColor(mPalette.statusBar);
        getWindow().setNavigationBarColor(mPalette.navigationBar);

        String requestedPath = getIntent().getStringExtra(EXTRA_WORKING_DIRECTORY);
        File requestedDirectory = requestedPath == null ? null : new File(requestedPath);
        mWorkingDirectory = requestedDirectory != null && requestedDirectory.isDirectory()
                ? requestedDirectory : getFilesDir();
        McpAndroidTerminal backend = new McpAndroidTerminal(this);
        mTerminal = new McpTerminalJobs(new File("/"), backend::launch, 1, 4, 256 * 1024);

        int padding = Math.round(12f * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        mRootLayout = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(padding, padding, padding, padding);
        root.setBackgroundColor(mPalette.terminalBackground);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        Button back = terminalButton("返回");
        back.setOnClickListener(view -> finish());
        header.addView(back);
        TextView title = new TextView(this);
        mTitle = title;
        title.setText("终端");
        title.setTextSize(20);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(mPalette.terminalForeground);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button help = terminalButton("帮助");
        help.setOnClickListener(view -> new android.app.AlertDialog.Builder(this)
                .setTitle("终端使用")
                .setMessage("应用（app）适合文件和构建命令。外部 Shizuku（shizuku）需启动外部服务并授权。"
                        + "内置 ADB（adb）需在组件页完成无线调试配对。开启自动重连后，执行命令时会尝试连接，空闲后释放。\n\n"
                        + "手机上选择内置 ADB 或已授权的外部 Shizuku 后，直接输入设备命令，例如 id -u。电脑命令开头的 adb shell 不用输入。应用 UID 无法代替 ADB 授权。\n\n"
                        + "三种后端独立选择。内置 ADB 连接失败时不会改用外部服务或应用身份。\n\n"
                        + "每次执行创建独立命令环境，cd 的目录会保留；其他环境变量请与命令写在同一次执行中。\n\n"
                        + "运行时输入框用于发送标准输入；结束输入会发送 EOF。停止只结束当前命令及其子进程。\n\n"
                        + "历史可重新填入命令；长按输入框可以粘贴，长按输出可以选择复制。")
                .setPositiveButton("知道了", null).show());
        header.addView(help);
        root.addView(header);

        mBackendStatus = new TextView(this);
        mBackendStatus.setTextColor(mPalette.textSecondary);
        mBackendStatus.setTextSize(12f);
        mBackendStatus.setText(R.string.host_terminal_app_label);
        mBackendStatus.setPadding(0, 0, 0, Math.max(4, padding / 2));
        root.addView(mBackendStatus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mBackend = new Spinner(this);
        ArrayAdapter<String> backendAdapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item,
                new String[]{"后端：应用 UID（app）", "后端：外部 Shizuku（shizuku）", "后端：内置 ADB（adb）"}) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                View view = super.getView(position, convertView, parent);
                if (view instanceof TextView) ((TextView) view).setTextColor(mPalette.textPrimary);
                return view;
            }
            @Override public View getDropDownView(int position, View convertView, ViewGroup parent) {
                View view = super.getDropDownView(position, convertView, parent);
                view.setBackgroundColor(mPalette.surfaceSecondary);
                if (view instanceof TextView) ((TextView) view).setTextColor(mPalette.textPrimary);
                return view;
            }
        };
        backendAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mBackend.setAdapter(backendAdapter);
        String requestedBackend = getIntent().getStringExtra(EXTRA_BACKEND);
        mBackend.setSelection(BACKEND_ADB.equals(requestedBackend) ? 2 : BACKEND_SHIZUKU.equals(requestedBackend) ? 1 : 0, false);
        mBackend.setBackgroundTintList(android.content.res.ColorStateList.valueOf(mPalette.surfaceSecondary));
        root.addView(mBackend, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 运行状态行：空闲给 cwd，运行中给 jobId + 计时，结束后给退出码 + 耗时。
        mRunStatus = new TextView(this);
        mRunStatus.setSingleLine(true);
        mRunStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mRunStatus.setTextColor(mPalette.textSecondary);
        mRunStatus.setTextSize(12f);
        mRunStatus.setPadding(0, Math.max(4, padding / 2), 0, 0);
        root.addView(mRunStatus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mOutputStatus = new TextView(this);
        mOutputStatus.setText("输出过长，已保留最近的内容");
        mOutputStatus.setTextSize(12f);
        mOutputStatus.setTextColor(mPalette.textSecondary);
        mOutputStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        mOutputStatus.setVisibility(View.GONE);
        root.addView(mOutputStatus);

        mScrollView = new ScrollView(this);
        mScrollView.setFillViewport(true);
        mScrollView.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop,
                                                oldRight, oldBottom) -> {
            if (mFollowTail && bottom - top != oldBottom - oldTop) scrollToTail();
        });
        mConsole = new TextView(this);
        mConsole.setTextColor(mPalette.terminalForeground);
        mConsole.setTextSize(14f);
        mConsole.setTypeface(Typeface.MONOSPACE);
        mConsole.setTextIsSelectable(true);
        mConsole.setPadding(0, 0, 0, padding);
        mConsole.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop,
                                             oldRight, oldBottom) -> {
            if (mFollowTail && bottom - top != oldBottom - oldTop) scrollToTail();
        });
        mScrollView.addView(mConsole, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(mScrollView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mCommand = new EditText(this);
        mCommand.setSingleLine(true);
        mCommand.setTextColor(mPalette.terminalForeground);
        mCommand.setHintTextColor(mPalette.textSecondary);
        mCommand.setTypeface(Typeface.MONOSPACE);
        mCommand.setTextSize(15f);
        styleCommandField();
        mCommand.setImeOptions(EditorInfo.IME_ACTION_SEND);
        mCommand.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        mCommand.setPadding(padding, padding, padding, padding);
        mCommand.setOnEditorActionListener((view, actionId, event) -> {
            boolean enter = actionId == EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER);
            if (!enter) return false;
            submitCommand();
            return true;
        });
        // 快捷命令：点一下就填入并执行（横滑，避免挤占控制台高度）。
        mQuickBar = new android.widget.HorizontalScrollView(this);
        mQuickBar.setHorizontalScrollBarEnabled(false);
        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        String[][] quicks = {
                {"pwd", "pwd"}, {"ls -l", "ls -l"}, {"id", "id"},
                {"日志", "logcat -d -t 200"},
                {"前台", "dumpsys window | grep -i mCurrentFocus"},
                {"端口", "ss -tlnp"},
        };
        for (String[] quick : quicks) {
            Button chip = terminalButton(quick[0]);
            final String payload = quick[1];
            chip.setOnClickListener(v -> { if (!mRunning) { mCommand.setText(payload);
                mCommand.setSelection(payload.length()); submitCommand(); } });
            quickRow.addView(chip, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        mQuickBar.addView(quickRow);
        root.addView(mQuickBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        inputRow.addView(mCommand, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mSubmit = terminalButton("执行");
        mSubmit.setOnClickListener(view -> submitCommand());
        inputRow.addView(mSubmit);
        root.addView(inputRow);
        // ↑/↓ 回溯历史命令（运行中不打断输入转发）。
        mCommand.setOnKeyListener((view, keyCode, event) -> {
            if (mRunning || event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return browseHistory(1);    // 更旧
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return browseHistory(-1);  // 更新/回到草稿
            return false;
        });
        loadHistory();
        // Keep EditText's native long press menu available for paste and selection.

        // 用户在控制台里上翻时暂停跟随，滚回底部自动恢复。
        mScrollView.setOnScrollChangeListener((v, scrollX, scrollY, oldX, oldY) ->
                mFollowTail = !mScrollView.canScrollVertically(1));

        mBackend.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (mRunning) return;
                // shell UID cannot enter the app's private default working directory.
                // Other requested paths stay intact so access errors remain visible.
                if (position != 0 && mWorkingDirectory.equals(getFilesDir())) {
                    mWorkingDirectory = new File("/");
                    appendLine(backendLabel(selectedBackend()) + " 默认工作目录：/（shell 身份不能访问应用私有目录）");
                }
                updateBackendHint();
                refreshBackendStatus();
                showIdleStatus();
            }

            @Override public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        mStop = terminalButton("停止当前命令");
        mStop.setEnabled(false);
        mStop.setVisibility(View.GONE);
        mStop.setOnClickListener(view -> {
            String id = mJobId;
            if (id != null) mTerminal.stop(id);
        });
        mRunControls = new LinearLayout(this);
        mRunControls.setVisibility(View.GONE);
        mRunControls.addView(mStop, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button eof = terminalButton("结束输入");
        eof.setOnClickListener(view -> {
            String id = mJobId;
            if (id == null) return;
            try {
                mTerminal.write(id, "", true);
                mCommand.setEnabled(false);
                mSubmit.setEnabled(false);
                mCommand.setHint("标准输入已结束");
            } catch (Exception error) {
                android.widget.Toast.makeText(this, "结束输入失败：" + error.getMessage(), android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        mRunControls.addView(eof, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(mRunControls);


        // 操作行：清空 / 复制全部。
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        mClear = terminalButton("清空");
        mClear.setOnClickListener(v -> { mConsole.setText(""); mFollowTail = true;
            mOutputStatus.setVisibility(View.GONE); if (!mRunning) { showIdleStatus(); appendPrompt(); } });
        mCopy = terminalButton("复制");
        mCopy.setOnClickListener(v -> {
            android.content.ClipboardManager clipboard =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard != null) {
                try {
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("terminal", mConsole.getText()));
                    android.widget.Toast.makeText(this, "已复制输出", android.widget.Toast.LENGTH_SHORT).show();
                } catch (RuntimeException error) {
                    android.widget.Toast.makeText(this, "复制失败：" + error.getMessage(), android.widget.Toast.LENGTH_SHORT).show();
                }
            }
        });
        Button history = terminalButton("历史");
        mHistoryButton = history;
        history.setOnClickListener(view -> { if (!mRunning) showHistoryDialog(); });
        actions.addView(history, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        actions.addView(mClear, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        actions.addView(mCopy, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button latest = terminalButton("到底部");
        latest.setOnClickListener(view -> {
            mFollowTail = true;
            scrollToTail();
        });
        actions.addView(latest, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(actions, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        applyWindowSystemUi();
        appendLine("AI.js Pro 终端");
        appendLine("输入命令后点执行。历史可再次填入，输出支持长按复制。");
        updateBackendHint();
        showIdleStatus();
        appendPrompt();
        mCommand.requestFocus();
        String initialCommand = getIntent().getStringExtra(EXTRA_INITIAL_COMMAND);
        if (!TextUtils.isEmpty(initialCommand)) {
            mCommand.setText(initialCommand);
            mCommand.setSelection(initialCommand.length());
        }
    }

    private void submitCommand() {
        String command = mCommand.getText().toString();
        if (!mRunning) command = command.trim();
        if (!mRunning && TextUtils.isEmpty(command)) return;
        if (mRunning && mJobId == null) {
            android.widget.Toast.makeText(this, "命令启动中，输入已保留", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        // 运行中的输入是给正在跑的程序当 stdin 的，不进命令历史（`.4` 复核 I2）。
        if (!mRunning) rememberCommand(command);
        mCommand.setText("");
        mHistoryCursor = -1;
        appendLine(command);
        if (mRunning) {
            try {
                String id = mJobId;
                if (id == null) appendLine("命令启动中，请稍后输入");
                else mTerminal.write(id, command + "\n", false);
            } catch (Exception error) { appendLine("输入失败：" + error.getMessage()); }
            return;
        }
        if ("clear".equals(command)) {
            mConsole.setText("");
            appendPrompt();
            return;
        }
        if ("exit".equals(command)) {
            finish();
            return;
        }
        if (command.equals("cd") || command.startsWith("cd ")) {
            changeDirectory(command.length() == 2 ? "" : command.substring(3).trim());
            appendPrompt();
            return;
        }
        mRunning = true;
        mHistoryButton.setEnabled(false);
        mQuickBar.setVisibility(View.GONE);
        mBackend.setVisibility(View.GONE);
        setSubmitLabel("发送");
        mStop.setVisibility(View.VISIBLE);
        mRunControls.setVisibility(View.VISIBLE);
        mBackend.setEnabled(false);
        mCommand.setHint("向运行中的命令输入…");
        File directory = mWorkingDirectory;
        String backend = selectedBackend();
        mSubmittedBackend = backend;
        mExecutionBackend = null;
        final String submitted = command;
        mExecutor.execute(() -> executeShellCommand(submitted, directory, backend));
    }

    private void changeDirectory(String value) {
        String path = stripQuotes(value);
        File destination = path.isEmpty() ? (!BACKEND_APP.equals(selectedBackend()) ? new File("/") : getFilesDir())
                : new File(path).isAbsolute() ? new File(path) : new File(mWorkingDirectory, path);
        try {
            destination = destination.getCanonicalFile();
            if (destination.isDirectory()) { mWorkingDirectory = destination; showIdleStatus(); }
            else appendLine("cd: 目录不存在: " + path);
        } catch (Exception error) {
            appendLine("cd: " + error.getMessage());
        }
    }

    private void executeShellCommand(String command, File directory, String backend) {
        try {
            JsonObject state = mTerminal.execute(command, directory.getCanonicalPath(),
                    Collections.emptyMap(), 3600, backend);
            mJobId = state.get("jobId").getAsString();
            mRunStartedAt = System.currentTimeMillis();
            postTerminal(() -> { mStop.setEnabled(true); startStatusTicker(); });
            long offset = 0;
            boolean hasOutput = false;
            do {
                state = mTerminal.read(mJobId, offset, 16384, 1000);
                mExecutionBackend = firstJsonString(state, "executionBackend");
                if (state.get("truncated").getAsBoolean()) postTerminal(() -> appendLine("[旧输出已截断；完整编译日志请重定向到文件]"));
                String text = state.get("output").getAsString();
                if (!text.isEmpty()) {
                    hasOutput = true;
                    postTerminal(() -> appendOutput(text));
                }
                offset = state.get("nextOffset").getAsLong();
                if (state.get("processActive").getAsBoolean() && !text.isEmpty()) Thread.sleep(50);
            } while (state.get("processActive").getAsBoolean() || state.get("hasMore").getAsBoolean());
            String status = state.get("status").getAsString();
            final JsonElement exit = state.get("exitCode");
            final int exitCode = exit != null && exit.isJsonPrimitive() ? exit.getAsInt() : -1;
            final long elapsedMs = System.currentTimeMillis() - mRunStartedAt;
            final boolean ok = "SUCCEEDED".equals(status) && exitCode <= 0;
            final String executed = mExecutionBackend;
            postTerminal(() -> {
                stopStatusTicker();
                if (mRunStatus != null) {
                    String outcome = ok ? getString(R.string.host_terminal_ok) : exitCode > 0
                            ? getString(R.string.host_terminal_nonzero) : getString(R.string.host_terminal_failed, status);
                    String runner = executed == null ? getString(R.string.host_terminal_unstarted, backend)
                            : getString(R.string.host_terminal_backend, executed);
                    String elapsed = String.format(java.util.Locale.US, "%.2f", elapsedMs / 1000.0);
                    String cwd = mWorkingDirectory.getAbsolutePath();
                    mRunStatus.setText(exitCode >= 0
                            ? getString(R.string.host_terminal_last_exit, outcome, exitCode, runner, elapsed, cwd)
                            : getString(R.string.host_terminal_last, outcome, runner, elapsed, cwd));
                }
            });
            if (ok && exitCode == 0) {
                String hint = TerminalGrantHint.afterSuccess(command, getPackageName(), hasOutput,
                        android.os.Process.myUid() / 100000, this::hasSecureSettingsPermission);
                if (!hint.isEmpty()) postTerminal(() -> appendLine(hint));
            } else if (!ok) {
                String hint = TerminalGrantHint.afterFailure(command, getPackageName(), BACKEND_APP.equals(backend),
                        this::declaresSecureSettings);
                if (!hint.isEmpty()) postTerminal(() -> appendLine(hint));
            }
            if (!"SUCCEEDED".equals(status)) {
                String message = "\n[" + status + (exitCode >= 0 ? " 退出码 " + exitCode : "")
                        + (state.has("error") && state.get("error").isJsonPrimitive() ? " " + state.get("error").getAsString() : "") + "]";
                postTerminal(() -> appendLine(message));
            }
        } catch (Exception error) {
            postTerminal(() -> appendLine(String.valueOf(error.getMessage())));
        } finally {
            mJobId = null;
            mRunning = false;
        }
        postTerminal(() -> {
            appendPrompt();
            updateBackendHint();
            stopStatusTicker();
            mStop.setEnabled(false);
            mStop.setVisibility(View.GONE);
            mRunControls.setVisibility(View.GONE);
            mHistoryButton.setEnabled(true);
            mQuickBar.setVisibility(View.VISIBLE);
            mBackend.setVisibility(View.VISIBLE);
            mCommand.setEnabled(true);
            mSubmit.setEnabled(true);
            setSubmitLabel("执行");
            mBackend.setEnabled(true);
            refreshBackendStatus();
            mCommand.requestFocus();
        });
    }

    private Boolean hasSecureSettingsPermission() {
        try {
            return checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (SecurityException unavailable) {
            return null;
        }
    }

    private Boolean declaresSecureSettings() {
        try {
            String[] permissions = getPackageManager().getPackageInfo(getPackageName(),
                    android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions;
            return permissions != null && java.util.Arrays.asList(permissions)
                    .contains(android.Manifest.permission.WRITE_SECURE_SETTINGS);
        } catch (android.content.pm.PackageManager.NameNotFoundException | SecurityException unavailable) {
            return null;
        }
    }

    private String selectedBackend() {
        if (mBackend == null) return BACKEND_APP;
        return backendForPosition(mBackend.getSelectedItemPosition());
    }

    private static String backendForPosition(int position) {
        return position == 2 ? BACKEND_ADB : position == 1 ? BACKEND_SHIZUKU : BACKEND_APP;
    }

    private static String backendLabel(String backend) {
        return BACKEND_ADB.equals(backend) ? "内置 ADB" : BACKEND_SHIZUKU.equals(backend) ? "外部 Shizuku" : "应用 UID";
    }

    private void updateBackendHint() {
        if (mCommand == null) return;
        String backend = selectedBackend();
        mCommand.setHint(BACKEND_ADB.equals(backend) ? "输入内置 ADB 命令…"
                : BACKEND_SHIZUKU.equals(backend) ? "输入外部 Shizuku 命令（需启动并授权）…" : "输入应用命令…");
    }

    private void refreshBackendStatus() {
        if (mBackendStatus == null) return;
        mStatusHandler.removeCallbacks(mRefreshAfterIdle);
        final String backend = selectedBackend();
        final int generation = ++mBackendStatusGeneration;
        if (BACKEND_APP.equals(backend)) {
            mBackendStatus.setText(getString(R.string.host_terminal_app_description, android.os.Process.myUid()));
            return;
        }
        mBackendStatus.setText(getString(R.string.host_terminal_detecting, backendLabel(backend), backend));
        try {
            mStatusExecutor.execute(() -> {
                try {
                    JsonObject state = BACKEND_ADB.equals(backend)
                            ? McpAndroidTerminal.adbState(this) : McpAndroidTerminal.shizukuState(this);
                    postTerminal(() -> {
                        if (generation == mBackendStatusGeneration && backend.equals(selectedBackend()))
                            renderBackendStatus(state, backend);
                    });
                } catch (Exception error) {
                    postTerminal(() -> {
                        if (generation == mBackendStatusGeneration && backend.equals(selectedBackend()))
                            mBackendStatus.setText(getString(R.string.host_terminal_state_error, backendLabel(backend),
                                    error.getClass().getSimpleName(), backend));
                    });
                }
            });
        } catch (Exception ignored) {
            // Activity is finishing and the status executor has been shut down.
        }
    }

    private void renderBackendStatus(JsonObject state, String backend) {
        if (BACKEND_ADB.equals(backend)) {
            boolean available = jsonBoolean(state, "available", false);
            String uid = firstJsonString(state, "backendUid", "uid");
            // An installed/paired component or an external Shizuku service is not proof
            // of an internal shell connection. Require this provider's verified status.
            available = available && "internal-adb".equals(firstJsonString(state, "provider")) && "2000".equals(uid);
            boolean onDemand = jsonBoolean(state, "backendOnDemand", false);
            boolean starting = jsonBoolean(state, "starting", false);
            boolean stopping = jsonBoolean(state, "stopping", false);
            String error = firstJsonString(state, "stopError", "lastError", "error");
            String status = available ? "已连接 · UID " + uid
                    : starting ? "连接中…" : stopping ? "释放中…"
                    : onDemand ? "待机 · 执行命令时连接" : "未连接 · 请在组件页配对并启动";
            mBackendStatus.setText("内置 ADB（adb） · " + status
                    + (TextUtils.isEmpty(error) ? "" : "\n" + error));
            // An idle service may close while the terminal remains visible. Only read its state.
            if (!mRunning && hasWindowFocus()) {
                JsonElement idle = state.get("idleTimeoutMs");
                if (available && idle != null && idle.isJsonPrimitive() && idle.getAsLong() > 0) {
                    mStatusHandler.postDelayed(mRefreshAfterIdle, idle.getAsLong() + 1_000L);
                } else if (starting || stopping) {
                    mStatusHandler.postDelayed(mRefreshAfterIdle, 2_000L);
                }
            }
            return;
        }
        boolean sdkSupported = jsonBoolean(state, "sdkSupported", true);
        boolean alive = jsonBoolean(state, "binderAlive", jsonBoolean(state, "available", false));
        Boolean granted = jsonBooleanOrNull(state, "permissionGranted", "granted");
        String uid = firstJsonString(state, "backendUid", "uid");
        String error = firstJsonString(state, "lastError", "error");
        StringBuilder text = new StringBuilder("外部 Shizuku（shizuku）：");
        if (!sdkSupported) {
            text.append("系统版本不支持");
        } else if (!alive) {
            text.append("未连接（请先启动外部 Shizuku）");
        } else {
            text.append("已连接 · ");
            if (granted == null) {
                text.append("授权状态未知");
            } else if (granted) {
                text.append("已授权");
                text.append(uid == null ? " · UID 未知" : " · UID " + uid);
            } else {
                text.append("未授权");
            }
        }
        if (error != null && !error.isEmpty()) text.append(" · ").append(error);
        text.append('\n').append("当前后端：外部 Shizuku（shizuku）");
        if (!alive) {
            text.append(" · 不可用，不会改走 adb 或 app");
        } else if (granted == null) {
            text.append(" · 授权状态未知，不会改走 adb 或 app");
        } else if (!granted) {
            text.append(" · 未授权，不会改走 adb 或 app");
        }
        mBackendStatus.setText(text.toString());
    }

    private static boolean jsonBoolean(JsonObject object, String key, boolean fallback) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return fallback;
        try {
            return object.get(key).getAsBoolean();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static Boolean jsonBooleanOrNull(JsonObject object, String... keys) {
        if (object == null) return null;
        for (String key : keys) {
            if (!object.has(key) || object.get(key).isJsonNull()) continue;
            try {
                return object.get(key).getAsBoolean();
            } catch (RuntimeException ignored) {
                // Try the next alias.
            }
        }
        return null;
    }

    private static String firstJsonString(JsonObject object, String... keys) {
        if (object == null) return null;
        for (String key : keys) {
            JsonElement value = object.get(key);
            if (value == null || value.isJsonNull()) continue;
            try {
                String text = value.isJsonPrimitive() ? value.getAsString() : value.toString();
                if (!TextUtils.isEmpty(text) && !"null".equals(text)) return text;
            } catch (RuntimeException ignored) {
                // Try the next alias.
            }
        }
        return null;
    }

    private void postTerminal(Runnable action) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) action.run(); });
    }

    /** 终端里的统一样式按钮（跟随主题）。 */
    private Button terminalButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(13f);
        int touchHeight = Math.round(44 * getResources().getDisplayMetrics().density);
        button.setMinHeight(touchHeight);
        button.setMinimumHeight(touchHeight);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setContentDescription(label);
        button.setTextColor(mPalette.textPrimary);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(mPalette.surfaceSecondary));
        mThemeButtons.add(button);
        return button;
    }

    private void setSubmitLabel(String label) {
        mSubmit.setText(label);
        mSubmit.setContentDescription(label);
    }

    /** 长按输入框时的历史选择（软键盘也能用）。 */
    private void showHistoryDialog() {
        if (mHistory.isEmpty()) { appendLine("[暂无命令历史]"); return; }
        final String[] items = mHistory.toArray(new String[0]);
        new android.app.AlertDialog.Builder(this)
                .setTitle("命令历史（最近 " + items.length + " 条）")
                .setItems(items, (dialog, which) -> {
                    mCommand.setText(items[which]);
                    mCommand.setSelection(items[which].length());
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** ↑/↓ 浏览历史；返回 true 表示已消费按键。 */
    /**
     * ↑/↓ 浏览历史。`mHistory` 是「新→旧」（0=最近一条），因此 **↑ = +1（更旧）**、**↓ = -1（更新）**；
     * `-1` 表示草稿槽（进入浏览前的输入内容）。`.4` 复核 I1：旧实现方向反了，↓ 还会直接清空输入。
     */
    private boolean browseHistory(int delta) {
        if (mHistory.isEmpty()) return false;
        if (mHistoryCursor < 0) {
            mDraft = mCommand.getText().toString();
            mHistoryCursor = -1;
        }
        int next = mHistoryCursor + delta;
        if (next < -1) next = -1;
        if (next > mHistory.size() - 1) next = mHistory.size() - 1;
        mHistoryCursor = next;
        String value = mHistoryCursor < 0 ? mDraft : mHistory.get(mHistoryCursor);
        mCommand.setText(value);
        mCommand.setSelection(value.length());
        return true;
    }

    private void rememberCommand(String command) {
        if (command.isEmpty()) return;
        mHistory.remove(command);
        mHistory.add(0, command);
        while (mHistory.size() > HISTORY_LIMIT) mHistory.remove(mHistory.size() - 1);
        mHistoryCursor = -1;
        getSharedPreferences(HISTORY_PREFS, MODE_PRIVATE).edit()
                .putString("entries", TextUtils.join("\n", mHistory)).apply();
    }

    private void loadHistory() {
        String stored = getSharedPreferences(HISTORY_PREFS, MODE_PRIVATE).getString("entries", "");
        if (TextUtils.isEmpty(stored)) return;
        for (String line : stored.split("\n")) {
            if (!line.trim().isEmpty() && !mHistory.contains(line)) mHistory.add(line);
        }
        while (mHistory.size() > HISTORY_LIMIT) mHistory.remove(mHistory.size() - 1);
    }

    /** 运行中每 200ms 刷新一次计时。 */
    private void startStatusTicker() {
        stopStatusTicker();
        mStatusTick = new Runnable() {
            @Override public void run() {
                if (!mRunning || mRunStatus == null) return;
                long ms = System.currentTimeMillis() - mRunStartedAt;
                String runner = mExecutionBackend == null ? getString(R.string.host_terminal_requested, mSubmittedBackend)
                        : getString(R.string.host_terminal_backend, mExecutionBackend);
                mRunStatus.setText(getString(R.string.host_terminal_job,
                        mJobId == null ? getString(R.string.host_terminal_starting) : mJobId, runner,
                        String.format(java.util.Locale.US, "%.1f", ms / 1000.0), mWorkingDirectory.getAbsolutePath()));
                mStatusHandler.postDelayed(this, 200L);
            }
        };
        mStatusHandler.post(mStatusTick);
    }

    private void stopStatusTicker() {
        if (mStatusTick != null) { mStatusHandler.removeCallbacks(mStatusTick); mStatusTick = null; }
    }

    private void showIdleStatus() {
        if (mRunStatus != null) {
            mRunStatus.setText(getString(R.string.host_terminal_idle, selectedBackend(), mWorkingDirectory.getAbsolutePath()));
        }
    }

    private void appendOutput(String text) {
        mConsole.append(text);
        // 只保留尾部一段：超出上限时截断，并一次性提示（避免刷屏）。
        if (mConsole.length() > CONSOLE_MAX_CHARS) {
            // 一次多丢（降到上限一半）避免每块输出都做 O(200k) 重排（`.4` 复核 I4）。
            int keep = CONSOLE_MAX_CHARS / 2;
            mConsole.setText(mConsole.getText().subSequence(mConsole.length() - keep, mConsole.length()));
            mOutputStatus.setVisibility(View.VISIBLE);
        }
    }

    /** Unlike fullScroll(), this leaves the command field and current text selection focused. */
    private void scrollToTail() {
        int visibleHeight = mScrollView.getHeight() - mScrollView.getPaddingTop() - mScrollView.getPaddingBottom();
        mScrollView.scrollTo(0, Math.max(0, mConsole.getBottom() - visibleHeight));
    }

    private void appendPrompt() {
        appendLine(mWorkingDirectory.getAbsolutePath() + " [" + selectedBackend() + "] $");
    }

    private void appendLine(String text) {
        appendOutput((mConsole.length() > 0 ? "\n" : "") + text + "\n");
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '\'' && last == '\'') || (first == '"' && last == '"')) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    private void applyThemePalette(AppThemePalette palette) {
        mPalette = palette;
        if (mRootLayout == null) return;
        mRootLayout.setBackgroundColor(palette.terminalBackground);
        mConsole.setTextColor(palette.terminalForeground);
        if (mTitle != null) mTitle.setTextColor(palette.terminalForeground);
        mCommand.setTextColor(palette.terminalForeground);
        mCommand.setHintTextColor(palette.textSecondary);
        styleCommandField();
        mBackend.setBackgroundTintList(android.content.res.ColorStateList.valueOf(palette.surfaceSecondary));
        if (mBackend.getAdapter() instanceof android.widget.BaseAdapter)
            ((android.widget.BaseAdapter) mBackend.getAdapter()).notifyDataSetChanged();
        mBackendStatus.setTextColor(palette.textSecondary);
        if (mRunStatus != null) mRunStatus.setTextColor(palette.textSecondary);
        mOutputStatus.setTextColor(palette.textSecondary);
        for (Button button : mThemeButtons) {
            int foreground = button == mStop ? palette.danger : palette.textPrimary;
            int background = button == mSubmit
                    ? ColorUtils.compositeColors(palette.accentMuted, palette.surfaceSecondary)
                    : palette.surfaceSecondary;
            button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                    new int[]{palette.textDisabled, foreground}));
            button.setBackgroundTintList(ColorStateList.valueOf(background));
        }
        getWindow().setStatusBarColor(palette.statusBar);
        getWindow().setNavigationBarColor(palette.navigationBar);
        applyWindowSystemUi();
    }

    private void styleCommandField() {
        GradientDrawable background = new GradientDrawable();
        float density = getResources().getDisplayMetrics().density;
        background.setColor(mPalette.surfaceSecondary);
        background.setCornerRadius(10 * density);
        background.setStroke(Math.max(1, Math.round(density)), mPalette.divider);
        mCommand.setBackground(background);
    }

    @Override protected void onResume() {
        super.onResume();
        AppThemeRepository repository = AppThemeRepository.get(this);
        repository.addListener(mThemeListener);
        applyThemePalette(repository.getPalette());
        refreshBackendStatus();
    }

    @Override protected void onPause() {
        mBackendStatusGeneration++;
        mStatusHandler.removeCallbacks(mRefreshAfterIdle);
        AppThemeRepository.get(this).removeListener(mThemeListener);
        super.onPause();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        AppThemeRepository repository = AppThemeRepository.get(this);
        repository.refreshSystemAppearance();
        applyThemePalette(repository.getPalette());
    }

    private void applyWindowSystemUi() {
        // 从「不隐藏系统栏」的干净状态起步（残留的 FULLSCREEN/IMMERSIVE 会让状态栏永不显示）
        int flags = com.jdkshen.aijspro.theme.AppThemePalette.withoutHiddenSystemBars(
                getWindow().getDecorView().getSystemUiVisibility());
        flags = mPalette.isDark
                ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                : flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        flags = mPalette.isDark
                ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                : flags | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    @Override
    protected void onDestroy() {
        stopStatusTicker();
        mStatusHandler.removeCallbacks(mRefreshAfterIdle);
        if (mTerminal != null) mTerminal.close();
        mExecutor.shutdownNow();
        mStatusExecutor.shutdownNow();
        super.onDestroy();
    }
}
