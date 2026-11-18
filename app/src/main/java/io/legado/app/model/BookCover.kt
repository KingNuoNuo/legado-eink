package io.legado.app.model

import android.annotation.SuppressLint
import android.graphics.drawable.Drawable
import androidx.annotation.Keep
import io.legado.app.R
import splitties.init.appCtx

/**
 * 魔改版：封面图片功能已移除。
 *
 * 这里只保留「书名文字占位」所需的默认占位图和两个绘制开关，
 * 供 CoverImageView 与内容提供器 ReaderProvider 使用；
 * 不再有自定义封面位图解码、模糊背景、封面换源搜索、夜间封面分支。
 */
@Keep
object BookCover {

    const val drawBookName = true
    const val drawBookAuthor = true

    lateinit var defaultDrawable: Drawable
        private set

    init {
        upDefaultCover()
    }

    @SuppressLint("UseCompatLoadingForDrawables")
    fun upDefaultCover() {
        defaultDrawable = appCtx.resources.getDrawable(R.drawable.image_cover_default, null)
    }

}
