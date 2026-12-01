package io.legado.app.ui.config

import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.databinding.ActivityFnreaderSyncLogBinding
import io.legado.app.model.FnReaderSyncLog
import io.legado.app.ui.today.EinkRefresh
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * T2 同步记录页：通知被下一轮覆盖后，用户仍能在 App 内回看最近 50 条。
 * 墨水屏版：纸白底、黑白边框、EinkRefresh 瞬时按下反馈，不用 Ripple / 背景图 / 彩色强调。
 */
class FnReaderSyncLogActivity : BaseActivity<ActivityFnreaderSyncLogBinding>(imageBg = false) {

    override val binding by viewBinding(ActivityFnreaderSyncLogBinding::inflate)

    private val ink by lazy { ContextCompat.getColor(this, R.color.today_ink) }
    private val ink2 by lazy { ContextCompat.getColor(this, R.color.today_ink2) }
    private val rule by lazy { ContextCompat.getColor(this, R.color.today_rule) }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        // 清空按钮走墨水屏瞬时反馈，不用 selectableItemBackground 的水波纹
        EinkRefresh.attachTap(binding.tvClear) {
            FnReaderSyncLog.clear()
            render()
        }
        render()
    }

    private fun render() {
        binding.llLogs.removeAllViews()
        val logs = FnReaderSyncLog.all()
        if (logs.isEmpty()) {
            binding.llLogs.addView(TextView(this).apply {
                text = getString(R.string.fnreader_sync_log_empty)
                textSize = 16f
                setTextColor(ink2)
                setPadding(0, dp(24), 0, 0)
            })
            return
        }
        logs.forEachIndexed { index, entry ->
            binding.llLogs.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(12), 0, dp(12))
            }.apply {
                addView(TextView(context).apply {
                    text = "${FnReaderSyncLog.formatTime(entry.at)}　${entry.direction}"
                    textSize = 16f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(ink)
                })
                addView(TextView(context).apply {
                    text = entry.countText()
                    textSize = 16f
                    setTextColor(ink)
                    setPadding(0, dp(4), 0, 0)
                })
                addView(TextView(context).apply {
                    val note = if (entry.note.isNotEmpty()) "　${entry.note}" else ""
                    text = getString(R.string.fnreader_sync_log_duration, entry.durationMs) + note
                    textSize = 16f
                    setTextColor(ink2)
                    setPadding(0, dp(2), 0, 0)
                })
                if (entry.error.isNotEmpty()) {
                    addView(TextView(context).apply {
                        text = getString(R.string.fnreader_sync_log_failed, entry.error)
                        textSize = 16f
                        setTextColor(ink2)
                        setPadding(0, dp(2), 0, 0)
                    })
                }
            })
            if (index != logs.lastIndex) {
                binding.llLogs.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
                    )
                    setBackgroundColor(rule)
                })
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
