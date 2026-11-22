package io.legado.app.ui.widget.eink

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import io.legado.app.R
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.ui.today.EinkRefresh
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx

/**
 * D 标准菜单弹窗（统一组件）：
 *  - 4dp 圆角 + 2dp 纯黑描边外框（bg_eink_panel_d）
 *  - 标题下方 3dp 黑下划线（bg_eink_title_underline）
 *  - 标题栏 32dp、菜单列表项 32dp 触控区，浅灰细分隔线，按下整行反色（EinkRefresh）
 *  - 无遮罩、无动画、无阴影
 *
 * 用于替代系统 PopupMenu / options menu 溢出，实现书架、书签、书源等右上角菜单的 D 统一。
 */
object EinkDMenu {

    data class Item(val title: CharSequence, val action: () -> Unit)

    fun show(
        context: Context,
        title: CharSequence,
        items: List<Item>
    ): AlertDialog {
        val ink = context.getPrimaryTextColor(ColorUtils.isColorLight(context.bottomBackground))
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dpToPx(), 6.dpToPx(), 12.dpToPx(), 8.dpToPx())
            setBackgroundResource(R.drawable.bg_eink_panel_d)
        }
        val tvTitle = TextView(context).apply {
            text = title
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ink)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(6.dpToPx(), 4.dpToPx(), 6.dpToPx(), 6.dpToPx())
        }
        val titleWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(tvTitle, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 32.dpToPx()))
            addView(View(context).apply { setBackgroundResource(R.drawable.bg_eink_title_underline) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 2.dpToPx()))
        }
        root.addView(titleWrap, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        lateinit var dialog: AlertDialog
        dialog = AlertDialog.Builder(context).setView(root).create()
        items.forEachIndexed { index, item ->
            val row = TextView(context).apply {
                text = item.title
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                setPadding(8.dpToPx(), 0, 8.dpToPx(), 0)
                setTextColor(ink)
                setBackgroundResource(R.drawable.bg_touch_frame_d)
            }
            root.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 32.dpToPx()))
            if (index < items.lastIndex) {
                root.addView(View(context).apply {
                    setBackgroundColor(context.getColor(R.color.btn_bg_press))
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
            }
            EinkRefresh.attachTap(row, EinkRefresh.Feedback.ROW) {
                dialog.dismiss()
                item.action()
            }
        }
        dialog.setOnShowListener {
            dialog.window?.run {
                setBackgroundDrawableResource(R.drawable.bg_eink_panel_d)
                setDimAmount(0f)
                setGravity(Gravity.TOP or Gravity.END)
                // 按最长条目文字测量窗口宽度，避免默认近全屏宽度导致右侧大片留白
                val paint = android.graphics.Paint().apply { textSize = 14f * context.resources.displayMetrics.scaledDensity }
                val maxText = maxOf(
                    paint.measureText(title.toString()),
                    items.maxOfOrNull { paint.measureText(it.title.toString()) } ?: 0f
                ).toInt()
                // 根左右 12dp*2 + 行内左右 8dp*2 + 文字右余量 16dp
                val chrome = 24.dpToPx() + 16.dpToPx() + 16.dpToPx()
                val desired = maxText + chrome
                val maxWidth = (context.resources.displayMetrics.widthPixels * 0.55f).toInt()
                setLayout(desired.coerceAtMost(maxWidth), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        }
        dialog.show()
        return dialog
    }
}
