package io.legado.app.ui.widget.eink

import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.R
import androidx.appcompat.app.AlertDialog
import io.legado.app.R as AppR
import io.legado.app.utils.dpToPx

/**
 * 菜单/弹窗「统一 D 标准」的公共扩展集合。
 *
 * D 标准 = 2dp 圆角 + 2dp 纯黑描边外框（bg_eink_panel_d）+ 标题下划线 + 无遮罩。
 * 所有种类的菜单都从这里取样式，避免各写一套导致风格杂乱。
 */

/** AlertDialog 套 D 外框 + 标题下划线；build()/show() 之后调用。 */
fun AlertDialog.applyDStyle(): AlertDialog = apply {
    window?.setBackgroundDrawableResource(AppR.drawable.bg_eink_panel_d)
    window?.setDimAmount(0f)
    window?.decorView?.post {
        listOf(
            AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL
        ).forEach { getButton(it)?.setTextColor(Color.BLACK) }
        addTitleUnderline()
    }
}

/** 在 AlertDialog 标题 TextView 后紧跟插一条 2dp 黑下划线（D 标准）。 */
fun AlertDialog.addTitleUnderline() {
    val decor = window?.decorView as? ViewGroup ?: return
    if (hasUnderline(decor)) return
    val titleView = decor.findViewById<View>(R.id.alertTitle) ?: findTitleByTag(decor) ?: return
    // D 标准：标题加粗
    if (titleView is TextView) titleView.setTypeface(titleView.typeface, android.graphics.Typeface.BOLD)
    val parent = titleView.parent as? ViewGroup ?: return
    val idx = parent.indexOfChild(titleView)
    if (idx < 0) return
    val line = View(context).apply {
        tag = "eink_d_title_underline"
        setBackgroundColor(Color.BLACK)
    }
    val lp = if (parent is LinearLayout) {
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 2.dpToPx())
    } else {
        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 2.dpToPx())
    }
    parent.addView(line, (idx + 1).coerceAtMost(parent.childCount), lp)
}

private fun AlertDialog.findTitleByTag(root: ViewGroup): TextView? {
    for (i in 0 until root.childCount) {
        val c = root.getChildAt(i)
        if (c is TextView && c.id == R.id.alertTitle) return c
        if (c is ViewGroup) findTitleByTag(c)?.let { return it }
    }
    return null
}

private fun hasUnderline(root: ViewGroup): Boolean {
    for (i in 0 until root.childCount) {
        val c = root.getChildAt(i)
        if (c.tag == "eink_d_title_underline") return true
        if (c is ViewGroup && hasUnderline(c)) return true
    }
    return false
}

/** 给任意锚点显示 EinkDMenu 的便捷入口（保留给后续新菜单复用）。 */
fun showDMenu(
    anchor: View,
    title: CharSequence,
    items: List<EinkDMenu.Item>
) = EinkDMenu.show(anchor.context, title, items)
