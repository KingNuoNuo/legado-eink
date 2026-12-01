package io.legado.app.model

import io.legado.app.constant.AppLog
import io.legado.app.constant.PageAnim
import io.legado.app.data.appDb
import io.legado.app.data.entities.*
import io.legado.app.help.AppWebDav
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.model.localBook.TextFile
import io.legado.app.model.webBook.WebBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.book.read.page.entities.TextPage
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.book.read.page.provider.LayoutProgressListener
import io.legado.app.utils.stackTraceStr
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import splitties.init.appCtx
import kotlin.math.min


@Suppress("MemberVisibilityCanBePrivate")
object ReadBook : CoroutineScope by MainScope() {
    /** 翻页进度落库的最小间隔（毫秒），见 [saveRead] */
    private const val SAVE_READ_INTERVAL = 1200L

    var book: Book? = null
    var callBack: CallBack? = null
    var inBookshelf = false
    var tocChanged = false
    var chapterSize = 0
    var durChapterIndex = 0
    var durChapterPos = 0
    var isLocalBook = true
    var chapterChanged = false
    var prevTextChapter: TextChapter? = null
    var curTextChapter: TextChapter? = null
    var nextTextChapter: TextChapter? = null
    var bookSource: BookSource? = null
    var msg: String? = null
    private val loadingChapters = arrayListOf<Int>()
    private val readRecord = ReadRecord()
    var readStartTime: Long = System.currentTimeMillis()

    /* 跳转进度前进度记录 */
    var lastBookPress: BookProgress? = null

    /* web端阅读进度记录 */
    var webBookProgress: BookProgress? = null

    var preDownloadTask: Coroutine<*>? = null
    /** 上一轮预下载锚定的章节；只有章节变化才需要重新预取，避免每翻一页都取消重扫 */
    private var preDownloadChapter = -1

    /**
     * 高亮数据版本号。手动高亮或高亮规则发生增删改时自增，
     * 章节侧据此判断缓存的高亮区间/规则匹配结果是否还能用。
     * 之前的实现每翻一页都要对每页重跑一次 Room 查询 + 全章正则，
     * 三页视图叠加后单次翻页多出 6 次查询。
     */
    @Volatile
    var highlightVersion: Long = 0L
        private set

    fun bumpHighlightVersion() {
        highlightVersion++
        curTextChapter?.invalidateHighlightRuleMatches()
    }
    val downloadedChapters = hashSetOf<Int>()
    val downloadFailChapters = hashMapOf<Int, Int>()
    var contentProcessor: ContentProcessor? = null
    val downloadScope = CoroutineScope(SupervisorJob() + IO)

    /** 章节排版专用作用域：切章时取消旧任务，避免 Go 设备上多个排版协程叠加 */
    val layoutScope = CoroutineScope(SupervisorJob() + IO)

    /**
     * 排版代际闸门（对照 MD3 WholeBookPageCoordinator.generation）。
     * 改字号/行距/高亮会触发同一章重新排版，而排版是异步的：旧任务完成回调里
     * chapter.url 不变，单靠 URL 校验挡不住旧结果覆盖新结果（表现为改设置后
     * 偶尔闪回旧版式或「加载数据中」）。按章号独立计数，避免相邻章预加载
     * bump 时误伤当前章回调；epoch 用于换书/跳进度时整体作废。
     */
    private data class LayoutToken(val epoch: Long, val chapter: Int, val generation: Long)

    private val layoutGuard = Any()
    private val layoutGenerations = HashMap<Int, Long>()
    @Volatile
    private var layoutEpoch: Long = 0L

    /** 为一次排版请求分配代际；同章每次重排自增 */
    private fun newLayoutToken(chapterIndex: Int): LayoutToken = synchronized(layoutGuard) {
        val gen = (layoutGenerations[chapterIndex] ?: 0L) + 1
        layoutGenerations[chapterIndex] = gen
        LayoutToken(layoutEpoch, chapterIndex, gen)
    }

    /** 回调到达时确认它仍是本章最新一次排版请求 */
    private fun isLayoutCurrent(token: LayoutToken): Boolean = synchronized(layoutGuard) {
        layoutEpoch == token.epoch && layoutGenerations[token.chapter] == token.generation
    }

    /** 换书/跳进度时作废所有在途排版回调 */
    fun invalidateAllLayouts() = synchronized(layoutGuard) {
        layoutEpoch++
        layoutGenerations.clear()
    }

    //暂时保存跳转前进度
    fun saveCurrentBookProcess() {
        if (lastBookPress != null) return //避免进度条连续跳转不能覆盖最初的进度记录
        lastBookPress = book?.let { BookProgress(it) }
    }

    //恢复跳转前进度
    fun restoreLastBookProcess() {
        lastBookPress?.let {
            setProgress(it)
            lastBookPress = null
        }
    }

    fun resetData(book: Book) {
        ReadBook.book = book
        readRecord.bookName = book.name
        readRecord.readTime = appDb.readRecordDao.getReadTime(book.name) ?: 0
        chapterSize = appDb.bookChapterDao.getChapterCount(book.bookUrl)
        contentProcessor = ContentProcessor.get(book)
        durChapterIndex = book.durChapterIndex
        durChapterPos = book.durChapterPos
        isLocalBook = book.isLocal
        clearTextChapter()
        callBack?.upMenuView()
        callBack?.upPageAnim()
        upWebBook(book)
        lastBookPress = null
        webBookProgress = null
        TextFile.txtBuffer = null
        // 换书时清掉上一本的预下载状态，否则同号章节会被误判为“已下载”而跳过
        preDownloadTask?.cancel()
        preDownloadTask = null
        preDownloadChapter = -1
        synchronized(this) {
            loadingChapters.clear()
            downloadedChapters.clear()
            downloadFailChapters.clear()
        }
    }

    fun upData(book: Book) {
        ReadBook.book = book
        chapterSize = appDb.bookChapterDao.getChapterCount(book.bookUrl)
        if (durChapterIndex != book.durChapterIndex || tocChanged) {
            durChapterIndex = book.durChapterIndex
            durChapterPos = book.durChapterPos
            clearTextChapter()
        }
        callBack?.upMenuView()
        upWebBook(book)
    }

    fun upWebBook(book: Book) {
        if (book.isLocal) {
            bookSource = null
        } else {
            BookSourceResolver.bind(book)?.let {
                bookSource = it
                if (book.getImageStyle().isNullOrBlank()) {
                    book.setImageStyle(it.getContentRule().imageStyle)
                }
            } ?: let {
                bookSource = null
            }
        }
    }

    fun setProgress(progress: BookProgress) {
        if (progress.durChapterIndex < chapterSize &&
            (durChapterIndex != progress.durChapterIndex
                    || durChapterPos != progress.durChapterPos)
        ) {
            durChapterIndex = progress.durChapterIndex
            durChapterPos = progress.durChapterPos
            clearTextChapter()
            loadContent(resetPageOffset = true)
        }
    }

    fun clearTextChapter() {
        // 换书/跳进度：作废所有在途排版回调，避免旧位置内容晚到覆盖新位置
        invalidateAllLayouts()
        prevTextChapter = null
        curTextChapter = null
        nextTextChapter = null
    }

    fun uploadProgress() {
        book?.let {
            Coroutine.async {
                AppWebDav.uploadBookProgress(it)
                it.save()
            }
        }
    }

    fun upReadTime() {
        Coroutine.async(executeContext = IO) {
            val now = System.currentTimeMillis()
            val delta = now - readStartTime
            readRecord.readTime = readRecord.readTime + delta
            readStartTime = now
            readRecord.lastRead = now
            if (AppConfig.enableReadRecord) {
                appDb.readRecordDao.insert(readRecord)
                // 同步写入按天统计（左滑面板今日/本月/七日柱状图的数据源）。
                // 用当天本地日期做 key；delta 可能因切后台很久而偏大，但与原累计口径保持一致。
                if (delta > 0) {
                    val today = java.text.SimpleDateFormat(
                        "yyyy-MM-dd", java.util.Locale.CHINA
                    ).format(java.util.Date(now))
                    runCatching {
                        val deviceId = readRecord.deviceId
                        val bookName = readRecord.bookName
                        val old = appDb.readRecordDayDao.getDayReadTime(today, deviceId, bookName) ?: 0L
                        appDb.readRecordDayDao.insert(
                            io.legado.app.data.entities.ReadRecordDay(
                                date = today,
                                deviceId = deviceId,
                                bookName = bookName,
                                dayReadTime = old + delta
                            )
                        )
                    }
                }
            }
        }
    }

    fun upMsg(msg: String?) {
        if (ReadBook.msg != msg) {
            ReadBook.msg = msg
            callBack?.upContent()
        }
    }

    fun moveToNextPage(): Boolean {
        var hasNextPage = false
        curTextChapter?.let {
            val nextPagePos = it.getNextPageLength(durChapterPos)
            if (nextPagePos >= 0) {
                hasNextPage = true
                durChapterPos = nextPagePos
                callBack?.upContent()
                saveRead()
            }
        }
        return hasNextPage
    }

    fun moveToPrevPage(): Boolean {
        var hasPrevPage = false
        curTextChapter?.let {
            val prevPagePos = it.getPrevPageLength(durChapterPos)
            if (prevPagePos >= 0) {
                hasPrevPage = true
                durChapterPos = prevPagePos
                callBack?.upContent()
                saveRead()
            }
        }
        return hasPrevPage
    }

    fun moveToNextChapter(upContent: Boolean): Boolean {
        if (durChapterIndex < chapterSize - 1) {
            durChapterPos = 0
            durChapterIndex++
            prevTextChapter = curTextChapter
            curTextChapter = nextTextChapter
            nextTextChapter = null
            if (curTextChapter == null) {
                AppLog.putDebug("moveToNextChapter-章节未加载,开始加载")
                loadContent(durChapterIndex, upContent, resetPageOffset = false)
            } else if (upContent) {
                AppLog.putDebug("moveToNextChapter-章节已加载,刷新视图")
                callBack?.upContent()
            }
            loadContent(durChapterIndex.plus(1), upContent, false)
            saveRead()
            callBack?.upMenuView()
            AppLog.putDebug("moveToNextChapter-curPageChanged()")
            curPageChanged()
            return true
        } else {
            AppLog.putDebug("跳转下一章失败,没有下一章")
            return false
        }
    }

    fun moveToPrevChapter(
        upContent: Boolean,
        toLast: Boolean = true
    ): Boolean {
        if (durChapterIndex > 0) {
            durChapterPos = if (toLast) prevTextChapter?.lastReadLength ?: Int.MAX_VALUE else 0
            durChapterIndex--
            nextTextChapter = curTextChapter
            curTextChapter = prevTextChapter
            prevTextChapter = null
            if (curTextChapter == null) {
                loadContent(durChapterIndex, upContent, resetPageOffset = false)
            } else if (upContent) {
                callBack?.upContent()
            }
            loadContent(durChapterIndex.minus(1), upContent, false)
            saveRead()
            callBack?.upMenuView()
            curPageChanged()
            return true
        } else {
            return false
        }
    }

    fun skipToPage(index: Int, success: (() -> Unit)? = null) {
        durChapterPos = curTextChapter?.getReadLength(index) ?: index
        callBack?.upContent {
            success?.invoke()
        }
        curPageChanged()
        saveRead()
    }

    fun setPageIndex(index: Int) {
        durChapterPos = curTextChapter?.getReadLength(index) ?: index
        saveRead()
        curPageChanged(true)
    }

    /**
     * 当前页面变化
     */
    private fun curPageChanged(pauseReadAloud: Boolean = false) {
        callBack?.pageChanged()
        if (BaseReadAloudService.isRun) {
            val scrollPageAnim = pageAnim() == 3
            if (scrollPageAnim && pauseReadAloud) {
                ReadAloud.pause(appCtx)
            } else {
                readAloud(!BaseReadAloudService.pause)
            }
        }
        upReadTime()
        // 预下载只在「章节变化」时重跑：同一章内翻页窗口不变，
        // 每页都跑会把上一轮未完成的下载反复 cancel()，导致迟迟下不完。
        if (preDownloadChapter != durChapterIndex) {
            preDownloadChapter = durChapterIndex
            preDownload()
        }
    }

    /**
     * 朗读
     */
    fun readAloud(play: Boolean = true, startPos: Int = 0) {
        book?.let {
            ReadAloud.play(appCtx, play, startPos = startPos)
        }
    }

    /**
     * 当前页数
     */
    val durPageIndex: Int
        get() {
            return curTextChapter?.getPageIndexByCharIndex(durChapterPos) ?: durChapterPos
        }

    /**
     * chapterOnDur: 0为当前页,1为下一页,-1为上一页
     */
    fun textChapter(chapterOnDur: Int = 0): TextChapter? {
        return when (chapterOnDur) {
            0 -> curTextChapter
            1 -> nextTextChapter
            -1 -> prevTextChapter
            else -> null
        }
    }

    /**
     * 加载当前章节和前后一章内容
     * @param resetPageOffset 滚动阅读是否重置滚动位置
     * @param success 当前章节加载完成回调
     */
    /** 本轮打开书是否已经触发过相邻章预加载，避免 success 回调与兜底延迟重复触发 */
    @Volatile
    private var adjacentPreloadScheduled = false

    fun loadContent(
        resetPageOffset: Boolean,
        success: (() -> Unit)? = null
    ) {
        // 墨水屏/低端设备 CPU 弱，原来三章排版是「同时并发发起」，
        // 三者互相抢核，导致当前章也被拖慢（实测单章 600ms，并发时涨到 900ms+）。
        // 改为：当前章独占 CPU 排版并显示完成后，再补相邻章（后台进行，不阻塞阅读）。
        adjacentPreloadScheduled = false
        val started = loadContent(durChapterIndex, resetPageOffset = resetPageOffset) {
            success?.invoke()
            if (!adjacentPreloadScheduled) {
                adjacentPreloadScheduled = true
                preloadAdjacentChapters(resetPageOffset)
            }
        }
        if (!started) {
            // 当前章已在加载队列中或已缓存：延迟补相邻章，让当前章先排完。
            // 若此刻立即调用会与当前章并发争抢 CPU。
            Coroutine.async {
                delay(1000)
                if (!adjacentPreloadScheduled) {
                    adjacentPreloadScheduled = true
                    preloadAdjacentChapters(resetPageOffset)
                }
            }
        }
    }

    /** 后台补相邻章（当前章完成后再执行，避免与当前章争抢 CPU） */
    private fun preloadAdjacentChapters(resetPageOffset: Boolean) {
        loadContent(durChapterIndex + 1, resetPageOffset = resetPageOffset)
        loadContent(durChapterIndex - 1, resetPageOffset = resetPageOffset)
    }

    /**
     * 加载章节内容
     * @param index 章节序号
     * @param upContent 是否更新视图
     * @param resetPageOffset 滚动阅读是否重置滚动位置
     * @param success 加载完成回调
     * @return true 表示本次真正发起了加载；false 表示已在加载中（被 addLoading 拦下）
     */
    fun loadContent(
        index: Int,
        upContent: Boolean = true,
        resetPageOffset: Boolean = false,
        success: (() -> Unit)? = null
    ): Boolean {
        if (addLoading(index)) {
            Coroutine.async {
                val book = book!!
                appDb.bookChapterDao.getChapter(book.bookUrl, index)?.let { chapter ->
                    BookHelp.getContent(book, chapter)?.let {
                        contentLoadFinish(
                            book,
                            chapter,
                            it,
                            upContent,
                            resetPageOffset
                        ) {
                            success?.invoke()
                        }
                    } ?: download(
                        downloadScope,
                        chapter,
                        resetPageOffset
                    )
                } ?: removeLoading(index)
            }.onError {
                removeLoading(index)
                AppLog.put("加载正文出错\n${it.localizedMessage}")
            }
            return true
        }
        return false
    }

    /**
     * 下载正文
     */
    private suspend fun downloadIndex(index: Int) {
        if (index < 0) return
        if (index > chapterSize - 1) {
            upToc()
            return
        }
        val book = book ?: return
        if (addLoading(index)) {
            try {
                appDb.bookChapterDao.getChapter(book.bookUrl, index)?.let { chapter ->
                    if (BookHelp.hasContent(book, chapter)) {
                        removeLoading(chapter.index)
                        downloadedChapters.add(chapter.index)
                    } else {
                        delay(1000)
                        download(downloadScope, chapter, false)
                    }
                } ?: removeLoading(index)
            } catch (e: Exception) {
                removeLoading(index)
            }
        }
    }

    /**
     * 下载正文
     */
    private fun download(
        scope: CoroutineScope,
        chapter: BookChapter,
        resetPageOffset: Boolean,
        success: (() -> Unit)? = null
    ) {
        val book = book ?: return removeLoading(chapter.index)
        val bookSource = bookSource
        if (bookSource != null) {
            CacheBook.getOrCreate(bookSource, book).download(scope, chapter)
        } else {
            val msg = if (book.isLocal) "无内容" else "没有书源"
            contentLoadFinish(
                book,
                chapter,
                "加载正文失败\n$msg",
                resetPageOffset = resetPageOffset,
            ) {
                success?.invoke()
            }
        }
    }

    private fun addLoading(index: Int): Boolean {
        synchronized(this) {
            if (loadingChapters.contains(index)) return false
            loadingChapters.add(index)
            return true
        }
    }

    fun removeLoading(index: Int) {
        synchronized(this) {
            loadingChapters.remove(index)
        }
    }

    /**
     * 内容加载完成
     */
    fun contentLoadFinish(
        book: Book,
        chapter: BookChapter,
        content: String,
        upContent: Boolean = true,
        resetPageOffset: Boolean,
        success: (() -> Unit)? = null
    ) {
        removeLoading(chapter.index)
        if (chapter.index !in durChapterIndex - 1..durChapterIndex + 1) {
            return
        }
        // 每次排版请求分配一个代际：同一章的旧排版回调即使晚到也会被 isLayoutCurrent 丢弃
        val layoutToken = newLayoutToken(chapter.index)
        // 必须显式指定 IO：Coroutine.async 默认 executeContext = Dispatchers.Main，
        // 离线缓存批量下载时每章都会走到这里，若在主线程做内容处理+排版会占满主线程
        // （实测缓存时主线程 90% CPU + 大量 GC → ANR）。UI 刷新由 callBack 内部切主线程。
        Coroutine.async(executeContext = IO) {
            val contentProcessor = ContentProcessor.get(book.name, book.origin)
            val displayTitle = chapter.getDisplayTitle(
                contentProcessor.getTitleReplaceRules(),
                book.getUseReplaceRule()
            )
            val contents = contentProcessor
                .getContent(book, chapter, content, includeTitle = false)
            // 注意：不要在这里 cancelLayout()。取消正在排版的章节会让该章永远停在
            // pageSize=0（channel 被 cancel），表现为永久「加载数据中」。
            // 旧章节的排版任务会在完成后自行结束，过期结果由下面的代际校验丢弃。
            val textChapter = ChapterProvider
                .getTextChapterAsync(layoutScope, book, chapter, displayTitle, contents, chapterSize)
            // 代际校验：本章又发起了更新的排版请求时，本次结果整体作废——
            // 不赋值 window 引用、不注册/刷新视图，由最新那次请求负责落地。
            // URL 校验挡不住「同章改字号」的旧结果（chapter.url 不变），必须靠代际号。
            if (isLayoutCurrent(layoutToken)) {
                // 新排版内核是异步的：getTextChapter 返回时页面还在后台协程里生成，
                // 必须注册监听，等 onLayoutCompleted 再让界面刷新，否则一直显示「加载数据中」
                if (!textChapter.isCompleted) {
                    textChapter.setProgressListener(object : LayoutProgressListener {
                        override fun onLayoutPageCompleted(index: Int, page: TextPage) = Unit

                        override fun onLayoutCompleted() {
                            if (!isLayoutCurrent(layoutToken)) return
                            if (textChapter.chapter.url != chapter.url) return
                            callBack?.upContent(resetPageOffset = false)
                            callBack?.contentLoadFinish()
                        }

                        override fun onLayoutException(e: Throwable) {
                            if (!isLayoutCurrent(layoutToken)) return
                            AppLog.put("章节排版失败", e)
                            appCtx.toastOnUi("章节排版失败: ${e.localizedMessage}")
                        }
                    })
                } else {
                    // 竞态兜底：注册监听的瞬间排版已完成，回调不会再触发，这里主动刷新一次
                    callBack?.upContent(resetPageOffset = false)
                    callBack?.contentLoadFinish()
                }
                when (val offset = chapter.index - durChapterIndex) {
                    0 -> {
                        curTextChapter = textChapter
                        if (upContent) callBack?.upContent(offset, resetPageOffset)
                        callBack?.upMenuView()
                        curPageChanged()
                        callBack?.contentLoadFinish()
                    }

                    -1 -> {
                        prevTextChapter = textChapter
                        if (upContent) callBack?.upContent(offset, resetPageOffset)
                    }

                    1 -> {
                        nextTextChapter = textChapter
                        if (upContent) callBack?.upContent(offset, resetPageOffset)
                    }
                }
            }
            Unit
        }.onError {
            AppLog.put("ChapterProvider ERROR", it)
            appCtx.toastOnUi("ChapterProvider ERROR:\n${it.stackTraceStr}")
        }.onSuccess {
            success?.invoke()
        }
    }

    @Synchronized
    fun upToc() {
        val bookSource = bookSource ?: return
        val book = book ?: return
        if (System.currentTimeMillis() - book.lastCheckTime < 600000) return
        book.lastCheckTime = System.currentTimeMillis()
        WebBook.getChapterList(this, bookSource, book).onSuccess(IO) { cList ->
            if (book.bookUrl == ReadBook.book?.bookUrl
                && cList.size > chapterSize
            ) {
                appDb.bookChapterDao.insert(*cList.toTypedArray())
                chapterSize = cList.size
                nextTextChapter ?: loadContent(durChapterIndex + 1)
            }
        }
    }

    /** 墨水屏版本固定使用无动画翻页。 */
    fun pageAnim(): Int = PageAnim.noAnim

    fun setCharset(charset: String) {
        book?.let {
            it.charset = charset
            callBack?.loadChapterList(it)
        }
        saveRead()
    }

    /** 上次落库的时间点与位置，用于节流（翻页时 durChapterPos 每页都变） */
    private var lastSaveAt = 0L
    private var lastSavedKey: String? = null

    /**
     * 保存阅读进度。
     *
     * 每翻一页都会调用，但一次整行 UPDATE + 触发书架 Flow 没必要这么密：
     * 墨水屏上连翻十页只在一秒内，却要写十次库。这里按「同一本书同一章 1.2s 内只写一次」节流；
     * 换章必定写，切后台/退出走 [forceSaveRead] 立刻落库，不会丢进度。
     */
    fun saveRead() {
        val b = book ?: return
        val key = "${b.bookUrl}#$durChapterIndex"
        val now = System.currentTimeMillis()
        if (key == lastSavedKey && now - lastSaveAt < SAVE_READ_INTERVAL) {
            return
        }
        doSaveRead()
    }

    /** 立即落库（切后台、退出阅读时用） */
    fun forceSaveRead() = doSaveRead()

    private fun doSaveRead() {
        lastSaveAt = System.currentTimeMillis()
        lastSavedKey = book?.let { "${it.bookUrl}#$durChapterIndex" }
        Coroutine.async(executeContext = IO) {
            val book = book ?: return@async
            book.lastCheckCount = 0
            book.durChapterTime = System.currentTimeMillis()
            val chapterChanged = book.durChapterIndex != durChapterIndex
            book.durChapterIndex = durChapterIndex
            book.durChapterPos = durChapterPos
            if (chapterChanged) {
                appDb.bookChapterDao.getChapter(book.bookUrl, durChapterIndex)?.let {
                    book.durChapterTitle = it.getDisplayTitle(
                        ContentProcessor.get(book.name, book.origin).getTitleReplaceRules()
                    )
                }
            }
            appDb.bookDao.update(book)
            // 自动回传进度（默认关闭，需在 FnReader 面板显式开启；未开启时内部零成本跳过）
            FnReaderAutoSync.scheduleProgressPush(book)
        }
    }

    /**
     * 预下载
     */
    private fun preDownload() {
        if (book?.isLocal == true) return
        if (AppConfig.preDownloadNum < 2) {
            return
        }
        // 只有当前章之后还剩足够多未读章时才预下载；接近书末就不做无谓预取（0=不限制）
        val minRemain = AppConfig.preDownloadMinRemain
        if (minRemain > 0) {
            val remain = (chapterSize - durChapterIndex - 1).coerceAtLeast(0)
            if (remain < minRemain) return
        }
        preDownloadTask?.cancel()
        preDownloadTask = Coroutine.async(executeContext = IO) {
            //预下载
            launch {
                val maxChapterIndex = min(durChapterIndex + AppConfig.preDownloadNum, chapterSize)
                for (i in durChapterIndex.plus(2)..maxChapterIndex) {
                    if (downloadedChapters.contains(i)) continue
                    if ((downloadFailChapters[i] ?: 0) >= 3) continue
                    downloadIndex(i)
                }
            }
            launch {
                val minChapterIndex = durChapterIndex - min(5, AppConfig.preDownloadNum)
                for (i in durChapterIndex.minus(2) downTo minChapterIndex) {
                    if (downloadedChapters.contains(i)) continue
                    if ((downloadFailChapters[i] ?: 0) >= 3) continue
                    downloadIndex(i)
                }
            }
        }
    }

    interface CallBack {
        fun upMenuView()

        fun loadChapterList(book: Book)

        fun upContent(
            relativePosition: Int = 0,
            resetPageOffset: Boolean = true,
            success: (() -> Unit)? = null
        )

        fun pageChanged()

        fun contentLoadFinish()

        fun upPageAnim()

        fun notifyBookChanged()
    }

}
