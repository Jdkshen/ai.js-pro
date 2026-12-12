package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;
import com.stardust.view.accessibility.NodeInfo;

import java.util.concurrent.Future;

public class LayoutHierarchyFloatyWindow extends InspectorFloatyWindow {
    private static final String TAG = "InspectorHierarchy";
    private static final int PULL_DISTANCE_DP = 40;
    private static final float ZOOM_STEP = 1.25f;
    private static final String WINDOW_TITLE = "AI.js Pro node hierarchy";
    private static final String COMPACT_WINDOW_TITLE = WINDOW_TITLE + " compact";
    private LayoutHierarchyView tree;
    private InspectorNodeGraphView diagram;
    private HorizontalScrollView scroll;
    private InspectorHierarchyFilterBar filter;
    private LinearLayout panel, compactBar;
    private ImageView compactGrip;
    private TextView compactTitle;
    private TextView diagramMode, listMode;
    private InspectorControlsRow modes;
    private TextView zoomOut, zoomPercent, zoomIn;
    private InspectorSelectionOutline outline;
    private boolean compact;
    private int imeInset;
    private Future<?> widthTask;
    private long widthGeneration;

    public LayoutHierarchyFloatyWindow(NodeInfo root) { super(root, true); }
    LayoutHierarchyFloatyWindow(InspectorSession session) { super(session, true); }
    @Override View createInspectorView() {
        WindowManager.LayoutParams layout = getWindowLayoutParams();
        layout.windowAnimations = R.style.FloatingToolsWindowAnimations;
        configureLayout(layout, false, usableScreenBounds(), 0);
        tree = new LayoutHierarchyView(context);
        tree.setClickedColor(palette.accentMuted);
        tree.setOnNodeSelectedListener(node -> {
            selectionChanged(node);
            diagram.setSelection(node);
            updateOutline();
        });
        tree.setOnNodeActivatedListener(node -> {
            filter.hideKeyboard();
            showProperties();
        });
        tree.setOnItemLongClickListener((view, node) -> selectedByTouch(node, view));
        scroll = new HorizontalScrollView(context);
        scroll.setFillViewport(true);
        // Show the first frame at viewport width; wide rows are measured off the UI thread.
        int width = Math.max(1, layout.width - dp(16));
        tree.setMinimumWidth(width);
        tree.setViewportWidth(width);
        tree.setOnWidthMeasurementRequested(this::measureTreeWidth);
        scroll.addView(tree, new FrameLayout.LayoutParams(width, -1));
        scroll.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom)
                -> tree.setViewportWidth(right - left));
        if (session.hierarchyGraph == null) {
            session.hierarchyGraph = new InspectorNodeGraph<>(NodeInfo::getChildren);
        }
        diagram = new InspectorNodeGraphView(context, session.hierarchyGraph);
        diagram.setOnNodeClick(node -> {
            filter.hideKeyboard();
            setSelectedNode(node);
            showProperties();
        });
        diagram.setOnNodeLongClick((node, bounds) -> {
            filter.hideKeyboard();
            showNodeCardMenu(node, bounds);
        });

        FrameLayout shell = new FrameLayout(context) {
            @Override protected void onConfigurationChanged(Configuration configuration) {
                super.onConfigurationChanged(configuration);
                post(() -> {
                    refitWindow();
                    updateOutline();
                });
            }
        };
        ViewCompat.setOnApplyWindowInsetsListener(shell, (view, insets) -> {
            int inset = insets.isVisible(WindowInsetsCompat.Type.ime())
                    ? insets.getInsets(WindowInsetsCompat.Type.ime()).bottom : 0;
            if (imeInset != inset) {
                imeInset = inset;
                view.post(this::refitWindow);
            }
            return insets;
        });
        panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(FloatingUiStyle.inspectorPanel(context, FloatingUiStyle.INSPECTOR_PANEL_RADIUS_DP));
        panel.setClipToOutline(true);
        panel.setPadding(dp(8), 0, dp(8), dp(8));

        LinearLayout headingActions = row();
        headingActions.addView(action("范围", "返回节点范围", this::switchView), actionSize(48));
        TextView more = action("⋯", "布局层次更多操作", null);
        more.setOnClickListener(anchor -> {
            filter.hideKeyboard();
            showMenuBelow(anchor);
        });
        headingActions.addView(more, actionSize(48));
        TextView fold = action("−", "向上拖动收起布局层次", this::minimize);
        bindPull(fold, false);
        headingActions.addView(fold, actionSize(48));
        headingActions.addView(closeAction(), actionSize(48));
        InspectorControlsRow heading = new InspectorControlsRow(context, title("布局层次"), headingActions,
                dp(88), dp(48) * headingActions.getChildCount(), dp(54), dp(36));
        panel.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        filter = new InspectorHierarchyFilterBar(context, palette, tree, this::submitInspectorIo);
        filter.setOnQueryChanged(value -> session.hierarchyQuery = value);
        filter.setOnFilterChanged(diagram::setFilter);
        filter.setQuery(session.hierarchyQuery);
        panel.addView(filter, new LinearLayout.LayoutParams(-1, dp(48)));

        LinearLayout modeButtons = row();
        diagramMode = action("节点图", "节点图", () -> showDiagram(true));
        listMode = action("列表", "列表", () -> showDiagram(false));
        modeButtons.addView(diagramMode, actionSize(60));
        modeButtons.addView(listMode, actionSize(48));
        LinearLayout zoomActions = createZoomControls();
        modes = new InspectorControlsRow(context, modeButtons, zoomActions,
                dp(60) + dp(48), dp(48) * zoomActions.getChildCount(), dp(48), dp(48));
        diagram.setOnZoomChanged(this::updateZoomControls);
        updateZoomControls();
        panel.addView(modes, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout body = new FrameLayout(context);
        body.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        body.addView(diagram, new FrameLayout.LayoutParams(-1, -1));
        panel.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        showDiagram(session.hierarchyDiagram);
        shell.addView(panel, new FrameLayout.LayoutParams(-1, -1));

        compactBar = row();
        compactBar.setPadding(dp(8), 0, dp(2), 0);
        compactBar.setBackground(FloatingUiStyle.inspectorPanel(context, 22));
        compactBar.setClipToOutline(true);
        compactGrip = new ImageView(context);
        compactGrip.setImageResource(R.drawable.ic_drag_handle_black_48dp);
        compactGrip.setImageTintList(ColorStateList.valueOf(palette.textSecondary));
        compactGrip.setScaleType(ImageView.ScaleType.FIT_CENTER);
        compactGrip.setPadding(dp(10), dp(10), dp(10), dp(10));
        compactGrip.setBackground(FloatingUiStyle.actionBackground(context, Color.TRANSPARENT, 12));
        compactGrip.setOnClickListener(view -> restore());
        bindPull(compactGrip, true);
        compactBar.addView(compactGrip, actionSize(48));
        compactTitle = title("布局层次");
        compactTitle.setContentDescription("展开布局层次，可拖动");
        compactTitle.setOnClickListener(view -> restore());
        bindCompactDrag(compactTitle);
        compactBar.addView(compactTitle, new LinearLayout.LayoutParams(0, -1, 1));
        compactBar.addView(closeAction(), actionSize(56));
        compactBar.setVisibility(View.GONE);
        shell.addView(compactBar, new FrameLayout.LayoutParams(-1, -1));
        return shell;
    }

    @Override protected void attachToWindow(View view, WindowManager manager) {
        outline = new InspectorSelectionOutline(context, manager, palette.danger);
        try {
            super.attachToWindow(view, manager);
        } catch (RuntimeException error) {
            clearOutline();
            throw error;
        }
        updateOutline();
        ViewCompat.requestApplyInsets(view);
    }

    @Override boolean handleInspectorBack() {
        if (filter.hasEditorFocus()) {
            filter.hideKeyboard();
        } else {
            switchView();
        }
        return true;
    }

    private void minimize() {
        if (compact || !content.isAttachedToWindow()) return;
        filter.hideKeyboard();
        String query = filter.getQuery().trim();
        compactTitle.setText(query.isEmpty() ? "布局层次" : "布局层次 · " + query);
        Rect screen = usableScreenBounds();
        WindowManager.LayoutParams params = copyWindowLayout();
        configureLayout(params, true, screen, 0);
        if (!applyWindowLayout(params)) return;
        compact = true;
        updateGripDirection(params, screen);
        compactBar.setVisibility(View.VISIBLE);
        panel.setVisibility(View.GONE);
    }

    private void restore() {
        if (!compact) return;
        WindowManager.LayoutParams params = copyWindowLayout();
        configureLayout(params, false, usableScreenBounds(), imeInset);
        if (!applyWindowLayout(params)) return;
        compact = false;
        compactBar.setVisibility(View.GONE);
        panel.setVisibility(View.VISIBLE);
        content.requestFocus();
    }

    private void configureLayout(WindowManager.LayoutParams params, boolean collapsed, Rect screen, int bottomInset) {
        params.gravity = Gravity.TOP | Gravity.LEFT;
        if (collapsed) {
            params.width = Math.max(1, Math.min(dp(288), screen.width() - dp(16)));
            params.height = Math.max(1, Math.min(dp(52), screen.height()));
            int x = session.hierarchyBarX < 0 ? screen.centerX() - params.width / 2 : session.hierarchyBarX;
            int y = session.hierarchyBarY < 0 ? screen.top + dp(8) : session.hierarchyBarY;
            params.x = clamp(x, screen.left, screen.right - params.width);
            params.y = clamp(y, screen.top, screen.bottom - params.height);
        } else {
            Rect area = boundsAboveKeyboard(screen, bottomInset);
            params.width = Math.max(1, area.width());
            params.height = Math.max(1, area.height());
            params.x = area.left;
            params.y = area.top;
        }
        params.flags &= ~(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        params.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        if (collapsed) params.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        params.softInputMode = collapsed ? WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                : WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        if (Build.VERSION.SDK_INT >= 30) params.setFitInsetsTypes(0);
        params.setTitle(collapsed ? COMPACT_WINDOW_TITLE : WINDOW_TITLE);
    }

    private Rect boundsAboveKeyboard(Rect screen, int bottomInset) {
        if (bottomInset == 0 || content.getDisplay() == null) return screen;
        Point display = new Point();
        content.getDisplay().getRealSize(display);
        Rect area = new Rect(screen);
        area.bottom = clamp(display.y - bottomInset, screen.top + 1, screen.bottom);
        return area;
    }

    private void refitWindow() {
        if (!content.isAttachedToWindow()) return;
        Rect screen = usableScreenBounds();
        WindowManager.LayoutParams params = copyWindowLayout();
        configureLayout(params, compact, screen, imeInset);
        WindowManager.LayoutParams current = getWindowLayoutParams();
        if (params.x == current.x && params.y == current.y && params.width == current.width
                && params.height == current.height) return;
        if (applyWindowLayout(params) && compact) updateGripDirection(params, screen);
    }

    private WindowManager.LayoutParams copyWindowLayout() {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams();
        params.copyFrom(getWindowLayoutParams());
        return params;
    }

    private void moveCompactBarTo(int x, int y, Rect area) {
        if (!compact) return;
        WindowManager.LayoutParams params = copyWindowLayout();
        int oldX = params.x, oldY = params.y;
        params.x = clamp(x, area.left, area.right - params.width);
        params.y = clamp(y, area.top, area.bottom - params.height);
        if (params.x == oldX && params.y == oldY) return;
        if (!applyWindowLayout(params)) return;
        session.hierarchyBarX = params.x;
        session.hierarchyBarY = params.y;
        updateGripDirection(params, area);
    }

    private boolean applyWindowLayout(WindowManager.LayoutParams params) {
        WindowManager.LayoutParams previous = getWindowLayoutParams();
        try {
            updateWindowLayoutParams(params);
            return true;
        } catch (RuntimeException error) {
            setWindowLayoutParams(previous);
            Log.w(TAG, "Unable to position hierarchy window", error);
            return false;
        }
    }

    private boolean pullsDownToExpand(WindowManager.LayoutParams params, Rect screen) {
        return params.y + params.height / 2 <= screen.centerY();
    }

    private void updateGripDirection(WindowManager.LayoutParams params, Rect screen) {
        String description = pullsDownToExpand(params, screen)
                ? "向下拖动展开布局层次" : "向上拖动展开布局层次";
        if (TextUtils.equals(compactGrip.getContentDescription(), description)) return;
        compactGrip.setContentDescription(description);
        if (Build.VERSION.SDK_INT >= 26) compactGrip.setTooltipText(description);
    }

    private void bindPull(View handle, boolean expand) {
        int slop = ViewConfiguration.get(context).getScaledTouchSlop();
        int distance = Math.max(dp(PULL_DISTANCE_DP), slop);
        handle.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY;
            private boolean pullsDown, moved, finished;

            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        pullsDown = expand && pullsDownToExpand(getWindowLayoutParams(), usableScreenBounds());
                        moved = finished = false;
                        view.setPressed(true);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!finished) checkMovement(view, event);
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!finished) {
                            checkMovement(view, event);
                            if (!finished && !moved) view.performClick();
                        }
                        break;
                    case MotionEvent.ACTION_CANCEL:
                    case MotionEvent.ACTION_POINTER_DOWN:
                        break;
                    default:
                        return true;
                }
                finished = true;
                view.setPressed(false);
                return true;
            }

            private void checkMovement(View view, MotionEvent event) {
                float dx = event.getRawX() - downX;
                float dy = event.getRawY() - downY;
                if (Math.max(Math.abs(dx), Math.abs(dy)) > slop) {
                    moved = true;
                    view.setPressed(false);
                }
                if (HierarchyPullGesture.reached(dx, dy, distance, pullsDown)) {
                    // Resize the existing window once, when the pointer crosses the threshold.
                    // Keep consuming this touch stream after swapping the visible header.
                    finished = true;
                    view.setPressed(false);
                    view.performClick();
                }
            }
        });
    }

    private void bindCompactDrag(View handle) {
        int slop = ViewConfiguration.get(context).getScaledTouchSlop();
        handle.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY;
            private int startX, startY;
            private Rect dragArea;
            private boolean moved, tracking;

            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        startX = getWindowLayoutParams().x;
                        startY = getWindowLayoutParams().y;
                        dragArea = usableScreenBounds();
                        moved = false;
                        tracking = true;
                        view.setPressed(true);
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (!tracking) return true;
                        int dx = Math.round(event.getRawX() - downX);
                        int dy = Math.round(event.getRawY() - downY);
                        if (!moved && Math.max(Math.abs(dx), Math.abs(dy)) > slop) {
                            moved = true;
                            view.setPressed(false);
                        }
                        if (moved) moveCompactBarTo(startX + dx, startY + dy, dragArea);
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                    case MotionEvent.ACTION_POINTER_DOWN:
                        view.setPressed(false);
                        if (event.getActionMasked() == MotionEvent.ACTION_UP && tracking && !moved
                                && view.isClickable()) view.performClick();
                        tracking = false;
                        dragArea = null;
                        break;
                    default:
                        break;
                }
                return true;
            }
        });
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private void updateOutline() {
        if (outline == null) return;
        Rect selectedBounds = session.selected == null ? null : new Rect(session.selected.getBoundsInScreen());
        if (selectedBounds != null && !selectedBounds.intersect(usableScreenBounds())) selectedBounds = null;
        outline.setBounds(selectedBounds);
    }

    @Override void onCaptureOverlayVisibilityChanged(boolean visible) {
        if (outline != null) outline.setSuppressed(!visible);
    }

    private void clearOutline() {
        if (outline == null) return;
        outline.close();
        outline = null;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private TextView title(String text) {
        TextView title = new TextView(context);
        title.setText(text);
        title.setTextColor(palette.textPrimary);
        title.setTextSize(16);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(8), 0, dp(4), 0);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        return title;
    }

    private TextView action(String text, String description, Runnable callback) {
        TextView item = new TextView(context);
        item.setText(text);
        item.setTextSize(14);
        item.setTextColor(FloatingUiStyle.accentText(palette));
        item.setGravity(Gravity.CENTER);
        item.setBackground(FloatingUiStyle.actionBackground(context, Color.TRANSPARENT, 10));
        item.setContentDescription(description);
        if (callback != null) item.setOnClickListener(view -> callback.run());
        return item;
    }

    private TextView closeAction() {
        TextView close = action(context.getString(R.string.text_close), "关闭节点分析", this::close);
        close.setTextColor(palette.danger);
        return close;
    }

    private LinearLayout.LayoutParams actionSize(int width) {
        return new LinearLayout.LayoutParams(dp(width), dp(48));
    }

    private LinearLayout createZoomControls() {
        LinearLayout zoomControls = row();
        zoomOut = action("−", "缩小节点图", () -> diagram.zoomBy(1f / ZOOM_STEP));
        zoomPercent = new TextView(context);
        zoomPercent.setTextSize(12);
        zoomPercent.setTextColor(palette.textSecondary);
        zoomPercent.setGravity(Gravity.CENTER);
        zoomPercent.setSingleLine();
        zoomIn = action("+", "放大节点图", () -> diagram.zoomBy(ZOOM_STEP));
        zoomOut.setTextSize(20);
        zoomIn.setTextSize(20);
        zoomControls.addView(zoomOut, actionSize(48));
        zoomControls.addView(zoomPercent, actionSize(48));
        zoomControls.addView(zoomIn, actionSize(48));
        zoomControls.addView(action("复位", "复位节点卡片位置和缩放", diagram::resetPositions), actionSize(48));
        return zoomControls;
    }

    private void updateZoomControls() {
        String percent = diagram.getZoomPercent() + "%";
        if (!TextUtils.equals(zoomPercent.getText(), percent)) zoomPercent.setText(percent);
        updateZoomButton(zoomOut, diagram.canZoomOut());
        updateZoomButton(zoomIn, diagram.canZoomIn());
    }

    private void updateZoomButton(TextView button, boolean enabled) {
        if (button.isEnabled() == enabled) return;
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.38f);
    }

    private void showDiagram(boolean show) {
        session.hierarchyDiagram = show;
        diagram.setVisibility(show ? View.VISIBLE : View.GONE);
        scroll.setVisibility(show ? View.GONE : View.VISIBLE);
        modes.setActionsVisible(show);
        styleMode(diagramMode, show);
        styleMode(listMode, !show);
    }

    private void styleMode(TextView mode, boolean active) {
        mode.setSelected(active);
        mode.setTextColor(active ? FloatingUiStyle.accentText(palette) : palette.textSecondary);
        mode.setBackground(FloatingUiStyle.actionBackground(context,
                active ? palette.accentMuted : Color.TRANSPARENT, FloatingUiStyle.ROW_RADIUS_DP));
    }

    private int dp(int size) { return FloatingUiStyle.dp(context, size); }

    private void measureTreeWidth(LayoutHierarchyView.TreeWidthSpec spec) {
        final long generation = ++widthGeneration;
        if (widthTask != null) widthTask.cancel(true);
        int cached = tree.cachedTreeWidth(spec);
        if (cached > 0) {
            // This callback may originate in onMeasure; defer layout changes to the next turn.
            postInspectorUi(() -> {
                if (generation == widthGeneration && tree.isCurrentWidthSpec(spec)) applyTreeWidth(cached);
            });
            return;
        }
        widthTask = submitInspectorIo(() -> {
            int measured = spec.measure();
            if (measured < 0 || Thread.currentThread().isInterrupted()) return;
            postInspectorUi(() -> {
                if (generation != widthGeneration || !tree.cacheTreeWidth(spec, measured)) return;
                applyTreeWidth(measured);
            });
        });
    }

    private void applyTreeWidth(int width) {
        tree.setMinimumWidth(width);
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) tree.getLayoutParams();
        if (params.width == width) return;
        params.width = width;
        tree.setLayoutParams(params);
    }
    @Override void renderRoot() {
        ++widthGeneration;
        if (widthTask != null) widthTask.cancel(true);
        int viewport = scroll.getWidth() > 0 ? scroll.getWidth()
                : Math.max(1, getWindowLayoutParams().width - dp(16));
        tree.setViewportWidth(viewport);
        applyTreeWidth(viewport);
        diagram.setSnapshot(session.root, session.selected);
        tree.setRootNode(session.root);
        if (session.selected != null) tree.setSelectedNode(session.selected);
        updateOutline();
    }
    @Override void renderSelection(NodeInfo node) {
        tree.setSelectedNode(node);
        diagram.setSelection(node);
        updateOutline();
    }

    @Override public void close() {
        ++widthGeneration;
        if (widthTask != null) widthTask.cancel(true);
        clearOutline();
        if (filter != null) filter.close();
        if (tree != null) tree.setOnWidthMeasurementRequested(null);
        super.close();
    }
}
