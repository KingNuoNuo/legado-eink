package io.legado.app.help.glide

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.Registry
import com.bumptech.glide.annotation.GlideModule
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool
import com.bumptech.glide.load.engine.cache.LruResourceCache
import com.bumptech.glide.load.engine.cache.MemorySizeCalculator
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.module.AppGlideModule
import com.bumptech.glide.request.RequestOptions
import io.legado.app.ui.today.TodayGoMode
import java.io.InputStream


@Suppress("unused")
@GlideModule
class LegadoGlideModule : AppGlideModule() {

    override fun applyOptions(context: Context, builder: GlideBuilder) {
        if (TodayGoMode.isGo(context)) {
            builder.setDefaultRequestOptions(
                RequestOptions().format(DecodeFormat.PREFER_RGB_565)
            )
            val calculator = MemorySizeCalculator.Builder(context)
                .setMemoryCacheScreens(1f)
                .setBitmapPoolScreens(1f)
                .build()
            builder.setMemoryCache(LruResourceCache(calculator.memoryCacheSize.toLong().coerceAtMost(8L * 1024 * 1024)))
            builder.setBitmapPool(LruBitmapPool(calculator.bitmapPoolSize.toLong().coerceAtMost(4L * 1024 * 1024)))
        }
    }

    override fun registerComponents(context: Context, glide: Glide, registry: Registry) {
        registry.replace(
            GlideUrl::class.java,
            InputStream::class.java,
            OkHttpModeLoaderFactory
        )
    }

}