package io.legado.app.ui.today

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import io.legado.app.R

/**
 * 胶囊电池：描边外壳 + 按比例实心填充 + 右侧电极凸点，
 * 中间内嵌百分比数字（充电时带 ⚡ 前缀），数字颜色随填充自动反色保证可读。
 *
 * E-ink 单色：不使用第二种颜色，低电量(≤15%)留空壳并把数字加粗提示。
 */
class BatteryMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val ink = ContextCompat.getColor(context, R.color.today_ink)
    private val paper = ContextCompat.getColor(context, R.color.today_paper)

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
    private val bolt = Path()

    /** 百分比数字：始终白字 + 黑描边，压在黑填充或白底上都清晰 */
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = paper
        textAlign = Paint.Align.CENTER
        textSize = sp(8.5f)
        isFakeBoldText = true
    }
    private val textHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        textAlign = Paint.Align.CENTER
        textSize = sp(8.5f)
        strokeJoin = Paint.Join.ROUND
    }

    private val nubWidth = dp(2f)
    private val nubGap = dp(1f)
    private val bodyRadius = dp(3f)
    private val fillRadius = dp(2f)

    var percent: Int = 0
        set(value) {
            val v = value.coerceIn(0, 100)
            if (field != v) {
                field = v
                invalidate()
            }
        }

    var charging: Boolean = false
        set(value) {
            if (field != value) {
                field = value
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

        // 电量填充
        val inset = sw + dp(0.9f)
        val maxWidth = bodyRight - inset * 2f
        val fillWidth = if (isLow) 0f else maxWidth * percent / 100f
        if (fillWidth > dp(0.5f)) {
            rect.set(inset, inset, inset + fillWidth, h - inset)
            canvas.drawRoundRect(rect, fillRadius, fillRadius, solidPaint)
        }

        // 内嵌百分比：白字 + 黑描边，压在黑填充或白底上都清晰（如 54% 跨边界时 % 也可见）
        val label = buildString {
            if (charging) append('⚡')
            append(percent).append('%')
        }
        val baseline = h / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        val cx = bodyRight / 2f
        canvas.drawText(label, cx, baseline, textHaloPaint)
        canvas.drawText(label, cx, baseline, textPaint)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
    private fun sp(value: Float): Float = value * resources.displayMetrics.scaledDensity
}
