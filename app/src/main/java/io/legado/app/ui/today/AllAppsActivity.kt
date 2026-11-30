package io.legado.app.ui.today

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import io.legado.app.base.AppContextWrapper
import io.legado.app.constant.EventBus
import io.legado.app.databinding.ActivityAllAppsBinding
import io.legado.app.databinding.ItemDrawerAppBinding
import io.legado.app.ui.widget.eink.EinkPagerStyle
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.observeEvent
import java.util.Locale

/**
 * 全部应用：每页固定条数，翻页代替滚动；支持手动调整顺序（显式 ↑↓ 按钮）。
 * 从负一屏（AppDrawerActivity）按设置里选择的手势（上滑 / 右滑）进入。
 * 墨水屏上连续滚动会持续触发重绘并留下拖影，整页替换只需一次刷新。
 */
class AllAppsActivity : AppCompatActivity() {

    private data class AppEntry(
        val label: String,
        val packageName: String,
        val launchIntent: Intent
    )

    private lateinit var binding: ActivityAllAppsBinding
    private val entries = ArrayList<AppEntry>()
    private var page = 0
    private var pageSize = 7

    /** 排序模式：行尾显示 ↑↓，点箭头上下移动，顺序存偏好 */
    private var sortMode = false
    private val orderPrefs by lazy { getSharedPreferences("today_drawer", MODE_PRIVATE) }

    /** 右边缘左滑返回桌面 */
    private val swipeBack by lazy { SwipeBackToHome(this) }

    companion object {
        private const val KEY_FULLSCREEN = "todayFullscreen"
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (swipeBack.onTouchEvent(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    private var appliedPagerStyle = -1

    private fun applyPagerStyle() {
        val style = EinkPagerStyle.current(this)
        if (style == appliedPagerStyle) return
        appliedPagerStyle = style
        EinkPagerStyle.apply(binding.tvPage, binding.btnPrev, binding.btnNext, style)
    }

    private val packageReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            val before = entries.size
            loadApps()
            if (entries.size != before) {
                page = 0
                render()
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppContextWrapper.wrapHome(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAllAppsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        overridePendingTransition(0, 0)
        applyFullscreen()

        loadApps()
        bindControls()
        render()
        binding.llRows.post { render() }

        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        registerReceiver(packageReceiver, filter)
        observeEvent<String>(EventBus.RECREATE) { recreate() }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(packageReceiver) }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        applyFullscreen()
        val before = entries.size
        loadApps()
        if (entries.size != before) {
            page = 0
            render()
        }
    }

    private fun applyFullscreen() {
        if (getPrefBoolean(KEY_FULLSCREEN, false)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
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
            if (pkg == packageName) return@mapNotNull null
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
            val launch = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(pkg, info.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            AppEntry(label, pkg, launch)
        }
            .distinctBy { it.packageName }
            .let { entries.addAll(it) }
        applySavedOrder()
    }

    private fun bindControls() {
        EinkRefresh.attachTap(binding.btnPrev) { page--; render() }
        EinkRefresh.attachTap(binding.btnNext) { page++; render() }
        EinkRefresh.attachTap(binding.tvSort) { sortMode = !sortMode; render() }
    }

    private fun calcPageSize(): Int {
        val h = binding.llRows.height
        val w = binding.llRows.width
        if (h <= 0 || w <= 0) return pageSize.coerceAtLeast(1)
        val probe = ItemDrawerAppBinding.inflate(layoutInflater, binding.llRows, false).root
        if (sortMode) {
            probe.addView(buildMoveButton("↑") {})
            probe.addView(buildMoveButton("↓") {})
        }
        probe.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
        )
        val rowH = probe.measuredHeight
        if (rowH <= 0) return pageSize.coerceAtLeast(1)
        return (h / rowH).coerceAtLeast(1)
    }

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

    private fun buildMoveButton(label: String, onClick: () -> Unit) =
        android.widget.TextView(this).apply {
            text = label
            textSize = 18f
            gravity = android.view.Gravity.CENTER
            setTextColor(android.graphics.Color.BLACK)
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(44), dp(44))
            background = androidx.core.content.ContextCompat.getDrawable(
                this@AllAppsActivity, io.legado.app.R.drawable.bg_touch_frame
            )
            EinkRefresh.attachTap(this) { onClick() }
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun savedOrder(): List<String> =
        orderPrefs.getString("order", "").orEmpty().split('\n').filter { it.isNotBlank() }

    private fun applySavedOrder() {
        val order = savedOrder()
        if (order.isEmpty()) {
            entries.sortBy { it.label }
            return
        }
        val index = HashMap<String, Int>(order.size)
        order.forEachIndexed { i, pkg -> index.putIfAbsent(pkg, i) }
        entries.sortWith(compareBy({ index[it.packageName] ?: Int.MAX_VALUE }, { it.label }))
    }

    private fun saveOrder() {
        orderPrefs.edit()
            .putString("order", entries.joinToString("\n") { it.packageName })
            .apply()
    }

    private fun moveEntry(position: Int, delta: Int) {
        val target = position + delta
        if (position !in entries.indices || target !in entries.indices) return
        val item = entries.removeAt(position)
        entries.add(target, item)
        saveOrder()
        render()
    }

    private fun render() {
        pageSize = calcPageSize()
        val pages = ((entries.size + pageSize - 1) / pageSize).coerceAtLeast(1)
        page = page.coerceIn(0, pages - 1)
        applyPagerStyle()
        binding.tvCount.text = "${entries.size} 项"
        binding.tvPage.text = "${page + 1} / $pages"
        EinkPagerStyle.setEnabled(binding.btnPrev, page > 0)
        EinkPagerStyle.setEnabled(binding.btnNext, page < pages - 1)
        binding.tvSort.text = if (sortMode) "完成" else "排序"

        binding.llRows.removeAllViews()
        val start = page * pageSize
        val end = minOf(start + pageSize, entries.size)

        for (i in start until end) {
            val entry = entries[i]
            val row = ItemDrawerAppBinding.inflate(layoutInflater, binding.llRows, false)
            row.tvIdx.text = String.format(Locale.CHINA, "%02d", i + 1)
            row.tvName.text = entry.label
            row.tvSub.text = entry.packageName
            if (!sortMode) {
                EinkRefresh.attachTapWithLongPress(
                    view = row.root,
                    onClick = { runCatching { startActivity(entry.launchIntent) } },
                    onLongClick = { confirmUninstall(entry) },
                    feedback = EinkRefresh.Feedback.ROW
                )
            }
            if (sortMode) {
                row.root.addView(buildMoveButton("↑") { moveEntry(i, -1) })
                row.root.addView(buildMoveButton("↓") { moveEntry(i, 1) })
            }
            binding.llRows.addView(row.root)
        }
        for (i in end until start + pageSize) {
            val row = ItemDrawerAppBinding.inflate(layoutInflater, binding.llRows, false)
            row.tvIdx.text = ""
            row.tvName.text = ""
            row.tvSub.text = ""
            binding.llRows.addView(row.root)
        }
    }
}
