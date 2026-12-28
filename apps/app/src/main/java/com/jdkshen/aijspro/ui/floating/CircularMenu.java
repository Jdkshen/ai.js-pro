package com.jdkshen.aijspro.ui.floating;

import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.Toast;
import android.widget.ImageView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.graphics.Rect;
import android.graphics.Typeface;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import java.util.ArrayList;
import java.util.List;

import com.afollestad.materialdialogs.MaterialDialog;
import com.stardust.app.DialogUtils;
import com.stardust.app.OperationItemClickListener;
import com.stardust.autojs.core.record.Recorder;
import com.stardust.enhancedfloaty.FloatyService;

import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.autojs.AutoJs;
import com.jdkshen.aijspro.autojs.record.GlobalActionRecorder;
import com.jdkshen.aijspro.external.HostScripts;
import com.jdkshen.aijspro.model.explorer.ExplorerDirPage;
import com.jdkshen.aijspro.model.explorer.Explorers;
import com.jdkshen.aijspro.tool.AccessibilityServiceTool;
import com.jdkshen.aijspro.tool.RootTool;
import com.jdkshen.aijspro.ui.common.NotAskAgainDialog;
import com.jdkshen.aijspro.ui.floating.layoutinspector.LayoutBoundsFloatyWindow;
import com.jdkshen.aijspro.ui.floating.layoutinspector.LayoutInspectorDiagnostics;
import com.jdkshen.aijspro.ui.floating.layoutinspector.InspectorFloatyWindow;
import com.jdkshen.aijspro.vd.VdFloatingPreview;
import com.jdkshen.aijspro.vd.VdInspectionTarget;
import com.jdkshen.aijspro.ui.main.MainActivity;
import com.jdkshen.aijspro.ui.explorer.ExplorerView;
import com.jdkshen.aijspro.ui.editor.ProCodeEditorActivity;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;

import com.stardust.util.ClipboardUtil;
import com.stardust.view.accessibility.LayoutInspector;

import org.greenrobot.eventbus.EventBus;

/**
 * Created by Stardust on 2017/10/18.
 */

public class CircularMenu implements Recorder.OnStateChangedListener, OperationItemClickListener, FloatingMenuVisibility.Target {


    public static class StateChangeEvent {
        private int currentState;
        private int previousState;

        public StateChangeEvent(int currentState, int previousState) {
            this.currentState = currentState;
            this.previousState = previousState;
        }

        public int getCurrentState() {
            return currentState;
        }

        public int getPreviousState() {
            return previousState;
        }
    }

    public static final int STATE_CLOSED = -1;
    public static final int STATE_NORMAL = 0;
    public static final int STATE_RECORDING = 1;

    CircularMenuWindow mWindow;
    private int mState;
    private ImageView mActionViewIcon;
    private Context mContext;
    private GlobalActionRecorder mRecorder;
    private MaterialDialog mSettingsDialog;
    private MaterialDialog mTaskDialog;
    private MaterialDialog mInspectionPicker;
    private MaterialDialog mLogDialog;
    private FloatingGraphicsPanel mGraphicsPanel;
    private Runnable mCaptureHold;
    private String mRunningPackage, mRunningActivity;
    private LayoutInspector.CaptureRequest mCaptureRequest;
    private long mCaptureGeneration;
    private final boolean mInitiallyHidden;
    private boolean mClosed;
    private final FloatingRunState mRunState = new FloatingRunState();
    private MaterialDialog mScriptDialog;
    private MaterialDialog mFileActionDialog;
    private io.reactivex.disposables.Disposable mSettingsLookup;
    private boolean mSettingsLoading;

    public CircularMenu(Context context) {
        this(context, false);
    }

    CircularMenu(Context context, boolean initiallyHidden) {
        mInitiallyHidden = initiallyHidden;
        mContext = createThemedContext(context);
        initFloaty();
        setupListeners();
        mRecorder = GlobalActionRecorder.getSingleton(context);
        mRecorder.addOnStateChangedListener(this);
    }

    /**
     * 悬浮窗用的是 {@code FloatyService} 的 context，它不归 AppCompat 管，
     * 所以直接 inflate 会拿到**系统**主题（系统深色、应用浅色时，菜单会渲染成深色底 + 粉色 error 圆，
     * 2026-09-17 真机踩到）。这里按应用自己的规则（跟随系统 / 手动）把配置写进一个子 context，
     * 再套 AppTheme —— 与 {@code ThemeColorManagerCompat.applyThemeMode()} 同一条规则。
     */
    private static Context createThemedContext(Context base) {
        return FloatingUiStyle.context(base);
    }

    private void setupListeners() {
        mWindow.setOnActionViewClickListener(v -> {
            if (mState == STATE_RECORDING) {
                stopRecord();
            } else if (mWindow.isExpanded()) {
                mWindow.collapse();
            } else {
                mWindow.expand();
            }
        });
    }

    private void initFloaty() {
        mWindow = new CircularMenuWindow(mContext, new CircularMenuFloaty() {

            @Override
            public View inflateActionView(Context context, CircularMenuWindow window) {
                // 用 mContext（已按应用主题包好）而不是传进来的裸 context，否则主题属性会落到系统主题上
                View actionView = View.inflate(mContext, R.layout.circular_action_view, null);
                mActionViewIcon = actionView.findViewById(R.id.icon);
                mActionViewIcon.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setOval(0, 0, view.getWidth(), view.getHeight());
                    }
                });
                mActionViewIcon.setClipToOutline(true);
                refreshMenuPalette();
                return actionView;
            }

            @Override
            public CircularActionMenu inflateMenuItems(Context context, CircularMenuWindow window) {
                CircularActionMenu menu = (CircularActionMenu) View.inflate(mContext, R.layout.circular_action_menu, null);
                bindMenuItem(menu, R.id.floating_tasks, CircularMenu.this::showTasks);
                bindMenuItem(menu, R.id.floating_log, CircularMenu.this::showLog);
                bindMenuItem(menu, R.id.floating_graphics, CircularMenu.this::showGraphics);
                bindMenuItem(menu, R.id.layout_inspect, CircularMenu.this::inspectLayout);
                bindMenuItem(menu, R.id.floating_stop_all, CircularMenu.this::stopAllScripts);
                return menu;
            }
        });
        mWindow.setOnCloseListener(this::onWindowClosed);
        mWindow.setTemporarilyHidden(mInitiallyHidden);
        FloatyService.addWindow(mWindow);
    }

    @Override
    public void setTemporarilyHidden(boolean hidden) {
        mWindow.setTemporarilyHidden(hidden);
    }

    private void bindMenuItem(View menu, int id, Runnable action) {
        View view = menu.findViewById(id);
        if (view != null) {
            view.setOnClickListener(v -> action.run());
        }
    }

    /** Re-read the current app palette when opening; no permanent theme listener. */
    private void refreshMenuPalette() {
        AppThemePalette app = FloatingUiStyle.palette(mContext);
        int night = mContext.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (app.isDark != (night == Configuration.UI_MODE_NIGHT_YES)) {
            // Subsequent settings/inspector dialogs should use the same current mode.
            mContext = createThemedContext(mContext.getApplicationContext());
        }
        if (mActionViewIcon != null) {
            if (mState == STATE_RECORDING) {
                CircularMenuPalette colors = CircularMenuPalette.from(0xFF168BFF, app.danger, app.popupBackground);
                mActionViewIcon.setBackground(recordingBallBackground(colors.danger, colors.onError, colors.outline));
                mActionViewIcon.setImageTintList(ColorStateList.valueOf(colors.onError));
            } else {
                mActionViewIcon.setBackground(null);
                mActionViewIcon.setImageTintList(null);
            }
            applyBallIconState();
        }
    }

    private Drawable recordingBallBackground(int color, int foreground, int outline) {
        float density = mContext.getResources().getDisplayMetrics().density;
        GradientDrawable fill = new GradientDrawable();
        fill.setShape(GradientDrawable.OVAL);
        fill.setColor(color);
        if (outline != 0) fill.setStroke(Math.max(1, Math.round(density)), outline);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf((foreground & 0x00ffffff) | 0x33000000),
                fill, mask);
    }


    private void refreshRunState() {
        long now = android.os.SystemClock.elapsedRealtime();
        mRunState.update(HostScripts.runningNotificationTasks().length() > 0, now);
    }

    private Runnable holdTool() {
        Runnable release = mWindow.holdOpen();
        mWindow.collapse();
        return release;
    }

    private void showTasks() {
        if (mClosed || (mTaskDialog != null && mTaskDialog.isShowing())) return;
        Runnable release = holdTool();
        try {
            mTaskDialog = FloatingTaskPanel.show(mContext, () -> {
                mTaskDialog = null;
                release.run();
            }, this::showFileManager);
        } catch (RuntimeException error) {
            release.run();
            toolFailed("任务", error);
        }
    }

    private void showLog() {
        if (mClosed || (mLogDialog != null && mLogDialog.isShowing())) return;
        Runnable release = holdTool();
        try {
            Context themed = FloatingUiStyle.context(mContext);
            FloatingLogPanel logs = new FloatingLogPanel(themed);
            MaterialDialog dialog = FloatingUiStyle.dialogBuilder(themed).title("日志")
                    .customView(logs, false).negativeText("关闭")
                    .dismissListener(d -> {
                        logs.stop();
                        mLogDialog = null;
                        release.run();
                    })
                    .build();
            dialog.setOnShowListener(ignored -> logs.start());
            FloatingUiStyle.prepareDialog(dialog);
            FloatingUiStyle.applyDialog(dialog);
            mLogDialog = dialog;
            DialogUtils.showDialog(dialog);
        } catch (RuntimeException error) {
            mLogDialog = null;
            release.run();
            toolFailed("日志", error);
        }
    }

    private void showGraphics() {
        if (mClosed || mGraphicsPanel != null) return;
        Runnable release = holdTool();
        try {
            mGraphicsPanel = new FloatingGraphicsPanel(mContext, () -> {
                mGraphicsPanel = null;
                release.run();
            });
            mGraphicsPanel.open();
        } catch (RuntimeException error) {
            mGraphicsPanel = null;
            release.run();
            toolFailed("图色", error);
        }
    }

    private void toolFailed(String name, RuntimeException error) {
        android.util.Log.w("CircularMenu", "Cannot open floating tool " + name, error);
        Toast.makeText(mContext, "无法打开" + name, Toast.LENGTH_SHORT).show();
    }

    void showScriptList() {
        showScriptBrowser(false);
    }

    void showFileManager() {
        showScriptBrowser(true);
    }

    private void showScriptBrowser(boolean manageFiles) {
        if (mClosed || (mScriptDialog != null && mScriptDialog.isShowing())) return;
        refreshMenuPalette();
        mWindow.collapse();
        ExplorerView explorerView = new ExplorerView(mContext);
        explorerView.setFloatingPresentation();
        explorerView.setFloatingFileManager(manageFiles);
        explorerView.setFloatingActionMenuPresenter((ids, labels, title) -> {
            mFileActionDialog = showNativeActionMenu(title, ids, new int[ids.length], labels,
                    explorerView::performExplorerAction);
            return true;
        });
        explorerView.setExplorer(Explorers.workspace(), ExplorerDirPage.createRoot(Pref.getScriptDirPath()));
        LinearLayout panel = new LinearLayout(mContext);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClipToOutline(true);
        LinearLayout heading = new LinearLayout(mContext);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        int padding = FloatingUiStyle.dp(mContext, FloatingUiStyle.CONTENT_PADDING_DP);
        int compactPadding = FloatingUiStyle.dp(mContext, 8);
        heading.setPadding(padding, compactPadding, compactPadding, compactPadding);
        LinearLayout titles = new LinearLayout(mContext);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(mContext);
        title.setText(manageFiles ? R.string.text_floating_file_manager : R.string.text_run_script);
        title.setTextSize(FloatingUiStyle.TITLE_SP);
        title.setTypeface(null, Typeface.BOLD);
        titles.addView(title, new LinearLayout.LayoutParams(-1, -2));
        TextView subtitle = new TextView(mContext);
        subtitle.setText("点脚本运行，长按运行键托管界面脚本");
        subtitle.setTextSize(FloatingUiStyle.SECONDARY_SP);
        subtitle.setPadding(0, FloatingUiStyle.dp(mContext, 4), 0, 0);
        if (!manageFiles) titles.addView(subtitle, new LinearLayout.LayoutParams(-1, -2));
        heading.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton close = new ImageButton(mContext);
        close.setImageResource(R.drawable.ic_close_white_48dp);
        close.setScaleType(ImageView.ScaleType.FIT_CENTER);
        close.setContentDescription("关闭" + mContext.getString(manageFiles ? R.string.text_floating_file_manager : R.string.text_run_script));
        int touch = FloatingUiStyle.dp(mContext, FloatingUiStyle.TOUCH_TARGET_DP);
        int glyphPadding = FloatingUiStyle.dp(mContext, 12);
        close.setPadding(glyphPadding, glyphPadding, glyphPadding, glyphPadding);
        ImageButton search = new ImageButton(mContext);
        search.setImageResource(R.drawable.ic_search_white_24dp);
        search.setScaleType(ImageView.ScaleType.FIT_CENTER);
        search.setContentDescription("搜索当前目录");
        search.setPadding(glyphPadding, glyphPadding, glyphPadding, glyphPadding);
        if (manageFiles) heading.addView(search, new LinearLayout.LayoutParams(touch, touch));
        heading.addView(close, new LinearLayout.LayoutParams(touch, touch));
        panel.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout searchRow = new LinearLayout(mContext);
        searchRow.setPadding(compactPadding, 0, compactPadding, compactPadding);
        searchRow.setVisibility(View.GONE);
        EditText searchText = new EditText(mContext);
        searchText.setHint("搜索当前目录");
        searchText.setTextSize(FloatingUiStyle.BODY_SP);
        searchText.setSingleLine(true);
        searchText.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchText.setPaddingRelative(padding, 0, padding, 0);
        searchRow.addView(searchText, new LinearLayout.LayoutParams(-1, touch));
        if (manageFiles) panel.addView(searchRow, new LinearLayout.LayoutParams(-1, -2));
        panel.addView(explorerView, new LinearLayout.LayoutParams(-1,
                Math.min(FloatingUiStyle.dp(mContext, 480), Math.max(touch,
                        mContext.getResources().getDisplayMetrics().heightPixels - touch - 6 * compactPadding))));
        final MaterialDialog dialog = FloatingUiStyle.dialogBuilder(mContext).customView(panel, false).build();
        FloatingUiStyle.prepareDialog(dialog);
        if (manageFiles && dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        Runnable release = holdTool();
        mScriptDialog = dialog;
        close.setOnClickListener(view -> dialog.dismiss());
        Runnable repaint = () -> {
            AppThemePalette palette = FloatingUiStyle.palette(mContext);
            title.setTextColor(palette.textPrimary);
            subtitle.setTextColor(palette.textSecondary);
            close.setImageTintList(ColorStateList.valueOf(palette.iconPrimary));
            close.setBackground(FloatingUiStyle.actionBackground(mContext, Color.TRANSPARENT, FloatingUiStyle.ROW_RADIUS_DP));
            search.setImageTintList(ColorStateList.valueOf(search.isSelected() ? palette.accent : palette.iconPrimary));
            search.setBackground(FloatingUiStyle.actionBackground(mContext,
                    search.isSelected() ? palette.accentMuted : Color.TRANSPARENT, FloatingUiStyle.ROW_RADIUS_DP));
            searchText.setTextColor(palette.textPrimary);
            searchText.setHintTextColor(palette.textSecondary);
            searchText.setBackground(FloatingUiStyle.surface(mContext, palette.surfaceSecondary, FloatingUiStyle.ROW_RADIUS_DP));
            FloatingUiStyle.applyDialog(dialog);
        };
        if (manageFiles) {
            InputMethodManager keyboard = (InputMethodManager) mContext.getSystemService(Context.INPUT_METHOD_SERVICE);
            searchText.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                    explorerView.setFloatingQuery(text.toString());
                }
                @Override public void afterTextChanged(Editable text) { }
            });
            searchText.setOnEditorActionListener((view, actionId, event) -> {
                if (actionId != EditorInfo.IME_ACTION_SEARCH) return false;
                if (keyboard != null) keyboard.hideSoftInputFromWindow(searchText.getWindowToken(), 0);
                return true;
            });
            Runnable closeSearch = () -> {
                if (searchRow.getVisibility() != View.VISIBLE) return;
                if (keyboard != null) keyboard.hideSoftInputFromWindow(searchText.getWindowToken(), 0);
                searchText.setText("");
                searchText.clearFocus();
                searchRow.setVisibility(View.GONE);
                search.setSelected(false);
                search.setContentDescription("搜索当前目录");
                repaint.run();
            };
            explorerView.setOnFloatingSearchReset(closeSearch);
            search.setOnClickListener(view -> {
                if (searchRow.getVisibility() == View.VISIBLE) {
                    closeSearch.run();
                    return;
                }
                searchRow.setVisibility(View.VISIBLE);
                search.setSelected(true);
                search.setContentDescription("关闭搜索");
                searchText.requestFocus();
                if (keyboard != null) searchText.post(() -> {
                    if (searchText.hasFocus() && searchText.isShown()) keyboard.showSoftInput(searchText, InputMethodManager.SHOW_IMPLICIT);
                });
                repaint.run();
            });
        }
        AppThemeRepository repository = AppThemeRepository.get(mContext);
        AppThemeRepository.ThemeListener listener = colors -> repaint.run();
        ViewTreeObserver.OnGlobalLayoutListener fit = () -> fitFloatingPanel(dialog, explorerView);
        dialog.setOnShowListener(ignored -> {
            repaint.run();
            repository.addListener(listener);
            dialog.getWindow().getDecorView().getViewTreeObserver().addOnGlobalLayoutListener(fit);
        });
        dialog.setOnDismissListener(ignored -> {
            repository.removeListener(listener);
            if (dialog.getWindow() != null) dialog.getWindow().getDecorView().getViewTreeObserver().removeOnGlobalLayoutListener(fit);
            if (mScriptDialog == dialog) mScriptDialog = null;
            if (mFileActionDialog != null) { mFileActionDialog.dismiss(); mFileActionDialog = null; }
            release.run();
        });
        dialog.setOnKeyListener((ignored, code, event) -> {
            if (code == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP && explorerView.canGoBack()) {
                explorerView.goBack(); return true;
            }
            return false;
        });
        explorerView.setOnItemOperatedListener(file -> dialog.dismiss());
        explorerView.setOnItemClickListener((view, item) -> {
            if (mClosed || mScriptDialog != dialog || !dialog.isShowing()) return;
            if (manageFiles) {
                try {
                    mContext.startActivity(ProCodeEditorActivity.intent(mContext, item.toScriptFile())
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    dialog.dismiss();
                } catch (RuntimeException error) {
                    android.util.Log.w("CircularMenu", "悬浮文件管理打开失败", error);
                    Toast.makeText(mContext, "无法打开此文件，请从文件菜单选择操作", Toast.LENGTH_SHORT).show();
                }
                return;
            }
            refreshRunState();
            if (!mRunState.beginStart(android.os.SystemClock.elapsedRealtime())) return;
            boolean accepted = false;
            try {
                accepted = HostScripts.runScript(mContext, item.getPath());
                if (!accepted) {
                    mRunState.startFailed();
                    Toast.makeText(mContext, "启动失败，请查看运行日志后重试", Toast.LENGTH_SHORT).show();
                }
            } catch (RuntimeException error) {
                mRunState.startFailed();
                android.util.Log.w("CircularMenu", "悬浮菜单启动失败", error);
            } finally {
                mRunState.launchReturned(HostScripts.runningNotificationTasks().length() > 0);
                if (accepted) dialog.dismiss();
                refreshRunState();
            }
        });
        try {
            repaint.run();
            DialogUtils.showDialog(dialog);
        }
        catch (RuntimeException error) {
            if (mScriptDialog == dialog) mScriptDialog = null;
            release.run();
            toolFailed(manageFiles ? "文件管理" : "运行脚本", error);
        }
    }

    /** Size from the actual visible frame, including IME/system insets, after the heading has measured. */
    private void fitFloatingPanel(MaterialDialog dialog, View body) {
        if (dialog.getWindow() == null || !dialog.isShowing()) return;
        View decor = dialog.getWindow().getDecorView();
        Rect frame = new Rect(); decor.getWindowVisibleDisplayFrame(frame);
        int available = mContext.getResources().getDisplayMetrics().heightPixels;
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(decor);
        if (insets != null) {
            androidx.core.graphics.Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
            available -= bars.top + bars.bottom;
        }
        if (frame.height() > 0) available = Math.min(available, frame.height());
        // Measure independent chrome, not decorHeight-bodyHeight: a constrained dialog can
        // otherwise feed its clipped body height back into the next global-layout pass.
        int chrome = 0;
        if (body.getParent() instanceof LinearLayout) {
            LinearLayout panel = (LinearLayout) body.getParent();
            chrome = panel.getPaddingTop() + panel.getPaddingBottom();
            for (int i = 0; i < panel.getChildCount(); i++) {
                View child = panel.getChildAt(i);
                if (child != body && child.getVisibility() != View.GONE) chrome += child.getMeasuredHeight();
            }
        }
        chrome = Math.max(FloatingUiStyle.dp(mContext, 64), chrome);
        int naturalHeight = FloatingUiStyle.dp(mContext, 480);
        if (body instanceof ScrollView && ((ScrollView) body).getChildCount() > 0)
            naturalHeight = ((ScrollView) body).getChildAt(0).getMeasuredHeight();
        int height = Math.max(1, Math.min(Math.min(FloatingUiStyle.dp(mContext, 480), naturalHeight),
                available - chrome - FloatingUiStyle.dp(mContext, 32)));
        if (body.getLayoutParams().height != height) {
            ViewGroup.LayoutParams params = body.getLayoutParams(); params.height = height; body.setLayoutParams(params);
        }
        int visibleWidth = frame.width() > 0 ? frame.width() : mContext.getResources().getDisplayMetrics().widthPixels;
        int width = Math.max(1, Math.min(FloatingUiStyle.dp(mContext, 560), visibleWidth - FloatingUiStyle.dp(mContext, 32)));
        if (dialog.getWindow().getAttributes().width != width) dialog.getWindow().setLayout(width, -2);
    }

    void startRecord() {
        mWindow.collapse();
        if (!RootTool.isRootAvailable()) {
            DialogUtils.showDialog(new NotAskAgainDialog.Builder(mContext, "CircularMenu.root")
                    .title(R.string.text_device_not_rooted)
                    .content(R.string.prompt_device_not_rooted)
                    .neutralText(R.string.text_device_rooted)
                    .positiveText(R.string.ok)
                    .onNeutral(((dialog, which) -> mRecorder.start()))
                    .build());
        } else {
            mRecorder.start();

        }
    }

    private void setState(int state) {
        int previousState = mState;
        mState = state;
        refreshMenuPalette();
        EventBus.getDefault().post(new StateChangeEvent(mState, previousState));
    }

    private void applyBallIconState() {
        if (mActionViewIcon == null) return;
        mActionViewIcon.setImageResource(mState == STATE_RECORDING ? R.drawable.ic_ali_record :
                R.drawable.ai_js_pro_launcher);
        int padding = (int) mContext.getResources().getDimension(mState == STATE_RECORDING ?
                R.dimen.padding_circular_menu_recording : R.dimen.padding_circular_menu_normal);
        mActionViewIcon.setPadding(padding, padding, padding, padding);
    }

    private void stopRecord() {
        mRecorder.stop();
    }

    /** The current native tool panels share one presentation; archived Compose hosts are not loaded. */
    private MaterialDialog showNativeActionMenu(String title, int[] ids, int[] icons, String[] labels) {
        return showNativeActionMenu(title, ids, icons, labels, this::onOperationItemClick);
    }

    private MaterialDialog showNativeActionMenu(String title, int[] ids, int[] icons, String[] labels,
                                               java.util.function.IntConsumer onAction) {
        LinearLayout panel = new LinearLayout(mContext);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClipToOutline(true);
        LinearLayout header = new LinearLayout(mContext);
        header.setGravity(Gravity.CENTER_VERTICAL);
        int inset = FloatingUiStyle.dp(mContext, FloatingUiStyle.CONTENT_PADDING_DP);
        header.setPadding(inset, FloatingUiStyle.dp(mContext, 8), inset, FloatingUiStyle.dp(mContext, 8));
        TextView heading = new TextView(mContext);
        heading.setText(title); heading.setTextSize(FloatingUiStyle.TITLE_SP);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setMaxLines(2); heading.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton close = new ImageButton(mContext);
        close.setImageResource(R.drawable.ic_close_white_48dp);
        close.setScaleType(ImageView.ScaleType.FIT_CENTER);
        close.setContentDescription("关闭" + title);
        int touch = FloatingUiStyle.dp(mContext, FloatingUiStyle.TOUCH_TARGET_DP);
        int padding = FloatingUiStyle.dp(mContext, 12);
        close.setPadding(padding, padding, padding, padding);
        header.addView(close, new LinearLayout.LayoutParams(touch, touch));
        panel.addView(header);
        LinearLayout items = new LinearLayout(mContext);
        items.setOrientation(LinearLayout.VERTICAL);
        items.setPadding(inset / 2, 0, inset / 2, inset / 2);
        List<View> rows = new ArrayList<>();
        List<TextView> names = new ArrayList<>(), summaries = new ArrayList<>();
        List<ImageView> glyphs = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            LinearLayout row = new LinearLayout(mContext);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(inset / 2, padding, inset / 2, padding);
            row.setMinimumHeight(touch);
            ImageView icon = new ImageView(mContext);
            if (icons[i] != 0) {
                icon.setImageResource(icons[i]);
                LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(FloatingUiStyle.dp(mContext, 24), FloatingUiStyle.dp(mContext, 24));
                iconParams.setMarginEnd(padding); row.addView(icon, iconParams);
            }
            LinearLayout text = new LinearLayout(mContext); text.setOrientation(LinearLayout.VERTICAL);
            String[] lines = labels[i].split("\n", 2);
            TextView name = new TextView(mContext);
            name.setText(lines[0]); name.setTextSize(FloatingUiStyle.BODY_SP);
            name.setMaxLines(2); name.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(name);
            TextView summary = new TextView(mContext);
            summary.setTag("floating-summary-" + ids[i]);
            summary.setText(lines.length > 1 ? lines[1] : "");
            summary.setTextSize(FloatingUiStyle.SECONDARY_SP); summary.setMaxLines(3);
            summary.setEllipsize(TextUtils.TruncateAt.END);
            summary.setPadding(0, FloatingUiStyle.dp(mContext, 4), 0, 0);
            summary.setVisibility(lines.length > 1 ? View.VISIBLE : View.GONE);
            text.addView(summary);
            row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            items.addView(row, new LinearLayout.LayoutParams(-1, -2));
            rows.add(row); names.add(name); summaries.add(summary); glyphs.add(icon);
        }
        ScrollView scroll = new ScrollView(mContext); scroll.setFillViewport(false); scroll.addView(items);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1,
                Math.min(FloatingUiStyle.dp(mContext, 480), FloatingUiStyle.dp(mContext, 60 + ids.length * 72))));
        MaterialDialog dialog = FloatingUiStyle.dialogBuilder(mContext).customView(panel, false).build();
        FloatingUiStyle.prepareDialog(dialog);
        Runnable release = holdTool();
        close.setOnClickListener(view -> dialog.dismiss());
        for (int i = 0; i < ids.length; i++) {
            int id = ids[i];
            rows.get(i).setOnClickListener(view -> {
                if (id == R.id.package_name && mSettingsLoading) {
                    Toast.makeText(mContext, "正在读取当前应用，请稍候", Toast.LENGTH_SHORT).show();
                    return;
                }
                dialog.dismiss(); onAction.accept(id);
            });
        }
        Runnable repaint = () -> {
            AppThemePalette palette = FloatingUiStyle.palette(mContext);
            heading.setTextColor(palette.textPrimary);
            close.setImageTintList(ColorStateList.valueOf(palette.iconPrimary));
            close.setBackground(FloatingUiStyle.actionBackground(mContext, Color.TRANSPARENT, FloatingUiStyle.ROW_RADIUS_DP));
            for (int i = 0; i < ids.length; i++) {
                boolean danger = ids[i] == R.id.floating_menu_exit || ids[i] == R.id.delete;
                names.get(i).setTextColor(danger ? palette.danger : palette.textPrimary);
                summaries.get(i).setTextColor(palette.textSecondary);
                glyphs.get(i).setImageTintList(ColorStateList.valueOf(danger ? palette.danger : palette.accent));
                rows.get(i).setBackground(FloatingUiStyle.actionBackground(mContext, Color.TRANSPARENT, FloatingUiStyle.ROW_RADIUS_DP));
            }
            FloatingUiStyle.applyDialog(dialog);
        };
        AppThemeRepository repository = AppThemeRepository.get(mContext);
        AppThemeRepository.ThemeListener listener = colors -> repaint.run();
        ViewTreeObserver.OnGlobalLayoutListener fit = () -> fitFloatingPanel(dialog, scroll);
        dialog.setOnShowListener(ignored -> {
            repository.addListener(listener);
            dialog.getWindow().getDecorView().getViewTreeObserver().addOnGlobalLayoutListener(fit);
        });
        dialog.setOnDismissListener(ignored -> {
            repository.removeListener(listener);
            if (dialog.getWindow() != null) dialog.getWindow().getDecorView().getViewTreeObserver().removeOnGlobalLayoutListener(fit);
            if (mSettingsDialog == dialog) {
                mSettingsDialog = null;
                cancelSettingsLookup();
            }
            if (mFileActionDialog == dialog) mFileActionDialog = null;
            if (mInspectionPicker == dialog) mInspectionPicker = null;
            release.run();
        });
        try {
            repaint.run();
            DialogUtils.showDialog(dialog);
        } catch (RuntimeException error) {
            release.run();
            throw error;
        }
        return dialog;
    }

    void inspectLayout() {
        if (mClosed || mInspectionPicker != null) return;
        List<VdInspectionTarget> targets = VdFloatingPreview.inspectionTargets();
        if (targets.isEmpty()) {
            inspectTarget(null);
            return;
        }
        int[] ids = new int[targets.size() + 1];
        String[] labels = new String[ids.length];
        labels[0] = "手机主屏";
        for (int i = 1; i < ids.length; i++) {
            VdInspectionTarget target = targets.get(i - 1);
            ids[i] = i;
            labels[i] = "虚拟屏 " + target.getSlot() + "\n" + target.getWidth() + " × "
                    + target.getHeight() + "  ·  ID " + target.getDisplayId();
        }
        mInspectionPicker = showNativeActionMenu("选择分析屏幕", ids, new int[ids.length], labels, index -> {
            // Dismiss the picker before sampling the host window.
            mActionViewIcon.postOnAnimation(() -> inspectTarget(index == 0 ? null : targets.get(index - 1)));
        });
    }

    private com.stardust.autojs.core.accessibility.AccessibilityRequest.Session inspectionConsent;

    private void inspectTarget(VdInspectionTarget target) {
        if (mClosed || inspectionConsent != null) return;
        if (target == null && !AccessibilityServiceTool.isConnected(mContext)) {
            inspectionConsent = com.jdkshen.aijspro.tool.AccessibilityConsentHost.forTool(mContext,
                    "悬浮窗布局分析", () -> {
                        inspectionConsent = null;
                        if (!mClosed) captureTarget(null);
                    }, () -> inspectionConsent = null);
            return;
        }
        captureTarget(target);
    }

    private void captureTarget(VdInspectionTarget target) {
        if (target != null && !target.equals(VdFloatingPreview.inspectionTarget(target.getDisplayId()))) {
            Toast.makeText(mContext, "小窗已变化，请重新选择屏幕", Toast.LENGTH_SHORT).show();
            return;
        }
        refreshMenuPalette();
        cancelCaptureWait();
        Runnable release = holdTool();
        mCaptureHold = release;
        final long generation = ++mCaptureGeneration;
        final LayoutInspector inspector = AutoJs.getInstance().getLayoutInspector();
        LayoutInspector.CaptureAvailableListener listener = capture -> mActionViewIcon.post(() -> {
            if (mClosed || generation != mCaptureGeneration) return;
            mCaptureRequest = null;
            mCaptureHold = null;
            try {
                if (capture == null) {
                    LayoutInspectorDiagnostics.showCaptureFailure(mContext, inspector, release);
                    return;
                }
                if (target != null && !target.equals(VdFloatingPreview.inspectionTarget(target.getDisplayId()))) {
                    release.run();
                    Toast.makeText(mContext, "小窗已变化，请重新分析", Toast.LENGTH_SHORT).show();
                    return;
                }
                InspectorFloatyWindow window = new LayoutBoundsFloatyWindow(capture, target);
                window.setOnSessionClosedListener(release);
                if (!FloatyWindowManger.addWindow(mContext, window)) release.run();
            } catch (RuntimeException error) {
                release.run();
                toolFailed("节点分析", error);
            }
        });
        // The radial window does not take focus. Start sampling the app underneath
        // immediately, and only show progress if its node tree takes time to read.
        try {
            mCaptureRequest = target == null ? inspector.captureCurrentWindowRequest(listener)
                    : inspector.captureDisplayRequest(target.getDisplayId(), listener);
            if (mCaptureRequest == null) listener.onCaptureAvailable(null);
        } catch (RuntimeException error) {
            cancelCaptureWait();
            toolFailed("节点分析", error);
            return;
        }
        mActionViewIcon.postDelayed(() -> {
            if (!mClosed && generation == mCaptureGeneration && mCaptureRequest != null) {
                Toast.makeText(mContext, R.string.text_layout_inspector_is_dumping, Toast.LENGTH_SHORT).show();
            }
        }, 450);
    }

    /** Cancels the owned request before dropping its callback; an old result cannot open a window. */
    private void cancelCaptureWait() {
        ++mCaptureGeneration;
        LayoutInspector.CaptureRequest request = mCaptureRequest;
        mCaptureRequest = null;
        if (request != null) request.cancel();
        Runnable release = mCaptureHold;
        mCaptureHold = null;
        if (release != null) release.run();
    }


    void stopAllScripts() {
        mWindow.collapse();
        try { FloatingTaskPanel.stopAll(mContext); }
        catch (RuntimeException error) {
            android.util.Log.w("CircularMenu", "悬浮菜单停止失败", error);
            Toast.makeText(mContext, "停止失败，请重试", Toast.LENGTH_SHORT).show();
        }
    }


    void settings() {
        if (mClosed || (mSettingsDialog != null && mSettingsDialog.isShowing())) return;
        refreshMenuPalette();
        mWindow.collapse();
        cancelSettingsLookup();
        mSettingsLoading = true;
        mRunningPackage = null;
        mRunningActivity = AutoJs.getInstance().getInfoProvider().getLatestActivity();
        // 后两项要带上「当前包名 / 当前 Activity」的实时值，所以文案在这里拼好，两条路径共用
        int[] ids = {R.id.accessibility_service, R.id.package_name, R.id.class_name,
                R.id.open_launcher, R.id.pointer_location, R.id.floating_menu_exit};
        int[] icons = {R.drawable.ic_service_green, R.drawable.ic_ali_app, R.drawable.ic_ali_android,
                R.drawable.ic_android_eat_js, R.drawable.ic_zoom_out_map_white_24dp,
                R.drawable.ic_close_white_48dp};
        String[] labels = {mContext.getString(R.string.text_accessibility_settings) + "\n手动管理系统服务",
                "当前应用包名\n正在读取当前应用…",
                "当前 Activity\n" + (TextUtils.isEmpty(mRunningActivity) ? "暂未获取，先打开目标应用" : mRunningActivity),
                mContext.getString(R.string.text_open_main_activity),
                mContext.getString(R.string.text_pointer_location) + "\n显示触摸位置与坐标",
                mContext.getString(R.string.text_exit_floating_window)};
        mSettingsDialog = showNativeActionMenu("悬浮窗设置", ids, icons, labels);
        final MaterialDialog dialog = mSettingsDialog;
        mSettingsLookup = io.reactivex.Single.fromCallable(() ->
                        AutoJs.getInstance().getInfoProvider().getLatestPackageByUsageStatsIfGranted())
                .subscribeOn(io.reactivex.schedulers.Schedulers.io())
                .observeOn(io.reactivex.android.schedulers.AndroidSchedulers.mainThread())
                .subscribe(packageName -> {
                    if (mClosed || mSettingsDialog != dialog || !dialog.isShowing()) return;
                    mSettingsLoading = false;
                    mSettingsLookup = null;
                    mRunningPackage = packageName;
                    updateSettingsSummary(dialog, R.id.package_name,
                            TextUtils.isEmpty(packageName) ? "暂未获取，先打开目标应用" : packageName);
                }, error -> {
                    if (mClosed || mSettingsDialog != dialog || !dialog.isShowing()) return;
                    mSettingsLoading = false;
                    mSettingsLookup = null;
                    updateSettingsSummary(dialog, R.id.package_name, "读取失败，点击无障碍服务检查后重试");
                    android.util.Log.w("CircularMenu", "当前应用信息读取失败", error);
                });
    }

    private void updateSettingsSummary(MaterialDialog dialog, int id, String value) {
        View custom = dialog.getCustomView();
        TextView summary = custom == null ? null : custom.findViewWithTag("floating-summary-" + id);
        if (summary != null) summary.setText(value);
    }

    private void cancelSettingsLookup() {
        if (mSettingsLookup != null) { mSettingsLookup.dispose(); mSettingsLookup = null; }
        mSettingsLoading = false;
    }

    void enableAccessibilityService() {
        dismissSettingsDialog();
        AccessibilityServiceTool.goToAccessibilitySetting();
    }


    private void dismissSettingsDialog() {
        if (mSettingsDialog == null)
            return;
        mSettingsDialog.dismiss();
        mSettingsDialog = null;
    }

    void copyPackageName() {
        dismissSettingsDialog();
        if (TextUtils.isEmpty(mRunningPackage)) {
            Toast.makeText(mContext, "暂未获取当前包名，请先打开目标应用", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardUtil.setClip(mContext, mRunningPackage);
        Toast.makeText(mContext, R.string.text_already_copy_to_clip, Toast.LENGTH_SHORT).show();
    }

    void copyActivityName() {
        dismissSettingsDialog();
        if (TextUtils.isEmpty(mRunningActivity)) {
            Toast.makeText(mContext, "暂未获取当前 Activity，请先打开目标应用", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardUtil.setClip(mContext, mRunningActivity);
        Toast.makeText(mContext, R.string.text_already_copy_to_clip, Toast.LENGTH_SHORT).show();
    }

    void openLauncher() {
        dismissSettingsDialog();
        mContext.startActivity(new Intent(mContext, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    void togglePointerLocation() {
        dismissSettingsDialog();
        RootTool.togglePointerLocation();
    }

    public void close() {
        dismissSettingsDialog();
        try {
            mWindow.close();
        } catch (IllegalArgumentException e) {
            e.printStackTrace();
        } finally {
            onWindowClosed();
        }
    }

    private void onWindowClosed() {
        if (mClosed) return;
        mClosed = true;
        if (inspectionConsent != null) inspectionConsent.cancel();
        cancelSettingsLookup();
        if (mTaskDialog != null) { mTaskDialog.dismiss(); mTaskDialog = null; }
        if (mInspectionPicker != null) { mInspectionPicker.dismiss(); mInspectionPicker = null; }
        if (mLogDialog != null) { mLogDialog.dismiss(); mLogDialog = null; }
        if (mGraphicsPanel != null) { mGraphicsPanel.close(); mGraphicsPanel = null; }
        if (mScriptDialog != null) { mScriptDialog.dismiss(); mScriptDialog = null; }
        if (mSettingsDialog != null) { mSettingsDialog.dismiss(); mSettingsDialog = null; }
        if (mFileActionDialog != null) { mFileActionDialog.dismiss(); mFileActionDialog = null; }
        FloatyWindowManger.onCircularMenuClosed(this);
        EventBus.getDefault().post(new StateChangeEvent(STATE_CLOSED, mState));
        mState = STATE_CLOSED;
        if (mRecorder != null) mRecorder.removeOnStateChangedListener(this);
        cancelCaptureWait();
    }


    @Override
    public void onOperationItemClick(int id) {
        if (id == R.id.accessibility_service) {
            enableAccessibilityService();
        } else if (id == R.id.package_name) {
            copyPackageName();
        } else if (id == R.id.class_name) {
            copyActivityName();
        } else if (id == R.id.open_launcher) {
            openLauncher();
        } else if (id == R.id.pointer_location) {
            togglePointerLocation();
        } else if (id == R.id.floating_menu_exit) {
            close();
        }
    }


    @Override
    public void onStart() {
        setState(STATE_RECORDING);
    }

    @Override
    public void onStop() {
        setState(STATE_NORMAL);
    }

    @Override
    public void onPause() {
    }

    @Override
    public void onResume() {

    }
}
