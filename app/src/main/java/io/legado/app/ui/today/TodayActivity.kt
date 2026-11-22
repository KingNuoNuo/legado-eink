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
import android.telephony.TelephonyManager
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.AppContextWrapper
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.databinding.ActivityTodayBinding
import io.legado.app.help.AppWebDav
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.dialogs.alert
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
 *  - 分钟级：tvDateBig / tvWeek / tvTime / 电量块 / WiFi 状态
 *  - 事件级：「正在读」只在 onResume / onNewIntent（合上书回到桌面）时更新
 *  - 常驻静态：快捷入口、留白、底部状态，永不定时重绘
 */
class TodayActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTodayBinding
    private val progressBlocks = ArrayList<View>()
    private var lastBatteryLow: Boolean? = null
    private var downY = 0f
    private var downX = 0f
    private var swipeConsumed = false
    /** 起点是否落在当前手势方案要求的屏幕边缘带内 */
    private var fromEdge = false
    private var lastWifiOnline: Boolean? = null
    private var lastSendRunning: Boolean? = null
    /** 听书格子当前是否反色（朗读中） */
    private var aloudActive: Boolean? = null
    /** 同步进行中，防重复点击 */
    private var syncing = false
    private var appliedFontScale = -1f
    private var fullscreenOn = false
    /** 数码管上次绘制的 HH:mm，避免每分钟重复 invalidate */
    private var lastClockText: String? = null
    /** DSEG7 Classic 数码管字体（assets/font），只含数字与冒号等 */
    private val segmentTypeface by lazy {
        Typeface.createFromAsset(assets, "font/DSEG7Classic-Regular.ttf")
    }

    companion object {
        private const val KEY_FULLSCREEN = "todayFullscreen"
        private const val KEY_WEB_ADDR = "todayWebAddr"

        /** 进入「全部应用」的手势方案：0 下边缘上滑 / 1 左边缘右滑 / 2 右边缘左滑 */
        const val KEY_DRAWER_GESTURE = "todayDrawerGesture"
        const val GESTURE_BOTTOM = 0
        const val GESTURE_LEFT = 1
        const val GESTURE_RIGHT = 2
        /** 边缘触发带宽度占对应屏幕边长的比例 */
        private const val EDGE_RATIO = 0.18f
        /** 触发所需最小滑动距离 */
        private const val SWIPE_MIN_DP = 56
        /** 允许的侧向偏差，超过视为斜划不触发 */
        private const val SWIPE_TOLERANCE_DP = 120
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
        // 系统「应用列表」键由 QQReader 空壳转发到这里，按设置打开对应页面
        handleHomeKeyAction(intent)
    }

    override fun onResume() {
        super.onResume()
        // 兜底：从「全部应用」返回时清掉手势标志，确保桌面触摸立刻恢复可用
        swipeConsumed = false
        fromEdge = false
        // 手势方案可能在设置里改过，回到桌面时应用一次（含底部提示文字）
        applyDrawerGesture()
        // 朗读可能在后台被暂停/停止，回到桌面同步一次格子状态
        upAloudState()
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
                "apps" -> openDrawer()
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
        // 继续读：主卡片整块可点；不传 bookUrl，回退到 appDb.bookDao.lastReadBook
        EinkRefresh.attachTap(binding.qReadCard) { startActivity<ReadBookActivity>() }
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
        EinkRefresh.attachTap(binding.tvSwipeHint) { openDrawer() }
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
            setSyncState(
                if (failed) R.string.today_sync_fail else R.string.today_sync_done,
                false,
                autoReset = true
            )
        }.onError {
            syncing = false
            setSyncState(R.string.today_sync_fail, false, autoReset = true)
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
        active: Boolean
    ) {
        val ink = ContextCompat.getColor(this, R.color.today_ink)
        val paper = ContextCompat.getColor(this, R.color.today_paper)
        cell.background = if (active) {
            ColorDrawable(ink)
        } else {
            ContextCompat.getDrawable(this, R.drawable.today_cell_line)
        }
        label.setTextColor(if (active) paper else ink)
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
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val metrics = resources.displayMetrics
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 新手势开始，恢复可响应状态（防假死的关键）
                swipeConsumed = false
                downY = ev.y
                downX = ev.x
                fromEdge = when (drawerGesture()) {
                    GESTURE_LEFT -> ev.x <= metrics.widthPixels * EDGE_RATIO
                    GESTURE_RIGHT -> ev.x >= metrics.widthPixels * (1 - EDGE_RATIO)
                    else -> ev.y >= metrics.heightPixels * (1 - EDGE_RATIO)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (!swipeConsumed && fromEdge && swipedEnough(ev)) {
                    swipeConsumed = true
                    // 让按住的子 View 复原，避免残留按下高亮或误触发点击
                    val cancel = MotionEvent.obtain(ev)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    openDrawer()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                swipeConsumed = false
                fromEdge = false
            }
        }
        // 仅吃掉「同一次手势」判定后的残余事件
        if (swipeConsumed) return true
        return super.dispatchTouchEvent(ev)
    }

    /** 当前手势方案：每次读偏好，设置页改完立即生效 */
    private fun drawerGesture(): Int =
        getPrefInt(KEY_DRAWER_GESTURE, GESTURE_BOTTOM)

    /** 是否已达到当前方案要求的滑动方向与距离 */
    private fun swipedEnough(ev: MotionEvent): Boolean {
        val dx = ev.x - downX
        val dy = ev.y - downY
        val min = dp(SWIPE_MIN_DP)
        val tolerance = dp(SWIPE_TOLERANCE_DP)
        return when (drawerGesture()) {
            GESTURE_LEFT -> dx > min && kotlin.math.abs(dy) < tolerance
            GESTURE_RIGHT -> -dx > min && kotlin.math.abs(dy) < tolerance
            else -> -dy > min && kotlin.math.abs(dx) < tolerance
        }
    }

    /** 应用当前手势方案：同步底部提示文字的方向 */
    private fun applyDrawerGesture() {
        binding.tvSwipeHint.setText(
            when (drawerGesture()) {
                GESTURE_LEFT -> R.string.today_swipe_hint_left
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

    private fun openDrawer() {
        startActivity(Intent(this, AppDrawerActivity::class.java))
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
     * 传书按钮状态 + 留白区地址。
     * 服务运行时按钮反色（黑底白字）、留白区显示「IP:端口」；关闭时复原、留白清空。
     */
    private fun upSendState(host: String? = null) {
        val running = WebService.isRun
        // 按钮外观只在运行状态真正切换时重设，避免同一状态重复回调触发局刷
        if (lastSendRunning != running) {
            val ink = ContextCompat.getColor(this, R.color.today_ink)
            val paper = ContextCompat.getColor(this, R.color.today_paper)
            binding.qSend.background = if (running) {
                ColorDrawable(ink)
            } else {
                ContextCompat.getDrawable(this, R.drawable.today_cell_line)
            }
            binding.tvQuickSend.setTextColor(if (running) paper else ink)
            binding.ivQuickSend.imageTintList = ColorStateList.valueOf(if (running) paper else ink)
            lastSendRunning = running
            EinkRefresh.partial(binding.qSend)
        }

        if (running) {
            // 优先用服务广播里的完整地址，其次实时取本机 IP + 端口
            val addr = host?.takeIf { it.isNotBlank() && it != "null" }
                ?: buildWebAddress()
            if (binding.tvIdleHint.text.toString() != addr) {
                binding.tvIdleHint.text = addr
                EinkRefresh.partial(binding.tvIdleHint)
            }
        } else if (binding.tvIdleHint.text.isNotEmpty()) {
            binding.tvIdleHint.text = ""
            EinkRefresh.partial(binding.tvIdleHint)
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
        val dateText = String.format(
            Locale.CHINA, "%d年%d月%d日",
            c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)
        )
        val week = "日一二三四五六"[c.get(Calendar.DAY_OF_WEEK) - 1]
        val weekText = "星期$week"
        val lunar = ChineseCalendar.of(c)
        val lunarDay = "农历" + ChineseCalendar.monthDayText(lunar)
        val lunarYear = ChineseCalendar.yearZodiacText(lunar)
        val timeText = String.format(
            Locale.CHINA, "%02d:%02d",
            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE)
        )
        // 值没变就不重绘：墨水屏上每次刷新都会触发一次重绘/局刷。
        if (binding.tvDateBig.text.toString() != dateText) binding.tvDateBig.text = dateText
        if (binding.tvWeek.text.toString() != weekText) binding.tvWeek.text = weekText
        if (binding.tvLunarDay.text.toString() != lunarDay) binding.tvLunarDay.text = lunarDay
        if (binding.tvLunarYear.text.toString() != lunarYear) binding.tvLunarYear.text = lunarYear
        if (lastClockText != timeText) {
            lastClockText = timeText
            binding.tvTime.typeface = segmentTypeface
            binding.tvTime.text = timeText
            EinkRefresh.partial(binding.tvTime)
        }
    }

    /** 电量：胶囊描边 + 按比例填充；≤15% 只留空壳并把数字加粗 */
    private fun upBattery(percent: Int) {
        val percentText = "$percent%"
        if (binding.tvBattery.text.toString() != percentText) {
            binding.tvBattery.text = percentText
        }
        val low = percent <= 15
        if (low != lastBatteryLow) {
            lastBatteryLow = low
            binding.tvBattery.typeface = if (low) {
                Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            } else {
                Typeface.MONOSPACE
            }
        }
        if (binding.ivBattery.percent != percent) {
            binding.ivBattery.percent = percent
            EinkRefresh.partial(binding.llBattery)
        }
    }

    /** 网络状态：复用右侧槽位，按当前实际网络显示 WiFi / 移动网络 / 未连接 */
    private fun upWifi() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val online = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true

        val labelRes = when {
            wifi -> R.string.today_wifi_on
            online && cellular -> {
                // 4G/5G 尽力而为：取不到精确代际就退化为「移动网络」
                val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                when (runCatching { tm?.networkType }.getOrNull()) {
                    TelephonyManager.NETWORK_TYPE_NR -> R.string.today_net_mobile_5g
                    TelephonyManager.NETWORK_TYPE_LTE -> R.string.today_net_mobile_4g
                    else -> R.string.today_net_mobile
                }
            }
            else -> R.string.today_wifi_off
        }
        val labelText = getString(labelRes)
        if (binding.tvWifiState.text.toString() != labelText) {
            binding.tvWifiState.setText(labelRes)
            EinkRefresh.partial(binding.tvWifiState)
        }
        // 图标着色只在联网状态变化时改，避免每次都触发图标重绘
        if (lastWifiOnline != online) {
            lastWifiOnline = online
            binding.ivWifi.imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(
                    this,
                    if (online) R.color.today_ink else R.color.today_ink3
                )
            )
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
    }

    // ---------- 事件级刷新区 ----------

    private fun refreshBook() {
        lifecycleScope.launch {
            val book = runCatching {
                withContext(Dispatchers.IO) { appDb.bookDao.lastReadBook }
            }.getOrNull()
            showBook(book)
        }
    }

    private fun showBook(book: Book?) {
        if (book == null) {
            binding.tvBookTitle.setText(R.string.today_no_book_title)
            binding.tvBookMeta.setText(R.string.today_no_book)
            binding.tvReadFoot.text = ""
            setReadingProgress(0)
            return
        }
        binding.tvBookTitle.text = "《${book.name}》"
        val total = book.totalChapterNum.coerceAtLeast(1)
        val percent = ((book.durChapterIndex + 1) * 100 / total).coerceIn(0, 100)
        val chapter = book.durChapterTitle?.trim()?.take(14)?.takeIf { it.isNotEmpty() }
            ?: "第 ${book.durChapterIndex + 1} 章"
        binding.tvBookMeta.text = chapter
        binding.tvReadFoot.text = "已读 $percent%　·　上次 ${formatLastRead(book.durChapterTime)}"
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
                now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR) -> "今天 $hm"
            now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
                now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR) == 1 -> "昨天 $hm"
            else -> SimpleDateFormat("MM/dd HH:mm", Locale.CHINA).format(Date(time))
        }
    }
}
