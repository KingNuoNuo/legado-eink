package io.legado.app.ui.widget.eink

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.preference.PreferenceFragmentCompat
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.ui.today.EinkRefresh

/** G 设置页：按当前字号下的实际行高分页，只布局当前页。 */
fun PreferenceFragmentCompat.attachEinkPager(root: View = requireActivity().findViewById(android.R.id.content)) {
    val label = root.findViewById<TextView>(R.id.tvPage) ?: root.findViewById<TextView>(R.id.eink_pager_page) ?: return
    val prev = root.findViewById<TextView>(R.id.btnPrev) ?: root.findViewById<TextView>(R.id.eink_pager_prev) ?: return
    val next = root.findViewById<TextView>(R.id.btnNext) ?: root.findViewById<TextView>(R.id.eink_pager_next) ?: return
    listView.attachMeasuredPager(label, prev, next)
}

internal fun RecyclerView.attachMeasuredPager(label: TextView, prev: TextView, next: TextView, rowHeightKey: ((Int) -> Int)? = null): MeasuredPageLayoutManager {
    val list = this
    val manager = MeasuredPageLayoutManager(rowHeightKey) { page, total ->
        list.post {
            if (!list.isAttachedToWindow) return@post
            val text = "${page + 1} / $total"
            if (label.text.toString() != text) label.text = text
            EinkPagerStyle.setEnabled(prev, page > 0)
            EinkPagerStyle.setEnabled(next, page + 1 < total)
        }
    }
    list.isVerticalScrollBarEnabled = false
    list.isHorizontalScrollBarEnabled = false
    list.isNestedScrollingEnabled = false
    list.overScrollMode = View.OVER_SCROLL_NEVER
    list.clipToPadding = true
    list.itemAnimator = null
    list.layoutManager = manager
    EinkPagerStyle.apply(label, prev, next, EinkPagerStyle.current(label.context))
    EinkRefresh.attachTap(prev) { manager.turn(-1) }
    EinkRefresh.attachTap(next) { manager.turn(1) }
    return manager
}

internal class MeasuredPageLayoutManager(
    private val rowHeightKey: ((Int) -> Int)?, 
    private val onPageChanged: (Int, Int) -> Unit
) : RecyclerView.LayoutManager() {
    private data class Slice(val position: Int, val offset: Int, val height: Int)

    private var pages: List<List<Slice>> = emptyList()
    private var page = 0
    private data class Geometry(val width: Int, val height: Int, val count: Int)
    private var geometry: Geometry? = null

    override fun onAdapterChanged(oldAdapter: RecyclerView.Adapter<*>?, newAdapter: RecyclerView.Adapter<*>?) {
        geometry = null
    }

    override fun onItemsChanged(recyclerView: RecyclerView) { geometry = null }
    override fun onItemsAdded(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) { geometry = null }
    override fun onItemsRemoved(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) { geometry = null }
    override fun onItemsMoved(recyclerView: RecyclerView, from: Int, to: Int, itemCount: Int) { geometry = null }
    override fun onItemsUpdated(recyclerView: RecyclerView, positionStart: Int, itemCount: Int, payload: Any?) {
        if (rowHeightKey == null || payload != true) geometry = null
    }

    override fun generateDefaultLayoutParams() = RecyclerView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private var requestedPosition: Int? = null
    val firstPosition get() = pages.getOrNull(page)?.firstOrNull()?.position ?: 0

    override fun scrollToPosition(position: Int) {
        requestedPosition = position
        requestLayout()
    }

    fun turn(delta: Int) {
        val target = (page + delta).coerceIn(0, pages.lastIndex.coerceAtLeast(0))
        if (target == page) return
        page = target
        requestLayout()
    }

    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        detachAndScrapAttachedViews(recycler)
        val available = height - paddingTop - paddingBottom
        if (available <= 0 || width <= paddingLeft + paddingRight) return
        val layout = Geometry(width - paddingLeft - paddingRight, available, state.itemCount)
        if (geometry != layout) {
            val anchor = pages.getOrNull(page)?.firstOrNull()
            val measuredPages = mutableListOf<List<Slice>>()
            val rows = mutableListOf<Slice>()
            var used = 0
            fun finishPage() {
                if (rows.isNotEmpty()) measuredPages.add(rows.toList())
                rows.clear()
                used = 0
            }
            val heights = mutableMapOf<Int, Int>()
            for (position in 0 until state.itemCount) {
                fun measure(): Int {
                    val row = recycler.getViewForPosition(position)
                    addView(row)
                    val measured = measureRow(row)
                    removeAndRecycleView(row, recycler)
                    return measured
                }
                val key = rowHeightKey?.invoke(position)
                val rowHeight = if (key == null) measure() else heights.getOrPut(key) { measure() }
                if (used + rowHeight > available) finishPage()
                // Extremely tall rows remain readable using buttons, without enabling gestures.
                var offset = 0
                while (rowHeight - offset > available) {
                    measuredPages.add(listOf(Slice(position, offset, available)))
                    offset += available
                }
                rows.add(Slice(position, offset, rowHeight - offset))
                used += rowHeight - offset
            }
            finishPage()
            pages = measuredPages
            page = (anchor?.let { old ->
                pages.indexOfLast { candidate -> candidate.any { it.position == old.position && it.offset <= old.offset } }
                    .takeIf { it >= 0 }
            } ?: page).coerceIn(0, pages.lastIndex.coerceAtLeast(0))
            geometry = layout
        }
        requestedPosition?.let { target ->
            if (pages.isNotEmpty()) {
                val position = target.coerceIn(0, state.itemCount - 1)
                page = pages.indexOfFirst { rows -> rows.any { it.position == position } }.coerceAtLeast(0)
                requestedPosition = null
            }
        }
        var top = paddingTop
        for (slice in pages.getOrNull(page).orEmpty()) {
            val row = recycler.getViewForPosition(slice.position)
            addView(row)
            val rowHeight = measureRow(row)
            layoutDecoratedWithMargins(row, paddingLeft, top - slice.offset,
                width - paddingRight, top - slice.offset + rowHeight)
            top += slice.height
        }
        onPageChanged(page, pages.size.coerceAtLeast(1))
    }

    private fun measureRow(row: View): Int {
        val lp = row.layoutParams as RecyclerView.LayoutParams
        val decoration = android.graphics.Rect()
        calculateItemDecorationsForChild(row, decoration)
        val contentWidth = (width - paddingLeft - paddingRight - lp.leftMargin - lp.rightMargin -
            decoration.left - decoration.right).coerceAtLeast(0)
        val heightSpec = if (lp.height >= 0) View.MeasureSpec.makeMeasureSpec(lp.height, View.MeasureSpec.EXACTLY)
            else View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        row.measure(View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY), heightSpec)
        return (getDecoratedMeasuredHeight(row) + lp.topMargin + lp.bottomMargin).coerceAtLeast(1)
    }
}
