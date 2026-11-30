package io.legado.app.ui.book.search

import androidx.lifecycle.MutableLiveData
import io.legado.app.constant.AppLog
import io.legado.app.model.Debug
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale

/**
 * 搜索过程采集：
 *  - [SearchProcessStore] 按书源聚合搜索全过程，供搜索页内嵌面板实时展示；
 *  - [AppLogMirror] 把所有 Debug.log 镜像进 AppLog，修复下拉菜单「日志」为空。
 *
 * 数据来自两处：
 *  1) SearchModel 在关键节点主动调用 begin/onSourceStart/onSourceResult/onSourceError/end；
 *  2) Debug 多播监听补充分阶段的原始解析日志（响应、列表大小、各字段等）。
 */
object SearchProcessStore : Debug.LogListener {

    /** 单个书源的完整过程 */
    data class SourceProcess(
        val url: String,
        val name: String,
        var stage: String = "等待",
        var costMs: Long = 0L,
        var count: Int = -1,
        var isFinal: Boolean = false,
        val lines: MutableList<String> = mutableListOf()
    ) {
        val statusText: String
            get() = when (stage) {
                "超时" -> "超时"
                "失败" -> "失败"
                "无结果" -> "无结果"
                "完成" -> "完成 $count 条"
                else -> stage
            }
    }

    private val fmt = SimpleDateFormat("mm:ss.SSS", Locale.getDefault())
    private val map = LinkedHashMap<String, SourceProcess>()
    private var searchStartMs = 0L

    /** 相对本次搜索开始的耗时戳 */
    private fun stamp(): String = fmt.format(Date(System.currentTimeMillis() - searchStartMs))

    /** 过程快照，供 UI observe */
    val processesLiveData = MutableLiveData<List<SourceProcess>>(emptyList())

    fun begin(keyword: String) {
        synchronized(this) {
            map.clear()
            searchStartMs = System.currentTimeMillis()
        }
        post()
    }

    /** 搜索开始时一次性登记所有书源，先显示「等待」 */
    fun prepare(sources: List<Pair<String, String>>) {
        synchronized(this) {
            sources.forEach { (url, name) ->
                map.getOrPut(url) { SourceProcess(url, name) }
            }
        }
        post()
    }

    fun onSourceStart(url: String, name: String) {
        synchronized(this) {
            val p = map.getOrPut(url) { SourceProcess(url, name) }
            p.stage = "请求中"
            p.isFinal = false
            p.lines.add("${stamp()} → 发起请求")
        }
        post()
    }

    fun onSourceResult(url: String, name: String, count: Int) {
        synchronized(this) {
            val p = map.getOrPut(url) { SourceProcess(url, name) }
            p.count = count
            p.stage = if (count > 0) "完成" else "无结果"
            p.isFinal = true
            p.costMs = System.currentTimeMillis() - searchStartMs
            p.lines.add("${stamp()} ← 解析 $count 条${if (count > 0) " ✓" else " —"}")
        }
        post()
    }

    fun onSourceError(url: String, name: String, message: String) {
        synchronized(this) {
            val p = map.getOrPut(url) { SourceProcess(url, name) }
            val timeout = message.contains("timeout", true)
                || message.contains("timed out", true)
                || message.contains("超时")
            p.stage = if (timeout) "超时" else "失败"
            p.isFinal = true
            p.costMs = System.currentTimeMillis() - searchStartMs
            p.lines.add("${stamp()} ! ${if (timeout) "超时" else "失败"}: ${message.take(80)}")
        }
        post()
    }

    fun end() {
        synchronized(this) {
            map.values.filter { !it.isFinal }.forEach {
                it.stage = "已停止"
                it.isFinal = true
                it.costMs = System.currentTimeMillis() - searchStartMs
            }
        }
        post()
    }

    /** 来自 Debug 多播：把关键阶段行写进对应书源 */
    override fun onLog(sourceUrl: String?, state: Int, msg: String, print: Boolean) {
        if (sourceUrl.isNullOrBlank() || msg.isBlank()) return
        //跳过整页 HTML（state 10=搜索页 20=详情 30=目录 40=正文），只记短日志行
        if (state in 10..40) return
        val line = msg.trim()
        if (line.length > 160) return
        synchronized(this) {
            val p = map[sourceUrl] ?: return
            //只保留关键节点，避免「┌获取书名/作者/简介」等重复行刷屏
            when {
                line.startsWith("≡获取成功") -> {
                    p.stage = "已响应"
                    p.lines.add("${stamp()} ${line}")
                }
                line.startsWith("└列表大小") || line.startsWith("◇章节总数") -> {
                    p.lines.add("${stamp()} ${line}")
                }
                line.startsWith("︽搜索页解析完成") || line.startsWith("⇒") -> {
                    p.lines.add("${stamp()} ${line}")
                }
            }
        }
        post()
    }

    private fun post() {
        val snapshot = synchronized(this) { map.values.map { it.copy(lines = it.lines.toMutableList()) } }
        processesLiveData.postValue(snapshot)
    }

    fun snapshot(): List<SourceProcess> =
        synchronized(this) { map.values.map { it.copy(lines = it.lines.toMutableList()) } }
}

/**
 * 全局 Debug.log → AppLog 镜像。
 * 在 App.onCreate 注册一次，之后所有书源解析日志都会进入 AppLog.logs，
 * 下拉菜单「日志」不再为空，且搜索过程与日志共用同一份数据。
 */
object AppLogMirror : Debug.LogListener {
    override fun onLog(sourceUrl: String?, state: Int, msg: String, print: Boolean) {
        if (msg.isBlank()) return
        //整页 HTML 不入日志，避免刷屏
        if (state in 10..40) return
        val line = msg.trim()
        if (line.length > 300) return
        val head = if (sourceUrl.isNullOrBlank()) "" else "[${sourceUrl.substringAfterLast('/')}] "
        AppLog.put(head + line)
    }
}
