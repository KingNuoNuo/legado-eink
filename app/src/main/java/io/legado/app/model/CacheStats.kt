package io.legado.app.model

import android.content.Context
import io.legado.app.help.CacheStatsStore
import splitties.init.appCtx
import java.util.concurrent.ConcurrentHashMap

/**
 * 离线缓存进度统计（供目录弹窗里的「后台缓存进度」查看）。
 *
 * 为什么不用 CacheBook 里现成的 successDownloadSet / errorDownloadMap：
 * 1. 那两个是全局的（key 是"书名+章节名"），分不出是哪本书；
 * 2. 服务 onCreate / onDestroy 时会整体清空，进程一死进度就归零，
 *    用户点开弹窗只能看到 0，看不出上一轮到底成了多少、挂了多少。
 *
 * 这里按书统计，并节流落盘到 [CacheStatsStore]，进程被回收也能看到上一轮结果。
 */
object CacheStats {

    /** 写盘节流间隔：章节终态可能很密集，没必要每次都落盘 */
    private const val SAVE_GAP = 3000L

    private val memory = ConcurrentHashMap<String, CacheStatsStore.Record>()

    @Volatile
    private var loaded = false

    @Volatile
    private var lastSaveTime = 0L

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        runCatching {
            CacheStatsStore.loadAll(appCtx).forEach { (k, v) -> memory[k] = v }
        }
    }

    /** 取一本书的进度记录：优先内存（更新中），其次落盘的历史 */
    fun record(bookUrl: String): CacheStatsStore.Record? {
        ensureLoaded()
        memory[bookUrl]?.let { return it }
        return runCatching { CacheStatsStore.load(appCtx, bookUrl) }
            .getOrNull()
            ?.also { memory[bookUrl] = it }
    }

    /**
     * 章节走到终态（成功 / 重试用尽失败）时调用。
     * 内存立刻更新，落盘按 [SAVE_GAP] 节流，避免高频文件 IO。
     */
    @Synchronized
    fun report(
        bookUrl: String,
        bookName: String,
        planned: Int,
        success: Int,
        fail: Int,
        failIndexes: Collection<Int>
    ) {
        ensureLoaded()
        val record = CacheStatsStore.Record(
            bookUrl = bookUrl,
            bookName = bookName,
            success = success,
            fail = fail,
            planned = planned,
            failIndexes = failIndexes.toList(),
            updateTime = System.currentTimeMillis()
        )
        memory[bookUrl] = record
        val now = System.currentTimeMillis()
        if (now - lastSaveTime >= SAVE_GAP) {
            lastSaveTime = now
            CacheStatsStore.save(appCtx, record)
        }
    }

    /** 任务结束 / 用户终止时强制落盘，保证刚跑完的最后一笔不丢 */
    fun flush(bookUrl: String) {
        ensureLoaded()
        memory[bookUrl]?.let { CacheStatsStore.save(appCtx, it) }
    }

    /** 清空一本书的历史记录（正在跑的任务不受影响，下一章成功会重新写回实时值） */
    fun clearHistory(context: Context, bookUrl: String) {
        ensureLoaded()
        memory.remove(bookUrl)
        CacheStatsStore.remove(context, bookUrl)
    }

    fun clearAll(context: Context) {
        ensureLoaded()
        memory.clear()
        CacheStatsStore.clearAll(context)
    }
}
