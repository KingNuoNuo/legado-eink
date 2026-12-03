package io.legado.app.ui.today

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.AppContextWrapper
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.databinding.ActivityTodayBinding
import io.legado.app.help.AppWebDav
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.isLocal
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.dialogs.alert
import io.legado.app.model.CacheBook
import io.legado.app.model.FnReaderAutoSync
import io.legado.app.model.ReadAloud
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.WebService
import io.legado.app.ui.book.bookmark.AllBookmarkActivity
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.config.FnReaderConfigDialog
import io.legado.app.ui.file.FileManageActivity
import io.legado.app.ui.main.MainActivity
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.getPrefString
import io.legado.app.utils.observeEvent
import io.legado.app.utils.startActivity
import io.legado.app.utils.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 今日 · 阅读：桌面(HOME) 与阅读器二合一的主屏。
 *
 * 刻意不继承工程的 BaseActivity：
 *  - BaseActivity.initTheme() 会 setTheme 覆盖纯黑白主题
 *  - upBackgroundImage() 会加载用户自定义背景图（墨水屏大面积位图 = 残影）
 *  - 它的模板 onCreate 会做一堆与桌面无关的初始化
 *
 * 刷新分区（对应设计稿 05）：
 *  - 分钟级：tvDateGong/tvDateNong（R4 日历行）/ tvTime / 电量块 / WiFi 状态
 *  - 事件级：「正在读」只在 onResume / onNewIntent（合上书回到桌面）时更新
 *  - 常驻静态：快捷入口、留白、底部状态，永不定时重绘
 */
class TodayActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTodayBinding
    private val progressBlocks = ArrayList<View>()
    private var downY = 0f
    private var downX = 0f
    private var swipeConsumed = false
    /** 本次手势起点落在哪些边缘带（右/左/底），三种手势据此互斥判定 */
    private var rightEdgeStart = false
    private var leftEdgeStart = false
    private var bottomEdgeStart = false
    private var lastWifiOnline: Boolean? = null
    private var lastWifiConnected: Boolean? = null
    private var lastCellShown: Boolean? = null
    private var lastSendRunning: Boolean? = null
    /** 听书格子当前是否反色（朗读中） */
    private var aloudActive: Boolean? = null
    /** 同步进行中，防重复点击 */
    private var syncing = false
    private var appliedFontScale = -1f
    private var fullscreenOn = false
    /** 数码管上次绘制的 HH:mm，避免每分钟重复 invalidate */
    private var lastClockText: String? = null
    /** 阅读状态脚注三段：最近阅读(左) / 缓存(右) / 已读(右)，各自独立刷新 */
    private var footLastBase: String = ""
    private var footReadBase: String = ""
    private var cacheSuffix: String = ""
    /** 当前主页显示的书，用于统计已缓存章节 */
    private var currentBook: Book? = null
    /** 缓存进度刷新节流：UP_DOWNLOAD 每秒可能来十几次，合并成 ≥800ms 一次 */
    private var cacheRefreshPending = false
    private var lastCacheRefreshAt = 0L
    /** 上一轮统计还没跑完时直接丢弃新事件，避免后台任务堆积 */
    private var cacheRefreshBusy = false
    /** 节流任务：到底后补一次刷新（合并期间到达的事件靠它收敛） */
    private val cacheRefreshTask = Runnable {
        cacheRefreshPending = false
        if (isPageResumed) {
            lastCacheRefreshAt = SystemClock.elapsedRealtime()
            upCacheProgress()
        }
    }

    private val isPageResumed: Boolean
        get() = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    /** DSEG7 Classic 数码管字体（assets/font），只含数字与冒号等 */
    private val segmentTypeface by lazy {
        Typeface.createFromAsset(assets, "font/DSEG7Classic-Regular.ttf")
    }

    companion object {
        private const val KEY_FULLSCREEN = "todayFullscreen"
        private const val KEY_WEB_ADDR = "todayWebAddr"

        /** 负一屏开关（主屏左边缘向右滑进入）。默认开。 */
        const val KEY_NEGATIVE_SCREEN = "todayNegativeScreen"

        /** 进入「全部应用」的手势方案（在主屏触发）：0 底部上滑 / 1 右边缘左滑。 */
        const val KEY_DRAWER_GESTURE = "todayDrawerGesture"
        const val GESTURE_BOTTOM = 0
        const val GESTURE_RIGHT = 1
        /** 边缘触发带宽度占对应屏幕边长的比例 */
        private const val EDGE_RATIO = 0.18f
        /** 触发所需最小滑动距离 */
        private const val SWIPE_MIN_DP = 56
        /** 允许的侧向偏差，超过视为斜划不触发 */
        private const val SWIPE_TOLERANCE_DP = 120
        /** 离线缓存进度的最小刷新间隔；缓存任务本身每秒会抛十几次事件 */
        private const val CACHE_REFRESH_MIN_GAP = 800L
    }

    private val tickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_DATE_CHANGED -> upClock()

                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    if (level >= 0 && scale > 0) upBattery(level * 100 / scale)
                    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                            || status == BatteryManager.BATTERY_STATUS_FULL
                    if (binding.ivBattery.charging != charging) {
                        binding.ivBattery.charging = charging
                        EinkRefresh.partial(binding.llBattery)
                    }
                }
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        // 与 BaseActivity 一致地应用全局配置（fontScale / 语言），但不碰主题，
        // 保持桌面纯黑白。字号封顶 1.2 倍，避免时钟溢出；其余页面仍是完整全局字号。
        appliedFontScale = AppContextWrapper.getHomeFontScale(newBase)
        super.attachBaseContext(AppContextWrapper.wrapHome(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTodayBinding.inflate(layoutInflater)
        setContentView(binding.root)
        overridePendingTransition(0, 0)

        buildBlocks()
        bindQuickEntries()
        bindGestures()

        // 桌面按返回不退出，避免误触把 HOME 关掉
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {}
        })

        applyFullscreen()
        upClock()
        upWifi()
        upSendState()
        upAloudState()
        refreshBook()

        // 全局字号变化后重建，让 sp 文字按新 fontScale 重新测量
        observeEvent<String>(EventBus.RECREATE) { recreate() }
        // 传书服务启动/停止由服务进程广播，桌面据此更新按钮与 IP 端口
        observeEvent<String>(EventBus.WEB_SERVICE) { upSendState(it) }
        // 朗读状态（播放/暂停/停止）由朗读服务广播，桌面据此更新「听书」格子
        observeEvent<Int>(EventBus.ALOUD_STATE) { upAloudState() }
        // 朗读跨章：桌面正在显示时也要把「正在读」卡片换到新章节（saveRead 是异步的，稍等再读库）
        observeEvent<Int>(EventBus.READ_ALOUD_CHAPTER) {
            binding.root.postDelayed({ refreshBook() }, 400)
        }
        // 离线缓存进度：后台缓存章节时在底部留白区显示
        // 注意：缓存服务的这个事件一秒能抛十几次，绝不能在这里直接干重活（见 requestCacheProgress）
        observeEvent<String>(EventBus.UP_DOWNLOAD) { requestCacheProgress() }
        // 系统「应用列表」键由 QQReader 空壳转发到这里，按设置打开对应页面
        handleHomeKeyAction(intent)
    }

    override fun onResume() {
        super.onResume()
        // 兜底：从其它页面返回时清掉手势标志，确保桌面触摸立刻恢复可用
        swipeConsumed = false
        // 手势方案可能在设置里改过，回到桌面时应用一次（含底部提示文字）
        applyDrawerGesture()
        // 朗读可能在后台被暂停/停止，回到桌面同步一次格子状态
        upAloudState()
        // 回到桌面同步一次离线缓存进度
        requestCacheProgress(force = true)
        if (!syncing) {
            binding.tvQuickSync.setText(R.string.today_q_sync)
            setCellStyle(binding.qSync, binding.tvQuickSync, binding.ivQuickSync, false)
        }
        // 桌面常驻后台，字号变化时可能收不到 RECREATE 事件；
        // 回到前台时比对一次，确保 sp 文字按最新字号重新测量（桌面封顶值）。
        val currentScale = AppContextWrapper.getHomeFontScale(this)
        if (currentScale != appliedFontScale) {
            recreate()
            return
        }
        registerReceiver(tickReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        })
        upClock()
        upWifi()
        applyFullscreen()
        upSendState()
        refreshBook()
    }

    override fun onPause() {
        runCatching { unregisterReceiver(tickReceiver) }
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        upClock()
        upWifi()
        applyFullscreen()
        upSendState()
        refreshBook()
        handleHomeKeyAction(intent)
    }

    /**
     * ROM 把「应用列表」键写死成 QQReader 的 AppListActivity，空壳转发过来时带 home_key_action：
     * apps=全部应用 / shelf=书架 / read=继续阅读；没有该 extra 就只是回桌面。
     */
    private fun handleHomeKeyAction(intent: Intent?) {
        val action = intent?.getStringExtra("home_key_action") ?: return
        intent.removeExtra("home_key_action")
        binding.root.post {
            when (action) {
                "apps" -> openAllApps()
                "shelf" -> openMain(MainActivity.TAB_SHELF)
                "read" -> startActivity<ReadBookActivity>()
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun buildBlocks() {
        repeat(10) { i ->
            val v = View(this)
            // 十段紧贴 = 一条连续细线，无格间距（高度 3dp，对齐参考图的细进度线）
            v.layoutParams = LinearLayout.LayoutParams(0, dp(3), 1f)
            v.background = ContextCompat.getDrawable(this, R.drawable.today_progress_empty)
            binding.llProgress.addView(v)
            progressBlocks.add(v)
        }
    }

    private fun bindQuickEntries() {
        // 继续读：仅「继续阅读」按钮可点；不传 bookUrl，回退到 appDb.bookDao.lastReadBook
        EinkRefresh.attachTap(binding.btnContinue) { startActivity<ReadBookActivity>() }
        EinkRefresh.attachTap(binding.qShelf) { openMain(MainActivity.TAB_SHELF) }
        EinkRefresh.attachTap(binding.qExplore) { openMain(MainActivity.TAB_EXPLORE) }
        EinkRefresh.attachTap(binding.qMark) { startActivity<AllBookmarkActivity>() }
        EinkRefresh.attachTap(binding.qFile) { startActivity<FileManageActivity>() }
        EinkRefresh.attachTap(binding.qSend) { toggleWebService() }
        EinkRefresh.attachTap(binding.qSetting) {
            startActivity(Intent(this, TodaySettingsActivity::class.java))
            overridePendingTransition(0, 0)
        }
        // 听书 / 同步是有状态的格子，不能走 attachTap（它在抬手时会把背景还原成绑定时的样子，
        // 会覆盖掉「朗读中」的反色），所以用普通点击/长按监听，靠改背景+局刷给反馈。
        binding.qAloud.setOnClickListener { toggleAloud() }
        binding.qAloud.setOnLongClickListener { stopAloud(); true }
        binding.qSync.setOnClickListener { doSync() }
        binding.qSync.setOnLongClickListener { openSyncSettings(); true }
        EinkRefresh.attachTap(binding.tvSwipeHint) { openAllApps() }
    }

    // ---------- 听书 ----------

    /** 听书：未朗读则进阅读页并自动开播；朗读中则暂停；已暂停则继续 */
    private fun toggleAloud() {
        if (BaseReadAloudService.isRun) {
            if (BaseReadAloudService.pause) {
                ReadAloud.resume(this)
            } else {
                ReadAloud.pause(this)
            }
            upAloudState()
        } else {
            // 首页没有正文上下文，必须先进阅读页；contentLoadFinish 里会据 readAloud 标记自动开播
            startActivity<ReadBookActivity> { putExtra("readAloud", true) }
        }
    }

    private fun stopAloud() {
        if (BaseReadAloudService.isRun) {
            ReadAloud.stop(this)
            upAloudState()
        }
    }

    private fun upAloudState() {
        val running = BaseReadAloudService.isRun
        val paused = BaseReadAloudService.pause
        val textRes = when {
            !running -> R.string.today_q_aloud
            paused -> R.string.today_aloud_paused
            else -> R.string.today_aloud_playing
        }
        val active = running && !paused
        if (binding.tvQuickAloud.text.toString() != getString(textRes)) {
            binding.tvQuickAloud.setText(textRes)
        }
        if (aloudActive != active) {
            aloudActive = active
            setCellStyle(binding.qAloud, binding.tvQuickAloud, binding.ivQuickAloud, active)
            EinkRefresh.partial(binding.qAloud)
        }
    }

    // ---------- 同步（纯手动） ----------

    /** 一键手动同步：已配置飞牛则同步书源/书架，已配置 WebDAV 则上传本机阅读进度 */
    private fun doSync() {
        if (syncing) return
        val fnBase = getPrefString(FnReaderConfigDialog.KEY_SERVER, "").orEmpty()
        val fnToken = getPrefString(FnReaderConfigDialog.KEY_TOKEN, "").orEmpty()
        val davUrl = getPrefString(PreferKey.webDavUrl, "").orEmpty()
        val fnReady = fnBase.isNotEmpty() && fnToken.isNotEmpty()
        val davReady = davUrl.isNotEmpty()
        if (!fnReady && !davReady) {
            // 未配置时不跳设置，只提示去哪儿配置，避免把用户从桌面带走
            alert(
                getString(R.string.today_sync_unconfigured_t),
                getString(R.string.today_sync_unconfigured_m)
            ) {
                positiveButton(R.string.ok) {}
            }
            return
        }
        syncing = true
        setSyncState(R.string.today_sync_doing, true, autoReset = false)
        Coroutine.async {
            var failed = false
            if (fnReady) {
                runCatching { FnReaderAutoSync.run(fnBase, fnToken) }.onFailure { failed = true }
            }
            if (davReady) {
                runCatching {
                    appDb.bookDao.all.forEach { AppWebDav.uploadBookProgress(it) }
                }.onFailure { failed = true }
            }
            failed
        }.onSuccess { failed ->
            syncing = false
            // 同步结束直接回到原来的「同步」样式，结果用轻提示告知，不在格子里留状态
            setSyncState(R.string.today_q_sync, false, autoReset = false)
            this@TodayActivity.toastOnUi(
                getString(if (failed) R.string.today_sync_fail else R.string.today_sync_done)
            )
        }.onError {
            syncing = false
            setSyncState(R.string.today_q_sync, false, autoReset = false)
            this@TodayActivity.toastOnUi(getString(R.string.today_sync_fail))
        }
    }

    private fun setSyncState(textRes: Int, active: Boolean, autoReset: Boolean) {
        binding.tvQuickSync.setText(textRes)
        setCellStyle(binding.qSync, binding.tvQuickSync, binding.ivQuickSync, active)
        EinkRefresh.partial(binding.qSync)
        if (autoReset) {
            binding.qSync.postDelayed({
                if (!syncing) {
                    binding.tvQuickSync.setText(R.string.today_q_sync)
                    setCellStyle(binding.qSync, binding.tvQuickSync, binding.ivQuickSync, false)
                    EinkRefresh.partial(binding.qSync)
                }
            }, 4000)
        }
    }

    private fun openSyncSettings() {
        startActivity(Intent(this, TodaySettingsActivity::class.java))
        overridePendingTransition(0, 0)
    }

    /** 统一把一个格子设成「反色=进行中」或「墨框=常态」 */
    private fun setCellStyle(
        cell: View,
        label: android.widget.TextView,
        icon: android.widget.ImageView,
        active: Boolean,
        subs: List<android.widget.TextView> = emptyList()
    ) {
        val ink = ContextCompat.getColor(this, R.color.today_ink)
        val ink2 = ContextCompat.getColor(this, R.color.today_ink2)
        val paper = ContextCompat.getColor(this, R.color.today_paper)
        cell.background = if (active) {
            ColorDrawable(ink)
        } else {
            // 与布局一致的 4dp 圆角格，避免状态复位后变回直角
            ContextCompat.getDrawable(this, R.drawable.today_cell_line_r4)
        }
        label.setTextColor(if (active) paper else ink)
        // 反色时副行（IP/Port）也要跟着变白，否则黑底黑字看不见
        subs.forEach { it.setTextColor(if (active) paper else ink2) }
        icon.imageTintList = ColorStateList.valueOf(if (active) paper else ink)
    }

    private fun bindGestures() {
        // 桌上的长按全刷只绑留白区；上滑「全部应用」改为 Activity 级 dispatchTouchEvent，
        // 这样在桌面任意位置竖直上滑都能打开，不再依赖恰好按在留白区。
        binding.llIdle.setOnLongClickListener {
            EinkRefresh.manualFull(this)
            true
        }
    }

    /**
     * 边缘滑动进入「全部应用」，方案由设置页「进入全部应用」决定：
     *   0 下边缘上滑 / 1 左边缘右滑 / 2 右边缘左滑。
     * 只有起点落在对应边缘带（占该边 18%）并朝内滑动超过 56dp 才触发；
     * 侧向偏差超过 120dp 视为斜划不触发，避免和按钮点击、留白长按抢事件。
     *
     * 注意：swipeConsumed 必须在每次 ACTION_DOWN 重置。
     * 之前在方法开头「if (swipeConsumed) return true」做永久拦截，
     * 会导致触发一次手势后，桌面再也收不到新触摸（ACTION_DOWN 也被吞），
     * 表现为整个桌面假死。
     */
    /**
     * 主屏边缘手势（起点边缘互斥，互不冲突）：
     *  - 左边缘起、向右滑 → 负一屏 AppDrawerActivity（受「负一屏开关」控制）
     *  - 右边缘起、向左滑 → 全部应用 AllAppsActivity（设置选「右滑」时）
     *  - 底部起、向上滑   → 全部应用 AllAppsActivity（设置选「上滑」时）
     * swipeConsumed 每次 ACTION_DOWN 必须重置（防桌面假死）。
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val metrics = resources.displayMetrics
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeConsumed = false
                downY = ev.y
                downX = ev.x
                leftEdgeStart = ev.x <= metrics.widthPixels * EDGE_RATIO
                rightEdgeStart = ev.x >= metrics.widthPixels * (1 - EDGE_RATIO)
                bottomEdgeStart = ev.y >= metrics.heightPixels * (1 - EDGE_RATIO)
            }
            MotionEvent.ACTION_MOVE -> {
                if (swipeConsumed) return true
                val dx = ev.x - downX
                val dy = ev.y - downY
                val min = dp(SWIPE_MIN_DP)
                val tol = dp(SWIPE_TOLERANCE_DP)
                // 左边缘向右滑 → 负一屏（开关开启时）
                if (negativeScreenEnabled() && leftEdgeStart && dx > min && kotlin.math.abs(dy) < tol) {
                    consumeAndOpen { openDrawer() }
                    return true
                }
                // 全部应用：右边缘向左滑 或 底部向上滑，由设置二选一
                val appListHit = when (drawerGesture()) {
                    GESTURE_RIGHT -> rightEdgeStart && -dx > min && kotlin.math.abs(dy) < tol
                    else -> bottomEdgeStart && -dy > min && kotlin.math.abs(dx) < tol
                }
                if (appListHit) {
                    consumeAndOpen { openAllApps() }
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                swipeConsumed = false
            }
        }
        if (swipeConsumed) return true
        return super.dispatchTouchEvent(ev)
    }

    /** 取消子 View 的按下态（发一个 CANCEL），避免残留按下高亮或误触发点击，然后跳转 */
    private fun consumeAndOpen(action: () -> Unit) {
        swipeConsumed = true
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        action()
    }

    /** 负一屏是否启用（默认开） */
    private fun negativeScreenEnabled(): Boolean =
        getPrefBoolean(KEY_NEGATIVE_SCREEN, true)

    /** 当前「进入全部应用」手势方案：0 底部上滑 / 1 右边缘左滑（默认右边缘左滑） */
    private fun drawerGesture(): Int =
        getPrefInt(KEY_DRAWER_GESTURE, GESTURE_RIGHT).coerceIn(GESTURE_BOTTOM, GESTURE_RIGHT)

    /** 应用「进入全部应用」手势方案：同步底部提示文字 */
    private fun applyDrawerGesture() {
        binding.tvSwipeHint.setText(
            when (drawerGesture()) {
                GESTURE_RIGHT -> R.string.today_swipe_hint_right
                else -> R.string.today_swipe_hint_bottom
            }
        )
    }

    /** 从桌面直达书架 / 发现，不再经过带底部导航的旧主界面 */
    private fun openMain(tab: Int) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_START_TAB, tab)
        )
        overridePendingTransition(0, 0)
    }

    /** 打开负一屏：阅读记录 + 应用快捷方式 */
    private fun openDrawer() {
        startActivity(Intent(this, AppDrawerActivity::class.java))
        overridePendingTransition(0, 0)
    }

    /** 打开全部应用列表 */
    private fun openAllApps() {
        startActivity(Intent(this, AllAppsActivity::class.java))
        overridePendingTransition(0, 0)
    }

    /** 传书开关：Android Go(8.1+) 后台服务受限，用 startForegroundService 启动才稳 */
    private fun toggleWebService() {
        if (WebService.isRun) {
            WebService.stop(this)
        } else {
            runCatching {
                val i = Intent(this, WebService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(i)
                } else {
                    startService(i)
                }
            }
        }
        // 服务进程的 WEB_SERVICE 事件会回调 upSendState 更新按钮与地址；
        // 这里立即刷一次，避免服务启动广播延迟造成按下后无反馈。
        upSendState()
    }

    /**
     * 传送按钮状态 + 格子内地址。
     * 服务运行时：格子反色，图标 + 「传送」整体上移，下方显示完整地址 http://ip:port；
     * 关闭时：头部复位、地址隐藏。
     */
    private fun upSendState(host: String? = null) {
        val running = WebService.isRun
        val addrView = binding.tvQuickSendAddr

        if (running) {
            // 优先用服务广播里的完整地址，其次实时取本机 IP + 端口
            val addr = host?.takeIf { it.isNotBlank() && it != "null" }
                ?: buildWebAddress()
            // 完整地址确保以 http:// 开头（广播里已是该格式）
            val full = if (addr.startsWith("http")) addr else "http://$addr"
            if (addrView.text.toString() != full || addrView.visibility != View.VISIBLE) {
                addrView.text = full
                addrView.visibility = View.VISIBLE
                EinkRefresh.partial(binding.qSend)
            }
            // 52dp 格子放得下两行。竖排组居中会让头部自然上移 8px，
            // 这里下移同样距离，让「传送」与同行书签/文件保持同一水平线，地址仍落在框内。
            val shift = 8f * resources.displayMetrics.density
            if (binding.llSendHead.translationY != shift) binding.llSendHead.translationY = shift
            // 地址 h 与飞机图标左边缘对齐：图标保持在内容区左缘，不额外右移
            if (binding.ivQuickSend.translationX != 0f) binding.ivQuickSend.translationX = 0f
        } else {
            var changed = false
            if (addrView.visibility == View.VISIBLE) {
                addrView.text = ""
                addrView.visibility = View.GONE
                changed = true
            }
            if (binding.llSendHead.translationY != 0f) {
                binding.llSendHead.translationY = 0f
                changed = true
            }
            if (binding.ivQuickSend.translationX != 0f) {
                binding.ivQuickSend.translationX = 0f
                changed = true
            }
            if (changed) EinkRefresh.partial(binding.qSend)
        }

        // 按钮外观只在运行状态真正切换时重设
        if (lastSendRunning != running) {
            lastSendRunning = running
            setCellStyle(
                binding.qSend, binding.tvQuickSend, binding.ivQuickSend, running,
                listOf(addrView)
            )
            EinkRefresh.partial(binding.qSend)
        }
    }

    /**
     * UP_DOWNLOAD 事件入口：先按可见性和时间窗合并，再进入 [upCacheProgress]。
     * 背景永不参与——桌面在阅读页背后时不需要算进度，回来时 onResume 会 force 补一次。
     */
    private fun requestCacheProgress(force: Boolean = false) {
        if (!isPageResumed) return
        val now = SystemClock.elapsedRealtime()
        val gap = if (force) CACHE_REFRESH_MIN_GAP else now - lastCacheRefreshAt
        if (gap >= CACHE_REFRESH_MIN_GAP) {
            lastCacheRefreshAt = now
            upCacheProgress()
        } else if (!cacheRefreshPending) {
            cacheRefreshPending = true
            binding.root.postDelayed(cacheRefreshTask, CACHE_REFRESH_MIN_GAP - gap)
        }
    }

    /**
     * 离线缓存进度：拼到「已读X%  最近阅读·今天HH:mm」后面（加一个空格）。
     * 缓存章节数从本地缓存文件实时统计，不依赖内存态，进程重启后依然准确。
     * 运行中显示「缓存 已缓存数/(已缓存数+待下载+下载中) 章」；完成后显示「已缓存 N 章」。
     *
     * 目录查询 + 逐章文件统计在 700+ 章的书上要几百毫秒，而且 [CacheBook] 每完成/开始
     * 一章、缓存服务每秒的定时器都会抛一次 UP_DOWNLOAD——这些都发生在主线程上时，
     * 阅读页的启动/绘制和返回键派发会被一直往后挤，最终触发 ANR（03 上就是这样炸的）。
     * 所以：统计放 IO 线程，结果回主线程只拼字符串。
     */
    private fun upCacheProgress() {
        val book = currentBook
        if (book == null || book.isLocal) {
            cacheSuffix = ""
            renderReadFoot()
            return
        }
        if (cacheRefreshBusy) return
        cacheRefreshBusy = true
        lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val cached = runCatching {
                    val chapters = appDb.bookChapterDao.getChapterList(book.bookUrl)
                    BookHelp.getCachedChapterCount(book, chapters)
                }.getOrDefault(0)
                // 只算这本书自己的队列：以前把所有书的 wait+onDownload 加起来，
                // 再叠加"已缓存"就出现「缓存644/1336章」——全书其实只有 710 章
                var pending = 0
                CacheBook.cacheBookMap[book.bookUrl]?.let {
                    pending = it.waitCount + it.onDownloadCount
                }
                Triple(cached, pending, CacheBook.isRun)
            }
            cacheRefreshBusy = false
            // 算的过程中可能换了书 / 页面已销毁，丢弃过期结果
            if (!isPageResumed || currentBook?.bookUrl != book.bookUrl) return@launch
            val (cached, pending, running) = snapshot
            // 分母以目录章数为准，且不小于分子，避免出现 644/1336 这种自相矛盾的数
            val total = book.totalChapterNum.coerceAtLeast(cached + pending).coerceAtLeast(1)
            cacheSuffix = when {
                running && pending > 0 -> "缓存${cached.coerceAtMost(total)}/${total}章"
                running -> "缓存中"
                cached > 0 -> "已缓存${cached}章"
                else -> ""
            }
            renderReadFoot()
        }
    }

    /** 三段脚注各自按需刷新：左=最近阅读，右=缓存+已读（墨水屏按格局刷） */
    private fun renderReadFoot() {
        if (binding.tvFootLast.text.toString() != footLastBase) {
            binding.tvFootLast.text = footLastBase
            EinkRefresh.partial(binding.tvFootLast)
        }
        if (binding.tvFootCache.text.toString() != cacheSuffix) {
            binding.tvFootCache.text = cacheSuffix
            EinkRefresh.partial(binding.tvFootCache)
        }
        if (binding.tvFootRead.text.toString() != footReadBase) {
            binding.tvFootRead.text = footReadBase
            EinkRefresh.partial(binding.tvFootRead)
        }
    }

    /** 本机局域网 IP + 传书端口，格式「192.168.1.5:1122」 */
    private fun buildWebAddress(): String {
        val address = NetworkUtils.getLocalIPAddress()
            ?: return getString(R.string.today_web_no_ip)
        val port = getPrefInt(PreferKey.webPort, 1122)
            .let { if (it in 1024..65530) it else 1122 }
        return getString(R.string.today_web_addr, address.hostAddress, port)
    }

    // ---------- 分钟级刷新区 ----------

    private fun upClock() {
        val c = Calendar.getInstance()
        val week = "日一二三四五六"[c.get(Calendar.DAY_OF_WEEK) - 1]
        val lunar = ChineseCalendar.of(c)
        // 方案O + R4：星期+年份右上角右挂；日历行 = 公历(粗) + 1dp 竖线 + 农历(灰)
        val gongText = String.format(
            Locale.CHINA, "%d月%d日",
            c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)
        )
        val nongText = "农历" + ChineseCalendar.monthDayText(lunar) + " · " + ChineseCalendar.yearZodiacText(lunar)
        val weekText = "星期$week"
        val yearText = String.format(Locale.CHINA, "%d", c.get(Calendar.YEAR))
        val timeText = String.format(
            Locale.CHINA, "%02d:%02d",
            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE)
        )
        // 值没变就不重绘：墨水屏上每次刷新都会触发一次重绘/局刷。
        if (binding.tvDateGong.text.toString() != gongText) binding.tvDateGong.text = gongText
        if (binding.tvDateNong.text.toString() != nongText) binding.tvDateNong.text = nongText
        if (binding.tvDayOfWeek.text.toString() != weekText) binding.tvDayOfWeek.text = weekText
        if (binding.tvYearTag.text.toString() != yearText) binding.tvYearTag.text = yearText
        if (lastClockText != timeText) {
            lastClockText = timeText
            binding.tvTime.typeface = segmentTypeface
            binding.tvTime.text = timeText
            // DSEG7 字形里 '1' 的墨迹贴在格子右侧，首位为 1 时整串看着偏右。
            // 整体左移 36dp，使 "10:00" 的可视左边缘与 "09:32" 对齐（advance 不变，仅平移墨迹）。
            val shiftPx = if (timeText.startsWith('1')) -36f * resources.displayMetrics.density else 0f
            if (binding.tvTime.translationX != shiftPx) binding.tvTime.translationX = shiftPx
            EinkRefresh.partial(binding.tvTime)
        }
    }

    /** 电量：胶囊内嵌百分比数字（充电带闪电），≤15% 空壳 + 数字加粗 */
    private fun upBattery(percent: Int) {
        if (binding.ivBattery.percent != percent) {
            binding.ivBattery.percent = percent
            EinkRefresh.partial(binding.llBattery)
        }
    }

    /** 网络状态：仅图标。WiFi 常显（连黑断灰），移动信号仅蜂窝连接时显示 */
    private fun upWifi() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val online = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true

        // WiFi 图标：连接=黑，断开=灰
        val wifiColor = ContextCompat.getColor(
            this, if (wifi && online) R.color.today_ink else R.color.today_ink3
        )
        // 移动信号：仅全屏且蜂窝连接时显示，黑色；否则隐藏
        val showCell = fullscreenOn && cellular && online && !wifi
        val cellColor = ContextCompat.getColor(this, R.color.today_ink)

        if (lastWifiOnline != online || lastWifiConnected != wifi || lastCellShown != showCell) {
            lastWifiOnline = online
            lastWifiConnected = wifi
            lastCellShown = showCell
            binding.ivWifi.imageTintList = ColorStateList.valueOf(wifiColor)
            binding.ivSignal.visibility = if (showCell) View.VISIBLE else View.GONE
            if (showCell) binding.ivSignal.imageTintList = ColorStateList.valueOf(cellColor)
            EinkRefresh.partial(binding.ivWifi)
        }
    }

    /**
     * 桌面全屏：隐藏状态栏，让桌面占满整块墨水屏。
     * API 27 上 FLAG_FULLSCREEN 是同步可靠的写法；兼容层的 hide() 在冷启动
     * window 未就绪时会被系统忽略，导致 prefs=true 但状态栏仍在。
     */
    private fun applyFullscreen() {
        val on = getPrefBoolean(KEY_FULLSCREEN, false)
        fullscreenOn = on
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
        applyStatusIcons()
    }

    /**
     * 左下角状态图标（电池 + 网络）只在全屏时显示。
     * 非全屏时系统状态栏自带电池与 WiFi，桌面底部再来一份属于重复信息。
     * 用 INVISIBLE 而不是 GONE：底部这一行的高度不变，整页不重新排版，
     * 墨水屏上不会出现内容整体位移与残影；右下角「上滑 · 全部应用」提示照常显示。
     */
    private fun applyStatusIcons() {
        val statusTarget = if (fullscreenOn) View.VISIBLE else View.GONE
        val readTarget = if (fullscreenOn) View.GONE else View.VISIBLE
        if (!fullscreenOn) binding.ivSignal.visibility = View.GONE
        if (binding.llStatusIcons.visibility == statusTarget &&
            binding.tvTodayReadFoot.visibility == readTarget
        ) return
        binding.llStatusIcons.visibility = statusTarget
        binding.tvTodayReadFoot.visibility = readTarget
        EinkRefresh.partial(binding.flBottomLeft)
    }

    // ---------- 事件级刷新区 ----------

    private fun refreshBook() {
        lifecycleScope.launch {
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
            val (book, todayMs) = withContext(Dispatchers.IO) {
                val b = runCatching { appDb.bookDao.lastReadBook }.getOrNull()
                val ms = runCatching { appDb.readRecordDayDao.sumByDate(today) }.getOrDefault(0L)
                b to ms
            }
            showBook(book)
            upTodayReadFoot(todayMs)
        }
    }

    private fun upTodayReadFoot(todayMs: Long) {
        val totalMin = (todayMs / 60_000L).toInt()
        val text = when {
            totalMin >= 60 -> {
                val h = totalMin / 60
                val m = totalMin % 60
                if (m > 0) "今日已读 ${h}小时${m}分钟" else "今日已读 ${h}小时"
            }
            else -> "今日已读 ${totalMin} 分钟"
        }
        if (binding.tvTodayReadFoot.text != text) {
            binding.tvTodayReadFoot.text = text
            if (binding.tvTodayReadFoot.visibility == View.VISIBLE) {
                EinkRefresh.partial(binding.tvTodayReadFoot)
            }
        }
    }

    private fun showBook(book: Book?) {
        currentBook = book
        if (book == null) {
            binding.tvBookTitle.setText(R.string.today_no_book_title)
            binding.tvContinueSub.setText(R.string.today_no_book)
            footLastBase = ""
            footReadBase = ""
            cacheSuffix = ""
            renderReadFoot()
            setReadingProgress(0)
            return
        }
        // 裸书名：不用《》，竖线锚点承担「当前书籍」的层级
        binding.tvBookTitle.text = book.name
        val total = book.totalChapterNum.coerceAtLeast(1)
        val percent = ((book.durChapterIndex + 1) * 100 / total).coerceIn(0, 100)
        // 副标题格式「第N章 章节名」。站点标题本身多为该格式，直接展示；
        // 卷标题/番外等无章号的用「第N章」兜底，避免出现纯卷名。
        val rawTitle = book.durChapterTitle?.trim().orEmpty()
        val chapter = if (rawTitle.matches(Regex("第.+章.*"))) {
            rawTitle
        } else {
            "第${book.durChapterIndex + 1}章"
        }
        binding.tvContinueSub.text = chapter
        footLastBase = "最近阅读·${formatLastRead(book.durChapterTime)}"
        footReadBase = "已读${percent}%"
        upCacheProgress()
        setReadingProgress((percent / 10).coerceIn(0, 10))
        EinkRefresh.partial(binding.llProgress)
    }

    private fun setReadingProgress(filled: Int) {
        progressBlocks.forEachIndexed { i, v ->
            val res = if (i < filled) R.drawable.today_progress_fill else R.drawable.today_progress_empty
            if (v.tag != res) {
                v.background = ContextCompat.getDrawable(this, res)
                v.tag = res
            }
        }
    }

    private fun formatLastRead(time: Long): String {
        if (time <= 0L) return "未知"
        val now = Calendar.getInstance()
        val then = Calendar.getInstance().apply { timeInMillis = time }
        val hm = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(time))
        return when {
            now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
                now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR) -> "今天$hm"
            now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
                now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR) == 1 -> "昨天$hm"
            else -> SimpleDateFormat("MM/dd HH:mm", Locale.CHINA).format(Date(time))
        }
    }
}
