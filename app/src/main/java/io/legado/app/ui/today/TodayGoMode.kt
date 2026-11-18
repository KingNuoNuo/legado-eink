package io.legado.app.ui.today

import android.app.ActivityManager
import android.content.Context
import io.legado.app.BuildConfig

/**
 * Android Go / 低内存设备判定。
 *
 * 两条判定路径：
 *  1. 构建期 -PgoMode=true  -> BuildConfig.GO_MODE = true（强制走轻量路径）
 *  2. 运行期 ActivityManager.isLowRamDevice()（Android Go 恒为 true）
 *
 * 之所以要单独识别：Legado 的 Application.onCreate 会在冷启动时拉起
 * 简繁词典、WebDAV 同步、缓存清理等重活，而桌面是常驻 HOME 进程，
 * 被系统回收后每次按 HOME 都要重跑一遍，Go 设备上会明显卡顿。
 */
object TodayGoMode {

    fun isGo(context: Context): Boolean {
        if (BuildConfig.GO_MODE) return true
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.isLowRamDevice == true
        }.getOrDefault(false)
    }
}
