package io.legado.app.ui.widget.eink

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat
import io.legado.app.R
import io.legado.app.utils.getPrefInt

/**
 * 列表分页条布局：
 * 0：上一页 | 页码 | 下一页
 * 1：页码在左，胶囊式翻页控件在右
 * 2：胶囊式翻页控件在左，页码在右
 */
object EinkPagerStyle {

    const val KEY = "todayPagerStyle"
    const val CENTER = 0
    const val PAGE_LEFT = 1
    const val PAGE_RIGHT = 2

    private const val ENABLED = 0xFF000000.toInt()
    private const val DISABLED = 0xFF888888.toInt()
    private const val PILL_TAG = "eink_pager_pill"

    fun current(context: Context): Int = context.getPrefInt(KEY, CENTER).coerceIn(0, 2)

    fun label(style: Int): String = when (style) {
        PAGE_LEFT -> "页码居中 · 翻页键在右"
        PAGE_RIGHT -> "翻页键在左 · 页码居中"
        else -> "上一页 | 页码 | 下一页"
    }

    /** 只更新外观状态；每个方向自己的箭头独立变灰，胶囊边框保持稳定。 */
    fun setEnabled(view: TextView, enabled: Boolean) {
        view.isEnabled = enabled
        val color = if (enabled) ENABLED else DISABLED
        view.setTextColor(color)
        // 箭头是背景 InsetDrawable；tint 最内层 vector，不影响外框
        (view.tag as? Drawable)?.let { inset ->
            val inner = if (inset is InsetDrawable) inset.drawable else inset
            inner?.let { DrawableCompat.setTint(it.mutate(), color) }
        }
    }

    fun apply(
        tvPage: TextView,
        btnPrev: TextView,
        btnNext: TextView,
        style: Int = current(tvPage.context)
    ) {
        val buttonParent = btnPrev.parent as? LinearLayout ?: return
        // 样式 1/2 把两个按钮嵌进胶囊组；再次切换时回到真正的分页条父容器。
        val bar = if (buttonParent.tag == PILL_TAG) {
            buttonParent.parent as? LinearLayout ?: return
        } else {
            buttonParent
        }
        val ctx = bar.context
        val density = ctx.resources.displayMetrics.density
        fun dp(value: Int) = (value * density + 0.5f).toInt()

        // 先移除已有子项；若之前是胶囊布局，先将按钮从内部容器解挂，再按新选项组装。
        bar.removeAllViews()
        if (buttonParent !== bar) buttonParent.removeAllViews()
        btnPrev.background = null
        btnNext.background = null
        btnPrev.tag = null
        btnNext.tag = null
        bar.gravity = Gravity.CENTER_VERTICAL

        fun labelButton(view: TextView, text: String, widthDp: Int) {
            view.text = text
            view.gravity = Gravity.CENTER
            // 清掉箭头版 InsetDrawable 残留的 padding，否则文字被挤到换行
            view.setPadding(0, 0, 0, 0)
            // 按下反馈统一由 EinkRefresh.attachTap 的 pressedFrame 绘制（3dp 4dp 圆角框，
            // 整体内缩保证上下边不被裁）。这里不设背景，避免双层描边。
            view.background = null
            bar.addView(view, LinearLayout.LayoutParams(dp(widthDp), dp(48)))
        }

        /** weight>0 表示在剩余空间里居中；weight=0 表示靠边 */
        fun pageView(weight: Int) {
            tvPage.gravity = Gravity.CENTER
            tvPage.setPadding(0, 0, 0, 0)
            val lp = LinearLayout.LayoutParams(
                if (weight > 0) 0 else LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.weight = weight.toFloat()
            bar.addView(tvPage, lp)
        }

        fun arrowButton(view: TextView, iconId: Int) {
            view.text = ""
            // 用背景 InsetDrawable 绘制，图标在按钮内严格居中（修掉之前 compoundDrawable 偏上的问题）
            val icon = DrawableCompat.wrap(ctx.getDrawable(iconId)!!.mutate())
            DrawableCompat.setTint(icon, ENABLED)
            val hInset = (58 - 24) / 2   // 单元格 58dp，图标 24dp，水平居中
            val vInset = (48 - 24) / 2   // 高度 48dp，垂直居中
            val inset = InsetDrawable(icon, dp(hInset), dp(vInset), dp(hInset), dp(vInset))
            view.background = inset
            // InsetDrawable 会把 inset 写进 View padding；设完背景后再清零，避免残留影响后续分支
            view.setPadding(0, 0, 0, 0)
            view.tag = inset              // setEnabled 用它来 tint
        }

        fun pillGroup() {
            // 外层 44dp 保证触控区；背景用 layer-list 上下缩进，视觉为 32dp 扁框。
            val group = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                tag = PILL_TAG
                background = ctx.getDrawable(R.drawable.bg_eink_pager_capsule)
            }
            arrowButton(btnPrev, R.drawable.ic_eink_page_up)
            arrowButton(btnNext, R.drawable.ic_eink_page_down)

            group.addView(btnPrev, LinearLayout.LayoutParams(dp(58), dp(48)))
            // 竖线高 32dp，与扁框描边齐平、垂直居中，不冒出圆角
            val divider = View(ctx).apply { setBackgroundColor(ENABLED) }
            val dvLp = LinearLayout.LayoutParams(dp(1), dp(32))
            dvLp.gravity = Gravity.CENTER_VERTICAL
            group.addView(divider, dvLp)
            group.addView(btnNext, LinearLayout.LayoutParams(dp(58), dp(48)))
            bar.addView(group, LinearLayout.LayoutParams(dp(117), dp(48)))
        }

        /** 固定宽度占位，宽度 = 胶囊宽，让页码落在屏幕正中 */
        fun fixedSpacer() {
            bar.addView(View(ctx), LinearLayout.LayoutParams(dp(117), 1))
        }

        when (style) {
            PAGE_LEFT -> {
                // 左占位 = 右胶囊宽，页码落在屏幕正中，胶囊贴右
                fixedSpacer()
                pageView(1)
                pillGroup()
            }
            PAGE_RIGHT -> {
                // 胶囊贴左，右占位，页码落在屏幕正中
                pillGroup()
                pageView(1)
                fixedSpacer()
            }
            else -> {
                labelButton(btnPrev, "上一页", 72)
                pageView(1)
                labelButton(btnNext, "下一页", 72)
            }
        }
    }
}
