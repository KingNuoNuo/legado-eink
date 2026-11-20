package io.legado.app.ui.widget.eink

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.legado.app.R

/**
 * EinkPanel · 安卓端墨水屏弹层容器
 *
 * 约束对应：
 *   20 不渲染遮罩：无 dim、无 scrim，靠 2dp 纯黑边框 + 白底 + 8dp 内边距 + 直角区分层级
 *   21 只用 setVisibility 条件渲染，无任何动画/过渡
 *   22 不做居中悬浮 + 圆角阴影；placement=bottom/top 时贴边整宽，高度 ≤80% 屏高
 *   23 内容超 maxHeight 不滚动，改为显示「内容较多 · 查看全部」并回调，由宿主跳独立页
 *   24 不提供全屏 loading / 遮罩形态
 *   38 颜色取 today_* 资源，尺寸为内部常量
 *
 * 用法：
 *   val panel = EinkPanel(context).apply {
 *       setTitle("目录")
 *       setBody(myContentView)
 *       addAction("取消") { hide() }
 *       addAction("确定") { ... }
 *       onCloseClick = { hide() }
 *       onOverflowClick = { startActivity(Intent(this, AllActivity::class.java)) }
 *   }
 *   parent.addView(panel)
 *   panel.show()
 */
class EinkPanel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    enum class Placement { REPLACE, BOTTOM, TOP }

    /** 内容超限时点「查看全部」的回调（宿主自己跳独立页面） */
    var onOverflowClick: (() -> Unit)? = null

    /** 关闭按钮回调 */
    var onCloseClick: (() -> Unit)? = null

    var title: CharSequence = ""
        set(value) {
            field = value
            titleView.text = value
        }

    var closable: Boolean = true
        set(value) {
            field = value
            closeView.visibility = if (value) VISIBLE else GONE
        }

    /** 内容最大高度，默认 80% 屏高（约束 22） */
    var maxContentHeightPx: Int = 0
        set(value) {
            field = value
            bodyHost.maxHeightPx = value
            bodyHost.requestLayout()
            post { checkOverflow() }
        }

    var placement: Placement = Placement.REPLACE
        set(value) {
            field = value
            applyPlacement()
        }

    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density + 0.5f).toInt()

    private val titleView = TextView(context).apply {
        textSize = 18f
        setTypeface(typeface, Typeface.BOLD)  // 字重 600
        setTextColor(context.getColor(R.color.today_ink))
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
    }

    private val closeView = TextView(context).apply {
        text = "关闭"
        textSize = 16f
        setTextColor(context.getColor(R.color.today_ink))
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(8), 0, dp(8), 0)
        isClickable = true
    }

    private val header = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        addView(titleView)
        addView(closeView)
    }

    private val divider = View(context).apply {
        // 标题下 1px #BBBBBB 分隔线（约束 20）
        setBackgroundColor(context.getColor(R.color.today_rule))
    }

    private val bodyHost = MaxHeightFrameLayout(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    private val overflowHint = TextView(context).apply {
        text = "内容较多 · 查看全部"
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(context.getColor(R.color.today_ink))
        minHeight = dp(44)
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
        isClickable = true
    }

    private val footer = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    init {
        orientation = VERTICAL
        setPadding(dp(8), dp(8), dp(8), dp(8))
        background = panelBackground()
        // 直角 2dp 黑框 + 白底（约束 20）

        maxContentHeightPx = (resources.displayMetrics.heightPixels * 0.8f).toInt()

        addView(header)
        addView(divider, LayoutParams(LayoutParams.MATCH_PARENT, dp(1)).apply {
            topMargin = dp(8)
        })
        addView(bodyHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        addView(overflowHint)
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        closeView.setOnClickListener {
            onCloseClick?.invoke()
            hide()
        }
        overflowHint.setOnClickListener { onOverflowClick?.invoke() }
        visibility = GONE
    }

    // ---------------- 对外 API ----------------

    fun setBody(view: View) {
        bodyHost.removeAllViews()
        bodyHost.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        post { checkOverflow() }
    }

    /** footer 按钮：白底 + 1dp 黑框 + 黑字，按下改 2dp 黑框（无动画） */
    fun addAction(text: CharSequence, onClick: () -> Unit) {
        val btn = TextView(context).apply {
            this.text = text
            textSize = 16f
            setTextColor(context.getColor(R.color.today_ink))
            gravity = Gravity.CENTER
            minHeight = dp(44)
            minWidth = dp(88)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = actionBackground(pressed = false)
            isClickable = true
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> v.background = actionBackground(pressed = true)
                    MotionEvent.ACTION_UP,
                    MotionEvent.ACTION_CANCEL -> v.background = actionBackground(pressed = false)
                }
                false
            }
            setOnClickListener { onClick() }
        }
        footer.addView(btn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(8)
        })
    }

    fun show() {
        visibility = VISIBLE
        post { checkOverflow() }
    }

    fun hide() {
        visibility = GONE
    }

    val isShowing: Boolean get() = visibility == VISIBLE

    // ---------------- 内部 ----------------

    private fun panelBackground(): GradientDrawable = GradientDrawable().apply {
        setColor(context.getColor(R.color.today_paper))
        cornerRadius = 0f
        setStroke(dp(2), context.getColor(R.color.today_ink))
    }

    private fun actionBackground(pressed: Boolean): GradientDrawable = GradientDrawable().apply {
        setColor(context.getColor(R.color.today_paper))
        cornerRadius = 0f
        setStroke(dp(if (pressed) 2 else 1), context.getColor(R.color.today_ink))
    }

    private fun checkOverflow() {
        val content = bodyHost.getChildAt(0) ?: run {
            overflowHint.visibility = GONE
            return
        }
        if (bodyHost.width <= 0) {
            // 还没完成布局，等下一次
            bodyHost.post { checkOverflow() }
            return
        }
        val limit = maxContentHeightPx
        content.measure(
            MeasureSpec.makeMeasureSpec(bodyHost.width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        val overflow = content.measuredHeight > limit
        overflowHint.visibility = if (overflow) VISIBLE else GONE
        // 超出部分直接裁掉，不出现滚动条（约束 23）
        bodyHost.maxHeightPx = limit
    }

    private fun applyPlacement() {
        val lp = layoutParams ?: return
        if (lp is FrameLayout.LayoutParams) {
            lp.gravity = when (placement) {
                Placement.BOTTOM -> Gravity.BOTTOM
                Placement.TOP -> Gravity.TOP
                Placement.REPLACE -> Gravity.TOP
            }
            layoutParams = lp
        }
        if (placement != Placement.REPLACE) {
            layoutParams.width = ViewGroup.LayoutParams.MATCH_PARENT
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyPlacement()
    }

    /** 支持最大高度限制的 FrameLayout，超出部分裁切且不滚动 */
    private class MaxHeightFrameLayout(context: Context) : FrameLayout(context) {
        var maxHeightPx: Int = Int.MAX_VALUE

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val spec = if (maxHeightPx in 1 until MeasureSpec.getSize(heightMeasureSpec)) {
                MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            } else {
                heightMeasureSpec
            }
            super.onMeasure(widthMeasureSpec, spec)
            val h = measuredHeight.coerceAtMost(maxHeightPx)
            setMeasuredDimension(measuredWidth, h)
        }
    }
}
