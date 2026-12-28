package com.stardust.autojs.core.ui.widget;

import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;

import java.util.HashMap;

import org.mozilla.javascript.NativeArray;
import org.mozilla.javascript.NativeObject;

import com.stardust.autojs.core.looper.MainThreadCallback;
import com.stardust.autojs.core.ui.ViewExtras;
import com.stardust.autojs.core.ui.inflater.DynamicLayoutInflater;
import com.stardust.autojs.core.ui.nativeview.NativeView;
import com.stardust.autojs.core.ui.nativeview.ViewPrototype;
import com.stardust.autojs.runtime.ScriptRuntime;

import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.stardust.autojs.workground.WrapContentLinearLayoutManager;

import androidx.recyclerview.widget.RecyclerView;

/**
 * Created by Stardust on 2018/3/28.
 */

public class JsListView extends RecyclerView {

    public interface DataSourceAdapter {

        int getItemCount(Object dataSource);

        Object getItem(Object dataSource, int i);

        void setDataSource(Object dataSource);
    }

    public interface OnItemTouchListener {
        void onItemClick(JsListView listView, View itemView, Object item, int pos);

        boolean onItemLongClick(JsListView listView, View itemView, Object item, int pos);
    }

    private Node mItemTemplate;
    private DynamicLayoutInflater mDynamicLayoutInflater;
    private ScriptRuntime mScriptRuntime;
    private Object mDataSource;
    private DataSourceAdapter mDataSourceAdapter;
    private OnItemTouchListener mOnItemTouchListener;
    /** 是否自动监听数组变化（装 `Array.observe`）；见 {@link #setDataSource(Object, boolean)}。 */
    private boolean mDataSourceAutoNotify = true;

    public JsListView(Context context, ScriptRuntime scriptRuntime) {
        super(context);
        mScriptRuntime = scriptRuntime;
        init();
    }

    protected void init() {
        setAdapter(new Adapter());
        setLayoutManager(new WrapContentLinearLayoutManager(getContext()));
        // ⚠️ 关掉 item 动画：RecyclerView 默认会给「新增/删除的每一项」都跑一遍动画，
        // 而脚本的列表动辄 notifyItemRangeInserted(0, 10000) —— 一万个动画同时在跑，
        // 主线程直接打满（示例 复杂界面/高性能列表.js 实测：滑动时 3 秒内只渲染出 4 帧，
        // 每帧 1000ms+，主线程 103% CPU）。列表在脚本里是用来展示数据的，不需要这类动画。
        setItemAnimator(null);
    }

    protected ScriptRuntime getScriptRuntime() {
        return mScriptRuntime;
    }

    public void setOnItemTouchListener(OnItemTouchListener onItemTouchListener) {
        mOnItemTouchListener = onItemTouchListener;
    }

    public void setDataSourceAdapter(DataSourceAdapter dataSourceAdapter) {
        mDataSourceAdapter = dataSourceAdapter;
        getAdapter().notifyDataSetChanged();
    }

    // A single-choice picker keeps a separate index even when its selected
    // holder has scrolled out of the RecyclerView and now represents another file.
    private Choice mLastChoice;
    private final ViewExtras.ChoiceListener mRecordChoice = this::recordChoice;

    private final class Choice {
        final ViewHolder holder;
        final CheckBox box;
        final NativeObject item;
        final int position;

        Choice(ViewHolder holder, CheckBox box, NativeObject item, int position) {
            this.holder = holder;
            this.box = box;
            this.item = item;
            this.position = position;
        }

        void clear(Object next) {
            if (!Boolean.TRUE.equals(item.get("checked", item))) return;
            if (next instanceof NativeArray) {
                NativeArray rows = (NativeArray) next;
                // Avoid iterating a potentially huge, sparse array.
                if (rows.get(position, rows) == item) return;
                for (Object key : rows.getIds()) {
                    if (key instanceof Integer && rows.get((Integer) key, rows) == item) return;
                }
            }
            NativeView view = ViewExtras.getNativeView(box);
            if (view == null) return;
            // Notify the original listener with its old row identity. Never
            // toggle a recycled CheckBox, which may now belong to another row.
            holder.clearing = this;
            try {
                view.getViewPrototype().emit("check", false, box);
            } finally {
                holder.clearing = null;
            }
        }
    }

    private void recordChoice(CheckBox box, NativeObject item, boolean checked) {
        if (!checked) {
            if (mLastChoice != null && mLastChoice.item == item) mLastChoice = null;
            return;
        }
        RecyclerView.ViewHolder bound = findContainingViewHolder(box);
        if (!(bound instanceof JsListView.ViewHolder)) return;
        ViewHolder holder = (ViewHolder) bound;
        int pos = holder.getAdapterPosition();
        if (pos != NO_POSITION && holder.item == item) mLastChoice = new Choice(holder, box, item, pos);
    }

    public Object getDataSource() {
        return mDataSource;
    }

    public void setDataSource(Object dataSource) {
        if (mLastChoice != null && dataSource != mDataSource) {
            Choice previous = mLastChoice;
            mLastChoice = null;
            previous.clear(dataSource);
        }
        mDataSource = dataSource;
        if (mDataSourceAdapter != null)
            mDataSourceAdapter.setDataSource(dataSource);
        getAdapter().notifyDataSetChanged();
    }

    /**
     * 兼容 AI.js Pro 的两参写法：{@code setDataSource(data, false)} 表示「不自动监听数组变化，
     * 改完数据自己调 {@code adapter.notifyItemXxx()}」，示例 {@code 复杂界面/高性能列表.js} 就是这种用法。
     *
     * <p>这个开关很要緊：开启时 `__ui__.js` 会用 object-observe polyfill 把数组包起来（`Array.observe`），
     * 而那个 polyfill 对「一次性 push 上万条」是 O(n²)（实测主线程卡 2 秒以上、之后界面完全不出帧）。
     * 默认值保持与 Pro 一致（省略第二个参数 = 自动监听）。
     */
    public void setDataSource(Object dataSource, boolean notifyDataChanged) {
        mDataSourceAutoNotify = notifyDataChanged;
        setDataSource(dataSource);
    }

    /** 供 `__ui__.js` 判断要不要装 `Array.observe`（见 {@link #setDataSource(Object, boolean)}）。 */
    public boolean isDataSourceAutoNotify() {
        return mDataSourceAutoNotify;
    }

    public void setItemTemplate(DynamicLayoutInflater inflater, Node itemTemplate) {
        mDynamicLayoutInflater = inflater;
        mItemTemplate = itemTemplate;
    }


    public static class ItemHolder {
        private final ViewHolder mViewHolder;

        ItemHolder(ViewHolder viewHolder) {
            mViewHolder = viewHolder;
        }

        public int getPosition() {
            return mViewHolder.clearing == null ? mViewHolder.getAdapterPosition() : mViewHolder.clearing.position;
        }

        public Object getItem() {
            return mViewHolder.clearing == null ? mViewHolder.item : mViewHolder.clearing.item;
        }
    }

    public class ViewHolder extends RecyclerView.ViewHolder {

        Object item = null;
        private Choice clearing;

        public ViewHolder(View itemView) {
            this(itemView, true);
        }

        private ViewHolder(View itemView, boolean bindEvents) {
            super(itemView);
            if (!bindEvents) return;
            itemView.setOnClickListener(v -> {
                if (mOnItemTouchListener != null) {
                    int pos = getAdapterPosition();
                    mOnItemTouchListener.onItemClick(JsListView.this, itemView, mDataSourceAdapter.getItem(mDataSource, pos), pos);
                }
            });
            itemView.setOnLongClickListener(v -> {
                if (mOnItemTouchListener == null)
                    return false;
                int pos = getAdapterPosition();
                return mOnItemTouchListener.onItemLongClick(JsListView.this, itemView, mDataSourceAdapter.getItem(mDataSource, pos), pos);
            });
            NativeView nativeView = ViewExtras.getNativeView(JsListView.this);
            if (nativeView != null) {
                ViewPrototype prototype = nativeView.getViewPrototype();
                prototype.emit("item_bind", itemView, new ItemHolder(this));
            }
        }


    }

    private class Adapter extends RecyclerView.Adapter<ViewHolder> {
        private boolean mTerminated;

        private void terminate(Exception failure) {
            mTerminated = true;
            if (Looper.myLooper() == Looper.getMainLooper()) {
                MainThreadCallback.terminate(failure, mScriptRuntime::exit);
            } else {
                mScriptRuntime.exit(failure);
            }
        }

        @Override
        public ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            if (mTerminated) return new ViewHolder(new View(parent.getContext()), false);
            try {
                mDynamicLayoutInflater.setInflateFlags(DynamicLayoutInflater.FLAG_IGNORES_DYNAMIC_ATTRS);
                return new ViewHolder(mDynamicLayoutInflater.inflate(mDynamicLayoutInflater.newInflateContext(), mItemTemplate, parent, false));
            } catch (Exception e) {
                // exit() throws again after stopping the engine; contain that second
                // throw here so the placeholder holder can still be returned.
                terminate(e);
                // A placeholder must not re-enter the failed item_bind listener.
                return new ViewHolder(new View(parent.getContext()), false);
            } finally {
                mDynamicLayoutInflater.setInflateFlags(DynamicLayoutInflater.FLAG_DEFAULT);
            }
        }

        @Override
        public void onBindViewHolder(ViewHolder holder, int position) {
            if (mTerminated) return;
            Object oldCtx = mScriptRuntime.ui.getBindingContext();
            try {
                Object item = mDataSourceAdapter.getItem(mDataSource, position);
                holder.item = item;
                mScriptRuntime.ui.setBindingContext(item);
                mDynamicLayoutInflater.setInflateFlags(DynamicLayoutInflater.FLAG_JUST_DYNAMIC_ATTRS);
                applyDynamicAttrs(mItemTemplate, holder.itemView, JsListView.this);
            } catch (Exception e) {
                // exit() throws again after stopping the engine; contain that second
                // throw here. Host defects still propagate.
                terminate(e);
            } finally {
                // Restore the previous binding context even when termination unwinds the
                // attribute pass, otherwise the next binding sees a stale item.
                mScriptRuntime.ui.setBindingContext(oldCtx);
                mDynamicLayoutInflater.setInflateFlags(DynamicLayoutInflater.FLAG_DEFAULT);
            }
        }

        private void applyDynamicAttrs(Node node, View itemView, ViewGroup parent) {
            HashMap<String, String> attrs = mDynamicLayoutInflater.getAttributesMap(node);
            ViewExtras choice = null;
            if (itemView instanceof CheckBox) {
                String checked = attrs.get("android:checked");
                if (checked == null) checked = attrs.get("checked");
                if ("{{this.checked}}".equals(checked)) {
                    choice = ViewExtras.get(itemView);
                    Object item = mScriptRuntime.ui.getBindingContext();
                    choice.beginListChoice(item instanceof NativeObject ? (NativeObject) item : null,
                            mRecordChoice);
                }
            }
            try {
                mDynamicLayoutInflater.applyAttributes(mDynamicLayoutInflater.newInflateContext(), itemView, attrs, parent);
            } finally {
                if (choice != null) choice.endListChoice();
            }
            if (!(itemView instanceof ViewGroup))
                return;
            ViewGroup viewGroup = (ViewGroup) itemView;
            NodeList nodeList = node.getChildNodes();
            int j = 0;
            for (int i = 0; i < nodeList.getLength(); i++) {
                Node child = nodeList.item(i);
                if (child.getNodeType() != Node.ELEMENT_NODE) continue;
                applyDynamicAttrs(child, viewGroup.getChildAt(j), viewGroup);
                j++;
            }
        }

        @Override
        public int getItemCount() {
            return mDataSource == null ? 0
                    : mDataSourceAdapter == null ? 0
                    : mDataSourceAdapter.getItemCount(mDataSource);
        }
    }

}
