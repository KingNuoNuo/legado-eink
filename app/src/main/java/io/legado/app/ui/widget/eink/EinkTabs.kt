package io.legado.app.ui.widget.eink

import android.content.Context
import android.database.DataSetObserver
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.viewpager.widget.ViewPager
import io.legado.app.R
import io.legado.app.lib.dialogs.AndroidAlertBuilder

/**
 * EinkTabs · 墨水屏分类切换条（替代 Material TabLayout）
 *
 * 约束对应：
 *   28 删除滑动指示条动画：不画 indicator 位移、不用 SlidingTabIndicator；
 *      选中 = 2px 黑色下边框 + 字重 600 + 黑字，未选中 #888 + 常规字重；点击只 invalidate 一次
 *   29 禁止横向滚动：只做 flex-wrap 换行；超过 2 行或 mode=SELECT 时折叠为选择页
 *   30 高度写死：单行 44dp / 最多两行 88dp，超出即折叠，不会随 tab 数抖动
 *   21 无动画：无属性动画、无水波纹、无过渡
 *   38 颜色与尺寸取自 today_* 资源与内部常量，不散落色值
 *
 * 迁移兼容（约束 37）：保留 TabLayout 常用 API
 * newTab / addTab / getTabAt / selectTab / selectedTabPosition /
 * addOnTabSelectedListener / setupWithViewPager / setBackgroundColor，
 * 以及 tabMode / tabGravity / isTabIndicatorFullWidth / setSelectedTabIndicatorColor 空实现。
 */
class EinkTabs @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ViewGroup(context, attrs) {

    enum class Mode { WRAP, SELECT }

    /** 单个 tab：保留 text / tag，供原 TabLayout 调用方无痛迁移 */
    inner class Tab internal constructor(internal var index: Int) {
        var text: CharSequence = ""

        /** 原 TabLayout.Tab#getTag，字典弹窗用它携带 DictRule */
        var tag: Any? = null

        val position: Int get() = index

        fun setText(resId: Int) {
            text = this@EinkTabs.context.getString(resId)
        }

        /** 兼容 TabLayout.Tab#select */
        fun select() {
            this@EinkTabs.selectTab(this)
        }
    }

    interface OnTabSelectedListener {
        fun onTabSelected(tab: Tab)
        fun onTabUnselected(tab: Tab)
        fun onTabReselected(tab: Tab)
    }

    companion object {
        private const val ROW_HEIGHT_DP = 44   // 单行高度，满足 E18
        private const val MAX_ROWS = 2         // 超出即折叠（约束 30）
        private const val GAP_DP = 8           // 相邻可点区间距（C12）
        private const val H_PAD_DP = 12
        private const val INDICATOR_DP = 2     // 选中下边框（约束 28）

        // TabLayout 兼容常量
        const val MODE_FIXED = 1
        const val MODE_SCROLLABLE = 0
        const val GRAVITY_FILL = 0
        const val GRAVITY_CENTER = 1
    }

    private val tabs = ArrayList<Tab>()
    private val listeners = ArrayList<OnTabSelectedListener>()
    private val tabRects = ArrayList<RectF>()

    private var selectedIndex = 0
    private var folded = false
    private var rowCount = 1
    private var viewPager: ViewPager? = null

    /** 长按某个 tab（书架分组改名用）。仍保留原交互，不新增长按菜单 */
    var onTabLongClickListener: ((Tab) -> Unit)? = null

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var longPressIndex = -1
    private var longPressFired = false
    private val longPressRunnable = Runnable {
        val tab = tabs.getOrNull(longPressIndex) ?: return@Runnable
        longPressFired = true
        onTabLongClickListener?.invoke(tab)
    }

    init {
        // ViewGroup 默认跳过 onDraw，本控件全部自绘
        setWillNotDraw(false)
    }

    /** 折叠为选择页；默认 WRAP 多行铺开 */
    var mode: Mode = Mode.WRAP
        set(value) {
            field = value
            requestLayout()
            invalidate()
        }

    // ---- TabLayout 兼容空实现 ----
    var tabMode: Int = MODE_FIXED
    var tabGravity: Int = GRAVITY_FILL
    var isTabIndicatorFullWidth: Boolean = true

    fun setSelectedTabIndicatorColor(color: Int) = Unit

    val selectedTabPosition: Int
        get() = selectedIndex

    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density + 0.5f).toInt()

    private val rowHeight = dp(ROW_HEIGHT_DP)
    private val gap = dp(GAP_DP)
    private val hPad = dp(H_PAD_DP)
    private val indicator = dp(INDICATOR_DP)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics
        )
        color = context.getColor(R.color.today_ink3)
        typeface = Typeface.DEFAULT
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.today_ink)
        strokeWidth = indicator.toFloat()
    }

    // ---------------- TabLayout 兼容 API ----------------

    fun newTab(): Tab = Tab(tabs.size)

    fun addTab(tab: Tab) {
        tab.index = tabs.size
        tabs.add(tab)
        requestLayout()
        invalidate()
        // 与原 TabLayout 一致：加入第一个 tab 时立即选中并回调（字典弹窗依赖它首次查词）
        if (tabs.size == 1) {
            selectedIndex = 0
            listeners.forEach { it.onTabSelected(tabs[0]) }
        }
    }

    fun getTabAt(index: Int): Tab? = tabs.getOrNull(index)

    fun selectTab(tab: Tab?) {
        tab ?: return
        setSelection(tab.index, notify = true)
    }

    fun addOnTabSelectedListener(listener: OnTabSelectedListener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeOnTabSelectedListener(listener: OnTabSelectedListener) {
        listeners.remove(listener)
    }

    /** ViewPager 的 adapter 变化 / notifyDataSetChanged 时重建 tab（旧 TabLayout 也是这个行为） */
    private val pagerObserver = object : DataSetObserver() {
        override fun onChanged() = rebuildFromPager()
        override fun onInvalidated() = rebuildFromPager()
    }

    private fun rebuildFromPager() {
        val adapter = viewPager?.adapter ?: return
        runCatching { adapter.unregisterDataSetObserver(pagerObserver) }
        adapter.registerDataSetObserver(pagerObserver)
        tabs.clear()
        for (i in 0 until adapter.count) {
            tabs.add(Tab(i).apply { text = adapter.getPageTitle(i) ?: "" })
        }
        if (tabs.isNotEmpty()) {
            selectedIndex = (viewPager?.currentItem ?: 0).coerceIn(0, tabs.size - 1)
        }
        requestLayout()
        invalidate()
    }

    /** 与 ViewPager 双向绑定：点击换页、翻页同步选中，均无滑动动画 */
    fun setupWithViewPager(viewPager: ViewPager) {
        this.viewPager = viewPager
        // 原代码里 setupWithViewPager 可能早于 setAdapter，这里同时监听 adapter 变更
        viewPager.addOnAdapterChangeListener { _, _, _ -> rebuildFromPager() }
        viewPager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) {
                setSelection(position, notify = true)
            }
        })
        rebuildFromPager()
    }

    // ---------------- 选中（单次 invalidate，无动画） ----------------

    private fun setSelection(index: Int, notify: Boolean) {
        if (tabs.isEmpty()) return
        val target = index.coerceIn(0, tabs.size - 1)
        if (target == selectedIndex) {
            if (notify) listeners.forEach { it.onTabReselected(tabs[target]) }
            return
        }
        val old = selectedIndex
        selectedIndex = target
        invalidate()
        if (notify) {
            listeners.forEach { it.onTabUnselected(tabs[old]) }
            listeners.forEach { it.onTabSelected(tabs[target]) }
        }
    }

    // ---------------- 布局：行内 flex-wrap ----------------

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalWidth = MeasureSpec.getSize(widthMeasureSpec)
        val contentWidth = (totalWidth - paddingLeft - paddingRight).coerceAtLeast(1)
        layoutTabs(contentWidth)

        val desiredHeight = if (folded) rowHeight else rowCount * rowHeight
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            desiredHeight + paddingTop + paddingBottom
        }
        setMeasuredDimension(totalWidth, height)
    }

    // 无子 View，全部自绘，缩略布局无需处理
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit

    private fun layoutTabs(contentWidth: Int) {
        tabRects.clear()
        folded = false
        rowCount = 1
        if (tabs.isEmpty()) return

        var row = 0
        var x = 0f
        for (tab in tabs) {
            val w = textPaint.measureText(tab.text.toString()) + hPad * 2
            if (x > 0 && x + w > contentWidth) {
                row++
                x = 0f
            }
            if (row >= MAX_ROWS) {
                // 超过两行：折叠为选择页（约束 29/30）
                folded = true
                tabRects.clear()
                rowCount = 1
                return
            }
            tabRects.add(
                RectF(
                    x,
                    row * rowHeight.toFloat(),
                    (x + w).coerceAtMost(contentWidth.toFloat()),
                    (row + 1) * rowHeight.toFloat()
                )
            )
            x += w + gap
        }
        rowCount = row + 1
        if (mode == Mode.SELECT) folded = true
    }

    // ---------------- 绘制 ----------------

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())

        if (folded) {
            drawFolded(canvas)
            canvas.restore()
            return
        }

        tabs.forEachIndexed { index, tab ->
            val rect = tabRects.getOrNull(index) ?: return@forEachIndexed
            val active = index == selectedIndex
            textPaint.color = context.getColor(
                if (active) R.color.today_ink else R.color.today_ink3
            )
            textPaint.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            val baseline = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(tab.text.toString(), rect.left + hPad, baseline, textPaint)
            if (active) {
                // 2dp 纯黑下边框，取代滑动指示条（无位移过程）
                canvas.drawLine(rect.left, rect.bottom, rect.right, rect.bottom, linePaint)
            }
        }
        canvas.restore()
    }

    private fun drawFolded(canvas: Canvas) {
        textPaint.color = context.getColor(R.color.today_ink)
        textPaint.typeface = Typeface.DEFAULT_BOLD
        val current = tabs.getOrNull(selectedIndex)?.text?.toString().orEmpty()
        val baseline = rowHeight / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText("分类：$current", hPad.toFloat(), baseline, textPaint)
        canvas.drawLine(0f, rowHeight.toFloat(), width.toFloat(), rowHeight.toFloat(), linePaint)
    }

    // ---------------- 触摸 ----------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressFired = false
                longPressIndex = if (folded) -1 else hitIndex(event.x, event.y)
                if (longPressIndex >= 0 && onTabLongClickListener != null) {
                    handler.postDelayed(longPressRunnable, 500)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                longPressIndex = -1
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                if (longPressFired) {
                    longPressFired = false
                    longPressIndex = -1
                    return true
                }
                longPressIndex = -1
                if (folded) {
                    showSelectPage()
                } else {
                    val x = event.x - paddingLeft
                    val y = event.y - paddingTop
                    for ((index, rect) in tabRects.withIndex()) {
                        if (rect.contains(x, y)) {
                            if (index == selectedIndex) {
                                listeners.forEach { it.onTabReselected(tabs[index]) }
                            } else {
                                setSelection(index, notify = true)
                                viewPager?.setCurrentItem(index, false)
                            }
                            return true
                        }
                    }
                }
            }
        }
        return true
    }

    private fun hitIndex(x: Float, y: Float): Int {
        val px = x - paddingLeft
        val py = y - paddingTop
        tabRects.forEachIndexed { index, rect ->
            if (rect.contains(px, py)) return index
        }
        return -1
    }

    /** 折叠态备选实现：静态单选列表，不用滚轮与下拉浮层 */
    private fun showSelectPage() {
        if (tabs.isEmpty()) return
        val items = tabs.map { it.text.toString() }.toTypedArray()
        AndroidAlertBuilder(context).apply {
            setTitle("选择分类")
            singleChoiceItems(items, selectedIndex) { dialog, which ->
                setSelection(which, notify = true)
                viewPager?.setCurrentItem(which, false)
                dialog.dismiss()
            }
            noButton()
        }.show()
    }

    /** tab 条实际高度：单行 44dp / 两行 88dp（约束 30） */
    val tabBarHeightPx: Int
        get() = if (folded) rowHeight else rowCount * rowHeight
}
