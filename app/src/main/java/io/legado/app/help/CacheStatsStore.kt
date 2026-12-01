package io.legado.app.help

import android.content.Context
import io.legado.app.constant.AppLog
import java.io.File

/**
 * 离线缓存「进度历史」的持久化。
 *
 * 为什么单独落一个文件而不是 SharedPreferences：和 [CacheTaskStore] 同因——
 * SharedPreferences 的 apply() 是异步的，进程被回收时正写一半会把 xml 写坏。
 * 这里最坏只丢一条统计，不波及任何设置。
 *
 * 存的是"每本书最后一次缓存的结果"，供目录弹窗里的「后台缓存进度」查看与清空。
 * 格式：bookUrl\u0001bookName\u0001success\u0001fail\u0001planned\u0001failIndexes\u0001updateTime
 * 一行一本，用 \u0001 分隔（书名/URL 里不会出现这个字符，比 tab 安全）。
 */
object CacheStatsStore {

    private const val FILE_NAME = "cache_stats.txt"
    private const val SEP = '\u0001'
    private const val MAX_BOOKS = 30
    private const val MAX_FAIL_INDEXES = 60

    data class Record(
        val bookUrl: String,
        val bookName: String,
        val success: Int,
        val fail: Int,
        val planned: Int,
        val failIndexes: List<Int>,
        val updateTime: Long
    )

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    @Synchronized
    fun loadAll(context: Context): LinkedHashMap<String, Record> {
        val result = LinkedHashMap<String, Record>()
        runCatching {
            val f = file(context)
            if (!f.exists()) return result
            f.readLines().forEach { line ->
                parse(line)?.let { result[it.bookUrl] = it }
            }
        }.onFailure {
            AppLog.put("读取离线缓存进度历史失败：${it.localizedMessage}", it)
        }
        return result
    }

    @Synchronized
    fun load(context: Context, bookUrl: String): Record? {
        return loadAll(context)[bookUrl]
    }

    /**
     * 写入一本书的记录。内部会对失败章节序号做去重与截断，并按更新时间保留最近 [MAX_BOOKS] 本。
     */
    @Synchronized
    fun save(context: Context, record: Record) {
        runCatching {
            val all = loadAll(context)
            all[record.bookUrl] = record.copy(
                bookName = record.bookName.replace(SEP, ' '),
                failIndexes = record.failIndexes.distinct().take(MAX_FAIL_INDEXES)
            )
            val trimmed = if (all.size <= MAX_BOOKS) {
                all
            } else {
                LinkedHashMap(
                    all.entries.sortedByDescending { it.value.updateTime }
                        .take(MAX_BOOKS)
                        .associateBy({ it.key }, { it.value })
                        .toMap()
                )
            }
            write(context, trimmed)
        }.onFailure {
            AppLog.put("保存离线缓存进度历史失败：${it.localizedMessage}", it)
        }
    }

    @Synchronized
    fun remove(context: Context, bookUrl: String) {
        runCatching {
            val all = loadAll(context)
            if (all.remove(bookUrl) != null) {
                if (all.isEmpty()) {
                    file(context).delete()
                } else {
                    write(context, all)
                }
            }
        }.onFailure {
            AppLog.put("清空离线缓存进度历史失败：${it.localizedMessage}", it)
        }
    }

    @Synchronized
    fun clearAll(context: Context) {
        runCatching { file(context).delete() }
    }

    private fun write(context: Context, all: Map<String, Record>) {
        val text = buildString {
            all.values.forEach { r ->
                append(r.bookUrl).append(SEP)
                append(r.bookName).append(SEP)
                append(r.success).append(SEP)
                append(r.fail).append(SEP)
                append(r.planned).append(SEP)
                append(r.failIndexes.joinToString(",")).append(SEP)
                append(r.updateTime).append('\n')
            }
        }
        val tmp = File(context.filesDir, "$FILE_NAME.tmp")
        tmp.writeText(text)
        val target = file(context)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }

    private fun parse(line: String): Record? {
        if (line.isBlank()) return null
        val p = line.split(SEP)
        if (p.size < 7) return null
        val bookUrl = p[0]
        if (bookUrl.isEmpty()) return null
        return Record(
            bookUrl = bookUrl,
            bookName = p[1],
            success = p[2].toIntOrNull() ?: 0,
            fail = p[3].toIntOrNull() ?: 0,
            planned = p[4].toIntOrNull() ?: 0,
            failIndexes = p[5].split(",").mapNotNull { it.trim().toIntOrNull() },
            updateTime = p[6].toLongOrNull() ?: 0L
        )
    }
}
