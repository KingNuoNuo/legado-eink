package io.legado.app.help

import android.content.Context
import io.legado.app.constant.AppLog
import java.io.File

/**
 * 离线缓存「待完成任务」的持久化。
 *
 * 为什么不用 SharedPreferences：SharedPreferences 的 apply() 是异步落盘，进程被系统回收
 * 时正在写一半会把 xml 写坏（实测 kill -9 后整个偏好文件被重置成默认值），
 * 续传标记跟着一起丢。这里改成独立文件 + 写临时文件再 rename，最坏也是丢一次续传机会，
 * 不会波及其它设置。
 */
object CacheTaskStore {

    private const val FILE_NAME = "cache_task.txt"

    data class Task(val bookUrl: String, val start: Int, val end: Int)

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    fun save(context: Context, bookUrl: String, start: Int, end: Int) {
        runCatching {
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            tmp.writeText("$bookUrl\n$start\n$end")
            val target = file(context)
            if (!tmp.renameTo(target)) {
                target.writeText("$bookUrl\n$start\n$end")
                tmp.delete()
            }
        }.onFailure {
            AppLog.put("保存离线缓存续传标记失败：${it.localizedMessage}", it)
        }
    }

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }

    fun load(context: Context): Task? = runCatching {
        val f = file(context)
        if (!f.exists()) return null
        val lines = f.readLines()
        if (lines.size < 3) return null
        val bookUrl = lines[0].trim()
        val start = lines[1].trim().toIntOrNull() ?: return null
        val end = lines[2].trim().toIntOrNull() ?: return null
        if (bookUrl.isEmpty()) null else Task(bookUrl, start, end)
    }.getOrNull()
}
