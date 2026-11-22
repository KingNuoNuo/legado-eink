package io.legado.app.ui.today

import android.view.View
import android.widget.TextView
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.RecyclerView
import java.util.Locale

/**
 * 墨水屏硬约束 C11/C12/C13：
 * 列表不分段滚动，改为「固定条数整页替换 + 底部纯文字翻页条」。
 *
 * 做法上不动适配器与数据层（H35/H37）：只把 RecyclerView 的手势滚动关掉，
 * 用 scrollToPosition 整页跳转。页码由「可视高度 / 行高」算出来，行高必须固定，
 * 否则会出现半行、翻页错位。
 *
 * @param rowHeightDp 单行固定高度，必须与 item 布局一致
 */
class EinkListPager(
    private val recyclerView: RecyclerView,
    private val tvPage: TextView,
    private val btnPrev: TextView,
    private val btnNext: TextView,
    private val rowHeightDp: Int,
    /** 网格列数；线性列表传 1 */
    private val columns: Int = 1
) {

    private var page = 0
    private var itemCount = 0
    private var pageSize = 1
    /** 已应用的分页条样式，改动时才重排 */
    private var appliedStyle = -1
    private var observer: RecyclerView.AdapterDataObserver? = null

    init {
        // 禁止手势滚动与边缘光晕：滚动在墨水屏上是持续重绘的元凶
        recyclerView.isNestedScrollingEnabled = false
        recyclerView.overScrollMode = View.OVER_SCROLL_NEVER
        // 只吞掉滑动（MOVE），DOWN/UP 放行，保证条目点击仍然可用
        recyclerView.setOnTouchListener { _, ev ->
            ev.actionMasked == android.view.MotionEvent.ACTION_MOVE
        }

        EinkRefresh.attachTap(btnPrev) { prev() }
        EinkRefresh.attachTap(btnNext) { next() }

        recyclerView.doOnLayout { computePageSize() }
    }

    /** 适配器数据变化后调用，重新算页数并回到合法页 */
    fun attach(adapter: RecyclerView.Adapter<*>) {
        observer?.let { runCatching { recyclerView.adapter?.unregisterAdapterDataObserver(it) } }
        val o = object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = sync()
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = sync()
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = sync()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = sync()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) = sync()
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = sync()
        }
        observer = o
        adapter.registerAdapterDataObserver(o)
        computePageSize()
        sync()
    }

    private fun computePageSize() {
        val h = recyclerView.height
        if (h <= 0) return
        // 优先量已渲染的第一行；行内文字都是单行，行高恒定，可直接整除
        val child = recyclerView.getChildAt(0)
        val rowPx = if (child != null && child.height > 0) {
            child.height
        } else {
            rowHeightDp * recyclerView.resources.displayMetrics.density
        }.toInt()
        if (rowPx <= 0) return
        val size = ((h / rowPx).toInt() * columns).coerceAtLeast(1)
        if (size != pageSize) {
            pageSize = size
            sync()
        }
    }

    private val pages: Int
        get() = ((itemCount + pageSize - 1) / pageSize).coerceAtLeast(1)

    private fun sync() {
        itemCount = recyclerView.adapter?.itemCount ?: 0
        if (page > pages - 1) page = pages - 1
        if (page < 0) page = 0
        render()
    }

    private fun prev() {
        if (page > 0) {
            page--
            render()
            // 只有用户主动翻页才计入全刷阈值；数据变化重绘不计
            EinkRefresh.pageFlip(recyclerView)
        }
    }

    private fun next() {
        if (page < pages - 1) {
            page++
            render()
            EinkRefresh.pageFlip(recyclerView)
        }
    }

    private fun render() {
        // 分页条样式（设置里可改）：变了才重排，避免每次翻页都重建子 View
        val style = io.legado.app.ui.widget.eink.EinkPagerStyle.current(tvPage.context)
        if (style != appliedStyle) {
            appliedStyle = style
            io.legado.app.ui.widget.eink.EinkPagerStyle.apply(tvPage, btnPrev, btnNext, style)
        }
        tvPage.text = String.format(Locale.CHINA, "%d / %d", page + 1, pages)
        // 禁用态只让对应箭头变灰，胶囊轮廓和分隔线保持黑色。
        io.legado.app.ui.widget.eink.EinkPagerStyle.setEnabled(btnPrev, page > 0)
        io.legado.app.ui.widget.eink.EinkPagerStyle.setEnabled(btnNext, page < pages - 1)
        if (itemCount > 0) {
            recyclerView.scrollToPosition((page * pageSize).coerceAtMost(itemCount - 1))
        }
        // 墨水屏：整页替换后刷新；这里只刷不计数（计数在看 prev()/next()，避免后台数据变化灌满阈值）
        EinkRefresh.partial(recyclerView)
        recyclerView.post { computePageSize() }
    }
}
