package io.legado.app.ui.widget.number

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import io.legado.app.R
import io.legado.app.utils.applyTint

/**
 * 墨水屏硬约束 G31：滚轮选择器（NumberPicker / 惯性滚动）禁用，
 * 改为「静态单选列表点选 + 确定按钮」。
 *
 * G34：选中态不用大面积底色，改用「左侧 4dp 黑竖条 + 字重加粗」。
 * F23：弹层内部禁止二次滚动，本列表项数有限，直接整块铺开。
 * 对外 API 保持不变，调用方无需改动。
 */
class NumberPickerDialog(private val context: Context) {

    private val builder = AlertDialog.Builder(context)
    private var maxValue: Int? = null
    private var minValue: Int? = null
    private var value: Int? = null

    private var customTextId: Int? = null
    private var customListener: (() -> Unit)? = null

    /** 文字选项：下标 = value - min，缺省回退为数字 */
    private var labels: Array<CharSequence>? = null

    fun setTitle(title: String): NumberPickerDialog {
        builder.setTitle(title)
        return this
    }

    fun setMaxValue(value: Int): NumberPickerDialog {
        maxValue = value
        return this
    }

    fun setMinValue(value: Int): NumberPickerDialog {
        minValue = value
        return this
    }

    fun setValue(value: Int): NumberPickerDialog {
        this.value = value
        return this
    }

    fun setCustomButton(textId: Int, listener: (() -> Unit)?): NumberPickerDialog {
        customTextId = textId
        customListener = listener
        return this
    }

    /** 用文字代替数字（如方向选项）；数组下标从 minValue 起算 */
    fun setLabels(labels: Array<CharSequence>): NumberPickerDialog {
        this.labels = labels
        return this
    }

    fun show(callBack: ((value: Int) -> Unit)?) {
        val min = minValue ?: 1
        val max = maxValue ?: min
        var selected = (value ?: min).coerceIn(min, max)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }

        fun render() {
            root.removeAllViews()
            for (v in min..max) {
                val isSel = v == selected
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(44)
                    isClickable = true
                }
                // 左侧 4dp 选中竖条（G34）
                val bar = View(context).apply {
                    setBackgroundColor(if (isSel) Color.BLACK else Color.TRANSPARENT)
                }
                row.addView(bar, LinearLayout.LayoutParams(dp(4), dp(28)))

                val tv = TextView(context).apply {
                    text = labels?.getOrNull(v - min) ?: v.toString()
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setTextColor(if (isSel) Color.BLACK else 0xFF555555.toInt())
                    setTypeface(null, if (isSel) Typeface.BOLD else Typeface.NORMAL)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                }
                row.addView(
                    tv,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )

                row.setOnClickListener {
                    selected = v
                    render()
                }
                root.addView(row)
            }
        }
        render()

        builder.setView(root)
        builder.setPositiveButton(R.string.ok) { _, _ -> callBack?.invoke(selected) }
        builder.setNegativeButton(R.string.cancel, null)
        customTextId?.let { id ->
            builder.setNeutralButton(id) { _, _ -> customListener?.invoke() }
        }

        val dialog = builder.show().applyTint()
        // D 标准：4dp 圆角黑描边外框 + 按钮纯黑，无遮罩
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_eink_panel_d)
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)
            .forEach { dialog.getButton(it)?.setTextColor(Color.BLACK) }
        // F20：禁止半透明遮罩
        dialog.window?.setDimAmount(0f)
    }

    private fun dp(v: Int): Int =
        (v * context.resources.displayMetrics.density + 0.5f).toInt()
}
