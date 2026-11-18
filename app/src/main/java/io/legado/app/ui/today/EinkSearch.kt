package io.legado.app.ui.today

import android.content.Context
import android.graphics.Color
import android.view.View
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.ui.widget.TitleBar
import io.legado.app.utils.setEdgeEffectColor

/**
 * 搜索页的 E-Ink 化处理（SearchActivity / SearchContentActivity / ExploreFragment 共用）。
 *
 * 这些页面沿用工程的 AppTheme.Light，BaseActivity.initTheme() 会把主题设回去，
 * 因此不改主题，只在视图层把彩色/圆角/投影/Ripple 抹掉：
 *  - TitleBar 传纯白背景（TitleBar 仅对半透明背景加 elevation，纯白无投影）
 *  - RecyclerView 去掉滚动条/边缘光晕/overscroll
 */
object EinkSearch {

    fun paperTitleBar(titleBar: TitleBar) {
        titleBar.setBackgroundColor(ContextCompat.getColor(titleBar.context, R.color.today_paper))
        titleBar.elevation = 0f
        titleBar.setTitleTextColor(ContextCompat.getColor(titleBar.context, R.color.today_ink))
    }

    fun paperList(rv: RecyclerView, context: Context) {
        rv.setBackgroundColor(ContextCompat.getColor(context, R.color.today_paper))
        rv.overScrollMode = View.OVER_SCROLL_NEVER
        rv.isVerticalScrollBarEnabled = false
        rv.isHorizontalScrollBarEnabled = false
        // 边缘光晕在墨水屏上是持续重绘源，置透明
        rv.setEdgeEffectColor(Color.TRANSPARENT)
    }
}
