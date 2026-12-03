package io.legado.app.ui.today

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.legado.app.base.AppContextWrapper
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.databinding.ActivityAppDrawerBinding
import io.legado.app.databinding.ItemShortcutBinding
import io.legado.app.databinding.ItemWeekBarBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.observeEvent
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * 左滑面板：上下分区同屏，不设顶栏/底栏。
 *  - 上半：阅读记录四卡（今日/本月/累计/总字数）+ 七日柱状图，常驻。
 *  - 下半：应用快捷方式 2×3，默认空，去设置里添加；点击拉起目标 APP。
 * 两区之间硬分区线，各自独立刷新。
 *
 * 数据：今日/本月/七日来自 readRecordDay 表（升级后按天累计）；
 * 累计沿用 readRecord.allTime（保留历史）；总字数为各书 Book.wordCount 解析求和的近似值。
 */
class AppDrawerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAppDrawerBinding

    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
    private val monthFormat = SimpleDateFormat("yyyy-MM", Locale.CHINA)

    /** 右边缘左滑返回桌面 */
    private val swipeBack by lazy { SwipeBackToHome(this) }
    private val weekBarBindings = ArrayList<ItemWeekBarBinding>(7)
    private var lastShortcutKey: String? = null

    companion object {
        private const val KEY_FULLSCREEN = "todayFullscreen"
        private val WORD_NUM_REGEX = Regex("[\\d.]+")
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (swipeBack.onTouchEvent(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppContextWrapper.wrapHome(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppDrawerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        overridePendingTransition(0, 0)
        applyFullscreen()

        // 「+」圆圈与「去设置」按钮都进入快捷方式设置
        EinkRefresh.attachTap(binding.btnPlus) { openShortcutManager() }
        EinkRefresh.attachTap(binding.btnGoSetting) { openShortcutManager() }

        observeEvent<String>(EventBus.RECREATE) { recreate() }
    }

    override fun onResume() {
        super.onResume()
        applyFullscreen()
        // 从设置页添加/删除快捷方式返回后，仅在配置变化时重新渲染
        renderShortcuts()
        renderStats()
    }

    private fun applyFullscreen() {
        if (getPrefBoolean(KEY_FULLSCREEN, false)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
    }

    // ---------------- 上半：阅读记录 ----------------

    private fun renderStats() {
        lifecycleScope.launch {
            val now = System.currentTimeMillis()
            val today = dayFormat.format(java.util.Date(now))
            val month = monthFormat.format(java.util.Date(now))
            val cal = Calendar.getInstance()
            val weekStart = Calendar.getInstance().apply {
                add(Calendar.DAY_OF_YEAR, -6)
            }
            val start = dayFormat.format(weekStart.time)
            val end = dayFormat.format(cal.time)

            val data = withContext(IO) {
                val todayMs = runCatching { appDb.readRecordDayDao.sumByDate(today) }.getOrDefault(0)
                val monthMs = runCatching { appDb.readRecordDayDao.sumByMonth(month) }.getOrDefault(0)
                val totalMs = runCatching { appDb.readRecordDao.allTime }.getOrDefault(0)
                val range = runCatching { appDb.readRecordDayDao.sumRange(start, end) }
                    .getOrDefault(emptyList())
                val words = runCatching { sumAllWords() }.getOrDefault(0L)
                Stats(todayMs, monthMs, totalMs, words, range.associate { it.date to it.total })
            }

            binding.tvToday.text = formatDuration(data.todayMs)
            binding.tvMonth.text = formatDuration(data.monthMs)
            binding.tvTotal.text = formatDuration(data.totalMs)
            binding.tvWords.text = formatWords(data.words)
            renderWeekBars(data)
        }
    }

    private data class Stats(
        val todayMs: Long,
        val monthMs: Long,
        val totalMs: Long,
        val words: Long,
        val byDate: Map<String, Long>
    )

    /** 各书 Book.wordCount（如"120万字"）解析求和，作为总字数近似值。 */
    private fun sumAllWords(): Long {
        var total = 0L
        appDb.bookDao.allWordCounts.forEach { wordCount ->
            total += parseWordCount(wordCount)
        }
        return total
    }

    private fun parseWordCount(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val t = text.replace(",", "").trim()
        val num = WORD_NUM_REGEX.find(t)?.value?.toFloatOrNull() ?: return 0L
        return when {
            t.contains("万") -> (num * 10000).toLong()
            t.contains("亿") -> (num * 100000000).toLong()
            t.contains("千") -> (num * 1000).toLong()
            else -> num.toLong()
        }
    }

    private fun renderWeekBars(data: Stats) {
        if (weekBarBindings.isEmpty()) {
            binding.weekBars.removeAllViews()
            repeat(7) {
                val bar = ItemWeekBarBinding.inflate(layoutInflater, binding.weekBars, false)
                weekBarBindings.add(bar)
                binding.weekBars.addView(bar.root)
            }
        }
        val cal = Calendar.getInstance()
        val labels = arrayOf("一", "二", "三", "四", "五", "六", "日")
        // 让周一为一周起点：Calendar 的 DAY_OF_WEEK 周日=1
        val dow = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7 // 周一=0 ... 周日=6
        cal.add(Calendar.DAY_OF_YEAR, -dow)
        //满格刻度 = 24 小时：52dp 柱高按 24h 平分，2 分钟仅占 0.14%，不再撑满。
        val fullScale = 24L * 60 * 60 * 1000

        repeat(7) { i ->
            val date = dayFormat.format(cal.time)
            val ms = data.byDate[date] ?: 0L
            val bar = weekBarBindings[i]
            bar.tvDay.text = labels[i]
            bar.tvVal.text = formatHours(ms)
            val ratio = (ms.toFloat() / fullScale).coerceIn(0f, 1f)
            val p = bar.vFill.layoutParams
            //52dp × (当天/24h)；有数据但极短时保底 2dp，避免墨水屏上完全看不见
            val hDp = if (ms > 0) maxOf(2f, 52f * ratio) else 0f
            val newH = (hDp * resources.displayMetrics.density + 0.5f).toInt()
            if (p.height != newH) {
                p.height = newH
                bar.vFill.layoutParams = p
            }
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
    }

    // ---------------- 下半：应用快捷方式 ----------------

    private fun renderShortcuts() {
        val packages = AppConfig.shortcutPackages
        val shortcutKey = packages.joinToString("\n")
        if (shortcutKey == lastShortcutKey) return
        lastShortcutKey = shortcutKey
        if (packages.isEmpty()) {
            binding.emptyState.visibility = View.VISIBLE
            binding.shortcutGrid.visibility = View.GONE
            return
        }
        binding.emptyState.visibility = View.GONE
        binding.shortcutGrid.visibility = View.VISIBLE
        binding.shortcutGrid.removeAllViews()

        val pm = packageManager
        // 三元组：应用名 / 启动 Intent / 真实图标
        data class Shortcut(val label: String, val launch: Intent, val icon: android.graphics.drawable.Drawable?)
        val resolved = ArrayList<Shortcut>()
        packages.forEach { pkg ->
            val launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                val label = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
                    ?: pkg
                val icon = appInfo?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }
                resolved.add(Shortcut(label, launch, icon))
            }
        }

        // 3 行 × 2 列
        var idx = 0
        repeat(3) { row ->
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            repeat(2) { col ->
                if (idx < resolved.size) {
                    val shortcut = resolved[idx]
                    val item = ItemShortcutBinding.inflate(layoutInflater, rowLayout, false)
                    item.tvName.text = shortcut.label
                    if (shortcut.icon != null) {
                        item.ivIcon.setImageDrawable(shortcut.icon)
                    } else {
                        item.ivIcon.setImageResource(io.legado.app.R.drawable.icon_read_book)
                    }
                    // ROW 整行反色：按下黑底白字，图标 tint 转白在黑底上仍清晰
                    EinkRefresh.attachTap(item.root, EinkRefresh.Feedback.ROW) {
                        runCatching { startActivity(shortcut.launch) }
                    }
                    rowLayout.addView(item.root)
                    idx++
                } else {
                    // 占位保持 2 列整齐
                    val placeholder = View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            0, dp(52), 1f
                        )
                    }
                    rowLayout.addView(placeholder)
                }
            }
            binding.shortcutGrid.addView(rowLayout)
        }
    }

    /** 进入快捷方式设置（添加 / 排序 / 删除） */
    private fun openShortcutManager() {
        startActivity(Intent(this, ShortcutManagerActivity::class.java))
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    // ---------------- 工具 ----------------

    private fun formatDuration(ms: Long): String {
        if (ms <= 0) return "0秒"
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = totalSec % 3600 / 60
        val s = totalSec % 60
        return buildString {
            if (h > 0) append("${h}小时")
            if (m > 0) append("${m}分")
            if (s > 0 || (h == 0L && m == 0L)) append("${s}秒")
        }
    }

    private fun formatHours(ms: Long): String {
        if (ms <= 0) return "0分"
        val minutes = ms / 60000f
        //不足 1 小时显示分钟，避免短时长一律显示 0.0H 看起来像没数据
        return when {
            minutes < 1 -> "${maxOf(1, (minutes + 0.5f).toInt())}分"
            minutes < 60 -> "${minutes.toInt()}分"
            else -> String.format(Locale.CHINA, "%.1fH", minutes / 60f)
        }
    }

    private fun formatWords(n: Long): String {
        if (n <= 0) return "0 字"
        return String.format(Locale.CHINA, "%,d 字", n)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
}
