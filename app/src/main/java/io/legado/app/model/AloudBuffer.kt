package io.legado.app.model

import io.legado.app.constant.EventBus
import io.legado.app.utils.postEvent

/**
 * 朗读音频缓冲快照。
 *
 * 朗读面板标题右侧的缓冲进度位直接读这里的静态字段，事件只负责「叫醒界面」：
 * 合成线程每完成一段就改计数，并按 [POST_INTERVAL] 节流派发一次
 * [EventBus.ALOUD_BUFFER]，避免像「离线缓存进度」那样把主线程刷爆
 * （见 缓存进度ANR修复.md：事件风暴 + 主线程重活 = ANR）。
 *
 * 口径：
 *  - total  本轮需要合成的片段总数（长段落按句切分后的段数）
 *  - ready  已落盘、可直接播放的片段（含静音兜底片段）
 *  - played 本轮已经播完的片段
 *  - failed 合成失败、用静音片段代替的段数（TTS 源坏了就靠它才看得见）
 *
 * 只有 HTTP TTS（[io.legado.app.service.HttpReadAloudService]）会填 total；
 * 系统 TTS 是边合成边播、没有缓冲队列，total 恒为 0，面板显示「播报中」。
 */
object AloudBuffer {

    /** 本轮需要合成的片段总数；0 = 当前引擎不走缓冲（本地 TTS / 未开始） */
    @Volatile
    var total: Int = 0
        private set

    /** 已落盘可直接播放的片段数（含静音兜底片段） */
    @Volatile
    var ready: Int = 0
        private set

    /** 本轮已播完的片段数 */
    @Volatile
    var played: Int = 0
        private set

    /** 合成失败、用静音片段代替的段数 */
    @Volatile
    var failed: Int = 0
        private set

    /** 最近一次失败原因，供面板提示条展示 */
    @Volatile
    var lastError: String? = null
        private set

    /**
     * 失败是否致命：致命 = 连续出错已暂停朗读（提示条要说"已暂停"），
     * 非致命 = 只是这段用静音顶上，朗读还在继续（提示条说"已用静音续播"）。
     */
    @Volatile
    var fatalError: Boolean = false
        private set

    /** 事件最小间隔，墨水屏不需要比这更密 */
    private const val POST_INTERVAL = 300L

    private var lastPostAt = 0L
    private var lastSignature = Int.MIN_VALUE

    private fun signature(): Int {
        var h = total
        h = h * 31 + ready
        h = h * 31 + played
        h = h * 31 + failed
        h = h * 31 + (if (fatalError) 2 else if (lastError == null) 0 else 1)
        return h
    }

    /** 新一轮开始：登记总段数并立即可见 */
    fun start(total: Int) {
        this.total = total
        ready = 0
        played = 0
        failed = 0
        lastError = null
        notify(force = true)
    }

    /** 一段已落盘可播；最后一段就绪时强制派发，避免尾包被节流吃掉 */
    fun readyOne() {
        ready++
        notify(force = total in 1..ready)
    }

    fun playedOne() {
        played++
        notify()
    }

    /** 一段合成失败（静音兜底或致命错误），立即派发让面板马上变成异常态 */
    fun fail(message: String?, fatal: Boolean = false) {
        failed++
        if (!message.isNullOrBlank()) lastError = message
        if (fatal) fatalError = true
        notify(force = true)
    }

    /** 换页 / 换章 / 停止 / 释放：清空本轮快照 */
    fun reset() {
        total = 0
        ready = 0
        played = 0
        failed = 0
        lastError = null
        fatalError = false
        notify(force = true)
    }

    /** 清掉异常标记（用户点了重试） */
    fun clearError() {
        failed = 0
        lastError = null
        fatalError = false
        notify(force = true)
    }

    private fun notify(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val sig = signature()
        if (!force) {
            if (sig == lastSignature) return
            if (now - lastPostAt < POST_INTERVAL) return
        }
        lastSignature = sig
        lastPostAt = now
        postEvent(EventBus.ALOUD_BUFFER, sig)
    }
}
