package io.legado.app.ui.book.read.page.delegate

import android.graphics.Canvas
import io.legado.app.ui.book.read.page.ReadView
import io.legado.app.ui.today.EinkRefresh

class NoAnimPageDelegate(readView: ReadView) : HorizontalPageDelegate(readView) {

    override fun onAnimStart(animationSpeed: Int) {
        if (!isCancel) {
            readView.fillPage(mDirection)
            // 墨水屏：切页后触发一次翻页刷新计数（由 EinkRefresh 决定何时全刷）。
            // 只计数不重复 invalidate——fillPage 已经把新内容标脏，
            // 再多一次整窗重绘会多出一帧，直接拖慢 EPD 出图。
            EinkRefresh.pageFlip(readView, invalidate = false)
        }
        // 无动画翻页没有滚动位移，post 出去的整窗 invalidate 是纯浪费，直接跳过
        stopScroll(invalidate = false)
    }

    override fun setBitmap() {
        // nothing
    }

    override fun onDraw(canvas: Canvas) {
        // nothing
    }

    override fun onAnimStop() {
        // nothing
    }


}
