package io.legado.app.ui.widget.eink

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import io.legado.app.R
import io.legado.app.utils.dpToPx

/**
 * 朗读面板标题右侧的「音频缓冲进度条」。
 *
 * 为什么要自绘而不是叠两个 View：
 * 墨水屏是按「脏矩形 + 局部刷新」上屏的，两个子 View 各自改宽度会先各自 requestLayout，
 * 再分别 invalidate，屏上就会出现"数字已经 192/323、灰条还停在 180/323"的一帧错位。
 * 这里把轨道、已缓冲、已播放三段画在同一张 Canvas 上，一次 invalidate 出图，永远不会劈叉。
 *
 * 语义（与市面上视频播放器一致）：
 *  - 轨道：还没合成的空槽
 *  - 灰段 [0, buffered]：已落盘、可直接播的片段
 *  - 黑段 [0, played]：本轮已经播完的片段，压在灰段之上
 */
class AloudBufferBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.dpToPx().toFloat()
        color = Color.BLACK
    }
    private val bufferedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.today_ink3)
    }
    private val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.today_ink)
    }

    private val rect = RectF()
    private val corner = 3.dpToPx().toFloat()
    private val inset = 2.dpToPx().toFloat()

    private var bufferedRatio = 0f
    private var playedRatio = 0f

    /**
     * @param buffered 已合成可播的片段占比（0..1）
     * @param played 本轮已播完的片段占比（0..1），会自动夹到 [0, buffered]
     */
    fun setRatio(buffered: Float, played: Float) {
        val b = buffered.coerceIn(0f, 1f)
        val p = played.coerceIn(0f, b)
        if (b == bufferedRatio && p == playedRatio) return
        bufferedRatio = b
        playedRatio = p
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val half = trackPaint.strokeWidth / 2f
        // 轨道：1dp 纯黑描边，透明内里（墨水屏不用灰底，省对比度）
        rect.set(half, half, width - half, height - half)
        canvas.drawRoundRect(rect, corner, corner, trackPaint)

        val innerLeft = inset
        val innerRight = width - inset
        val innerWidth = innerRight - innerLeft
        if (innerWidth <= 0f) return
        val top = inset
        val bottom = height - inset

        if (bufferedRatio > 0f) {
            rect.set(innerLeft, top, innerLeft + innerWidth * bufferedRatio, bottom)
            canvas.drawRoundRect(rect, corner, corner, bufferedPaint)
        }
        if (playedRatio > 0f) {
            rect.set(innerLeft, top, innerLeft + innerWidth * playedRatio, bottom)
            canvas.drawRoundRect(rect, corner, corner, playedPaint)
        }
    }
}
