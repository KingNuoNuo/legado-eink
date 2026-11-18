package io.legado.app.ui.today

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.legado.app.R
import io.legado.app.utils.getPrefInt

/**
 * 墨水屏刷新策略。
 *
 * 标准 Android 没有电子纸刷新 API，能做到的是：
 *  - 把重绘限制在单个 View 的脏矩形（partial），而不是整屏
 *  - 累计 N 次局部刷新后主动做一次全刷，清掉累积残影
 *  - 提供手动全刷（长按空白）
 *
 * 如果设备厂商提供 EPD SDK（文石/Onyx、掌阅、墨案等），
 * 在 App 初始化时给 [epdBridge] 赋一个实现，就能拿到真正的 A2 / GC16 刷新。
 * 具体接入示例见 TODAY_LAUNCHER.md。
 */
object EinkRefresh {

    interface EpdBridge {
        /** full = true 走全刷(GC16)，false 走快速局部(A2/DU) */
        fun refresh(view: View, full: Boolean)
    }

    @Volatile
    var epdBridge: EpdBridge? = null

    private const val KEY_THRESHOLD = "todayFullRefreshThreshold"
    private var partialCount = 0

    /** 每多少次局部刷新后强制全刷一次，可在今日设置里调 */
    fun threshold(context: Context): Int = context.getPrefInt(KEY_THRESHOLD, 10).coerceIn(3, 40)

    /** 只让目标 View 失效；Android 绘制系统会按脏区裁剪 */
    fun partial(view: View) {
        view.invalidate()
        epdBridge?.refresh(view, false)
        partialCount++
        if (partialCount >= threshold(view.context)) full(view)
    }

    fun full(view: View) {
        partialCount = 0
        val decor = view.rootView
        epdBridge?.refresh(decor, true)
        decor.invalidate()
    }

    /** 长按空白手动全刷。无厂商 SDK 时用一次 120ms 硬切反色作为可见反馈（无动画） */
    fun manualFull(activity: Activity) {
        partialCount = 0
        val decor = activity.window.decorView
        epdBridge?.let {
            it.refresh(decor, true)
            decor.invalidate()
            return
        }
        val mask = View(activity).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        (decor as? ViewGroup)?.addView(mask)
        Handler(Looper.getMainLooper()).postDelayed({
            (mask.parent as? ViewGroup)?.removeView(mask)
            decor.invalidate()
        }, 120)
    }

    /**
     * 瞬时反色按下反馈：ACTION_DOWN 一帧切成黑底白字，ACTION_UP 立刻还原并执行点击。
     * 不用 Ripple / StateListAnimator / 属性动画，避免墨水屏上产生中间帧拖影。
     */
    fun attachTap(view: View, onClick: () -> Unit) {
        val texts = ArrayList<Pair<TextView, Int>>()
        val icons = ArrayList<Pair<ImageView, ColorStateList?>>()
        collect(view, texts, icons)
        val originBg: Drawable? = view.background
        val ink = ContextCompat.getColor(view.context, R.color.today_ink)
        val paper = ContextCompat.getColor(view.context, R.color.today_paper)
        var armed = false
        view.isClickable = true
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    armed = true
                    v.background = ColorDrawable(ink)
                    texts.forEach { it.first.setTextColor(paper) }
                    icons.forEach { it.first.imageTintList = ColorStateList.valueOf(paper) }
                    partial(v)
                }
                MotionEvent.ACTION_UP -> {
                    if (armed) {
                        restore(v, originBg, texts, icons)
                        partial(v)
                        onClick()
                    }
                    armed = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    restore(v, originBg, texts, icons)
                    armed = false
                }
            }
            true
        }
    }

    /**
     * 同 [attachTap]，但额外支持长按。
     * OnTouchListener 一律返回 true 才能拿到完整手势，因此系统 OnLongClickListener 不会触发，
     * 这里用 Handler 自己计时：按住超过 500ms 判定为长按，执行 [onLongClick] 并取消本次点击。
     */
    fun attachTapWithLongPress(
        view: View,
        onClick: () -> Unit,
        onLongClick: () -> Unit
    ) {
        val texts = ArrayList<Pair<TextView, Int>>()
        val icons = ArrayList<Pair<ImageView, ColorStateList?>>()
        collect(view, texts, icons)
        val originBg: Drawable? = view.background
        val ink = ContextCompat.getColor(view.context, R.color.today_ink)
        val paper = ContextCompat.getColor(view.context, R.color.today_paper)
        val handler = Handler(Looper.getMainLooper())
        var armed = false
        var longFired = false
        val longRunnable = Runnable {
            if (armed) {
                longFired = true
                restore(view, originBg, texts, icons)
                partial(view)
                onLongClick()
            }
        }
        view.isClickable = true
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    armed = true
                    longFired = false
                    v.background = ColorDrawable(ink)
                    texts.forEach { it.first.setTextColor(paper) }
                    icons.forEach { it.first.imageTintList = ColorStateList.valueOf(paper) }
                    partial(v)
                    handler.postDelayed(longRunnable, 500L)
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longRunnable)
                    if (armed) {
                        restore(v, originBg, texts, icons)
                        partial(v)
                        if (!longFired) onClick()
                    }
                    armed = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longRunnable)
                    restore(v, originBg, texts, icons)
                    armed = false
                    longFired = false
                }
            }
            true
        }
    }

    private fun restore(
        view: View,
        originBg: Drawable?,
        texts: List<Pair<TextView, Int>>,
        icons: List<Pair<ImageView, ColorStateList?>>
    ) {
        view.background = originBg
        texts.forEach { it.first.setTextColor(it.second) }
        icons.forEach { it.first.imageTintList = it.second }
    }

    private fun collect(
        view: View,
        texts: MutableList<Pair<TextView, Int>>,
        icons: MutableList<Pair<ImageView, ColorStateList?>>
    ) {
        when (view) {
            is TextView -> texts.add(view to view.currentTextColor)
            is ImageView -> icons.add(view to view.imageTintList)
            is ViewGroup -> for (i in 0 until view.childCount) {
                collect(view.getChildAt(i), texts, icons)
            }
        }
    }
}
