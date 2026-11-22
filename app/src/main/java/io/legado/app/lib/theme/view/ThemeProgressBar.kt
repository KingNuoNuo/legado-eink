package io.legado.app.lib.theme.view

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.widget.ProgressBar

/** 墨水化：进度纯黑白，无 accent 彩色。 */
class ThemeProgressBar(context: Context, attrs: AttributeSet) : ProgressBar(context, attrs) {

    init {
        if (!isInEditMode) {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
            progressTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
        }
    }
}
