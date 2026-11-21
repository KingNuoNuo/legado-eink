package io.legado.app.ui.widget.eink

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R

/**
 * EinkPageLayout · 墨水屏列表页容器
 *
 * 约束对应：
 *   11 列表一律固定条数分页，底部「上一页 / 第 X / Y 页 / 下一页」纯文字翻页条
 *   12 相邻可点区 ≥8dp；翻页按钮 44dp（E18）
 *   13 禁止滚动触发加载、禁止无限滚动：本容器直接禁掉手势滚动，只能翻页
 *   21 无动画：翻页只做 scrollToPosition，不带动画
 *   35 只改渲染层：包住原有 RecyclerView，id 不变，页面代码零改动
 *
 * 用法（XML 包一层即可，Kotlin 不用改）：
 *   <io.legado.app.ui.widget.eink.EinkPageLayout ...>
 *       <androidx.recyclerview.widget.RecyclerView android:id="@+id/recycler_view" ... />
 *   </io.legado.app.ui.widget.eink.EinkPageLayout>
 *
 * 每页条数 = (可视高度 / 首行实测高度) × 列数（GRID 用），实测而非写死，
 * 避免不同字号/行高下出现半行被裁。
 */
class EinkPageLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    enum class Mode { LIST, GRID, GROUP }

    /** 内容承载容器，RecyclerView 会被移动到这里 */
    private val contentHost = FrameLayout(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
    }

    private val divider = View(context).apply {
        setBackgroundColor(context.getColor(R.color.today_ink))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(2))
    }

    private val bar = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    private val btnPrev = TextView(context).apply {
        text = "上一页"
        textSize = 16f
        gravity = Gravity.CENTER
        setTextColor(context.getColor(R.color.today_ink))
        layoutParams = LayoutParams(dp(72), dp(44))
        isClickable = true
    }

    private val tvPage = TextView(context).apply {
        textSize = 16f
        gravity = Gravity.CENTER
        setTextColor(context.getColor(R.color.today_ink))
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
    }

    private val btnNext = TextView(context).apply {
        text = "下一页"
        textSize = 16f
        gravity = Gravity.CENTER
        setTextColor(context.getColor(R.color.today_ink))
        layoutParams = LayoutParams(dp(72), dp(44))
        isClickable = true
    }

    private var recycler: RecyclerView? = null
    private var observer: RecyclerView.AdapterDataObserver? = null

    private var page = 0
    private var pageSize = 1
    private var itemCount = 0
    private var lastWidth = 0
    private var lastHeight = 0
    /** 已应用的分页条样式，改动时才重排 */
    private var appliedStyle = -1

    /** 分页模式：LIST 单列 / GRID 多列 / GROUP 分组（当前按列表处理，行高由首行实测） */
    var mode: Mode = Mode.LIST
        set(value) {
            field = value
            recompute()
        }

    /** 网格列数，仅 GRID 生效 */
    var columns: Int = 3
        set(value) {
            field = value.coerceAtLeast(1)
            recompute()
        }

    /** 行高兜底值（拿不到已渲染子项时用），单位 dp */
    var rowHeightDp: Int = 56
        set(value) {
            field = value
            recompute()
        }

    val currentPage: Int get() = page

    init {
        orientation = VERTICAL
        addView(contentHost)
        addView(divider)
        bar.addView(btnPrev)
        bar.addView(tvPage)
        bar.addView(btnNext)
        addView(bar)

        btnPrev.setOnClickListener { prev() }
        btnNext.setOnClickListener { next() }
        // 分页条样式（设置里三选一）：页码居中 / 页码在左 / 页码在右
        EinkPagerStyle.apply(tvPage, btnPrev, btnNext)
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density + 0.5f).toInt()

    override fun onFinishInflate() {
        super.onFinishInflate()
        // 把布局里声明的 RecyclerView 收进来（id 不变，viewBinding 仍能取到）
        val child = (0 until childCount)
            .map { getChildAt(it) }
            .firstOrNull { it !== contentHost && it !== divider && it !== bar && it is RecyclerView }
        if (child is RecyclerView) {
            removeView(child)
            // 换到 FrameLayout 必须用 FrameLayout.LayoutParams，直接 addView 会类型转换崩溃
            child.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            contentHost.addView(child)
            attach(child)
        }
    }

    /** 绑定列表；再次调用会解绑旧的观察者 */
    fun attach(recyclerView: RecyclerView) {
        recycler = recyclerView
        recyclerView.isNestedScrollingEnabled = false
        recyclerView.overScrollMode = View.OVER_SCROLL_NEVER
        // 只吞滑动（MOVE），DOWN/UP 放行，条目点击仍可用
        recyclerView.setOnTouchListener { _, ev ->
            ev.actionMasked == MotionEvent.ACTION_MOVE
        }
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
        // adapter 可能在 attach 之后才设置，延迟挂观察者
        recyclerView.post {
            runCatching { recyclerView.adapter?.registerAdapterDataObserver(o) }
            sync()
        }
        sync()
    }

    private val pages: Int
        get() = ((itemCount + pageSize - 1) / pageSize).coerceAtLeast(1)

    private fun sync() {
        itemCount = recycler?.adapter?.itemCount ?: 0
        if (page > pages - 1) page = pages - 1
        if (page < 0) page = 0
        render()
    }

    private fun prev() {
        if (page > 0) {
            page--
            render()
        }
    }

    private fun next() {
        if (page < pages - 1) {
            page++
            render()
        }
    }

    private fun render() {
        // 分页条样式（设置里可改）：变了才重排，避免每次翻页都重建子 View
        val style = EinkPagerStyle.current(context)
        if (style != appliedStyle) {
            appliedStyle = style
            EinkPagerStyle.apply(tvPage, btnPrev, btnNext, style)
        }
        tvPage.text = "${page + 1} / $pages"
        // 禁用态只让对应箭头变灰，胶囊轮廓和分隔线保持黑色。
        EinkPagerStyle.setEnabled(btnPrev, page > 0)
        EinkPagerStyle.setEnabled(btnNext, page < pages - 1)
        if (itemCount > 0 && pageSize > 0) {
            recycler?.scrollToPosition((page * pageSize).coerceAtMost(itemCount - 1))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val h = contentHost.height
        val w = contentHost.width
        if (h != lastHeight || w != lastWidth) {
            lastHeight = h
            lastWidth = w
            recompute()
        }
    }

    private fun recompute() {
        val h = contentHost.height
        if (h <= 0) return
        val rv = recycler ?: return
        // 优先量已渲染的第一行；行内文字单行时行高恒定
        val childH = rv.getChildAt(0)?.height ?: 0
        val rowPx = if (childH > 0) childH else (rowHeightDp * density).toInt()
        if (rowPx <= 0) return
        val rows = (h / rowPx).coerceAtLeast(1)
        val size = rows * if (mode == Mode.GRID) columns.coerceAtLeast(1) else 1
        if (size != pageSize) {
            pageSize = size
            sync()
        }
    }

    /** 页面切回前台 / 数据整体刷新后手动调用 */
    fun refresh() = sync()
}
