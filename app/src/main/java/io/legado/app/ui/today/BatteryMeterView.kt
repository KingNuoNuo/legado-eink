package io.legado.app.ui.today

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import io.legado.app.R

/**
 * 胶囊电池：描边外壳 + 按比例实心填充 + 右侧电极凸点。
 * 电量 ≤15% 时只画空壳（配合数字加粗）作低电量提示，不引入第二种颜色。
 */
class BatteryMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val ink = ContextCompat.getColor(context, R.color.today_ink)

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    private val nubWidth = dp(2f)
    private val nubGap = dp(1f)
    private val bodyRadius = dp(2.5f)
    private val fillRadius = dp(1.4f)

    var percent: Int = 0
        set(value) {
            val v = value.coerceIn(0, 100)
            if (field != v) {
                field = v
                invalidate()
            }
        }

    private val isLow: Boolean get() = percent <= 15

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val w = width.toFloat()
        val bodyRight = w - nubWidth - nubGap
        val sw = if (isLow) dp(1.6f) else dp(1f)
        strokePaint.strokeWidth = sw

        // 外壳
        rect.set(sw / 2f, sw / 2f, bodyRight - sw / 2f, h - sw / 2f)
        canvas.drawRoundRect(rect, bodyRadius, bodyRadius, strokePaint)

        // 电极凸点
        val nubH = h * 0.42f
        rect.set(bodyRight + nubGap, (h - nubH) / 2f, w, (h + nubH) / 2f)
        canvas.drawRoundRect(rect, dp(0.8f), dp(0.8f), solidPaint)

        // 电量填充；低电量留空壳，配合数字加粗
        if (!isLow && percent > 0) {
            val inset = sw + dp(0.9f)
            val maxWidth = bodyRight - inset * 2f
            val fillWidth = maxWidth * percent / 100f
            if (fillWidth > dp(0.5f)) {
                rect.set(inset, inset, inset + fillWidth, h - inset)
                canvas.drawRoundRect(rect, fillRadius, fillRadius, solidPaint)
            }
        }
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
