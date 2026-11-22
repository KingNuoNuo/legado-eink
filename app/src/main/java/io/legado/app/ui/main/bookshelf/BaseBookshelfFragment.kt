package io.legado.app.ui.main.bookshelf

import android.annotation.SuppressLint
import android.view.Menu
import android.view.MenuItem
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.LiveData
import io.legado.app.R
import io.legado.app.base.VMBaseFragment
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.databinding.DialogBookshelfConfigBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.book.cache.CacheActivity
import io.legado.app.ui.book.group.GroupManageDialog
import io.legado.app.ui.book.import.local.ImportBookActivity
import io.legado.app.ui.book.import.remote.RemoteBookActivity
import io.legado.app.ui.book.manage.BookshelfManageActivity
import io.legado.app.ui.book.search.SearchActivity
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.main.MainFragmentInterface
import io.legado.app.ui.main.MainViewModel
import io.legado.app.utils.*

abstract class BaseBookshelfFragment(layoutId: Int) : VMBaseFragment<BookshelfViewModel>(layoutId),
    MainFragmentInterface {

    override val position: Int? get() = arguments?.getInt("position")

    val activityViewModel by activityViewModels<MainViewModel>()
    override val viewModel by viewModels<BookshelfViewModel>()

    private val importBookshelf = registerForActivityResult(HandleFileContract()) {
        kotlin.runCatching {
            it.uri?.readText(requireContext())?.let { text ->
                viewModel.importBookshelf(text, groupId)
            }
        }.onFailure {
            toastOnUi(it.localizedMessage ?: "ERROR")
        }
    }
    private val exportResult = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            alert(R.string.export_success) {
                if (uri.toString().isAbsUrl()) {
                    setMessage(DirectLinkUpload.getSummary())
                }
                val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                    editView.hint = getString(R.string.path)
                    editView.setText(uri.toString())
                }
                customView { alertBinding.root }
                okButton {
                    requireContext().sendToClip(uri.toString())
                }
            }
        }
    }
    abstract val groupId: Long
    abstract val books: List<Book>
    private var groupsLiveData: LiveData<List<BookGroup>>? = null

    abstract fun gotoTop()

    /** D 标准：不再使用系统 options menu 溢出，改在 toolbar 挂自定义 ⋮ 弹窗。 */
    override fun onCompatCreateOptionsMenu(menu: Menu) {
        menu.clear()
    }

    /** 供 D 菜单复用的功能分发（与原来 onCompatOptionsItemSelected 完全一致）。 */
    private fun handleBookshelfMenu(itemId: Int) {
        when (itemId) {
            R.id.menu_remote -> startActivity<RemoteBookActivity>()
            R.id.menu_search -> startActivity<SearchActivity>()
            R.id.menu_update_toc -> activityViewModel.upToc(books)
            R.id.menu_bookshelf_layout -> configBookshelf()
            R.id.menu_group_manage -> showDialogFragment<GroupManageDialog>()
            R.id.menu_add_local -> startActivity<ImportBookActivity>()
            R.id.menu_add_url -> addBookByUrl()
            R.id.menu_bookshelf_manage -> startActivity<BookshelfManageActivity> {
                putExtra("groupId", groupId)
            }

            R.id.menu_download -> startActivity<CacheActivity> {
                putExtra("groupId", groupId)
            }

            R.id.menu_export_bookshelf -> viewModel.exportBookshelf(books) { file ->
                exportResult.launch {
                    mode = HandleFileContract.EXPORT
                    fileData =
                        HandleFileContract.FileData("bookshelf.json", file, "application/json")
                }
            }

            R.id.menu_import_bookshelf -> importBookshelfAlert(groupId)
            R.id.menu_log -> showDialogFragment<AppLogDialog>()
        }
    }

    override fun onCompatOptionsItemSelected(item: MenuItem) {
        super.onCompatOptionsItemSelected(item)
        handleBookshelfMenu(item.itemId)
    }

    /** 在 toolbar 上挂 D 标准右上角菜单（13 项全保留，功能不删减）。 */
    protected fun attachBookshelfDMenu(toolbar: androidx.appcompat.widget.Toolbar) {
        val ctx = toolbar.context
        val overflow = android.widget.TextView(ctx).apply {
            text = "⋮"
            textSize = 24f
            gravity = android.view.Gravity.CENTER
            setTextColor(ctx.getPrimaryTextColor(ColorUtils.isColorLight(ctx.bottomBackground)))
            setBackgroundResource(R.drawable.bg_touch_frame_d)
            layoutParams = androidx.appcompat.widget.Toolbar.LayoutParams(
                44.dpToPx(), 44.dpToPx(), android.view.Gravity.END
            )
        }
        toolbar.addView(overflow)
        val labelToId = listOf(
            R.string.search to R.id.menu_search,
            R.string.update_toc to R.id.menu_update_toc,
            R.string.book_local to R.id.menu_add_local,
            R.string.add_remote_book to R.id.menu_remote,
            R.string.add_url to R.id.menu_add_url,
            R.string.bookshelf_management to R.id.menu_bookshelf_manage,
            R.string.cache_export to R.id.menu_download,
            R.string.group_manage to R.id.menu_group_manage,
            R.string.bookshelf_layout to R.id.menu_bookshelf_layout,
            R.string.export_bookshelf to R.id.menu_export_bookshelf,
            R.string.import_bookshelf to R.id.menu_import_bookshelf,
            R.string.log to R.id.menu_log
        )
        overflow.setOnClickListener {
            val items = labelToId.map { (label, id) ->
                io.legado.app.ui.widget.eink.EinkDMenu.Item(getString(label)) {
                    handleBookshelfMenu(id)
                }
            }
            io.legado.app.ui.widget.eink.EinkDMenu.show(ctx, getString(R.string.bookshelf), items)
        }
    }

    protected fun initBookGroupData() {
        groupsLiveData?.removeObservers(viewLifecycleOwner)
        groupsLiveData = appDb.bookGroupDao.show.apply {
            observe(viewLifecycleOwner) {
                upGroup(it)
            }
        }
    }

    abstract fun upGroup(data: List<BookGroup>)

    abstract fun upSort()

    @SuppressLint("InflateParams")
    fun addBookByUrl() {
        alert(titleResource = R.string.add_book_url) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "url"
            }
            customView { alertBinding.root }
            okButton {
                alertBinding.editView.text?.toString()?.let {
                    viewModel.addBookByUrl(it)
                }
            }
            noButton()
        }
    }

    @SuppressLint("InflateParams")
    fun configBookshelf() {
        // 书架固定为列表：清除历史网格值，弹窗不再提供视图切换
        if (AppConfig.bookshelfLayout != 0) {
            AppConfig.bookshelfLayout = 0
            postEvent(EventBus.RECREATE, "")
        }
        val bookshelfSort = AppConfig.bookshelfSort
        val alertBinding = DialogBookshelfConfigBinding.inflate(layoutInflater).apply {
            spGroupStyle.setSelection(AppConfig.bookGroupStyle)
            swShowUnread.isChecked = AppConfig.showUnread
            swShowLastUpdateTime.isChecked = AppConfig.showLastUpdateTime
            swShowWaitUpBooks.isChecked = AppConfig.showWaitUpCount
            swShowBookshelfFastScroller.isChecked = AppConfig.showBookshelfFastScroller
            spSort.setSelection(bookshelfSort)
        }
        // D 风格面板：内容根自带标题栏与下划线，窗口只提供一层外框；贴顶靠右、收窄、无遮罩。
        val builder = io.legado.app.lib.dialogs.AndroidAlertBuilder(requireContext())
        builder.apply {
            setCustomView(alertBinding.root)
            positiveButton(android.R.string.ok) { _ ->
                applyBookshelfConfig(alertBinding, bookshelfSort)
            }
            negativeButton(android.R.string.cancel) { _ -> }
        }
        val dialog = builder.show()
        dialog.window?.run {
            // 从右上角溢出菜单打开，贴顶靠右；下移状态栏 + 工具栏高度，避免压住顶部标签栏
            setGravity(android.view.Gravity.TOP or android.view.Gravity.END)
            val attr = attributes
            attr.y = requireContext().statusBarHeight + 52.dpToPx()
            attributes = attr
            val screenWidth = requireContext().resources.displayMetrics.widthPixels
            setLayout(
                (screenWidth * 0.72f).toInt(),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun applyBookshelfConfig(binding: DialogBookshelfConfigBinding, bookshelfSort: Int) {
        binding.apply {
            if (AppConfig.bookGroupStyle != spGroupStyle.selectedItemPosition) {
                AppConfig.bookGroupStyle = spGroupStyle.selectedItemPosition
                postEvent(EventBus.NOTIFY_MAIN, false)
            }
            if (AppConfig.showUnread != swShowUnread.isChecked) {
                AppConfig.showUnread = swShowUnread.isChecked
                postEvent(EventBus.BOOKSHELF_REFRESH, "")
            }
            if (AppConfig.showLastUpdateTime != swShowLastUpdateTime.isChecked) {
                AppConfig.showLastUpdateTime = swShowLastUpdateTime.isChecked
                postEvent(EventBus.BOOKSHELF_REFRESH, "")
            }
            if (AppConfig.showWaitUpCount != swShowWaitUpBooks.isChecked) {
                AppConfig.showWaitUpCount = swShowWaitUpBooks.isChecked
                activityViewModel.postUpBooksLiveData(true)
            }
            if (AppConfig.showBookshelfFastScroller != swShowBookshelfFastScroller.isChecked) {
                AppConfig.showBookshelfFastScroller = swShowBookshelfFastScroller.isChecked
                postEvent(EventBus.BOOKSHELF_REFRESH, "")
            }
            if (bookshelfSort != spSort.selectedItemPosition) {
                AppConfig.bookshelfSort = spSort.selectedItemPosition
                upSort()
            }
        }
    }


    private fun importBookshelfAlert(groupId: Long) {
        alert(titleResource = R.string.import_bookshelf) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "url/json"
            }
            customView { alertBinding.root }
            okButton {
                alertBinding.editView.text?.toString()?.let {
                    viewModel.importBookshelf(it, groupId)
                }
            }
            noButton()
            neutralButton(R.string.select_file) {
                importBookshelf.launch {
                    mode = HandleFileContract.FILE
                    allowExtensions = arrayOf("txt", "json")
                }
            }
        }
    }

}