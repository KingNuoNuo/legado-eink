package io.legado.app.ui.book.cache

import android.os.Handler
import android.os.Looper
import android.widget.TextView
import androidx.core.view.isVisible
import io.legado.app.R
import io.legado.app.data.entities.Book
import io.legado.app.databinding.DialogDownloadChoiceBinding
import io.legado.app.help.CacheTaskStore
import io.legado.app.help.config.AppConfig
import io.legado.app.model.CacheBook
import io.legado.app.model.CacheStats
import io.legado.app.utils.toastOnUi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 目录/阅读页「离线缓存」弹窗里的后台缓存进度面板。
 *
 * 显示：是否在下载 + 剩余章数、成功/计划/失败数、失败章节号、记录时间。
 * 操作（同一排四个按钮，圆角矩形描边）：
 *  - 开始缓存：按上面填的区间/线程数/间隔排队
 *  - 失败重试：只把上一轮失败的章节重新排队
 *  - 清空历史：只删进度记录，不打断正在跑的任务
 *  - 终止下载：停任务并清续传标记
 * 弹窗本身没有「是/否」，返回键或点弹窗外区域退出。
 *
 * 墨水屏约束：
 * - 只刷新文本，不重设背景/尺寸，避免触发整块重绘；
 * - 文本没变化就不 setText（否则每秒一次 layout + 刷屏，会明显闪）；
 * - 刷新间隔 1s，和 CacheBookService 的通知节拍一致，不做高频轮询。
 */
class CacheProgressPanel(
    private val binding: DialogDownloadChoiceBinding,
    private val book: Book
) {

    companion object {
        private const val REFRESH_GAP = 1000L
        private const val MAX_FAIL_SHOW = 8
        private const val SEPARATOR = "、"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    private val bookUrl: String get() = book.bookUrl

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, REFRESH_GAP)
        }
    }

    private val context get() = binding.root.context

    fun start() {
        binding.btnCacheStart.setOnClickListener { startCache() }
        binding.btnCacheRetry.setOnClickListener { retryFailed() }
        binding.btnCacheClear.setOnClickListener { clearHistory() }
        binding.btnCacheStop.setOnClickListener { stopTask() }
        // 输入框默认值：区间按全书、线程数/间隔按上次设置
        if (binding.editStart.text.isNullOrBlank()) binding.editStart.setText("1")
        if (binding.editEnd.text.isNullOrBlank()) {
            binding.editEnd.setText(book.totalChapterNum.toString())
        }
        if (binding.editCacheThread.text.isNullOrBlank()) {
            binding.editCacheThread.setText(AppConfig.cacheThreadCount.toString())
        }
        if (binding.editCacheInterval.text.isNullOrBlank()) {
            binding.editCacheInterval.setText(AppConfig.cacheIntervalMs.toString())
        }
        refresh()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, REFRESH_GAP)
    }

    fun release() {
        handler.removeCallbacks(ticker)
    }

    fun refresh() {
        val model = CacheBook.cacheBookMap[bookUrl]
        val running = model?.isRun() == true
        val record = CacheStats.record(bookUrl)

        val success = model?.roundSuccess ?: record?.success ?: 0
        val fail = model?.roundFail ?: record?.fail ?: 0
        val planned = model?.roundPlanned ?: record?.planned ?: 0
        val hasData = model != null || record != null
        val failIndexes = model?.roundFailIndexList ?: record?.failIndexes.orEmpty()

        setText(
            binding.tvCacheStatus,
            if (running && model != null) {
                context.getString(R.string.cache_progress_running, model.roundRemaining)
            } else {
                context.getString(R.string.cache_progress_idle)
            }
        )

        setText(
            binding.tvCacheCount,
            if (!hasData) {
                context.getString(R.string.cache_progress_none)
            } else {
                context.getString(R.string.cache_progress_count, success, planned, fail)
            }
        )

        if (failIndexes.isEmpty()) {
            setText(binding.tvCacheFail, null)
        } else {
            val shown = failIndexes.take(MAX_FAIL_SHOW)
                .joinToString(SEPARATOR) { (it + 1).toString() }
            val more = if (failIndexes.size > MAX_FAIL_SHOW) "…" else ""
            setText(
                binding.tvCacheFail,
                context.getString(R.string.cache_progress_fails, shown + more)
            )
        }

        // 时间只在这本书没有在跑的时候显示，避免和实时数字混在一起看不清
        val updateTime = record?.updateTime ?: 0L
        if (!running && updateTime > 0) {
            setText(
                binding.tvCacheTime,
                context.getString(
                    R.string.cache_progress_time,
                    timeFormat.format(Date(updateTime))
                )
            )
        } else {
            setText(binding.tvCacheTime, null)
        }

        setActionEnabled(binding.btnCacheStart, book.totalChapterNum > 0)
        setActionEnabled(binding.btnCacheRetry, failIndexes.isNotEmpty())
        setActionEnabled(binding.btnCacheClear, hasData)
        setActionEnabled(binding.btnCacheStop, running)
    }

    /** 开始缓存：读区间/线程数/间隔，越界由 AppConfig 的 setter 截断 */
    private fun startCache() {
        val start = binding.editStart.text?.toString()?.toIntOrNull() ?: 1
        val end = binding.editEnd.text?.toString()?.toIntOrNull() ?: book.totalChapterNum
        if (end < start) {
            context.toastOnUi(R.string.cache_range_invalid)
            return
        }
        binding.editCacheThread.text?.toString()?.toIntOrNull()?.let {
            AppConfig.cacheThreadCount = it
        }
        binding.editCacheInterval.text?.toString()?.toIntOrNull()?.let {
            AppConfig.cacheIntervalMs = it
        }
        CacheBook.start(context, book, start - 1, end - 1)
        refresh()
    }

    /** 失败重试：只重排上一轮失败的章节（已在缓存目录里的会被服务端再跳过一遍） */
    private fun retryFailed() {
        val indexes = CacheBook.cacheBookMap[bookUrl]?.roundFailIndexList
            ?: CacheStats.record(bookUrl)?.failIndexes.orEmpty()
        if (indexes.isEmpty()) {
            context.toastOnUi(R.string.cache_progress_retry_none)
            return
        }
        CacheBook.startIndexes(context, book, indexes)
        context.toastOnUi(context.getString(R.string.cache_progress_retry_done, indexes.size))
        refresh()
    }

    /** 清空历史：只删掉这本书的进度记录，不打断正在跑的任务（跑着的会马上把实时值写回来） */
    private fun clearHistory() {
        CacheStats.clearHistory(context, bookUrl)
        context.toastOnUi(R.string.cache_progress_cleared)
        refresh()
    }

    /** 终止：走服务正常的 remove 路径，队列清空后服务自动 stopSelf 并释放唤醒锁 */
    private fun stopTask() {
        if (CacheBook.cacheBookMap[bookUrl] == null) {
            context.toastOnUi(R.string.cache_progress_stop_none)
            return
        }
        CacheBook.remove(context, bookUrl)
        // 顺手把续传标记清掉，否则亮屏时会被 ScreenWifiReceiver 又拉起来
        val task = CacheTaskStore.load(context)
        if (task == null || task.bookUrl == bookUrl) {
            CacheTaskStore.clear(context)
        }
        context.toastOnUi(R.string.cache_progress_stopped)
        refresh()
    }

    private fun setText(tv: TextView, text: CharSequence?) {
        if (text == null) {
            if (tv.isVisible) tv.isVisible = false
            return
        }
        if (!tv.isVisible) tv.isVisible = true
        if (tv.text?.toString() != text.toString()) {
            tv.text = text
        }
    }

    private fun setActionEnabled(tv: TextView, enabled: Boolean) {
        if (tv.isEnabled == enabled) return
        tv.isEnabled = enabled
        tv.alpha = if (enabled) 1f else 0.35f
    }
}
