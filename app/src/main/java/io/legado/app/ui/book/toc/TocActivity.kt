@file:Suppress("DEPRECATION")

package io.legado.app.ui.book.toc

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.widget.EditText
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentPagerAdapter
import io.legado.app.ui.widget.eink.EinkTabs
import io.legado.app.ui.widget.eink.EinkDMenu
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.data.entities.Book
import io.legado.app.databinding.ActivityChapterListBinding
import io.legado.app.databinding.DialogDownloadChoiceBinding
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isLocalTxt
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.model.CacheBook
import io.legado.app.model.ReadBook
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.book.cache.CacheProgressPanel
import io.legado.app.ui.book.toc.rule.TxtTocRuleDialog
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.utils.*
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 目录
 */
class TocActivity : VMBaseActivity<ActivityChapterListBinding, TocViewModel>(),
    TxtTocRuleDialog.CallBack {

    override val binding by viewBinding(ActivityChapterListBinding::inflate)
    override val viewModel by viewModels<TocViewModel>()

    private lateinit var tabLayout: EinkTabs
    private var menu: Menu? = null
    private var searchView: SearchView? = null
    private val waitDialog by lazy { WaitDialog(this) }
    private val exportDir = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            when (it.requestCode) {
                1 -> viewModel.saveBookmark(uri)
                2 -> viewModel.saveBookmarkMd(uri)
            }
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        tabLayout = binding.titleBar.findViewById(R.id.tab_layout)
        tabLayout.isTabIndicatorFullWidth = false
        tabLayout.setSelectedTabIndicatorColor(accentColor)
        binding.viewPager.adapter = TabFragmentPageAdapter()
        tabLayout.setupWithViewPager(binding.viewPager)
        tabLayout.tabGravity = EinkTabs.GRAVITY_CENTER
        viewModel.bookData.observe(this) {
            menu?.setGroupVisible(R.id.menu_group_text, it.isLocalTxt)
        }
        intent.getStringExtra("bookUrl")?.let {
            viewModel.initBook(it)
        }
        // D 标准：右上角 ⋮ 改自定义弹窗（按当前 tab 动态列项，功能不删减）
        val toolbar = binding.titleBar.toolbar
        val overflow = android.widget.TextView(this).apply {
            text = "⋮"
            textSize = 24f
            gravity = android.view.Gravity.CENTER
            setTextColor(getPrimaryTextColor(ColorUtils.isColorLight(bottomBackground)))
            setBackgroundResource(R.drawable.bg_touch_frame_d)
            layoutParams = androidx.appcompat.widget.Toolbar.LayoutParams(
                44.dpToPx(), 44.dpToPx(), android.view.Gravity.END
            )
        }
        toolbar.addView(overflow)
        overflow.setOnClickListener { showTocDMenu() }
    }

    /** 书签/目录右上角菜单：D 标准弹窗，按 tab 显隐与系统菜单一致。 */
    private fun showTocDMenu() {
        val isBookmarkTab = tabLayout.selectedTabPosition == 1
        val entries = mutableListOf<Pair<Int, Int>>() // (labelRes, itemId)
        if (isBookmarkTab) {
            entries.add(R.string.export to R.id.menu_export_bookmark)
            entries.add(R.string.export_md to R.id.menu_export_md)
        } else {
            if (viewModel.bookData.value?.isLocalTxt == true) {
                entries.add(R.string.txt_toc_rule to R.id.menu_toc_regex)
                entries.add(R.string.split_long_chapter to R.id.menu_split_long_chapter)
            }
            entries.add(R.string.reverse_toc to R.id.menu_reverse_toc)
            entries.add(R.string.use_replace to R.id.menu_use_replace)
            if (viewModel.bookData.value?.isLocal != true) {
                entries.add(R.string.offline_cache to R.id.menu_download)
            }
        }
        entries.add(R.string.log to R.id.menu_log)
        val items = entries.map { (label, id) ->
            EinkDMenu.Item(getString(label)) { handleTocMenu(id, menu?.findItem(id)) }
        }
        EinkDMenu.show(this, getString(if (isBookmarkTab) R.string.bookmark else R.string.chapter_list), items)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            currentFocus?.let {
                if (it is EditText) {
                    it.hideSoftInput()
                }
            }
        }
        return try {
            super.dispatchTouchEvent(ev)
        } catch (e: IllegalArgumentException) {
            e.printStackTrace()
            false
        }
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.book_toc, menu)
        this.menu = menu
        val search = menu.findItem(R.id.menu_search)
        searchView = (search.actionView as SearchView).apply {
            applyTint(primaryTextColor)
            maxWidth = resources.displayMetrics.widthPixels
            onActionViewCollapsed()
            setOnCloseListener {
                tabLayout.visible()
                false
            }
            setOnSearchClickListener { tabLayout.gone() }
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String): Boolean {
                    viewModel.searchKey = query
                    return false
                }

                override fun onQueryTextChange(newText: String): Boolean {
                    viewModel.searchKey = newText
                    if (tabLayout.selectedTabPosition == 1) {
                        viewModel.startBookmarkSearch(newText)
                    } else {
                        viewModel.startChapterListSearch(newText)
                    }
                    return false
                }
            })
            setOnQueryTextFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    searchView?.isIconified = true
                }
            }
        }
        // 溢出项由自定义 D 菜单接管：直接从系统菜单移除，避免残留第二个 ⋮
        listOf(
            R.id.menu_toc_regex, R.id.menu_split_long_chapter,
            R.id.menu_reverse_toc, R.id.menu_use_replace,
            R.id.menu_export_bookmark, R.id.menu_export_md, R.id.menu_log
        ).forEach { menu.removeItem(it) }
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onMenuOpened(featureId: Int, menu: Menu): Boolean {
        if (tabLayout.selectedTabPosition == 1) {
            menu.setGroupVisible(R.id.menu_group_bookmark, true)
            menu.setGroupVisible(R.id.menu_group_toc, false)
            menu.setGroupVisible(R.id.menu_group_text, false)
        } else {
            menu.setGroupVisible(R.id.menu_group_bookmark, false)
            menu.setGroupVisible(R.id.menu_group_toc, true)
            menu.setGroupVisible(R.id.menu_group_text, viewModel.bookData.value?.isLocalTxt == true)
        }
        menu.findItem(R.id.menu_use_replace)?.isChecked =
            AppConfig.tocUiUseReplace
        menu.findItem(R.id.menu_split_long_chapter)?.isChecked =
            viewModel.bookData.value?.getSplitLongChapter() == true
        return super.onMenuOpened(featureId, menu)
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        handleTocMenu(item.itemId, item)
        return super.onCompatOptionsItemSelected(item)
    }

    /** 供 D 菜单与系统菜单共用的功能分发（功能不删减）。 */
    private fun handleTocMenu(itemId: Int, item: MenuItem? = null) {
        when (itemId) {
            R.id.menu_toc_regex -> showDialogFragment(
                TxtTocRuleDialog(viewModel.bookData.value?.tocUrl)
            )

            R.id.menu_split_long_chapter -> {
                viewModel.bookData.value?.let { book ->
                    val checked = book.getSplitLongChapter()
                    book.setSplitLongChapter(!checked)
                    upBookAndToc(book)
                }
            }

            R.id.menu_reverse_toc -> viewModel.reverseToc {
                viewModel.chapterListCallBack?.upChapterList(searchView?.query?.toString())
                setResult(RESULT_OK, Intent().apply {
                    putExtra("index", it.durChapterIndex)
                    putExtra("chapterPos", 0)
                })
            }

            R.id.menu_use_replace -> {
                AppConfig.tocUiUseReplace = !AppConfig.tocUiUseReplace
                viewModel.chapterListCallBack?.clearDisplayTitle()
                viewModel.chapterListCallBack?.upChapterList(searchView?.query?.toString())
            }

            R.id.menu_export_bookmark -> exportDir.launch {
                requestCode = 1
            }

            R.id.menu_export_md -> exportDir.launch {
                requestCode = 2
            }

            R.id.menu_download -> showDownloadDialog()
            R.id.menu_log -> showDialogFragment<AppLogDialog>()
        }
    }

    /**
     * 缓存章节：整本下载/指定区间。
     * 弹窗里自带「开始缓存 / 失败重试 / 清空历史 / 终止下载」四个按钮和后台进度面板，
     * 所以不再给「是/否」——返回键或点弹窗外区域退出。
     */
    @SuppressLint("InflateParams", "SetTextI18n")
    private fun showDownloadDialog() {
        val book = viewModel.bookData.value ?: return
        val alertBinding = DialogDownloadChoiceBinding.inflate(layoutInflater).apply {
            root.setBackgroundColor(root.context.backgroundColor)
            editStart.setText("1")
            editEnd.setText(book.totalChapterNum.toString())
        }
        val dialog = alert(titleResource = R.string.offline_cache) {
            customView { alertBinding.root }
            setCancelable(true)
        }
        val progressPanel = CacheProgressPanel(alertBinding, book)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener { progressPanel.release() }
        progressPanel.start()
    }

    override fun onTocRegexDialogResult(tocRegex: String) {
        viewModel.bookData.value?.let { book ->
            book.tocUrl = tocRegex
            upBookAndToc(book)
        }
    }

    private fun upBookAndToc(book: Book) {
        waitDialog.show()
        viewModel.upBookTocRule(book) {
            waitDialog.dismiss()
            ReadBook.book?.let { readBook ->
                if (readBook == book) {
                    ReadBook.book = book
                    ReadBook.chapterSize = book.totalChapterNum
                    ReadBook.upMsg(null)
                    ReadBook.loadContent(resetPageOffset = true)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private inner class TabFragmentPageAdapter :
        FragmentPagerAdapter(supportFragmentManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {

        override fun getItem(position: Int): Fragment {
            return when (position) {
                1 -> BookmarkFragment()
                else -> ChapterListFragment()
            }
        }

        override fun getCount(): Int {
            return 2
        }

        override fun getPageTitle(position: Int): CharSequence {
            return when (position) {
                1 -> getString(R.string.bookmark)
                else -> getString(R.string.chapter_list)
            }
        }

    }

}