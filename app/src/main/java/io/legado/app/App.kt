package io.legado.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import com.jeremyliao.liveeventbus.LiveEventBus
import io.legado.app.base.AppContextWrapper
import io.legado.app.constant.AppConst.channelIdDownload
import io.legado.app.constant.AppConst.channelIdFnReaderSync
import io.legado.app.constant.AppConst.channelIdReadAloud
import io.legado.app.constant.AppConst.channelIdWeb
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.help.CrashHandler
import io.legado.app.help.DefaultData
import io.legado.app.help.LifecycleHelp
import io.legado.app.help.RuleBigDataHelp
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ThemeConfig.applyDayNight
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.http.ObsoleteUrlFactory
import io.legado.app.help.http.okHttpClient
import io.legado.app.help.source.SourceHelp
import io.legado.app.help.storage.Backup
import io.legado.app.ui.today.TodayGoMode
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.putPrefBoolean
import kotlinx.coroutines.launch
import splitties.init.appCtx
import splitties.systemservices.notificationManager
import java.net.URL
import java.util.concurrent.TimeUnit

// minSdk 24 已原生支持多 dex，不再需要 MultiDexApplication
class App : Application() {

    private lateinit var oldConfig: Configuration

    override fun onCreate() {
        // 首次启动导入内置高亮规则（12 条常用规则）
        Thread {
            runCatching { io.legado.app.help.HighlightRuleImporter.ensureDefaultRules() }
        }.start()
        super.onCreate()
        // Android Go / 低 RAM 设备：桌面是常驻 HOME 进程，被回收后每次按 HOME 都会重跑 onCreate，
        // 所以冷启动的非必要重活一律延后或关闭（详见 TODAY_LAUNCHER.md 的裁剪清单）。
        val go = TodayGoMode.isGo(this)
        oldConfig = Configuration(resources.configuration)
        CrashHandler(this)
        createNotificationChannels()
        applyDayNight(this)
        LiveEventBus.config()
            .lifecycleObserverAlwaysActive(true)
            .autoClear(false)
        // 所有书源解析日志镜像进 AppLog，修复下拉菜单「日志」为空
        io.legado.app.model.Debug.addLogListener(
            io.legado.app.ui.book.search.AppLogMirror
        )
        registerActivityLifecycleCallbacks(LifecycleHelp)
        defaultSharedPreferences.registerOnSharedPreferenceChangeListener(AppConfig)
        // 墨水屏：接入厂商 SwtconControl 做真实波形刷新（仅 SPRD SC801/SC803，其它机型自动跳过）
        io.legado.app.ui.widget.eink.EinkSwtconBridge.install()
        // 息屏自动断 WiFi：动态注册（SCREEN_OFF/ON 是保护广播，静态注册在部分 ROM 不生效）。
        // 接收器首行判断开关，开关关闭时几乎零开销；不轮询、不常驻服务。
        registerReceiver(
            io.legado.app.receiver.ScreenWifiReceiver(),
            android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_SCREEN_OFF)
                addAction(android.content.Intent.ACTION_SCREEN_ON)
            }
        )
        DefaultData.upVersion()
        // 耗电日志：每次启动按开关重新安排 15 分钟采样（AlarmManager 会随进程死亡丢失，
        // 本 App 是 HOME 桌面，开机必启，所以在这里复位即可）。
        if (io.legado.app.receiver.BatteryLogReceiver.isEnabled(this)) {
            io.legado.app.receiver.BatteryLogReceiver.schedule(this)
            Thread { runCatching { io.legado.app.help.BatteryLogHelper.record(this) } }.start()
        }
        Coroutine.async {
            URL.setURLStreamHandlerFactory(ObsoleteUrlFactory(okHttpClient))
            // 开机启用 doze：ROM 编译期禁用了深度空闲，需每次开机用 root 重新开启。
            // 无 root 时静默跳过。放在 IO 线程，不阻塞冷启动。
            // 注意：结果写入 SP，避免 R8 认为调用无副作用而整体优化掉。
            val dozeOk = io.legado.app.help.DozeHelper.ensureEnabled()
            putPrefBoolean("dozeEnabledByApp", dozeOk)
            if (!go) {
                clearExpiredCaches()
                // 调整排序序号
                SourceHelp.adjustSortNumber()
                // 阅读进度云同步已改为纯手动：冷启动不再自动全量下载，
                // 需要时在「备份与恢复 → 拉取阅读进度」手动触发。
            } else {
                // Go 设备跳过冷启动重活，延后到空闲期按天清理，防止缓存表与磁盘无限膨胀
                kotlinx.coroutines.delay(45_000L)
                val lastClean = defaultSharedPreferences.getLong("goLastCacheCleanAt", 0L)
                val now = System.currentTimeMillis()
                if (now - lastClean >= TimeUnit.DAYS.toMillis(1)) {
                    clearExpiredCaches()
                    defaultSharedPreferences.edit().putLong("goLastCacheCleanAt", now).apply()
                }
            }
        }
    }

    private suspend fun clearExpiredCaches() {
        runCatching { appDb.cacheDao.clearDeadline(System.currentTimeMillis()) }
        if (getPrefBoolean(PreferKey.autoClearExpired, true)) {
            val clearTime = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
            runCatching { appDb.searchBookDao.clearExpired(clearTime) }
        }
        runCatching { RuleBigDataHelp.clearInvalid() }
        runCatching { BookHelp.clearInvalidCache() }
        runCatching { Backup.clearCache() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        io.legado.app.model.ImageProvider.trimMemory(level)
        runCatching { com.bumptech.glide.Glide.get(this).trimMemory(level) }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        io.legado.app.model.ImageProvider.bitmapLruCache.evictAll()
        runCatching { com.bumptech.glide.Glide.get(this).clearMemory() }
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppContextWrapper.wrap(base))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val diff = newConfig.diff(oldConfig)
        if ((diff and ActivityInfo.CONFIG_UI_MODE) != 0) {
            applyDayNight(this)
        }
        oldConfig = Configuration(newConfig)
    }

    /**
     * 尝试在安装了GMS的设备上(GMS或者MicroG)使用GMS内置的Conscrypt
     * 作为首选JCE提供程序，而使Okhttp在低版本Android上
     * 能够启用TLSv1.3
     * https://f-droid.org/zh_Hans/2020/05/29/android-updates-and-tls-connections.html
     * https://developer.android.google.cn/reference/javax/net/ssl/SSLSocket
     *
     * @param context
     * @return
     */
    private fun installGmsTlsProvider(context: Context) {
        try {
            val gms = context.createPackageContext(
                "com.google.android.gms",
                CONTEXT_INCLUDE_CODE or CONTEXT_IGNORE_SECURITY
            )
            gms.classLoader
                .loadClass("com.google.android.gms.common.security.ProviderInstallerImpl")
                .getMethod("insertProvider", Context::class.java)
                .invoke(null, gms)
        } catch (e: java.lang.Exception) {
            e.printStackTrace()
        }
    }

    /**
     * 创建通知ID
     */
    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val downloadChannel = NotificationChannel(
            channelIdDownload,
            getString(R.string.action_download),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
            importance = NotificationManager.IMPORTANCE_LOW
        }

        val readAloudChannel = NotificationChannel(
            channelIdReadAloud,
            getString(R.string.read_aloud),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
            importance = NotificationManager.IMPORTANCE_LOW
        }

        val webChannel = NotificationChannel(
            channelIdWeb,
            getString(R.string.web_service),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
            importance = NotificationManager.IMPORTANCE_LOW
        }

        // FnReader 书源同步结果独立通道：IMPORTANCE_DEFAULT，用户可在系统里单独关闭，
        // 不会被「FnReader 手机解析」的 LOW 前台常驻通知覆盖。
        val fnReaderSyncChannel = NotificationChannel(
            channelIdFnReaderSync,
            "FnReader 同步结果",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "书源首次合并、增量上传/下载/删除的结果"
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }

        //向notification manager 提交channel
        notificationManager.createNotificationChannels(
            listOf(
                downloadChannel,
                readAloudChannel,
                webChannel,
                fnReaderSyncChannel
            )
        )
    }

}
