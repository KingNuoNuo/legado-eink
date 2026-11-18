package io.legado.app.utils

import android.content.Context
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import androidx.annotation.AnimRes

/** 固化：墨水屏上所有 View 动画时长归零，不再有 isEInkMode 分支 */
fun loadAnimation(context: Context, @AnimRes id: Int): Animation {
    val animation = AnimationUtils.loadAnimation(context, id)
    animation.duration = 0
    return animation
}