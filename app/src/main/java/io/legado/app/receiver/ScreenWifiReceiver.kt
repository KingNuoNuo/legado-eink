package io.legado.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.wifi.WifiManager
import io.legado.app.service.BaseReadAloudService
import io.legado.app.utils.getPrefBoolean

/**
 * 息屏自动断 WiFi（可选省电功能，默认关闭）。
 *
 * 背景：SC801 的展锐 WiFi 驱动（sprdwl_keep_wakelock）在息屏后持续阻止系统休眠，
 * 而系统 ROM 不执行 wifi_sleep_policy（实测 0/1/2 三档都无法让 WiFi 在息屏时断开），
 * 导致待机放电极快。本接收器在息屏时主动关 WiFi、亮屏时恢复，
 * 从根上掐断驱动保活锁的触发源。
 *
 * 三重豁免（任一成立即不关 WiFi）：
 *   1. 功能开关未开启（默认关，不改变原有行为）
 *   2. 正在充电（方便调试，也与 wifi_sleep_policy=1 的语义一致）
 *   3. 正在朗读（isRun && !pause）或系统中有任何音频在播
 *      —— HTTP TTS 走网络流式，断网会直接掐断朗读；本地 TTS 虽不需网络也一并保护。
 *
 * 只监听 SCREEN_OFF / SCREEN_ON 两个系统广播，不轮询、不常驻服务。
 * 注意：adb over WiFi 会在息屏时断开，这是该功能的正常表现。
 */
class ScreenWifiReceiver : BroadcastReceiver() {

    companion object {
        const val KEY = "todayScreenOffWifiOff"

        /** 记录 WiFi 是否由本接收器关闭：亮屏只恢复自己关的，不覆盖用户手动关闭 WiFi 的意图 */
        @Volatile
        private var disabledByUs = false
    }

    override fun onReceive(context: Context, intent: Intent) {
        val enabled = context.getPrefBoolean(KEY, false)
        val wifi = context.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
        android.util.Log.e("ScreenWifi", "recv=${intent.action} switch=$enabled wifiMgr=${wifi != null}")

        if (wifi == null) return
        when (intent.action) {
            Intent.ACTION_SCREEN_OFF -> {
                if (!enabled || disabledByUs) {
                    android.util.Log.e("ScreenWifi", "skip: enabled=$enabled disabledByUs=$disabledByUs")
                    return
                }
                val exempt = shouldKeepWifi(context)
                android.util.Log.e("ScreenWifi", "exempt=$exempt isWifiOn=${wifi.isWifiEnabled}")
                if (exempt) return
                if (wifi.isWifiEnabled) {
                    // 该 ROM 上 WifiManager.setWifiEnabled 返回 false（被策略拦截），
                    // 改走 shell 的 svc 命令（需 root）。本设备已 root。
                    @Suppress("DEPRECATION")
                    val byApi = wifi.setWifiEnabled(false)
                    val ok = if (byApi) true else runSu("svc wifi disable")
                    android.util.Log.e("ScreenWifi", "disable: api=$byApi su=$ok")
                    disabledByUs = ok
                }
            }
            Intent.ACTION_SCREEN_ON -> {
                android.util.Log.e("ScreenWifi", "screenOn disabledByUs=$disabledByUs")
                // 亮屏兜底：上次缓存任务没跑完（进程被回收过）就重新排队，接着下
                runCatching {
                    io.legado.app.service.CacheBookService.resumePending(context)
                }
                if (disabledByUs) {
                    @Suppress("DEPRECATION")
                    val byApi = wifi.setWifiEnabled(true)
                    if (!byApi) runSu("svc wifi enable")
                    android.util.Log.e("ScreenWifi", "restore: api=$byApi")
                    disabledByUs = false
                }
            }
        }
    }

    /** 通过 su 执行命令；失败返回 false */
    private fun runSu(cmd: String): Boolean = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
        val code = p.waitFor()
        android.util.Log.e("ScreenWifi", "su[$cmd] exit=$code")
        code == 0
    }.onFailure {
        android.util.Log.e("ScreenWifi", "su[$cmd] failed: ${it.message}")
    }.getOrDefault(false)

    private fun shouldKeepWifi(context: Context): Boolean {
        // 充电中不干预
        val battery = context.registerReceiver(
            null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        if (battery != null) {
            val status = battery.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
            val plugged = battery.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0)
            if (status == android.os.BatteryManager.BATTERY_STATUS_CHARGING || plugged != 0) {
                return true
            }
        }
        // 正在朗读：保护 HTTP TTS 的网络流
        if (BaseReadAloudService.isRun && !BaseReadAloudService.pause) return true
        // 正在离线缓存：断网会让下载中断
        if (io.legado.app.model.CacheBook.isRun) return true
        // 兜底：系统里有任何音频在播放
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        return am?.isMusicActive == true
    }
}
