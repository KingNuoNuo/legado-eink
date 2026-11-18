package io.legado.app.ui.main.bookshelf.style2

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.databinding.ItemBookshelfListBinding
import io.legado.app.databinding.ItemBookshelfListGroupBinding
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import splitties.views.onLongClick

/**
 * 分组书架列表 · 墨水屏版
 * 与 style1 共用 item_bookshelf_list.xml：
 * 第一行「书名 + 未读数/百分比」，第二行「当前章节名」。
 * 网文看未读章数，本地导入书才显示百分比。
 */
@Suppress("UNUSED_PARAMETER")
class BooksAdapterList(context: Context, callBack: CallBack) :
    BaseBooksAdapter<RecyclerView.ViewHolder>(context, callBack) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            1 -> GroupViewHolder(
                ItemBookshelfListGroupBinding.inflate(LayoutInflater.from(context), parent, false)
            )
            else -> BookViewHolder(
                ItemBookshelfListBinding.inflate(LayoutInflater.from(context), parent, false)
            )
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        val bundle = payloads.getOrNull(0) as? Bundle
        when {
            bundle == null -> super.onBindViewHolder(holder, position, payloads)
            holder is BookViewHolder -> (callBack.getItem(position) as? Book)?.let {
                holder.onBind(it, bundle)
            }
            holder is GroupViewHolder -> (callBack.getItem(position) as? BookGroup)?.let {
                holder.onBind(it, bundle)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is BookViewHolder -> (callBack.getItem(position) as? Book)?.let {
                holder.onBind(it, position)
            }
            is GroupViewHolder -> (callBack.getItem(position) as? BookGroup)?.let {
                holder.onBind(it, position)
            }
        }
    }

    inner class BookViewHolder(val binding: ItemBookshelfListBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun onBind(item: Book, position: Int) = binding.run {
            tvName.text = item.name
            upProgress(binding, item)
            root.setOnClickListener {
                callBack.onItemClick(position)
            }
            root.onLongClick {
                callBack.onItemLongClick(position)
            }
        }

        fun onBind(item: Book, bundle: Bundle) = binding.run {
            if (bundle.containsKey("name")) {
                tvName.text = item.name
            }
            upProgress(binding, item)
        }

        private fun upProgress(binding: ItemBookshelfListBinding, item: Book) {
            // 第二行：当前章节名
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

    }

    inner class GroupViewHolder(val binding: ItemBookshelfListGroupBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun onBind(item: BookGroup, position: Int) = binding.run {
            tvName.text = item.groupName
            root.setOnClickListener {
                callBack.onItemClick(position)
            }
            root.onLongClick {
                callBack.onItemLongClick(position)
            }
        }

        fun onBind(item: BookGroup, bundle: Bundle) = binding.run {
            tvName.text = item.groupName
        }

    }

}
