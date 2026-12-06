package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;
import com.stardust.view.accessibility.NodeInfo;
import com.stardust.util.ViewUtil;
import com.jdkshen.aijspro.ui.widget.LevelBeamView;

import java.util.Collections;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.Stack;
import java.util.function.Consumer;

import pl.openrnd.multilevellistview.ItemInfo;
import pl.openrnd.multilevellistview.MultiLevelListAdapter;
import pl.openrnd.multilevellistview.MultiLevelListView;
import pl.openrnd.multilevellistview.NestType;
import pl.openrnd.multilevellistview.OnItemClickListener;

/**
 * Created by Stardust on 2017/3/10.
 */

public class LayoutHierarchyView extends MultiLevelListView {

    public interface OnItemLongClickListener {
        void onItemLongClick(View view, NodeInfo nodeInfo);
    }

    private com.jdkshen.aijspro.theme.AppThemePalette palette;
    private Adapter mAdapter;
    private OnItemLongClickListener mOnItemLongClickListener;
    private java.util.function.Consumer<NodeInfo> mOnNodeSelected;
    public void setOnNodeSelectedListener(java.util.function.Consumer<NodeInfo> listener) { mOnNodeSelected = listener; }
    private Consumer<NodeInfo> mOnNodeActivated;
    void setOnNodeActivatedListener(Consumer<NodeInfo> listener) { mOnNodeActivated = listener; }
    private AdapterView.OnItemLongClickListener mOnItemLongClickListenerProxy = new AdapterView.OnItemLongClickListener() {
        @Override
        public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
            if (mOnItemLongClickListener != null) {
                mOnItemLongClickListener.onItemLongClick(view, ((ViewHolder) view.getTag()).nodeInfo);
                return true;
            }
            return false;
        }

    };

    private Paint mPaint;
    private int[] mBoundsInScreen;
    private int mStatusBarHeight;
    private NodeInfo mClickedNodeInfo;
    private View mClickedView;
    private Drawable mOriginalBackground;

    private boolean mShowClickedNodeBounds;
    private int mClickedColor = Color.TRANSPARENT;
    private NodeInfo mRootNode;
    private InspectorHierarchyFilter<NodeInfo> mFilter;
    private Consumer<NodeInfo> mFilterRootListener;
    private Set<NodeInfo> mInitiallyExpandedNodes = new HashSet<>();
    private int mViewportWidth;
    private Consumer<TreeWidthSpec> mOnWidthMeasurementRequested;
    private TreeWidthSpec mRequestedWidthSpec, mCachedWidthSpec;
    private int mCachedTreeWidth;

    public LayoutHierarchyView(Context context) {
        super(context);
        init();
    }

    public LayoutHierarchyView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public LayoutHierarchyView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init();
    }

    public void setShowClickedNodeBounds(boolean showClickedNodeBounds) {
        mShowClickedNodeBounds = showClickedNodeBounds;
    }

    public void setClickedColor(int clickedColor) {
        mClickedColor = clickedColor;
    }

    private void init() {
        palette = FloatingUiStyle.palette(getContext());
        mClickedColor = palette.accentMuted;
        mAdapter = new Adapter();
        setAdapter(mAdapter);
        setNestType(NestType.MULTIPLE);
        ((ListView) getChildAt(0)).setOnItemLongClickListener(mOnItemLongClickListenerProxy);
        setWillNotDraw(false);
        initPaint();
        setOnItemClickListener(new OnItemClickListener() {
            @Override
            public void onItemClicked(MultiLevelListView parent, View view, Object item, ItemInfo itemInfo) {
                NodeInfo node = (NodeInfo) item;
                setClickedItem(view, node);
                if (mOnNodeActivated != null) mOnNodeActivated.accept(node);
            }

            @Override
            public void onGroupItemClicked(MultiLevelListView parent, View view, Object item, ItemInfo itemInfo) {
                setClickedItem(view, (NodeInfo) item);
            }
        });
    }

    private void setClickedItem(View view, NodeInfo item) {
        mClickedNodeInfo = item;
        mAdapter.notifyDataSetChanged();
        if (mOnNodeSelected != null) mOnNodeSelected.accept(item);
        invalidate();
    }

    private void initPaint() {
        mPaint = new Paint();
        mPaint.setColor(palette.textSecondary);
        mPaint.setStyle(Paint.Style.STROKE);
        mPaint.setAntiAlias(true);
        mPaint.setStrokeWidth(3);
        mStatusBarHeight = ViewUtil.getStatusBarHeight(getContext());
    }

    public Paint getBoundsPaint() {
        return mPaint;
    }

    public void setRootNode(NodeInfo rootNodeInfo) {
        if (mRootNode != rootNodeInfo) mCachedWidthSpec = null;
        mRequestedWidthSpec = null;
        mRootNode = rootNodeInfo;
        mFilter = null;
        mClickedNodeInfo = null;
        mClickedView = null;
        mInitiallyExpandedNodes.clear();
        mAdapter.setDataItems(Collections.singletonList(rootNodeInfo));
        requestLayout();
        invalidate();
        if (mFilterRootListener != null) mFilterRootListener.accept(rootNodeInfo);
    }

    void setFilterRootListener(Consumer<NodeInfo> listener) {
        mFilterRootListener = listener;
        if (listener != null && mRootNode != null) listener.accept(mRootNode);
    }

    void applyHierarchyFilter(NodeInfo root, InspectorHierarchyFilter<NodeInfo> filter) {
        if (mRootNode != root || mFilter == filter) return;
        mFilter = filter;
        if (filter != null && !filter.shows(root)) {
            mAdapter.setDataItems(Collections.emptyList());
        } else {
            if (filter == null && mClickedNodeInfo != null) {
                for (NodeInfo parent = mClickedNodeInfo.getParent(); parent != null; parent = parent.getParent()) {
                    mInitiallyExpandedNodes.add(parent);
                    if (parent == root) break;
                }
            }
            mAdapter.setDataItems(Collections.singletonList(root));
            if (mClickedNodeInfo != null) revealSelection(mClickedNodeInfo);
        }
        invalidate();
    }

    public void setOnItemLongClickListener(final OnItemLongClickListener onNodeInfoSelectListener) {
        mOnItemLongClickListener = onNodeInfoSelectListener;
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        // HorizontalScrollView gives an unspecified width. Measure the ListView against the
        // intended canvas width on the first pass instead of leaving its sole child at zero.
        if (View.MeasureSpec.getMode(widthMeasureSpec) == View.MeasureSpec.UNSPECIFIED)
            widthMeasureSpec = View.MeasureSpec.makeMeasureSpec(getMinimumWidth(), View.MeasureSpec.EXACTLY);
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        requestTreeWidth();
    }

    void setViewportWidth(int width) {
        if (width <= 0 || width == mViewportWidth) return;
        mViewportWidth = width;
        requestLayout();
    }

    void setOnWidthMeasurementRequested(Consumer<TreeWidthSpec> listener) {
        mOnWidthMeasurementRequested = listener;
    }

    private void requestTreeWidth() {
        if (mRootNode == null || mViewportWidth <= 0 || mOnWidthMeasurementRequested == null) return;
        ListView list = (ListView) getChildAt(0);
        View row = list.getChildAt(0);
        // A first measure may precede ListView attaching its first row. Inflating one row
        // still captures themed fonts/sp sizes without inspecting the rest of the tree.
        if (row == null) row = LayoutInflater.from(getContext()).inflate(R.layout.layout_hierarchy_view_item, list, false);
        TextView name = row.findViewById(R.id.dataItemName);
        TextView detail = row.findViewById(R.id.dataItemInfo);
        Paint namePaint = new Paint(name.getPaint());
        // Reserve selected-row width too; selecting a bold row must not rescan the tree.
        namePaint.setTypeface(Typeface.create(namePaint.getTypeface(), Typeface.BOLD));
        TreeWidthSpec spec = new TreeWidthSpec(mRootNode, mViewportWidth,
                getResources().getDisplayMetrics(), namePaint, detail.getPaint());
        if (spec.sameMeasurement(mRequestedWidthSpec)) return;
        mRequestedWidthSpec = spec;
        mOnWidthMeasurementRequested.accept(spec);
    }

    boolean isCurrentWidthSpec(TreeWidthSpec spec) {
        return mRootNode == spec.root && spec.sameMeasurement(mRequestedWidthSpec);
    }

    int cachedTreeWidth(TreeWidthSpec spec) {
        return spec.sameMeasurement(mCachedWidthSpec) ? mCachedTreeWidth : -1;
    }

    boolean cacheTreeWidth(TreeWidthSpec spec, int width) {
        if (!isCurrentWidthSpec(spec)) return false;
        mCachedWidthSpec = spec;
        mCachedTreeWidth = Math.max(spec.viewportWidth, Math.min(spec.maximumWidth, width));
        return true;
    }

    /** Immutable snapshot of row typography and tree identity, safe to measure off-thread. */
    static final class TreeWidthSpec {
        final NodeInfo root;
        final int viewportWidth, maximumWidth;
        private final float density, scaledDensity;
        private final Paint namePaint, detailPaint;
        private final PaintStyle nameStyle, detailStyle;

        TreeWidthSpec(NodeInfo root, int viewportWidth, DisplayMetrics metrics, Paint name, Paint detail) {
            this.root = root;
            this.viewportWidth = viewportWidth;
            density = metrics.density;
            scaledDensity = metrics.scaledDensity;
            maximumWidth = Math.max(viewportWidth, Math.round(1600 * density));
            namePaint = new Paint(name);
            detailPaint = new Paint(detail);
            nameStyle = new PaintStyle(namePaint);
            detailStyle = new PaintStyle(detailPaint);
        }

        boolean sameMeasurement(TreeWidthSpec other) {
            return other != null && root == other.root && viewportWidth == other.viewportWidth
                    && maximumWidth == other.maximumWidth && density == other.density
                    && scaledDensity == other.scaledDensity && nameStyle.matches(other.nameStyle)
                    && detailStyle.matches(other.detailStyle);
        }

        int measure() {
            float width = viewportWidth;
            ArrayDeque<NodeInfo> queue = new ArrayDeque<>();
            IdentityHashMap<NodeInfo, Boolean> seen = new IdentityHashMap<>();
            queue.add(root);
            while (!queue.isEmpty() && width < maximumWidth) {
                if (Thread.currentThread().isInterrupted()) return -1;
                NodeInfo node = queue.removeFirst();
                if (seen.put(node, Boolean.TRUE) != null) continue;
                String name = node.getClassName();
                float text = Math.max(namePaint.measureText(name == null ? "" : name),
                        detailPaint.measureText(rowDetail(node)));
                width = Math.max(width, text + (32 + (Math.max(0, node.getDepth()) + 1f) * 8) * density);
                if (width >= maximumWidth) return maximumWidth;
                for (NodeInfo child : node.getChildren()) if (child != null) queue.addLast(child);
            }
            return Math.min(maximumWidth, (int) Math.ceil(width));
        }
    }

    private static final class PaintStyle {
        private final int flags, hinting;
        private final float size, scale, skew, spacing;
        private final Typeface typeface;
        private final Object locales;
        private final String features, variations;
        private final boolean elegant;

        PaintStyle(Paint paint) {
            flags = paint.getFlags(); hinting = paint.getHinting();
            size = paint.getTextSize(); scale = paint.getTextScaleX();
            skew = paint.getTextSkewX(); spacing = paint.getLetterSpacing();
            typeface = paint.getTypeface();
            locales = android.os.Build.VERSION.SDK_INT >= 24 ? paint.getTextLocales() : paint.getTextLocale();
            features = paint.getFontFeatureSettings();
            variations = android.os.Build.VERSION.SDK_INT >= 26 ? paint.getFontVariationSettings() : null;
            elegant = paint.isElegantTextHeight();
        }

        boolean matches(PaintStyle other) {
            return flags == other.flags && hinting == other.hinting && size == other.size
                    && scale == other.scale && skew == other.skew && spacing == other.spacing
                    && elegant == other.elegant && Objects.equals(typeface, other.typeface)
                    && Objects.equals(locales, other.locales) && Objects.equals(features, other.features)
                    && Objects.equals(variations, other.variations);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (mBoundsInScreen == null) mBoundsInScreen = new int[4];
        getLocationOnScreen(mBoundsInScreen);
        mStatusBarHeight = mBoundsInScreen[1];
        if (mShowClickedNodeBounds && mClickedNodeInfo != null) {
            canvas.save(); canvas.translate(-mBoundsInScreen[0], 0);
            LayoutBoundsView.drawRect(canvas, mClickedNodeInfo.getBoundsInScreen(), mStatusBarHeight, mPaint);
            canvas.restore();
        }
    }

    public void setSelectedNode(NodeInfo selectedNode) {
        if (selectedNode == null) {
            mClickedNodeInfo = null; mClickedView = null;
            mAdapter.notifyDataSetChanged(); invalidate(); return;
        }
        mInitiallyExpandedNodes.clear();
        Stack<NodeInfo> parents = new Stack<>();
        NodeInfo ancestor = selectedNode;
        while (ancestor != null) {
            parents.push(ancestor);
            if (ancestor == mRootNode) break;
            ancestor = ancestor.getParent();
        }
        if (ancestor != mRootNode) return;
        mClickedNodeInfo = selectedNode;
        mInitiallyExpandedNodes.addAll(parents);
        mAdapter.reloadData();
        invalidate();
        revealSelection(selectedNode);
    }

    private void revealSelection(NodeInfo selectedNode) {
        // The adapter expands all ancestors; bring the selected row into view after layout.
        post(() -> {
            if (mClickedNodeInfo != selectedNode) return;
            ListView list = (ListView) getChildAt(0);
            int position = mAdapter.indexOfObject(selectedNode);
            if (position >= 0) list.setSelection(position);
        });
    }

    static String rowDetail(NodeInfo node) {
        String detail = "[" + node.getIndexInParent() + "] depth=" + node.getDepth();
        if (node.getFullId() != null) detail += " id=" + node.getFullId();
        if (!node.getText().isEmpty()) detail += " text=" + node.getText().replace('\n', ' ');
        if (node.getDesc() != null && !node.getDesc().isEmpty()) detail += " desc=" + node.getDesc().replace('\n', ' ');
        detail += " clickable=" + node.getClickable() + " bounds=" + node.getBounds();
        return detail;
    }

    private boolean searchNodeParents(NodeInfo nodeInfo, NodeInfo rootNode, Stack<NodeInfo> stack) {
        stack.push(rootNode);
        if (nodeInfo == rootNode) {
            return true;
        }
        boolean found = false;
        for (NodeInfo child : rootNode.getChildren()) {
            if (searchNodeParents(nodeInfo, child, stack)) {
                found = true;
                break;
            }
        }
        if (!found) {
            stack.pop();
        }
        return found;
    }

    private class ViewHolder {
        TextView nameView;
        TextView infoView;
        ImageView arrowView;
        LevelBeamView levelBeamView;
        NodeInfo nodeInfo;

        ViewHolder(View view) {
            infoView = (TextView) view.findViewById(R.id.dataItemInfo);
            nameView = (TextView) view.findViewById(R.id.dataItemName);
            arrowView = (ImageView) view.findViewById(R.id.dataItemArrow);
            levelBeamView = (LevelBeamView) view.findViewById(R.id.dataItemLevelBeam);
        }
    }


    private class Adapter extends MultiLevelListAdapter {


        @Override
        protected List<?> getSubObjects(Object object) {
            NodeInfo node = (NodeInfo) object;
            return mFilter == null ? node.getChildren() : mFilter.children(node);
        }

        @Override
        protected boolean isExpandable(Object object) {
            return !getSubObjects(object).isEmpty();
        }

        @Override
        protected boolean isInitiallyExpanded(Object object) {
            return mFilter != null || mInitiallyExpandedNodes.contains((NodeInfo) object);
        }

        @Override
        public View getViewForObject(Object object, View convertView, ItemInfo itemInfo) {
            NodeInfo nodeInfo = (NodeInfo) object;
            ViewHolder viewHolder;
            if (convertView == null) {
                convertView = LayoutInflater.from(getContext()).inflate(R.layout.layout_hierarchy_view_item, null);
                viewHolder = new ViewHolder(convertView);
                convertView.setTag(viewHolder);
            } else {
                viewHolder = (ViewHolder) convertView.getTag();
            }

            viewHolder.nameView.setText(nodeInfo.getClassName());
            boolean isMatch = mFilter != null && mFilter.matches(nodeInfo);
            viewHolder.nameView.setTextColor(nodeInfo.getChildren().isEmpty() && !isMatch
                    ? palette.textPrimary : FloatingUiStyle.textAccent(palette.accent, palette.surfacePrimary));
            viewHolder.nameView.setTypeface(null, nodeInfo == mClickedNodeInfo || isMatch
                    ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            viewHolder.nodeInfo = nodeInfo;
            viewHolder.infoView.setText(rowDetail(nodeInfo));
            viewHolder.infoView.setTextColor(palette.textSecondary);
            viewHolder.arrowView.setColorFilter(palette.iconPrimary);

            if (itemInfo.isExpandable() && !isAlwaysExpanded()) {
                viewHolder.arrowView.setVisibility(View.VISIBLE);
                viewHolder.arrowView.setImageResource(itemInfo.isExpanded() ?
                        R.drawable.arrow_up : R.drawable.arrow_down);
            } else {
                viewHolder.arrowView.setVisibility(View.GONE);
            }

            viewHolder.levelBeamView.setLevel(itemInfo.getLevel());
            viewHolder.levelBeamView.setCompact(true);

            convertView.setBackgroundColor(nodeInfo == mClickedNodeInfo ? mClickedColor : Color.TRANSPARENT);
            return convertView;
        }

        private String simplifyClassName(CharSequence className) {
            if (className == null)
                return null;
            String s = className.toString();
            if (s.startsWith("android.widget.")) {
                s = s.substring(15);
            }
            return s;
        }


        private String getItemInfoDsc(ItemInfo itemInfo) {
            StringBuilder builder = new StringBuilder();
            builder.append(String.format(Locale.getDefault(), "level[%d], idx in level[%d/%d]",
                    itemInfo.getLevel() + 1, /*Indexing starts from 0*/
                    itemInfo.getIdxInLevel() + 1 /*Indexing starts from 0*/,
                    itemInfo.getLevelSize()));

            if (itemInfo.isExpandable()) {
                builder.append(String.format(", expanded[%b]", itemInfo.isExpanded()));
            }
            return builder.toString();
        }
    }

}
