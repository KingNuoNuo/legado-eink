package io.legado.app.ui.widget.eink

import android.app.Dialog
import androidx.fragment.app.DialogFragment
import io.legado.app.R
import io.legado.app.utils.dpToPx

/**
 * D 标准二级配置弹窗统一窗口样式：
 *  - window 背景 = bg_eink_panel_d（2dp 圆角 + 2dp 黑描边）
 *  - 四周留 8dp 让圆角/描边完整显示
 *  - 无遮罩（FLAG_DIM_BEHIND 由调用方按需清）
 *
 * 供「设置」里所有二级弹窗 / 子菜单页面在 onStart 或 onCreateDialog 后调用。
 */
fun Dialog.applyEinkDWindow() {
    window?.setBackgroundDrawableResource(R.drawable.bg_eink_panel_d)
    val p = 8.dpToPx()
    window?.decorView?.setPadding(p, p, p, p)
}

fun DialogFragment.applyEinkDWindow() {
    dialog?.applyEinkDWindow()
}
