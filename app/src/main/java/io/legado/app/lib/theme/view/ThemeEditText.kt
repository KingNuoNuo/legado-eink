package io.legado.app.lib.theme.view

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatEditText
import io.legado.app.R

class ThemeEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AppCompatEditText(context, attrs) {

    init {
        // D 标准：全 App 输入框统一 4dp 圆角黑描边纸白底，去掉彩色 tint
        setBackgroundResource(R.drawable.bg_eink_field_d)
    }
}
