package io.legado.app.lib.prefs

import android.app.Dialog
import androidx.appcompat.app.AlertDialog
import io.legado.app.ui.widget.eink.applyDStyle

/**
 * D 标准 Preference 二级弹窗统一样式。
 * 复用公共 [applyDStyle]：4dp 圆角黑描边外框 + 标题下划线 + 黑按钮 + 无遮罩。
 *
 * 供 ListPreferenceDialog / EditTextPreferenceDialog / MultiSelectListPreferenceDialog 共用。
 */
internal fun Dialog.applyEinkDStyle() {
    (this as? AlertDialog)?.applyDStyle()
}
