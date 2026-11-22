package io.legado.app.ui.widget.eink

import android.content.Context
import androidx.recyclerview.widget.LinearLayoutManager

/**
 * 风格 L / G：不可手势滚动的线性布局管理器。
 *
 * 覆盖 canScrollVertically() 让 RecyclerView 认为自己不能滚动，
 * 从根源禁止手指拖动；但 scrollToPosition() 仍可用，按钮翻页照常工作。
 */
class NoScrollLinearLayoutManager(context: Context) : LinearLayoutManager(context) {

    override fun canScrollVertically(): Boolean = false

    override fun canScrollHorizontally(): Boolean = false
}
