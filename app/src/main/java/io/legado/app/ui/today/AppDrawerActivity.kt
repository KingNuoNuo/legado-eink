package io.legado.app.ui.today

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import io.legado.app.base.AppContextWrapper
import io.legado.app.constant.EventBus
import io.legado.app.databinding.ActivityAppDrawerBinding
import io.legado.app.databinding.ItemTodayAppBinding
import io.legado.app.utils.observeEvent
import java.util.Locale

/**
 * 全部应用：每页固定 9 行，翻页代替滚动。
 * 墨水屏上连续滚动会持续触发重绘并留下拖影，整页替换只需一次刷新。
 * 空行也保留占位，避免翻页时布局高度变化导致整屏重排。
 */
class AppDrawerActivity : AppCompatActivity() {

    private data class AppEntry(
        val label: String,
        val packageName: String,
        val launchIntent: Intent
    )

    private lateinit var binding: ActivityAppDrawerBinding
    private val entries = ArrayList<AppEntry>()
    private var page = 0
    private val pageSize = 9

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppContextWrapper.wrapHome(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppDrawerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        overridePendingTransition(0, 0)

        loadApps()
        bindControls()
        render()

        observeEvent<String>(EventBus.RECREATE) { recreate() }
    }

    @Suppress("DEPRECATION")
    private fun loadApps() {
        val pm = packageManager
        val probe = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(probe, 0)
        entries.clear()
        resolved.mapNotNull { ri ->
            val info = ri.activityInfo ?: return@mapNotNull null
            val pkg = info.packageName
            if (pkg == packageName) return@mapNotNull null // 不列出自己
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
            val launch = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(pkg, info.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            AppEntry(label, pkg, launch)
        }
            .distinctBy { it.packageName }
            .sortedBy { it.label }
            .let { entries.addAll(it) }
    }

    private fun bindControls() {
        EinkRefresh.attachTap(binding.btnPrev) {
            page--
            render()
        }
        EinkRefresh.attachTap(binding.btnNext) {
            page++
            render()
        }
    }

    /** 长按应用弹卸载确认；卸载走系统安装器，需要用户再确认一次，避免误删 */
    private fun confirmUninstall(entry: AppEntry) {
        io.legado.app.lib.dialogs.AndroidAlertBuilder(this).apply {
            setTitle("卸载应用")
            setMessage("确定卸载「${entry.label}」？")
            yesButton {
                val uninstall = Intent(Intent.ACTION_DELETE).apply {
                    data = android.net.Uri.parse("package:${entry.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { startActivity(uninstall) }
            }
            noButton()
        }.show()
    }

    private fun render() {
        val pages = ((entries.size + pageSize - 1) / pageSize).coerceAtLeast(1)
        page = page.coerceIn(0, pages - 1)
        binding.tvCount.text = "${entries.size} 项 · ${page + 1}/$pages"
        binding.tvPage.text = String.format(Locale.CHINA, "%02d / %02d", page + 1, pages)

        binding.llRows.removeAllViews()
        val start = page * pageSize
        val end = minOf(start + pageSize, entries.size)

        for (i in start until end) {
            val entry = entries[i]
            val row = ItemTodayAppBinding.inflate(layoutInflater, binding.llRows, false)
            row.tvIdx.text = String.format(Locale.CHINA, "%02d", i + 1)
            row.tvName.text = entry.label
            row.tvSub.text = entry.packageName
            // 点击打开应用；长按（>500ms）弹卸载确认。
            // 注意：attachTap 的 OnTouchListener 会消费手势，系统 OnLongClickListener 不会触发，
            // 所以长按必须用 EinkRefresh.attachTapWithLongPress 自己计时。
            EinkRefresh.attachTapWithLongPress(
                view = row.root,
                onClick = { runCatching { startActivity(entry.launchIntent) } },
                onLongClick = { confirmUninstall(entry) }
            )
            binding.llRows.addView(row.root)
        }
        // 补齐空行，保持每页高度一致
        for (i in end until start + pageSize) {
            val row = ItemTodayAppBinding.inflate(layoutInflater, binding.llRows, false)
            row.tvIdx.text = ""
            row.tvName.text = ""
            row.tvSub.text = ""
            binding.llRows.addView(row.root)
        }
    }
}
