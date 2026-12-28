package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.ClipData;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextWatcher;
import android.text.Editable;
import android.view.*;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import com.afollestad.materialdialogs.MaterialDialog;
import com.afollestad.materialdialogs.Theme;
import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.external.fileprovider.AppFileProvider;
import com.jdkshen.aijspro.ui.codegeneration.CodeGenerateDialog;
import com.jdkshen.aijspro.ui.floating.FloatyWindowManger;
import com.jdkshen.aijspro.ui.floating.FullScreenFloatyWindow;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;
import com.stardust.app.DialogUtils;
import com.stardust.enhancedfloaty.FloatyService;
import com.stardust.util.ClipboardUtil;
import com.stardust.view.accessibility.LayoutInspector;
import com.stardust.view.accessibility.NodeInfo;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;

/** Shared controls keep search, selection and snapshots consistent in both inspector views. */
public abstract class InspectorFloatyWindow extends FullScreenFloatyWindow {
    private static final int CONTEXT_MENU_WIDTH_DP = 212;
    private static final int CONTEXT_MENU_ROW_DP = 48;
    private static final int CONTEXT_MENU_PADDING_DP = 8;
    private static final int CONTEXT_MENU_GAP_DP = 3;
    private static final int CONTEXT_MENU_TAIL_DP = 8;
    private static final int MAX_OVERLAP_CHOICES = 128;
    final InspectorSession session;
    final boolean hierarchy;
    Context context;
    FrameLayout content;
    private PopupWindow menu;
    private InspectorNodeMenuSurface menuSurface;
    private TextView propertiesMenuItem;
    private TextView overlapMenuItem;
    private Point menuTapPoint;
    private int menuBodyHeight;
    private LinearLayout searchPanel;
    private View searchHeading, searchBody;
    private EditText query;
    private CheckBox matchCase;
    private TextView resultCount, selectedDetail;
    private ListView resultList;
    private final List<NodeInfo> matches;
    private int matchIndex = -1;
    private final List<Dialog> dialogs = new ArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private boolean closed;
    private Runnable onSessionClosed;
    private boolean refreshingWindows;
    protected AppThemePalette palette;
    private LayoutInspector.CaptureRequest windowsRequest;
    private long windowGeneration, searchGeneration;
    private Runnable windowTimeout;
    private Future<?> searchTask;
    private final ThreadPoolExecutor searchWorker = new ThreadPoolExecutor(1, 1, 0,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1), r -> {
                Thread thread = new Thread(r, "inspector-search"); thread.setDaemon(true); return thread;
            }, new ThreadPoolExecutor.DiscardOldestPolicy());

    final boolean isClosedForFallback() { return closed; }

    public final void setOnSessionClosedListener(Runnable listener) {
        onSessionClosed = listener;
    }

    final void notifySessionClosed() {
        Runnable listener = onSessionClosed;
        onSessionClosed = null;
        if (listener != null) listener.run();
    }

    /** Reuse this window's cancellable IO worker; never run hierarchy scans on the UI thread. */
    final Future<?> submitInspectorIo(Runnable work) {
        if (closed) return null;
        try { return io.submit(work); }
        catch (java.util.concurrent.RejectedExecutionException ignored) { return null; }
    }

    final void postInspectorUi(Runnable work) {
        main.post(() -> { if (!closed) work.run(); });
    }

    public final boolean openIsolated(Context owner) {
        return InspectorProcessBridge.open(owner, session.root, new ArrayList<>(session.windows), hierarchy, this);
    }

    InspectorFloatyWindow(NodeInfo root, boolean hierarchy) { this(new InspectorSession(root), hierarchy); }
    InspectorFloatyWindow(InspectorSession session, boolean hierarchy) {
        this.session = session; this.hierarchy = hierarchy; matches = session.matches;
    }
    abstract View createInspectorView();
    abstract void renderRoot();
    abstract void renderSelection(NodeInfo node);

    @Override protected View onCreateView(Context original) {
        context = FloatingUiStyle.context(original);
        palette = FloatingUiStyle.palette(original);
        content = new FrameLayout(context) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                    if (handleInspectorBack()) return true;
                    if (query != null && query.hasFocus()) hideKeyboard();
                    else if (searchPanel != null) hideSearch(); else close();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
        };
        content.setFocusableInTouchMode(true);
        content.addView(createInspectorView(), new FrameLayout.LayoutParams(-1, -1));
        content.requestFocus();
        return content;
    }

    boolean handleInspectorBack() { return false; }

    private void addSearchInput(LinearLayout panel) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        query = new EditText(context);
        query.setSingleLine(true);
        query.setTextSize(14);
        query.setTextColor(palette.textPrimary);
        query.setHintTextColor(palette.textSecondary);
        query.setHint("搜索节点");
        query.setContentDescription("搜索节点");
        query.setBackground(roundBackground(palette.surfaceSecondary, 12));
        query.setPadding(dp(12), 0, dp(8), 0);
        query.setText(session.query);
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                session.query = value.toString();
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        query.setOnEditorActionListener((view, action, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            if (action != EditorInfo.IME_ACTION_SEARCH && !enter) return false;
            search();
            return true;
        });
        row.addView(query, new LinearLayout.LayoutParams(0, dp(48), 1));
        row.addView(action("搜索", this::search), new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView close = action("×", this::hideSearch);
        close.setContentDescription(context.getString(R.string.host_inspector_search_close));
        row.addView(close, new LinearLayout.LayoutParams(dp(48), dp(48)));
        panel.addView(row, new LinearLayout.LayoutParams(-1, dp(48)));
    }
    @Override protected void onViewCreated(View view) {
        renderRoot();
        if (session.searchOpen && !hierarchy) showSearch();
        content.getViewTreeObserver().addOnGlobalLayoutListener(this::clampSearch);
        content.setOnApplyWindowInsetsListener((v, insets) -> {
            if (searchPanel != null) v.post(this::clampSearch);
            return insets;
        });
    }
    @Override protected WindowManager.LayoutParams onCreateWindowLayoutParams() {
        WindowManager.LayoutParams params = super.onCreateWindowLayoutParams();
        params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
        return params;
    }
    public void setSelectedNode(NodeInfo node) {
        selectionChanged(node);
        if (content != null) renderSelection(node);
    }
    final void selectionChanged(NodeInfo node) {
        session.selected = node;
        matchIndex = session.matchIndex = matches.indexOf(node);
        if (resultList != null) {
            resultCount.setText(context.getString(R.string.host_inspector_search_count, matchIndex + 1, matches.size()));
            if (resultList.getAdapter() != null) ((ArrayAdapter<?>) resultList.getAdapter()).notifyDataSetChanged();
        }
        updateSelectedDetail();
    }
    final void selectedByTouch(NodeInfo node, View anchor) {
        setSelectedNode(node);
        showMenuAt(anchor, node);
    }
    final void showNodeCardMenu(NodeInfo node, Rect screenBounds) {
        setSelectedNode(node);
        showMenu(screenBounds.centerX(), screenBounds.centerY(), new Rect(screenBounds));
    }
    private void replaceRoot(NodeInfo root, String source) {
        hideSearch();
        menuTapPoint = null;
        if (session.root != root && session.hierarchyGraph != null) {
            session.hierarchyGraph.setRoot(null, null);
        }
        session.root = root;
        session.selected = null;
        session.source = source;
        session.indexRoot();
        renderRoot();
        toast(source);
    }
    private void ensureMenu() {
        if (menu != null) return;
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(6), dp(4), dp(6), dp(4));
        propertiesMenuItem = addMenuItem(panel, "查看控件信息", FloatingUiStyle.accentText(palette), this::showProperties);
        if (!hierarchy) {
            overlapMenuItem = addMenuItem(panel, "同位置节点", palette.textPrimary, this::showOverlappingNodes);
        }
        addMenuItem(panel, hierarchy ? "在范围图中查看" : "在布局层次中查看", palette.textPrimary, this::switchView);
        addMenuItem(panel, session.target == null ? "刷新当前窗口" : "刷新虚拟屏 " + session.target.getSlot(),
                palette.textPrimary, () -> refreshWindows(true));
        if (session.target == null) addMenuItem(panel, "窗口选择", palette.textPrimary, this::showWindows);
        addMenuItem(panel, "保存布局到文件", palette.textPrimary, this::saveLayout);
        // A saved layout has no live display binding and cannot use this preview's projection.
        if (session.target == null) addMenuItem(panel, "读取布局文件", palette.textPrimary, this::showFiles);
        if (!hierarchy) addMenuItem(panel, "搜索节点", palette.textPrimary, this::showSearch);
        addMenuItem(panel, "退出布局分析", palette.danger, this::close);
        menuBodyHeight = dp(CONTEXT_MENU_ROW_DP) * panel.getChildCount() + dp(CONTEXT_MENU_PADDING_DP);
        ScrollView scroll = new ScrollView(context); scroll.setFillViewport(true); scroll.addView(panel);
        menuSurface = new InspectorNodeMenuSurface(context, palette);
        menuSurface.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        menu = new PopupWindow(menuSurface, dp(CONTEXT_MENU_WIDTH_DP), -2, true);
        menu.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT)); menu.setOutsideTouchable(true);
        menu.setAnimationStyle(R.style.FloatingToolsWindowAnimations);
        menu.setElevation(dp(6));
        menu.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        menu.setWindowLayoutType(FloatyWindowManger.getWindowType());
        if (android.os.Build.VERSION.SDK_INT >= 29) menu.setIsLaidOutInScreen(true);
    }
    private TextView addMenuItem(LinearLayout panel, String label, int color, Runnable callback) {
        TextView item = action(label, () -> { menu.dismiss(); callback.run(); });
        item.setTextColor(color);
        item.setTextSize(14);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPaddingRelative(dp(10), 0, dp(8), 0);
        panel.addView(item, new LinearLayout.LayoutParams(-1, dp(CONTEXT_MENU_ROW_DP)));
        return item;
    }
    final void showMenuBelow(View anchor) {
        menuTapPoint = null;
        int[] origin = new int[2];
        anchor.getLocationOnScreen(origin);
        int right = origin[0] + anchor.getWidth();
        int bottom = origin[1] + anchor.getHeight();
        showMenu(right - dp(CONTEXT_MENU_WIDTH_DP), bottom + dp(CONTEXT_MENU_GAP_DP), null, true);
    }
    final void showEmptyBoundsMenu(Point touch) {
        menuTapPoint = null;
        setSelectedNode(null);
        showMenu(touch.x, touch.y, null);
    }
    private void showMenu(int screenX, int screenY, Rect nodeBounds) {
        showMenu(screenX, screenY, nodeBounds, false);
    }

    private void showMenu(int screenX, int screenY, Rect nodeBounds, boolean preferBelow) {
        int[] origin = new int[2];
        content.getLocationOnScreen(origin);
        Rect visible = hierarchy ? usableScreenBounds() : new Rect();
        if (!hierarchy) {
            content.getWindowVisibleDisplayFrame(visible);
            if (!visible.intersect(origin[0], origin[1],
                    origin[0] + content.getWidth(), origin[1] + content.getHeight())) return;
        }
        visible.bottom = origin[1] + bottomAboveKeyboard(visible.bottom - origin[1], origin[1]);
        if (visible.isEmpty()) return;
        boolean pointed = nodeBounds != null && nodeBounds.intersect(visible);
        int padding = dp(CONTEXT_MENU_PADDING_DP);
        if (visible.width() > 2 * padding && visible.height() > 2 * padding) visible.inset(padding, padding);
        ensureMenu();
        int width = Math.min(dp(CONTEXT_MENU_WIDTH_DP), visible.width());
        int desiredHeight = menuBodyHeight;
        boolean showProperties = hierarchy || nodeBounds != null;
        propertiesMenuItem.setVisibility(showProperties ? View.VISIBLE : View.GONE);
        if (!showProperties) desiredHeight -= dp(CONTEXT_MENU_ROW_DP);
        if (overlapMenuItem != null) {
            boolean hasOverlaps = hasOverlappingNodes(menuTapPoint);
            overlapMenuItem.setVisibility(hasOverlaps ? View.VISIBLE : View.GONE);
            if (!hasOverlaps) desiredHeight -= dp(CONTEXT_MENU_ROW_DP);
        }
        int availableBelow = visible.bottom - Math.max(visible.top, screenY);
        int heightBudget = preferBelow && availableBelow >= dp(CONTEXT_MENU_ROW_DP + CONTEXT_MENU_PADDING_DP)
                ? availableBelow : visible.height();
        int height = Math.min(desiredHeight, heightBudget);
        int x = InspectorNodeMenuPlacement.clamp(screenX, visible.left, visible.right - width);
        int y = InspectorNodeMenuPlacement.clamp(screenY, visible.top, visible.bottom - height);
        int tailHeight = 0;
        int tailX = 0;
        boolean tailOnTop = false;
        if (pointed) {
            int targetX = InspectorNodeMenuPlacement.clamp(screenX, nodeBounds.left, nodeBounds.right - 1);
            int targetY = InspectorNodeMenuPlacement.clamp(screenY, nodeBounds.top, nodeBounds.bottom - 1);
            int preferredTail = dp(CONTEXT_MENU_TAIL_DP);
            InspectorNodeMenuPlacement placement = InspectorNodeMenuPlacement.fit(
                    visible.top, visible.bottom, nodeBounds.top, nodeBounds.bottom, targetY,
                    desiredHeight + preferredTail, dp(CONTEXT_MENU_ROW_DP) + preferredTail,
                    dp(CONTEXT_MENU_GAP_DP));
            x = InspectorNodeMenuPlacement.clamp(targetX - width / 2, visible.left, visible.right - width);
            y = placement.top;
            height = placement.height;
            tailHeight = Math.min(preferredTail, height - 1);
            tailX = targetX - x;
            tailOnTop = placement.below;
        }
        if (android.os.Build.VERSION.SDK_INT < 29) {
            x -= origin[0];
            y -= origin[1];
        }
        menu.dismiss();
        menuSurface.setTail(tailHeight, tailX, tailOnTop);
        menu.setWidth(width); menu.setHeight(height);
        menu.showAtLocation(content, Gravity.TOP | Gravity.LEFT, x, y);
    }
    private void showMenuAt(View anchor, NodeInfo node) {
        if (hierarchy) {
            Rect row = new Rect();
            if (anchor.getLocalVisibleRect(row)) {
                int[] origin = new int[2];
                anchor.getLocationOnScreen(origin);
                row.offset(origin[0], origin[1]);
                showMenu(row.centerX(), row.centerY(), row);
                return;
            }
        }
        Point touch = anchor instanceof LayoutBoundsView ? ((LayoutBoundsView) anchor).getSelectionTouch() : null;
        menuTapPoint = touch;
        Rect bounds = session.bounds(node);
        showMenu(touch == null ? bounds.centerX() : touch.x,
                touch == null ? bounds.centerY() : touch.y, bounds);
    }

    private boolean hasOverlappingNodes(Point point) {
        if (point == null) return false;
        int count = 0;
        for (NodeInfo node : session.nodes) {
            if (session.bounds(node).contains(point.x, point.y) && ++count == 2) return true;
        }
        return false;
    }

    private void showOverlappingNodes() {
        Point point = menuTapPoint;
        if (point == null) return;
        Comparator<NodeInfo> order = Comparator.<NodeInfo, Boolean>comparing(NodeInfo::getVisibleToUser).reversed()
                .thenComparing((left, right) -> Long.compareUnsigned(
                        screenArea(left.getBoundsInScreen()), screenArea(right.getBoundsInScreen())))
                .thenComparing(Comparator.comparingInt(NodeInfo::getDepth).reversed())
                .thenComparingInt(session.indices::get);
        PriorityQueue<NodeInfo> ranked = new PriorityQueue<>(MAX_OVERLAP_CHOICES, order.reversed());
        int total = 0;
        for (NodeInfo node : session.nodes) {
            if (!session.bounds(node).contains(point.x, point.y)) continue;
            total++;
            if (ranked.size() < MAX_OVERLAP_CHOICES) {
                ranked.add(node);
            } else if (order.compare(node, ranked.peek()) < 0) {
                ranked.poll();
                ranked.add(node);
            }
        }
        List<NodeInfo> choices = new ArrayList<>(ranked);
        choices.sort(order);
        if (choices.isEmpty()) return;

        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = card();
        panel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout heading = new LinearLayout(context);
        heading.addView(title("选择同位置节点"), new LinearLayout.LayoutParams(0, dp(56), 1));
        TextView close = action("×", dialog::dismiss);
        close.setContentDescription("关闭同位置节点");
        heading.addView(close);
        panel.addView(heading);
        if (total > choices.size()) {
            TextView summary = label("共 " + total + " 个，显示前 " + choices.size() + " 个", 12);
            summary.setTextColor(palette.textSecondary);
            panel.addView(summary);
        }
        ListView list = new ListView(context);
        list.setAdapter(new ArrayAdapter<NodeInfo>(context, android.R.layout.simple_list_item_1, choices) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView row = convertView instanceof TextView ? (TextView) convertView : new TextView(context);
                NodeInfo candidate = getItem(position);
                String summary = nodeSummary(candidate);
                row.setText(candidate.getVisibleToUser() ? summary : context.getString(R.string.host_inspector_invisible, summary));
                row.setTextSize(14);
                row.setTextColor(palette.textPrimary);
                row.setMinHeight(dp(64));
                row.setPadding(dp(12), dp(8), dp(12), dp(8));
                row.setBackground(FloatingUiStyle.actionBackground(context, palette.popupBackground, 12));
                return row;
            }
        });
        list.setDivider(new ColorDrawable(palette.divider));
        list.setDividerHeight(dp(1));
        list.setOnItemClickListener((parent, view, index, id) -> {
            dialog.dismiss();
            setSelectedNode(choices.get(index));
            showProperties();
        });
        int preferredHeight = Math.min(400, choices.size() * 88);
        panel.addView(list, new LinearLayout.LayoutParams(-1, dp(preferredHeight)));
        showPanelDialog(dialog, panel);
        fitDialogBody(dialog, panel, list, preferredHeight);
    }

    private static long screenArea(Rect bounds) {
        return ((long) bounds.right - bounds.left) * ((long) bounds.bottom - bounds.top);
    }

    private NodeInfo selected() { return session.selected != null ? session.selected : session.root; }
    final void switchView() {
        hideSearch();
        InspectorFloatyWindow next = hierarchy ? new LayoutBoundsFloatyWindow(session) : new LayoutHierarchyFloatyWindow(session);
        if (InspectorProcessBridge.isRendererProcess(context)
                && InspectorHostService.replaceInspectorWindow(this, next)) {
            return;
        }
        next.onSessionClosed = onSessionClosed;
        onSessionClosed = null;
        close(); FloatyService.addWindow(next);
    }
    private void showAdvancedCode() {
        Dialog dialog = new CodeGenerateDialog(context, session.root, selected()).build();
        show(dialog);
    }
    final void showProperties() {
        hideKeyboard();
        NodeInfoView properties = new NodeInfoView(context);
        LinearLayout panel = card(); panel.setOrientation(LinearLayout.VERTICAL);
        Dialog dialog = new Dialog(context); dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout heading = new LinearLayout(context);
        heading.addView(title("控件信息 · #" + session.indices.get(selected())), new LinearLayout.LayoutParams(0, dp(56), 1));
        heading.addView(action("生成动作", this::showAdvancedCode));
        TextView close = action("×", dialog::dismiss); close.setContentDescription("关闭控件信息");
        heading.addView(close); panel.addView(heading);
        panel.addView(properties, new LinearLayout.LayoutParams(-1,
                Math.max(dp(48), Math.min(dp(430), availableHeight() - dp(280)))));
        TextView preview = label("正在读取节点属性…", 12);
        preview.setTypeface(android.graphics.Typeface.MONOSPACE);
        preview.setTextColor(palette.textSecondary); preview.setMaxLines(2);
        preview.setEllipsize(android.text.TextUtils.TruncateAt.END);
        preview.setPadding(dp(12), dp(8), dp(12), dp(8));
        preview.setBackground(roundBackground(palette.surfaceSecondary, 12));
        preview.setContentDescription("定位代码预览，长按复制");
        preview.setOnLongClickListener(view -> {
            String code = properties.getSelectorPreview();
            if (code == null || code.isEmpty()) { toast("请等待属性读取并勾选定位属性"); return true; }
            ClipboardUtil.setClip(context, code); toast("已复制定位代码"); return true;
        });
        panel.addView(preview, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout footer = new LinearLayout(context); footer.setGravity(Gravity.CENTER_VERTICAL);
        TextView count = label("", 12); count.setTextColor(palette.textSecondary);
        count.setMaxLines(2);
        footer.addView(count, new LinearLayout.LayoutParams(0, dp(64), 1));
        TextView copy = pill("复制代码", palette.accent, FloatingUiStyle.onColor(palette.accent), () -> {
            String code = properties.getSelectorPreview();
            if (code == null || code.isEmpty()) { toast("请等待属性读取并勾选定位属性"); return; }
            ClipboardUtil.setClip(context, code); toast("已复制定位代码");
        });
        footer.addView(copy, new LinearLayout.LayoutParams(dp(104), dp(48))); panel.addView(footer);
        properties.setNodeInfo(selected());
        if (session.properties != null) properties.setSelectedProperties(session.properties);
        Runnable update = () -> {
            session.properties = properties.getSelectedProperties();
            count.setText(context.getString(R.string.host_inspector_properties, properties.getSelectedCount()));
            String code = properties.getSelectorPreview();
            preview.setText(code == null ? "正在读取节点属性…" : code.isEmpty() ? "勾选属性后生成定位代码" : code);
            boolean canCopy = code != null && !code.isEmpty();
            copy.setEnabled(canCopy);
            copy.setAlpha(canCopy ? 1f : 0.45f);
        };
        properties.setOnSelectionChangeListener(update); update.run();
        showPanelDialog(dialog, panel);
        fitDialogBody(dialog, panel, properties, 430);
    }
    private void showWindows() {
        refreshWindows(false);
    }

    private void refreshWindows(boolean replaceCurrent) {
        if (refreshingWindows) return;
        refreshingWindows = true; hideKeyboard();
        final long generation = ++windowGeneration;
        setCaptureOverlayVisible(false);
        windowTimeout = () -> {
            if (closed || generation != windowGeneration) return;
            if (windowsRequest != null) windowsRequest.cancel();
            finishWindowRefresh();
            toast("窗口刷新超时，已恢复分析界面，可重试");
        };
        main.postDelayed(windowTimeout, 20000);
        main.postDelayed(() -> {
            if (closed || generation != windowGeneration) return;
            LayoutInspector.WindowsAvailableListener callback = windows -> main.post(() -> {
                if (closed || generation != windowGeneration) return;
                finishWindowRefresh();
                if (windows.isEmpty()) {
                    toast("系统暂未返回可读取的窗口，请回到目标页面后重试");
                    return;
                }
                session.windows.clear(); session.windows.addAll(windows);
                if (session.target != null) {
                    selectWindow(windows.get(0));
                    return;
                }
                if (replaceCurrent && applyCurrentWindow(windows)) return;
                if (replaceCurrent) toast("当前窗口已变化，请重新选择");
                showWindowPicker();
            });
            try {
                windowsRequest = InspectorProcessBridge.refreshWindows(callback, session.target);
            } catch (RuntimeException e) {
                finishWindowRefresh();
                toast("暂时无法刷新窗口，可重试");
            }
        }, 180);
    }

    private void finishWindowRefresh() {
        ++windowGeneration;
        main.removeCallbacks(windowTimeout);
        windowTimeout = null;
        windowsRequest = null;
        refreshingWindows = false;
        setCaptureOverlayVisible(true);
    }

    private boolean applyCurrentWindow(List<LayoutInspector.CapturedWindow> windows) {
        int windowId = session.root.getWindowId();
        if (windowId < 0) return false;
        for (LayoutInspector.CapturedWindow window : windows) {
            if (window.getId() == windowId && window.getRoot() != null
                    && Objects.equals(session.root.getPackageName(), window.getRoot().getPackageName())) {
                selectWindow(window);
                return true;
            }
        }
        return false;
    }

    private void selectWindow(LayoutInspector.CapturedWindow window) {
        NodeInfo root = window.getRoot();
        replaceRoot(root, "窗口 " + window.getId() + " · " + root.getPackageName());
    }

    private void setCaptureOverlayVisible(boolean visible) {
        content.setVisibility(visible ? View.VISIBLE : View.GONE);
        onCaptureOverlayVisibilityChanged(visible);
    }

    void onCaptureOverlayVisibilityChanged(boolean visible) {}
    private void showWindowPicker() {
        final List<LayoutInspector.CapturedWindow> windows = new ArrayList<>(session.windows);
        List<String> items = new ArrayList<>();
        for (LayoutInspector.CapturedWindow window : windows) {
            NodeInfo root = window.getRoot();
            String scope = flatten(root).size() + " 个节点";
            if (root.getTruncated()) scope += " · 部分结果";
            else if (root.getChildren().isEmpty()) scope += " · 仅根节点";
            items.add(windowType(window.getType()) + " #" + window.getId()
                    + (window.getActive() ? " · 活动" : "")
                    + (window.getFocused() ? " · 输入焦点" : "") + "\n"
                    + root.getPackageName() + "\n" + scope + " · " + root.getBounds());
        }
        Dialog dialog = new Dialog(context); dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = card(); panel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout heading = new LinearLayout(context);
        heading.addView(title("选择当前窗口"), new LinearLayout.LayoutParams(0, dp(56), 1));
        TextView close = action("×", dialog::dismiss); close.setContentDescription("关闭窗口选择");
        heading.addView(close); panel.addView(heading);
        ListView list = new ListView(context);
        list.setAdapter(new ArrayAdapter<String>(context, android.R.layout.simple_list_item_1, items) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView view = (TextView) super.getView(position, convertView, parent);
                view.setTextSize(14); view.setTextColor(palette.textPrimary);
                view.setMinHeight(dp(72)); view.setPadding(dp(12), dp(12), dp(12), dp(12));
                view.setBackground(FloatingUiStyle.actionBackground(context, palette.popupBackground, 12));
                return view;
            }
        });
        list.setOnItemClickListener((p, view, index, id) -> {
            dialog.dismiss();
            selectWindow(windows.get(index));
        });
        list.setDivider(new ColorDrawable(palette.divider)); list.setDividerHeight(dp(1));
        panel.addView(list, new LinearLayout.LayoutParams(-1,
                Math.max(dp(48), Math.min(dp(360), Math.min(dp(windows.size() * 112), availableHeight() - dp(144))))));
        showPanelDialog(dialog, panel);
        fitDialogBody(dialog, panel, list, Math.min(360, windows.size() * 112));
    }

    private String windowType(int type) {
        switch (type) {
            case AccessibilityWindowInfo.TYPE_APPLICATION: return "应用窗口";
            case AccessibilityWindowInfo.TYPE_INPUT_METHOD: return "输入法窗口";
            case AccessibilityWindowInfo.TYPE_SYSTEM: return "系统窗口";
            case AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY: return "无障碍浮窗";
            case AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER: return "分屏分隔线";
            default: return "窗口";
        }
    }

    private void showSearch() {
        if (searchPanel != null) { searchPanel.bringToFront(); return; }
        session.searchOpen = true;
        searchPanel = card(); searchPanel.setOrientation(LinearLayout.VERTICAL);
        resultCount = title(context.getString(R.string.host_inspector_search)); resultCount.setMaxLines(2);
        searchHeading = resultCount;
        searchPanel.addView(searchHeading, new LinearLayout.LayoutParams(-1, dp(56)));
        addSearchInput(searchPanel);
        ScrollView bodyScroll = new ScrollView(context);
        searchBody = bodyScroll;
        searchPanel.addView(bodyScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout extras = new LinearLayout(context); extras.setOrientation(LinearLayout.VERTICAL);
        bodyScroll.addView(extras, new ScrollView.LayoutParams(-1, -2));
        LinearLayout controls = new LinearLayout(context);
        controls.setPadding(0, dp(8), 0, dp(8));
        TextView previous = pill("上一个", palette.surfaceSecondary, palette.textPrimary, () -> cycle(-1));
        TextView next = pill("下一个", palette.surfaceSecondary, palette.textPrimary, () -> cycle(1));
        for (TextView button : Arrays.asList(previous, next)) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(48), 1); p.setMargins(dp(2), 0, dp(2), 0);
            controls.addView(button, p);
        }
        extras.addView(controls);
        LinearLayout options = new LinearLayout(context); options.setGravity(Gravity.CENTER_VERTICAL);
        TextView clear = action("清除", () -> { query.setText(""); clearMatches(); setSelectedNode(null); });
        matchCase = new CheckBox(context); matchCase.setText("区分大小写"); matchCase.setTextSize(12);
        matchCase.setChecked(session.matchCase);
        matchCase.setTextColor(palette.textPrimary);
        matchCase.setButtonTintList(new android.content.res.ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{palette.accent, palette.textSecondary}));
        matchCase.setPadding(0, 0, 0, 0); matchCase.setMinHeight(dp(48));
        matchCase.setOnCheckedChangeListener((v, checked) -> { session.matchCase = checked; if (!session.query.trim().isEmpty()) search(); });
        options.addView(matchCase, new LinearLayout.LayoutParams(0, dp(48), 1));
        options.addView(clear, new LinearLayout.LayoutParams(dp(64), dp(48)));
        extras.addView(options);
        TextView hint = label("搜索文字、描述、id、类名或包名", 12); hint.setTextColor(palette.textSecondary);
        hint.setPadding(dp(4), dp(4), dp(4), dp(4));
        extras.addView(hint, new LinearLayout.LayoutParams(-1, -2));
        selectedDetail = label("未选中节点 · 拖动标题可移动面板", 12); selectedDetail.setMaxLines(3);
        selectedDetail.setTextColor(palette.textSecondary); selectedDetail.setPadding(dp(4), dp(8), dp(4), dp(8));
        extras.addView(selectedDetail, new LinearLayout.LayoutParams(-1, -2));
        resultList = new ListView(context) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                // Keep the outer panel from intercepting a list drag, preserving ListView clicks.
                int action = event.getActionMasked();
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(
                            action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL);
                }
                return super.dispatchTouchEvent(event);
            }
        };
        resultList.setDivider(new ColorDrawable(palette.divider));
        resultList.setDividerHeight(dp(1));
        resultList.setContentDescription("搜索结果，长按查看控件信息");
        resultList.setOnItemClickListener((p, v, index, id) -> selectMatch(index));
        resultList.setOnItemLongClickListener((p, v, index, id) -> { selectMatch(index); showProperties(); return true; });
        extras.addView(resultList, new LinearLayout.LayoutParams(-1, dp(168)));
        int width = Math.max(1, Math.min(dp(380), context.getResources().getDisplayMetrics().widthPixels - dp(16)));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(width, dp(408), Gravity.TOP | Gravity.LEFT);
        params.leftMargin = session.searchX < 0 ? dp(8) : (int) session.searchX;
        params.topMargin = session.searchY < 0 ? dp(88) : (int) session.searchY;
        content.addView(searchPanel, params);
        installDrag(resultCount, searchPanel);
        matchIndex = session.matchIndex;
        refreshResults(); updateSelectedDetail();
        searchPanel.post(this::clampSearch);
        content.requestFocus();
    }
    private void installDrag(View handle, View panel) {
        int slop = android.view.ViewConfiguration.get(handle.getContext()).getScaledTouchSlop();
        handle.setOnClickListener(v -> hideKeyboard());
        handle.setOnTouchListener(new View.OnTouchListener() {
            boolean dragging;
            float downX, downY, startX, startY;
            @Override public boolean onTouch(View view, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    dragging = false;
                    downX = event.getRawX(); downY = event.getRawY(); startX = panel.getX(); startY = panel.getY(); return true;
                }
                float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                if (dx * dx + dy * dy > slop * slop) dragging = true;
                if (event.getActionMasked() == MotionEvent.ACTION_MOVE && dragging) {
                    panel.setX(startX + dx);
                    panel.setY(startY + dy);
                    clampSearch(true);
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP && !dragging) {
                    view.performClick();
                }
                return true;
            }
        });
    }
    private void search() {
        if (searchPanel == null) return;
        hideKeyboard();
        final long generation = ++searchGeneration;
        if (searchTask != null) searchTask.cancel(true);
        searchWorker.getQueue().clear();
        final String value = query.getText().toString();
        final boolean caseSensitive = matchCase.isChecked();
        final List<NodeInfo> nodes = new ArrayList<>(session.nodes);
        matches.clear(); matchIndex = session.matchIndex = -1; refreshResults();
        if (value.trim().isEmpty()) { setSelectedNode(null); return; }
        resultCount.setText(R.string.host_inspector_search_running);
        searchTask = searchWorker.submit(() -> {
            List<NodeInfo> found = new ArrayList<>();
            for (NodeInfo node : nodes) {
                if (Thread.currentThread().isInterrupted()) return;
                if (NodeSelectorCode.matches(value, caseSensitive, node.getText(), node.getDesc(), node.getId(),
                        node.getFullId(), node.getClassName(), node.getPackageName())) found.add(node);
            }
            main.post(() -> {
                if (closed || searchPanel == null || generation != searchGeneration) return;
                matches.addAll(found); refreshResults();
                if (matches.isEmpty()) { setSelectedNode(null); resultCount.setText(R.string.host_inspector_search_none); }
                else selectMatch(0);
                searchPanel.post(this::clampSearch);
            });
        });
    }
    private void refreshResults() {
        if (resultList == null) return;
        resultList.setAdapter(resultAdapter());
        resultList.setVisibility(matches.isEmpty() ? View.GONE : View.VISIBLE);
        resultCount.setText(context.getString(R.string.host_inspector_search_count, matchIndex + 1, matches.size()));
    }
    private String nodeSummary(NodeInfo node) {
        return "#" + session.indices.get(node) + " " + shortText(node.getClassName())
                + "\nid: " + shortText(node.getId()) + "  text: " + shortText(node.getText())
                + (node.getDesc() == null || node.getDesc().isEmpty() ? "" : "\ndesc: " + shortText(node.getDesc()));
    }
    private void updateSelectedDetail() {
        if (selectedDetail != null) selectedDetail.setText(session.selected == null ?
                "未选中节点 · 拖动标题可移动面板" : nodeSummary(session.selected));
    }
    private void clampSearch() { clampSearch(false); }

    private void clampSearch(boolean rememberDrag) {
        if (searchPanel == null || content.getWidth() == 0 || content.getHeight() == 0) return;
        Rect visible = new Rect(); content.getWindowVisibleDisplayFrame(visible);
        int[] location = new int[2]; content.getLocationOnScreen(location);
        int left = Math.max(0, visible.left - location[0]);
        int right = Math.min(content.getWidth(), visible.right - location[0]);
        if (right <= left) { left = 0; right = content.getWidth(); }
        int top = Math.max(0, visible.top - location[1]);
        int bottom = Math.min(content.getHeight(), visible.bottom - location[1]);
        if (bottom <= top) { top = 0; bottom = content.getHeight(); }
        bottom = Math.max(top + 1, bottomAboveKeyboard(bottom, location[1]));
        int gap = dp(8);
        InspectorSearchLayout layout = InspectorSearchLayout.fit(top, bottom, top, gap,
                dp(64), dp(matches.isEmpty() ? 408 : 536), dp(184));
        searchHeading.setVisibility(layout.compact ? View.GONE : View.VISIBLE);
        searchBody.setVisibility(layout.compact ? View.GONE : View.VISIBLE);
        int width = Math.max(1, Math.min(dp(380), right - left - 2 * gap));
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) searchPanel.getLayoutParams();
        if (p.height != layout.height || p.width != width) {
            p.height = layout.height;
            p.width = width;
            searchPanel.setLayoutParams(p);
        }
        float x = rememberDrag ? searchPanel.getX() : session.searchX < 0 ? left + gap : session.searchX;
        float y = rememberDrag ? searchPanel.getY() : session.searchY < 0 ? dp(88) : session.searchY;
        searchPanel.setX(Math.max(left, Math.min(right - width, x)));
        searchPanel.setY(layout.clampY(y));
        if (rememberDrag) {
            session.searchX = searchPanel.getX(); session.searchY = searchPanel.getY();
        }
    }

    private int bottomAboveKeyboard(int visibleBottom, int windowY) {
        if (android.os.Build.VERSION.SDK_INT < 30 || content.getDisplay() == null) return visibleBottom;
        WindowInsets insets = content.getRootWindowInsets();
        if (insets == null || !insets.isVisible(WindowInsets.Type.ime())) return visibleBottom;
        int imeHeight = insets.getInsets(WindowInsets.Type.ime()).bottom;
        if (imeHeight == 0) return visibleBottom;
        android.graphics.Point displaySize = new android.graphics.Point();
        content.getDisplay().getRealSize(displaySize);
        return Math.min(visibleBottom, displaySize.y - imeHeight - windowY);
    }
    private ArrayAdapter<NodeInfo> resultAdapter() {
        return new ArrayAdapter<NodeInfo>(context, android.R.layout.simple_list_item_1, matches) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView view = convertView instanceof TextView ? (TextView) convertView : new TextView(context);
                view.setText(nodeSummary(getItem(position)));
                view.setTextSize(12); view.setTextColor(palette.textPrimary);
                view.setMinHeight(dp(64)); view.setPadding(dp(12), dp(10), dp(12), dp(10));
                view.setBackground(FloatingUiStyle.rounded(context,
                        position == matchIndex ? palette.accentMuted : palette.popupBackground, 12));
                return view;
            }
        };
    }
    private void clearMatches() {
        ++searchGeneration;
        if (searchTask != null) searchTask.cancel(true);
        searchWorker.getQueue().clear();
        matches.clear(); matchIndex = session.matchIndex = -1;
        refreshResults(); clampSearch();
    }
    private void cycle(int offset) {
        if (matches.isEmpty()) { search(); return; }
        selectMatch((matchIndex + offset + matches.size()) % matches.size());
    }
    private void selectMatch(int index) {
        matchIndex = session.matchIndex = index; setSelectedNode(matches.get(index));
        resultCount.setText(context.getString(R.string.host_inspector_search_count, index + 1, matches.size()));
        ((ArrayAdapter<?>) resultList.getAdapter()).notifyDataSetChanged();
        resultList.smoothScrollToPosition(index);
    }
    private void hideKeyboard() {
        InputMethodManager manager = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager != null && content != null) manager.hideSoftInputFromWindow(content.getWindowToken(), 0);
        if (query != null) query.clearFocus();
        if (content != null) content.requestFocus();
    }
    private void hideSearch() {
        ++searchGeneration;
        if (searchTask != null) searchTask.cancel(true);
        if (searchPanel == null) return;
        hideKeyboard(); content.removeView(searchPanel); searchPanel = null; session.searchOpen = false;
        query = null; searchHeading = null; searchBody = null;
        matchCase = null; selectedDetail = null; resultCount = null; resultList = null;
    }
    private File directory() {
        File external = context.getExternalFilesDir(null);
        return new File(external != null ? external : context.getFilesDir(), "layouts");
    }
    private void saveLayout() {
        NodeInfo snapshot = session.root;
        File directory = directory();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date());
        File file = new File(directory, "layout-" + stamp + ".json");
        toast("正在保存布局…");
        io.execute(() -> {
            try {
                if (!directory.isDirectory() && !directory.mkdirs()) throw new java.io.IOException("无法创建布局目录");
                LayoutSnapshot.save(file, snapshot);
                main.post(() -> { if (!closed) toast("布局已保存：" + file.getName()); });
            } catch (Exception e) { error("保存失败", e); }
        });
    }
    private void showFiles() {
        io.execute(() -> {
            File[] files = directory().listFiles((dir, name) -> name.endsWith(".json"));
            if (files == null) files = new File[0];
            Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            final File[] entries = files;
            main.post(() -> { if (!closed) showFilePicker(entries); });
        });
    }
    private void showFilePicker(File[] entries) {
        hideKeyboard();
        Dialog dialog = new Dialog(context); dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = card(); panel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout heading = new LinearLayout(context);
        heading.addView(title("读取布局文件"), new LinearLayout.LayoutParams(0, dp(56), 1));
        TextView close = action("×", dialog::dismiss); close.setContentDescription("关闭布局文件");
        heading.addView(close); panel.addView(heading);
        ListView fileList = null;
        if (entries.length == 0) {
            TextView empty = label("暂无布局快照\n可以保存当前布局，或输入已有文件的路径。", 14);
            empty.setTextColor(palette.textSecondary); empty.setPadding(dp(8), dp(16), dp(8), dp(16));
            panel.addView(empty, new LinearLayout.LayoutParams(-1, -2));
        } else {
            ListView list = new ListView(context);
            fileList = list;
            list.setAdapter(new ArrayAdapter<File>(context, android.R.layout.simple_list_item_1, entries) {
                @Override public View getView(int position, View convertView, ViewGroup parent) {
                    File file = getItem(position);
                    LinearLayout row = new LinearLayout(context); row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(0, dp(4), 0, dp(4));
                    TextView name = label(file.getName() + "\n" + (file.length() / 1024) + " KB", 14);
                    name.setMinHeight(dp(64));
                    name.setOnClickListener(v -> { dialog.dismiss(); loadLayout(file); });
                    name.setOnLongClickListener(v -> { ClipboardUtil.setClip(context, file.getAbsolutePath()); toast("已复制文件路径"); return true; });
                    row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                    row.addView(pill("分享", palette.surfaceSecondary, palette.textPrimary, () -> shareLayout(file)),
                            new LinearLayout.LayoutParams(dp(64), dp(48)));
                    return row;
                }
            });
            list.setDivider(new ColorDrawable(palette.divider)); list.setDividerHeight(dp(1));
            panel.addView(list, new LinearLayout.LayoutParams(-1,
                    Math.max(dp(48), Math.min(dp(360), Math.min(dp(entries.length * 80), availableHeight() - dp(192))))));
        }
        TextView hint = label("点击读取 · 长按名称复制路径", 12); hint.setTextColor(palette.textSecondary);
        panel.addView(hint, new LinearLayout.LayoutParams(-1, dp(40)));
        LinearLayout footer = new LinearLayout(context);
        footer.addView(action("输入路径", () -> { dialog.dismiss(); show(new MaterialDialog.Builder(context)
                .theme(palette.isDark ? Theme.DARK : Theme.LIGHT).backgroundColor(palette.popupBackground)
                .titleColor(palette.textPrimary).contentColor(palette.textSecondary)
                .positiveColor(FloatingUiStyle.accentText(palette)).negativeColor(FloatingUiStyle.accentText(palette))
                .title("读取布局 JSON").input("文件绝对路径", directory().getAbsolutePath() + "/", false,
                        (d, input) -> loadLayout(new File(input.toString()))).negativeText("取消").build()); }),
                new LinearLayout.LayoutParams(0, dp(48), 1));
        footer.addView(action("复制目录", () -> { ClipboardUtil.setClip(context, directory().getAbsolutePath()); toast("已复制布局目录"); }),
                new LinearLayout.LayoutParams(0, dp(48), 1));
        panel.addView(footer);
        showPanelDialog(dialog, panel);
        if (fileList != null) fitDialogBody(dialog, panel, fileList, Math.min(360, entries.length * 80));
    }
    /** The outer viewport keeps close/copy actions reachable on tiny displays and large fonts. */
    private void showPanelDialog(Dialog dialog, LinearLayout panel) {
        androidx.core.widget.NestedScrollView viewport = new androidx.core.widget.NestedScrollView(context);
        viewport.setFillViewport(false);
        panel.setElevation(0);
        viewport.addView(panel, new FrameLayout.LayoutParams(-1, -2));
        dialog.setContentView(viewport);
        Window window = dialog.getWindow();
        if (window == null) return;
        // The card provides the entire visible surface, including the first animation frame.
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        int width = Math.min(dp(420), usableScreenBounds().width() - dp(24));
        if (width > 0) window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        showOverlayDialog(dialog);
    }
    private void fitDialogBody(Dialog dialog, LinearLayout panel, View body, int preferredDp) {
        Runnable fit = () -> {
            if (!dialog.isShowing()) return;
            int chrome = panel.getPaddingTop() + panel.getPaddingBottom();
            for (int i = 0; i < panel.getChildCount(); i++) {
                View child = panel.getChildAt(i);
                if (child != body && child.getVisibility() != View.GONE) chrome += child.getMeasuredHeight();
            }
            // Recompute after the IME finishes closing; the first frame may still be very short.
            Rect viewport = new Rect();
            dialog.getWindow().getDecorView().getWindowVisibleDisplayFrame(viewport);
            int visibleHeight = viewport.isEmpty() ? availableHeight() : viewport.height();
            int height = Math.max(dp(48), Math.min(dp(preferredDp), visibleHeight - dp(32) - chrome));
            ViewGroup.LayoutParams params = body.getLayoutParams();
            if (params.height != height) { params.height = height; body.setLayoutParams(params); }
        };
        ViewTreeObserver.OnGlobalLayoutListener listener = fit::run;
        panel.getViewTreeObserver().addOnGlobalLayoutListener(listener);
        dialog.setOnDismissListener(ignored -> {
            ViewTreeObserver observer = panel.getViewTreeObserver();
            if (observer.isAlive()) observer.removeOnGlobalLayoutListener(listener);
        });
        panel.post(fit);
    }
    private void shareLayout(File file) {
        try {
            Uri uri = AppFileProvider.getUriForFile(context, file);
            Intent intent = new Intent(Intent.ACTION_SEND).setType("application/json")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.setClipData(ClipData.newRawUri(file.getName(), uri));
            context.startActivity(Intent.createChooser(intent, "分享布局文件").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            // The full-screen inspection overlay must not cover Android's share targets.
            close();
        } catch (Exception error) { error("分享失败", error); }
    }
    private void loadLayout(File file) {
        toast("正在读取布局…");
        io.execute(() -> {
            try {
                NodeInfo root = LayoutSnapshot.load(file);
                main.post(() -> { if (!closed) replaceRoot(root, "文件快照 · " + file.getName()); });
            } catch (Exception e) { error("读取失败", e); }
        });
    }
    private void error(String message, Exception error) {
        android.util.Log.w("LayoutInspector", message, error);
        main.post(() -> { if (!closed) toast(message + "：" + error.getMessage()); });
    }
    private void show(Dialog dialog) {
        FloatingUiStyle.applyDialog(dialog);
        showOverlayDialog(dialog);
    }

    private void showOverlayDialog(Dialog dialog) {
        if (dialog.getWindow() != null) dialog.getWindow().setType(FloatyWindowManger.getWindowType());
        dialogs.removeIf(existing -> !existing.isShowing());
        dialogs.add(dialog);
        FloatingUiStyle.prepareDialog(dialog);
        // Dialog controllers may own onDismiss for worker cancellation; do not replace it.
        DialogUtils.showDialog(dialog);
    }
    @Override public void close() {
        if (closed) return;
        closed = true; ++windowGeneration; ++searchGeneration;
        if (windowsRequest != null) windowsRequest.cancel();
        windowsRequest = null;
        if (windowTimeout != null) main.removeCallbacks(windowTimeout);
        searchWorker.shutdownNow();
        if (menu != null) menu.dismiss();
        for (Dialog dialog : new ArrayList<>(dialogs)) dialog.dismiss();
        if (content != null) hideSearch();
        io.shutdownNow();
        main.removeCallbacksAndMessages(null);
        try { super.close(); }
        finally {
            notifySessionClosed();
            InspectorHostService.onInspectorWindowClosed(this);
        }
    }
    private LinearLayout card() {
        LinearLayout panel = new LinearLayout(context);
        panel.setBackground(FloatingUiStyle.inspectorPanel(context, FloatingUiStyle.INSPECTOR_PANEL_RADIUS_DP));
        panel.setElevation(dp(6));
        panel.setPadding(dp(FloatingUiStyle.CONTENT_PADDING_DP), dp(8), dp(FloatingUiStyle.CONTENT_PADDING_DP), dp(8));
        panel.setClipToOutline(true);
        return panel;
    }
    private TextView label(String text, int size) {
        TextView label = new TextView(context); label.setText(text); label.setTextColor(palette.textPrimary);
        label.setTextSize(size); label.setGravity(Gravity.CENTER_VERTICAL); label.setPadding(dp(6), 0, dp(6), 0); return label;
    }
    private TextView title(String text) {
        TextView title = label(text, FloatingUiStyle.TITLE_SP); title.setTypeface(null, android.graphics.Typeface.BOLD); return title;
    }
    private TextView action(String text, Runnable callback) {
        TextView button = label(text, FloatingUiStyle.BODY_SP); button.setTextColor(FloatingUiStyle.accentText(palette));
        button.setSingleLine(true); button.setEllipsize(android.text.TextUtils.TruncateAt.END);
        button.setGravity(Gravity.CENTER); button.setMinWidth(dp(FloatingUiStyle.TOUCH_TARGET_DP));
        button.setMinHeight(dp(FloatingUiStyle.TOUCH_TARGET_DP));
        button.setBackground(FloatingUiStyle.actionBackground(context, Color.TRANSPARENT, 12));
        button.setContentDescription(text); button.setOnClickListener(v -> callback.run()); return button;
    }
    private GradientDrawable roundBackground(int color, int radius) {
        return FloatingUiStyle.rounded(context, color, radius);
    }
    private TextView pill(String text, int background, int color, Runnable callback) {
        TextView button = action(text, callback); button.setTextSize(14);
        button.setTextColor(color); button.setBackground(FloatingUiStyle.actionBackground(context, background, 12)); return button;
    }
    private int availableHeight() {
        if (hierarchy) {
            Rect display = usableScreenBounds();
            return Math.max(1, bottomAboveKeyboard(display.bottom, 0) - display.top);
        }
        int height = content.getHeight() > 0 ? content.getHeight() : context.getResources().getDisplayMetrics().heightPixels;
        Rect visible = new Rect(); content.getWindowVisibleDisplayFrame(visible);
        int[] location = new int[2]; content.getLocationOnScreen(location);
        int visibleHeight = visible.bottom - location[1];
        return visibleHeight > 0 ? Math.min(height, visibleHeight) : height;
    }

    final Rect usableScreenBounds() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            WindowMetrics metrics = getWindowManager().getMaximumWindowMetrics();
            Rect bounds = new Rect(metrics.getBounds());
            android.graphics.Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            bounds.set(bounds.left + insets.left, bounds.top + insets.top,
                    bounds.right - insets.right, bounds.bottom - insets.bottom);
            return bounds;
        }
        Rect bounds = new Rect();
        if (content != null) content.getWindowVisibleDisplayFrame(bounds);
        if (bounds.isEmpty()) getWindowManager().getDefaultDisplay().getRectSize(bounds);
        return bounds;
    }
    private int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
    private void toast(String value) { Toast.makeText(context, value, Toast.LENGTH_SHORT).show(); }
    private String shortText(String text) {
        if (text == null) return "";
        return text.replace('\n', ' ').substring(0, Math.min(80, text.length()));
    }
    private static List<NodeInfo> flatten(NodeInfo root) {
        List<NodeInfo> result = new ArrayList<>(); ArrayDeque<NodeInfo> queue = new ArrayDeque<>(); queue.add(root);
        while (!queue.isEmpty()) { NodeInfo node = queue.removeFirst(); result.add(node); queue.addAll(node.getChildren()); }
        return result;
    }
}
