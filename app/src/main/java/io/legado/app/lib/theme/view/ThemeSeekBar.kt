package io.legado.app.lib.theme.view

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatSeekBar

/**
 * 墨水化：滑块与进度纯黑白，无 accent 彩色、无动画光晕。
 */
class ThemeSeekBar(context: Context, attrs: AttributeSet) : AppCompatSeekBar(context, attrs) {

    init {
        if (!isInEditMode) {
            thumbTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
            progressTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
            secondaryProgressTintList = android.content.res.ColorStateList.valueOf(0xFFBBBBBB.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0xFFDDDDDD.toInt())
        }
    }
}
