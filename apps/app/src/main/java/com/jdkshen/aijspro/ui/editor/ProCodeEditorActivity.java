package com.jdkshen.aijspro.ui.editor;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.annotation.Keep;
import androidx.core.view.GravityCompat;
import androidx.core.view.OneShotPreDrawListener;
import androidx.core.view.ViewCompat;
import androidx.core.content.ContextCompat;
import androidx.drawerlayout.widget.DrawerLayout;

import com.afollestad.materialdialogs.MaterialDialog;
import com.stardust.autojs.core.console.ConsoleImpl;
import com.stardust.autojs.core.console.ConsoleView;
import com.stardust.autojs.core.ui.inflater.DynamicLayoutInflater;
import com.stardust.autojs.core.ui.inflater.ResourceParser;
import com.stardust.autojs.engine.ScriptEngine;
import com.stardust.autojs.execution.ScriptExecution;
import com.stardust.autojs.rhino.debug.DebugCallback;
import com.stardust.autojs.rhino.debug.Debugger;
import com.stardust.autojs.rhino.debug.Dim;
import com.stardust.util.ClipboardUtil;

import org.apache.commons.io.FileUtils;
import org.json.JSONArray;
import org.json.JSONObject;
import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.mcp.ManualViewHost;
import com.jdkshen.aijspro.vd.VirtualDisplayControl;
import com.jdkshen.runtime.contract.RunRequest;
import com.jdkshen.aijspro.autojs.AutoJs;
import com.jdkshen.aijspro.model.indices.ClassSearchingItem;
import com.jdkshen.aijspro.model.indices.Module;
import com.jdkshen.aijspro.model.indices.Property;
import com.jdkshen.aijspro.model.sample.SampleFileWriter;
import com.jdkshen.aijspro.model.script.ScriptFile;
import com.jdkshen.aijspro.model.script.Scripts;
import com.jdkshen.aijspro.model.script.WorkspaceScriptSource;
import com.jdkshen.aijspro.model.script.ProjectSharing;
import com.jdkshen.aijspro.external.HostScripts;
import com.jdkshen.aijspro.external.fileprovider.AppFileProvider;
import com.jdkshen.aijspro.log.LogClipboard;
import com.jdkshen.aijspro.log.UnifiedConsoleLogBridge;
import com.jdkshen.aijspro.log.UnifiedLogNavigation;
import com.jdkshen.aijspro.ui.common.NotAskAgainDialog;
import com.jdkshen.aijspro.ui.edit.ClassSearchDialogBuilder;
import com.jdkshen.aijspro.ui.edit.editor.CodeEditor;
import com.jdkshen.aijspro.ui.edit.keyboard.FunctionsKeyboardView;
import com.jdkshen.aijspro.ui.edit.theme.Theme;
import com.jdkshen.aijspro.ui.floating.FloatyWindowManger;
import com.jdkshen.aijspro.ui.log.LogActivity;
import com.jdkshen.aijspro.ui.terminal.EmbeddedTerminalActivity;
import com.jdkshen.aijspro.ui.project.BuildActivity;
import com.jdkshen.aijspro.ui.project.ProjectConfigActivity;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.theme.ConsoleThemeHelper;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.text.Collator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native multi-file script workspace opened from the Flutter application and floating tools.
 */
public final class ProCodeEditorActivity extends ComponentActivity implements ActionMode.Callback {

    private static final String EXTRA_PATH = "path";
    private static final String EXTRA_SAMPLE_ASSET_PATH = "sample_asset_path";
    private static final String EDITOR_PREFS = "pro_code_editor";
    private static final String PREF_OPEN_TABS = "open_tabs";
    private static final String PREF_ACTIVE_TAB = "active_tab";
    private static final String PREF_TEXT_SIZE = "text_size_sp";
    private static final int MAX_RESTORED_TABS = 12;
    private static final long STOP_RETRY_MS = 2500L;
    private static final int TAB_HEIGHT_DP = 40;
    private static final int ACTION_COPY = 0x5345;
    private static final int ACTION_CUT = 0x5346;
    private static final int ACTION_PASTE = 0x5347;
    private static final int ACTION_SELECT_ALL = 0x5348;
    private final List<EditorTab> mTabs = new ArrayList<>();
    private final Set<File> mReadingFiles = ConcurrentHashMap.newKeySet();
    private File mRequestedOpenFile;
    private final Set<String> mExpandedDirectories = new HashSet<>();

    private DrawerLayout mDrawerLayout;
    private LinearLayout mMainLayout;
    private View mToolRow;
    private HorizontalScrollView mTabRow;
    private LinearLayout mWorkspaceDrawer;
    private int mWorkspaceDrawerWidth;
    private LinearLayout mTabBar;
    private LinearLayout mTreeContainer;
    private ScrollView mTreeScroll;
    private TextView mTreeRootLabel;
    private FrameLayout mEditorContainer;
    private View mEditorShield;
    private LinearLayout mShortcutBar;
    private FrameLayout mFunctionsPanel;
    private FunctionsKeyboardView mFunctionsKeyboard;
    private LinearLayout mLogPanel;
    private LinearLayout mDebugBar;
    private View mLogTool;
    private LinearLayout mRunTool;
    private View mHostedRunTool;
    private View mUndoTool;
    private View mRedoTool;
    private View mSaveTool;
    private ConsoleImpl mConsole;
    private ConsoleView mConsoleView;
    /** 统一日志源（主进程 + :script + :native）的渲染控件；仅 flutterPoc 构建启用。 */
    private TextView mUnifiedLogText;
    private ScrollView mUnifiedLogScroll;
    private SpannableStringBuilder mUnifiedLogBuffer;
    private UnifiedConsoleLogBridge.Listener mUnifiedLogListener;
    private boolean mUnifiedLogActive;
    private boolean mUnifiedLogSnapshotPending = true;
    private static final int UNIFIED_LOG_MAX_LINES = 2000;
    /** 防止单条超长日志/密集长行把整个日志面板撑爆：只保留末尾 256KiB。 */
    private static final int UNIFIED_LOG_MAX_CHARS = 256 * 1024;
    private static final long UNIFIED_LOG_FLUSH_DELAY_MS = 100L;
    private final Handler mUnifiedLogHandler = new Handler(Looper.getMainLooper());
    private final List<UnifiedConsoleLogBridge.Line> mPendingUnifiedLogLines = new ArrayList<>();
    private boolean mUnifiedLogFlushScheduled;
    /** 上次收起面板时是否跟随底部；打开面板时沿用，避免用户查看历史后被强行拉到底。 */
    private boolean mUnifiedLogFollowOnOpen = true;
    private boolean mUnifiedLogFollowEnabled = true;
    /** 当前 mUnifiedLogBuffer 的显示行数（含行内换行；用于裁剪时避免逐行扫描）。 */
    private int mUnifiedLogLineCount;
    private final Runnable mUnifiedLogFlush = this::flushUnifiedLog;
    private LinearLayout mLogHeader;
    private TextView mLogLevelView;
    private ImageView mLogRunAction;
    private ImageView mLogExpandAction;
    private boolean mEditorForeground;
    private boolean mRunSnapshotPending;
    private boolean mDisplayLaunchPending;
    private long mStopRequestDeadline;
    private final Runnable mRefreshLogHostState = this::refreshLogHostState;
    private EditorTab mActiveTab;
    private File mWorkspaceRoot;
    private File mProjectRoot;
    private String mSampleAssetDirectory;
    private Uri mExternalUri;
    private File mExternalFile;
    private boolean mExternalDraftDirty;
    private boolean mLogExpanded;
    private boolean mDebugInterrupted;
    private int mLogLevel = Log.VERBOSE;
    private boolean mFileTreeDirty = true;
    private AppThemePalette mPalette;
    private StudioDialog mStudio;
    private NativeLayoutDialog mNativeLayout;
    public static final String EXTRA_DESIGN_LAYOUT="designAndroidLayout";
    private final androidx.activity.result.ActivityResultLauncher<String[]> studioPicker =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.OpenDocument(), uri -> {
                if (mStudio != null && uri != null) mStudio.importStitch(uri);
            });

    void chooseStudioFile() {
        studioPicker.launch(new String[]{"*/*"});
    }
    private final AppThemeRepository.ThemeListener mThemeListener = this::applyThemePalette;

    private Debugger mDebugger;
    private EditorTab mDebugTab;
    private File mPausedFile;
    private int mPausedLine = -1;
    private ScriptExecution mExecution;
    private AtomicBoolean mLocalStopRequested;
    private String mHostExecutionToken;
    private boolean mExecutionFinishedReceiverRegistered;
    private ActionMode mEditorActionMode;
    private AceCodeEditor mEditorActionModeOwner;

    private final BroadcastReceiver mExecutionFinishedReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!Scripts.ACTION_ON_EXECUTION_FINISHED.equals(intent.getAction())) return;
            if (mExecution == null || mExecution.getId() !=
                    intent.getIntExtra(Scripts.EXTRA_EXECUTION_ID, ScriptExecution.NO_ID)) return;
            int line = intent.getIntExtra(Scripts.EXTRA_EXCEPTION_LINE_NUMBER, -1);
            int column = intent.getIntExtra(Scripts.EXTRA_EXCEPTION_COLUMN_NUMBER, 0);
            String message = intent.getStringExtra(Scripts.EXTRA_EXCEPTION_MESSAGE);
            if (line > 0 && activeEditor() != null) activeEditor().jumpTo(line - 1, Math.max(0, column));
            if (message != null) {
                showLogPanel();
                Toast.makeText(ProCodeEditorActivity.this, message, Toast.LENGTH_LONG).show();
            }
            finishDebugSession(false);
        }
    };

    public static Intent intent(Context context, File file) {
        return new Intent(context, ProCodeEditorActivity.class)
                .putExtra(EXTRA_PATH, file.getAbsolutePath());
    }

    public static Intent sampleIntent(Context context, File file, String sampleAssetPath) {
        return intent(context, file).putExtra(EXTRA_SAMPLE_ASSET_PATH, sampleAssetPath);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mPalette = resolvePalette();
        // 顺带清掉可能残留的系统栏隐藏标记（见 AppThemePalette.withoutHiddenSystemBars）
        applyWindowSystemUi(mPalette);
        String path = getIntent().getStringExtra(EXTRA_PATH);
        Uri data = getIntent().getData();
        if (data != null && "content".equals(data.getScheme())) {
            mExternalUri = data;
            String restoredPath = savedInstanceState == null ? null : savedInstanceState.getString("external_editor_path");
            if (restoredPath != null && new File(restoredPath).isFile()) {
                mExternalFile = new File(restoredPath);
                mExternalDraftDirty = savedInstanceState.getBoolean("external_editor_dirty", false);
                initializeEditor(mExternalFile);
            } else {
                TextView loading = text("正在打开外部文件…", 16f, mPalette.textPrimary);
                loading.setGravity(Gravity.CENTER);
                loading.setBackgroundColor(mPalette.editorBackground);
                setContentView(loading);
                new Thread(() -> {
                    try {
                        File file = ExternalEditorDocument.read(getApplicationContext(), data);
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            mExternalFile = file;
                            initializeEditor(file);
                            toast("外部文件：保存将写回原文件；无写入权限时可在菜单中另存为");
                        });
                    } catch (Exception error) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            toast("打开失败：" + error.getMessage());
                            finish();
                        });
                    }
                }, "external-editor-read").start();
            }
            return;
        }
        String sampleAssetPath = getIntent().getStringExtra(EXTRA_SAMPLE_ASSET_PATH);
        if (!TextUtils.isEmpty(sampleAssetPath)) {
            int slash = sampleAssetPath.lastIndexOf('/');
            mSampleAssetDirectory = slash > 0 ? sampleAssetPath.substring(0, slash) : "sample";
        }
        File initial = canonical(path == null ? null : new File(path));
        if (initial == null || !initial.isFile()) {
            Toast.makeText(this, "脚本文件不存在", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        initializeEditor(initial);
    }

    private void initializeEditor(File initial) {
        resolveWorkspace(initial);
        buildWorkspaceUi();
        ContextCompat.registerReceiver(this, mExecutionFinishedReceiver,
                new IntentFilter(Scripts.ACTION_ON_EXECUTION_FINISHED),
                ContextCompat.RECEIVER_NOT_EXPORTED);
        mExecutionFinishedReceiverRegistered = true;
        restoreSessionAndOpen(initial);
    }

    /**
     * launchMode=singleTop（task-45）：连续点「编辑器」时系统复用本实例、把新 Intent 送到这里。
     *
     * <p>复用前要做的两件事：
     * <ol>
     *   <li>用 {@link #setIntent(Intent)} 换掉当前 intent，后续「另存为/刷新路径」仍读这次的文件；</li>
     *   <li>把新文件真的打开（已有 tab 就选中它，没有就新开 tab），否则会出现「已有编辑器实例，
     *       再点别的文件却停在旧文件」的假单例 bug。</li>
     * </ol>
     * 没有有效路径的重复点击（同一入口连点）只保持当前编辑状态，不新增实例也不弹错误。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null) {
            return;
        }
        if (mNativeLayout!=null && mNativeLayout.isShowing()) {
            Toast.makeText(this,"请先保存或关闭当前布局，再打开其他文件",Toast.LENGTH_SHORT).show();
            return;
        }
        setIntent(intent);
        Uri data = intent.getData();
        if (data != null && "content".equals(data.getScheme())) {
            reopenExternalDocument(data);
            return;
        }
        String path = intent.getStringExtra(EXTRA_PATH);
        File file = canonical(path == null ? null : new File(path));
        if (file == null || !file.isFile()) {
            return;
        }
        String sampleAssetPath = intent.getStringExtra(EXTRA_SAMPLE_ASSET_PATH);
        if (!TextUtils.isEmpty(sampleAssetPath)) {
            int slash = sampleAssetPath.lastIndexOf('/');
            mSampleAssetDirectory = slash > 0 ? sampleAssetPath.substring(0, slash) : "sample";
        } else {
            mSampleAssetDirectory = null;
        }
        // 新文件在另一个工作区：先切文件树/抽屉根，避免右栏还是旧目录（tab 本身由 openFile 打开）。
        if (mWorkspaceRoot == null || !isWithin(file, mWorkspaceRoot)) {
            File workspace = canonical(new File(Pref.getScriptDirPath()));
            mWorkspaceRoot = workspace != null && isWithin(file, workspace)
                    ? workspace : file.getParentFile();
            if (mWorkspaceRoot != null) {
                mProjectRoot = findProjectRoot(file.getParentFile());
                switchWorkspace(mWorkspaceRoot);
            }
        }
        openFile(file);
    }

    /** singleTop 复用实例时再收到外部 content：读一次并切到该文件（保存仍按外部文件写回）。 */
    private void reopenExternalDocument(Uri data) {
        if (mExternalUri != null && mExternalUri.equals(data)
                && mExternalFile != null && mExternalFile.isFile()) {
            openFile(mExternalFile);
            return;
        }
        mExternalUri = data;
        mExternalDraftDirty = false;
        new Thread(() -> {
            try {
                File file = ExternalEditorDocument.read(getApplicationContext(), data);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    mExternalFile = file;
                    openFile(file);
                    toast("外部文件：保存将写回原文件；无写入权限时可在菜单中另存为");
                });
            } catch (Exception error) {
                runOnUiThread(() -> toast("打开失败：" + error.getMessage()));
            }
        }, "external-editor-reopen").start();
    }


    private void resolveWorkspace(File initial) {
        File scriptRoot = canonical(new File(Pref.getScriptDirPath()));
        mWorkspaceRoot = scriptRoot != null && isWithin(initial, scriptRoot)
                ? scriptRoot : initial.getParentFile();
        mProjectRoot = findProjectRoot(initial.getParentFile());
        if (mWorkspaceRoot == null) mWorkspaceRoot = initial.getParentFile();
        if (mWorkspaceRoot != null) mExpandedDirectories.add(mWorkspaceRoot.getAbsolutePath());
    }

    private File findProjectRoot(File start) {
        File scriptRoot = canonical(new File(Pref.getScriptDirPath()));
        File current = canonical(start);
        while (current != null) {
            if (new File(current, "project.json").isFile()) return current;
            if (scriptRoot != null && current.equals(scriptRoot)) break;
            current = current.getParentFile();
        }
        return null;
    }

    private void buildWorkspaceUi() {
        mDrawerLayout = new DrawerLayout(this);
        mDrawerLayout.setBackgroundColor(mPalette.editorBackground);
        mDrawerLayout.setDrawerElevation(dp(12));
        mDrawerLayout.setScrimColor(mPalette.scrim);

        mMainLayout = new LinearLayout(this);
        mMainLayout.setOrientation(LinearLayout.VERTICAL);
        mMainLayout.setBackgroundColor(mPalette.editorBackground);
        mDrawerLayout.addView(mMainLayout, new DrawerLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mToolRow = buildToolRow();
        mMainLayout.addView(mToolRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        mTabRow = buildTabRow();
        mMainLayout.addView(mTabRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(TAB_HEIGHT_DP)));

        mDebugBar = buildDebugBar();
        mDebugBar.setVisibility(View.GONE);
        mMainLayout.addView(mDebugBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));

        mEditorContainer = new FrameLayout(this);
        mMainLayout.addView(mEditorContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // The editor preview acts as an outside tap target while the console is open.
        mEditorShield = new View(this);
        mEditorShield.setFocusable(true);
        mEditorShield.setContentDescription("收起日志面板");
        mEditorShield.setOnClickListener(view -> hideLogPanel());

        mLogPanel = buildLogPanel();
        mLogPanel.setVisibility(View.GONE);
        mMainLayout.addView(mLogPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mShortcutBar = buildShortcutBar();
        mMainLayout.addView(mShortcutBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72)));
        mFunctionsPanel = new FrameLayout(this);
        mFunctionsPanel.setVisibility(View.GONE);
        mMainLayout.addView(mFunctionsPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(220)));

        addWorkspaceDrawer();
        setContentView(mDrawerLayout);
        mMainLayout.addOnLayoutChangeListener((view, left, top, right, bottom,
                                                oldLeft, oldTop, oldRight, oldBottom) -> {
            if (bottom - top != oldBottom - oldTop && mLogPanel.getVisibility() == View.VISIBLE
                    && !mLogExpanded) {
                updateLogPreviewHeight();
            }
        });
        mDrawerLayout.addOnLayoutChangeListener((view, left, top, right, bottom,
                                                  oldLeft, oldTop, oldRight, oldBottom) -> {
            int width = right - left;
            int height = bottom - top;
            if (width > 0 && (width != oldRight - oldLeft || height != oldBottom - oldTop)) {
                updateWorkspaceDrawerSize(width, height);
            }
        });
        applyWindowSystemUi(mPalette);
    }

    private View buildToolRow() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(mPalette.editorToolbar);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(menuTool(R.drawable.ic_pro_editor_file, "文件", v -> openWorkspaceDrawer()));
        View editTool = menuTool(R.drawable.ic_pro_editor_edit, "编辑", this::showEditMenu);
        editTool.setOnLongClickListener(view -> {
            AceCodeEditor editor = activeEditor();
            if (editor == null) return false;
            openEditorSearch(editor);
            return true;
        });
        row.addView(editTool);
        row.addView(menuTool(R.drawable.ic_pro_editor_debug, "调试", v -> showDebugMenu(v)));
        row.addView(menuTool(R.drawable.ic_pro_editor_terminal, "终端", v -> openTerminal()));
        row.addView(menuTool(R.drawable.ic_pro_editor_more, "其他", v -> showOtherMenu(v)));
        View spacer = new View(this);
        row.addView(spacer, new LinearLayout.LayoutParams(0, dp(44), 1f));
        mLogTool = tool(R.drawable.ic_pro_editor_log, "日志", 32, v -> toggleLogPanel());
        updateLogToolState(false);
        row.addView(mLogTool);
        mRunTool = (LinearLayout) tool(R.drawable.ic_pro_editor_play, "运行", 32,
                v -> toggleCurrentExecution());
        row.addView(mRunTool);
        mHostedRunTool = tool(R.drawable.ic_picture_in_picture_alt_black_48dp, "托管", 32,
                v -> runCurrent(RunTarget.HOSTED));
        mHostedRunTool.setContentDescription("托管运行");
        mHostedRunTool.setOnLongClickListener(view -> {
            confirmDisplayRun();
            return true;
        });
        row.addView(mHostedRunTool);
        mUndoTool = tool(R.drawable.ic_pro_editor_undo, "撤销", 32, v -> {
            if (activeEditor() != null) activeEditor().undo();
            updateToolbarState();
        });
        row.addView(mUndoTool);
        mRedoTool = tool(R.drawable.ic_pro_editor_redo, "重做", 32, v -> {
            if (activeEditor() != null) activeEditor().redo();
            updateToolbarState();
        });
        row.addView(mRedoTool);
        mSaveTool = tool(R.drawable.ic_pro_editor_save, "保存", 32, v -> saveActive(true));
        row.addView(mSaveTool);
        scroll.addView(row, new HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return scroll;
    }

    private HorizontalScrollView buildTabRow() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setBackgroundColor(mPalette.editorTabInactive);
        mTabBar = new LinearLayout(this);
        mTabBar.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(mTabBar, new HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return scroll;
    }

    private void addWorkspaceDrawer() {
        mWorkspaceDrawer = new LinearLayout(this);
        mWorkspaceDrawer.setOrientation(LinearLayout.VERTICAL);
        mWorkspaceDrawer.setBackgroundColor(mPalette.surfacePrimary);
        mWorkspaceDrawer.setPadding(dp(8), dp(8), dp(6), dp(8));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("工作区", 21f, mPalette.textPrimary);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setPadding(dp(8), 0, 0, 0);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(title, new LinearLayout.LayoutParams(0, workspaceHeaderHeight(), 1f));
        header.addView(action("⇥", 50, v -> mDrawerLayout.closeDrawer(GravityCompat.START)));
        mWorkspaceDrawer.addView(header);

        mTreeRootLabel = text("▾  " + (mWorkspaceRoot == null ? "脚本" : mWorkspaceRoot.getName()), 16f,
                mPalette.textPrimary);
        tintTreePrefix(mTreeRootLabel, 3);
        mTreeRootLabel.setPadding(dp(12), dp(8), dp(8), dp(8));
        mTreeRootLabel.setSingleLine(true);
        mTreeRootLabel.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        mTreeRootLabel.setContentDescription("工作区根目录 "
                + (mWorkspaceRoot == null ? "脚本" : mWorkspaceRoot.getName()));
        LinearLayout rootRow = new LinearLayout(this);
        rootRow.setGravity(Gravity.CENTER_VERTICAL);
        int rootRowHeight = workspaceRowHeight();
        rootRow.addView(mTreeRootLabel, new LinearLayout.LayoutParams(0, rootRowHeight, 1f));
        TextView rootMore = smallAction("⋮", v -> showWorkspaceItemMenu(mWorkspaceRoot));
        rootMore.setTextColor(mPalette.iconPrimary);
        rootMore.setContentDescription("工作区更多操作");
        rootRow.addView(rootMore, new LinearLayout.LayoutParams(dp(48), rootRowHeight));
        mWorkspaceDrawer.addView(rootRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, rootRowHeight));

        ScrollView treeScroll = new ScrollView(this);
        mTreeScroll = treeScroll;
        treeScroll.setFillViewport(true);
        treeScroll.setVerticalScrollBarEnabled(false);
        mTreeContainer = new LinearLayout(this);
        mTreeContainer.setOrientation(LinearLayout.VERTICAL);
        treeScroll.addView(mTreeContainer, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mWorkspaceDrawer.addView(treeScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        int displayWidth = getResources().getDisplayMetrics().widthPixels;
        int displayHeight = getResources().getDisplayMetrics().heightPixels;
        mWorkspaceDrawerWidth = workspaceDrawerWidth(displayWidth, displayHeight);
        DrawerLayout.LayoutParams params = new DrawerLayout.LayoutParams(
                mWorkspaceDrawerWidth, ViewGroup.LayoutParams.MATCH_PARENT);
        params.gravity = GravityCompat.START;
        mDrawerLayout.addView(mWorkspaceDrawer, params);
        mFileTreeDirty = true;
        mDrawerLayout.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override public void onDrawerSlide(View drawerView, float offset) {
                if (offset > 0 && drawerView == mWorkspaceDrawer && mFileTreeDirty) refreshFileTree();
            }
        });
    }

    private LinearLayout buildDebugBar() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), 0, dp(8), 0);
        row.setBackgroundColor(mPalette.surfaceElevated);
        TextView state = text("调试", 13f, mPalette.accent);
        state.setTag("debug_state");
        row.addView(state, new LinearLayout.LayoutParams(0, dp(42), 1f));
        row.addView(smallAction("步过", v -> debugStep(0)));
        row.addView(smallAction("步入", v -> debugStep(1)));
        row.addView(smallAction("步出", v -> debugStep(2)));
        row.addView(smallAction("继续", v -> debugStep(3)));
        row.addView(smallAction("停止", v -> stopCurrentExecution()));
        return row;
    }

    private LinearLayout buildLogPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(mPalette.surfaceSecondary);
        mUnifiedLogActive = UnifiedConsoleLogBridge.isAvailable();
        mLogHeader = new LinearLayout(this);
        mLogHeader.setGravity(Gravity.CENTER_VERTICAL);
        mLogHeader.setPaddingRelative(dp(12), 0, dp(4), 0);
        mLogHeader.setBackgroundColor(mPalette.editorToolbar);
        mLogLevelView = text("", 13f, mPalette.textPrimary);
        mLogLevelView.setGravity(Gravity.CENTER_VERTICAL);
        mLogLevelView.setSingleLine();
        mLogLevelView.setEllipsize(TextUtils.TruncateAt.END);
        mLogLevelView.setFocusable(true);
        mLogLevelView.setTooltipText("选择日志级别");
        setLogLevelLabel("Verbose");
        styleLogLevelButton();
        mLogLevelView.setOnClickListener(v -> showLogLevelMenu());
        FrameLayout levelSlot = new FrameLayout(this);
        levelSlot.addView(mLogLevelView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.START | Gravity.CENTER_VERTICAL));
        mLogHeader.addView(levelSlot, new LinearLayout.LayoutParams(0, dp(48), 1f));
        mLogRunAction = addLogHeaderAction(R.drawable.ic_pro_editor_play, "运行当前脚本",
                v -> toggleCurrentExecution());
        addLogHeaderAction(R.drawable.ic_content_copy_white_24dp, "复制全部日志",
                v -> LogClipboard.copyAll(this));
        addLogHeaderAction(R.drawable.ic_pro_editor_delete, "清空日志", v -> clearLogPanel());
        addLogHeaderAction(R.drawable.ic_pro_editor_minimize, "收起日志", v -> hideLogPanel());
        mLogExpandAction = addLogHeaderAction(R.drawable.ic_pro_editor_fullscreen, "最大化日志面板",
                v -> toggleLogExpanded());
        addLogHeaderAction(R.drawable.ic_pro_editor_more, "更多日志操作", this::showLogActions);
        mLogHeader.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l == oldR - oldL || r <= l) return;
            // Preserve the level selector on narrow screens and in split view.
            int free = r - l - view.getPaddingLeft() - view.getPaddingRight() - dp(82);
            int width = Math.min(dp(44), Math.max(dp(36), free / (mLogHeader.getChildCount() - 1)));
            for (int i = 1; i < mLogHeader.getChildCount(); i++) {
                View action = mLogHeader.getChildAt(i);
                ViewGroup.LayoutParams params = action.getLayoutParams();
                if (params.width != width) {
                    params.width = width;
                    action.setLayoutParams(params);
                }
            }
        });
        styleLogIconButton(mLogRunAction);
        panel.addView(mLogHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        mConsole = AutoJs.getInstance().getGlobalConsole();
        if (mUnifiedLogActive) {
            // 主进程、脚本进程和原生项目共享同一实时日志源。
            UnifiedConsoleLogBridge.ensureMainTap();
            mUnifiedLogBuffer = new SpannableStringBuilder();
            mUnifiedLogText = new TextView(this);
            mUnifiedLogText.setTextSize(15f);
            mUnifiedLogText.setTextColor(mPalette.textPrimary);
            mUnifiedLogText.setHighlightColor(mPalette.editorSelection);
            mUnifiedLogText.setTextIsSelectable(true);
            mUnifiedLogText.setPadding(dp(10), dp(6), dp(10), dp(6));
            mUnifiedLogScroll = new ScrollView(this);
            mUnifiedLogScroll.setFillViewport(true);
            mUnifiedLogScroll.addView(mUnifiedLogText,
                    new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            panel.addView(mUnifiedLogScroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            attachUnifiedLog();
        } else {
            mConsoleView = new ConsoleView(this);
            ConsoleThemeHelper.apply(mConsoleView, mPalette);
            mConsoleView.setConsole(mConsole);
            mConsoleView.setMinimumLogLevel(mLogLevel);
            View input = mConsoleView.findViewById(R.id.input_container);
            if (input != null) input.setVisibility(View.GONE);
            panel.addView(mConsoleView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        return panel;
    }

    private ImageView addLogHeaderAction(int icon, String description, View.OnClickListener listener) {
        ImageView action = smallIconAction(icon, description, listener);
        action.setFocusable(true);
        setLogActionDescription(action, description);
        styleLogIconButton(action);
        mLogHeader.addView(action, new LinearLayout.LayoutParams(dp(44), dp(48)));
        return action;
    }

    private void setLogActionDescription(ImageView action, String description) {
        action.setContentDescription(description);
        action.setTooltipText(description);
    }

    private void setLogLevelLabel(String level) {
        mLogLevelView.setText(level);
        mLogLevelView.setContentDescription("日志级别 " + level);
    }

    private void styleLogLevelButton() {
        mLogLevelView.setBackground(logHeaderButtonBackground(mPalette.editorTabActive, 0));
        mLogLevelView.setPaddingRelative(dp(8), 0, dp(8), 0);
        Drawable caret = ContextCompat.getDrawable(this, R.drawable.ic_arrow_drop_down_black_36dp);
        if (caret != null) {
            caret = caret.mutate();
            caret.setBounds(0, 0, dp(16), dp(16));
            caret.setTint(mPalette.textSecondary);
        }
        mLogLevelView.setCompoundDrawablesRelative(null, null, caret, null);
        mLogLevelView.setCompoundDrawablePadding(dp(2));
    }

    private void styleLogIconButton(ImageView action) {
        boolean active = action.isSelected();
        action.setBackground(logHeaderButtonBackground(active ? mPalette.accentMuted : Color.TRANSPARENT, 4));
        action.setPadding(dp(11), dp(11), dp(11), dp(11));
        action.setColorFilter(action == mLogRunAction && active
                ? mPalette.danger : active || action == mLogRunAction ? mPalette.accent : mPalette.iconPrimary);
    }

    private Drawable logHeaderButtonBackground(int fill, int sideInsetDp) {
        GradientDrawable content = new GradientDrawable();
        content.setColor(fill);
        content.setCornerRadius(dp(10));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(10));
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(mPalette.rowPressed), content, mask);
        return new InsetDrawable(ripple, dp(sideInsetDp), dp(7), dp(sideInsetDp), dp(7));
    }

    private void showLogActions(View anchor) {
        List<String> items = new ArrayList<>(Arrays.asList(
                "复制显示日志", "打开运行日志", "托管运行", "在虚拟屏运行"));
        if (mUnifiedLogActive) {
            items.add(followsLatestUnifiedLog() ? "暂停跟随日志" : "跟随最新日志");
        }
        showAnchoredMenu(anchor, items.toArray(new String[0]), null, which -> {
            if (which == 0) {
                copyDisplayedLogs();
            } else if (which == 1) {
                if (!UnifiedLogNavigation.open(this)) {
                    startActivity(new Intent(this, LogActivity.class));
                }
            } else if (which == 2) {
                runCurrent(RunTarget.HOSTED);
            } else if (which == 3) {
                confirmDisplayRun();
            } else if (which == 4) {
                toggleLogFollow();
            }
        });
    }

    private void copyDisplayedLogs() {
        if (mUnifiedLogActive) {
            LogClipboard.copyText(this, mUnifiedLogText.getText().toString());
        } else {
            LogClipboard.copyConsole(this, mConsole, mLogLevel, false);
        }
    }

    private boolean followsLatestUnifiedLog() {
        return mUnifiedLogFollowEnabled && isUnifiedLogFollowingBottom();
    }

    private void toggleLogFollow() {
        mUnifiedLogFollowEnabled = !followsLatestUnifiedLog();
        if (mUnifiedLogFollowEnabled) scrollUnifiedLogToBottom();
    }

    /** 清空日志面板：统一流清环 + 清本地缓冲；非统一模式退回旧的 GlobalConsole.clear()。 */
    private void clearLogPanel() {
        if (mUnifiedLogActive) {
            UnifiedConsoleLogBridge.clear();
            // onClear 回调通常已经清过；这里兜底统一源未回调的情况。
            clearUnifiedLogState();
        } else if (mConsole != null) {
            mConsole.clear();
        }
    }

    private void attachUnifiedLog() {
        if (!mUnifiedLogActive || mUnifiedLogListener != null) return;
        mUnifiedLogListener = new UnifiedConsoleLogBridge.Listener() {
            @Override public void onLine(UnifiedConsoleLogBridge.Line line) {
                if (!isUnifiedLogPanelVisible()) {
                    // The shared bounded ring already retains these lines. Do
                    // not format/allocate spans while the editor console is shut.
                    mUnifiedLogSnapshotPending = true;
                } else if (line.level >= mLogLevel) queueUnifiedLogLine(line);
            }
            @Override public void onClear(long generation) {
                clearUnifiedLogState();
            }
        };
        UnifiedConsoleLogBridge.addListener(mUnifiedLogListener);
        mUnifiedLogSnapshotPending = true;
    }

    private void detachUnifiedLog() {
        if (mUnifiedLogListener != null) {
            UnifiedConsoleLogBridge.removeListener(mUnifiedLogListener);
            mUnifiedLogListener = null;
        }
    }

    /** 是否正在显示日志面板；buildLogPanel 内 attach 时 mLogPanel 尚未赋值，按隐藏处理。 */
    private boolean isUnifiedLogPanelVisible() {
        return mLogPanel != null && mLogPanel.getVisibility() == View.VISIBLE;
    }

    /**
     * 先渲染最近 2000 行历史（按当前等级过滤），之后靠 listener 合并追加。
     * 快照只在本地 buffer 里构造一次；面板隐藏时只留缓冲，打开面板时再一次性发布。
     */
    private void renderUnifiedLogSnapshot(boolean follow) {
        if (!mUnifiedLogActive || mUnifiedLogBuffer == null || mUnifiedLogText == null) return;
        if (!isUnifiedLogPanelVisible()) {
            mUnifiedLogSnapshotPending = true;
            return;
        }
        mUnifiedLogSnapshotPending = false;
        cancelUnifiedLogFlush();
        mUnifiedLogBuffer.clear();
        mUnifiedLogLineCount = 0;
        for (UnifiedConsoleLogBridge.Line line : UnifiedConsoleLogBridge.snapshot(UNIFIED_LOG_MAX_LINES)) {
            if (line.level >= mLogLevel) appendUnifiedLogLineToBuffer(line);
        }
        trimUnifiedLogBuffer();
        if (isUnifiedLogPanelVisible()) {
            mUnifiedLogText.setText(mUnifiedLogBuffer);
            if (follow) scrollUnifiedLogToBottom();
        }
    }

    /**
     * 实时行先入队，约 100ms 合并一次 setText/滑动，避免每行都重排整个 TextView。
     * 统一源保证 onLine 在主线程回调，快照与实时合并都在主线程，无需额外同步。
     */
    private void queueUnifiedLogLine(UnifiedConsoleLogBridge.Line line) {
        if (line == null || mUnifiedLogBuffer == null) return;
        mPendingUnifiedLogLines.add(line);
        if (mUnifiedLogFlushScheduled) return;
        mUnifiedLogFlushScheduled = true;
        mUnifiedLogHandler.postDelayed(mUnifiedLogFlush, UNIFIED_LOG_FLUSH_DELAY_MS);
    }

    private void flushUnifiedLog() {
        mUnifiedLogFlushScheduled = false;
        if (!mUnifiedLogActive || mUnifiedLogBuffer == null) {
            mPendingUnifiedLogLines.clear();
            return;
        }
        if (mPendingUnifiedLogLines.isEmpty()) return;
        boolean visible = isUnifiedLogPanelVisible();
        if (!visible) {
            mUnifiedLogSnapshotPending = true;
            mPendingUnifiedLogLines.clear();
            return;
        }
        boolean follow = followsLatestUnifiedLog();
        for (UnifiedConsoleLogBridge.Line line : mPendingUnifiedLogLines) {
            appendUnifiedLogLineToBuffer(line);
        }
        mPendingUnifiedLogLines.clear();
        trimUnifiedLogBuffer();
        if (visible && mUnifiedLogText != null) {
            mUnifiedLogText.setText(mUnifiedLogBuffer);
            if (follow) scrollUnifiedLogToBottom();
        }
    }

    /** 面板刚打开：立即合并待刷新行并发布一次；原先在底部时才贴底。 */
    private void flushUnifiedLogOnShow(boolean follow) {
        if (!mUnifiedLogActive || mUnifiedLogBuffer == null || mUnifiedLogText == null) return;
        mUnifiedLogHandler.removeCallbacks(mUnifiedLogFlush);
        mUnifiedLogFlushScheduled = false;
        if (!mPendingUnifiedLogLines.isEmpty()) {
            for (UnifiedConsoleLogBridge.Line line : mPendingUnifiedLogLines) {
                appendUnifiedLogLineToBuffer(line);
            }
            mPendingUnifiedLogLines.clear();
            trimUnifiedLogBuffer();
        }
        mUnifiedLogText.setText(mUnifiedLogBuffer);
        if (follow) scrollUnifiedLogToBottom();
    }

    private void cancelUnifiedLogFlush() {
        mUnifiedLogHandler.removeCallbacks(mUnifiedLogFlush);
        mUnifiedLogFlushScheduled = false;
        mPendingUnifiedLogLines.clear();
    }

    /** 清空本地显示/待刷新行；面板隐藏时只清缓冲，打开时会发布空内容。 */
    private void clearUnifiedLogState() {
        cancelUnifiedLogFlush();
        if (mUnifiedLogBuffer != null) mUnifiedLogBuffer.clear();
        mUnifiedLogLineCount = 0;
        if (isUnifiedLogPanelVisible() && mUnifiedLogText != null) {
            mUnifiedLogText.setText("");
        }
    }

    /** 追加一行到缓冲（不发布、不滚动）：调用方批量结束后统一 setText。 */
    private void appendUnifiedLogLineToBuffer(UnifiedConsoleLogBridge.Line line) {
        if (mUnifiedLogBuffer == null || line == null) return;
        if (mUnifiedLogBuffer.length() > 0) mUnifiedLogBuffer.append('\n');
        mUnifiedLogLineCount++;
        int start = mUnifiedLogBuffer.length();
        String text = line.formatted();
        mUnifiedLogBuffer.append(text);
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') mUnifiedLogLineCount++;
        }
        mUnifiedLogBuffer.setSpan(new ForegroundColorSpan(logLevelColor(line.level)),
                start, mUnifiedLogBuffer.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        // 快照可能一次塞入很多行：到达高水位就先裁一次，避免临时占用过大；
        // 实时批次在 flush 末尾统一裁剪。
        if (mUnifiedLogBuffer.length() > UNIFIED_LOG_MAX_CHARS * 2) trimUnifiedLogBuffer();
    }

    private boolean isUnifiedLogFollowingBottom() {
        if (mUnifiedLogScroll == null) return true;
        View child = mUnifiedLogScroll.getChildAt(0);
        if (child == null) return true;
        return child.getBottom() - (mUnifiedLogScroll.getHeight()
                + mUnifiedLogScroll.getScrollY()) < dp(48);
    }

    private void scrollUnifiedLogToBottom() {
        if (mUnifiedLogScroll == null || !mUnifiedLogFollowEnabled) return;
        mUnifiedLogScroll.post(() -> {
            if (!mUnifiedLogFollowEnabled || !isUnifiedLogPanelVisible()) return;
            View content = mUnifiedLogScroll.getChildAt(0);
            if (content != null) {
                mUnifiedLogScroll.scrollTo(0, Math.max(0, content.getBottom() - mUnifiedLogScroll.getHeight()));
            }
        });
    }

    /**
     * 裁剪到最近 2000 行 / 256KiB：从头部单次前进扫描找切点（每个字符只访问一次），
     * 不再每追加一行就扫描整个 buffer。
     */
    private void trimUnifiedLogBuffer() {
        if (mUnifiedLogBuffer == null) return;
        int length = mUnifiedLogBuffer.length();
        if (length == 0) {
            mUnifiedLogLineCount = 0;
            return;
        }
        if (mUnifiedLogLineCount <= UNIFIED_LOG_MAX_LINES && length <= UNIFIED_LOG_MAX_CHARS) return;
        int cut = 0;
        int removedLines = 0;
        while (cut < length
                && (mUnifiedLogLineCount - removedLines > UNIFIED_LOG_MAX_LINES
                    || length - cut > UNIFIED_LOG_MAX_CHARS)) {
            int newline = -1;
            for (int i = cut; i < length; i++) {
                if (mUnifiedLogBuffer.charAt(i) == '\n') {
                    newline = i;
                    break;
                }
            }
            if (newline < 0) break;
            cut = newline + 1;
            removedLines++;
        }
        // 只有一条超长行（其内部没有换行）时按字符硬截，至少保住上限内的末尾内容。
        int hardCut = length - UNIFIED_LOG_MAX_CHARS;
        if (hardCut > cut) {
            for (int i = cut; i < hardCut; i++) {
                if (mUnifiedLogBuffer.charAt(i) == '\n') removedLines++;
            }
            cut = hardCut;
        }
        if (cut <= 0) return;
        mUnifiedLogBuffer.delete(0, cut);
        mUnifiedLogLineCount = mUnifiedLogBuffer.length() == 0 ? 0
                : Math.max(1, mUnifiedLogLineCount - removedLines);
    }

    /** 等级色（V/D/I/W/E/A）：与 Flutter 运行日志页/ConsoleView 的默认观感一致。 */
    private int logLevelColor(int level) {
        return com.stardust.autojs.core.console.ConsoleLogStyle.color(level, mPalette.isDark);
    }

    private void showLogLevelMenu() {
        String[] names = {"Verbose", "Debug", "Info", "Warn", "Error", "Assert"};
        int[] levels = {Log.VERBOSE, Log.DEBUG, Log.INFO, Log.WARN, Log.ERROR, Log.ASSERT};
        showAnchoredMenu(mLogLevelView, names, null, which -> {
                    mLogLevel = levels[which];
                    setLogLevelLabel(names[which]);
                    if (mUnifiedLogActive) {
                        renderUnifiedLogSnapshot(followsLatestUnifiedLog());
                    } else {
                        mConsoleView.setMinimumLogLevel(mLogLevel);
                    }
                });
    }

    private LinearLayout buildShortcutBar() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(mPalette.editorToolbar);
        LinearLayout fixed = new LinearLayout(this);
        fixed.setOrientation(LinearLayout.VERTICAL);
        fixed.addView(shortcutRowContent(new String[]{"ƒx", "ESC", "↑", "TAB"}),
                new LinearLayout.LayoutParams(dp(160), 0, 1f));
        fixed.addView(shortcutRowContent(new String[]{"群", "←", "↓", "→"}),
                new LinearLayout.LayoutParams(dp(160), 0, 1f));
        root.addView(fixed, new LinearLayout.LayoutParams(dp(160), ViewGroup.LayoutParams.MATCH_PARENT));

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout symbols = new LinearLayout(this);
        symbols.setOrientation(LinearLayout.VERTICAL);
        // Keep the original two visible rows and 30dp symbol columns. Extra keys
        // stay available by horizontal scrolling without moving the fixed actions.
        symbols.addView(symbolRowContent(new String[]{"(", ")", "/", "=", ",", ";", "\"", "'",
                        "-", "+", "|", ":", "_", "*", "%", "$"}),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f));
        symbols.addView(symbolRowContent(new String[]{"{", "}", "[", "]", "`", "<", ">",
                        "!", "?", "&", "@", "#", "^", "~", ".", "\\"}),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f));
        scroll.addView(symbols, new HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(scroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        return root;
    }

    private View shortcutRowContent(String[] labels) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (String label : labels) row.addView(shortcut(label));
        return row;
    }

    private View symbolRowContent(String[] labels) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (String label : labels) {
            TextView key = shortcut(label);
            key.setMinWidth(dp(30));
            key.setContentDescription("Symbol: " + label);
            row.addView(key, new LinearLayout.LayoutParams(dp(30), ViewGroup.LayoutParams.MATCH_PARENT));
        }
        return row;
    }

    private View tool(String icon, String label, int widthDp, View.OnClickListener listener) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setClickable(true);
        box.setFocusable(true);
        box.setContentDescription(label);
        TextView iconView = text(icon, 15f, mPalette.iconPrimary);
        iconView.setGravity(Gravity.CENTER);
        iconView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        TextView labelView = text(label, 11f, mPalette.textSecondary);
        labelView.setGravity(Gravity.CENTER);
        labelView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(iconView, new LinearLayout.LayoutParams(dp(widthDp), 0, 1.15f));
        box.addView(labelView, new LinearLayout.LayoutParams(dp(widthDp), 0, .85f));
        box.setOnClickListener(listener);
        box.setLayoutParams(new LinearLayout.LayoutParams(dp(widthDp), dp(44)));
        return box;
    }

    private View tool(int iconRes, String label, int widthDp, View.OnClickListener listener) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setClickable(true);
        box.setFocusable(true);
        box.setContentDescription(label);
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setColorFilter(mPalette.iconPrimary);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        icon.setPadding(0, dp(4), 0, 0);
        TextView labelView = text(label, 11f, mPalette.textSecondary);
        labelView.setGravity(Gravity.CENTER);
        labelView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(icon, new LinearLayout.LayoutParams(dp(widthDp), dp(24)));
        box.addView(labelView, new LinearLayout.LayoutParams(dp(widthDp), dp(20)));
        box.setOnClickListener(listener);
        box.setLayoutParams(new LinearLayout.LayoutParams(dp(widthDp), dp(44)));
        return box;
    }

    private View menuTool(int iconRes, String label, View.OnClickListener listener) {
        View view = tool(iconRes, label, 32, listener);
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams)view.getLayoutParams();
        // Keep all eleven actions within ordinary phone widths, including Save.
        int freeWidth = getResources().getDisplayMetrics().widthPixels - 11 * dp(32);
        params.setMarginStart(Math.max(0, Math.min(dp(8), freeWidth / 5)));
        view.setLayoutParams(params);
        return view;
    }

    private TextView shortcut(String label) {
        TextView view = text(label, 16f, mPalette.textPrimary);
        if ("ƒx".equals(label)) view.setTypeface(Typeface.SERIF, Typeface.ITALIC);
        if ("↑".equals(label) || "↓".equals(label) || "←".equals(label) || "→".equals(label)) {
            view.setText("↑".equals(label) ? "⌃" : "↓".equals(label) ? "⌄" : "←".equals(label) ? "‹" : "›");
            view.setTextSize(24f);
            view.setContentDescription(label);
        }
        view.setGravity(Gravity.CENTER);
        view.setMinWidth(dp(40));
        view.setOnClickListener(v -> onShortcut(label));
        if ("TAB".equals(label)) {
            // 对齐 AI.js Pro：长按 TAB 格式化代码（首次弹说明，可"不再提示"）。
            view.setOnLongClickListener(v -> {
                onTabLongPress();
                return true;
            });
        }
        view.setLayoutParams(new LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.MATCH_PARENT));
        return view;
    }

    private TextView smallAction(String label, View.OnClickListener listener) {
        TextView view = text(label, 12f, mPalette.textPrimary);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(8), 0, dp(8), 0);
        view.setOnClickListener(listener);
        return view;
    }

    private ImageView smallIconAction(int iconRes, String description, View.OnClickListener listener) {
        ImageView view = new ImageView(this);
        view.setImageResource(iconRes);
        view.setColorFilter(mPalette.iconPrimary);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setPadding(dp(10), dp(10), dp(10), dp(10));
        view.setContentDescription(description);
        view.setOnClickListener(listener);
        return view;
    }

    private void refreshFileTree() {
        if (mTreeContainer == null || mWorkspaceRoot == null) return;
        mTreeContainer.removeAllViews();
        addDirectoryChildren(mWorkspaceRoot, 0);
        mFileTreeDirty = false;
    }

    private void refreshVisibleFileTree() {
        if (mFileTreeDirty && mWorkspaceDrawer != null && mDrawerLayout.isDrawerVisible(mWorkspaceDrawer)) {
            refreshFileTree();
        }
    }

    private void addDirectoryChildren(File directory, int depth) {
        File[] children = directory.listFiles();
        if (children == null) return;
        // The first drawer frame must not stat both files on every comparison.
        List<File> list = new ArrayList<>(children.length);
        Set<File> directories = new HashSet<>();
        for (File child : children) {
            if (child.isDirectory()) directories.add(child);
            else if (!isEditableFile(child)) continue;
            list.add(child);
        }
        Collator collator = Collator.getInstance(Locale.CHINA);
        collator.setStrength(Collator.PRIMARY);
        Collections.sort(list, (left, right) -> {
            boolean leftDirectory = directories.contains(left);
            if (leftDirectory != directories.contains(right)) return leftDirectory ? -1 : 1;
            int leftGroup = workspaceNameGroup(left.getName());
            int rightGroup = workspaceNameGroup(right.getName());
            if (leftGroup != rightGroup) return Integer.compare(leftGroup, rightGroup);
            return collator.compare(left.getName(), right.getName());
        });
        for (File child : list) {
            boolean folder = directories.contains(child);
            boolean expanded = folder && mExpandedDirectories.contains(child.getAbsolutePath());
            LinearLayout item = new LinearLayout(this);
            item.setGravity(Gravity.CENTER_VERTICAL);
            String prefix = folder ? (expanded ? "▾  " : "›  ") : "<>  ";
            TextView row = text(prefix + child.getName(), 14f, mPalette.textPrimary);
            tintTreePrefix(row, prefix.length());
            row.setGravity(Gravity.CENTER_VERTICAL);
            int maxIndent = Math.max(dp(28), mWorkspaceDrawerWidth - dp(168));
            row.setPadding(Math.min(dp(28 + depth * 18), maxIndent), 0, dp(8), 0);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.setContentDescription((folder ? "文件夹 " : "文件 ")
                    + child.getName());
            row.setTag(child.getAbsolutePath());
            row.setOnClickListener(v -> {
                if (child.isDirectory()) {
                    if (!mExpandedDirectories.add(child.getAbsolutePath()))
                        mExpandedDirectories.remove(child.getAbsolutePath());
                    refreshFileTree();
                } else {
                    openFile(child);
                    mDrawerLayout.closeDrawer(GravityCompat.START);
                }
            });
            int rowHeight = workspaceRowHeight();
            item.addView(row, new LinearLayout.LayoutParams(0, rowHeight, 1f));
            TextView more = smallAction("⋮", v -> showWorkspaceItemMenu(child));
            more.setTextColor(mPalette.iconPrimary);
            more.setTextSize(20f);
            more.setContentDescription(child.getName() + " 更多操作");
            item.addView(more, new LinearLayout.LayoutParams(dp(48), rowHeight));
            mTreeContainer.addView(item, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, rowHeight));
            if (expanded) addDirectoryChildren(child, depth + 1);
        }
    }

    private void showWorkspaceItemMenu(File item) {
        if (item == null) return;
        if (mExternalUri != null && mExternalFile != null && isWithin(item, mExternalFile.getParentFile())) {
            saveActiveAs();
            return;
        }
        if (item.isFile()) {
            String[] actions = {"打开", "重命名", "发送", "删除", "用其他应用打开", "终端"};
            darkDialog().setTitle(item.getName()).setItems(actions, (dialog, which) -> {
                if (which == 0) { openFile(item); mDrawerLayout.closeDrawer(GravityCompat.START); }
                else if (which == 1) renameWorkspaceItem(item);
                else if (which == 2) shareWorkspaceItem(item);
                else if (which == 3) confirmDeleteWorkspaceItem(item);
                else if (which == 4) Scripts.INSTANCE.openByOtherApps(item);
                else openTerminalAt(item.getParentFile(), null);
            }).show();
            return;
        }
        boolean workspaceRoot = canonical(item).equals(canonical(mWorkspaceRoot));
        List<String> actions = new ArrayList<>();
        if (!workspaceRoot) actions.add("重命名");
        actions.add("发送");
        if (!workspaceRoot) actions.add("删除");
        actions.add("新建");
        actions.add("项目");
        actions.add("打开工作区");
        actions.add("终端");
        actions.add("npm");
        darkDialog().setTitle(item.getName()).setItems(actions.toArray(new String[0]),
                (dialog, which) -> {
                    String action = actions.get(which);
                    if ("重命名".equals(action)) renameWorkspaceItem(item);
                    else if ("发送".equals(action)) shareWorkspaceItem(item);
                    else if ("删除".equals(action)) confirmDeleteWorkspaceItem(item);
                    else if ("新建".equals(action)) showCreateWorkspaceMenu(item);
                    else if ("项目".equals(action)) openProjectConfig(item);
                    else if ("打开工作区".equals(action)) switchWorkspace(item);
                    else if ("终端".equals(action)) openTerminalAt(item, null);
                    else openTerminalAt(item, "npm --help");
                }).show();
    }

    private void showCreateWorkspaceMenu(File directory) {
        darkDialog().setTitle("新建").setItems(new String[]{"文件", "文件夹"},
                (dialog, which) -> showNameInput(which == 0 ? "新建文件" : "新建文件夹", "",
                        name -> createWorkspaceItem(directory, name, which == 1))).show();
    }

    private void createWorkspaceItem(File directory, String rawName, boolean folder) {
        String name = validEntryName(rawName);
        if (name == null) return;
        if (!folder && !name.contains(".")) name += ".js";
        File target = canonical(new File(directory, name));
        if (!canonical(target.getParentFile()).equals(canonical(directory)) || target.exists()) {
            toast("名称无效或文件已存在");
            return;
        }
        try {
            boolean created = folder ? target.mkdir() : target.createNewFile();
            if (!created) throw new IOException("无法创建");
            if (folder) mExpandedDirectories.add(directory.getAbsolutePath());
            refreshFileTree();
            if (!folder) openFile(target);
        } catch (IOException error) {
            toast("创建失败：" + error.getMessage());
        }
    }

    private void renameWorkspaceItem(File item) {
        showNameInput("重命名", item.getName(), rawName -> {
            String name = validEntryName(rawName);
            if (name == null || name.equals(item.getName())) return;
            File destination = canonical(new File(item.getParentFile(), name));
            if (destination.exists() || !canonical(destination.getParentFile())
                    .equals(canonical(item.getParentFile()))) {
                toast("名称无效或文件已存在");
                return;
            }
            File old = canonical(item);
            if (!item.renameTo(destination)) {
                toast("重命名失败");
                return;
            }
            remapOpenTabs(old, destination);
            if (mExpandedDirectories.remove(old.getAbsolutePath()))
                mExpandedDirectories.add(destination.getAbsolutePath());
            mProjectRoot = mActiveTab == null ? null : findProjectRoot(mActiveTab.file.getParentFile());
            refreshFileTree();
            refreshTabs();
        });
    }

    private void confirmDeleteWorkspaceItem(File item) {
        darkDialog().setTitle("删除" + (item.isDirectory() ? "文件夹" : "文件"))
                .setMessage("确定删除“" + item.getName() + "”？"
                        + (item.isDirectory() ? "\n文件夹中的全部内容也会被删除。" : ""))
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> {
                    File target = canonical(item);
                    if (!FileUtils.deleteQuietly(target)) {
                        toast("删除失败");
                        return;
                    }
                    removeDeletedTabs(target);
                    refreshFileTree();
                }).show();
    }

    private void removeDeletedTabs(File deleted) {
        List<EditorTab> removed = new ArrayList<>();
        for (EditorTab tab : mTabs) if (isWithin(tab.file, deleted)) removed.add(tab);
        for (EditorTab tab : removed) {
            tab.editor.destroy();
            mTabs.remove(tab);
        }
        if (mTabs.isEmpty()) finish();
        else selectTab(mTabs.get(Math.max(0, mTabs.size() - 1)));
    }

    private void remapOpenTabs(File oldPath, File newPath) {
        for (EditorTab tab : mTabs) {
            if (!isWithin(tab.file, oldPath)) continue;
            String relative = oldPath.equals(tab.file) ? ""
                    : tab.file.getAbsolutePath().substring(oldPath.getAbsolutePath().length() + 1);
            tab.file = canonical(relative.isEmpty() ? newPath : new File(newPath, relative));
            tab.editor.setDocument(tab.file, mWorkspaceRoot);
        }
    }

    private void shareWorkspaceItem(File item) {
        ProjectSharing.share(this, item);
    }

    private void switchWorkspace(File directory) {
        mWorkspaceRoot = canonical(directory);
        mExpandedDirectories.clear();
        mExpandedDirectories.add(mWorkspaceRoot.getAbsolutePath());
        for (EditorTab tab : mTabs) {
            if (isWithin(tab.file, mWorkspaceRoot)) tab.editor.setDocument(tab.file, mWorkspaceRoot);
        }
        if (mTreeRootLabel != null) {
            mTreeRootLabel.setText(getString(R.string.host_tree_title, mWorkspaceRoot.getName()));
            tintTreePrefix(mTreeRootLabel, 3);
        }
        mFileTreeDirty = true;
        refreshVisibleFileTree();
    }

    private void openProjectConfig(File directory) {
        File project = findProjectRoot(directory);
        if (project == null || !isWithin(directory, project)) {
            toast("该目录不是 AI.js Pro 项目");
            return;
        }
        startActivity(new Intent(this, ProjectConfigActivity.class)
                .putExtra(ProjectConfigActivity.EXTRA_DIRECTORY, project.getAbsolutePath()));
    }

    private void showNameInput(String title, String initial, NameCallback callback) {
        EditText input = dialogInput("名称");
        input.setText(initial);
        input.setSelectAllOnFocus(true);
        darkDialog().setTitle(title).setView(input).setNegativeButton("取消", null)
                .setPositiveButton("确定", (dialog, which) ->
                        callback.onName(input.getText().toString())).show();
    }

    private String validEntryName(String rawName) {
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)
                || name.contains("/") || name.contains("\\")) {
            toast("请输入有效名称");
            return null;
        }
        return name;
    }

    private boolean isEditableFile(File file) {
        return com.jdkshen.aijspro.model.explorer.ExplorerFileItem.isEditableFileName(file.getName());
    }

    private void openFile(File requested) {
        File file = canonical(requested);
        if (file == null || !file.isFile()) {
            toast("文件不存在");
            return;
        }
        mRequestedOpenFile = file;
        for (EditorTab tab : mTabs) {
            if (tab.file.equals(file)) {
                selectTab(tab);
                return;
            }
        }
        if (mReadingFiles.add(file)) {
            new Thread(() -> readOpenFile(file, true), "pro-editor-open").start();
        }
    }

    private void readOpenFile(File file, boolean refreshTabBar) {
        try {
            String source = FileUtils.readFileToString(file, "UTF-8");
            runOnUiThread(() -> finishOpenFile(file, source, null, refreshTabBar));
        } catch (IOException | SecurityException error) {
            runOnUiThread(() -> finishOpenFile(file, null, error, refreshTabBar));
        }
    }

    private void finishOpenFile(File file, String source, Exception error, boolean refreshTabBar) {
        mReadingFiles.remove(file);
        if (isFinishing() || isDestroyed()) return;
        boolean requested = file.equals(mRequestedOpenFile);
        if (error != null) {
            if (requested) {
                mRequestedOpenFile = null;
                toast("读取失败：" + error.getMessage());
                if (mActiveTab == null && !mTabs.isEmpty()) selectTab(mTabs.get(0));
            }
            return;
        }
        if (requested) attachFileTab(file, source);
        else {
            attachFileTab(file, source, false);
            if (refreshTabBar) refreshTabs();
        }
    }

    private void restoreSessionAndOpen(File initial) {
        SharedPreferences prefs = editorPreferences();
        List<File> files = new ArrayList<>();
        String encoded = mExternalUri == null ? prefs.getString(PREF_OPEN_TABS, "") : "";
        if (!TextUtils.isEmpty(encoded)) {
            try {
                JSONArray array = new JSONArray(encoded);
                for (int i = 0; i < array.length() && files.size() < MAX_RESTORED_TABS; i++) {
                    File candidate = canonical(new File(array.optString(i, "")));
                    if (candidate != null && candidate.isFile()
                            && isWithin(candidate, mWorkspaceRoot) && !files.contains(candidate)) {
                        files.add(candidate);
                    }
                }
            } catch (Exception ignored) { }
        }
        if (!files.contains(initial)) files.add(initial);
        // The path carried by the launch intent is an explicit user selection. Restore the
        // previous tabs around it, but never let the previously active tab steal focus from
        // the file that was just tapped in the file list or search results.
        mRequestedOpenFile = initial;
        mReadingFiles.add(initial);
        Thread worker = new Thread(() -> {
            // Display the requested file without waiting for every historical file to be read.
            readOpenFile(initial, true);
            for (File file : files) {
                if (!file.equals(initial) && mReadingFiles.add(file)) readOpenFile(file, false);
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (mRequestedOpenFile == null && mActiveTab == null && !mTabs.isEmpty()) selectTab(mTabs.get(0));
                else refreshTabs();
            });
        }, "pro-editor-restore");
        worker.start();
    }

    private SharedPreferences editorPreferences() {
        return getSharedPreferences(EDITOR_PREFS, MODE_PRIVATE);
    }

    private String viewStateKey(String kind, File file) {
        return kind + "_" + Integer.toHexString(file.getAbsolutePath().hashCode());
    }

    private void saveEditorSession() {
        // Temporary URI backing files must never replace the user's workspace session.
        if (mExternalUri != null) return;
        JSONArray tabs = new JSONArray();
        SharedPreferences.Editor preferences = editorPreferences().edit();
        for (EditorTab tab : mTabs) {
            if (tab.file.isFile()) tabs.put(tab.file.getAbsolutePath());
            saveEditorViewState(tab, preferences);
        }
        preferences.putString(PREF_OPEN_TABS, tabs.toString());
        preferences.putInt("ace_viewport_version", 1);
        if (mActiveTab != null) {
            preferences.putString(PREF_ACTIVE_TAB, mActiveTab.file.getAbsolutePath());
        } else {
            preferences.remove(PREF_ACTIVE_TAB);
        }
        if (mActiveTab != null) {
            preferences.putFloat(PREF_TEXT_SIZE,
                    mActiveTab.editor.getTextSizeSp());
        }
        preferences.apply();
    }

    private void saveEditorViewState(EditorTab tab, SharedPreferences.Editor preferences) {
        if (tab == null || tab.editor == null || !tab.viewStateRestored) return;
        preferences.putInt(viewStateKey("cursor", tab.file),
                Math.max(0, tab.editor.getSelectionStart()));
        preferences.putInt(viewStateKey("scroll_x", tab.file), tab.editor.getViewportScrollX());
        preferences.putInt(viewStateKey("scroll_y", tab.file), tab.editor.getViewportScrollY());
    }

    private void restoreEditorViewState(EditorTab tab) {
        if (tab == null || tab.viewStateRestored) return;
        tab.viewStateRestored = true;
        SharedPreferences prefs = editorPreferences();
        int cursor = prefs.getInt(viewStateKey("cursor", tab.file), 0);
        int scrollX = prefs.getInt(viewStateKey("scroll_x", tab.file), 0);
        int scrollY = prefs.getInt(viewStateKey("scroll_y", tab.file), 0);
        // The previous Android text view stored physical pixels; Ace uses CSS pixels.
        float oldScale = prefs.getInt("ace_viewport_version", 0) == 0
                ? getResources().getDisplayMetrics().density : 1f;
        int restoredX = Math.round(scrollX / oldScale);
        int restoredY = Math.round(scrollY / oldScale);
        tab.editor.getEditorView().post(() -> {
            if (!mTabs.contains(tab)) return;
            tab.editor.restoreViewState(cursor, restoredX, restoredY);
        });
    }

    private void attachFileTab(File file, String source) {
        attachFileTab(file, source, true);
    }

    private EditorTab attachFileTab(File file, String source, boolean select) {
        for (EditorTab existing : mTabs) if (existing.file.equals(file)) {
            if (select) selectTab(existing);
            return existing;
        }
        AceCodeEditor editor = new AceCodeEditor(this);
        Theme theme = Theme.fromAssetsJson(this, mPalette.isDark
                ? "editor/theme/dark_plus.json" : "editor/theme/light_plus.json");
        if (theme != null) editor.setTheme(theme);
        editor.setTextSizeSp(editorPreferences().getFloat(PREF_TEXT_SIZE, 14f));
        editor.setInitialText(source);
        editor.setDocument(file, mWorkspaceRoot);
        EditorTab tab = new EditorTab(file, editor, source);
        editor.setOnChangeListener(() -> {
                boolean dirty = hasUnsavedChanges(tab);
                if (tab.dirtyMarkerShown != dirty) {
                    tab.dirtyMarkerShown = dirty;
                    if (tab == mActiveTab) updateActiveTabLabel();
                    else refreshTabs();
                }
                updateToolbarState();
        });
        mTabs.add(tab);
        if (select) selectTab(tab);
        return tab;
    }

    private void selectTab(EditorTab tab) {
        mRequestedOpenFile = null;
        finishEditorSelectionActionMode();
        mActiveTab = tab;
        for (EditorTab candidate : mTabs) candidate.editor.setActive(candidate == tab);
        View sharedView = tab.editor.getEditorView();
        if (sharedView.getParent() != mEditorContainer) {
            mEditorContainer.removeAllViews();
            if (sharedView.getParent() instanceof ViewGroup)
                ((ViewGroup) sharedView.getParent()).removeView(sharedView);
            mEditorContainer.addView(sharedView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        applyBreakpointListener(tab);
        refreshTabs();
        OneShotPreDrawListener.add(mTabRow, () -> {
            if (mActiveTab != tab || tab.cell.getParent() != mTabBar) return;
            Rect bounds = new Rect(tab.cell.getLeft(), tab.cell.getTop(), tab.cell.getRight(), tab.cell.getBottom());
            mTabRow.requestChildRectangleOnScreen(mTabBar, bounds, true);
        });
        restoreEditorViewState(tab);
        if (tab.file.equals(mPausedFile)) {
            tab.editor.getEditorView().post(() -> showPausedLocation(tab));
        }
        updateToolbarState();
        if(getIntent().getBooleanExtra(EXTRA_DESIGN_LAYOUT,false)
                && getIntent().getStringExtra(EXTRA_PATH)!=null
                && tab.file.equals(canonical(new File(getIntent().getStringExtra(EXTRA_PATH))))) {
            getIntent().removeExtra(EXTRA_DESIGN_LAYOUT);
            tab.editor.getEditorView().post(() -> { if(mActiveTab==tab)openAndroidLayout(tab); });
        }
    }

    private void refreshTabs() {
        boolean reusable = mTabBar.getChildCount() == mTabs.size();
        for (int i = 0; reusable && i < mTabs.size(); i++)
            reusable = mTabBar.getChildAt(i).getTag() == mTabs.get(i);
        if (reusable) {
            for (EditorTab tab : mTabs) updateTabAppearance(tab);
            return;
        }
        mTabBar.removeAllViews();
        for (EditorTab tab : mTabs) {
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.HORIZONTAL);
            content.setGravity(Gravity.CENTER_VERTICAL);
            TextView view = text(tab.file.getName(), 14f, mPalette.textSecondary);
            view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            view.setSingleLine(true);
            view.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            view.setMaxWidth(dp(164));
            view.setPaddingRelative(dp(10), 0, dp(6), 0);
            view.setFocusable(true);
            view.setOnClickListener(v -> selectTab(tab));
            view.setOnLongClickListener(v -> {
                showTabMenu(view, tab);
                return true;
            });
            content.addView(view, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            View dirtyMark = new View(this);
            dirtyMark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            GradientDrawable dirtyDot = new GradientDrawable();
            dirtyDot.setShape(GradientDrawable.OVAL);
            dirtyMark.setBackground(dirtyDot);
            content.addView(dirtyMark, new LinearLayout.LayoutParams(dp(6), dp(6)));
            TextView close = text("×", 18f, mPalette.textSecondary);
            close.setGravity(Gravity.CENTER);
            close.setFocusable(true);
            close.setOnClickListener(v -> requestCloseTab(tab));
            content.addView(close, new LinearLayout.LayoutParams(dp(40),
                    ViewGroup.LayoutParams.MATCH_PARENT));
            cell.addView(content, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f));
            View indicator = new View(this);
            indicator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            cell.addView(indicator, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
            cell.setTag(tab);
            tab.cell = cell;
            tab.label = view;
            tab.closeButton = close;
            tab.indicator = indicator;
            tab.dirtyMark = dirtyMark;
            updateTabAppearance(tab);
            mTabBar.addView(cell, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(TAB_HEIGHT_DP)));
        }
    }

    private void updateTabAppearance(EditorTab tab) {
        String label = tab.file.getName();
        if (!TextUtils.equals(tab.label.getText(), label)) tab.label.setText(label);
        boolean selected = tab == mActiveTab;
        int textColor = selected ? mPalette.textPrimary : mPalette.textSecondary;
        if (tab.label.getCurrentTextColor() != textColor) tab.label.setTextColor(textColor);
        if (tab.closeButton.getCurrentTextColor() != textColor) tab.closeButton.setTextColor(textColor);
        String closeLabel = "关闭 " + label;
        if (!TextUtils.equals(tab.closeButton.getContentDescription(), closeLabel)) {
            tab.closeButton.setContentDescription(closeLabel);
        }
        tab.label.setSelected(selected);
        int surface = selected ? mPalette.editorTabActive : Color.TRANSPARENT;
        if (tab.surfaceColor != surface) {
            tab.surfaceColor = surface;
            tab.cell.setBackgroundColor(surface);
        }
        boolean dirty = hasUnsavedChanges(tab);
        int dirtyVisibility = dirty ? View.VISIBLE : View.INVISIBLE;
        if (tab.dirtyMark.getVisibility() != dirtyVisibility) tab.dirtyMark.setVisibility(dirtyVisibility);
        CharSequence state = dirty ? "未保存" : null;
        if (!TextUtils.equals(ViewCompat.getStateDescription(tab.label), state)) ViewCompat.setStateDescription(tab.label, state);
        ((GradientDrawable) tab.dirtyMark.getBackground()).setColor(mPalette.accent);
        int indicator = selected ? mPalette.accent : Color.TRANSPARENT;
        if (tab.indicatorColor != indicator) { tab.indicatorColor = indicator; tab.indicator.setBackgroundColor(indicator); }
    }

    private void updateActiveTabLabel() {
        if (mTabBar != null && mActiveTab != null) refreshTabs();
    }

    private void updateToolbarState() {
        AceCodeEditor editor = activeEditor();
        setToolEnabled(mUndoTool, editor != null && editor.canUndo());
        setToolEnabled(mRedoTool, editor != null && editor.canRedo());
        setToolEnabled(mSaveTool, mActiveTab != null && hasUnsavedChanges(mActiveTab));
        updateRunActions();
    }

    private void setToolEnabled(View tool, boolean enabled) {
        if (tool == null) return;
        tool.setEnabled(enabled);
        tool.setAlpha(enabled ? 1f : com.aijs.editor.theme.WorkspaceColors.DISABLED_ALPHA);
    }

    private void requestCloseTab(EditorTab tab) {
        tab.editor.withSnapshot(() -> confirmCloseTab(tab));
    }

    private void showTabMenu(View anchor, EditorTab tab) {
        String[] items = {"关闭", "关闭其他标签页", "关闭右侧标签页", "关闭所有标签页",
                "在左侧文件列表中定位文件", "复制"};
        showAnchoredMenu(anchor, items, new boolean[]{false, false, false, false, false, true}, which -> {
            if (!mTabs.contains(tab)) return;
            if (which == 0) requestCloseTab(tab);
            else if (which == 4) locateTabFile(tab);
            else if (which == 5) showAnchoredMenu(anchor,
                    new String[]{"复制路径", "复制文件夹路径"}, null, item -> {
                        ClipboardUtil.setClip(this, item == 0 ? tab.file.getAbsolutePath()
                                : tab.file.getParent());
                        toast("已复制");
                    });
            else {
                List<EditorTab> targets = new ArrayList<>(mTabs);
                if (which == 1) targets.remove(tab);
                else if (which == 2) targets = new ArrayList<>(
                        mTabs.subList(mTabs.indexOf(tab) + 1, mTabs.size()));
                requestCloseTabs(targets);
            }
        });
    }

    private void requestCloseTabs(List<EditorTab> targets) {
        if (targets.isEmpty()) return;
        withAllSnapshots(targets, 0, () -> {
            List<String> dirtyNames = new ArrayList<>();
            for (EditorTab tab : targets)
                if (mTabs.contains(tab) && hasUnsavedChanges(tab)) dirtyNames.add(tab.file.getName());
            if (dirtyNames.isEmpty()) { closeTabs(targets); return; }
            darkDialog().setTitle("保存修改？")
                    .setMessage(TextUtils.join("\n", dirtyNames))
                    .setNegativeButton("不保存", (dialog, which) -> closeTabs(targets))
                    .setNeutralButton("取消", null)
                    .setPositiveButton("全部保存", (dialog, which) -> {
                        // Do not remove any tabs when a provider/file write fails.
                        for (EditorTab tab : targets)
                            if (mTabs.contains(tab) && hasUnsavedChanges(tab) && !saveTab(tab, false)) return;
                        closeTabs(targets);
                    }).show();
        });
    }

    private void closeTabs(List<EditorTab> targets) {
        int previousIndex = mTabs.indexOf(mActiveTab);
        boolean activeClosed = previousIndex >= 0 && targets.contains(mActiveTab);
        if (!mTabs.removeAll(targets)) return;
        // Queue the replacement on the shared WebView before closing the active
        // session. A cached tab can then take over without an empty Ace document.
        if (activeClosed && !mTabs.isEmpty()) {
            int next = targets.size() == 1 ? Math.max(0, previousIndex - 1) : previousIndex;
            selectTab(mTabs.get(Math.min(next, mTabs.size() - 1)));
        }
        for (EditorTab tab : targets) tab.editor.destroy();
        if (mTabs.isEmpty()) {
            mActiveTab = null;
            mEditorContainer.removeAllViews();
            saveEditorSession();
            finish();
            return;
        }
        if (!activeClosed) refreshTabs();
        saveEditorSession();
    }

    private void locateTabFile(EditorTab tab) {
        if (!isWithin(tab.file, mWorkspaceRoot)) switchWorkspace(tab.file.getParentFile());
        File parent = tab.file.getParentFile();
        while (parent != null && isWithin(parent, mWorkspaceRoot)) {
            mExpandedDirectories.add(parent.getAbsolutePath());
            parent = parent.getParentFile();
        }
        refreshFileTree();
        openWorkspaceDrawer();
        mTreeContainer.post(() -> {
            View row = mTreeContainer.findViewWithTag(tab.file.getAbsolutePath());
            if (row == null || !(row.getParent() instanceof View)) return;
            View item = (View) row.getParent();
            item.setBackgroundColor(mPalette.surfaceElevated);
            mTreeScroll.smoothScrollTo(0, item.getTop());
        });
    }

    private void confirmCloseTab(EditorTab tab) {
        if (!mTabs.contains(tab)) return;
        if (!hasUnsavedChanges(tab)) {
            closeTab(tab);
            return;
        }
        darkDialog().setTitle("保存修改？")
                .setMessage(tab.file.getName())
                .setNegativeButton("不保存", (dialog, which) -> closeTab(tab))
                .setNeutralButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> {
                    tab.editor.withSnapshot(() -> { if (saveTab(tab, false)) closeTab(tab); });
                }).show();
    }

    private void closeTab(EditorTab tab) {
        if (!mTabs.contains(tab)) return;
        if (tab == mDebugTab) stopCurrentExecution();
        closeTabs(Collections.singletonList(tab));
    }

    private void openWorkspaceDrawer() {
        if (mFileTreeDirty) refreshFileTree();
        mDrawerLayout.openDrawer(GravityCompat.START);
    }

    private int workspaceNameGroup(String name) {
        if (name.startsWith(".")) return 0;
        for (int i = 0; i < name.length(); i++) {
            Character.UnicodeBlock block = Character.UnicodeBlock.of(name.charAt(i));
            if (block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                    || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS) return 1;
        }
        return 2;
    }

    private void showEditMenu(View anchor) {
        String[] items = {"查找/替换", "跳转", "复制", "剪切", "粘贴", "删除",
                "移动", "折叠", "格式化代码"};
        boolean[] submenus = {false, true, true, false, false, true, true, true, false};
        showAnchoredMenu(anchor, items, submenus, which -> {
            AceCodeEditor editor = activeEditor();
            if (editor == null) return;
            switch (which) {
                case 0: openEditorSearch(editor); break;
                case 1: showJumpMenu(anchor); break;
                case 2: showCopyMenu(anchor); break;
                case 3: editor.cutSelection(); break;
                case 4: editor.paste(); break;
                case 5: showDeleteMenu(anchor); break;
                case 6: showMoveLineMenu(anchor); break;
                case 7: showFoldMenu(anchor); break;
                case 8:
                    editor.unfoldAll();
                    editor.beautifyCode();
                    break;
            }
        });
    }

    private void showCopyMenu(View anchor) {
        showAnchoredMenu(anchor, new String[]{"复制选中", "剪切选中", "全选", "复制全部", "复制行"}, null,
                which -> {
                    AceCodeEditor editor = activeEditor();
                    if (editor == null) return;
                    switch (which) {
                        case 0: editor.copySelection(); break;
                        case 1: editor.cutSelection(); break;
                        case 2: editor.selectAll(); break;
                        case 3: editor.copyAll(); break;
                        case 4: editor.copyLine(); break;
                    }
                });
    }

    private void copySelection() {
        AceCodeEditor editor = activeEditor();
        if (editor != null) editor.copySelection();
    }

    /**
     * Native selection toolbar for long press and selection-handle drags. The
     * clipboard text is read from Ace when an item is clicked, not from a stale
     * Java snapshot captured before the menu gained focus.
     */
    void showEditorSelectionActionMode(AceCodeEditor owner) {
        if (owner == null || isFinishing() || isDestroyed() || owner != activeEditor()) return;
        if (mEditorActionMode != null) return;
        mEditorActionModeOwner = owner;
        ActionMode mode;
        try {
            mode = startActionMode(this, ActionMode.TYPE_FLOATING);
        } catch (RuntimeException error) {
            mode = null;
        }
        if (mode == null) {
            mEditorActionModeOwner = null;
            owner.notifyActionModeClosed();
            return;
        }
        mEditorActionMode = mode;
        mode.setTitleOptionalHint(true);
    }

    void finishEditorSelectionActionMode() {
        ActionMode mode = mEditorActionMode;
        AceCodeEditor owner = mEditorActionModeOwner;
        mEditorActionMode = null;
        mEditorActionModeOwner = null;
        if (mode != null) mode.finish();
        if (owner != null) owner.notifyActionModeClosed();
    }

    @Keep
    @Override
    public boolean onCreateActionMode(ActionMode mode, Menu menu) {
        if (mEditorActionModeOwner == null) return false;
        menu.clear();
        addEditorAction(menu, ACTION_COPY, "复制", MenuItem.SHOW_AS_ACTION_ALWAYS);
        addEditorAction(menu, ACTION_CUT, "剪切", MenuItem.SHOW_AS_ACTION_ALWAYS);
        addEditorAction(menu, ACTION_PASTE, "粘贴", MenuItem.SHOW_AS_ACTION_ALWAYS);
        addEditorAction(menu, ACTION_SELECT_ALL, "全选", MenuItem.SHOW_AS_ACTION_IF_ROOM);
        return true;
    }

    @Keep
    @Override
    public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
        return false;
    }

    @Keep
    @Override
    public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
        AceCodeEditor editor = mEditorActionModeOwner;
        if (editor == null) return false;
        switch (item.getItemId()) {
            case ACTION_COPY: editor.copySelection(); break;
            case ACTION_CUT: editor.cutSelection(); break;
            case ACTION_PASTE: editor.paste(); break;
            case ACTION_SELECT_ALL: editor.selectAll(); break;
            default: return false;
        }
        mode.finish();
        return true;
    }

    @Keep
    @Override
    public void onDestroyActionMode(ActionMode mode) {
        if (mode != mEditorActionMode) return;
        AceCodeEditor owner = mEditorActionModeOwner;
        mEditorActionMode = null;
        mEditorActionModeOwner = null;
        if (owner != null) owner.notifyActionModeClosed();
    }

    private void addEditorAction(Menu menu, int id, String label, int showAsAction) {
        MenuItem item = menu.add(Menu.NONE, id, Menu.NONE, label);
        item.setShowAsAction(showAsAction);
    }

    private void showDeleteMenu(View anchor) {
        showAnchoredMenu(anchor, new String[]{"删除", "删除行", "清空"}, null,
                which -> {
                    if (which == 0) deleteSelectionOrCharacter();
                    else if (which == 1) activeEditor().deleteLine();
                    else darkDialog().setTitle("清空编辑器？")
                            .setMessage("此操作可以在保存前撤销。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("清空", (d, w) -> activeEditor().setText(""))
                            .show();
                });
    }

    private void deleteSelectionOrCharacter() {
        if (activeEditor() != null) activeEditor().deleteSelectionOrCharacter();
    }

    private void showFoldMenu(View anchor) {
        showAnchoredMenu(anchor, new String[]{"折叠", "全部折叠", "全部展开"}, null,
                which -> {
                    if (which == 0) activeEditor().toggleFoldAtSelection();
                    else if (which == 1) activeEditor().foldAllTopLevel();
                    else activeEditor().unfoldAll();
                });
    }

    private void openEditorSearch(AceCodeEditor editor) {
        finishEditorSelectionActionMode();
        editor.showSearch(false);
    }

    private void showJumpMenu(View anchor) {
        String[] items = {"跳转到行", "转到文件开始", "转到文件末尾", "转到行首", "转到行尾"};
        showAnchoredMenu(anchor, items, null, which -> {
            AceCodeEditor editor = activeEditor();
            if (editor == null) return;
            if (which == 0) showJumpLineDialog();
            else if (which == 1) editor.jumpToStart();
            else if (which == 2) editor.jumpToEnd();
            else if (which == 3) editor.jumpToLineStart();
            else editor.jumpToLineEnd();
        });
    }

    private void showJumpLineDialog() {
        final EditText input = dialogInput("行号");
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        int lines = countLines(activeEditor().getText());
        darkDialog().setTitle("跳转到行（1 - " + lines + "）")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("跳转", (dialog, which) -> {
                    try {
                        int line = Integer.parseInt(input.getText().toString());
                        activeEditor().jumpTo(Math.max(0, Math.min(lines - 1, line - 1)), 0);
                    } catch (Exception ignored) { }
                }).show();
    }

    private void showMoveLineMenu(View anchor) {
        showAnchoredMenu(anchor, new String[]{"上移行", "下移行"}, null,
                which -> moveCurrentLine(which == 0 ? -1 : 1));
    }

    private void moveCurrentLine(int direction) {
        if (activeEditor() == null) return;
        activeEditor().moveCurrentLine(direction);
    }

    private String expandedText(EditorTab tab) {
        return tab.editor.getText();
    }

    private void showDebugMenu(View anchor) {
        String[] items = {"强制停止", "强制停止所有脚本", "断点", "启动调试",
                "删除所有断点", "悬浮运行"};
        showAnchoredMenu(anchor, items, null, which -> {
            if (activeEditor() == null) return;
            if (which == 0) stopCurrentExecution();
            else if (which == 1) {
                HostScripts.stopAllScripts(this);
            }
            else if (which == 2) activeEditor().addOrRemoveBreakpointAtCurrentLine();
            else if (which == 3) startDebugger();
            else if (which == 4) {
                for (EditorTab tab : mTabs) tab.editor.removeAllBreakpoints();
                if (mDebugger != null) mDebugger.clearAllBreakpoints();
            } else floatingRun();
        });
    }

    private void startDebugger() {
        saveActiveThen(false, this::startSavedDebugger);
    }

    private void startSavedDebugger() {
        refreshLogHostState();
        if (mRunSnapshotPending || hasEditorExecution()) {
            toast("请先停止编辑器正在运行的脚本");
            return;
        }
        finishDebugSession(false);
        try {
            EditorTab tab = mActiveTab;
            Set<Integer> breakpoints = new HashSet<>();
            for (CodeEditor.Breakpoint breakpoint : tab.editor.getBreakpoints().values()) {
                if (breakpoint.enabled) breakpoints.add(breakpoint.line + 1);
            }
            Debugger debugger = new Debugger(AutoJs.getInstance().getScriptEngineService(),
                    org.mozilla.javascript.ContextFactory.getGlobal());
            debugger.setDebugCallback(new DebugCallback() {
                @Override public void updateSourceText(Dim.SourceInfo sourceInfo) {
                    for (int line : breakpoints) {
                        if (sourceInfo.breakableLine(line)) sourceInfo.breakpoint(line, true);
                    }
                }

                @Override public void enterInterrupt(Dim.StackFrame frame, String threadName, String message) {
                    onDebugPause(debugger, frame, threadName, message);
                }

                @Override public void leaveUiInterrupt() {
                    if (mDebugger == debugger && !isFinishing() && !isDestroyed()) showDebugRunning();
                }
            });
            mDebugger = debugger;
            mDebugTab = tab;
            tab.editor.setRedoUndoEnabled(false);
            AtomicBoolean stopRequested = new AtomicBoolean();
            mExecution = Scripts.INSTANCE.runWithDebugger(tab.file, stopRequested, debugger);
            mLocalStopRequested = stopRequested;
            updateRunActions();
            mDebugBar.setVisibility(View.VISIBLE);
            setDebugState("调试已启动 · 等待断点");
            showLogPanel();
        } catch (Exception error) {
            finishDebugSession(false);
            Toast.makeText(this, "调试失败：" + error.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void applyBreakpointListener(EditorTab tab) {
        tab.editor.setBreakpointChangeListener(new CodeEditor.BreakpointChangeListener() {
            @Override public void onBreakpointChange(int line, boolean enabled) {
                if (mDebugger != null && mDebugger.isAttached() && tab == mDebugTab)
                    mDebugger.breakpoint(tab.file.getPath(), line + 1, enabled);
            }
            @Override public void onAllBreakpointRemoved(int count) {
                if (mDebugger != null && mDebugger.isAttached()) mDebugger.clearAllBreakpoints();
            }
        });
    }

    private void debugStep(int type) {
        if (mDebugger == null || !mDebugger.isAttached() || !mDebugInterrupted) {
            toast("脚本尚未停在断点");
            return;
        }
        showDebugRunning();
        if (type == 0) mDebugger.stepOver();
        else if (type == 1) mDebugger.stepInto();
        else if (type == 2) mDebugger.stepOut();
        else mDebugger.resume();
    }

    private void showDebugRunning() {
        mDebugInterrupted = false;
        clearPausedLocation();
        setDebugState("调试运行中");
    }

    private void stopCurrentExecution() {
        if (mRunSnapshotPending || mStopRequestDeadline != 0) return;
        boolean accepted = mHostExecutionToken != null
                ? HostScripts.stopNotificationTask(mHostExecutionToken)
                : stopLocalExecution();
        if (accepted) {
            mStopRequestDeadline = SystemClock.uptimeMillis() + STOP_RETRY_MS;
            if (mHostExecutionToken == null && mDebugger != null) finishDebugSession(true);
        }
        refreshLogHostState();
        if (!accepted) {
            toast(hasEditorExecution() ? "未能停止脚本，可重试" : "当前没有由编辑器启动的脚本");
        }
    }

    private boolean stopLocalExecution() {
        if (mExecution == null) return false;
        mLocalStopRequested.set(true);
        if (AutoJs.getInstance().getScriptEngineService().stopExecution(mExecution)) return true;
        ScriptEngine engine = mExecution.getEngine();
        // 在引擎初始化完成前按停止，由该次执行的启动监听器退出。
        if (engine == null) return true;
        if (engine.isDestroyed()) return false;
        engine.forceStop();
        return true;
    }

    private void finishDebugSession(boolean detachOnly) {
        Debugger debugger = mDebugger;
        mDebugger = null;
        mDebugTab = null;
        clearPausedLocation();
        if (debugger != null) {
            debugger.setDebugCallback(null);
            debugger.detach();
        }
        for (EditorTab tab : mTabs) {
            tab.editor.setRedoUndoEnabled(true);
        }
        mDebugInterrupted = false;
        if (mDebugBar != null) mDebugBar.setVisibility(View.GONE);
        if (!detachOnly) {
            mExecution = null;
            mLocalStopRequested = null;
            if (mHostExecutionToken == null) mStopRequestDeadline = 0;
        }
        updateRunActions();
    }

    private void setDebugState(String value) {
        View state = mDebugBar.findViewWithTag("debug_state");
        if (state instanceof TextView) ((TextView) state).setText(value);
    }

    private void onDebugPause(Debugger debugger, Dim.StackFrame frame, String threadName, String message) {
        String url = frame.getUrl();
        int line = frame.getLineNumber();
        runOnUiThread(() -> {
            if (mDebugger != debugger || isFinishing() || isDestroyed()) return;
            clearPausedLocation();
            File sourceFile = fileFromDebuggerUrl(url);
            if (sourceFile != null && sourceFile.isFile() && line > 0) {
                mPausedFile = sourceFile;
                mPausedLine = line - 1;
            }
            mDebugInterrupted = true;
            if (mPausedFile != null) {
                if (mActiveTab != null && mActiveTab.file.equals(mPausedFile)) showPausedLocation(mActiveTab);
                else openFile(mPausedFile);
            }
            mDebugBar.setVisibility(View.VISIBLE);
            setDebugState("断点 · " + (sourceFile == null ? threadName : sourceFile.getName())
                    + ":" + line);
            if (message != null) toast(message);
        });
    }

    private void showPausedLocation(EditorTab tab) {
        if (!mDebugInterrupted || tab != mActiveTab || !tab.file.equals(mPausedFile)) return;
        tab.editor.setDebuggingLine(mPausedLine);
        tab.editor.jumpTo(mPausedLine, 0);
    }

    private void clearPausedLocation() {
        if (mPausedFile != null) {
            for (EditorTab tab : mTabs) {
                if (tab.file.equals(mPausedFile)) tab.editor.setDebuggingLine(-1);
            }
        }
        mPausedFile = null;
        mPausedLine = -1;
    }

    private File fileFromDebuggerUrl(String url) {
        if (TextUtils.isEmpty(url)) return null;
        try {
            if (url.startsWith("file:")) return canonical(new File(Uri.parse(url).getPath()));
            return canonical(new File(url));
        } catch (Exception ignored) {
            return null;
        }
    }

    private File pendingFloatingFile;

    private void floatingRun() {
        saveActiveThen(false, () -> {
            if (HostScripts.isAvailable()) {
                if (mActiveTab == null) return;
                File file = mActiveTab.file;
                if (!file.isFile() || !file.getName().matches("(?i).+\\.(js|mjs)")) {
                    toast("请先保存为 JavaScript 文件");
                    return;
                }
                if (!android.provider.Settings.canDrawOverlays(this)) {
                    pendingFloatingFile = file;
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:" + getPackageName())));
                    } catch (RuntimeException e) {
                        pendingFloatingFile = null;
                        toast("请在系统设置中开启悬浮窗权限");
                    }
                    return;
                }
                showFloatingController(file);
                return;
            }
            if (!runSavedCurrent()) return;
            if (FloatyWindowManger.showCircularMenu()) moveTaskToBack(true);
            else toast("悬浮窗权限未开启，脚本已在当前界面运行");
        });
    }

    private void showFloatingController(File file) {
        android.os.Bundle extras = new android.os.Bundle();
        extras.putString("file", file.getAbsolutePath());
        try {
            android.os.Bundle result = getContentResolver().call(
                    android.net.Uri.parse("content://" + getPackageName() + ".floating.controller"),
                    "editor", "editor", extras);
            if (result != null && result.getBoolean("result")) moveTaskToBack(true);
            else toast(result == null ? "无法打开悬浮控制条" : result.getString("error", "无法打开悬浮控制条"));
        } catch (RuntimeException e) {
            toast("无法打开悬浮控制条，" + e.getMessage());
        }
    }

    private void openTerminal() {
        File directory = mActiveTab == null ? mWorkspaceRoot : mActiveTab.file.getParentFile();
        openTerminalAt(directory, null);
    }

    private void openTerminalAt(File directory, String initialCommand) {
        Intent intent = new Intent(this, EmbeddedTerminalActivity.class)
                .putExtra(EmbeddedTerminalActivity.EXTRA_WORKING_DIRECTORY,
                        directory == null ? null : directory.getAbsolutePath());
        if (!TextUtils.isEmpty(initialCommand))
            intent.putExtra(EmbeddedTerminalActivity.EXTRA_INITIAL_COMMAND, initialCommand);
        startActivity(intent);
    }

    private void showOtherMenu(View anchor) {
        java.util.LinkedHashMap<String, Runnable> actions = new java.util.LinkedHashMap<>();
        actions.put("在虚拟屏运行", this::confirmDisplayRun);
        actions.put("项目", this::openProjectConfig);
        actions.put("打包单文件", this::buildApk);
        actions.put("界面工作室", this::showStudio);
        actions.put("设计", this::showDesigner);
        actions.put("搜索Java包/类", this::searchJavaClass);
        actions.put("信息", this::showEditorInfo);
        actions.put("字体大小", this::selectTextSize);
        actions.put("界面主题", this::selectTheme);
        actions.put("用其他应用打开", () -> Scripts.INSTANCE.openByOtherApps(mActiveTab.file));
        actions.put("另存为…", this::saveActiveAs);
        if (mActiveTab != null && !TextUtils.isEmpty(mSampleAssetDirectory)
                && sampleAssetPathFor(mActiveTab.file) != null) {
            actions.put("重置当前示例", this::confirmResetSample);
        }
        String[] items = actions.keySet().toArray(new String[0]);
        showAnchoredMenu(anchor, items, null, which -> {
            if (mActiveTab != null) actions.get(items[which]).run();
        });
    }

    private boolean openAndroidLayout(EditorTab tab) {
        if (tab==null || !NativeLayoutFiles.accepts(tab.file)) return false;
        if (mNativeLayout!=null) return true;
        tab.editor.withSnapshot(() -> {
            if (mActiveTab!=tab || isFinishing() || isDestroyed() || mNativeLayout!=null) return;
            mNativeLayout=new NativeLayoutDialog(this,mPalette,tab.file,tab.savedText,expandedText(tab),version->{
                if (!mTabs.contains(tab))return;
                tab.savedText=version;
                tab.dirtyMarkerShown=false;
                tab.editor.setInitialText(version);
                tab.editor.markTextAsSaved(version);
                refreshTabs();
                updateToolbarState();
            });
            mNativeLayout.setOnDismissListener(d -> { if (mNativeLayout==d) mNativeLayout=null; });
            mNativeLayout.show();
        });
        return true;
    }

    void showStudio() {
        EditorTab tab = mActiveTab;
        if (openAndroidLayout(tab)) return;
        if (tab == null) return;
        tab.editor.withSnapshot(() -> {
            if (mActiveTab != tab || isFinishing() || isDestroyed() || mStudio != null) return;
            mStudio = new StudioDialog(this, mPalette, tab.file, expandedText(tab), target -> {
                com.jdkshen.aijspro.model.explorer.Explorers.workspace().notifyChildrenChanged(
                        new com.jdkshen.aijspro.model.explorer.ExplorerDirPage(target.getParentFile(), null));
                openFile(target);
            });
            mStudio.setOnDismissListener(d -> { if (mStudio == d) mStudio = null; });
            mStudio.show();
        });
    }

    File studioRoot(File input) {
        if (mExternalFile!=null && mExternalFile.equals(input)) return null;
        return mWorkspaceRoot!=null && isWithin(input,mWorkspaceRoot) ? mWorkspaceRoot : input.getParentFile();
    }

    java.util.Map<File,String> studioBuffers() {
        java.util.Map<File,String> buffers=new java.util.HashMap<>();
        for (EditorTab tab:mTabs) {
            if (tab!=mActiveTab && hasUnsavedChanges(tab)) buffers.put(canonical(tab.file),expandedText(tab));
        }
        return buffers;
    }

    // The design can include unsaved Ace edits. Compare disk and editor snapshots separately.
    void stageStudioEdit(File file, String baseline, String code, boolean save,
                         java.util.function.Consumer<Boolean> completion) {
        // Every terminal path must release the dialog's input lock, even if a tab disappeared
        // or the editor snapshot timed out while the write was in flight.
        java.util.concurrent.atomic.AtomicBoolean finished=new java.util.concurrent.atomic.AtomicBoolean();
        java.util.function.Consumer<Boolean> done=ok -> {
            if (finished.compareAndSet(false,true)) completion.accept(ok);
        };
        StudioDialog expected=mStudio;
        if (expected==null || file==null || baseline==null || (!save && code==null)) { done.accept(false); return; }
        new Thread(() -> {
            try {
                if (!file.isFile() || file.length()>512*1024 || !file.equals(file.getCanonicalFile()))
                    throw new IOException("源文件已移动或过大");
                String disk=FileUtils.readFileToString(file,"UTF-8");
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || mStudio!=expected || !expected.isShowing()) {
                        done.accept(false);
                        return;
                    }
                    EditorTab opened=null;
                    for (EditorTab tab:mTabs) if (file.equals(canonical(tab.file))) { opened=tab; break; }
                    if (!disk.equals(opened==null ? baseline : opened.savedText)) {
                        toast("源文件已被修改，请重新加载后再设计");
                        done.accept(false);
                        return;
                    }
                    EditorTab target=opened!=null ? opened : attachFileTab(file,disk,false);
                    target.editor.withSnapshot(() -> {
                        if (!mTabs.contains(target) || mStudio!=expected || !expected.isShowing()) {
                            done.accept(false);
                            return;
                        }
                        if (!baseline.equals(expandedText(target)) || !disk.equals(target.savedText)
                                || !file.equals(canonical(target.file))) {
                            toast("模块内容已变化，请重新进入界面工作室");
                            done.accept(false);
                            return;
                        }
                        if (!save) {
                            applyStudioText(target,baseline,code,disk,done);
                            return;
                        }
                        if (code==null && (!baseline.equals(disk) || hasUnsavedChanges(target))) {
                            toast("请先处理未保存的编辑，再回退版本");
                            done.accept(false);
                            return;
                        }
                        if (target.file.equals(mExternalFile)) {
                            toast("外部文档请先另存到项目目录再设计");
                            done.accept(false);
                            return;
                        }
                        saveStudioVersion(expected,target,baseline,disk,code,done);
                    },() -> done.accept(false));
                });
            } catch (IOException | SecurityException error) {
                runOnUiThread(() -> {
                    if (mStudio==expected) toast("读取模块失败  "+error.getMessage());
                    done.accept(false);
                });
            }
        },"studio-check-source").start();
    }

    private void saveStudioVersion(StudioDialog expected,EditorTab target,String baseline,
                                   String disk,String code,java.util.function.Consumer<Boolean> done) {
        File file=target.file;
        new Thread(() -> {
            try {
                String written=NativeLayoutFiles.scriptVersion(getFilesDir(),file,NativeLayoutFiles.sha(disk),code);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || !mTabs.contains(target) || !file.equals(target.file)) {
                        done.accept(false);
                        return;
                    }
                    if (!disk.equals(target.savedText)) {
                        toast("保存期间文件版本已变化，请重新加载");
                        done.accept(false);
                        return;
                    }
                    target.savedText=written;
                    target.studioBase=null;
                    target.editor.markTextAsSaved(written);
                    // Never overwrite keystrokes made while the atomic write was in flight.
                    target.editor.withSnapshot(() -> {
                        if (!mTabs.contains(target) || !file.equals(target.file)) {
                            done.accept(false);
                            return;
                        }
                        if (!baseline.equals(expandedText(target)) || mStudio!=expected || !expected.isShowing()) {
                            target.dirtyMarkerShown=hasUnsavedChanges(target);
                            refreshTabs();
                            updateToolbarState();
                            toast("磁盘已更新，保留了编辑器的新修改，请核对后再保存");
                            done.accept(false);
                            return;
                        }
                        applyStudioText(target,baseline,written,null,done);
                    },() -> done.accept(false));
                });
            } catch (IllegalArgumentException | SecurityException | java.nio.channels.OverlappingFileLockException error) {
                runOnUiThread(() -> {
                    if (mStudio==expected) toast((code==null?"回退失败  ":"保存失败  ")+error.getMessage());
                    done.accept(false);
                });
            }
        },"studio-save-source").start();
    }

    // setText records a normal undoable Ace edit. Only a staged edit still needs saving.
    private void applyStudioText(EditorTab target,String baseline,String code,String pendingBase,
                                 java.util.function.Consumer<Boolean> done) {
        File file=target.file;
        selectTab(target);
        target.studioBase=pendingBase;
        target.editor.setText(code);
        target.editor.withSnapshot(() -> {
            if (!mTabs.contains(target) || !file.equals(target.file)) {
                done.accept(false);
                return;
            }
            if (!code.equals(expandedText(target))) {
                toast(pendingBase==null?"磁盘已更新，编辑器内容不一致，请核对":"请检查模块内容，编辑结果与预览不一致");
                done.accept(false);
                return;
            }
            target.dirtyMarkerShown=hasUnsavedChanges(target);
            refreshTabs();
            updateToolbarState();
            done.accept(true);
            int first=0;
            while (first<code.length() && first<baseline.length() && code.charAt(first)==baseline.charAt(first)) first++;
            final int row=(int)code.substring(0,first).chars().filter(ch -> ch=='\n').count();
            final int col=first-code.lastIndexOf('\n',first-1)-1;
            // Jump after a newly attached editor has restored its viewport.
            target.editor.getEditorView().post(() -> {
                if (mActiveTab==target && !isDestroyed()) target.editor.jumpTo(row,col);
            });
            if (pendingBase!=null) toast("已带回 "+target.file.getName()+"，尚未保存");
        },() -> done.accept(false));
    }

    private void openProjectConfig() {
        if (mProjectRoot == null) {
            toast("当前文件不属于 AI.js Pro 项目");
            return;
        }
        startActivity(new Intent(this, ProjectConfigActivity.class)
                .putExtra(ProjectConfigActivity.EXTRA_DIRECTORY, mProjectRoot.getAbsolutePath()));
    }

    private void buildApk() {
        saveActiveThen(false, () -> {
            File source = mProjectRoot == null ? mActiveTab.file : mProjectRoot;
            startActivity(new Intent(this, BuildActivity.class)
                    .putExtra(BuildActivity.EXTRA_SOURCE, source.getAbsolutePath()));
        });
    }

    private void searchJavaClass() {
        new ClassSearchDialogBuilder(this)
                .setQuery("")
                .itemClick((dialog, item, position) -> showJavaClassAction(dialog, item))
                .title("搜索Java包/类")
                .show();
    }

    private void showJavaClassAction(MaterialDialog searchDialog, ClassSearchingItem item) {
        darkDialog().setTitle(item.getLabel()).setItems(new String[]{"导入", "复制", "打开文档"},
                (dialog, which) -> {
                    if (which == 0) {
                        activeEditor().insert(0, item.getImportText() + ";\n");
                        searchDialog.dismiss();
                    } else if (which == 1) {
                        ClipboardUtil.setClip(this, item.getImportText());
                        toast("已复制");
                    } else {
                        try {
                            Intent external = new Intent(Intent.ACTION_VIEW, Uri.parse(item.getUrl()))
                                    .addCategory(Intent.CATEGORY_BROWSABLE);
                            startActivity(Intent.createChooser(external, "打开文档链接"));
                        } catch (android.content.ActivityNotFoundException error) {
                            toast("没有可打开该链接的应用");
                        }
                    }
                }).show();
    }

    private void showEditorInfo() {
        String source = expandedText(mActiveTab);
        String message = "文件：" + mActiveTab.file.getAbsolutePath()
                + "\n行数：" + countLines(source)
                + "\n字符：" + source.length()
                + "\n已打开标签：" + mTabs.size()
                + "\n工作区：" + (mWorkspaceRoot == null ? "" : mWorkspaceRoot.getAbsolutePath());
        darkDialog().setTitle("信息").setMessage(message).setPositiveButton("确定", null).show();
    }

    private void confirmResetSample() {
        if (mActiveTab == null || TextUtils.isEmpty(mSampleAssetDirectory)) return;
        String assetPath = sampleAssetPathFor(mActiveTab.file);
        if (assetPath == null) {
            toast("当前文件不是内置示例");
            return;
        }
        darkDialog().setTitle("重置当前示例？")
                .setMessage("将用 APK 内置版本覆盖“" + mActiveTab.file.getName()
                        + "”的已保存和未保存修改。")
                .setNegativeButton("取消", null)
                .setPositiveButton("重置", (dialog, which) -> resetActiveSample(assetPath))
                .show();
    }

    private String sampleAssetPathFor(File file) {
        File canonicalFile = canonical(file);
        File canonicalRoot = canonical(mWorkspaceRoot);
        if (canonicalFile == null || canonicalRoot == null || !isWithin(canonicalFile, canonicalRoot))
            return null;
        String rootPath = canonicalRoot.getAbsolutePath();
        String filePath = canonicalFile.getAbsolutePath();
        if (filePath.length() <= rootPath.length()) return null;
        String relative = filePath.substring(rootPath.length() + 1)
                .replace(File.separatorChar, '/');
        return mSampleAssetDirectory + "/" + relative;
    }

    private void resetActiveSample(String assetPath) {
        EditorTab tab = mActiveTab;
        if (tab == null) return;
        tab.editor.withSnapshot(() -> {
            if (tab == mActiveTab && mTabs.contains(tab)) resetSampleFromSnapshot(tab, assetPath);
        });
    }

    private void resetSampleFromSnapshot(EditorTab tab, String assetPath) {
        tab.editor.unfoldAll();
        try {
            File backupDir = new File(Pref.getScriptDirPath(), ".aijspro-sample-backups");
            if (!backupDir.isDirectory() && !backupDir.mkdirs() && !backupDir.isDirectory()) {
                throw new IOException("无法创建示例备份目录");
            }
            File backup = File.createTempFile("sample-" + tab.file.getName() + ".", ".bak", backupDir);
            // Preserve what the user can currently see, including unsaved editor changes.
            // Copying tab.file here silently lost those changes when the sample was reset.
            FileUtils.writeStringToFile(backup, tab.editor.getText(), "UTF-8");
        } catch (IOException error) {
            Toast.makeText(this, "备份失败，未覆盖原文件：" + error.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        try (InputStream input = getAssets().open(assetPath)) {
            SampleFileWriter.write(tab.file, input, true);
            String source = FileUtils.readFileToString(tab.file, "UTF-8");
            tab.editor.setInitialText(source);
            tab.savedText = source;
            tab.dirtyMarkerShown = false;
            tab.editor.markTextAsSaved(source);
            refreshTabs();
            toast("已恢复最新版；原文件已备份");
        } catch (IOException error) {
            Toast.makeText(this, "重置失败：" + error.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void selectTextSize() {
        String[] sizes = {"12", "14", "15", "16", "18", "20", "22"};
        darkDialog().setTitle("字体大小").setItems(sizes, (dialog, which) -> {
            float size = Float.parseFloat(sizes[which]);
            for (EditorTab tab : mTabs) tab.editor.setTextSizeSp(size);
            editorPreferences().edit().putFloat(PREF_TEXT_SIZE, size).apply();
        }).show();
    }

    private void selectTheme() {
        AppThemeRepository repository = AppThemeRepository.get(this);
        String[] modes = {"跟随系统", "浅色", "深色"};
        darkDialog().setTitle("界面主题").setSingleChoiceItems(modes,
                repository.getThemeMode(), (dialog, which) -> {
                    repository.setThemeMode(which);
                    dialog.dismiss();
                }).show();
    }

    private void showDesigner() {
        EditorTab tab = mActiveTab;
        if (openAndroidLayout(tab)) return;
        if (tab == null) return;
        tab.editor.withSnapshot(() -> {
            if (mActiveTab == tab && !isFinishing() && !isDestroyed()) previewLayout(expandedText(tab));
        });
    }

    private void previewLayout(String source) {
        String xml = extractUiLayout(source);
        if (xml == null) {
            toast("没有找到 ui.layout(...) 或 setViewFromXml(...) 布局");
            return;
        }
        try {
            DynamicLayoutInflater inflater = new DynamicLayoutInflater(
                    new ResourceParser(new com.stardust.autojs.core.ui.inflater.util.Drawables()));
            inflater.setContext(this);
            View preview = inflater.inflate(xml);
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(mPalette.windowBackground);
            LinearLayout bar = new LinearLayout(this);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding(dp(12), 0, dp(6), 0);
            bar.setBackgroundColor(mPalette.editorToolbar);
            TextView title = text("设计预览 · " + mActiveTab.file.getName() + "（点此关闭）", 15f, mPalette.textPrimary);
            bar.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1f));
            root.addView(bar);
            FrameLayout stage = new FrameLayout(this);
            stage.setPadding(dp(8), dp(8), dp(8), dp(8));
            stage.addView(preview, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(stage, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            Dialog dialog = new Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar);
            dialog.setContentView(root);
            title.setOnClickListener(v -> dialog.dismiss());
            dialog.show();
            Window window = dialog.getWindow();
            if (window != null) window.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        } catch (Exception error) {
            darkDialog().setTitle("设计预览失败")
                    .setMessage(error.getMessage()).setPositiveButton("确定", null).show();
        }
    }

    private String extractUiLayout(String source) {
        int uiLayoutCall = source.indexOf("ui.layout");
        int xmlViewCall = source.indexOf("setViewFromXml");
        int call;
        if (uiLayoutCall < 0) call = xmlViewCall;
        else if (xmlViewCall < 0) call = uiLayoutCall;
        else call = Math.min(uiLayoutCall, xmlViewCall);
        if (call < 0) return null;
        int start = source.indexOf('<', call);
        if (start < 0) return null;
        int closeCall = source.indexOf(");", start);
        if (closeCall < 0) closeCall = source.length();
        int end = source.lastIndexOf('>', closeCall);
        return end <= start ? null : source.substring(start, end + 1);
    }

    private void toggleLogPanel() {
        if (mLogPanel.getVisibility() == View.VISIBLE) hideLogPanel(); else showLogPanel();
    }

    private void setTabBarEnabled(boolean enabled) {
        if (mTabBar == null) return;
        for (int i = 0; i < mTabBar.getChildCount(); i++) {
            View child = mTabBar.getChildAt(i);
            child.setEnabled(enabled);
            child.setClickable(enabled);
            child.setFocusable(enabled);
        }
    }

    private void showLogPanel() {
        if (mLogPanel.getVisibility() == View.VISIBLE) {
            refreshLogHostState();
            return;
        }
        mLogExpanded = false;
        updateLogPreviewHeight();
        mShortcutBar.setVisibility(View.GONE);
        mLogPanel.setVisibility(View.VISIBLE);
        updateLogToolState(true);
        updateLogExpandAction();
        refreshLogHostState();
        // 隐藏期间只累积缓冲；打开时把待刷新行合并进来并一次性排版，原先在底部才贴底。
        if (mUnifiedLogActive) {
            if (mUnifiedLogSnapshotPending) renderUnifiedLogSnapshot(mUnifiedLogFollowOnOpen);
            else flushUnifiedLogOnShow(mUnifiedLogFollowOnOpen);
        }
        if (mEditorShield.getParent() == null && mEditorContainer != null) {
            mEditorContainer.addView(mEditorShield, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        setTabBarEnabled(false);
    }

    private void updateLogPreviewHeight() {
        int workspaceHeight = mMainLayout.getHeight();
        int fixedHeight = mToolRow.getHeight() + mTabRow.getHeight();
        if (mDebugBar.getVisibility() == View.VISIBLE) fixedHeight += dp(42);
        if (mFunctionsPanel.getVisibility() == View.VISIBLE) fixedHeight += dp(220);
        // Preserve room for log controls and output in landscape and when the IME reduces the viewport.
        int previewHeight = workspaceHeight == 0 ? dp(135)
                : Math.min(dp(135), Math.max(0, workspaceHeight - fixedHeight - dp(112)));
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) mEditorContainer.getLayoutParams();
        if (params.height == previewHeight && params.weight == 0f) return;
        params.height = previewHeight;
        params.weight = 0f;
        mEditorContainer.setLayoutParams(params);
    }

    private void hideLogPanel() {
        mLogExpanded = false;
        if (mUnifiedLogActive) mUnifiedLogFollowOnOpen = followsLatestUnifiedLog();
        if (mEditorShield.getParent() instanceof ViewGroup) {
            ((ViewGroup) mEditorShield.getParent()).removeView(mEditorShield);
        }
        setTabBarEnabled(true);
        mLogPanel.setVisibility(View.GONE);
        LinearLayout.LayoutParams editorParams = (LinearLayout.LayoutParams) mEditorContainer.getLayoutParams();
        editorParams.height = 0;
        editorParams.weight = 1f;
        mEditorContainer.setLayoutParams(editorParams);
        mEditorContainer.setVisibility(View.VISIBLE);
        mShortcutBar.setVisibility(View.VISIBLE);
        updateLogToolState(false);
    }

    private void updateLogToolState(boolean showing) {
        setToolSelected(mLogTool, showing);
        mLogTool.setSelected(showing);
        mLogTool.setTooltipText(showing ? "收起日志" : "打开日志");
        ViewCompat.setStateDescription(mLogTool, showing ? "已展开" : "已收起");
    }

    private void setToolSelected(View tool, boolean selected) {
        if (tool == null) return;
        if (!selected) {
            tool.setBackgroundColor(Color.TRANSPARENT);
            return;
        }
        GradientDrawable background = new GradientDrawable();
        background.setColor(mPalette.editorTabActive);
        background.setCornerRadius(dp(22));
        tool.setBackground(background);
    }

    private void toggleLogExpanded() {
        boolean follow = mUnifiedLogActive && followsLatestUnifiedLog();
        mLogExpanded = !mLogExpanded;
        updateLogExpandAction();
        mEditorContainer.setVisibility(mLogExpanded ? View.GONE : View.VISIBLE);
        if (!mLogExpanded) updateLogPreviewHeight();
        if (follow) scrollUnifiedLogToBottom();
    }

    private void updateLogExpandAction() {
        mLogExpandAction.setSelected(mLogExpanded);
        mLogExpandAction.setImageResource(mLogExpanded
                ? R.drawable.ic_pro_editor_fullscreen_exit : R.drawable.ic_pro_editor_fullscreen);
        setLogActionDescription(mLogExpandAction, mLogExpanded ? "还原日志面板" : "最大化日志面板");
        styleLogIconButton(mLogExpandAction);
    }

    private boolean hasEditorExecution() {
        return mHostExecutionToken != null || mExecution != null;
    }

    private void toggleCurrentExecution() {
        refreshLogHostState();
        if (mRunSnapshotPending || mStopRequestDeadline != 0) return;
        if (hasEditorExecution()) stopCurrentExecution();
        else runCurrent();
    }

    private void updateRunActions() {
        boolean running = hasEditorExecution();
        boolean stopping = mStopRequestDeadline != 0;
        boolean enabled = !mRunSnapshotPending && !stopping && (running || mActiveTab != null);
        int icon = running ? R.drawable.ic_pro_editor_stop : R.drawable.ic_pro_editor_play;
        String detail = mRunSnapshotPending ? "正在准备脚本"
                : stopping ? "正在停止脚本" : running ? "停止当前脚本" : "运行当前脚本";

        setToolEnabled(mHostedRunTool, mActiveTab != null && !mRunSnapshotPending && !stopping);
        if (mRunTool != null) {
            String description = running || mRunSnapshotPending ? detail : "运行";
            if (!TextUtils.equals(description, mRunTool.getContentDescription())) {
                mRunTool.setContentDescription(description);
                ImageView image = (ImageView) mRunTool.getChildAt(0);
                image.setImageResource(icon);
                image.setColorFilter(running ? mPalette.danger : mPalette.iconPrimary);
                ((TextView) mRunTool.getChildAt(1)).setText(mRunSnapshotPending ? "准备" : running ? "停止" : "运行");
            }
            if (mRunTool.isEnabled() != enabled) setToolEnabled(mRunTool, enabled);
        }
        if (mLogRunAction != null && !TextUtils.equals(detail, mLogRunAction.getContentDescription())) {
            mLogRunAction.setSelected(running);
            mLogRunAction.setImageResource(icon);
            setLogActionDescription(mLogRunAction, detail);
            styleLogIconButton(mLogRunAction);
        }
        if (mLogRunAction != null && mLogRunAction.isEnabled() != enabled) {
            setToolEnabled(mLogRunAction, enabled);
        }
    }

    private void refreshLogHostState() {
        mUnifiedLogHandler.removeCallbacks(mRefreshLogHostState);
        if (mHostExecutionToken != null) {
            JSONArray tasks = HostScripts.runningNotificationTasks();
            boolean found = false;
            for (int i = 0; i < tasks.length(); i++) {
                JSONObject task = tasks.optJSONObject(i);
                if (task != null && mHostExecutionToken.equals(task.optString("token"))) {
                    found = true;
                    break;
                }
            }
            if (!found) mHostExecutionToken = null;
        }
        if (!hasEditorExecution()) {
            mStopRequestDeadline = 0;
        } else if (mStopRequestDeadline != 0 && SystemClock.uptimeMillis() >= mStopRequestDeadline) {
            mStopRequestDeadline = 0;
            toast("脚本仍在运行，可重试停止");
        }
        updateRunActions();
        if (mEditorForeground && (mHostExecutionToken != null || mStopRequestDeadline != 0)) {
            mUnifiedLogHandler.postDelayed(mRefreshLogHostState, 300);
        }
    }

    private enum RunTarget { NORMAL, HOSTED, DISPLAY }

    private void runCurrent() {
        runCurrent(RunTarget.NORMAL);
    }

    private void confirmDisplayRun() {
        EditorTab tab = mActiveTab;
        if (tab == null || mRunSnapshotPending || mStopRequestDeadline != 0) return;
        if (mDisplayLaunchPending) {
            toast("正在启动虚拟屏脚本，请稍候");
            return;
        }
        File file = tab.file;
        String type = WorkspaceScriptSource.extension(file);
        if (!"js".equals(type) && !"mjs".equals(type)) {
            toast("请打开 .js 或 .mjs 脚本后再在虚拟屏运行");
            return;
        }
        android.widget.RadioGroup screens = new android.widget.RadioGroup(this);
        screens.setOrientation(LinearLayout.HORIZONTAL);
        screens.setPadding(dp(16), 0, dp(16), 0);
        for (int slot = 1; slot <= 3; slot++) {
            android.widget.RadioButton button = new android.widget.RadioButton(this);
            button.setId(View.generateViewId());
            button.setText("屏 " + slot);
            button.setMinHeight(dp(48));
            screens.addView(button, new android.widget.RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        screens.check(screens.getChildAt(0).getId());
        darkDialog().setTitle("在虚拟屏运行「" + file.getName() + "」？")
                .setView(screens)
                .setMessage("将先保存当前修改。界面脚本在虚拟屏显示，普通脚本在后台运行。"
                        + "可从小窗顶部三点菜单或「虚拟屏 → 运行中脚本」停止。\n\n"
                        + "请只运行可信脚本。插件原生代码和直接执行的系统命令仍可能影响主屏。")
                .setNegativeButton("取消", null)
                .setPositiveButton("在虚拟屏运行", (dialog, which) -> {
                    int slot = screens.indexOfChild(screens.findViewById(screens.getCheckedRadioButtonId())) + 1;
                    if (slot > 0 && mActiveTab == tab && file.equals(tab.file) && !isFinishing() && !isDestroyed()
                            && !mDisplayLaunchPending) runCurrent(RunTarget.DISPLAY, slot);
                }).show();
    }

    private void runCurrent(RunTarget target) {
        runCurrent(target, 1);
    }

    private void runCurrent(RunTarget target, int displaySlot) {
        EditorTab tab = mActiveTab;
        if (tab == null || mRunSnapshotPending || mStopRequestDeadline != 0) return;
        if (target == RunTarget.NORMAL && openAndroidLayout(tab)) return;
        File file = tab.file;
        if (target == RunTarget.HOSTED) {
            String type = WorkspaceScriptSource.extension(file);
            if (!"js".equals(type) && !"mjs".equals(type)) {
                toast("请打开 .js 或 .mjs 界面脚本后再托管运行");
                return;
            }
        }
        mRunSnapshotPending = true;
        updateRunActions();
        tab.editor.withSnapshot(() -> {
            endRunSnapshot();
            if (tab != mActiveTab || !mTabs.contains(tab) || !file.equals(tab.file)
                    || isFinishing() || isDestroyed()) return;
            // 直接运行未修改的只读脚本，避免重写原文件和覆盖外部编辑。
            if (hasUnsavedChanges(tab) && !saveTab(tab, false)) return;
            if (target == RunTarget.NORMAL) {
                runSavedCurrent();
                return;
            }
            // Both window managers own their runs. Never replace an ordinary run/stop token.
            if (target == RunTarget.DISPLAY) launchOnDisplay(file, displaySlot);
            else ManualViewHost.launch(this, file, RunRequest.Origin.EDITOR);
        }, this::endRunSnapshot);
    }

    private void launchOnDisplay(File file, int slot) {
        mDisplayLaunchPending = true;
        Context app = getApplicationContext();
        new Thread(() -> {
            String outcome;
            try {
                outcome = EditorDisplayLaunch.run(file.getAbsolutePath(), slot,
                        args -> VirtualDisplayControl.handle(app, args));
            } catch (Exception error) {
                outcome = error.getMessage() == null ? "虚拟屏操作失败，请查看运行日志" : error.getMessage();
            }
            String feedback = outcome;
            runOnUiThread(() -> {
                mDisplayLaunchPending = false;
                if (!isFinishing() && !isDestroyed()) toast(feedback);
            });
        }, "editor-display-launch").start();
    }

    private void endRunSnapshot() {
        mRunSnapshotPending = false;
        updateRunActions();
    }

    private boolean startLocalExecution(File file) {
        AtomicBoolean stopRequested = new AtomicBoolean();
        ScriptExecution execution = Scripts.INSTANCE.runWithBroadcastSender(file, stopRequested);
        if (execution == null) return false;
        mExecution = execution;
        mLocalStopRequested = stopRequested;
        mHostExecutionToken = null;
        updateRunActions();
        return true;
    }

    private boolean runSavedCurrent() {
        EditorTab tab = mActiveTab;
        if (tab == null) return false;
        return runEditorFile(tab.file,true);
    }

    // Called only after the user has chosen “保存并运行” and the write-once export succeeded.
    boolean runStudioSavedCopy(File file) {
        return mStudio!=null && mStudio.isShowing() && file.isFile() && runEditorFile(file,false);
    }

    boolean runStudioPreview(File file, boolean hosted) {
        if (mStudio==null || !mStudio.isShowing() || !new File(getCacheDir(),"studio-preview").equals(file.getParentFile()))
            return false;
        if (hosted) {
            ManualViewHost.launch(this, file, RunRequest.Origin.EDITOR);
            return true;
        }
        return runEditorFile(file,false);
    }

    private boolean runEditorFile(File file,boolean showLogs) {
        refreshLogHostState();
        if (hasEditorExecution()) {
            toast("请先停止编辑器正在运行的脚本");
            return false;
        }
        String token = file.isFile() ? HostScripts.runScriptWithToken(this, file.getPath()) : null;
        if (token != null) {
            finishDebugSession(false);
            mHostExecutionToken = token;
            toast("已交由脚本宿主进程运行");
            if (showLogs) showLogPanel();
            return true;
        }
        // 非 flutterPoc 构建 / 宿主不可用：保持原来的 Pro 主进程路径。
        try {
            if (startLocalExecution(file)) {
                toast("脚本已启动");
                if (showLogs) showLogPanel();
                return true;
            }
            toast("脚本未能启动，请重试");
        } catch (Exception error) {
            Toast.makeText(this, "运行失败：" + error.getMessage(), Toast.LENGTH_LONG).show();
        }
        return false;
    }

    private void saveActive(boolean showToast) {
        EditorTab tab = mActiveTab;
        if (tab == null) return;
        tab.editor.withSnapshot(() -> {
            if (mTabs.contains(tab) && !isFinishing() && !isDestroyed()) saveTab(tab, showToast);
        });
    }

    private void saveActiveThen(boolean showToast, Runnable action) {
        EditorTab tab = mActiveTab;
        if (tab == null) return;
        tab.editor.withSnapshot(() -> {
            if (tab != mActiveTab || !mTabs.contains(tab) || isFinishing()) return;
            if (!hasUnsavedChanges(tab) || saveTab(tab, showToast)) action.run();
        });
    }

    private boolean saveTab(EditorTab tab, boolean showToast) {
        try {
            String source = expandedText(tab);
            if (tab.studioBase!=null) {
                NativeLayoutFiles.scriptVersion(getFilesDir(),tab.file,NativeLayoutFiles.sha(tab.studioBase),source);
            } else if (NativeLayoutFiles.accepts(tab.file)) {
                NativeLayoutFiles.apply(this,tab.file,NativeLayoutFiles.sha(tab.savedText),source);
            } else FileUtils.writeStringToFile(tab.file, source, "UTF-8");
            if (mExternalUri != null && tab.file.equals(mExternalFile) && hasUnsavedChanges(tab)) {
                ExternalEditorDocument.write(getContentResolver(), mExternalUri, source);
                mExternalDraftDirty = false;
            }
            tab.savedText = source;
            tab.studioBase = null;
            tab.dirtyMarkerShown = false;
            tab.editor.markTextAsSaved(source);
            refreshTabs();
            updateToolbarState();
            if (showToast) toast("已保存");
            return true;
        } catch (IOException | SecurityException | IllegalArgumentException error) {
            Toast.makeText(this, "保存失败：" + error.getMessage()
                    + (mExternalUri == null ? "" : "\n修改仍在编辑器中，可通过菜单「另存为…」保存副本"), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    /**
     * 另存为：task-177 去 Miuix 后改用旧的 Material 文件选择器（{@code FileChooserDialogBuilder}）
     * 选目录，再用 MaterialDialog 输入文件名；保存逻辑与原 Compose 弹窗版完全一致。
     */
    private void saveActiveAs() {
        final EditorTab tab = mActiveTab;
        if (tab == null) return;
        new com.jdkshen.aijspro.ui.filechooser.FileChooserDialogBuilder(this)
                .dir(android.os.Environment.getExternalStorageDirectory().getPath(), Pref.getScriptDirPath())
                .chooseDir()
                .singleChoice(directory -> showSaveActiveAsNameDialog(tab, directory.getPath()))
                .title("选择另存位置")
                .show();
    }

    private void showSaveActiveAsNameDialog(final EditorTab tab, final String directoryPath) {
        final File directory = new File(directoryPath);
        new MaterialDialog.Builder(this)
                .title("另存为")
                .inputType(android.text.InputType.TYPE_CLASS_TEXT)
                .alwaysCallInputCallback()
                .input("文件名（包含扩展名）", tab.file.getName(), false, (dialog, input) -> {
                    String name = input == null ? "" : input.toString().trim();
                    boolean valid = !name.isEmpty()
                            && name.equals(ExternalEditorDocument.safeName(name))
                            && !new File(directory, name).exists();
                    dialog.getActionButton(
                            com.afollestad.materialdialogs.DialogAction.POSITIVE)
                            .setEnabled(valid);
                })
                .positiveText("保存")
                .negativeText("取消")
                .onPositive((dialog, which) -> {
                    String name = dialog.getInputEditText() == null ? ""
                            : dialog.getInputEditText().getText().toString().trim();
                    if (name.isEmpty()) return;
                    saveActiveAsTo(tab, directory, name);
                })
                .show();
    }

    private void saveActiveAsTo(final EditorTab tab, final File directory, final String name) {
        tab.editor.withSnapshot(() -> {
            if (!mTabs.contains(tab) || isFinishing()) return;
            File target = new File(directory, name);
            boolean created = false;
            try {
                if (!target.createNewFile()) throw new IOException("文件已存在");
                created = true;
                String source = expandedText(tab);
                FileUtils.writeStringToFile(target, source, "UTF-8");
                if (tab.file.equals(mExternalFile)) {
                    mExternalUri = null;
                    mExternalFile = null;
                    mExternalDraftDirty = false;
                    getIntent().setData(null);
                }
                tab.file = target;
                tab.savedText = source;
                tab.studioBase = null;
                tab.dirtyMarkerShown = false;
                tab.editor.markTextAsSaved(source);
                getIntent().putExtra(EXTRA_PATH, target.getPath());
                switchWorkspace(target.getParentFile());
                mProjectRoot = findProjectRoot(target.getParentFile());
                tab.editor.setDocument(target, mWorkspaceRoot);
                refreshTabs();
                updateToolbarState();
                com.jdkshen.aijspro.model.explorer.Explorers.workspace().notifyChildrenChanged(
                        new com.jdkshen.aijspro.model.explorer.ExplorerDirPage(target.getParentFile(), null));
                toast("已另存：" + target.getPath());
            } catch (IOException error) {
                if (created) target.delete();
                toast("另存失败：" + error.getMessage());
            }
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        if (mExternalFile != null) {
            outState.putString("external_editor_path", mExternalFile.getPath());
            for (EditorTab tab : mTabs) {
                if (!tab.file.equals(mExternalFile)) continue;
                try {
                    // Keep the draft locally during recreation, without writing to the provider.
                    FileUtils.writeStringToFile(mExternalFile, expandedText(tab), "UTF-8");
                    outState.putBoolean("external_editor_dirty", hasUnsavedChanges(tab));
                } catch (IOException error) { toast("暂存修改失败：" + error.getMessage()); }
                break;
            }
        }
        super.onSaveInstanceState(outState);
    }

    private void saveAllAndFinish() {
        withAllSnapshots(new ArrayList<>(mTabs), 0, () -> {
            for (EditorTab tab : mTabs) if (hasUnsavedChanges(tab) && !saveTab(tab, false)) return;
            finish();
        });
    }

    private void withAllSnapshots(List<EditorTab> tabs, int index, Runnable action) {
        if (isFinishing() || isDestroyed()) return;
        if (index == tabs.size()) { action.run(); return; }
        EditorTab tab = tabs.get(index);
        if (!mTabs.contains(tab)) { withAllSnapshots(tabs, index + 1, action); return; }
        tab.editor.withSnapshot(() -> withAllSnapshots(tabs, index + 1, action));
    }

    private boolean hasUnsavedChanges(EditorTab tab) {
        return (mExternalDraftDirty && tab.file.equals(mExternalFile)) || !tab.savedText.equals(expandedText(tab));
    }

    private boolean hasAnyUnsavedChanges() {
        for (EditorTab tab : mTabs) if (hasUnsavedChanges(tab)) return true;
        return false;
    }

    private AceCodeEditor activeEditor() {
        return mActiveTab == null ? null : mActiveTab.editor;
    }

    private void onShortcut(String label) {
        AceCodeEditor editor = activeEditor();
        if (editor == null) return;
        if ("ƒx".equals(label)) {
            toggleFunctionsPanel();
        } else if ("群".equals(label)) {
            showSnippetMenu();
        } else if ("ESC".equals(label)) {
            mFunctionsPanel.setVisibility(View.GONE);
            View focus = getCurrentFocus();
            if (focus != null) ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(focus.getWindowToken(), 0);
        } else if ("TAB".equals(label)) {
            editor.insert("    ");
        } else if ("←".equals(label)) {
            moveCursorHorizontal(-1);
        } else if ("→".equals(label)) {
            moveCursorHorizontal(1);
        } else if ("↑".equals(label)) {
            moveCursorVertical(-1);
        } else if ("↓".equals(label)) {
            moveCursorVertical(1);
        } else if ("Home".equals(label)) {
            editor.jumpToLineStart();
        } else if ("End".equals(label)) {
            editor.jumpToLineEnd();
        } else {
            editor.insertShortcut(label);
        }
    }

    private void moveCursorHorizontal(int delta) {
        activeEditor().moveCursorHorizontal(delta);
    }

    private void moveCursorVertical(int delta) {
        activeEditor().moveCursorVertical(delta);
    }

    private void showSnippetMenu() {
        String[] names = {"function", "if", "for", "while", "try/catch", "console.log"};
        String[] snippets = {"function name() {\n    \n}", "if (condition) {\n    \n}",
                "for (let i = 0; i < length; i++) {\n    \n}", "while (condition) {\n    \n}",
                "try {\n    \n} catch (error) {\n    console.error(error);\n}", "console.log();"};
        darkDialog().setTitle("代码片段").setItems(names,
                (dialog, which) -> activeEditor().insert(snippets[which])).show();
    }

    private void toggleFunctionsPanel() {
        if (mFunctionsPanel.getVisibility() == View.VISIBLE) {
            mFunctionsPanel.setVisibility(View.GONE);
            return;
        }
        hideKeyboardForMenu();
        if (mFunctionsPanel.getChildCount() == 0) {
            FunctionsKeyboardView functions = new FunctionsKeyboardView(this);
            mFunctionsKeyboard = functions;
            functions.setEditorPalette(mPalette);
            functions.setClickCallback(new FunctionsKeyboardView.ClickCallback() {
                @Override public void onModuleLongClick(Module module) { showApiReference(module.getUrl()); }
                @Override public void onPropertyLongClick(Module module, Property property) {
                    showApiReference(TextUtils.isEmpty(property.getUrl()) ? module.getUrl() : property.getUrl());
                }
                @Override public void onPropertyClick(Module module, Property property) {
                    AceCodeEditor editor = activeEditor();
                    if (editor == null) return;
                    String value = (property.isGlobal() ? "" : module.getName() + ".") + property.getKey();
                    if (!property.isVariable()) value += "()";
                    editor.insert(value);
                    if (!property.isVariable()) editor.moveCursorHorizontal(-1);
                    mFunctionsPanel.setVisibility(View.GONE);
                }
            });
            mFunctionsPanel.addView(functions, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        mFunctionsPanel.setBackgroundColor(mPalette.surfaceSecondary);
        mFunctionsPanel.setVisibility(View.VISIBLE);
    }

    private void showApiReference(String url) {
        if (TextUtils.isEmpty(url)) return;
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (android.content.ActivityNotFoundException error) { toast("无法打开文档"); }
    }

    /**
     * 长按 TAB：首次弹一次说明（可勾选“不再提示”），随后格式化代码。
     * 与 AI.js Pro 的 "Long press TAB to format code" 行为对齐。
     */
    private void onTabLongPress() {
        AceCodeEditor editor = activeEditor();
        if (editor == null) return;
        // task-177：Miuix 提示弹窗已随源集退役，长按 TAB 说明统一用 NotAskAgainDialog。
        new NotAskAgainDialog.Builder(this, "pro_editor.tab_long_press_beautify")
                .title(R.string.text_alert)
                .content(R.string.hint_long_press_tab_beautify)
                .positiveText("确定")
                .show();
        editor.beautifyCode();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingFloatingFile != null) {
            File file = pendingFloatingFile;
            pendingFloatingFile = null;
            if (android.provider.Settings.canDrawOverlays(this)) showFloatingController(file);
            else toast("悬浮窗权限未开启");
        }
        mEditorForeground = true;
        refreshLogHostState();
        if (activeEditor() != null) activeEditor().setActive(true);
        mFileTreeDirty = true;
        AppThemeRepository repository = AppThemeRepository.get(this);
        repository.addListener(mThemeListener);
        applyThemePalette(resolvePalette());
    }

    /** Editor, console and terminal share the drawer's persisted theme choice. */
    private AppThemePalette resolvePalette() {
        return AppThemeRepository.get(this).getPalette();
    }

    @Override
    protected void onPause() {
        mEditorForeground = false;
        mUnifiedLogHandler.removeCallbacks(mRefreshLogHostState);
        saveEditorSession();
        if (activeEditor() != null) activeEditor().setActive(false);
        AppThemeRepository.get(this).removeListener(mThemeListener);
        super.onPause();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        AppThemeRepository repository = AppThemeRepository.get(this);
        repository.refreshSystemAppearance();
        applyThemePalette(resolvePalette());
    }

    private void applyThemePalette(AppThemePalette palette) {
        if (palette == null) return;
        AppThemePalette previous = mPalette;
        mPalette = palette;
        applyWindowSystemUi(palette);
        if (mDrawerLayout == null) return;

        recolorTextTree(mDrawerLayout, previous, palette);
        tintImageTree(mDrawerLayout, palette.iconPrimary);
        if (mRunTool != null && hasEditorExecution()) {
            ((ImageView) mRunTool.getChildAt(0)).setColorFilter(palette.danger);
        }
        mDrawerLayout.setBackgroundColor(palette.editorBackground);
        mDrawerLayout.setScrimColor(palette.scrim);
        if (mMainLayout != null) mMainLayout.setBackgroundColor(palette.editorBackground);
        if (mToolRow != null) mToolRow.setBackgroundColor(palette.editorToolbar);
        if (mTabRow != null) mTabRow.setBackgroundColor(palette.editorTabInactive);
        if (mWorkspaceDrawer != null) mWorkspaceDrawer.setBackgroundColor(palette.surfacePrimary);
        if (mTreeRootLabel != null) tintTreePrefix(mTreeRootLabel, 3);
        if (mDebugBar != null) mDebugBar.setBackgroundColor(palette.surfaceElevated);
        if (mLogPanel != null) mLogPanel.setBackgroundColor(palette.surfaceSecondary);
        if (mLogHeader != null) {
            mLogHeader.setBackgroundColor(palette.editorToolbar);
            styleLogLevelButton();
            for (int index = 0; index < mLogHeader.getChildCount(); index++) {
                View child = mLogHeader.getChildAt(index);
                if (child instanceof ImageView) styleLogIconButton((ImageView) child);
            }
        }
        if (mShortcutBar != null) mShortcutBar.setBackgroundColor(palette.editorToolbar);
        if (mFunctionsPanel != null) mFunctionsPanel.setBackgroundColor(palette.surfaceSecondary);
        if (mFunctionsKeyboard != null) mFunctionsKeyboard.setEditorPalette(palette);
        if (mConsoleView != null) ConsoleThemeHelper.apply(mConsoleView, palette);
        if (mUnifiedLogText != null) {
            mUnifiedLogText.setTextColor(palette.textPrimary);
            mUnifiedLogText.setHighlightColor(palette.editorSelection);
            if (previous != null && previous.isDark != palette.isDark) {
                renderUnifiedLogSnapshot(followsLatestUnifiedLog());
            }
        }

        Theme editorTheme = Theme.fromAssetsJson(this, palette.isDark
                ? "editor/theme/dark_plus.json" : "editor/theme/light_plus.json");
        if (editorTheme != null) {
            for (EditorTab tab : mTabs) tab.editor.setTheme(editorTheme);
        }
        refreshTabs();
        if (previous != palette) mFileTreeDirty = true;
        refreshVisibleFileTree();
        if (mLogPanel != null && mLogPanel.getVisibility() == View.VISIBLE) {
            setToolSelected(mLogTool, true);
        }
    }

    private void recolorTextTree(View view, AppThemePalette previous, AppThemePalette current) {
        if (view instanceof TextView && previous != null) {
            TextView textView = (TextView) view;
            int color = textView.getCurrentTextColor();
            if (color == previous.textPrimary) textView.setTextColor(current.textPrimary);
            else if (color == previous.textSecondary) textView.setTextColor(current.textSecondary);
            else if (color == previous.textDisabled) textView.setTextColor(current.textDisabled);
            else if (color == previous.iconPrimary) textView.setTextColor(current.iconPrimary);
            else if (color == previous.accent) textView.setTextColor(current.accent);
            else if (color == previous.danger) textView.setTextColor(current.danger);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                recolorTextTree(group.getChildAt(i), previous, current);
            }
        }
    }

    private void tintTreePrefix(TextView view, int length) {
        android.text.SpannableString value = new android.text.SpannableString(view.getText().toString());
        value.setSpan(new android.text.style.ForegroundColorSpan(mPalette.iconPrimary), 0,
                Math.min(length, value.length()), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        view.setText(value);
    }

    private void tintImageTree(View view, int color) {
        if (view instanceof ImageView) ((ImageView) view).setColorFilter(color);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                tintImageTree(group.getChildAt(i), color);
            }
        }
    }

    // 自定义返回：先关面板/抽屉/日志，再按是否有未保存修改弹确认；handleBackPressed 内部才调 super。
    @SuppressLint("MissingSuperCall")
    @Override
    public void onBackPressed() {
        if (closeEditorPanel()) return;
        withAllSnapshots(new ArrayList<>(mTabs), 0, this::handleBackPressed);
    }

    private boolean closeEditorPanel() {
        if (mFunctionsPanel != null && mFunctionsPanel.getVisibility() == View.VISIBLE) {
            mFunctionsPanel.setVisibility(View.GONE);
            return true;
        }
        if (mDrawerLayout != null && mDrawerLayout.isDrawerOpen(GravityCompat.START)) {
            mDrawerLayout.closeDrawer(GravityCompat.START);
            return true;
        }
        if (mLogPanel != null && mLogPanel.getVisibility() == View.VISIBLE) {
            hideLogPanel();
            return true;
        }
        AceCodeEditor editor = activeEditor();
        return editor != null && editor.closeSearch();
    }

    private void handleBackPressed() {
        if (closeEditorPanel()) return;
        if (!hasAnyUnsavedChanges()) {
            super.onBackPressed();
            return;
        }
        darkDialog().setTitle("保存工作区修改？")
                .setMessage("有文件尚未保存")
                .setNegativeButton("不保存", (dialog, which) -> finish())
                .setNeutralButton("取消", null)
                .setPositiveButton("全部保存", (dialog, which) -> saveAllAndFinish())
                .show();
    }

    @Override
    protected void onDestroy() {
        if (mStudio != null) mStudio.dismiss();
        if (mNativeLayout != null) mNativeLayout.dismiss();
        mUnifiedLogHandler.removeCallbacks(mRefreshLogHostState);
        detachUnifiedLog();
        // Activity 销毁后不再合并日志/排版，避免 Runnable 持有已销毁界面。
        cancelUnifiedLogFlush();
        if (mExecutionFinishedReceiverRegistered) {
            unregisterReceiver(mExecutionFinishedReceiver);
            mExecutionFinishedReceiverRegistered = false;
        }
        if (mDebugger != null && mExecution != null) stopLocalExecution();
        finishDebugSession(true);
        finishEditorSelectionActionMode();
        for (EditorTab tab : mTabs) tab.editor.destroy();
        super.onDestroy();
    }

    private AlertDialog.Builder darkDialog() {
        return new AlertDialog.Builder(this, mPalette.isDark
                ? AlertDialog.THEME_DEVICE_DEFAULT_DARK
                : AlertDialog.THEME_DEVICE_DEFAULT_LIGHT);
    }

    private void showAnchoredMenu(View anchor, String[] items, boolean[] hasSubmenu,
                                  MenuClickListener listener) {
        if (anchor == null || items == null || items.length == 0) return;
        hideKeyboardForMenu();
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(4), 0, dp(4));
        GradientDrawable background = new GradientDrawable();
        background.setColor(mPalette.surfaceElevated);
        background.setCornerRadius(dp(4));
        content.setBackground(background);

        boolean tabAnchor = anchor instanceof TextView && mTabs.stream().anyMatch(tab -> tab.label == anchor);
        ScrollView menuScroll = new ScrollView(this);
        menuScroll.addView(content);
        PopupWindow popup = new PopupWindow(menuScroll, dp(tabAnchor ? 244 : 196),
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(8));
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        popup.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        for (int i = 0; i < items.length; i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), 0, dp(10), 0);
            row.setBackgroundColor(Color.TRANSPARENT);
            TextView label = text(items[i], 16f, mPalette.textPrimary);
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.setSingleLine(true);
            row.addView(label, new LinearLayout.LayoutParams(0, dp(52), 1f));
            if (hasSubmenu != null && index < hasSubmenu.length && hasSubmenu[index]) {
                TextView arrow = text("›", 22f, mPalette.textSecondary);
                arrow.setGravity(Gravity.CENTER);
                row.addView(arrow, new LinearLayout.LayoutParams(dp(24), dp(52)));
            }
            row.setOnClickListener(v -> {
                popup.dismiss();
                listener.onClick(index);
            });
            content.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        }
        boolean toolbarAnchor = anchor instanceof LinearLayout
                && anchor.getContentDescription() != null;
        if (toolbarAnchor) setToolSelected(anchor, true);
        popup.setOnDismissListener(() -> {
            if (toolbarAnchor && anchor != mLogTool) setToolSelected(anchor, false);
        });
        popup.showAsDropDown(anchor, -dp(8), 0);
    }

    private void hideKeyboardForMenu() {
        View focus = getCurrentFocus();
        if (focus != null) {
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(focus.getWindowToken(), 0);
            focus.clearFocus();
        }
        if (mDrawerLayout != null) mDrawerLayout.requestFocus();
    }

    private void applyWindowSystemUi(AppThemePalette palette) {
        getWindow().setBackgroundDrawable(new ColorDrawable(palette.editorBackground));
        getWindow().setStatusBarColor(palette.statusBar);
        getWindow().setNavigationBarColor(palette.navigationBar);
        // 从「不隐藏系统栏」的干净状态起步：残留的 FULLSCREEN/IMMERSIVE 会让状态栏
        // 一直不显示（只剩黑条）——这里只调 LIGHT_* 两位，继承下去就永远修不好。
        int flags = AppThemePalette.withoutHiddenSystemBars(
                getWindow().getDecorView().getSystemUiVisibility());
        flags = palette.isDark
                ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                : flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        flags = palette.isDark
                ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                : flags | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    private EditText dialogInput(String hint) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setSingleLine(true);
        input.setTextColor(mPalette.textPrimary);
        input.setHintTextColor(mPalette.textSecondary);
        input.setHighlightColor(mPalette.editorSelection);
        return input;
    }

    private Button dialogButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(11f);
        button.setTextColor(mPalette.textPrimary);
        button.setAllCaps(false);
        button.setLayoutParams(new LinearLayout.LayoutParams(0, dp(44), 1f));
        return button;
    }

    private TextView action(String label, int widthDp, View.OnClickListener listener) {
        TextView view = text(label, 26f, mPalette.iconPrimary);
        view.setGravity(Gravity.CENTER);
        view.setOnClickListener(listener);
        view.setLayoutParams(new LinearLayout.LayoutParams(dp(widthDp), dp(56)));
        return view;
    }

    private TextView text(String value, float size, int color) {
        TextView view = new TextView(this);
        view.setText(value == null ? "" : value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private int countLines(String text) {
        int lines = 1;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') lines++;
        return lines;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int workspaceDrawerWidth(int fullWidth, int fullHeight) {
        if (fullWidth <= 0) return dp(330);
        float density = Math.max(1f, getResources().getDisplayMetrics().density);
        float widthDp = fullWidth / density;
        float fontScale = Math.max(1f, getResources().getConfiguration().fontScale);
        boolean landscape = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;

        float fraction;
        if (landscape) {
            fraction = widthDp >= 840f ? 0.48f : 0.62f;
        } else if (widthDp >= 600f) {
            fraction = 0.62f;
        } else {
            fraction = fontScale >= 1.30f ? 0.90f : 0.84f;
        }

        int maximum = dp(landscape ? 520 : 480);
        int minimum = Math.min(dp(280), fullWidth);
        int edgeSpace = Math.min(dp(56), Math.round(fullWidth * 0.16f));
        int maximumAvailable = Math.max(1, fullWidth - edgeSpace);
        int target = Math.min(Math.round(fullWidth * fraction), maximum);
        return Math.max(Math.min(minimum, maximumAvailable), Math.min(target, maximumAvailable));
    }

    private int workspaceRowHeight() {
        float fontScale = getResources().getConfiguration().fontScale;
        if (fontScale >= 1.50f) return dp(56);
        if (fontScale >= 1.20f) return dp(48);
        return dp(40);
    }

    private int workspaceHeaderHeight() {
        float fontScale = getResources().getConfiguration().fontScale;
        if (fontScale >= 1.50f) return dp(64);
        if (fontScale >= 1.20f) return dp(56);
        return dp(48);
    }

    private void updateWorkspaceDrawerSize(int fullWidth, int fullHeight) {
        if (mWorkspaceDrawer == null) return;
        int targetWidth = workspaceDrawerWidth(fullWidth, fullHeight);
        if (targetWidth == mWorkspaceDrawerWidth) return;
        mWorkspaceDrawerWidth = targetWidth;
        ViewGroup.LayoutParams rawParams = mWorkspaceDrawer.getLayoutParams();
        if (rawParams instanceof DrawerLayout.LayoutParams) {
            rawParams.width = targetWidth;
            mWorkspaceDrawer.setLayoutParams(rawParams);
            mFileTreeDirty = true;
            refreshVisibleFileTree();
        }
    }

    private File canonical(File file) {
        if (file == null) return null;
        try { return file.getCanonicalFile(); }
        catch (IOException ignored) { return file.getAbsoluteFile(); }
    }

    private boolean isWithin(File file, File root) {
        if (file == null || root == null) return false;
        String path = canonical(file).getAbsolutePath();
        String rootPath = canonical(root).getAbsolutePath();
        return path.equals(rootPath) || path.startsWith(rootPath + File.separator);
    }

    private interface NameCallback {
        void onName(String name);
    }

    private interface MenuClickListener {
        void onClick(int index);
    }

    private static final class EditorTab {
        File file;
        final AceCodeEditor editor;
        String savedText;
        String studioBase;
        boolean dirtyMarkerShown;
        boolean viewStateRestored;
        TextView label;
        TextView closeButton;
        View cell;
        View indicator;
        View dirtyMark;
        int indicatorColor;
        int surfaceColor;

        EditorTab(File file, AceCodeEditor editor, String savedText) {
            this.file = file;
            this.editor = editor;
            this.savedText = savedText;
        }
    }

}
