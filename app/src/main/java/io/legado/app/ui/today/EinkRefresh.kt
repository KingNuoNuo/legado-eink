package io.legado.app.ui.today

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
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

    /** 按下反馈类型：小按钮用黑框，整行列表用整行反色 */
    enum class Feedback {
        /** 保留原背景 + 叠加 2dp 黑框（翻页箭头、小按钮） */
        SMALL,
        /** 整行瞬时黑底白字，内部所有 TextView 转纸白（设置行、应用项） */
        ROW
    }

    interface EpdBridge {
        /** full = true 走全刷(GC16)，false 走快速局部(A2/DU) */
        fun refresh(view: View, full: Boolean)
    }

    @Volatile
    var epdBridge: EpdBridge? = null

    private const val KEY_THRESHOLD = "todayFullRefreshThreshold"
    private var partialCount = 0

    /**
     * 一帧内的多次请求合并成「一次有效刷新」，只发一次 EPD 调用。
     * count=false：普通脏刷（状态栏/进度/菜单），只刷新不计数，避免污染翻页阈值语义。
     * count=true ：翻页刷新，计入阈值。阈值 = 用户看到的「页数」。
     */
    private val mergeHandler = Handler(Looper.getMainLooper())
    private var pendingView: View? = null
    private var pendingCount = false

    private val mergeTask = Runnable {
        val v = pendingView
        val count = pendingCount
        pendingView = null
        pendingCount = false
        if (v != null) {
            epdBridge?.refresh(v, false)
            if (count) {
                partialCount++
                if (partialCount >= threshold(v.context)) full(v)
            }
        }
    }

    /** 每多少次局部刷新后强制全刷一次，可在今日设置里调。接厂商 EPD 后放宽到 30（与阅文量产参数一致） */
    fun threshold(context: Context): Int = context.getPrefInt(KEY_THRESHOLD, 30).coerceIn(3, 40)

    /** 普通局部刷新（状态栏/进度/菜单）：只刷不计数，残影由翻页计数或手动全刷清理 */
    fun partial(view: View) {
        view.invalidate()
        schedule(view, count = false)
    }

    /**
     * 翻页刷新：刷 + 计数。阈值即用户理解的「翻多少页全刷一次」。
     * 阅读正文与列表整页替换都应走这里，而不是 partial。
     *
     * @param invalidate 调用方是否还需要这里再补一次整窗 invalidate。
     * 阅读正文走 fillPage 已经把内容标脏，[invalidate] 传 false 可省掉一帧；
     * 列表整页替换（RecyclerView 换数据）同理。
     */
    fun pageFlip(view: View, invalidate: Boolean = true) {
        if (invalidate) view.invalidate()
        schedule(view, count = true)
    }

    private fun schedule(view: View, count: Boolean) {
        pendingView = view
        if (count) pendingCount = true
        mergeHandler.removeCallbacks(mergeTask)
        mergeHandler.post(mergeTask)
    }

    fun full(view: View) {
        // 全刷时丢弃尚未落地的合并任务，避免紧接着又发一次局部刷新
        mergeHandler.removeCallbacks(mergeTask)
        pendingView = null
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
     * 瞬时按下反馈：ACTION_DOWN 保留原背景并叠加 2dp 黑框（内部文字/图标反色为纸白），
     * ACTION_UP 立刻还原并执行点击。不用 Ripple / StateListAnimator / 属性动画，避免墨水屏拖影。
     * 注意：背景必须在 DOWN 时动态读取，不能用闭包里初始捕获的旧值——
     * 否则像翻页箭头这种「attach 之后才设置背景」的控件，按下后会丢失自己的背景。
     */
    fun attachTap(
        view: View,
        feedback: Feedback = Feedback.SMALL,
        onClick: () -> Unit
    ) {
        attachTouchInternal(view, feedback, onClick, onLongClick = null)
    }

    /** 按按下类型施加反馈：ROW 整行反色，SMALL 叠黑框；仅 ROW 把文字/图标转纸白。 */
    private fun press(
        view: View,
        ink: Int,
        paper: Int,
        texts: List<TextView>,
        icons: List<ImageView>,
        feedback: Feedback
    ) {
        view.background = when (feedback) {
            Feedback.ROW -> ColorDrawable(ink)              // 整行黑底白字
            Feedback.SMALL -> pressedFrame(view, ink)       // 小按钮黑框
        }
        if (feedback == Feedback.ROW) {
            texts.forEach { it.setTextColor(paper) }
            icons.forEach { it.imageTintList = ColorStateList.valueOf(paper) }
        }
    }

    /**
     * 按下反馈：保留原背景，叠加一圈 2dp 黑框（符合墨水屏规范，不用整块黑底、不用 ripple）。
     * 原背景可能是箭头 InsetDrawable 或 null；LayerDrawable 让两者共存，UP 时整体还原。
     */
    private fun pressedFrame(view: View, ink: Int): Drawable {
        val base = view.background
        val density = view.context.resources.displayMetrics.density
        // 3dp 描边：翻页条按钮上下只有 48dp 高，2dp 居中描边的外半边容易被父容器
        // padding 裁掉，墨水屏 A2 快速刷又对细横线不敏感，导致上下边框看不清。
        val stroke = (3 * density + 0.5f).toInt()
        val radius = (4 * density + 0.5f).toInt()  // 4dp 圆角矩形，与 bg_touch_frame 一致
        val frame = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setStroke(stroke, ink)
            cornerRadius = radius.toFloat()
        }
        if (base == null) {
            // 无背景时用 InsetDrawable 把框整体内缩 1dp，保证描边落在 View 内不被裁
            val inset = (1 * density + 0.5f).toInt()
            return android.graphics.drawable.InsetDrawable(frame, inset, inset, inset, inset)
        }
        val layers = LayerDrawable(arrayOf(base, frame))
        // 把描边层四边内缩 1dp（不影响原背景层）
        val inset = (1 * density + 0.5f).toInt()
        layers.setLayerInset(1, inset, inset, inset, inset)
        return layers
    }

    /**
     * 同 [attachTap]，但额外支持长按。
     * OnTouchListener 一律返回 true 才能拿到完整手势，因此系统 OnLongClickListener 不会触发，
     * 这里用 Handler 自己计时：按住超过 500ms 判定为长按，执行 [onLongClick] 并取消本次点击。
     */
    fun attachTapWithLongPress(
        view: View,
        onClick: () -> Unit,
        onLongClick: () -> Unit,
        feedback: Feedback = Feedback.SMALL
    ) {
        attachTouchInternal(view, feedback, onClick, onLongClick)
    }

    private fun attachTouchInternal(
        view: View,
        feedback: Feedback,
        onClick: () -> Unit,
        onLongClick: (() -> Unit)?
    ) {
        val textViews = ArrayList<TextView>()
        val iconViews = ArrayList<ImageView>()
        collectViews(view, textViews, iconViews)
        val ink = ContextCompat.getColor(view.context, R.color.today_ink)
        val paper = ContextCompat.getColor(view.context, R.color.today_paper)
        val handler = if (onLongClick != null) Handler(Looper.getMainLooper()) else null
        var armed = false
        var longFired = false
        var pressedBg: Drawable? = null
        var savedTexts: List<Pair<TextView, Int>> = emptyList()
        var savedIcons: List<Pair<ImageView, ColorStateList?>> = emptyList()

        val longRunnable = if (onLongClick != null) {
            Runnable {
                if (armed) {
                    longFired = true
                    restore(view, pressedBg, savedTexts, savedIcons)
                    partial(view)
                    onLongClick()
                }
            }
        } else {
            null
        }

        view.isClickable = true
        view.setOnTouchListener { v, ev ->
            if (!v.isEnabled) {
                if (armed) {
                    longRunnable?.let { handler?.removeCallbacks(it) }
                    restore(v, pressedBg, savedTexts, savedIcons)
                    armed = false
                }
                return@setOnTouchListener false
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    armed = true
                    longFired = false
                    pressedBg = v.background
                    if (feedback == Feedback.ROW) {
                        savedTexts = textViews.map { it to it.currentTextColor }
                        savedIcons = iconViews.map { it to it.imageTintList }
                    }
                    press(v, ink, paper, textViews, iconViews, feedback)
                    partial(v)
                    longRunnable?.let { handler?.postDelayed(it, 500L) }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (armed && (ev.x < 0f || ev.x > v.width || ev.y < 0f || ev.y > v.height)) {
                        longRunnable?.let { handler?.removeCallbacks(it) }
                        restore(v, pressedBg, savedTexts, savedIcons)
                        partial(v)
                        armed = false
                        longFired = false
                    }
                }
                MotionEvent.ACTION_UP -> {
                    longRunnable?.let { handler?.removeCallbacks(it) }
                    if (armed) {
                        restore(v, pressedBg, savedTexts, savedIcons)
                        partial(v)
                        if (!longFired) onClick()
                    }
                    armed = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    longRunnable?.let { handler?.removeCallbacks(it) }
                    if (armed) {
                        restore(v, pressedBg, savedTexts, savedIcons)
                    }
                    armed = false
                    longFired = false
                }
            }
            true
        }
    }

    private fun collectViews(
        v: View,
        texts: MutableList<TextView>,
        icons: MutableList<ImageView>
    ) {
        when (v) {
            is TextView -> texts.add(v)
            is ImageView -> icons.add(v)
            is ViewGroup -> for (i in 0 until v.childCount) {
                collectViews(v.getChildAt(i), texts, icons)
            }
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
}
