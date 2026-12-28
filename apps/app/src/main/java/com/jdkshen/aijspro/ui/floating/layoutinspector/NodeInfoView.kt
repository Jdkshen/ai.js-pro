package com.jdkshen.aijspro.ui.floating.layoutinspector

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jdkshen.aijspro.R
import com.jdkshen.aijspro.theme.AppThemePalette
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle
import com.stardust.util.ClipboardUtil
import com.stardust.view.accessibility.NodeInfo
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Select properties to compose a selector; long press a row to copy its raw value. */
class NodeInfoView : RecyclerView {
    private val palette: AppThemePalette = FloatingUiStyle.palette(context)
    private val main = Handler(Looper.getMainLooper())
    private val divider = DividerItemDecoration(context, DividerItemDecoration.VERTICAL)
    private var values: Map<String, Any?> = emptyMap()
    private val selected = linkedSetOf<String>()
    private var changeListener: Runnable? = null
    private var node: NodeInfo? = null
    private var valuesLoaded = false
    private var pendingSelection: Set<String>? = null
    private var selectionTouched = false
    private var readTask: Future<*>? = null
    private var generation = 0

    constructor(context: Context) : super(context) { init() }
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs) { init() }
    constructor(context: Context, attrs: AttributeSet?, style: Int) : super(context, attrs, style) { init() }

    private fun init() {
        layoutManager = LinearLayoutManager(context)
        divider.setDrawable(GradientDrawable().apply {
            setColor(palette.divider)
            setSize(0, (resources.displayMetrics.density * 1).toInt())
        })
        addItemDecoration(divider)
        // In light mode the inspector host paints a light card behind this list; in dark
        // mode paint our own popup surface so the themed text stays readable.
        background = FloatingUiStyle.rounded(context, palette.popupBackground, FloatingUiStyle.ROW_RADIUS_DP)
        clipToOutline = true
        setPadding(0, 0, 0, (resources.displayMetrics.density * 8).toInt())
        clipToPadding = false
        itemAnimator = null
        adapter = PropertyAdapter()
    }

    fun setNodeInfo(node: NodeInfo) {
        generation++
        cancelRead()
        this.node = node
        values = emptyMap()
        valuesLoaded = false
        pendingSelection = null
        selectionTouched = false
        selected.clear()
        if (node.id != null) selected.add("id")
        else if (node.text.isNotBlank()) selected.add("text")
        else if (node.className != null) selected.add("className")
        if (node.packageName != null) selected.add("packageName")
        adapter?.notifyItemRangeChanged(0, PROPERTY_ROWS.size)
        changeListener?.run()
        startRead()
    }

    fun setOnSelectionChangeListener(listener: Runnable) { changeListener = listener }
    fun getSelectedCount(): Int = selected.size

    fun getSelectorCode(): String {
        ensureValuesReady()
        return NodeSelectorCode.generate(values, selected)
    }

    /** Rendering a preview must not move the asynchronous accessibility read onto the UI thread. */
    fun getSelectorPreview(): String? = if (valuesLoaded) NodeSelectorCode.generate(values, selected) else null

    fun getSelectedProperties(): Set<String> = selected.toSet()

    fun setSelectedProperties(names: Set<String>) {
        selectionTouched = false
        pendingSelection = names.toSet()
        if (valuesLoaded) {
            pendingSelection = null
            applySelection(names)
        }
    }

    private fun applySelection(names: Set<String>) {
        val previous = selected.toSet()
        selected.clear()
        selected.addAll(names.filter { NodeSelectorCode.selectable(it, values[it]) })
        PROPERTY_ROWS.forEachIndexed { index, row ->
            val key = row.name ?: return@forEachIndexed
            if ((key in previous) != (key in selected)) adapter?.notifyItemChanged(index)
        }
        changeListener?.run()
    }

    /** Only the row state lives on the main thread; the resource-heavy idHex lookup runs here. */
    private fun startRead() {
        val current = node ?: return
        if (valuesLoaded || readTask != null) return
        val taskGeneration = generation
        try {
            readTask = READ_EXECUTOR.submit(Runnable {
                val read = try {
                    NodeProperties.readForDisplay(current)
                } catch (error: Throwable) {
                    Log.w("NodeInfoView", "读取节点属性失败", error)
                    null
                }
                main.post {
                    if (taskGeneration == generation) applyRead(read)
                }
            })
        } catch (ignored: RejectedExecutionException) {
            readTask = null
        }
    }

    private fun applyRead(read: Map<String, Any?>?) {
        readTask = null
        if (read == null) return
        values = read
        valuesLoaded = true
        val pending = pendingSelection
        pendingSelection = null
        if (pending != null && !selectionTouched) {
            selected.clear()
            selected.addAll(pending.filter { NodeSelectorCode.selectable(it, values[it]) })
        }
        adapter?.notifyItemRangeChanged(0, PROPERTY_ROWS.size)
        changeListener?.run()
    }

    /**
     * Copy is a deliberate, rare user action. If the async read has not finished yet,
     * resolve it before composing so copying never silently loses the selected selector.
     */
    private fun ensureValuesReady() {
        if (valuesLoaded) return
        val current = node ?: return
        generation++
        cancelRead()
        val read = try {
            NodeProperties.readForDisplay(current)
        } catch (error: Throwable) {
            Log.w("NodeInfoView", "读取节点属性失败", error)
            null
        }
        applyRead(read)
    }

    private fun cancelRead() {
        val task = readTask ?: return
        readTask = null
        task.cancel(true)
        // A queued (not yet started) task keeps its queue slot until the worker reaches it.
        // Remove it explicitly so repeated node switches cannot fill the bounded queue.
        if (task is Runnable) READ_EXECUTOR.remove(task)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!valuesLoaded) startRead()
    }

    override fun onDetachedFromWindow() {
        generation++
        cancelRead()
        main.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    private fun choiceColors(): ColorStateList = ColorStateList(
        arrayOf(
            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_checked),
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(android.R.attr.state_enabled),
            intArrayOf()
        ),
        intArrayOf(palette.accent, palette.textDisabled, palette.textSecondary, palette.textDisabled)
    )

    private inner class PropertyAdapter : Adapter<PropertyHolder>() {
        override fun getItemCount() = PROPERTY_ROWS.size
        override fun getItemViewType(position: Int) = if (PROPERTY_ROWS[position].name == null) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): PropertyHolder = PropertyHolder(
            LayoutInflater.from(context).inflate(
                if (type == 0) R.layout.node_info_view_header else R.layout.node_info_view_item, parent, false))
        override fun onBindViewHolder(holder: PropertyHolder, position: Int) {
            val row = PROPERTY_ROWS[position]
            val name = row.name
            val value = name?.let { values[it] }
            holder.name.text = row.label
            holder.name.setTextColor(if (name == null) FloatingUiStyle.accentText(palette) else palette.textPrimary)
            holder.value.setTextColor(if (value == null) palette.textSecondary else palette.textPrimary)
            holder.value.text = when {
                position == 0 -> "长按复制"
                name == null -> ""
                value is Boolean -> if (value) "是" else "否"
                value == null || value == "" -> "—"
                else -> value.toString()
            }
            if (name == null) return
            val selectorProperty = NodeProperties.isSelectorProperty(name)
            fun showSelection(checked: Boolean) {
                holder.itemView.background = FloatingUiStyle.rounded(context,
                    if (checked) palette.accentMuted else palette.popupBackground, 8)
            }
            showSelection(selected.contains(name))
            holder.check?.apply {
                setOnCheckedChangeListener(null)
                setButtonTintList(choiceColors())
                visibility = if (selectorProperty) View.VISIBLE else View.GONE
                isEnabled = NodeSelectorCode.selectable(name, values[name])
                isChecked = selected.contains(name)
                contentDescription = "选择定位属性：$name"
                setOnCheckedChangeListener { _, checked ->
                    selectionTouched = true
                    pendingSelection = null
                    if (checked) selected.add(name) else selected.remove(name)
                    showSelection(checked)
                    changeListener?.run()
                }
            }
            val startPadding = if (selectorProperty) 4 else 12
            holder.itemView.setPaddingRelative(
                (resources.displayMetrics.density * startPadding).toInt(),
                holder.itemView.paddingTop, holder.itemView.paddingEnd, holder.itemView.paddingBottom
            )
            holder.itemView.setOnClickListener {
                if (holder.check?.isEnabled == true) holder.check.toggle()
            }
            holder.itemView.setOnLongClickListener {
                ensureValuesReady()
                val raw = values[name] ?: return@setOnLongClickListener false
                ClipboardUtil.setClip(context, "$name = $raw")
                android.widget.Toast.makeText(context, "已复制属性", android.widget.Toast.LENGTH_SHORT).show()
                true
            }
        }
    }

    private class PropertyHolder(view: View) : ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.name)
        val value: TextView = view.findViewById(R.id.value)
        val check: CheckBox? = view.findViewById(R.id.node_property_check)
    }

    private data class PropertyRow(val label: String, val name: String? = null)

    private companion object {
        val PROPERTY_ROWS = listOf(
            PropertyRow("常用定位"),
            PropertyRow("资源 ID", "id"),
            PropertyRow("完整资源 ID", "fullId"),
            PropertyRow("文本", "text"),
            PropertyRow("内容描述", "desc"),
            PropertyRow("控件类名", "className"),
            PropertyRow("应用包名", "packageName"),
            PropertyRow("屏幕坐标", "bounds"),
            PropertyRow("资源编号", "idHex"),
            PropertyRow("窗口与层级"),
            PropertyRow("窗口 ID", "windowId"),
            PropertyRow("父容器坐标", "boundsInParent"),
            PropertyRow("屏幕尺寸", "sizeOnScreen"),
            PropertyRow("节点层数", "depth"),
            PropertyRow("同级索引", "indexInParent"),
            PropertyRow("绘制顺序", "drawingOrder"),
            PropertyRow("已采集子节点", "capturedChildCount"),
            PropertyRow("系统报告子节点", "reportedChildCount"),
            PropertyRow("快照已截断", "truncated"),
            PropertyRow("无障碍详情"),
            PropertyRow("输入提示", "hintText"),
            PropertyRow("容器标题", "paneTitle"),
            PropertyRow("状态说明", "stateDescription"),
            PropertyRow("可用动作", "actionLabels"),
            PropertyRow("系统敏感标记", "accessibilityDataSensitive"),
            PropertyRow("对用户可见", "visibleToUser"),
            PropertyRow("无障碍焦点", "accessibilityFocused"),
            PropertyRow("交互状态"),
            PropertyRow("可点击", "clickable"),
            PropertyRow("可长按", "longClickable"),
            PropertyRow("可滚动", "scrollable"),
            PropertyRow("已启用", "enabled"),
            PropertyRow("可编辑", "editable"),
            PropertyRow("可勾选", "checkable"),
            PropertyRow("已勾选", "checked"),
            PropertyRow("已选中", "selected"),
            PropertyRow("可获取焦点", "focusable"),
            PropertyRow("已有输入焦点", "focused"),
            PropertyRow("可触发上下文菜单", "contextClickable"),
            PropertyRow("可关闭", "dismissable"),
            PropertyRow("集合位置"),
            PropertyRow("行索引", "row"),
            PropertyRow("总行数", "rowCount"),
            PropertyRow("跨行数", "rowSpan"),
            PropertyRow("列索引", "column"),
            PropertyRow("总列数", "columnCount"),
            PropertyRow("跨列数", "columnSpan")
        )

        /**
         * One bounded daemon reader serves every inspector property dialog. At most one task
         * runs and the queue is capped, so detached/rapidly switched views cannot pile up work.
         */
        val READ_EXECUTOR: ThreadPoolExecutor = ThreadPoolExecutor(
            1, 1, 30L, TimeUnit.SECONDS,
            LinkedBlockingQueue<Runnable>(2),
            ThreadFactory { runnable -> Thread(runnable, "node-properties-read").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy()
        ).apply { allowCoreThreadTimeOut(true) }
    }
}
