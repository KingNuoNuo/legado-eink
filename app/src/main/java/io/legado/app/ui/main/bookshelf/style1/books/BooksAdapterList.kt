package io.legado.app.ui.main.bookshelf.style1.books

import android.content.Context
import android.os.Bundle
import android.view.ViewGroup
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.data.entities.Book
import io.legado.app.databinding.ItemBookshelfListBinding
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import splitties.views.onLongClick

/**
 * 书架列表 · 墨水屏版
 *
 * 第一行「书名 + 右侧信息」，第二行「当前章节名」。
 * 网文（在线书源）右侧显示未读章数，本地导入书才显示百分比；
 * 不再显示十格进度条，因为追更书的总章数一直在涨，百分比没有意义。
 */
class BooksAdapterList(context: Context, private val callBack: CallBack) :
    BaseBooksAdapter<ItemBookshelfListBinding>(context) {

    override fun getViewBinding(parent: ViewGroup): ItemBookshelfListBinding {
        return ItemBookshelfListBinding.inflate(inflater, parent, false)
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemBookshelfListBinding,
        item: Book,
        payloads: MutableList<Any>
    ) = binding.run {
        val bundle = payloads.getOrNull(0) as? Bundle
        if (bundle == null || bundle.containsKey("name")) {
            tvName.text = item.name
        }
        upProgress(binding, item)
    }

    private fun upProgress(binding: ItemBookshelfListBinding, item: Book) {
        // 第二行：当前章节名（追更时章名会变，payloads 会带 "dur" 增量刷新）
        binding.tvRead.text = item.durChapterTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: "第 ${item.durChapterIndex + 1} 章"

        // 右侧：本地书显示百分比；网文看未读章数，不显示百分比
        binding.tvPercent.text = if (item.isLocal) {
            val total = item.totalChapterNum.coerceAtLeast(1)
            val percent = ((item.durChapterIndex + 1) * 100 / total).coerceIn(0, 100)
            "$percent%"
        } else if (callBack.isUpdate(item.bookUrl)) {
            "更新中"
        } else {
            val unread = item.getUnreadChapterNum()
            if (AppConfig.showUnread && unread > 0) {
                "新 ${if (unread > 999) "999+" else unread}"
            } else {
                ""
            }
        }
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemBookshelfListBinding) {
        holder.itemView.apply {
            setOnClickListener {
                getItem(holder.layoutPosition)?.let {
                    callBack.open(it)
                }
            }

            onLongClick {
                getItem(holder.layoutPosition)?.let {
                    callBack.openBookInfo(it)
                }
            }
        }
    }
}
