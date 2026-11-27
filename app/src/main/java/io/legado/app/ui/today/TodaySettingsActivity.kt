package io.legado.app.ui.today

import androidx.appcompat.app.AlertDialog
import io.legado.app.utils.toastOnUi
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import io.legado.app.R
import io.legado.app.base.AppContextWrapper
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.ActivityTodaySettingsBinding
import io.legado.app.databinding.ItemTodayAppBinding
import io.legado.app.service.WebService
import io.legado.app.ui.about.AboutActivity
import io.legado.app.ui.about.ReadRecordActivity
import io.legado.app.ui.book.bookmark.AllBookmarkActivity
import io.legado.app.ui.book.source.manage.BookSourceActivity
import io.legado.app.ui.book.toc.rule.TxtTocRuleActivity
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.FnReaderConfigDialog
import io.legado.app.ui.widget.eink.EinkPagerStyle
import io.legado.app.ui.dict.rule.DictRuleActivity
import io.legado.app.ui.file.FileManageActivity
import io.legado.app.ui.replace.ReplaceRuleActivity
import io.legado.app.ui.widget.number.NumberPickerDialog
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.observeEvent
import io.legado.app.utils.postEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefInt
import io.legado.app.utils.showDialogFragment
import java.util.Locale

/**
 * 今日设置：唯一设置入口。
 *
 * 原来的「阅读 App 设置」和「启动器设置」是两套并列入口，来回跳很割裂；
 * 这里按分组把两侧的设置合并成一张列表：
 *  - 桌面：全刷阈值、立即全刷、默认桌面
 *  - 阅读：阅读设置（字号/排版）、其他设置
 *  - 内容：书源、替换规则、字典、TXT 目录、书签、阅读记录
 *  - 同步与数据：飞牛同步、备份与恢复、传书服务、文件管理
 *  - 关于
 * 全部沿用抽屉的纯文字行样式，点击即生效、无对话框动画。
 */
class TodaySettingsActivity : AppCompatActivity() {

    private data class SettingRow(
        val title: String,
        val value: () -> String,
        val action: () -> Unit,
        // 墨水屏规范 G31/G32：数值类设置用行内加减步进，不用滚轮/弹层选择器
        val stepper: Boolean = false
    )

    private data class Section(
        val title: String,
        val rows: List<SettingRow>
    )

    private lateinit var binding: ActivityTodaySettingsBinding
    private val thresholds = intArrayOf(5, 8, 12, 20)

    /** 字号步进行是否展开 */
    private var fontStepperOpen = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppContextWrapper.wrapHome(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTodaySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        overridePendingTransition(0, 0)

        render()

        EinkRefresh.attachTap(binding.btnPrev) {
            page--
            renderPage()
        }
        EinkRefresh.attachTap(binding.btnNext) {
            page++
            renderPage()
        }
        // 首次布局完成后可视高度才准确，重排一次让分页对齐
        binding.llRows.post { render() }

        observeEvent<String>(EventBus.RECREATE) { recreate() }
        observeEvent<String>(EventBus.WEB_SERVICE) { refreshWebServiceSummary() }
    }

    private fun buildSections(): List<Section> = listOf(
        Section(
            getString(R.string.today_section_desktop),
            listOf(
                SettingRow(
                    getString(R.string.today_fullscreen),
                    { if (getPrefBoolean("todayFullscreen", false)) "已开启 · 隐藏状态栏" else "已关闭 · 显示状态栏" },
                    {
                        // 不广播 RECREATE：桌面会在 onResume 里自行应用全屏，
                        // 广播会把后台桌面重建并抢到前台，设置页一闪而过看不到反馈。
                        putPrefBoolean("todayFullscreen", !getPrefBoolean("todayFullscreen", false))
                        render()
                    }
                ),
                SettingRow(
                    getString(R.string.today_gesture_title),
                    { gestureSummary() },
                    { showGesturePicker() }
                ),
                SettingRow(
                    "分页条样式",
                    { EinkPagerStyle.label(EinkPagerStyle.current(this)) },
                    { showPagerStylePicker() }
                ),
                SettingRow(
                    getString(R.string.today_set_default_home),
                    { "打开系统设置" },
                    {
                        runCatching {
                            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
                        }.onFailure {
                            runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
                        }
                    }
                )
            )
        ),
        Section(
            getString(R.string.today_section_read),
            listOf(
                SettingRow(
                    getString(R.string.today_font_size),
                    { fontScaleSummary() },
                    {
                        fontStepperOpen = !fontStepperOpen
                        render()
                    },
                    stepper = true
                ),
                SettingRow(
                    getString(R.string.today_full_threshold),
                    { "每翻 ${EinkRefresh.threshold(this)} 页触发一次" },
                    {
                        val cur = EinkRefresh.threshold(this)
                        val next = thresholds.firstOrNull { it > cur } ?: thresholds.first()
                        putPrefInt("todayFullRefreshThreshold", next)
                        render()
                    }
                ),
                SettingRow(
                    "系统刷新模式",
                    { systemRefreshModeSummary() },
                    {
                        // 只读展示 + 跳转，不在这里改写系统设置：
                        // 该开关是全局的，会同时影响其它应用；应用自身也无法改变 EPD 波形。
                        runCatching {
                            startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS))
                        }.onFailure {
                            runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
                        }
                    }
                ),
                SettingRow(
                    getString(R.string.today_other_settings),
                    { "翻页 / 后台 / 缓存 / 日志" },
                    { openConfig(ConfigTag.OTHER_CONFIG) }
                )
            )
        ),
        Section(
            "电池",
            listOf(
                SettingRow(
                    "耗电记录",
                    { io.legado.app.help.BatteryLogHelper.summaryText(this) },
                    { showBatteryLogDialog() }
                ),
                SettingRow(
                    "清空耗电记录",
                    { "上次采样 ${io.legado.app.help.BatteryLogHelper.lastSampleTime(this)}" },
                    {
                        AlertDialog.Builder(this)
                            .setTitle("清空耗电记录")
                            .setMessage("将删除全部历史采样数据，不可恢复。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("清空") { _, _ ->
                                io.legado.app.help.BatteryLogHelper.clear(this)
                                toastOnUi("已清空")
                                render()
                            }
                            .show()
                    }
                )
            )
        ),
        Section(
            getString(R.string.today_section_content),
            listOf(
                SettingRow(
                    getString(R.string.today_book_source),
                    { "添加、分组、调试" },
                    { startActivity(Intent(this, BookSourceActivity::class.java)) }
                ),
                SettingRow(
                    getString(R.string.today_replace_rule),
                    { "正文净化规则" },
                    { startActivity(Intent(this, ReplaceRuleActivity::class.java)) }
                ),
                SettingRow(
                    getString(R.string.today_dict_rule),
                    { "查词词典" },
                    { startActivity(Intent(this, DictRuleActivity::class.java)) }
                ),
                SettingRow(
                    getString(R.string.today_txt_toc),
                    { "TXT 分章规则" },
                    { startActivity(Intent(this, TxtTocRuleActivity::class.java)) }
                ),
                SettingRow(
                    getString(R.string.today_bookmark),
                    { "全部书签" },
                    { startActivity(Intent(this, AllBookmarkActivity::class.java)) }
                ),
                SettingRow(
                    getString(R.string.today_read_record),
                    { "阅读时长统计" },
                    { startActivity(Intent(this, ReadRecordActivity::class.java)) }
                )
            )
        ),
        Section(
            getString(R.string.today_section_sync),
            listOf(
                SettingRow(
                    getString(R.string.today_fn_sync),
                    { "飞牛 NAS 进度与书源同步" },
                    { showDialogFragment<FnReaderConfigDialog>() }
                ),
                SettingRow(
                    getString(R.string.today_backup),
                    { "WebDAV / 本地备份" },
                    { openConfig(ConfigTag.BACKUP_CONFIG) }
                ),
                SettingRow(
                    getString(R.string.today_web_service),
                    ::webServiceSummary,
                    ::toggleWebService
                ),
                SettingRow(
                    "息屏自动断 WiFi",
                    { if (getPrefBoolean(io.legado.app.receiver.ScreenWifiReceiver.KEY, false)) "已开启 · 待机省电" else "已关闭 · 保持联网" },
                    {
                        val key = io.legado.app.receiver.ScreenWifiReceiver.KEY
                        putPrefBoolean(key, !getPrefBoolean(key, false))
                        render()
                    }
                ),
                SettingRow(
                    getString(R.string.today_file_manage),
                    { "缓存、导入导出" },
                    { startActivity(Intent(this, FileManageActivity::class.java)) }
                )
            )
        ),
        Section(
            getString(R.string.today_section_about),
            listOf(
                SettingRow(
                    getString(R.string.today_about),
                    { "版本与开源许可" },
                    { startActivity(Intent(this, AboutActivity::class.java)) }
                )
            )
        )
    )

    private data class PageItem(val view: View, val height: Int, val createView: () -> View)

    private data class PageLayout(
        val width: Int,
        val budget: Int,
        val pages: List<List<() -> View>>
    )

    private var pageLayout: PageLayout? = null

    /** 当前页码（0 起） */
    private var page = 0

    /**
     * 墨水屏 C11：设置页也走固定条数分页。
     * 行高不写死——标题行和普通行高度不同，展开字号步进后更高，
     * 所以先把视图建出来量一遍高度，再按可视高度贪心装页，避免截断。
     */
    private var rowContext: Context? = null

    private fun render() {
        val config = android.content.res.Configuration().apply {
            fontScale = AppContextWrapper.getFontScale(this@TodaySettingsActivity)
        }
        rowContext = createConfigurationContext(config)
        val rowInflater = layoutInflater.cloneInContext(rowContext!!)
        val width = rowsWidth()
        val budget = rowsHeight()
        val items = ArrayList<PageItem>()
        var index = 0
        buildSections().forEach { section ->
            items.add(measureItem(width) { buildSectionHeader(section.title) })
            section.rows.forEach { row ->
                val rowIndex = ++index
                items.add(measureItem(width) {
                    val item = ItemTodayAppBinding.inflate(rowInflater, binding.llRows, false)
                    bindSettingRow(item, rowIndex, row)
                    item.root
                })
            }
        }
        val pages = packPages(items, budget)
        pageLayout = PageLayout(width, budget, pages.map { it.map(PageItem::createView) })
        page = page.coerceIn(pages.indices)
        showPage(pages[page].map(PageItem::view), pages.size)
    }

    private fun measureItem(width: Int, createView: () -> View): PageItem {
        val view = createView()
        return PageItem(view, measureHeight(view, width), createView)
    }

    private fun rowsWidth(): Int = binding.llRows.width.takeIf { it > 0 }
        ?: (resources.displayMetrics.widthPixels - dp(40))

    private fun rowsHeight(): Int = (binding.llRows.height.takeIf { it > 0 }
        ?: (resources.displayMetrics.heightPixels - dp(180))) - dp(8)

    private fun renderPage() {
        val layout = pageLayout
        if (layout == null || layout.width != rowsWidth() || layout.budget != rowsHeight()) {
            render()
            return
        }
        // 普通行的名称与摘要均为单行。改变行结构的操作继续调用 render() 重新测量。
        page = page.coerceIn(layout.pages.indices)
        showPage(layout.pages[page].map { it() }, layout.pages.size)
    }

    private fun showPage(views: List<View>, pageCount: Int) {
        applyPagerStyle()
        binding.llRows.removeAllViews()
        views.forEach { binding.llRows.addView(it) }
        binding.tvPage.text = "${page + 1} / $pageCount"
        // 禁用态只让对应箭头变灰，胶囊轮廓和分隔线保持黑色。
        EinkPagerStyle.setEnabled(binding.btnPrev, page > 0)
        EinkPagerStyle.setEnabled(binding.btnNext, page < pageCount - 1)
    }

    /** 已应用的分页条样式，设置改动后才重排 */
    private var appliedPagerStyle = -1

    private fun applyPagerStyle() {
        val style = EinkPagerStyle.current(this)
        if (style == appliedPagerStyle) return
        appliedPagerStyle = style
        EinkPagerStyle.apply(binding.tvPage, binding.btnPrev, binding.btnNext, style)
    }

    /** 分页条样式：页码居中 / 页码在左 / 页码在右（三选一） */
    private fun showPagerStylePicker() {
        val cur = EinkPagerStyle.current(this)
        NumberPickerDialog(this)
            .setTitle("分页条样式")
            .setMinValue(0)
            .setMaxValue(2)
            .setValue(cur)
            .setLabels(
                arrayOf(
                    EinkPagerStyle.label(EinkPagerStyle.CENTER),
                    EinkPagerStyle.label(EinkPagerStyle.PAGE_LEFT),
                    EinkPagerStyle.label(EinkPagerStyle.PAGE_RIGHT)
                )
            )
            .show {
                putPrefInt(EinkPagerStyle.KEY, it)
                appliedPagerStyle = -1
                render()
            }
    }

    /** 耗电记录详情：最近 24 小时的统计 + 最近若干条采样 */
    private fun showBatteryLogDialog() {
        val helper = io.legado.app.help.BatteryLogHelper
        val list = helper.loadRecent(this, 24)
        if (list.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("耗电记录")
                .setMessage("暂无采样数据。\n\n后台每 ${helper.SAMPLE_INTERVAL_MIN} 分钟自动记录一次，待机一会儿再来看。")
                .setPositiveButton("知道了", null)
                .show()
            return
        }
        val s = helper.summary(this, 24)
        val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
        val sb = StringBuilder()
        sb.append("最近 24 小时\n")
        sb.append("采样次数：${s.sampleCount} 次\n")
        if (s.avgCurrentMa != null) {
            sb.append("平均电流：${String.format(java.util.Locale.US, "%.0f", s.avgCurrentMa)} mA\n")
            sb.append("峰值电流：${s.peakCurrentMa} mA\n")
            sb.append("预估续航：${s.estHours?.toInt() ?: "—"} 小时\n")
        } else {
            sb.append("无放电样本（可能一直在充电）\n")
        }
        sb.append("\n最近记录：\n")
        list.takeLast(8).forEach { x ->
            val cur = x.currentMa?.let { "$it mA" } ?: "—"
            val flags = buildString {
                if (x.screenOn) append("亮 ")
                if (x.deviceIdle) append("doze ")
                if (x.charging) append("充电 ")
            }
            sb.append("${fmt.format(java.util.Date(x.ts))}  ${x.capacity}%  $cur  $flags\n")
        }
        AlertDialog.Builder(this)
            .setTitle("耗电记录")
            .setMessage(sb.toString().trimEnd())
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun bindSettingRow(item: ItemTodayAppBinding, index: Int, row: SettingRow) {
        item.tvIdx.text = String.format(Locale.CHINA, "%02d", index)
        item.tvName.text = row.title
        if (row.stepper && fontStepperOpen) {
            // 展开态：右侧换成「− 1.2 倍 +」，点名称收起
            item.tvSub.visibility = android.view.View.GONE
            item.root.addView(buildFontStepper())
            item.tvName.setOnClickListener {
                fontStepperOpen = false
                render()
            }
        } else {
            item.tvSub.text = row.value()
            if (row.title == getString(R.string.today_web_service)) {
                item.tvSub.tag = EventBus.WEB_SERVICE
            }
            EinkRefresh.attachTap(item.root, feedback = EinkRefresh.Feedback.ROW) { row.action() }
        }
    }

    private fun measureHeight(view: android.view.View, width: Int): Int {
        val lp = view.layoutParams
        // 固定高度的部件（如 32dp 分组标题）按声明值计，避免 UNSPECIFIED 只量内容
        // 导致 packPages 低估占用、最后一行被 llRows 裁切。
        val fixedHeight = lp?.height?.takeIf { it > 0 }
        if (fixedHeight != null) {
            val margins = (lp as? android.view.ViewGroup.MarginLayoutParams)
                ?.let { it.topMargin + it.bottomMargin } ?: 0
            return fixedHeight + margins
        }
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(
                width, android.view.View.MeasureSpec.EXACTLY
            ),
            android.view.View.MeasureSpec.makeMeasureSpec(
                0, android.view.View.MeasureSpec.UNSPECIFIED
            )
        )
        return view.measuredHeight
    }

    private fun packPages(items: List<PageItem>, budget: Int): List<List<PageItem>> {
        if (items.isEmpty()) return listOf(emptyList())
        val pages = ArrayList<MutableList<PageItem>>()
        var cur = ArrayList<PageItem>()
        var used = 0
        items.forEach { it ->
            if (cur.isNotEmpty() && used + it.height > budget) {
                pages.add(cur)
                cur = ArrayList()
                used = 0
            }
            cur.add(it)
            used += it.height
        }
        if (cur.isNotEmpty()) pages.add(cur)
        return pages
    }

    private fun buildSectionHeader(title: String): TextView {
        return TextView(rowContext ?: this).apply {
            text = title
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER_VERTICAL
            setTextColor(ContextCompat.getColor(this@TodaySettingsActivity, R.color.today_ink2))
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(32)
            )
        }
    }

    /** 进入「全部应用」的手势方案摘要 */
    private fun gestureSummary(): String =
        when (getPrefInt(TodayActivity.KEY_DRAWER_GESTURE, TodayActivity.GESTURE_BOTTOM)) {
            TodayActivity.GESTURE_LEFT -> getString(R.string.today_gesture_left)
            TodayActivity.GESTURE_RIGHT -> getString(R.string.today_gesture_right)
            else -> getString(R.string.today_gesture_bottom)
        }

    /** 三选一：下边缘上滑 / 左边缘右滑 / 右边缘左滑 */
    private fun showGesturePicker() {
        val cur = getPrefInt(TodayActivity.KEY_DRAWER_GESTURE, TodayActivity.GESTURE_BOTTOM)
            .coerceIn(TodayActivity.GESTURE_BOTTOM, TodayActivity.GESTURE_RIGHT)
        NumberPickerDialog(this)
            .setTitle(getString(R.string.today_gesture_title))
            .setMinValue(TodayActivity.GESTURE_BOTTOM)
            .setMaxValue(TodayActivity.GESTURE_RIGHT)
            .setValue(cur)
            .setLabels(
                arrayOf(
                    getString(R.string.today_gesture_bottom),
                    getString(R.string.today_gesture_left),
                    getString(R.string.today_gesture_right)
                )
            )
            .show {
                putPrefInt(TodayActivity.KEY_DRAWER_GESTURE, it)
                render()
            }
    }

    /** 字体大小：原先藏在「阅读设置→主题」二级页，只有一项，直接提到这里 */
    private fun fontScaleSummary(): String {
        val raw = getPrefInt(PreferKey.fontScale, 0)
        val scale = if (raw in 8..16) raw / 10f else 1.0f
        return "当前 %.1f 倍 · 点击调整".format(Locale.CHINA, scale)
    }

    /**
     * 系统级刷新模式（厂商墨水屏开关：流畅 / 高画质）。
     *
     * 为什么只在应用里展示而不提供切换：
     * 实测 setWaveformMode 的 mode 参数对本应用被系统忽略，只有 GLD16 生效，
     * 且 sys.eink.mode 取不同值不影响我们请求得到的波形。
     * 也就是说残影是否需要全刷完全由这个系统开关决定，应用无权改变，
     * 能做的最有价值的事就是告知用户当前档位，并提供跳转。
     */
    private fun systemRefreshModeSummary(): String {
        val v = runCatching {
            Settings.System.getInt(contentResolver, "sys.eink.mode", -1)
        }.getOrDefault(-1)
        return when (v) {
            0 -> "流畅 · 更省电，残影较多"
            1 -> "高画质 · 残影更少，刷新较慢"
            else -> "未知（原始值 $v）"
        }
    }

    private fun showFontSizePicker() {
        val raw = getPrefInt(PreferKey.fontScale, 0)
        NumberPickerDialog(this)
            .setTitle(getString(R.string.today_font_size))
            .setMaxValue(16)
            .setMinValue(8)
            .setValue(if (raw in 8..16) raw else 10)
            .setCustomButton(R.string.btn_default_s) {
                putPrefInt(PreferKey.fontScale, 0)
                postEvent(EventBus.RECREATE, "")
                render()
            }
            .show {
                putPrefInt(PreferKey.fontScale, it)
                postEvent(EventBus.RECREATE, "")
                render()
            }
    }

    // ---------------- 字号行内步进（实时生效） ----------------

    private fun currentFontRaw(): Int {
        val raw = getPrefInt(PreferKey.fontScale, 0)
        return if (raw in 8..16) raw else 10
    }

    private fun formatScale(raw: Int): String =
        "%.1f 倍".format(Locale.CHINA, raw / 10f)

    /** 「− 1.2 倍 +」三个 48dp 触控块，无动画、无弹层 */
    private fun buildFontStepper(): android.widget.LinearLayout {
        val row = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        row.addView(buildStepButton("－") { stepFont(-1) })
        row.addView(TextView(rowContext ?: this).apply {
            text = formatScale(currentFontRaw())
            textSize = 16f
            setTextColor(ContextCompat.getColor(this@TodaySettingsActivity, R.color.today_ink))
            gravity = android.view.Gravity.CENTER
            minWidth = dp(84)
        })
        row.addView(buildStepButton("＋") { stepFont(1) })
        return row
    }

    private fun buildStepButton(label: String, onClick: () -> Unit): TextView =
        TextView(rowContext ?: this).apply {
            text = label
            textSize = 16f
            setTextColor(android.graphics.Color.BLACK)
            gravity = android.view.Gravity.CENTER
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(48), dp(48))
            background = ContextCompat.getDrawable(
                this@TodaySettingsActivity, R.drawable.bg_touch_frame
            )
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun stepFont(delta: Int) {
        val next = (currentFontRaw() + delta).coerceIn(8, 16)
        if (next == currentFontRaw()) return
        applyFontScaleLive(next)
    }

    private fun applyFontScaleLive(raw: Int) {
        putPrefInt(PreferKey.fontScale, raw)
        render()
    }

    private fun openConfig(configTag: String) {
        startActivity(
            Intent(this, ConfigActivity::class.java)
                .putExtra("configTag", configTag)
        )
        overridePendingTransition(0, 0)
    }

    override fun onResume() {
        super.onResume()
        refreshWebServiceSummary()
    }

    private fun webServiceSummary(): String = if (WebService.isRun) {
        WebService.hostAddress
    } else {
        "已关闭"
    }

    private fun refreshWebServiceSummary() {
        binding.llRows.findViewWithTag<TextView>(EventBus.WEB_SERVICE)?.text = webServiceSummary()
    }

    /** Android Go(8.1+) 后台服务受限，用 startForegroundService 启动才稳 */
    private fun toggleWebService() {
        if (WebService.isRun) {
            WebService.stop(this)
        } else {
            runCatching {
                val intent = Intent(this, WebService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()
}
