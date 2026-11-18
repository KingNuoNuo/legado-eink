package io.legado.app.ui.today

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import io.legado.app.R
import io.legado.app.base.AppContextWrapper
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.ActivityTodaySettingsBinding
import io.legado.app.databinding.ItemTodayAppBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.service.WebService
import io.legado.app.ui.about.AboutActivity
import io.legado.app.ui.about.ReadRecordActivity
import io.legado.app.ui.book.bookmark.AllBookmarkActivity
import io.legado.app.ui.book.source.manage.BookSourceActivity
import io.legado.app.ui.book.toc.rule.TxtTocRuleActivity
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.FnReaderConfigDialog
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
        val action: () -> Unit
    )

    private data class Section(
        val title: String,
        val rows: List<SettingRow>
    )

    private lateinit var binding: ActivityTodaySettingsBinding
    private val thresholds = intArrayOf(5, 8, 12, 20)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppContextWrapper.wrapHome(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTodaySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        overridePendingTransition(0, 0)

        render()

        observeEvent<String>(EventBus.RECREATE) { recreate() }
    }

    private fun buildSections(): List<Section> = listOf(
        Section(
            getString(R.string.today_section_desktop),
            listOf(
                SettingRow(
                    getString(R.string.today_full_threshold),
                    { "每 ${EinkRefresh.threshold(this)} 次局部刷新" },
                    {
                        val cur = EinkRefresh.threshold(this)
                        val next = thresholds.firstOrNull { it > cur } ?: thresholds.first()
                        putPrefInt("todayFullRefreshThreshold", next)
                        render()
                    }
                ),
                SettingRow(
                    getString(R.string.today_manual_full),
                    { "清除残影" },
                    {
                        EinkRefresh.manualFull(this)
                        render()
                    }
                ),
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
                    { showFontSizePicker() }
                ),
                SettingRow(
                    getString(R.string.today_other_settings),
                    { "翻页 / 后台 / 缓存 / 日志" },
                    { openConfig(ConfigTag.OTHER_CONFIG) }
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
                    {
                        if (WebService.isRun) {
                            "运行中 · 端口 ${AppConfig.webPort}"
                        } else {
                            "已关闭"
                        }
                    },
                    { toggleWebService() }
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
                    { "版本、更新、开源许可" },
                    { startActivity(Intent(this, AboutActivity::class.java)) }
                )
            )
        )
    )

    private fun render() {
        binding.llRows.removeAllViews()
        var index = 0
        buildSections().forEach { section ->
            binding.llRows.addView(buildSectionHeader(section.title))
            section.rows.forEach { row ->
                index++
                val item = ItemTodayAppBinding.inflate(layoutInflater, binding.llRows, false)
                item.tvIdx.text = String.format(Locale.CHINA, "%02d", index)
                item.tvName.text = row.title
                item.tvSub.text = row.value()
                EinkRefresh.attachTap(item.root) { row.action() }
                binding.llRows.addView(item.root)
            }
        }
    }

    private fun buildSectionHeader(title: String): TextView {
        return TextView(this).apply {
            text = title
            textSize = 11f
            letterSpacing = 0.18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ContextCompat.getColor(this@TodaySettingsActivity, R.color.today_ink2))
            setPadding(0, dp(14), 0, dp(2))
        }
    }

    /** 字体大小：原先藏在「阅读设置→主题」二级页，只有一项，直接提到这里 */
    private fun fontScaleSummary(): String {
        val raw = getPrefInt(PreferKey.fontScale, 0)
        val scale = if (raw in 8..16) raw / 10f else 1.0f
        return "当前 %.1f 倍 · 点击调整".format(Locale.CHINA, scale)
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

    private fun openConfig(configTag: String) {
        startActivity(
            Intent(this, ConfigActivity::class.java)
                .putExtra("configTag", configTag)
        )
        overridePendingTransition(0, 0)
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
        render()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()
}
