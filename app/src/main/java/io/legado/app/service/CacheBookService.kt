package io.legado.app.service

import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseService
import io.legado.app.constant.AppConst
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.constant.IntentAction
import io.legado.app.constant.NotificationId
import io.legado.app.data.appDb
import io.legado.app.help.CacheTaskStore
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.model.CacheBook
import io.legado.app.model.CachePacer
import io.legado.app.model.webBook.WebBook
import io.legado.app.ui.book.cache.CacheActivity
import io.legado.app.utils.activityPendingIntent
import io.legado.app.utils.postEvent
import io.legado.app.utils.servicePendingIntent
import io.legado.app.utils.startService
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import splitties.init.appCtx
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * 缓存书籍服务
 */
class CacheBookService : BaseService() {

    companion object {
        var isRun = false
            private set

        /**
         * 亮屏 / 进程被系统拉起时调用：还有没跑完的缓存任务就重新排队。
         * 服务被系统回收后内存队列会丢，这个兜底保证亮屏后还能接着下。
         */
        fun resumePending(context: Context) {
            if (isRun) return
            val task = CacheTaskStore.load(context) ?: return
            AppLog.put("亮屏续传离线缓存：${task.bookUrl} [${task.start}..${task.end}]")
            context.startService<CacheBookService> {
                action = IntentAction.start
                putExtra("bookUrl", task.bookUrl)
                putExtra("start", task.start)
                putExtra("end", task.end)
            }
        }
    }

    // 缓存并发：走弹窗里可调的缓存线程数（1..AppConfig.MAX_CACHE_THREAD，默认 2）
    // 用 getter 而不是 val，弹窗里改完立刻对新任务生效（池大小仍是创建时的值）
    private val threadCount: Int
        get() = AppConfig.cacheThreadCount
    private var cachePool =
        Executors.newFixedThreadPool(min(threadCount, AppConst.MAX_THREAD)).asCoroutineDispatcher()
    private var downloadJob: Job? = null

    // 锁屏后不被挂起：息屏时 CPU 会 suspend、Wi-Fi 会进省电，请求超时后章节被判失败，
    // 队列啃完任务就"中断"了。缓存期间持 PARTIAL_WAKE_LOCK + 高性能 Wi-Fi 锁。
    private val wakeLock by lazy {
        (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "legado:CacheBookService")
            .apply { setReferenceCounted(false) }
    }
    private val wifiLock by lazy {
        runCatching {
            (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "legado:CacheBookWifi")
                .apply { setReferenceCounted(false) }
        }.getOrNull()
    }

    private fun acquireLocks() {
        runCatching { if (!wakeLock.isHeld) wakeLock.acquire() }
        runCatching { wifiLock?.let { if (!it.isHeld) it.acquire() } }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock.isHeld) wakeLock.release() }
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
    }

    /**
     * 锁状态跟"队列是否还在跑"对齐，每秒由通知定时器调用一次（幂等）。
     *
     * 以前只在下载协程的收尾处放锁，实测出现过队列早就跑空、`legado:CacheBookService`
     * 唤醒锁和 Wi-Fi 锁还挂 4 分钟以上的情况（下载协程被 cancel、服务被 START_STICKY
     * 重新拉起但没有任务等路径都绕过了收尾）。挂在定时器上最迟 1 秒补齐，
     * 待机耗电不会因为一次漏放而持续整晚。
     */
    private fun updateLocks() {
        if (CacheBook.isRun) acquireLocks() else releaseLocks()
    }
    private var notificationContent = appCtx.getString(R.string.service_starting)
    private val notificationBuilder by lazy {
        val builder = NotificationCompat.Builder(this, AppConst.channelIdDownload)
            .setSmallIcon(R.drawable.ic_download)
            .setOngoing(true)
            .setContentTitle(getString(R.string.offline_cache))
            .setContentIntent(activityPendingIntent<CacheActivity>("cacheActivity"))
        builder.addAction(
            R.drawable.ic_stop_black_24dp,
            getString(R.string.cancel),
            servicePendingIntent<CacheBookService>(IntentAction.stop)
        )
        builder.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
    }

    override fun onCreate() {
        super.onCreate()
        isRun = true
        CacheBook.successDownloadSet.clear()
        CacheBook.errorDownloadMap.clear()
        lifecycleScope.launch {
            while (isActive) {
                delay(1000)
                notificationContent = CacheBook.downloadSummary
                upNotification()
                postEvent(EventBus.UP_DOWNLOAD, "")
                // 锁跟队列状态对齐：跑空 / 被 cancel / 空任务拉起，最迟 1 秒内都会放掉
                updateLocks()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            // 进程被系统回收后按 START_STICKY 拉起来，intent 为空：接着上次没跑完的缓存任务
            restoreTask()
        }
        intent?.action?.let { action ->
            when (action) {
                IntentAction.start -> addDownloadData(
                    intent.getStringExtra("bookUrl"),
                    intent.getIntExtra("start", 0),
                    intent.getIntExtra("end", 0),
                    intent.getIntArrayExtra("chapterIndexes")
                )

                IntentAction.remove -> removeDownload(intent.getStringExtra("bookUrl"))
                IntentAction.stop -> stopSelf()
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        isRun = false
        cachePool.close()
        CacheBook.cacheBookMap.forEach { it.value.stop() }
        CacheBook.cacheBookMap.clear()
        CacheBook.successDownloadSet.clear()
        CacheBook.errorDownloadMap.clear()
        CachePacer.reset()
        releaseLocks()
        clearTask()
        super.onDestroy()
        postEvent(EventBus.UP_DOWNLOAD, "")
    }

    // ---------- 断点续传：把没跑完的任务落到独立文件里，进程被杀 / 亮屏后被拉起可以接着跑 ----------

    private fun saveTask(bookUrl: String, start: Int, end: Int) {
        CacheTaskStore.save(appCtx, bookUrl, start, end)
    }

    private fun clearTask() {
        CacheTaskStore.clear(appCtx)
    }

    private fun restoreTask() {
        val task = CacheTaskStore.load(appCtx) ?: return
        AppLog.put("继续上次未完成的缓存任务：${task.bookUrl} [${task.start}..${task.end}]")
        addDownloadData(task.bookUrl, task.start, task.end)
    }

    private fun addDownloadData(
        bookUrl: String?,
        start: Int,
        end: Int,
        chapterIndexes: IntArray? = null
    ) {
        bookUrl ?: return
        execute {
            val cacheBook = CacheBook.getOrCreate(bookUrl) ?: return@execute
            val chapterCount = appDb.bookChapterDao.getChapterCount(bookUrl)
            if (chapterCount == 0) {
                val name = cacheBook.book.name
                WebBook.getChapterListAwait(cacheBook.bookSource, cacheBook.book).onFailure {
                    cacheBook.book.totalChapterNum = 0
                    AppLog.put("《$name》目录为空且加载目录失败\n${it.localizedMessage}", it)
                    appCtx.toastOnUi("《$name》目录为空且加载目录失败\n${it.localizedMessage}")
                }.getOrNull()?.let { toc ->
                    appDb.bookChapterDao.insert(*toc.toTypedArray())
                }
                cacheBook.book.save()
            }
            val end2 = if (end == 0) {
                appDb.bookChapterDao.getChapterCount(bookUrl)
            } else {
                end
            }
            // 排队前先算出哪些章节已经缓存好：已缓存的直接跳过、算作完成，
            // 不再重复塞进队列（重复整本缓存时桌面的分母会因此虚高到一千多章）
            val cachedIndexes = runCatching {
                BookHelp.getCachedChapterIndexes(
                    cacheBook.book,
                    appDb.bookChapterDao.getChapterList(bookUrl)
                )
            }.getOrDefault(HashSet())
            val retryIndexes = chapterIndexes?.filter { it >= 0 }
            if (!retryIndexes.isNullOrEmpty()) {
                // 失败重试：只排这些章节
                cacheBook.addDownload(retryIndexes, cachedIndexes)
                saveTask(bookUrl, retryIndexes.min(), retryIndexes.max())
            } else {
                cacheBook.addDownload(start, end2, cachedIndexes)
                saveTask(bookUrl, start, end2)
            }
            notificationContent = CacheBook.downloadSummary
            upNotification()
            ensureDownload()
        }
    }

    private fun removeDownload(bookUrl: String?) {
        CacheBook.cacheBookMap[bookUrl]?.stop()
        postEvent(EventBus.UP_DOWNLOAD, "")
        if (downloadJob?.isActive != true && CacheBook.isRun) {
            download()
            return
        }
        if (CacheBook.cacheBookMap.isEmpty()) {
            stopSelf()
        }
    }

    /**
     * 队列消费协程。
     *
     * 注意 downloadJob 可能是"已经跑完但字段还在"的 Job：跨轮次复用同一个 Service 实例时，
     * 用 `downloadJob == null` 判断会导致新排的队列没人消化，所以统一用 [ensureDownload]。
     */
    private fun ensureDownload() {
        if (downloadJob?.isActive == true) return
        download()
    }

    private fun download() {
        downloadJob?.cancel()
        downloadJob = lifecycleScope.launch(cachePool) {
            // 缓存期间保持 CPU / Wi-Fi 清醒，息屏也能连续下
            acquireLocks()
            while (isActive) {
                if (!CacheBook.isRun) {
                    releaseLocks()
                    clearTask()
                    CacheBook.stop(this@CacheBookService)
                    return@launch
                }
                CacheBook.cacheBookMap.forEach {
                    val cacheBookModel = it.value
                    while (cacheBookModel.waitCount > 0) {
                        if (CacheBook.onDownloadCount < threadCount) {
                            cacheBookModel.download(this, cachePool)
                        } else {
                            delay(100)
                        }
                    }
                }
            }
        }
    }

    /**
     * 更新通知
     */
    override fun upNotification() {
        notificationBuilder.setContentText(notificationContent)
        val notification = notificationBuilder.build()
        startForeground(NotificationId.CacheBookService, notification)
    }

}