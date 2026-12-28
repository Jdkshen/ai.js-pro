package com.jdkshen.aijspro.ui.explorer;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.res.Resources;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Environment;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import androidx.annotation.Nullable;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.color.MaterialColors;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.util.AttributeSet;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Button;
import android.view.Gravity;
import android.text.TextUtils;

import com.stardust.pio.PFiles;

import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.mcp.ManualViewHost;
import com.jdkshen.runtime.contract.RunRequest;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;
import com.jdkshen.aijspro.model.explorer.Explorer;
import com.jdkshen.aijspro.model.explorer.ExplorerChangeEvent;
import com.jdkshen.aijspro.model.explorer.ExplorerDirPage;
import com.jdkshen.aijspro.model.explorer.ExplorerFileItem;
import com.jdkshen.aijspro.model.explorer.ExplorerItem;
import com.jdkshen.aijspro.model.explorer.ExplorerPage;
import com.jdkshen.aijspro.model.explorer.ExplorerPageFactory;
import com.jdkshen.aijspro.model.explorer.ExplorerProjectPage;
import com.jdkshen.aijspro.model.explorer.ExplorerSampleItem;
import com.jdkshen.aijspro.model.explorer.ExplorerSamplePage;
import com.jdkshen.aijspro.model.explorer.Explorers;
import com.jdkshen.aijspro.model.script.ScriptFile;
import com.jdkshen.aijspro.model.script.Scripts;
import com.jdkshen.aijspro.tool.Observers;
import com.jdkshen.aijspro.ui.project.BuildActivity;
import com.jdkshen.aijspro.ui.common.FileOpenRouter;
import com.jdkshen.aijspro.ui.common.ScriptLoopDialog;
import com.jdkshen.aijspro.ui.common.ScriptOperations;
import com.jdkshen.aijspro.ui.viewmodel.ExplorerItemList;
import com.jdkshen.aijspro.ui.widget.BindableViewHolder;
import com.jdkshen.aijspro.theme.widget.ThemeColorSwipeRefreshLayout;

import com.jdkshen.aijspro.workground.WrapContentGridLayoutManger;
import org.greenrobot.eventbus.Subscribe;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.io.File;
import java.io.IOException;
import java.util.Date;
import java.util.Locale;
import java.util.Stack;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import io.reactivex.Observable;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.functions.Function;
import io.reactivex.schedulers.Schedulers;
import io.reactivex.disposables.Disposable;

/**
 * Created by Stardust on 2017/8/21.
 */

public class ExplorerView extends ThemeColorSwipeRefreshLayout implements SwipeRefreshLayout.OnRefreshListener, PopupMenu.OnMenuItemClickListener {

    private static final String LOG_TAG = "ExplorerView";
    private static final int HOSTED_RUN = View.generateViewId();
    private static final String HOSTED_RUN_LABEL = "托管运行";

    public interface OnItemClickListener {
        void onItemClick(View view, ExplorerItem item);
    }

    public interface OnItemOperatedListener {
        void OnItemOperated(ExplorerItem item);
    }

    protected static final int VIEW_TYPE_ITEM = 0;
    protected static final int VIEW_TYPE_PAGE = 1;
    //category是类别，也即"文件", "文件夹"那两个
    protected static final int VIEW_TYPE_CATEGORY = 2;


    private ExplorerItemList mExplorerItemList = new ExplorerItemList();
    private RecyclerView mExplorerItemListView;
    private ExplorerProjectToolbar mProjectToolbar;
    private CategoryViewHolder mPinnedCategoryHolder;
    private ExplorerAdapter mExplorerAdapter = new ExplorerAdapter();
    protected OnItemClickListener mOnItemClickListener;
    private Function<ExplorerItem, Boolean> mFilter;
    private OnItemOperatedListener mOnItemOperatedListener;
    protected ExplorerItem mSelectedItem;
    private Explorer mExplorer;
    private ExplorerPage mRootPage;
    private String mPendingHighlightPath;
    private Disposable mLoadDisposable;
    private Disposable mSampleReset;
    private int mLoadGeneration;
    private boolean mReloadOnAttach;
    // 页面栈搬到 ExplorerNavigationState（纯状态、可单测）：这里是它唯一的“View 侧”调用方。
    private final com.jdkshen.aijspro.ui.viewmodel.ExplorerNavigationState<ExplorerPageState> mPageStateHistory =
            new com.jdkshen.aijspro.ui.viewmodel.ExplorerNavigationState<>(new ExplorerPageState());
    private ExplorerPageState mCurrentPageState = mPageStateHistory.getCurrent();
    private ExplorerPageState mDisplayedPageState;
    private int mDirectorySpanSize = 2;
    private boolean mFloatingPresentation;
    private boolean mFloatingFileManager;
    private String mPreparedProjectPath;
    private Map<String, FloatingRow> mFloatingRows = Collections.emptyMap();
    private ExplorerItemList mFloatingDirectoryItems;
    private final FloatingSearch mFloatingSearch = new FloatingSearch();
    private final Runnable mFloatingReload = this::reload;
    private LinearLayout mFloatingStatus;
    private TextView mFloatingStatusTitle, mFloatingStatusDetail;
    private Button mFloatingRetry;
    private final AppThemeRepository.ThemeListener mFloatingThemeListener = palette -> applyThemeColors();
    public interface FloatingActionMenuPresenter {
        boolean show(int[] ids, String[] labels, String title);
    }
    private FloatingActionMenuPresenter mFloatingMenuPresenter;

    public void setFloatingActionMenuPresenter(FloatingActionMenuPresenter presenter) {
        mFloatingMenuPresenter = presenter;
    }

    public void setFloatingFileManager(boolean manageFiles) {
        mFloatingFileManager = manageFiles;
    }

    public void setOnFloatingSearchReset(Runnable reset) {
        mFloatingSearch.onReset = reset;
    }

    /** A search belongs to one directory, even while its contents are being reloaded. */
    static final class FloatingSearch {
        String query = "";
        Runnable onReset;

        boolean update(String text) {
            String normalized = text.trim().toLowerCase(Locale.ROOT);
            if (query.equals(normalized)) return false;
            query = normalized;
            return true;
        }

        void changeDirectory(String previous, String next) {
            if (previous.equals(next)) return;
            query = ""; // Clearing the EditText must not refilter the old snapshot.
            if (onReset != null) onReset.run();
        }
    }

    /** Filter the current floating directory snapshot without reading from disk again. */
    public void setFloatingQuery(String query) {
        if (!mFloatingFileManager || !mFloatingSearch.update(query)) return;
        if (mFloatingDirectoryItems == null || mDisplayedPageState != mCurrentPageState || isRefreshing()) return;
        mExplorerItemList = filterFloatingDirectory(mFloatingDirectoryItems);
        mExplorerAdapter.notifyDataSetChanged();
        mExplorerItemListView.scrollToPosition(0);
        updateFloatingStatus(mFloatingDirectoryItems);
    }
    private final SimpleDateFormat mItemTimestampFormat =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());

    private CharSequence buildBreadcrumbTitle() {
        java.util.List<ExplorerBreadcrumbs.Segment> segments = ExplorerBreadcrumbs.build(
                com.jdkshen.aijspro.Pref.getScriptDirPath(),
                Environment.getExternalStorageDirectory().getPath(), mCurrentPageState.page.getPath());
        StringBuilder title = new StringBuilder();
        for (ExplorerBreadcrumbs.Segment segment : segments) {
            if (title.length() > 0) title.append("  ›  ");
            title.append(segment.label);
        }
        SpannableString breadcrumb = new SpannableString(title.toString());
        int offset = 0;
        for (ExplorerBreadcrumbs.Segment segment : segments) {
            final String destination = segment.path;
            breadcrumb.setSpan(new android.text.style.ClickableSpan() {
                @Override public void onClick(android.view.View view) { openDirectory(destination); }
                @Override public void updateDrawState(android.text.TextPaint paint) { paint.setUnderlineText(false); }
            }, offset, offset + segment.label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            offset += segment.label.length() + 5;
        }

        int lastSeparator = title.lastIndexOf("›");
        if (lastSeparator > 0) {
            breadcrumb.setSpan(new ForegroundColorSpan(MaterialColors.getColor(
                            this, com.google.android.material.R.attr.colorOnSurfaceVariant)),
                    0, lastSeparator + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return breadcrumb;
    }

    public ExplorerView(Context context) {
        super(context);
        init();
    }

    public ExplorerView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public ExplorerPage getCurrentPage() {
        return mCurrentPageState.page;
    }

    public void setRootPage(ExplorerPage page) {
        mPageStateHistory.reset(new ExplorerPageState(page));
        setCurrentPageState(mPageStateHistory.getCurrent());
        loadItemList();
    }

    private void setCurrentPageState(ExplorerPageState currentPageState) {
        ExplorerPage previous = mCurrentPageState.page;
        // 状态栈与实际显示保持一致：否则后续 push 会把过期的“上一页”压进历史。
        mPageStateHistory.replaceCurrent(currentPageState);
        mCurrentPageState = currentPageState;
        if (mFloatingFileManager && previous != null) {
            mFloatingSearch.changeDirectory(previous.getPath(), currentPageState.page.getPath());
        }
        mPreparedProjectPath = null;
        if (!mFloatingPresentation && mCurrentPageState.page instanceof ExplorerProjectPage) {
            mProjectToolbar.setProject(currentPageState.page.toScriptFile());
        }
        mProjectToolbar.setVisibility(GONE);
    }

    private void saveScrollPosition() {
        // During directory loading the RecyclerView may still display the previous page.
        if (mDisplayedPageState != mCurrentPageState) return;
        if (mExplorerItemListView == null || mExplorerItemListView.getLayoutManager() == null) {
            return;
        }
        LinearLayoutManager manager = (LinearLayoutManager) mExplorerItemListView.getLayoutManager();
        int position = manager.findFirstVisibleItemPosition();
        if (position >= 0) {
            mCurrentPageState.scrollY = position;
            View first = manager.findViewByPosition(position);
            mCurrentPageState.scrollOffset = first == null ? 0
                    : manager.getDecoratedTop(first) - mExplorerItemListView.getPaddingTop();
            Log.d(LOG_TAG, "saveScrollPosition=" + position + " page=" + mCurrentPageState.page.getPath());
        }
    }

    /** Persist the browser stack and viewport across Fragment view recreation, not just directory back. */
    public Bundle saveBrowserState() {
        saveScrollPosition();
        ArrayList<Bundle> pages = new ArrayList<>();
        for (ExplorerPageState page : mPageStateHistory.historySnapshot()) pages.add(savePage(page));
        pages.add(savePage(mCurrentPageState));
        Bundle state = new Bundle();
        state.putParcelableArrayList("pages", pages);
        return state;
    }

    private Bundle savePage(ExplorerPageState page) {
        Bundle state = new Bundle();
        state.putString("path", page.page.getPath());
        state.putInt("index", page.scrollY);
        state.putInt("offset", page.scrollOffset);
        return state;
    }

    public void restoreBrowserState(Bundle state) {
        ArrayList<Bundle> pages = state == null ? null : state.getParcelableArrayList("pages");
        if (pages == null || pages.isEmpty()) return;
        ExplorerPage parent = null;
        boolean first = true;
        for (Bundle saved : pages) {
            String path = saved.getString("path");
            if (path == null) return;
            ExplorerPageState page = new ExplorerPageState(ExplorerPageFactory.fromPath(getContext(), path, parent));
            page.scrollY = Math.max(0, saved.getInt("index"));
            page.scrollOffset = saved.getInt("offset");
            if (first) mPageStateHistory.reset(page); else mPageStateHistory.push(page);
            first = false;
            parent = page.page;
        }
        setCurrentPageState(mPageStateHistory.getCurrent());
        loadItemList();
    }

    protected void enterDirectChildPage(ExplorerPage childItemGroup) {
        saveScrollPosition();
        mPageStateHistory.push(new ExplorerPageState(childItemGroup));
        setCurrentPageState(mPageStateHistory.getCurrent());
        loadItemList();
    }

    public void setOnItemClickListener(OnItemClickListener onItemClickListener) {
        mOnItemClickListener = onItemClickListener;
    }

    public void setSortConfig(ExplorerItemList.SortConfig sortConfig) {
        mExplorerItemList.setSortConfig(sortConfig);
    }

    public ExplorerItemList.SortConfig getSortConfig() {
        return mExplorerItemList.getSortConfig();
    }

    public void setExplorer(Explorer explorer, ExplorerPage rootPage) {
        if (mExplorer != null)
            mExplorer.unregisterChangeListener(this);
        mExplorer = explorer;
        mRootPage = rootPage;
        setRootPage(rootPage);
        mExplorer.registerChangeListener(this);
    }

    public void setExplorer(Explorer explorer, ExplorerPage rootPage, ExplorerPage currentPage) {
        if (mExplorer != null)
            mExplorer.unregisterChangeListener(this);
        mExplorer = explorer;
        mRootPage = rootPage;
        mPageStateHistory.clearHistory();
        setCurrentPageState(new ExplorerPageState(rootPage));
        mExplorer.registerChangeListener(this);
        enterChildPage(currentPage);
    }

    /** Navigate to an item's parent directory, scroll it into view, then highlight it briefly. */
    public boolean revealFile(String filePath) {
        if (filePath == null || mExplorer == null || mRootPage == null) return false;
        File target = new File(filePath).getAbsoluteFile();
        File parent = target.getParentFile();
        if (!target.exists() || parent == null) return false;
        try {
            String rootPath = new File(mRootPage.getPath()).getCanonicalPath();
            String targetPath = target.getCanonicalPath();
            if (!targetPath.startsWith(rootPath + File.separator)) return false;
            mPendingHighlightPath = targetPath;
        } catch (java.io.IOException | SecurityException error) {
            return false;
        }
        mPageStateHistory.clearHistory();
        setCurrentPageState(new ExplorerPageState(mRootPage));
        enterChildPage(new ExplorerDirPage(parent, mRootPage));
        return true;
    }

    /**
     * Enter a directory itself (used by the resource page's 「打开文件夹」).
     * Unlike {@link #revealFile(String)} this does not stop at the parent and highlight a row —
     * it walks the same root→child chain but ends on the target directory.
     */
    public boolean openDirectory(String directoryPath) {
        if (directoryPath == null || mExplorer == null || mRootPage == null) return false;
        File target = new File(directoryPath).getAbsoluteFile();
        if (!target.isDirectory()) return false;
        try {
            String rootPath = new File(mRootPage.getPath()).getCanonicalPath();
            String targetPath = target.getCanonicalPath();
            if (!targetPath.equals(rootPath) && !targetPath.startsWith(rootPath + File.separator)) {
                return false;
            }
        } catch (java.io.IOException | SecurityException error) {
            return false;
        }
        mPendingHighlightPath = null;
        mPageStateHistory.clearHistory();
        setCurrentPageState(new ExplorerPageState(mRootPage));
        enterChildPage(new ExplorerDirPage(target, mRootPage));
        return true;
    }

    public void enterChildPage(ExplorerPage childPage) {
        saveScrollPosition();
        ScriptFile root = mCurrentPageState.page.toScriptFile();
        ScriptFile dir = childPage.toScriptFile();
        Stack<ScriptFile> dirs = new Stack<>();
        while (!dir.equals(root)) {
            dir = dir.getParentFile();
            if (dir == null) {
                break;
            }
            dirs.push(dir);
        }
        ExplorerDirPage parent = null;
        while (!dirs.empty()) {
            dir = dirs.pop();
            ExplorerDirPage dirPage = new ExplorerDirPage(dir, parent);
            mPageStateHistory.push(new ExplorerPageState(dirPage));
            parent = dirPage;
        }
        setCurrentPageState(new ExplorerPageState(childPage));
        loadItemList();
    }

    public void setOnItemOperatedListener(OnItemOperatedListener onItemOperatedListener) {
        mOnItemOperatedListener = onItemOperatedListener;
    }

    public boolean canGoBack() {
        return mPageStateHistory.canGoBack();
    }

    public void goBack() {
        saveScrollPosition();
        setCurrentPageState(mPageStateHistory.back());
        loadItemList();
    }

    public void setDirectorySpanSize(int directorySpanSize) {
        mDirectorySpanSize = directorySpanSize;
    }

    /** Opt-in presentation for service overlays; the ordinary file explorer keeps its own layout. */
    public void setFloatingPresentation() {
        if (mFloatingPresentation) return;
        mFloatingPresentation = true;
        mDirectorySpanSize = 2;
        // Its actions remain callable, but a hidden toolbar must not subscribe and re-read
        // project.json on every explorer event while the floating browser is visible.
        ViewGroup toolbarParent = (ViewGroup) mProjectToolbar.getParent();
        if (toolbarParent != null) toolbarParent.removeView(mProjectToolbar);
        FrameLayout body = new FrameLayout(getContext());
        ViewGroup parent = (ViewGroup) mExplorerItemListView.getParent();
        int index = parent.indexOfChild(mExplorerItemListView);
        ViewGroup.LayoutParams layout = mExplorerItemListView.getLayoutParams();
        parent.removeView(mExplorerItemListView);
        parent.addView(body, index, layout);
        body.addView(mExplorerItemListView, new FrameLayout.LayoutParams(-1, -1));
        mFloatingStatus = new LinearLayout(getContext());
        mFloatingStatus.setOrientation(LinearLayout.VERTICAL);
        mFloatingStatus.setGravity(Gravity.CENTER);
        mFloatingStatus.setPadding(fdp(24), fdp(24), fdp(24), fdp(24));
        mFloatingStatus.setClickable(true);
        mFloatingStatusTitle = new TextView(getContext());
        mFloatingStatusTitle.setGravity(Gravity.CENTER);
        mFloatingStatusTitle.setTextSize(FloatingUiStyle.BODY_SP);
        mFloatingStatus.addView(mFloatingStatusTitle, new LinearLayout.LayoutParams(-1, -2));
        mFloatingStatusDetail = new TextView(getContext());
        mFloatingStatusDetail.setTextSize(FloatingUiStyle.SECONDARY_SP);
        mFloatingStatusDetail.setGravity(Gravity.CENTER);
        mFloatingStatusDetail.setMaxLines(4);
        mFloatingStatusDetail.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        mFloatingStatusDetail.setPadding(0, fdp(8), 0, fdp(8));
        mFloatingStatus.addView(mFloatingStatusDetail, new LinearLayout.LayoutParams(-1, -2));
        mFloatingRetry = new Button(getContext());
        mFloatingRetry.setText("重试");
        mFloatingRetry.setAllCaps(false);
        mFloatingRetry.setMinHeight(fdp(FloatingUiStyle.TOUCH_TARGET_DP));
        mFloatingRetry.setOnClickListener(view -> onRefresh());
        mFloatingStatus.addView(mFloatingRetry, new LinearLayout.LayoutParams(-2, -2));
        body.addView(mFloatingStatus, new FrameLayout.LayoutParams(-1, -1));
        mFloatingStatus.setVisibility(GONE);
        mExplorerItemListView.setPadding(0, fdp(4), 0, fdp(8));
        mExplorerItemListView.setItemAnimator(null);
        View category = mPinnedCategoryHolder.itemView;
        LinearLayout.LayoutParams categoryLayout = (LinearLayout.LayoutParams) category.getLayoutParams();
        categoryLayout.setMarginStart(fdp(8));
        categoryLayout.setMarginEnd(fdp(8));
        categoryLayout.bottomMargin = fdp(2);
        category.findViewById(R.id.title_container).setPaddingRelative(fdp(12), 0, 0, 0);
        mPinnedCategoryHolder.mGoBack.setContentDescription("返回上级目录");
        mPinnedCategoryHolder.mSort.setContentDescription("排序方式");
        mPinnedCategoryHolder.mSortOrder.setContentDescription("切换升降序");
        mPinnedCategoryHolder.mArrow.setContentDescription("项目操作");
        if (isAttachedToWindow()) AppThemeRepository.get(getContext()).addListener(mFloatingThemeListener);
        applyThemeColors();
    }

    private int fdp(float value) { return FloatingUiStyle.dp(getContext(), value); }

    private void floatingStatus(String title, String detail, boolean retry) {
        if (!mFloatingPresentation) return;
        mFloatingStatusTitle.setText(title);
        mFloatingStatusDetail.setText(detail);
        mFloatingRetry.setVisibility(retry ? VISIBLE : GONE);
        mFloatingStatus.setVisibility(VISIBLE);
    }

    private ExplorerItemList filterFloatingDirectory(ExplorerItemList directory) {
        String query = mFloatingSearch.query;
        if (query.isEmpty()) return directory;
        ExplorerItemList matching = directory.cloneConfig();
        for (int i = 0; i < directory.groupCount(); i++) {
            ExplorerItem item = directory.getItemGroup(i);
            FloatingRow row = mFloatingRows.get(item.getPath());
            if (row != null && row.searchName.contains(query)) matching.add(item);
        }
        for (int i = 0; i < directory.itemCount(); i++) {
            ExplorerItem item = directory.getItem(i);
            FloatingRow row = mFloatingRows.get(item.getPath());
            if (row != null && row.searchName.contains(query)) matching.add(item);
        }
        return matching;
    }

    private void updateFloatingStatus(ExplorerItemList directory) {
        if (directory.count() == 0) floatingStatus("此文件夹为空", mCurrentPageState.page.getPath(), false);
        else if (mExplorerItemList.count() == 0) floatingStatus("没有匹配的文件", "可修改关键词或关闭搜索", false);
        else mFloatingStatus.setVisibility(GONE);
    }

    public void setFilter(Function<ExplorerItem, Boolean> filter) {
        mFilter = filter;
        reload();
    }

    public void reload() {
        saveScrollPosition();
        loadItemList();
    }

    private void init() {
        Log.d(LOG_TAG, "item bg = " + Integer.toHexString(ContextCompat.getColor(getContext(), R.color.item_background)));
        setOnRefreshListener(this);
        inflate(getContext(), R.layout.explorer_view, this);
        mExplorerItemListView = findViewById(R.id.explorer_item_list);
        mProjectToolbar = findViewById(R.id.project_toolbar);
        mPinnedCategoryHolder = new CategoryViewHolder(findViewById(R.id.pinned_category));
        initExplorerItemListView();
        applyThemeColors();
    }

    /** Repaint cached rows without reloading the directory or losing scroll position. */
    public void applyThemeColors() {
        AppThemePalette palette = FloatingUiStyle.palette(getContext());
        if (mFloatingPresentation) {
            setBackgroundColor(android.graphics.Color.TRANSPARENT);
            mFloatingStatus.setBackground(FloatingUiStyle.surface(getContext(), palette.surfaceSecondary, 12));
            mFloatingStatusTitle.setTextColor(palette.textPrimary);
            mFloatingStatusDetail.setTextColor(palette.textSecondary);
            mFloatingRetry.setTextColor(FloatingUiStyle.accentText(palette));
            mFloatingRetry.setBackgroundTintList(null);
            mFloatingRetry.setBackground(FloatingUiStyle.actionBackground(getContext(), palette.accentMuted, FloatingUiStyle.ROW_RADIUS_DP));
            applyRowTheme(mPinnedCategoryHolder.itemView, true);
            // Floating holders keep their view references and repaint once during rebinding.
            mExplorerAdapter.notifyItemRangeChanged(0, mExplorerAdapter.getItemCount());
            return;
        }
        setBackgroundColor(palette.windowBackground);
        mProjectToolbar.setCardBackgroundColor(palette.surfacePrimary);
        TextView projectName = mProjectToolbar.findViewById(R.id.project_name);
        if (projectName != null) projectName.setTextColor(palette.textPrimary);
        applyRowTheme(mProjectToolbar, false);
        applyRowTheme(mPinnedCategoryHolder.itemView, true);
        for (int i = 0; i < mExplorerItemListView.getChildCount(); i++) {
            applyRowTheme(mExplorerItemListView.getChildAt(i), false);
        }
        mExplorerAdapter.notifyItemRangeChanged(0, mExplorerAdapter.getItemCount());
    }

    private void applyRowTheme(View row, boolean category) {
        AppThemePalette palette = FloatingUiStyle.palette(getContext());
        int primary = palette.textPrimary;
        int secondary = palette.textSecondary;
        if (category && mFloatingPresentation) {
            row.setBackground(FloatingUiStyle.surface(getContext(), palette.surfaceSecondary, 12));
            row.setClipToOutline(true);
        } else if (category) row.setBackgroundColor(palette.surfacePrimary);
        int[] textIds = {R.id.name, R.id.title, R.id.desc};
        for (int id : textIds) {
            TextView text = row.findViewById(id);
            if (text != null) {
                text.setTextColor(id == R.id.name ? primary : secondary);
                if (mFloatingPresentation) {
                    text.setTextSize(id == R.id.name ? FloatingUiStyle.BODY_SP : FloatingUiStyle.SECONDARY_SP);
                    if (id == R.id.name) text.setMaxLines(2);
                }
            }
        }
        int[] iconIds = {R.id.more, R.id.run, R.id.build, R.id.sync, R.id.back, R.id.collapse, R.id.order, R.id.sort};
        for (int id : iconIds) {
            View icon = row.findViewById(id);
            if (icon instanceof ImageView) {
                androidx.core.widget.ImageViewCompat.setImageTintList((ImageView) icon,
                        android.content.res.ColorStateList.valueOf(secondary));
                if (mFloatingPresentation) {
                    icon.setBackground(FloatingUiStyle.actionBackground(getContext(), android.graphics.Color.TRANSPARENT, FloatingUiStyle.ROW_RADIUS_DP));
                    icon.setMinimumHeight(fdp(FloatingUiStyle.TOUCH_TARGET_DP));
                }
            }
        }
    }

    private void initExplorerItemListView() {
        mExplorerItemListView.setAdapter(mExplorerAdapter);
        // 滚动停止时实时记录当前位置，任何时刻重载/返回都能恢复（不再依赖“离开时保存”）。
        mExplorerItemListView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    saveScrollPosition();
                }
                if (mOnScrollStateChangedCallback != null) {
                    mOnScrollStateChangedCallback.onScrollStateChanged(
                            newState != RecyclerView.SCROLL_STATE_IDLE);
                }
            }
        });
        WrapContentGridLayoutManger manager = new WrapContentGridLayoutManger(getContext(), 2);
        manager.setDebugInfo("ExplorerView");
        manager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                //For directories
                if (position < mExplorerItemList.groupCount()) {
                    return mDirectorySpanSize;
                }
                //For files and category
                return 2;
            }
        });
        mExplorerItemListView.setLayoutManager(manager);
    }

    @SuppressLint("CheckResult")
    private void loadItemList() {
        if (mExplorer == null || mCurrentPageState.page == null) return;
        removeCallbacks(mFloatingReload);
        final int generation = ++mLoadGeneration;
        if (mLoadDisposable != null) mLoadDisposable.dispose();
        final ExplorerPageState pageState = mCurrentPageState;
        final Function<ExplorerItem, Boolean> filter = mFilter;
        final ExplorerItemList pending = new ExplorerItemList();
        ExplorerItemList.SortConfig config = new ExplorerItemList.SortConfig();
        config.setDirSortType(mExplorerItemList.getDirSortType());
        config.setFileSortType(mExplorerItemList.getFileSortType());
        config.setDirSortedAscending(mExplorerItemList.isDirSortedAscending());
        config.setFileSortedAscending(mExplorerItemList.isFileSortedAscending());
        pending.setSortConfig(config);
        mReloadOnAttach = false;
        setRefreshing(true);
        floatingStatus("正在读取文件", pageState.page.getPath(), false);
        // The process-wide Explorer cache only observes its own mutation events. A new
        // overlay must see files created/deleted by MCP, ADB or another file manager too.
        // Read this directory once directly; posting an invalidation event would reload twice.
        io.reactivex.Single<? extends ExplorerPage> children = mFloatingPresentation
                ? mExplorer.getProvider().getExplorerPage(pageState.page)
                : mExplorer.fetchChildren(pageState.page);
        mLoadDisposable = children
                .subscribeOn(Schedulers.io())
                // Explorer marshals its cache update to main; move iteration/filtering back off UI.
                .observeOn(Schedulers.io())
                .flatMapObservable(page -> {
                    return Observable.fromIterable(page);
                })
                .filter(f -> filter == null || filter.apply(f))
                .collectInto(pending, ExplorerItemList::add)
                .doOnSuccess(ExplorerItemList::sort)
                .map(list -> new LoadedRows(list, mFloatingPresentation
                        ? captureFloatingRows(list, getResources()) : Collections.emptyMap()))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(loaded -> {
                    if (generation != mLoadGeneration || pageState != mCurrentPageState) return;
                    mFloatingRows = loaded.rows;
                    mFloatingDirectoryItems = mFloatingPresentation ? loaded.items : null;
                    mExplorerItemList = mFloatingPresentation ? filterFloatingDirectory(loaded.items) : loaded.items;
                    mDisplayedPageState = pageState;
                    mExplorerAdapter.notifyDataSetChanged();
                    mPinnedCategoryHolder.bind(true, 0);
                    setRefreshing(false);
                    if (mFloatingPresentation) updateFloatingStatus(loaded.items);
                    int scrollY = mCurrentPageState.scrollY;
                    Log.d(LOG_TAG, "loadItemList done, restore scrollY=" + scrollY);
                    // Queue the exact row AND pixel offset for the next layout. A delayed second
                    // scroll can otherwise overwrite a user gesture or a different page's position.
                    ((LinearLayoutManager) mExplorerItemListView.getLayoutManager())
                            .scrollToPositionWithOffset(scrollY, pageState.scrollOffset);
                    revealPendingItem();
                }, error -> {
                    if (generation != mLoadGeneration) return;
                    setRefreshing(false);
                    floatingStatus("无法读取文件夹", "请检查存储权限或目录是否可用，再点重试。\n" + pageState.page.getPath(), true);
                    android.widget.Toast.makeText(getContext(), error.getMessage(), android.widget.Toast.LENGTH_SHORT).show();
                });
    }

    private void revealPendingItem() {
        if (mPendingHighlightPath == null) return;
        int position = findAdapterPositionByPath(mPendingHighlightPath);
        if (position < 0) return;
        final int generation = mLoadGeneration;
        String highlightedPath = mPendingHighlightPath;
        ((LinearLayoutManager) mExplorerItemListView.getLayoutManager()).scrollToPositionWithOffset(position, 0);
        mExplorerAdapter.notifyItemChanged(position);
        postDelayed(() -> {
            if (generation != mLoadGeneration) return;
            if (!highlightedPath.equals(mPendingHighlightPath)) return;
            mPendingHighlightPath = null;
            int currentPosition = findAdapterPositionByPath(highlightedPath);
            if (currentPosition >= 0) mExplorerAdapter.notifyItemChanged(currentPosition);
        }, 2200);
    }

    private int findAdapterPositionByPath(String path) {
        for (int i = 0; i < mExplorerItemList.groupCount(); i++) {
            if (samePath(path, mExplorerItemList.getItemGroup(i).getPath())) return i;
        }
        for (int i = 0; i < mExplorerItemList.itemCount(); i++) {
            if (samePath(path, mExplorerItemList.getItem(i).getPath())) {
                return mExplorerItemList.groupCount() + i;
            }
        }
        return -1;
    }

    private boolean samePath(String first, String second) {
        try {
            return new File(first).getCanonicalPath().equals(new File(second).getCanonicalPath());
        } catch (java.io.IOException | SecurityException ignored) {
            return first.equals(second);
        }
    }

    private void applyPendingHighlight(View itemView, String path) {
        if (mPendingHighlightPath != null && samePath(mPendingHighlightPath, path)) {
            int primary = MaterialColors.getColor(this,
                    com.google.android.material.R.attr.colorPrimary);
            itemView.setBackgroundColor(ColorUtils.setAlphaComponent(primary, 62));
            return;
        }
        TypedValue selectable = new TypedValue();
        if (getContext().getTheme().resolveAttribute(
                android.R.attr.selectableItemBackground, selectable, true)
                && selectable.resourceId != 0) {
            itemView.setBackgroundResource(selectable.resourceId);
        } else {
            itemView.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        }
    }

    @Subscribe
    public void onExplorerChange(ExplorerChangeEvent event) {
        Log.d(LOG_TAG, "on explorer change: " + event);
        if (mFloatingPresentation) {
            String path = mCurrentPageState.page.getPath();
            ExplorerItem changed = event.getItem();
            if (event.getAction() == ExplorerChangeEvent.ALL
                    || (event.getPage() != null && path.equals(event.getPage().getPath()))
                    || (changed != null && path.equals(changed.getPath()))) {
                // Coalesce multi-file operations; the new sorted list and metadata arrive atomically.
                removeCallbacks(mFloatingReload);
                postDelayed(mFloatingReload, 70);
            }
            return;
        }
        if ((event.getAction() == ExplorerChangeEvent.ALL)) {
            reload();
            return;
        }
        String currentDirPath = mCurrentPageState.page.getPath();
        String changedDirPath = event.getPage().getPath();
        ExplorerItem item = event.getItem();
        String changedItemPath = item == null ? null : item.getPath();
        if (currentDirPath.equals(changedItemPath) || (currentDirPath.equals(changedDirPath) &&
                event.getAction() == ExplorerChangeEvent.CHILDREN_CHANGE)) {
            reload();
            return;
        }
        if (currentDirPath.equals(changedDirPath)) {
            int i;
            switch (event.getAction()) {
                case ExplorerChangeEvent.CHANGE:
                    i = mExplorerItemList.update(item, event.getNewItem());
                    if (i >= 0) {
                        mExplorerAdapter.notifyItemChanged(item, i);
                    }
                    break;
                case ExplorerChangeEvent.CREATE:
                    mExplorerItemList.insertAtFront(event.getNewItem());
                    mExplorerAdapter.notifyItemInserted(event.getNewItem(), 0);
                    break;
                case ExplorerChangeEvent.REMOVE:
                    i = mExplorerItemList.remove(item);
                    if (i >= 0) {
                        mExplorerAdapter.notifyItemRemoved(item, i);
                    }
                    break;
            }
        }
    }

    @Override
    public void onRefresh() {
        mExplorer.notifyChildrenChanged(mCurrentPageState.page);
        if (mFloatingPresentation) mPreparedProjectPath = null;
        else mProjectToolbar.refresh();
    }


    public ScriptFile getCurrentDirectory() {
        return getCurrentPage().toScriptFile();
    }

    @Override
    public boolean onMenuItemClick(MenuItem item) {
        return performExplorerAction(item.getItemId());
    }

    public boolean performExplorerAction(int itemId) {
        if (itemId == HOSTED_RUN) return launchHosted(mSelectedItem);
        if (itemId == R.id.preview_markdown) {
            if (FileOpenRouter.previewMarkdown(getContext(), mSelectedItem)) notifyOperated();
        } else if (itemId == R.id.edit_markdown) {
            if (FileOpenRouter.editMarkdown(getContext(), mSelectedItem)) notifyOperated();
        } else if (itemId == R.id.floating_file_edit) {
            openFloatingEditor(mSelectedItem);
        } else if (itemId == R.id.rename) {
            new ScriptOperations(getContext(), this, getCurrentPage())
                    .rename((ExplorerFileItem) mSelectedItem)
                    .subscribe(Observers.emptyObserver());
        } else if (itemId == R.id.delete) {
            new ScriptOperations(getContext(), this, getCurrentPage())
                    .delete(mSelectedItem.toScriptFile());
        } else if (itemId == R.id.run_repeatedly) {
            new ScriptLoopDialog(getContext(), mSelectedItem.toScriptFile())
                    .show();
            notifyOperated();
        } else if (itemId == R.id.create_shortcut) {
            new ScriptOperations(getContext(), this, getCurrentPage())
                    .createShortcut(mSelectedItem.toScriptFile());
        } else if (itemId == R.id.open_by_other_apps) {
            Scripts.INSTANCE.openByOtherApps(mSelectedItem.toScriptFile());
            notifyOperated();
        } else if (itemId == R.id.send) {
            shareItem(mSelectedItem.toScriptFile());
            notifyOperated();
        } else if (itemId == R.id.timed_task) {
            new ScriptOperations(getContext(), this, getCurrentPage())
                    .timedTask(mSelectedItem.toScriptFile());
            notifyOperated();
        } else if (itemId == R.id.action_build_apk) {
            Intent intent = new Intent(getContext(), BuildActivity.class);
            intent.putExtra(BuildActivity.EXTRA_SOURCE, mSelectedItem.getPath());
            if (!(getContext() instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            getContext().startActivity(intent);
            notifyOperated();
        } else if (itemId == R.id.action_sort_by_date) {
            sort(ExplorerItemList.SORT_TYPE_DATE);
        } else if (itemId == R.id.action_sort_by_type) {
            sort(ExplorerItemList.SORT_TYPE_TYPE);
        } else if (itemId == R.id.action_sort_by_name) {
            sort(ExplorerItemList.SORT_TYPE_NAME);
        } else if (itemId == R.id.action_sort_by_size) {
            sort(ExplorerItemList.SORT_TYPE_SIZE);
        } else if (itemId == R.id.reset) {
            // Serialize single-item restores with "reset all" and cancel UI delivery on detach.
            if (mSampleReset != null && !mSampleReset.isDisposed()) return true;
            mSampleReset = Explorers.Providers.workspace().resetSample(mSelectedItem.toScriptFile())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(ignored -> {
                        Snackbar.make(this, R.string.text_reset_succeed, Snackbar.LENGTH_SHORT).show();
                    }, Observers.toastMessage());
        } else if (itemId == R.id.reset_all) {
            confirmResetAllSamples();
        } else {
            return false;
        }
        return true;
    }

    private void confirmResetAllSamples() {
        new androidx.appcompat.app.AlertDialog.Builder(getContext())
                .setTitle(R.string.text_reset_all_samples)
                .setMessage(R.string.text_reset_all_samples_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.text_reset_to_initial_content,
                        (dialog, which) -> resetAllSamples())
                .show();
    }

    private void resetAllSamples() {
        if (mSampleReset != null && !mSampleReset.isDisposed()) return;
        Snackbar.make(this, R.string.text_reset_all_samples_running, Snackbar.LENGTH_SHORT).show();
        mSampleReset = Explorers.Providers.workspace().resetAllSamples()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(count -> {
                    Snackbar.make(this,
                            getResources().getString(R.string.text_reset_all_samples_done, count),
                            Snackbar.LENGTH_LONG).show();
                    notifyOperated();
                }, Observers.toastMessage());
    }

    private boolean showFloatingActionMenu(int[] ids, String[] labels, String title) {
        return mFloatingPresentation && mFloatingMenuPresenter != null
                && mFloatingMenuPresenter.show(ids, labels, title);
    }

    private void showProjectActions() {
        prepareCurrentProject();
        mProjectToolbar.edit();
    }

    private void prepareCurrentProject() {
        if (!(mCurrentPageState.page instanceof ExplorerProjectPage)) return;
        String path = mCurrentPageState.page.getPath();
        if (!path.equals(mPreparedProjectPath)) {
            mProjectToolbar.setProject(mCurrentPageState.page.toScriptFile());
            mPreparedProjectPath = path;
        }
    }

    private void shareItem(ScriptFile file) {
        Context context = getContext();
        while (!(context instanceof Activity) && context instanceof ContextWrapper) {
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == context) break;
            context = base;
        }
        Scripts.INSTANCE.send(file, context);
    }

    protected void notifyOperated() {
        if (mOnItemOperatedListener != null) {
            mOnItemOperatedListener.OnItemOperated(mSelectedItem);
        }
    }

    @SuppressLint("CheckResult")
    private void sort(final int sortType) {
        if (mFloatingPresentation) {
            mExplorerItemList.getSortConfig().setDirSortType(sortType);
            mExplorerItemList.getSortConfig().setFileSortType(sortType);
            reload();
            return;
        }
        setRefreshing(true);
        Observable.fromCallable(() -> {
            mExplorerItemList.sortAll(sortType);
            return mExplorerItemList;
        })

                .subscribeOn(Schedulers.computation())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(o -> {
                    mExplorerAdapter.notifyDataSetChanged();
                    setRefreshing(false);
                });
    }


    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mFloatingPresentation) AppThemeRepository.get(getContext()).addListener(mFloatingThemeListener);
        if (mExplorer != null) {
            mExplorer.registerChangeListener(this);
            if (mReloadOnAttach) loadItemList();
        }

    }

    @Override
    protected void onDetachedFromWindow() {
        saveScrollPosition();
        AppThemeRepository.get(getContext()).removeListener(mFloatingThemeListener);
        removeCallbacks(mFloatingReload);
        if (mSampleReset != null) mSampleReset.dispose();
        super.onDetachedFromWindow();
        mLoadGeneration++;
        // A real reattach must also catch changes made while this view had no listener.
        // The first attach still does not reload a pre-show request that already completed.
        mReloadOnAttach = mExplorer != null;
        if (mLoadDisposable != null) mLoadDisposable.dispose();
        if (mExplorer != null) mExplorer.unregisterChangeListener(this);
    }


    protected BindableViewHolder<?> onCreateViewHolder(LayoutInflater inflater, ViewGroup parent, int viewType) {
        if (mFloatingPresentation && viewType != VIEW_TYPE_CATEGORY) {
            return new FloatingRowViewHolder(inflater.inflate(R.layout.floating_explorer_row, parent, false));
        }
        if (viewType == VIEW_TYPE_ITEM) {
            return new ExplorerItemViewHolder(inflater.inflate(R.layout.script_file_list_file, parent, false));
        } else if (viewType == VIEW_TYPE_PAGE) {
            return new ExplorerPageViewHolder(inflater.inflate(R.layout.script_file_list_directory, parent, false));
        } else {
            return new CategoryViewHolder(inflater.inflate(R.layout.script_file_list_category, parent, false));
        }
    }

    protected RecyclerView getExplorerItemListView() {
        return mExplorerItemListView;
    }

    /** 列表滚动状态回调（true = 正在滚动）：主界面用它让悬浮按钮随滚动收起。 */
    public interface OnScrollStateChangedCallback {
        void onScrollStateChanged(boolean scrolling);
    }

    private OnScrollStateChangedCallback mOnScrollStateChangedCallback;

    public void setOnScrollStateChangedCallback(OnScrollStateChangedCallback callback) {
        mOnScrollStateChangedCallback = callback;
    }

    private class ExplorerAdapter extends RecyclerView.Adapter<BindableViewHolder<?>> {

        @Override
        public BindableViewHolder<?> onCreateViewHolder(ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(getContext());
            return ExplorerView.this.onCreateViewHolder(inflater, parent, viewType);
        }

        @SuppressWarnings("unchecked")
        @Override
        public void onBindViewHolder(BindableViewHolder<?> holder, int position) {
            if (!mFloatingPresentation || getItemViewType(position) == VIEW_TYPE_CATEGORY)
                applyRowTheme(holder.itemView, getItemViewType(position) == VIEW_TYPE_CATEGORY);
            BindableViewHolder bindableViewHolder = (BindableViewHolder) holder;
            if (position < mExplorerItemList.groupCount()) {
                bindableViewHolder.bind(mExplorerItemList.getItemGroup(position), position);
                return;
            }
            bindableViewHolder.bind(mExplorerItemList.getItem(
                    position - mExplorerItemList.groupCount()), position);
        }

        @Override
        public int getItemViewType(int position) {
            if (position < mExplorerItemList.groupCount()) {
                return VIEW_TYPE_PAGE;
            } else {
                return VIEW_TYPE_ITEM;
            }
        }

        int getItemPosition(ExplorerItem item, int i) {
            if (item instanceof ExplorerPage) {
                return i;
            }
            return i + mExplorerItemList.groupCount();
        }

        public void notifyItemChanged(ExplorerItem item, int i) {
            notifyItemChanged(getItemPosition(item, i));
        }

        public void notifyItemRemoved(ExplorerItem item, int i) {
            notifyItemRemoved(getItemPosition(item, i));
        }

        public void notifyItemInserted(ExplorerItem item, int i) {
            notifyItemInserted(getItemPosition(item, i));
        }

        @Override
        public int getItemCount() {
            return mExplorerItemList.count();
        }
    }

    private static final class FloatingRow {
        final String name, searchName, description;
        final boolean directory, project, editable, runnable;
        final FloatingExplorerFilePolicy.Icon icon;

        FloatingRow(ExplorerItem item, DateFormat dates, Resources resources) {
            name = ExplorerViewHelper.getDisplayName(item);
            searchName = name.toLowerCase(Locale.ROOT);
            directory = item instanceof ExplorerPage;
            project = item instanceof ExplorerProjectPage;
            editable = !directory && FloatingExplorerFilePolicy.editable(name);
            runnable = project || (!directory && FloatingExplorerFilePolicy.runnable(name));
            String summary = FloatingExplorerFilePolicy.description(directory, project,
                    directory ? 0 : item.getSize());
            String date = FloatingExplorerFilePolicy.modifiedDate(item.lastModified(), dates);
            description = date.isEmpty() ? summary : resources.getString(R.string.text_file_modified, summary, date);
            icon = FloatingExplorerFilePolicy.icon(name, directory, project);
        }
    }

    private static final class LoadedRows {
        final ExplorerItemList items;
        final Map<String, FloatingRow> rows;
        LoadedRows(ExplorerItemList items, Map<String, FloatingRow> rows) {
            this.items = items;
            this.rows = rows;
        }
    }

    /** Read filesystem attributes once on the loader, never from RecyclerView binding. */
    private static Map<String, FloatingRow> captureFloatingRows(ExplorerItemList items, Resources resources) {
        Map<String, FloatingRow> rows = new HashMap<>(items.count());
        DateFormat dates = FloatingExplorerFilePolicy.modifiedDateFormat(Locale.getDefault());
        for (int i = 0; i < items.groupCount(); i++) {
            if (Thread.currentThread().isInterrupted()) return Collections.emptyMap();
            ExplorerItem item = items.getItemGroup(i);
            rows.put(item.getPath(), new FloatingRow(item, dates, resources));
        }
        for (int i = 0; i < items.itemCount(); i++) {
            if (Thread.currentThread().isInterrupted()) return Collections.emptyMap();
            ExplorerItem item = items.getItem(i);
            rows.put(item.getPath(), new FloatingRow(item, dates, resources));
        }
        return rows;
    }

    private int floatingIcon(FloatingExplorerFilePolicy.Icon icon) {
        switch (icon) {
            case FOLDER: return R.drawable.ic_folder_outline_24dp;
            case PROJECT: return R.drawable.ic_floating_project;
            case CODE: return R.drawable.ic_code_file_24dp;
            case JSON: return R.drawable.ic_json_file_24dp;
            case WEB: return R.drawable.ic_floating_web;
            case TERMINAL: return R.drawable.ic_floating_terminal;
            case TOUCH: return R.drawable.ic_floating_touch;
            case IMAGE: return R.drawable.ic_floating_image;
            case AUDIO: return R.drawable.ic_floating_audio;
            case VIDEO: return R.drawable.ic_floating_video;
            case ARCHIVE: return R.drawable.ic_floating_archive;
            case APK: return R.drawable.ic_apk_file_24dp;
            case BINARY: return R.drawable.ic_floating_binary;
            default: return R.drawable.ic_floating_document;
        }
    }

    private static boolean canHost(ExplorerItem item) {
        return item != null && FloatingExplorerFilePolicy.hostable(
                item.getName(), item instanceof ExplorerPage, item instanceof ExplorerProjectPage);
    }

    private boolean launchHosted(ExplorerItem item) {
        if (!canHost(item)) return false;
        mSelectedItem = item;
        File file = new File(item.getPath());
        if (mFloatingPresentation) {
            ManualViewHost.launch(getContext(), file, RunRequest.Origin.FLOATING);
        } else {
            ManualViewHost.launch(getContext(), file);
        }
        notifyOperated();
        return true;
    }

    private void runFloatingItem(ExplorerItem item) {
        mSelectedItem = item;
        if (item instanceof ExplorerProjectPage) {
            try {
                new com.stardust.autojs.project.ProjectLauncher(item.getPath())
                        .launch(com.jdkshen.aijspro.autojs.AutoJs.getInstance().getScriptEngineService());
            } catch (Exception error) {
                android.widget.Toast.makeText(getContext(), error.getMessage(), android.widget.Toast.LENGTH_LONG).show();
                return;
            }
        } else if (FloatingExplorerFilePolicy.runnable(item.getName())) {
            if (!com.jdkshen.aijspro.external.HostScripts.runScript(getContext(), item.getPath())) {
                android.widget.Toast.makeText(getContext(), "无法启动脚本，请检查运行服务或脚本文件", android.widget.Toast.LENGTH_LONG).show();
                return;
            }
        } else return;
        notifyOperated();
    }

    private void showFloatingItemOptions(ExplorerItem item, View anchor) {
        mSelectedItem = item;
        ArrayList<Integer> actions = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        boolean directory = item instanceof ExplorerPage;
        if (item instanceof ExplorerSamplePage) {
            actions.add(R.id.reset_all);
            labels.add(getResources().getString(R.string.text_reset_all_samples));
        } else {
            if (!directory && mFloatingFileManager && MarkdownPreviewActivity.supports(item.getName())) {
                addMarkdownActions(actions, labels);
            } else if (!directory && mFloatingFileManager && FloatingExplorerFilePolicy.runnable(item.getName())
                    && FloatingExplorerFilePolicy.editable(item.getName())) {
                actions.add(R.id.floating_file_edit);
                labels.add(getResources().getString(R.string.text_edit));
            }
            if (canHost(item)) {
                actions.add(HOSTED_RUN);
                labels.add(HOSTED_RUN_LABEL);
            }
            if (!directory && FloatingExplorerFilePolicy.runnable(item.getName())) {
                // These two legacy operations still create ScriptFile sources directly.
                // Do not send mjs/XML/uppercase names into the recorded-script fallback.
                boolean legacySource = item.getName().endsWith(".js") || item.getName().endsWith(".auto");
                if (legacySource) {
                    actions.add(R.id.run_repeatedly); labels.add(getResources().getString(R.string.text_run_repeatedly));
                }
                actions.add(R.id.timed_task); labels.add(getResources().getString(R.string.text_timed_task));
                if (legacySource) {
                    actions.add(R.id.create_shortcut); labels.add(getResources().getString(R.string.text_send_shortcut));
                }
                if (FloatingExplorerFilePolicy.extension(item.getName()).matches("js|mjs")) {
                    actions.add(R.id.action_build_apk); labels.add(getResources().getString(R.string.text_build_apk));
                }
            }
            if (item.canRename()) { actions.add(R.id.rename); labels.add(getResources().getString(R.string.text_rename)); }
            if (item.canDelete()) { actions.add(R.id.delete); labels.add(getResources().getString(R.string.text_delete)); }
            if (!directory || item instanceof ExplorerProjectPage) {
                actions.add(R.id.send); labels.add(getResources().getString(directory ? R.string.text_share_project : R.string.text_send));
            }
            if (!directory) {
                actions.add(R.id.open_by_other_apps); labels.add(getResources().getString(R.string.text_open_by_other_apps));
            }
            if (item instanceof ExplorerSampleItem) {
                actions.add(R.id.reset); labels.add(getResources().getString(R.string.text_reset_to_initial_content));
            }
        }
        showFileActionMenu(item, anchor, actions, labels);
    }

    private void openFloatingEditor(ExplorerItem item) {
        if (item == null || !FloatingExplorerFilePolicy.editable(item.getName())) return;
        if (MarkdownPreviewActivity.supports(item.getName())) {
            if (FileOpenRouter.editMarkdown(getContext(), item)) notifyOperated();
            return;
        }
        Intent intent = com.jdkshen.aijspro.ui.editor.ProCodeEditorActivity.intent(getContext(), new File(item.getPath()));
        if (!(getContext() instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            getContext().startActivity(intent);
            notifyOperated();
        } catch (RuntimeException error) {
            Log.w(LOG_TAG, "Unable to open floating editor", error);
            android.widget.Toast.makeText(getContext(), "无法打开编辑器", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void addMarkdownActions(ArrayList<Integer> actions, ArrayList<String> labels) {
        actions.add(R.id.preview_markdown);
        labels.add(getResources().getString(R.string.text_preview_markdown));
        actions.add(R.id.edit_markdown);
        labels.add(getResources().getString(R.string.text_edit));
    }

    private void showFileActionMenu(ExplorerItem item, View anchor, ArrayList<Integer> actions,
                                    ArrayList<String> labels) {
        int[] ids = new int[actions.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = actions.get(i);
        if (showFloatingActionMenu(ids, labels.toArray(new String[0]), ExplorerViewHelper.getDisplayName(item))) return;
        PopupMenu menu = new PopupMenu(getContext(), anchor);
        for (int i = 0; i < ids.length; i++) menu.getMenu().add(0, ids[i], i, labels.get(i));
        menu.setOnMenuItemClickListener(ExplorerView.this);
        menu.show();
    }

    private class FloatingRowViewHolder extends BindableViewHolder<ExplorerItem> {
        private final TextView name, description;
        private final ImageView icon, edit, run, more;
        private final View iconContainer;
        private final GradientDrawable iconBackground = new GradientDrawable();
        private final GradientDrawable rowBackground = new GradientDrawable();
        private ExplorerItem item;
        private FloatingRow row;
        private AppThemePalette appliedPalette;
        private int appliedIcon;

        FloatingRowViewHolder(View view) {
            super(view);
            name = view.findViewById(R.id.name);
            description = view.findViewById(R.id.desc);
            description.setMaxLines(Integer.MAX_VALUE);
            description.setEllipsize(null);
            iconContainer = view.findViewById(R.id.floating_file_icon_container);
            icon = view.findViewById(R.id.icon);
            edit = view.findViewById(R.id.floating_file_edit);
            run = view.findViewById(R.id.run);
            more = view.findViewById(R.id.more);
            iconBackground.setCornerRadius(fdp(12));
            rowBackground.setCornerRadius(fdp(12));
            iconContainer.setBackground(iconBackground);
            view.setOnClickListener(ignored -> open());
            edit.setOnClickListener(ignored -> edit());
            run.setOnClickListener(ignored -> runFloatingItem(item));
            run.setOnLongClickListener(ignored -> launchHosted(item));
            more.setOnClickListener(ignored -> showFloatingItemOptions(item, more));
        }

        @Override public void bind(ExplorerItem item, int position) {
            this.item = item;
            row = mFloatingRows.get(item.getPath());
            if (row == null) return; // Rows and their immutable metadata are published together.
            name.setText(row.name);
            description.setText(row.description);
            edit.setVisibility(row.editable && (!mFloatingFileManager || !row.runnable) ? VISIBLE : GONE);
            run.setVisibility(row.runnable ? VISIBLE : GONE);
            int iconResource = floatingIcon(row.icon);
            if (appliedIcon != iconResource) {
                appliedIcon = iconResource;
                icon.setImageResource(iconResource);
            }
            edit.setContentDescription("编辑：" + row.name);
            run.setContentDescription("运行：" + row.name);
            more.setContentDescription("更多操作：" + row.name);
            AppThemePalette palette = FloatingUiStyle.palette(getContext());
            if (appliedPalette != palette) {
                appliedPalette = palette;
                name.setTextColor(palette.textPrimary);
                description.setTextColor(palette.textSecondary);
                for (ImageView action : new ImageView[]{edit, run, more}) {
                    action.setImageTintList(android.content.res.ColorStateList.valueOf(palette.textSecondary));
                    action.setBackground(FloatingUiStyle.actionBackground(getContext(), android.graphics.Color.TRANSPARENT, 12));
                }
                run.setImageTintList(android.content.res.ColorStateList.valueOf(palette.accent));
                viewBackground(palette);
            }
            int tint;
            switch (row.icon) {
                case FOLDER: tint = palette.isDark ? 0xFF9BB9DC : 0xFF52749D; break;
                case TOUCH: case IMAGE: case AUDIO: case VIDEO:
                    tint = FloatingUiStyle.workspaceTertiary(palette.isDark); break;
                case DOCUMENT: case ARCHIVE: case BINARY: tint = palette.textSecondary; break;
                default: tint = FloatingUiStyle.accentText(palette);
            }
            icon.setImageTintList(android.content.res.ColorStateList.valueOf(tint));
            iconBackground.setColor(ColorUtils.compositeColors(ColorUtils.setAlphaComponent(tint, palette.isDark ? 31 : 18), FloatingUiStyle.workspaceSurface(palette.isDark)));
            iconBackground.setStroke(fdp(1), ColorUtils.setAlphaComponent(tint, 33));
            boolean highlighted = mPendingHighlightPath != null && samePath(mPendingHighlightPath, item.getPath());
            rowBackground.setColor(highlighted ? palette.accentMuted : palette.surfaceSecondary);
        }

        private void viewBackground(AppThemePalette palette) {
            itemView.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(palette.rowPressed), rowBackground, null));
        }

        private void open() {
            if (row == null) return;
            if (row.directory) { enterDirectChildPage((ExplorerPage) item); return; }
            saveScrollPosition();
            mSelectedItem = item;
            if (mFloatingFileManager && MarkdownPreviewActivity.supports(item.getName())) {
                performExplorerAction(R.id.preview_markdown);
                return;
            }
            if (mFloatingFileManager && row.editable) {
                if (mOnItemClickListener != null) mOnItemClickListener.onItemClick(itemView, item);
            } else if (row.runnable) {
                if (!mFloatingFileManager && mOnItemClickListener != null)
                    mOnItemClickListener.onItemClick(itemView, item);
                else {
                    runFloatingItem(item);
                    return;
                }
            } else if (mFloatingFileManager) {
                if (ImagePreviewActivity.supports(item.getName())) {
                    try {
                        ImagePreviewActivity.open(getContext(), new File(item.getPath()));
                    } catch (IOException | android.content.ActivityNotFoundException error) {
                        android.widget.Toast.makeText(getContext(), "无法预览图片：" + error.getMessage(),
                                android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                } else {
                    Scripts.INSTANCE.openByOtherApps(item.toScriptFile());
                }
            } else {
                android.widget.Toast.makeText(getContext(), "此文件不能直接运行，请从文件管理打开", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            notifyOperated();
        }

        private void edit() {
            if (row == null || !row.editable) return;
            mSelectedItem = item;
            openFloatingEditor(item);
        }
    }

    protected class ExplorerItemViewHolder extends BindableViewHolder<ExplorerItem> {

        TextView mName;
        TextView mFirstChar;
        TextView mDesc;
        View mOptions;
        View mRun;

        GradientDrawable mFirstCharBackground;
        private ExplorerItem mExplorerItem;

        ExplorerItemViewHolder(View itemView) {
            super(itemView);
            mName = itemView.findViewById(R.id.name);
            mFirstChar = itemView.findViewById(R.id.first_char);
            mDesc = itemView.findViewById(R.id.desc);
            mOptions = itemView.findViewById(R.id.more);
            mRun = itemView.findViewById(R.id.run);
            mFirstCharBackground = (GradientDrawable) mFirstChar.getBackground().mutate();
            itemView.setOnClickListener(v -> onItemClick());
            mRun.setOnClickListener(v -> run());
            mRun.setOnLongClickListener(v -> launchHosted(mExplorerItem));
            mOptions.setOnClickListener(v -> showOptionMenu());
        }

        @Override
        public void bind(ExplorerItem item, int position) {
            mExplorerItem = item;
            mName.setText(ExplorerViewHelper.getDisplayName(item));
            mDesc.setText(getResources().getString(R.string.text_file_modified,
                    PFiles.getHumanReadableSize(item.getSize()),
                    mItemTimestampFormat.format(new Date(item.lastModified()))));
            mFirstChar.setText(ExplorerViewHelper.getIconText(item));
            mFirstCharBackground.setColor(ExplorerViewHelper.getIconColor(item));
            if (mFloatingPresentation) mFirstCharBackground.setCornerRadius(fdp(FloatingUiStyle.ROW_RADIUS_DP));
            android.widget.ImageView fileIcon = itemView.findViewById(R.id.file_code_icon);
            int fileIconRes = ExplorerViewHelper.getFileIconRes(item);
            fileIcon.setVisibility(fileIconRes != 0 ? VISIBLE : GONE);
            if (fileIconRes != 0) {
                fileIcon.setImageResource(fileIconRes);
            }
            mRun.setVisibility(item.isExecutable() ? VISIBLE : GONE);
            if (mFloatingPresentation) {
                mRun.setContentDescription("运行：" + mName.getText());
                mOptions.setContentDescription("更多操作：" + mName.getText());
            }
            applyPendingHighlight(itemView, item.getPath());
        }

        void onItemClick() {
            saveScrollPosition();
            if (mOnItemClickListener != null) {
                mOnItemClickListener.onItemClick(itemView, mExplorerItem);
            }
            notifyOperated();
        }

        void run() {
            Scripts.INSTANCE.run(new ScriptFile(mExplorerItem.getPath()));
            notifyOperated();
        }

        void showOptionMenu() {
            mSelectedItem = mExplorerItem;
            java.util.ArrayList<Integer> actionIds = new java.util.ArrayList<>();
            java.util.ArrayList<String> labels = new java.util.ArrayList<>();
            boolean markdown = mExplorer == Explorers.workspace()
                    && MarkdownPreviewActivity.supports(mExplorerItem.getName());
            if (markdown) addMarkdownActions(actionIds, labels);
            if (canHost(mExplorerItem)) {
                actionIds.add(HOSTED_RUN);
                labels.add(HOSTED_RUN_LABEL);
            }
            if (mExplorerItem.isExecutable()) {
                addAction(actionIds, labels, R.id.run_repeatedly, R.string.text_run_repeatedly);
                addAction(actionIds, labels, R.id.timed_task, R.string.text_timed_task);
                addAction(actionIds, labels, R.id.create_shortcut, R.string.text_send_shortcut);
                addAction(actionIds, labels, R.id.action_build_apk, R.string.text_build_apk);
            }
            if (mExplorerItem.canRename()) addAction(actionIds, labels, R.id.rename, R.string.text_rename);
            if (mExplorerItem.canDelete()) addAction(actionIds, labels, R.id.delete, R.string.text_delete);
            addAction(actionIds, labels, R.id.send, R.string.text_send);
            addAction(actionIds, labels, R.id.open_by_other_apps, R.string.text_open_by_other_apps);
            if (mExplorerItem instanceof ExplorerSampleItem) {
                addAction(actionIds, labels, R.id.reset, R.string.text_reset_to_initial_content);
            }
            if (markdown) {
                showFileActionMenu(mExplorerItem, mOptions, actionIds, labels);
                return;
            }
            int[] ids = new int[actionIds.size()];
            for (int i = 0; i < ids.length; i++) ids[i] = actionIds.get(i);
            if (showFloatingActionMenu(ids, labels.toArray(new String[0]),
                    ExplorerViewHelper.getDisplayName(mExplorerItem).toString())) return;
            PopupMenu popupMenu = new PopupMenu(getContext(), mOptions);
            popupMenu.inflate(R.menu.menu_script_options);
            Menu menu = popupMenu.getMenu();
            if (canHost(mExplorerItem)) menu.add(0, HOSTED_RUN, 0, HOSTED_RUN_LABEL);
            if (!mExplorerItem.isExecutable()) {
                menu.removeItem(R.id.run_repeatedly);
                menu.removeItem(R.id.more);
            }
            if (!mExplorerItem.canDelete()) {
                menu.removeItem(R.id.delete);
            }
            if (!mExplorerItem.canRename()) {
                menu.removeItem(R.id.rename);
            }
            if (!(mExplorerItem instanceof ExplorerSampleItem)) {
                menu.removeItem(R.id.reset);
            }
            popupMenu.setOnMenuItemClickListener(ExplorerView.this);
            popupMenu.show();
        }

        private void addAction(java.util.List<Integer> ids, java.util.List<String> labels,
                               int id, int labelRes) {
            ids.add(id);
            labels.add(getResources().getString(labelRes));
        }
    }

    protected class ExplorerPageViewHolder extends BindableViewHolder<ExplorerPage> {

        public TextView mName;

        public TextView mDesc;

        public View mOptions;

        public ImageView mIcon;

        private ExplorerPage mExplorerPage;

        ExplorerPageViewHolder(View itemView) {
            super(itemView);
            mName = itemView.findViewById(R.id.name);
            mDesc = itemView.findViewById(R.id.desc);
            mOptions = itemView.findViewById(R.id.more);
            mIcon = itemView.findViewById(R.id.icon);
            itemView.setOnClickListener(v -> onItemClick());
            mOptions.setOnClickListener(v -> showOptionMenu());
        }

        @Override
        public void bind(ExplorerPage data, int position) {
            mName.setText(ExplorerViewHelper.getDisplayName(data));
            mDesc.setText(getResources().getString(R.string.text_directory_modified,
                    mItemTimestampFormat.format(new Date(data.lastModified()))));
            // 「项目」保留专属的紫圆底 + 指南针；「示例代码」入口改用和普通文件夹
            // 同款的蓝圆底 + 文件夹图标，避免它在文件列表里显得突兀。
            boolean isProject = data instanceof ExplorerProjectPage;
            mIcon.setBackgroundResource(isProject
                    ? R.drawable.circle_project
                    : R.drawable.circle_folder);
            mIcon.setImageResource(isProject
                    ? R.drawable.ic_project_compass_24dp
                    : R.drawable.ic_folder_outline_24dp);
            if (mFloatingPresentation) {
                AppThemePalette palette = FloatingUiStyle.palette(getContext());
                mIcon.setBackground(FloatingUiStyle.surface(getContext(),
                        isProject ? palette.surfaceSecondary : palette.accentMuted, FloatingUiStyle.ROW_RADIUS_DP));
                mIcon.setImageTintList(android.content.res.ColorStateList.valueOf(palette.accent));
            }
            mOptions.setVisibility(VISIBLE);
            if (mFloatingPresentation) mOptions.setContentDescription("更多操作：" + mName.getText());
            mExplorerPage = data;
            applyPendingHighlight(itemView, data.getPath());

        }

        void onItemClick() {
            enterDirectChildPage(mExplorerPage);
        }

        void showOptionMenu() {
            mSelectedItem = mExplorerPage;
            if (mExplorerPage instanceof ExplorerSamplePage) {
                // 示例文件夹：只给「重置所有示例」，避免改名/删除把内置示例目录弄丢
                int[] sampleIds = {R.id.reset_all};
                String[] sampleLabels = {getResources().getString(R.string.text_reset_all_samples)};
                if (showFloatingActionMenu(sampleIds, sampleLabels,
                        ExplorerViewHelper.getDisplayName(mExplorerPage).toString())) return;
                PopupMenu sampleMenu = new PopupMenu(getContext(), mOptions);
                sampleMenu.inflate(R.menu.menu_dir_options);
                sampleMenu.getMenu().removeItem(R.id.rename);
                sampleMenu.getMenu().removeItem(R.id.delete);
                sampleMenu.getMenu().removeItem(R.id.send);
                sampleMenu.setOnMenuItemClickListener(ExplorerView.this);
                sampleMenu.show();
                return;
            }
            boolean project = mExplorerPage instanceof ExplorerProjectPage;
            int[] ids = project ? new int[]{HOSTED_RUN, R.id.rename, R.id.delete, R.id.send}
                    : new int[]{R.id.rename, R.id.delete};
            String rename = getResources().getString(R.string.text_rename);
            String delete = getResources().getString(R.string.text_delete);
            String[] labels = project
                    ? new String[]{HOSTED_RUN_LABEL, rename, delete, getResources().getString(R.string.text_share_project)}
                    : new String[]{rename, delete};
            if (showFloatingActionMenu(ids, labels,
                    ExplorerViewHelper.getDisplayName(mExplorerPage).toString())) return;
            PopupMenu popupMenu = new PopupMenu(getContext(), mOptions);
            popupMenu.inflate(R.menu.menu_dir_options);
            if (!project) popupMenu.getMenu().removeItem(R.id.send);
            else popupMenu.getMenu().add(0, HOSTED_RUN, 0, HOSTED_RUN_LABEL);
            popupMenu.setOnMenuItemClickListener(ExplorerView.this);
            popupMenu.show();
        }
    }

    class CategoryViewHolder extends BindableViewHolder<Boolean> {

        TextView mTitle;

        ImageView mSort;

        ImageView mSortOrder;

        ImageView mGoBack;

        ImageView mArrow;

        private boolean mIsDir;

        CategoryViewHolder(View itemView) {
            super(itemView);
            mTitle = itemView.findViewById(R.id.title);
            mTitle.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
            mSort = itemView.findViewById(R.id.sort);
            mSortOrder = itemView.findViewById(R.id.order);
            mGoBack = itemView.findViewById(R.id.back);
            mArrow = itemView.findViewById(R.id.collapse);
            mSortOrder.setOnClickListener(v -> changeSortOrder());
            mSort.setOnClickListener(v -> showSortOptions());
            mGoBack.setOnClickListener(v -> back());
            mArrow.setOnClickListener(v -> openProjectSettings());
            itemView.findViewById(R.id.title_container).setOnClickListener(v -> collapseOrExpand());
        }

        @Override
        public void bind(Boolean isDirCategory, int position) {
            boolean projectPage = mCurrentPageState.page instanceof ExplorerProjectPage;
            if (projectPage) {
                mTitle.setText(buildBreadcrumbTitle());
            } else if (isDirCategory) {
                mTitle.setText(buildBreadcrumbTitle());
            } else {
                mTitle.setText(R.string.text_file);
            }
            if (mFloatingPresentation) mTitle.setContentDescription(mCurrentPageState.page.getPath());
            mIsDir = isDirCategory;
            mArrow.setVisibility(projectPage ? VISIBLE : GONE);
            if (projectPage) mArrow.setImageResource(R.drawable.ic_project_compass_24dp);
            mGoBack.setVisibility(isDirCategory ? VISIBLE : GONE);
            mGoBack.setEnabled(canGoBack());
            mGoBack.setAlpha(canGoBack() ? 1f : 0.38f);
            if (isDirCategory) {
                mArrow.setRotation(mCurrentPageState.dirsCollapsed ? -90 : 0);
                mSortOrder.setImageResource(mExplorerItemList.isDirSortedAscending() ?
                        R.drawable.ic_sort_ascending_24dp : R.drawable.ic_sort_descending_24dp);
            } else {
                mArrow.setRotation(mCurrentPageState.filesCollapsed ? -90 : 0);
                mSortOrder.setImageResource(mExplorerItemList.isFileSortedAscending() ?
                        R.drawable.ic_sort_ascending_24dp : R.drawable.ic_sort_descending_24dp);
            }
        }

        void changeSortOrder() {
            boolean ascending = !mExplorerItemList.isDirSortedAscending();
            mExplorerItemList.setAllSortedAscending(ascending);
            mSortOrder.setImageResource(ascending
                    ? R.drawable.ic_sort_ascending_24dp
                    : R.drawable.ic_sort_descending_24dp);
            sort(mExplorerItemList.getDirSortType());
        }

        void showSortOptions() {
            int[] ids = {
                    R.id.action_sort_by_name,
                    R.id.action_sort_by_date,
                    R.id.action_sort_by_type,
                    R.id.action_sort_by_size
            };
            String[] labels = {
                    getResources().getString(R.string.text_name),
                    getResources().getString(R.string.text_time),
                    getResources().getString(R.string.text_type),
                    getResources().getString(R.string.text_size)
            };
            if (showFloatingActionMenu(ids, labels,
                    getResources().getString(R.string.text_sort))) return;
            PopupMenu popupMenu = new PopupMenu(getContext(), mSort);
            popupMenu.inflate(R.menu.menu_sort_options);
            popupMenu.setOnMenuItemClickListener(ExplorerView.this);
            popupMenu.show();

        }

        void back() {
            if (canGoBack()) {
                goBack();
            }
        }

        void collapseOrExpand() {
            if (mCurrentPageState.page instanceof ExplorerProjectPage) {
                openProjectSettings();
            }
        }

        void openProjectSettings() {
            if (mCurrentPageState.page instanceof ExplorerProjectPage) {
                showProjectActions();
            }
        }
    }

    private static class ExplorerPageState {

        ExplorerPage page;

        boolean dirsCollapsed;

        boolean filesCollapsed;

        int scrollY;

        int scrollOffset;

        ExplorerPageState() {
        }

        ExplorerPageState(ExplorerPage page) {
            this.page = page;
        }
    }
}
