package io.legado.app.model

import io.legado.app.help.config.AppConfig
import kotlinx.coroutines.delay

/**
 * 离线缓存的请求节流：同一书源两次请求之间至少间隔 [AppConfig.cacheIntervalMs] 毫秒。
 *
 * 不少站点对单 IP 做速率限制（书海阁 book.washai.net 实测就是这样），超速直接回
 * HTTP 429「请求过于频繁」，正文规则自然解析不到内容 → ContentEmptyException「内容为空」。
 * 原来缓存池按 9 线程满速跑，一本 700 章的书有 400 多章都是这么挂的；隔一会儿手动点开单章
 * 反而正常，就是因为手动只有一路请求。
 *
 * 这里按书源串行化发号：线程数只影响解析/落盘的并行度，压不住站点，真正限速靠这个闸门。
 */
object CachePacer {

    private val nextAllowedAt = HashMap<String, Long>()

    /**
     * 取一个发号，必要时挂起等待。sourceKey 用书源地址（book.origin）。
     */
    suspend fun await(sourceKey: String) {
        val interval = AppConfig.cacheIntervalMs.toLong()
        if (interval <= 0) return
        val now = System.currentTimeMillis()
        val slot: Long
        synchronized(nextAllowedAt) {
            val next = nextAllowedAt[sourceKey] ?: now
            slot = if (next > now) next else now
            nextAllowedAt[sourceKey] = slot + interval
        }
        val wait = slot - System.currentTimeMillis()
        if (wait > 0) delay(wait)
    }

    /** 缓存任务结束时重置，避免上一次的排号拖慢下一次 */
    fun reset() {
        synchronized(nextAllowedAt) { nextAllowedAt.clear() }
    }
}
