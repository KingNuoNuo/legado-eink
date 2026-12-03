package io.legado.app.ui.today

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.legado.app.base.AppContextWrapper
import io.legado.app.constant.EventBus
import io.legado.app.databinding.ActivityAllAppsBinding
import io.legado.app.databinding.ItemDrawerAppBinding
import io.legado.app.ui.widget.eink.EinkPagerStyle
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.observeEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private val rowPool = ArrayList<ItemDrawerAppBinding>()
    private var rowPoolSortMode: Boolean? = null
    private var appsLoaded = false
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
            loadAppsAsync(resetPageOnCountChange = true)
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

        bindControls()
        loadAppsAsync(resetPageOnCountChange = false)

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
    }

    private fun applyFullscreen() {
        if (getPrefBoolean(KEY_FULLSCREEN, false)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
    }

    @Suppress("DEPRECATION")
    private fun scanApps(): List<AppEntry> {
        val pm = packageManager
        val probe = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(probe, 0)
        val list = resolved.mapNotNull { ri ->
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
            .toMutableList()
        applySavedOrder(list)
        return list
    }

    private fun loadAppsAsync(resetPageOnCountChange: Boolean) {
        lifecycleScope.launch {
            val scanned = withContext(Dispatchers.IO) { scanApps() }
            val before = entries.size
            entries.clear()
            entries.addAll(scanned)
            appsLoaded = true
            if (resetPageOnCountChange && entries.size != before) {
                page = 0
            }
            if (binding.llRows.height > 0) {
                render()
            } else {
                binding.llRows.post { if (appsLoaded) render() }
            }
        }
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

    private fun applySavedOrder(list: MutableList<AppEntry>) {
        val order = savedOrder()
        if (order.isEmpty()) {
            list.sortBy { it.label }
            return
        }
        val index = HashMap<String, Int>(order.size)
        order.forEachIndexed { i, pkg -> index.putIfAbsent(pkg, i) }
        list.sortWith(compareBy({ index[it.packageName] ?: Int.MAX_VALUE }, { it.label }))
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

        if (rowPoolSortMode != sortMode || rowPool.size != pageSize) {
            binding.llRows.removeAllViews()
            rowPool.clear()
            rowPoolSortMode = sortMode
            repeat(pageSize) {
                val row = ItemDrawerAppBinding.inflate(layoutInflater, binding.llRows, false)
                if (sortMode) {
                    val upBtn = buildMoveButton("↑") {}
                    val downBtn = buildMoveButton("↓") {}
                    row.root.addView(upBtn)
                    row.root.addView(downBtn)
                    row.root.tag = upBtn to downBtn
                }
                rowPool.add(row)
                binding.llRows.addView(row.root)
            }
        }

        val start = page * pageSize
        val end = minOf(start + pageSize, entries.size)
        for (slot in 0 until pageSize) {
            val row = rowPool[slot]
            val idx = start + slot
            if (idx < end) {
                val entry = entries[idx]
                row.tvIdx.text = String.format(Locale.CHINA, "%02d", idx + 1)
                row.tvName.text = entry.label
                row.tvSub.text = entry.packageName
                row.root.visibility = android.view.View.VISIBLE
                if (!sortMode) {
                    EinkRefresh.attachTapWithLongPress(
                        view = row.root,
                        onClick = { runCatching { startActivity(entry.launchIntent) } },
                        onLongClick = { confirmUninstall(entry) },
                        feedback = EinkRefresh.Feedback.ROW
                    )
                } else {
                    row.root.setOnTouchListener(null)
                    row.root.isClickable = false
                    @Suppress("UNCHECKED_CAST")
                    val buttons = row.root.tag as Pair<android.widget.TextView, android.widget.TextView>
                    EinkRefresh.attachTap(buttons.first) { moveEntry(idx, -1) }
                    EinkRefresh.attachTap(buttons.second) { moveEntry(idx, 1) }
                }
            } else {
                row.tvIdx.text = ""
                row.tvName.text = ""
                row.tvSub.text = ""
                row.root.setOnTouchListener(null)
                row.root.isClickable = false
                row.root.visibility = android.view.View.INVISIBLE
            }
        }
    }
}
