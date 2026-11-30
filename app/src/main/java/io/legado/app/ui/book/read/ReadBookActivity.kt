package io.legado.app.ui.book.read

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.get
import androidx.core.view.isVisible
import androidx.core.view.size
import androidx.lifecycle.lifecycleScope
import io.legado.app.BuildConfig
import io.legado.app.R
import io.legado.app.constant.*
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookProgress
import io.legado.app.data.entities.BookSource
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.AppWebDav
import io.legado.app.help.IntentData
import io.legado.app.help.TTS
import io.legado.app.help.book.*
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ReadTipConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.storage.Backup
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.theme.accentColor
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.model.analyzeRule.AnalyzeRule
import io.legado.app.receiver.TimeBatteryReceiver
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.book.bookmark.BookmarkDialog
import io.legado.app.ui.book.changesource.ChangeBookSourceDialog
import io.legado.app.ui.book.changesource.ChangeChapterSourceDialog
import io.legado.app.ui.book.read.config.*
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.ReadView
import io.legado.app.ui.book.read.page.entities.PageDirection
import io.legado.app.ui.book.read.page.provider.TextPageFactory
import io.legado.app.ui.book.searchContent.SearchContentActivity
import io.legado.app.ui.book.searchContent.SearchResult
import io.legado.app.ui.book.source.edit.BookSourceEditActivity
import io.legado.app.ui.book.toc.TocActivityResult
import io.legado.app.ui.book.toc.rule.TxtTocRuleDialog
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.ui.dict.DictDialog
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.replace.ReplaceRuleActivity
import io.legado.app.ui.replace.edit.ReplaceEditActivity
import io.legado.app.ui.widget.PopupAction
import io.legado.app.ui.widget.dialog.PhotoDialog
import io.legado.app.ui.widget.dialog.TextDialog
import io.legado.app.utils.*
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers.IO

/**
 * 阅读界面
 */
class ReadBookActivity : BaseReadBookActivity(),
    View.OnTouchListener,
    ReadView.CallBack,
    TextActionMenu.CallBack,
    ContentTextView.CallBack,
    PopupMenu.OnMenuItemClickListener,
    ReadMenu.CallBack,
    SearchMenu.CallBack,
    ReadAloudDialog.CallBack,
    ChangeBookSourceDialog.CallBack,
    ChangeChapterSourceDialog.CallBack,
    ReadBook.CallBack,
    AutoReadDialog.CallBack,
    TxtTocRuleDialog.CallBack {

    private val tocActivity =
        registerForActivityResult(TocActivityResult()) {
            it?.let {
                viewModel.openChapter(it.first, it.second)
            }
        }
    private val sourceEditActivity =
        registerForActivityResult(StartActivityContract(BookSourceEditActivity::class.java)) {
            if (it.resultCode == RESULT_OK) {
                viewModel.upBookSource {
                    upMenuView()
                }
            }
        }
    private val replaceActivity =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            it ?: return@registerForActivityResult
            if (it.resultCode == RESULT_OK) {
                viewModel.replaceRuleChanged()
            }
        }
    private val searchContentActivity =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            it ?: return@registerForActivityResult
            it.data?.let { data ->
                val key = data.getLongExtra("key", System.currentTimeMillis())
                val index = data.getIntExtra("index", 0)
                val searchResult = IntentData.get<SearchResult>("searchResult$key")
                val searchResultList = IntentData.get<List<SearchResult>>("searchResultList$key")
                if (searchResult != null && searchResultList != null) {
                    viewModel.searchContentQuery = searchResult.query
                    binding.searchMenu.upSearchResultList(searchResultList)
                    isShowingSearchResult = true
                    viewModel.searchResultIndex = index
                    binding.searchMenu.updateSearchResultIndex(index)
                    binding.searchMenu.selectedSearchResult?.let { currentResult ->
                        ReadBook.saveCurrentBookProcess() //退出全文搜索恢复此时进度
                        skipToSearch(currentResult)
                        showActionMenu()
                    }
                }
            }
        }
    private val selectImageDir = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            ACache.get().put(AppConst.imagePathKey, uri.toString())
            viewModel.saveImage(it.value, uri)
        }
    }
    private var menu: Menu? = null
    private var backupJob: Job? = null
    private var keepScreenJon: Job? = null
    private var tts: TTS? = null
    val textActionMenu: TextActionMenu by lazy {
        TextActionMenu(this, this)
    }
    private val popupAction: PopupAction by lazy {
        PopupAction(this)
    }
    override val isInitFinish: Boolean get() = viewModel.isInitFinish
    override val isScroll: Boolean get() = binding.readView.isScroll
    override var autoPageProgress = 0
    override var isAutoPage = false
    override var isShowingSearchResult = false
    override var isSelectingSearchResult = false
        set(value) {
            field = value && isShowingSearchResult
        }
    private val timeBatteryReceiver = TimeBatteryReceiver()
    private var screenTimeOut: Long = 0
    private var loadStates: Boolean = false
    override val pageFactory: TextPageFactory get() = binding.readView.pageFactory
    override val headerHeight: Int get() = binding.readView.curPage.headerHeight
    private val menuLayoutIsVisible get() = bottomDialog > 0 || binding.readMenu.isVisible
    private val nextPageRunnable by lazy { Runnable { mouseWheelPage(PageDirection.NEXT) } }
    private val prevPageRunnable by lazy { Runnable { mouseWheelPage(PageDirection.PREV) } }
    private var bookChanged = false
    private var pageChanged = false
    private var reloadContent = false
    /** 从首页「听书」进入：正文加载完成后自动开播 */
    private var pendingReadAloud = false
    // 定时整页翻：墨水屏不用逐帧滚动，改为每 N 秒整屏跳一页 + 每秒倒计时
    /** 右边缘左滑返回书架（与主页五个功能页的右滑返回桌面一致） */
    private val swipeBack by lazy {
        io.legado.app.ui.today.SwipeBackToHome(this) {
            if (isAutoPage) autoPageStop()
            startActivity(Intent(this, io.legado.app.ui.main.MainActivity::class.java)
                .putExtra(io.legado.app.ui.main.MainActivity.EXTRA_START_TAB,
                    io.legado.app.ui.main.MainActivity.TAB_SHELF))
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            finish()
        }
    }

    private val autoPageHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var autoPageRemainSec = 0
    private val autoPageTick = object : Runnable {
        override fun run() {
            if (!isAutoPage) return
            if (menuLayoutIsVisible) {
                //菜单显示时暂停倒计时，菜单关闭后由外部恢复
                autoPageHandler.postDelayed(this, 1000L)
                return
            }
            autoPageRemainSec--
            if (autoPageRemainSec <= 0) {
                //整页跳一次，只刷新一次屏幕
                if (!binding.readView.fillPage(PageDirection.NEXT)) {
                    autoPageStop()
                    return
                }
                autoPageRemainSec = effectiveAutoPageSec()
            }
            updateAutoPageCountdown()
            autoPageHandler.postDelayed(this, 1000L)
        }
    }
    private val autoPageCountdown by lazy {
        TextView(this).apply {
            textSize = 13f
            setTextColor(getCompatColor(R.color.secondaryText))
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
    }

    /** 自动翻页间隔（秒），下限 2 秒 */
    private fun effectiveAutoPageSec(): Int = if (ReadBookConfig.autoReadSpeed < 2) 2 else ReadBookConfig.autoReadSpeed

    private fun updateAutoPageCountdown() {
        autoPageCountdown.text = "${autoPageRemainSec}秒"
    }

    //恢复跳转前进度对话框的交互结果
    private var confirmRestoreProcess: Boolean? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)
        binding.cursorLeft.setColorFilter(accentColor)
        binding.cursorRight.setColorFilter(accentColor)
        binding.cursorLeft.setOnTouchListener(this)
        binding.cursorRight.setOnTouchListener(this)
        window.setBackgroundDrawable(null)
        //自动翻页倒计时：右下角轻量文字，仅自动翻页时显示
        binding.root.addView(autoPageCountdown, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            bottomMargin = 48
            marginEnd = 24
        })
        upScreenTimeOut()
        ReadBook.callBack?.notifyBookChanged()
        ReadBook.callBack = this
        onBackPressedDispatcher.addCallback(this) {
            if (isShowingSearchResult) {
                exitSearchMenu()
                restoreLastBookProcess()
                return@addCallback
            }
            //拦截返回供恢复阅读进度
            if (ReadBook.lastBookPress != null && confirmRestoreProcess != false) {
                restoreLastBookProcess()
                return@addCallback
            }
            // 朗读中返回不再暂停：听书是后台行为，返回只退出页面。
            // 需要停下请用桌面「听书」长按，或朗读面板里的停止。
            if (isAutoPage) {
                autoPageStop()
                return@addCallback
            }
            if (getPrefBoolean("disableReturnKey") && !menuLayoutIsVisible) {
                return@addCallback
            }
            finish()
        }
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        viewModel.initData(intent) {
            upMenu()
            if (reloadContent) {
                reloadContent = false
                ReadBook.loadContent(resetPageOffset = false)
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        viewModel.initData(intent ?: return) {
            upMenu()
            if (reloadContent) {
                reloadContent = false
                ReadBook.loadContent(resetPageOffset = false)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        upSystemUiVisibility()
        if (hasFocus) {
            binding.readMenu.upBrightnessState()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        upSystemUiVisibility()
        binding.readView.upStatusBar()
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onResume() {
        super.onResume()
        ReadBook.readStartTime = System.currentTimeMillis()
        if (bookChanged) {
            bookChanged = false
            ReadBook.callBack = this
            viewModel.initData(intent) {
                upMenu()
            }
        } else {
            //web端阅读时，app处于阅读界面，本地记录会覆盖web保存的进度，在此处恢复
            ReadBook.webBookProgress?.let {
                ReadBook.setProgress(it)
                ReadBook.webBookProgress = null
            }
        }
        upSystemUiVisibility()
        registerReceiver(timeBatteryReceiver, timeBatteryReceiver.filter)
        binding.readView.upTime()
        // 首页「听书」入口：正文已在内存时 onResume 就能开播；否则等 contentLoadFinish
        if (intent.getBooleanExtra("readAloud", false)) {
            intent.removeExtra("readAloud")
            if (ReadBook.curTextChapter != null) {
                ReadBook.readAloud()
            } else {
                pendingReadAloud = true
            }
        }
    }

    override fun onPause() {
        super.onPause()
        autoPageStop()
        backupJob?.cancel()
        // 节流的进度写在这里强制落库，保证切后台/退出后进度不丢
        ReadBook.forceSaveRead()
        unregisterReceiver(timeBatteryReceiver)
        upSystemUiVisibility()
        if (!BuildConfig.DEBUG) {
            ReadBook.uploadProgress()
            Backup.autoBack(this)
        }
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.book_read, menu)
        menu.iconItemOnLongClick(R.id.menu_change_source) {
            PopupMenu(this, it).apply {
                inflate(R.menu.book_read_change_source)
                this.menu.applyOpenTint(this@ReadBookActivity)
                setOnMenuItemClickListener(this@ReadBookActivity)
            }.show()
        }
        menu.iconItemOnLongClick(R.id.menu_refresh) {
            PopupMenu(this, it).apply {
                inflate(R.menu.book_read_refresh)
                this.menu.applyOpenTint(this@ReadBookActivity)
                setOnMenuItemClickListener(this@ReadBookActivity)
            }.show()
        }
        binding.readMenu.refreshMenuColorFilter()
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        this.menu = menu
        upMenu()
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onMenuOpened(featureId: Int, menu: Menu): Boolean {
        menu.findItem(R.id.menu_same_title_removed)?.isChecked =
            ReadBook.curTextChapter?.sameTitleRemoved == true
        return super.onMenuOpened(featureId, menu)
    }

    /**
     * 更新菜单
     */
    private fun upMenu() {
        val menu = menu ?: return
        val book = ReadBook.book ?: return
        val onLine = !book.isLocal
        for (i in 0 until menu.size) {
            val item = menu[i]
            when (item.groupId) {
                R.id.menu_group_on_line -> item.isVisible = onLine
                R.id.menu_group_local -> item.isVisible = !onLine
                R.id.menu_group_text -> item.isVisible = book.isLocalTxt
                else -> when (item.itemId) {
                    R.id.menu_enable_replace -> item.isChecked = book.getUseReplaceRule()
                    R.id.menu_re_segment -> item.isChecked = book.getReSegment()
                    R.id.menu_enable_review -> {
                        item.isVisible = BuildConfig.DEBUG
                        item.isChecked = AppConfig.enableReview
                    }

                    R.id.menu_reverse_content -> item.isVisible = onLine
                }
            }
        }
        lifecycleScope.launch {
            menu.findItem(R.id.menu_get_progress)?.isVisible = withContext(IO) {
                AppWebDav.isOk
            }
        }
    }

    /**
     * 菜单
     */
    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_change_source,
            R.id.menu_book_change_source -> {
                binding.readMenu.runMenuOut()
                ReadBook.book?.let {
                    showDialogFragment(ChangeBookSourceDialog(it.name, it.author))
                }
            }

            R.id.menu_chapter_change_source -> lifecycleScope.launch {
                val book = ReadBook.book ?: return@launch
                val chapter =
                    appDb.bookChapterDao.getChapter(book.bookUrl, ReadBook.durChapterIndex)
                        ?: return@launch
                binding.readMenu.runMenuOut()
                showDialogFragment(
                    ChangeChapterSourceDialog(book.name, book.author, chapter.index, chapter.title)
                )
            }

            R.id.menu_refresh,
            R.id.menu_refresh_dur -> {
                if (ReadBook.bookSource == null) {
                    upContent()
                } else {
                    ReadBook.book?.let {
                        ReadBook.curTextChapter = null
                        binding.readView.upContent()
                        viewModel.refreshContentDur(it)
                    }
                }
            }

            R.id.menu_refresh_after -> {
                if (ReadBook.bookSource == null) {
                    upContent()
                } else {
                    ReadBook.book?.let {
                        ReadBook.clearTextChapter()
                        binding.readView.upContent()
                        viewModel.refreshContentAfter(it)
                    }
                }
            }

            R.id.menu_refresh_all -> {
                if (ReadBook.bookSource == null) {
                    upContent()
                } else {
                    ReadBook.book?.let {
                        ReadBook.clearTextChapter()
                        binding.readView.upContent()
                        viewModel.refreshContentAll(it)
                    }
                }
            }

            R.id.menu_download -> showDownloadDialog()
            R.id.menu_add_bookmark -> addBookmark()
            R.id.menu_edit_content -> showDialogFragment(ContentEditDialog())
            R.id.menu_update_toc -> ReadBook.book?.let {
                if (it.isEpub) {
                    BookHelp.clearCache(it)
                }
                loadChapterList(it)
            }

            R.id.menu_enable_replace -> changeReplaceRuleState()
            R.id.menu_re_segment -> toggleReSegment()


            R.id.menu_enable_review -> {
                AppConfig.enableReview = !AppConfig.enableReview
                menu?.findItem(R.id.menu_enable_review)?.isChecked = AppConfig.enableReview
                ReadBook.loadContent(false)
            }

            R.id.menu_toc_regex -> showDialogFragment(
                TxtTocRuleDialog(ReadBook.book?.tocUrl)
            )

            R.id.menu_reverse_content -> ReadBook.book?.let {
                viewModel.reverseContent(it)
            }

            R.id.menu_set_charset -> showCharsetConfig()

            R.id.menu_get_progress -> ReadBook.book?.let {
                viewModel.syncBookProgress(it) { progress ->
                    sureSyncProgress(progress)
                }
            }

            R.id.menu_same_title_removed -> {
                ReadBook.book?.let {
                    val contentProcessor = ContentProcessor.get(it)
                    val textChapter = ReadBook.curTextChapter
                    if (textChapter != null
                        && !textChapter.sameTitleRemoved
                        && !contentProcessor.removeSameTitleCache.contains(
                            textChapter.chapter.getFileName("nr")
                        )
                    ) {
                        toastOnUi("未找到可移除的重复标题")
                    }
                }
                viewModel.reverseRemoveSameTitle()
            }

            R.id.menu_effective_replaces -> showDialogFragment<EffectiveReplacesDialog>()

            R.id.menu_help -> showReadMenuHelp()
        }
        return super.onCompatOptionsItemSelected(item)
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        return onCompatOptionsItemSelected(item)
    }

    /**
     * 按键拦截,显示菜单
     */
    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        val keyCode = event?.keyCode
        val action = event?.action
        val isDown = action == 0

        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (isDown && !binding.readMenu.cnaShowMenu) {
                binding.readMenu.runMenuIn()
                return true
            }
            if (!isDown && !binding.readMenu.cnaShowMenu) {
                binding.readMenu.cnaShowMenu = true
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * 鼠标滚轮事件
     */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (0 != (event.source and InputDevice.SOURCE_CLASS_POINTER)) {
            if (event.action == MotionEvent.ACTION_SCROLL) {
                val axisValue = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                LogUtils.d("onGenericMotionEvent", "axisValue = $axisValue")
                binding.root.removeCallbacks(nextPageRunnable)
                binding.root.removeCallbacks(prevPageRunnable)
                // 获得垂直坐标上的滚动方向
                if (axisValue < 0.0f) { // 滚轮向下滚
                    binding.root.postDelayed(nextPageRunnable, 200)
                } else { // 滚轮向上滚
                    binding.root.postDelayed(prevPageRunnable, 200)
                }
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    /**
     * 按键事件
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (menuLayoutIsVisible) {
            return super.onKeyDown(keyCode, event)
        }
        when {
            isPrevKey(keyCode) -> {
                if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                    binding.readView.cancelSelect()
                    binding.readView.pageDelegate?.keyTurnPage(PageDirection.PREV)
                    return true
                }
            }

            isNextKey(keyCode) -> {
                if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                    binding.readView.cancelSelect()
                    binding.readView.pageDelegate?.keyTurnPage(PageDirection.NEXT)
                    return true
                }
            }

            keyCode == KeyEvent.KEYCODE_VOLUME_UP -> {
                if (volumeKeyPage(PageDirection.PREV)) {
                    return true
                }
            }

            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (volumeKeyPage(PageDirection.NEXT)) {
                    return true
                }
            }

            keyCode == KeyEvent.KEYCODE_PAGE_UP -> {
                binding.readView.cancelSelect()
                binding.readView.pageDelegate?.keyTurnPage(PageDirection.PREV)
                return true
            }

            keyCode == KeyEvent.KEYCODE_PAGE_DOWN -> {
                binding.readView.cancelSelect()
                binding.readView.pageDelegate?.keyTurnPage(PageDirection.NEXT)
                return true
            }

            keyCode == KeyEvent.KEYCODE_SPACE -> {
                binding.readView.cancelSelect()
                binding.readView.pageDelegate?.keyTurnPage(PageDirection.NEXT)
                return true
            }

        }
        return super.onKeyDown(keyCode, event)
    }

    /**
     * 松开按键事件
     */
    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (volumeKeyPage(PageDirection.NONE)) {
                    return true
                }
            }

        }
        return super.onKeyUp(keyCode, event)
    }

    /** 右边缘左滑返回书架；菜单显示或文字选择时不拦截 */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!menuLayoutIsVisible && !binding.readView.isTextSelected && swipeBack.onTouchEvent(ev)) {
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    /**
     * view触摸,文字选择
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean = binding.run {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> textActionMenu.dismiss()
            MotionEvent.ACTION_MOVE -> {
                when (v.id) {
                    R.id.cursor_left -> if (!readView.curPage.getReverseStartCursor()) {
                        readView.curPage.selectStartMove(
                            event.rawX + cursorLeft.width,
                            event.rawY - cursorLeft.height
                        )
                    } else {
                        readView.curPage.selectEndMove(
                            event.rawX - cursorRight.width,
                            event.rawY - cursorRight.height
                        )
                    }

                    R.id.cursor_right -> if (readView.curPage.getReverseEndCursor()) {
                        readView.curPage.selectStartMove(
                            event.rawX + cursorLeft.width,
                            event.rawY - cursorLeft.height
                        )
                    } else {
                        readView.curPage.selectEndMove(
                            event.rawX - cursorRight.width,
                            event.rawY - cursorRight.height
                        )
                    }
                }
            }

            MotionEvent.ACTION_UP -> {
                readView.curPage.resetReverseCursor()
                showTextActionMenu()
            }
        }
        return true
    }

    /**
     * 更新文字选择开始位置
     */
    override fun upSelectedStart(x: Float, y: Float, top: Float) = binding.run {
        cursorLeft.x = x - cursorLeft.width
        cursorLeft.y = y
        cursorLeft.visible(true)
        textMenuPosition.x = x
        textMenuPosition.y = top
        // 选择开始即弹出原版操作条（新内核不再回调 showTextActionMenu）
        if (!isFinishing && !isDestroyed) {
            binding.root.post { showTextActionMenu() }
        }
    }

    /**
     * 更新文字选择结束位置
     */
    override fun upSelectedEnd(x: Float, y: Float) = binding.run {
        cursorRight.x = x
        cursorRight.y = y
        cursorRight.visible(true)

    }

    /**
     * 取消文字选择
     */
    override fun onCancelSelect() = binding.run {
        cursorLeft.invisible()
        cursorRight.invisible()
        textActionMenu.dismiss()
    }

    override fun onLongScreenshotTouchEvent(event: MotionEvent): Boolean {
        return binding.readView.onTouchEvent(event)
    }

    /**
     * 显示文本操作菜单
     */
    override fun showTextActionMenu() {
        val navigationBarHeight =
            if (!ReadBookConfig.hideNavigationBar && navigationBarGravity == Gravity.BOTTOM)
                navigationBarHeight else 0
        textActionMenu.show(
            binding.textMenuPosition,
            binding.root.height + navigationBarHeight,
            binding.textMenuPosition.x.toInt(),
            binding.textMenuPosition.y.toInt(),
            binding.cursorLeft.y.toInt() + binding.cursorLeft.height,
            binding.cursorRight.x.toInt(),
            binding.cursorRight.y.toInt() + binding.cursorRight.height
        )
    }

    /**
     * 当前选择的文本
     */
    override val selectedText: String get() = binding.readView.getSelectText()

    /**
     * 文本选择菜单操作
     */
    override fun onMenuItemSelected(itemId: Int): Boolean {
        when (itemId) {
            R.id.menu_highlight -> {
                showHighlightStyleSelector()
                true
            }
            R.id.menu_aloud -> when (AppConfig.contentSelectSpeakMod) {
                1 -> binding.readView.aloudStartSelect()
                else -> speak(binding.readView.getSelectText())
            }

            R.id.menu_bookmark -> binding.readView.curPage.let {
                val bookmark = it.createBookmark()
                if (bookmark == null) {
                    toastOnUi(R.string.create_bookmark_error)
                } else {
                    showDialogFragment(BookmarkDialog(bookmark))
                }
                return true
            }

            R.id.menu_replace -> {
                val scopes = arrayListOf<String>()
                ReadBook.book?.name?.let {
                    scopes.add(it)
                }
                ReadBook.bookSource?.bookSourceUrl?.let {
                    scopes.add(it)
                }
                replaceActivity.launch(
                    ReplaceEditActivity.startIntent(
                        this,
                        pattern = selectedText,
                        scope = scopes.joinToString(";")
                    )
                )
                return true
            }

            R.id.menu_search_content -> {
                viewModel.searchContentQuery = selectedText
                openSearchActivity(selectedText)
                return true
            }

            R.id.menu_dict -> {
                showDialogFragment(DictDialog(selectedText))
                return true
            }
        }
        return false
    }

    /**
     * 文本选择菜单操作完成
     */
    override fun onMenuActionFinally() = binding.run {
        textActionMenu.dismiss()
        readView.curPage.cancelSelect()
        readView.isTextSelected = false
    }

    private fun speak(text: String) {
        if (tts == null) {
            tts = TTS()
        }
        tts?.speak(text)
    }

    /**
     * 鼠标滚轮翻页
     */
    private fun mouseWheelPage(direction: PageDirection): Boolean {
        if (!binding.readMenu.isVisible) {
            if (getPrefBoolean("mouseWheelPage", true)) {
                binding.readView.pageDelegate?.isCancel = false
                binding.readView.pageDelegate?.keyTurnPage(direction)
                return true
            }
        }
        return false
    }

    /**
     * 音量键翻页
     */
    private fun volumeKeyPage(direction: PageDirection): Boolean {
        if (!binding.readMenu.isVisible) {
            if (getPrefBoolean("volumeKeyPage", true)) {
                if (getPrefBoolean("volumeKeyPageOnPlay")
                    || !BaseReadAloudService.isPlay()
                ) {
                    binding.readView.cancelSelect()
                    binding.readView.pageDelegate?.isCancel = false
                    binding.readView.pageDelegate?.keyTurnPage(direction)
                    return true
                }
            }
        }
        return false
    }

    override fun upMenuView() {
        lifecycleScope.launch {
            binding.readMenu.upBookView()
        }
    }

    override fun loadChapterList(book: Book) {
        ReadBook.upMsg(getString(R.string.toc_updateing))
        viewModel.loadChapterList(book)
    }

    /**
     * 内容加载完成
     */
    override fun contentLoadFinish() {
        if (pendingReadAloud) {
            pendingReadAloud = false
            ReadBook.readAloud()
        }
        if (BaseReadAloudService.isRun) {
            ReadAloud.upTtsProgress(this)
        }
        loadStates = true
        upParagraphMode()
    }

    /**
     * 更新内容
     */
    override fun upContent(
        relativePosition: Int,
        resetPageOffset: Boolean,
        success: (() -> Unit)?
    ) {
        lifecycleScope.launch {
            autoPageProgress = 0
            binding.readView.upContent(relativePosition, resetPageOffset)
            upParagraphMode()
            upSeekBarProgress()
            loadStates = false
            success?.invoke()
        }
    }

    override fun upPageAnim() {
        lifecycleScope.launch {
            binding.readView.upPageAnim()
        }
    }

    override fun notifyBookChanged() {
        bookChanged = true
    }

    /**
     * 页面改变
     */
    override fun pageChanged() {
        pageChanged = true
        lifecycleScope.launch {
            autoPageProgress = 0
            upSeekBarProgress()
            startBackupJob()
        }
    }

    /**
     * 更新进度条位置
     */
    private fun upSeekBarProgress() {
        val progress = when (AppConfig.progressBarBehavior) {
            "page" -> ReadBook.durPageIndex
            else /* chapter */ -> ReadBook.durChapterIndex
        }
        binding.readMenu.setSeekPage(progress)
    }

    /**
     * 显示菜单
     */
    override fun showMenuBar() {
        binding.readMenu.runMenuIn()
    }

    override val oldBook: Book?
        get() = ReadBook.book

    override fun changeTo(source: BookSource, book: Book, toc: List<BookChapter>) {
        viewModel.changeTo(book, toc)
    }

    override fun replaceContent(content: String) {
        ReadBook.book?.let {
            viewModel.saveContent(it, content)
        }
    }

    override fun showActionMenu() {
        when {
            BaseReadAloudService.isRun -> showReadAloudDialog()
            isAutoPage -> showDialogFragment<AutoReadDialog>()
            isShowingSearchResult -> binding.searchMenu.runMenuIn()
            else -> binding.readMenu.runMenuIn()
        }
    }

    override fun showReadMenuHelp() {
        val text = String(assets.open("help/readMenuHelp.md").readBytes())
        showDialogFragment(TextDialog(getString(R.string.help), text, TextDialog.Mode.MD))
    }

    /**
     * 显示朗读菜单
     */
    override fun showReadAloudDialog() {
        showDialogFragment<ReadAloudDialog>()
    }

    /**
     * 方案 A：toolbar 隐藏后由「更多」列表调用的入口
     */
    override fun changeSource() {
        ReadBook.book?.let {
            showDialogFragment(ChangeBookSourceDialog(it.name, it.author))
        }
    }

    override fun refreshChapter() {
        if (ReadBook.bookSource == null) {
            upContent()
        } else {
            ReadBook.book?.let {
                ReadBook.curTextChapter = null
                binding.readView.upContent()
                viewModel.refreshContentDur(it)
            }
        }
    }

    override fun openDownloadDialog() = showDownloadDialog()

    override fun callAddBookmark() = addBookmark()

    /**
     * 自动翻页
     */
    override fun autoPage() {
        ReadAloud.stop(this)
        if (isAutoPage) {
            autoPageStop()
        } else {
            isAutoPage = true
            autoPagePlus()
            binding.readMenu.setAutoPage(true)
            screenTimeOut = -1L
            screenOffTimerStart()
        }
    }

    override fun autoPageStop() {
        if (isAutoPage) {
            isAutoPage = false
            autoPageHandler.removeCallbacks(autoPageTick)
            autoPageCountdown.visibility = View.GONE
            autoPageProgress = 0
            binding.readView.invalidate()
            binding.readMenu.setAutoPage(false)
            upScreenTimeOut()
        }
    }

    /** 启动定时整页翻：重置到整档秒数，显示倒计时并投第一个 tick */
    private fun autoPagePlus() {
        autoPageRemainSec = effectiveAutoPageSec()
        updateAutoPageCountdown()
        autoPageCountdown.visibility = View.VISIBLE
        autoPageHandler.removeCallbacks(autoPageTick)
        autoPageHandler.postDelayed(autoPageTick, 1000L)
    }

    /** 自动翻页面板里改了速度档位：若正在自动翻页，立即按新档位重置倒计时 */
    override fun onAutoPageSpeedChanged() {
        if (isAutoPage) autoPagePlus()
    }

    override fun openSourceEditActivity() {
        ReadBook.bookSource?.let {
            sourceEditActivity.launch {
                putExtra("sourceUrl", it.bookSourceUrl)
            }
        }
    }

    /**
     * 替换
     */
    override fun openReplaceRule() {
        replaceActivity.launch(Intent(this, ReplaceRuleActivity::class.java))
    }

    /**
     * 打开目录
     */
    override fun openChapterList() {
        ReadBook.book?.let {
            tocActivity.launch(it.bookUrl)
        }
    }

    /**
     * 打开搜索界面
     */
    override fun openSearchActivity(searchWord: String?) {
        ReadBook.book?.let {
            searchContentActivity.launch(Intent(this, SearchContentActivity::class.java).apply {
                putExtra("bookUrl", it.bookUrl)
                putExtra("searchWord", searchWord ?: viewModel.searchContentQuery)
                putExtra("searchResultIndex", viewModel.searchResultIndex)
                viewModel.searchResultList?.first()?.let {
                    if (it.query == viewModel.searchContentQuery) {
                        IntentData.put("searchResultList", viewModel.searchResultList)
                    }
                }
            })
        }
    }

    /**
     * 禁用书源
     */
    override fun disableSource() {
        viewModel.disableSource()
    }

    /**
     * 显示阅读样式配置
     */
    override fun showReadStyle() {
        showDialogFragment<ReadStyleDialog>()
    }

    /**
     * 显示更多设置
     */
    override fun showMoreSetting() {
        showDialogFragment<MoreConfigDialog>()
    }

    /** 切换重新分段（更多面板入口），与阅读菜单里的 menu_re_segment 同逻辑 */
    override fun toggleReSegment() {
        ReadBook.book?.let {
            val newValue = !it.getReSegment()
            it.setReSegment(newValue)
            menu?.findItem(R.id.menu_re_segment)?.isChecked = newValue
            ReadBook.loadContent(false)
            toastOnUi(if (newValue) "已开启重新分段" else "已关闭重新分段")
        }
    }

    override fun showSearchSetting() {
        showDialogFragment<MoreConfigDialog>()
    }

    /**
     * 更新状态栏,导航栏
     */
    override fun upSystemUiVisibility() {
        upSystemUiVisibility(isInMultiWindow, !menuLayoutIsVisible, bottomDialog > 0)
        upNavigationBarColor()
    }

    // 退出全文搜索
    override fun exitSearchMenu() {
        if (isShowingSearchResult) {
            isShowingSearchResult = false
            binding.searchMenu.invalidate()
            binding.searchMenu.invisible()
            binding.readView.isTextSelected = false
            ReadBook.curTextChapter?.clearSearchResult()
            ReadBook.prevTextChapter?.clearSearchResult()
            ReadBook.nextTextChapter?.clearSearchResult()
            binding.readView.curPage.cancelSelect(true)
        }
    }

    /* 恢复到 全文搜索/进度条跳转前的位置 */
    private fun restoreLastBookProcess() {
        if (confirmRestoreProcess == true) {
            ReadBook.restoreLastBookProcess()
        } else if (confirmRestoreProcess == null) {
            alert(R.string.draw) {
                setMessage(R.string.restore_last_book_process)
                yesButton {
                    confirmRestoreProcess = true
                    ReadBook.restoreLastBookProcess() //恢复启动全文搜索前的进度
                }
                noButton {
                    ReadBook.lastBookPress = null
                    confirmRestoreProcess = false
                }
                onCancelled {
                    ReadBook.lastBookPress = null
                    confirmRestoreProcess = false
                }
            }
        }
    }

    override fun showLogin() {
        ReadBook.bookSource?.let {
            startActivity<SourceLoginActivity> {
                putExtra("type", "bookSource")
                putExtra("key", it.bookSourceUrl)
            }
        }
    }

    override fun payAction() {
        ReadBook.book?.let { book ->
            if (book.isLocal) return
            val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, ReadBook.durChapterIndex)
            if (chapter == null) {
                toastOnUi("no chapter")
                return
            }
            alert(R.string.chapter_pay) {
                setMessage(chapter.title)
                yesButton {
                    Coroutine.async {
                        val source =
                            ReadBook.bookSource ?: throw NoStackTraceException("no book source")
                        val payAction = source.getContentRule().payAction
                        if (payAction.isNullOrBlank()) {
                            throw NoStackTraceException("no pay action")
                        }
                        val analyzeRule = AnalyzeRule(book, source)
                        analyzeRule.setBaseUrl(chapter.url)
                        analyzeRule.chapter = chapter
                        analyzeRule.evalJS(payAction).toString()
                    }.onSuccess {
                        if (it.isAbsUrl()) {
                            startActivity<WebViewActivity> {
                                putExtra("title", getString(R.string.chapter_pay))
                                putExtra("url", it)
                                IntentData.put(it, ReadBook.bookSource?.getHeaderMap(true))
                            }
                        } else if (it.isTrue()) {
                            //购买成功后刷新目录
                            ReadBook.book?.let {
                                ReadBook.curTextChapter = null
                                BookHelp.delContent(book, chapter)
                                viewModel.loadChapterList(book)
                            }
                        }
                    }.onError {
                        AppLog.put("执行购买操作出错\n${it.localizedMessage}", it, true)
                    }
                }
                noButton()
            }
        }
    }

    /**
     * 朗读按钮
     */
    override fun onClickReadAloud() {
        autoPageStop()
        when {
            !BaseReadAloudService.isRun -> {
                ReadAloud.upReadAloudClass()
                val scrollPageAnim = ReadBook.pageAnim() == 3
                if (scrollPageAnim) {
                    val startPos = binding.readView.getCurPagePosition()
                    ReadBook.readAloud(startPos = startPos)
                } else {
                    ReadBook.readAloud()
                }
            }

            BaseReadAloudService.pause -> {
                val scrollPageAnim = ReadBook.pageAnim() == 3
                if (scrollPageAnim && pageChanged) {
                    pageChanged = false
                    val startPos = binding.readView.getCurPagePosition()
                    ReadBook.readAloud(startPos = startPos)
                } else {
                    ReadAloud.resume(this)
                }
            }

            else -> ReadAloud.pause(this)
        }
    }

    /**
     * 长按图片
     */
    @SuppressLint("RtlHardcoded")
    override fun onImageLongPress(x: Float, y: Float, src: String) {
        popupAction.setItems(
            listOf(
                SelectItem(getString(R.string.show), "show"),
                SelectItem(getString(R.string.refresh), "refresh"),
                SelectItem(getString(R.string.action_save), "save"),
                SelectItem(getString(R.string.menu), "menu"),
                SelectItem(getString(R.string.select_folder), "selectFolder")
            )
        )
        popupAction.onActionClick = {
            when (it) {
                "show" -> showDialogFragment(PhotoDialog(src))
                "refresh" -> viewModel.refreshImage(src)
                "save" -> {
                    val path = ACache.get().getAsString(AppConst.imagePathKey)
                    if (path.isNullOrEmpty()) {
                        selectImageDir.launch {
                            value = src
                        }
                    } else {
                        viewModel.saveImage(src, Uri.parse(path))
                    }
                }

                "menu" -> showActionMenu()
                "selectFolder" -> selectImageDir.launch()
            }
            popupAction.dismiss()
        }
        val navigationBarHeight =
            if (!ReadBookConfig.hideNavigationBar && navigationBarGravity == Gravity.BOTTOM)
                navigationBarHeight else 0
        popupAction.showAtLocation(
            binding.readView, Gravity.BOTTOM or Gravity.LEFT, x.toInt(),
            binding.root.height + navigationBarHeight - y.toInt()
        )
    }

    override fun onTocRegexDialogResult(tocRegex: String) {
        ReadBook.book?.let {
            it.tocUrl = tocRegex
            loadChapterList(it)
        }
    }

    private fun sureSyncProgress(progress: BookProgress) {
        alert(R.string.get_book_progress) {
            setMessage(R.string.current_progress_exceeds_cloud)
            okButton {
                ReadBook.setProgress(progress)
            }
            noButton()
        }
    }

    /* 进度条跳转到指定章节 */
    override fun skipToChapter(index: Int) {
        ReadBook.saveCurrentBookProcess() //退出章节跳转恢复此时进度
        viewModel.openChapter(index)
    }

    /* 全文搜索跳转 */
    override fun navigateToSearch(searchResult: SearchResult, index: Int) {
        viewModel.searchResultIndex = index
        skipToSearch(searchResult)
    }

    /* 全文搜索跳转 */
    private fun skipToSearch(searchResult: SearchResult) {
        val previousResult = binding.searchMenu.previousSearchResult

        fun jumpToPosition() {
            val curTextChapter = ReadBook.curTextChapter ?: return
            binding.searchMenu.updateSearchInfo()
            val (pageIndex, lineIndex, charIndex, addLine, charIndex2) =
                viewModel.searchResultPositions(curTextChapter, searchResult)
            ReadBook.skipToPage(pageIndex) {
                isSelectingSearchResult = true
                binding.readView.curPage.selectStartMoveIndex(0, lineIndex, charIndex)
                when (addLine) {
                    0 -> binding.readView.curPage.selectEndMoveIndex(
                        0,
                        lineIndex,
                        charIndex + viewModel.searchContentQuery.length - 1
                    )

                    1 -> binding.readView.curPage.selectEndMoveIndex(
                        0, lineIndex + 1, charIndex2
                    )
                    //consider change page, jump to scroll position
                    -1 -> binding.readView.curPage.selectEndMoveIndex(1, 0, charIndex2)
                }
                binding.readView.isTextSelected = true
                isSelectingSearchResult = false
            }
        }

        if (searchResult.chapterIndex != previousResult?.chapterIndex) {
            viewModel.openChapter(searchResult.chapterIndex) {
                jumpToPosition()
            }
        } else {
            jumpToPosition()
        }
    }

    override fun addBookmark() {
        val book = ReadBook.book
        val page = ReadBook.curTextChapter?.getPage(ReadBook.durPageIndex)
        if (book != null && page != null) {
            val bookmark = book.createBookMark().apply {
                chapterIndex = ReadBook.durChapterIndex
                chapterPos = ReadBook.durChapterPos
                chapterName = page.title
                bookText = page.text.trim()
            }
            showDialogFragment(BookmarkDialog(bookmark))
        }
    }

    override fun changeReplaceRuleState() {
        ReadBook.book?.let {
            it.setUseReplaceRule(!it.getUseReplaceRule())
            ReadBook.saveRead()
            menu?.findItem(R.id.menu_enable_replace)?.isChecked = it.getUseReplaceRule()
            viewModel.replaceRuleChanged()
        }
    }

    private fun startBackupJob() {
        // 自动备份改为纯手动：未开启自动备份时不做 5 分钟延时上传，避免阅读中后台联网
        if (!AppConfig.webDavAutoBackup) return
        backupJob?.cancel()
        backupJob = lifecycleScope.launch(IO) {
            delay(300000)
            ReadBook.book?.let {
                AppWebDav.uploadBookProgress(it)
                it.save()
                Backup.autoBack(this@ReadBookActivity)
            }
        }
    }

    override fun finish() {
        ReadBook.book?.let {
            if (!ReadBook.inBookshelf) {
                if (!AppConfig.showAddToShelfAlert) {
                    viewModel.removeFromBookshelf { super.finish() }
                } else {
                    alert(title = getString(R.string.add_to_bookshelf)) {
                        setMessage(getString(R.string.check_add_bookshelf, it.name))
                        okButton {
                            ReadBook.inBookshelf = true
                            setResult(Activity.RESULT_OK)
                        }
                        noButton { viewModel.removeFromBookshelf { super.finish() } }
                    }
                }
            } else {
                super.finish()
            }
        } ?: super.finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        //退出阅读时结算最后一段时长，避免只读不翻页时统计丢失
        ReadBook.upReadTime()
        autoPageHandler.removeCallbacks(autoPageTick)
        tts?.clearTts()
        textActionMenu.dismiss()
        popupAction.dismiss()
        binding.readView.onDestroy()
        ReadBook.msg = null
        if (ReadBook.callBack === this) {
            ReadBook.callBack = null
        }
        ReadBook.preDownloadTask?.cancel()
        ReadBook.downloadScope.coroutineContext.cancelChildren()
        ReadBook.coroutineContext.cancelChildren()
        ReadBook.downloadedChapters.clear()
        ReadBook.downloadFailChapters.clear()
        if (!BuildConfig.DEBUG) {
            Backup.autoBack(this)
        }
    }

    override fun observeLiveBus() = binding.run {
        observeEvent<String>(EventBus.TIME_CHANGED) { readView.upTime() }
        observeEvent<Int>(EventBus.BATTERY_CHANGED) { readView.upBattery(it) }
        observeEvent<Boolean>(EventBus.MEDIA_BUTTON) {
            if (it) {
                onClickReadAloud()
            } else {
                ReadBook.readAloud(!BaseReadAloudService.pause)
            }
        }
        observeEvent<Boolean>(EventBus.UP_CONFIG) {
            upSystemUiVisibility()
            readView.upPageSlopSquare()
            readView.upBg()
            readView.upStyle()
            readView.upBgAlpha()
            if (it) {
                if (isInitFinish) {
                    ReadBook.loadContent(resetPageOffset = false)
                } else {
                    reloadContent = true
                }
            } else {
                readView.upContent(resetPageOffset = false)
            }
            binding.readMenu.reset()
        }
        observeEvent<Int>(EventBus.ALOUD_STATE) {
            if (it == Status.STOP || it == Status.PAUSE) {
                ReadBook.curTextChapter?.let { textChapter ->
                    val page = textChapter.getPageByReadPos(ReadBook.durChapterPos)
                    if (page != null) {
                        page.removePageAloudSpan()
                        readView.upContent(resetPageOffset = false)
                    }
                }
            }
        }
        observeEventSticky<Int>(EventBus.TTS_PROGRESS) { chapterStart ->
            lifecycleScope.launch(IO) {
                if (BaseReadAloudService.isPlay()) {
                    ReadBook.curTextChapter?.let { textChapter ->
                        val pageIndex = ReadBook.durPageIndex
                        val aloudSpanStart = chapterStart - textChapter.getReadLength(pageIndex)
                        textChapter.getPage(pageIndex)
                            ?.upPageAloudSpan(aloudSpanStart)
                        upContent()
                    }
                }
            }
        }
        observeEvent<Boolean>(PreferKey.keepLight) {
            upScreenTimeOut()
        }
        observeEvent<Boolean>(PreferKey.textSelectAble) {
            readView.curPage.upSelectAble(it)
        }
        observeEvent<String>(PreferKey.showBrightnessView) {
            readMenu.upBrightnessState()
        }
        observeEvent<List<SearchResult>>(EventBus.SEARCH_RESULT) {
            viewModel.searchResultList = it
        }
        observeEvent<Boolean>(EventBus.UPDATE_READ_ACTION_BAR) {
            binding.readMenu.reset()
        }
        observeEvent<Boolean>(EventBus.UP_SEEK_BAR) {
            binding.readMenu.upSeekBar()
        }
    }

    private fun upScreenTimeOut() {
        val keepLightPrefer = getPrefString(PreferKey.keepLight)?.toInt() ?: 0
        screenTimeOut = keepLightPrefer * 1000L
        screenOffTimerStart()
    }

    /**
     * 重置黑屏时间
     */
    override fun screenOffTimerStart() {
        keepScreenJon?.cancel()
        keepScreenJon = lifecycleScope.launch {
            if (screenTimeOut < 0) {
                keepScreenOn(true)
                return@launch
            }
            val t = screenTimeOut - sysScreenOffTime
            if (t > 0) {
                keepScreenOn(true)
                delay(screenTimeOut)
                keepScreenOn(false)
            } else {
                keepScreenOn(false)
            }
        }
    }

    // —— 移植支线排版内核后新增的 CallBack 成员（Eink 侧为空实现） ——
    override val imgBgPaddingStart: Int get() = 0

    override val pageDelegate get() = binding.readView.pageDelegate

    override fun onReadScroll(offset: Int) {
        binding.readView.invalidate()
    }

    override fun oldClickImg(src: String): Boolean = false

    override fun clickImg(click: String, src: String) = Unit

    override fun onReviewClick(paragraphNum: Int, count: Int, chapterIndex: Int) = Unit

    override fun onHighlightClick(highlight: io.legado.app.data.entities.BookHighlight, x: Float, y: Float) {
        onExistingHighlightClick(highlight)
    }

    /**
     * 段落阅读模式（移植自支线）：开启时用 ParagraphReadView 纵向滚动代替翻页。
     * 章节切换或内容加载完成后同步一次。
     */
    /** 段落模式最近一次落库的字符位置（节流用） */
    private var paragraphSavedPos = -1
    /** 选择结束是否待弹菜单 */
    private var selectionMenuPending = false

    private fun upParagraphMode() {
        val on = AppConfig.paragraphReadMode
        binding.paragraphReadView.isVisible = on
        binding.readView.isVisible = !on
        if (!on) return
        val textChapter = ReadBook.curTextChapter ?: return
        binding.paragraphReadView.setChapter(
            textChapter,
            null,
            ReadBook.durChapterPos
        )
        binding.paragraphReadView.onMenu = { binding.readMenu.runMenuIn() }
        binding.paragraphReadView.onPreviousChapter = { ReadBook.moveToPrevChapter(true) }
        binding.paragraphReadView.onNextChapter = { ReadBook.moveToNextChapter(true) }
        binding.paragraphReadView.onPlayPause = { ReadBook.readAloud() }
        binding.paragraphReadView.onTopItemChanged = { item ->
            val pos = item.chapterPosition
            if (kotlin.math.abs(pos - paragraphSavedPos) >= 200) {
                paragraphSavedPos = pos
                ReadBook.durChapterPos = pos
                ReadBook.saveRead()
            }
        }
        upParagraphAloudFollow()
        binding.paragraphReadView.upStyle()
    }
    /**
     * 高亮样式选择（Eink 版用系统 selector，避免引入上游 426 行的样式弹窗）。
     * 选完立即对当前选中文本建高亮并落库。
     *
     * 时序坑：文本操作条点「高亮」返回后，TextActionMenu 紧接着调 onMenuActionFinally()
     * → readView.curPage.cancelSelect()，把 selectStart/selectEnd reset 成 (-1,-1)。
     * 样式弹窗是异步的，等用户点样式时再 createHighlight() 只能拿到空选择，
     * 于是永远提示「请先选中文本」。所以在选择仍然有效的这一刻先把高亮草稿建出来，
     * 弹窗回调里只替换样式后再落库。
     */
    private fun showHighlightStyleSelector() {
        val page = binding.readView.curPage
        val draft = page.createHighlight(HIGHLIGHT_STYLES[0])
        if (draft == null) {
            toastOnUi("请先选中文本")
            return
        }
        selector(title = "高亮样式", items = HIGHLIGHT_STYLE_NAMES) { _, index ->
            // 主键是 time，insert 用 REPLACE：同一段重复高亮只会改样式，不会插出第二条
            draft.applyStyle(HIGHLIGHT_STYLES[index])
            appDb.bookHighlightDao.insert(draft)
            ReadBook.bumpHighlightVersion()
            ReadBook.callBack?.upContent(resetPageOffset = false)
            toastOnUi("已高亮")
        }
    }

    /** 点已有高亮：批注编辑 / 删除 */
    private fun onExistingHighlightClick(highlight: io.legado.app.data.entities.BookHighlight) {
        selector(title = "高亮", items = listOf("编辑批注", "删除高亮")) { _, index ->
            when (index) {
                0 -> editHighlightNote(highlight)
                else -> {
                    appDb.bookHighlightDao.delete(highlight)
                    ReadBook.bumpHighlightVersion()
                    ReadBook.callBack?.upContent(resetPageOffset = false)
                    toastOnUi("已删除高亮")
                }
            }
        }
    }

    private fun editHighlightNote(highlight: io.legado.app.data.entities.BookHighlight) {
        val input = android.widget.EditText(this).apply {
            setText(highlight.note)
            hint = "批注"
            setPadding(32, 32, 32, 32)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("高亮批注")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                highlight.note = input.text?.toString().orEmpty()
                appDb.bookHighlightDao.update(highlight)
                ReadBook.bumpHighlightVersion()
                ReadBook.callBack?.upContent(resetPageOffset = false)
                toastOnUi("已保存批注")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    companion object {
        // Eink 是灰阶屏，填充色区分不出来，只保留下划线与描边两种样式
        private val HIGHLIGHT_STYLE_NAMES = listOf("下划线", "描边")
        private val HIGHLIGHT_STYLES = listOf(
            io.legado.app.help.HighlightStyle(
                underline = io.legado.app.help.HighlightStyle.Underline(
                    io.legado.app.help.HighlightStyle.Kind.SOLID
                )
            ),
            io.legado.app.help.HighlightStyle(
                box = io.legado.app.help.HighlightStyle.Deco()
            ),
        )
    }
    /**
     * 段落模式下跟随朗读：TTS 推进的是 ReadBook.durChapterPos，
     * 这里每 800ms 把段落视图滚到该位置对应的段落（本地 BaseReadAloudService 没有
     * 上游的 currentParagraphProgress()，用共享进度实现等价效果）。
     */
    private var paragraphFollowJob: kotlinx.coroutines.Job? = null

    private fun upParagraphAloudFollow() {
        paragraphFollowJob?.cancel()
        paragraphFollowJob = null
        if (!AppConfig.paragraphReadMode) return
        if (!io.legado.app.service.BaseReadAloudService.isRun) return
        // 用 lifecycleScope 驱动，Activity 销毁时自动取消，避免泄漏与后台空转
        paragraphFollowJob = lifecycleScope.launch {
            while (isActive) {
                ReadBook.curTextChapter?.let {
                    binding.paragraphReadView.scrollToPosition(ReadBook.durChapterPos)
                }
                kotlinx.coroutines.delay(800L)
            }
        }
    }
    /** 高亮规则管理：打开 D 标准管理弹窗 */
    /** 拖动字重滑块时的实时预览：改全局 paint 后只重绘当前页，不重排 */
    fun previewTextWeight(weight: Int) {
        io.legado.app.ui.book.read.page.provider.ChapterProvider.previewTextWeight(weight)
        binding.readView.invalidate()
    }
    override fun showHighlightRules() {
        showDialogFragment(io.legado.app.ui.book.read.config.HighlightRuleManageDialog())
    }

    /** 模拟追读设置：打开 D 标准弹窗 */
    override fun showReadSimulating() {
        if (ReadBook.book == null) return
        showDialogFragment(io.legado.app.ui.book.read.config.ReadSimulatingDialog())
    }
}
