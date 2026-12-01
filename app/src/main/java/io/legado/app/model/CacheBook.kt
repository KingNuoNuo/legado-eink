package io.legado.app.model

import android.content.Context
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.constant.IntentAction
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.exception.ConcurrentException
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.isLocal
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.model.webBook.WebBook
import io.legado.app.service.CacheBookService
import io.legado.app.utils.postEvent

import io.legado.app.utils.startService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay

import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext

object CacheBook {

    val cacheBookMap = ConcurrentHashMap<String, CacheBookModel>()

    @Synchronized
    fun getOrCreate(bookUrl: String): CacheBookModel? {
        val book = appDb.bookDao.getBook(bookUrl) ?: return null
        val bookSource = appDb.bookSourceDao.getBookSource(book.origin) ?: return null
        var cacheBook = cacheBookMap[bookUrl]
        if (cacheBook != null) {
            //存在时更新,书源可能会变化,必须更新
            cacheBook.bookSource = bookSource
            cacheBook.book = book
            return cacheBook
        }
        cacheBook = CacheBookModel(bookSource, book)
        cacheBookMap[bookUrl] = cacheBook
        return cacheBook
    }

    @Synchronized
    fun getOrCreate(bookSource: BookSource, book: Book): CacheBookModel {
        var cacheBook = cacheBookMap[book.bookUrl]
        if (cacheBook != null) {
            //存在时更新,书源可能会变化,必须更新
            cacheBook.bookSource = bookSource
            cacheBook.book = book
            return cacheBook
        }
        cacheBook = CacheBookModel(bookSource, book)
        cacheBookMap[book.bookUrl] = cacheBook
        return cacheBook
    }

    fun start(context: Context, book: Book, start: Int, end: Int) {
        if (!book.isLocal) {
            context.startService<CacheBookService> {
                action = IntentAction.start
                putExtra("bookUrl", book.bookUrl)
                putExtra("start", start)
                putExtra("end", end)
            }
        }
    }

    /** 只重排指定的章节序号（失败重试）；已缓存的会被服务端跳过 */
    fun startIndexes(context: Context, book: Book, indexes: Collection<Int>) {
        if (book.isLocal || indexes.isEmpty()) return
        context.startService<CacheBookService> {
            action = IntentAction.start
            putExtra("bookUrl", book.bookUrl)
            putExtra("chapterIndexes", indexes.toIntArray())
            putExtra("start", indexes.minOrNull() ?: 0)
            putExtra("end", indexes.maxOrNull() ?: 0)
        }
    }

    fun remove(context: Context, bookUrl: String) {
        context.startService<CacheBookService> {
            action = IntentAction.remove
            putExtra("bookUrl", bookUrl)
        }
    }

    fun stop(context: Context) {
        context.startService<CacheBookService> {
            action = IntentAction.stop
        }
    }

    val downloadSummary: String
        get() {
            return "正在下载:${onDownloadCount}|等待中:${waitCount}|失败:${errorDownloadMap.count()}|成功:${successDownloadSet.size}"
        }

    val isRun: Boolean
        get() {
            var isRun = false
            cacheBookMap.forEach {
                isRun = isRun || it.value.isRun()
            }
            return isRun
        }

    private val waitCount: Int
        get() {
            var count = 0
            cacheBookMap.forEach {
                count += it.value.waitCount
            }
            return count
        }

    val onDownloadCount: Int
        get() {
            var count = 0
            cacheBookMap.forEach {
                count += it.value.onDownloadCount
            }
            return count
        }

    val successDownloadSet = linkedSetOf<String>()
    val errorDownloadMap = hashMapOf<String, Int>()

    class CacheBookModel(var bookSource: BookSource, var book: Book) {

        private val waitDownloadSet = linkedSetOf<Int>()
        private val onDownloadSet = linkedSetOf<Int>()
        private var isStopped = false
        private var waitingRetry = false

        // ---- 本轮进度统计（供目录弹窗里的「后台缓存进度」查看） ----
        // 成功/失败用独立计数器，不复用全局的 successDownloadSet / errorDownloadMap：
        // 那两个是跨书混在一起的，且服务重启就清空，弹窗里看不出"这本书这一轮"成了多少。
        @Volatile
        var roundSuccess = 0
            private set

        @Volatile
        var roundFail = 0
            private set

        @Volatile
        var roundPlanned = 0
            private set

        private val roundSuccessIndexes = linkedSetOf<Int>()
        private val roundFailIndexes = linkedSetOf<Int>()

        val roundRemaining: Int
            @Synchronized get() = waitDownloadSet.size + onDownloadSet.size

        val roundFailIndexList: List<Int>
            @Synchronized get() = roundFailIndexes.toList()

        val waitCount: Int
            @Synchronized get() = waitDownloadSet.size

        val onDownloadCount: Int
            @Synchronized get() = onDownloadSet.size

        /** 把本轮状态同步给 CacheStats（内存立即更新，落盘节流） */
        private fun reportStats() {
            // 多次续加区间（用户先后点了几个范围）会让计划数累加，超过全书章数时按全书截断，
            // 否则弹窗里会出现"计划 796 章"这种比目录还大的数
            val planned = maxOf(roundPlanned, roundSuccess + roundFail)
                .let { if (book.totalChapterNum > 0) minOf(it, book.totalChapterNum) else it }
            CacheStats.report(
                bookUrl = book.bookUrl,
                bookName = book.name,
                planned = planned,
                success = roundSuccess,
                fail = roundFail,
                failIndexes = roundFailIndexes.toList()
            )
        }

        /** 章节已经可以离线看（原本就缓存好了 / 刚下完）：记成功 */
        private fun markCached(index: Int) {
            if (roundSuccessIndexes.add(index)) {
                roundSuccess = roundSuccessIndexes.size
                if (roundFailIndexes.remove(index)) {
                    roundFail = roundFailIndexes.size
                }
                reportStats()
            }
        }

        init {
            postEvent(EventBus.UP_DOWNLOAD, book.bookUrl)
        }

        @Synchronized
        fun isRun(): Boolean {
            return waitDownloadSet.size > 0 || onDownloadSet.size > 0
        }

        @Synchronized
        fun isStop(): Boolean {
            return isStopped || (!isRun() && !waitingRetry)
        }

        @Synchronized
        fun stop() {
            waitDownloadSet.clear()
            isStopped = true
            reportStats()
            CacheStats.flush(book.bookUrl)
            postEvent(EventBus.UP_DOWNLOAD, book.bookUrl)
        }

        @Synchronized
        fun addDownload(start: Int, end: Int, cachedIndexes: Set<Int> = emptySet()) {
            addDownload((start..end).toList(), cachedIndexes)
        }

        /**
         * 按明确章节序号排队（顺序不要求连续）。
         * 失败重试用它：只把没下下来的那几十章重新排进队列，而不是整段重来。
         */
        @Synchronized
        fun addDownload(indexes: Collection<Int>, cachedIndexes: Set<Int> = emptySet()) {
            if (indexes.isEmpty()) return
            // 队列本来就是空的 → 这是一轮新任务，计数从 0 开始
            val idleBefore = !isRun() && !waitingRetry
            isStopped = false
            if (idleBefore) {
                roundSuccess = 0
                roundFail = 0
                roundSuccessIndexes.clear()
                roundFailIndexes.clear()
                roundPlanned = indexes.size
            }
            indexes.forEach { i ->
                if (onDownloadSet.contains(i)) return@forEach
                if (cachedIndexes.contains(i)) {
                    // 已经下好的章节不再进队列：既不重复请求站点，也不会把
                    // 桌面首页的分母（已缓存+待下载）撑到"1336/710"这种离谱数字
                    markCached(i)
                    return@forEach
                }
                waitDownloadSet.add(i)
            }
            if (!idleBefore) {
                roundPlanned = maxOf(
                    roundPlanned,
                    roundSuccess + roundFail + waitDownloadSet.size + onDownloadSet.size
                )
            }
            reportStats()
            postEvent(EventBus.UP_DOWNLOAD, book.bookUrl)
        }

        @Synchronized
        private fun onSuccess(chapter: BookChapter) {
            onDownloadSet.remove(chapter.index)
            successDownloadSet.add(chapter.primaryStr())
            errorDownloadMap.remove(chapter.primaryStr())
            markCached(chapter.index)
        }

        @Synchronized
        private fun onPreError(chapter: BookChapter, error: Throwable) {
            waitingRetry = true
            if (error !is ConcurrentException) {
                errorDownloadMap[chapter.primaryStr()] =
                    (errorDownloadMap[chapter.primaryStr()] ?: 0) + 1
            }
            onDownloadSet.remove(chapter.index)
        }

        @Synchronized
        private fun onPostError(chapter: BookChapter, error: Throwable) {
            //重试3次
            if ((errorDownloadMap[chapter.primaryStr()] ?: 0) < 3 && !isStopped) {
                waitDownloadSet.add(chapter.index)
            } else {
                AppLog.put(
                    "下载${book.name}-${chapter.title}失败\n${error.localizedMessage}",
                    error
                )
                // 用户主动终止导致的"没下完"不算章节失败，否则一终止就刷出几百个失败
                if (!isStopped && roundFailIndexes.add(chapter.index)) {
                    roundFail = roundFailIndexes.size
                    if (roundSuccessIndexes.remove(chapter.index)) {
                        roundSuccess = roundSuccessIndexes.size
                    }
                    reportStats()
                }
            }
            waitingRetry = false
        }

        @Synchronized
        private fun onError(chapter: BookChapter, error: Throwable) {
            onPreError(chapter, error)
            onPostError(chapter, error)
        }

        @Synchronized
        private fun onCancel(index: Int) {
            onDownloadSet.remove(index)
            if (!isStopped) waitDownloadSet.add(index)
        }

        @Synchronized
        private fun onFinally() {
            if (waitDownloadSet.isEmpty() && onDownloadSet.isEmpty()) {
                cacheBookMap.remove(book.bookUrl)
                reportStats()
                CacheStats.flush(book.bookUrl)
            }
            postEvent(EventBus.UP_DOWNLOAD, book.bookUrl)
        }

        /**
         * 从待下载列表内取第一条下载
         */
        @Synchronized
        fun download(scope: CoroutineScope, context: CoroutineContext) {
            postEvent(EventBus.UP_DOWNLOAD, book.bookUrl)
            val chapterIndex = waitDownloadSet.firstOrNull()
            if (chapterIndex == null) {
                if (onDownloadSet.isEmpty()) {
                    cacheBookMap.remove(book.bookUrl)
                    reportStats()
                    CacheStats.flush(book.bookUrl)
                }
                return
            }
            if (onDownloadSet.contains(chapterIndex)) {
                waitDownloadSet.remove(chapterIndex)
                return
            }
            val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, chapterIndex) ?: let {
                waitDownloadSet.remove(chapterIndex)
                return
            }
            if (chapter.isVolume) {
                // 分卷标题没有正文，本来就不需要下载；算作"已就绪"，
                // 否则「成功 x / 计划 y」会永远差那么几章
                markCached(chapterIndex)
                /** 修正下载计数 */
                postEvent(EventBus.SAVE_CONTENT, Pair(book, chapter))
                waitDownloadSet.remove(chapterIndex)
                return
            }
            if (BookHelp.hasImageContent(book, chapter)) {
                // 正文在、图片也在：这一章本来就是完整的，直接算"已就绪"。
                // 老代码在这里静默跳过，导致重复缓存整本时进度一直是 0，
                // 弹窗里看不出到底成了多少章。
                markCached(chapter.index)
                waitDownloadSet.remove(chapterIndex)
                return
            }
            waitDownloadSet.remove(chapterIndex)
            onDownloadSet.add(chapterIndex)
            if (BookHelp.hasContent(book, chapter)) {
                Coroutine.async(executeContext = context) {
                    BookHelp.getContent(book, chapter)?.let {
                        BookHelp.saveImages(bookSource, book, chapter, it)
                    }
                }.onSuccess {
                    onSuccess(chapter)
                }.onError {
                    onPreError(chapter, it)
                    //出现错误等待一秒后重新加入待下载列表
                    delay(1000)
                    onPostError(chapter, it)
                }.onCancel {
                    onCancel(chapterIndex)
                }.onFinally {
                    onFinally()
                }
                return
            }
            Coroutine.async(scope, executeContext = context) {
                // 按书源限速：站点对单 IP 限流时（429），并发越高失败越多
                CachePacer.await(book.origin)
                WebBook.getContentAwait(bookSource, book, chapter)
            }.onSuccess { content ->
                onSuccess(chapter)
                downloadFinish(chapter, content)
            }.onError {
                onPreError(chapter, it)
                //出现错误等待一秒后重新加入待下载列表
                delay(1000)
                onPostError(chapter, it)
                downloadFinish(chapter, "获取正文失败\n${it.localizedMessage}")
            }.onCancel {
                onCancel(chapterIndex)
            }.onFinally {
                onFinally()
            }
        }

        @Synchronized
        fun download(
            scope: CoroutineScope,
            chapter: BookChapter,
            resetPageOffset: Boolean = false
        ) {
            if (onDownloadSet.contains(chapter.index)) {
                return
            }
            postEvent(EventBus.UP_DOWNLOAD, book.bookUrl)
            onDownloadSet.add(chapter.index)
            waitDownloadSet.remove(chapter.index)
            Coroutine.async(scope, executeContext = IO) {
                // 阅读时的预下载/单章补下载也要过限速闸门，否则一样会把站点打成 429
                CachePacer.await(book.origin)
                WebBook.getContentAwait(bookSource, book, chapter)
            }
                .onSuccess { content ->
                    onSuccess(chapter)
                    ReadBook.downloadedChapters.add(chapter.index)
                    ReadBook.downloadFailChapters.remove(chapter.index)
                    downloadFinish(chapter, content, resetPageOffset)
                }.onError {
                    onError(chapter, it)
                    ReadBook.downloadFailChapters[chapter.index] =
                        (ReadBook.downloadFailChapters[chapter.index] ?: 0) + 1
                    downloadFinish(chapter, "获取正文失败\n${it.localizedMessage}", resetPageOffset)
                }.onCancel {
                    onCancel(chapter.index)
                }.onFinally {
                    postEvent(EventBus.UP_DOWNLOAD, book.bookUrl)
                }
        }

        private fun downloadFinish(
            chapter: BookChapter,
            content: String,
            resetPageOffset: Boolean = false
        ) {
            if (ReadBook.book?.bookUrl == book.bookUrl) {
                ReadBook.contentLoadFinish(
                    book, chapter, content,
                    resetPageOffset = resetPageOffset,
                )
            }
        }

    }

}