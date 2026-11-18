package io.legado.app.ui.book.search

import android.content.Context
import android.os.Bundle
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import io.legado.app.R
import io.legado.app.base.adapter.DiffRecyclerAdapter
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.data.entities.SearchBook
import io.legado.app.databinding.ItemSearchBinding
import io.legado.app.utils.gone
import io.legado.app.utils.visible

/**
 * 搜索结果 · 墨水屏版
 * 纯文字两行：书名 + 来源数、作者、最新章节、简介；无封面/徽章/彩色标签/Ripple。
 */
class SearchAdapter(context: Context, val callBack: CallBack) :
    DiffRecyclerAdapter<SearchBook, ItemSearchBinding>(context) {

    override val diffItemCallback: DiffUtil.ItemCallback<SearchBook>
        get() = object : DiffUtil.ItemCallback<SearchBook>() {

            override fun areItemsTheSame(oldItem: SearchBook, newItem: SearchBook): Boolean {
                return oldItem.name == newItem.name && oldItem.author == newItem.author
            }

            override fun areContentsTheSame(oldItem: SearchBook, newItem: SearchBook): Boolean = false

            override fun getChangePayload(oldItem: SearchBook, newItem: SearchBook): Any {
                val payload = Bundle()
                payload.putInt("origins", newItem.origins.size)
                if (oldItem.latestChapterTitle != newItem.latestChapterTitle)
                    payload.putString("last", newItem.latestChapterTitle)
                if (oldItem.intro != newItem.intro)
                    payload.putString("intro", newItem.intro)
                return payload
            }
        }

    override fun getViewBinding(parent: ViewGroup): ItemSearchBinding =
        ItemSearchBinding.inflate(inflater, parent, false)

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemSearchBinding,
        item: SearchBook,
        payloads: MutableList<Any>
    ) {
        val bundle = payloads.getOrNull(0) as? Bundle
        if (bundle == null) bind(binding, item) else bindChange(binding, item, bundle)
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemSearchBinding) {
        binding.root.setOnClickListener {
            getItem(holder.layoutPosition)?.let {
                callBack.showBookInfo(it.name, it.author, it.bookUrl)
            }
        }
    }

    private fun bind(binding: ItemSearchBinding, searchBook: SearchBook) = binding.run {
        tvName.text = searchBook.name
        tvAuthor.text = context.getString(R.string.author_show, searchBook.author)
        tvSourceCount.text = context.getString(R.string.search_source_count, searchBook.origins.size)
        upLasted(this, searchBook.latestChapterTitle)
        tvIntroduce.text = searchBook.trimIntro(context)
    }

    private fun bindChange(binding: ItemSearchBinding, searchBook: SearchBook, bundle: Bundle) =
        binding.run {
            bundle.keySet().forEach {
                when (it) {
                    "origins" -> tvSourceCount.text =
                        context.getString(R.string.search_source_count, searchBook.origins.size)
                    "last" -> upLasted(this, searchBook.latestChapterTitle)
                    "intro" -> tvIntroduce.text = searchBook.trimIntro(context)
                }
            }
        }

    private fun upLasted(binding: ItemSearchBinding, latestChapterTitle: String?) = binding.run {
        if (latestChapterTitle.isNullOrEmpty()) {
            tvLasted.gone()
        } else {
            tvLasted.text = context.getString(R.string.lasted_show, latestChapterTitle)
            tvLasted.visible()
        }
    }

    interface CallBack {
        fun isInBookshelf(name: String, author: String): Boolean
        fun showBookInfo(name: String, author: String, bookUrl: String)
    }
}
