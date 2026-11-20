package io.legado.app.lib.theme.view

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatCheckBox
import io.legado.app.lib.theme.accentColor
import io.legado.app.utils.applyTint

/**
 * 墨水屏硬约束 G33：Switch 的滑块位移是逐帧动画，会触发连续局部重绘并留残影。
 * 这里保留原类名（布局与调用方无需改动），但用 CheckBox 的 ☑ / ☐ 静态两态替代，
 * 只有两个离散状态，切换即一次重绘，无过渡。
 */
class ThemeSwitch(context: Context, attrs: AttributeSet?) :
    AppCompatCheckBox(context, attrs) {

    init {
        if (!isInEditMode) {
            applyTint(context.accentColor)
            buttonTintList = android.content.res.ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_checked),
                    intArrayOf()
                ),
                intArrayOf(android.graphics.Color.BLACK, android.graphics.Color.BLACK)
            )
        }
    }
}
