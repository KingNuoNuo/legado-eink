package io.legado.app.ui.today

import android.app.Activity
import android.view.MotionEvent

/**
 * 右边缘向左滑 → finish() 返回桌面。
 * 供负一屏（AppDrawerActivity）与全部应用（AllAppsActivity）复用。
 *
 * 只在「右边缘带 + 明显的横向左滑 + 侧向偏差小」时触发，
 * 避免和列表项点击、右上角按钮、纵向翻页冲突。
 */
class SwipeBackToHome(
    private val activity: Activity,
    /** 触发滑动后的动作；默认 finish()。可传自定义跳转（如返回书架/桌面主页）。 */
    private val onBack: (() -> Unit)? = null
) {

    companion object {
        private const val EDGE_RATIO = 0.2f      // 右边缘触发带占屏宽比例
        private const val SWIPE_MIN_DP = 72f     // 触发所需最小左滑距离
        private const val SWIPE_TOLERANCE_DP = 120f // 允许的纵向偏差
    }

    private var downX = 0f
    private var downY = 0f
    private var fromRightEdge = false
    private var consumed = false

    private fun dp(v: Float): Float =
        v * activity.resources.displayMetrics.density

    /** 在宿主 Activity 的 dispatchTouchEvent 里调用，返回是否消费该事件。 */
    fun onTouchEvent(ev: MotionEvent): Boolean {
        val w = activity.resources.displayMetrics.widthPixels
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                consumed = false
                downX = ev.x
                downY = ev.y
                fromRightEdge = ev.x >= w * (1 - EDGE_RATIO)
            }
            MotionEvent.ACTION_MOVE -> {
                if (consumed) return true
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (fromRightEdge && -dx > dp(SWIPE_MIN_DP) && kotlin.math.abs(dy) < dp(SWIPE_TOLERANCE_DP)) {
                    consumed = true
                    if (onBack != null) {
                        onBack.invoke()
                    } else {
                        activity.finish()
                    }
                    @Suppress("DEPRECATION")
                    activity.overridePendingTransition(0, 0)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                consumed = false
                fromRightEdge = false
            }
        }
        return consumed
    }
}
