package io.legado.app.lib.theme.view

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatCheckBox
import androidx.core.widget.CompoundButtonCompat
import io.legado.app.R

/** A 款静态胶囊；保留复选框语义、选中状态与监听行为。 */
class ThemeSwitch(context: Context, attrs: AttributeSet?) : AppCompatCheckBox(context, attrs) {

    init {
        CompoundButtonCompat.setButtonTintList(this, null)
        setButtonDrawable(R.drawable.eink_capsule_switch)
    }
}
