package io.legado.app.ui.book.search

import android.content.Context
import android.view.ViewGroup
import io.legado.app.R
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.databinding.ItemSearchProcessBinding

/**
 * 搜索过程面板 adapter：按书源一行，显示状态、耗时与阶段明细。
 * 墨水屏纯文字，无颜色徽章/动画。
 */
class SearchProcessAdapter(context: Context) :
    RecyclerAdapter<SearchProcessStore.SourceProcess, ItemSearchProcessBinding>(context) {

    override fun getViewBinding(parent: ViewGroup): ItemSearchProcessBinding =
        ItemSearchProcessBinding.inflate(inflater, parent, false)

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemSearchProcessBinding,
        item: SearchProcessStore.SourceProcess,
        payloads: MutableList<Any>
    ) {
        binding.tvSource.text = item.name.ifBlank { item.url }
        binding.tvStatus.text = item.statusText
        binding.tvCost.text = if (item.costMs > 0) {
            if (item.costMs >= 1000) String.format("%.1fs", item.costMs / 1000f)
            else "${item.costMs}ms"
        } else {
            ""
        }
        //明细只显示最近 8 行，避免占满墨水屏
        binding.tvDetail.text = if (item.lines.isEmpty()) {
            "—"
        } else {
            item.lines.takeLast(8).joinToString("\n")
        }
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemSearchProcessBinding) {
        //纯展示
    }
}
