package io.legado.app.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import io.legado.app.help.BatteryLogHelper

/**
 * 耗电日志的定时采样器。
 *
 * 用 AlarmManager.setAndAllowWhileIdle 每 [BatteryLogHelper.SAMPLE_INTERVAL_MIN] 分钟
 * 触发一次，收到后读一次电流并写入 CSV，然后排下一次。
 * 刻意不用常驻前台服务——那样本身就会耗电，且 E-ink 设备不需要秒级数据。
 */
class BatteryLogReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BatteryLog"
        private const val REQ = 2001

        /** 安排下一次采样；已安排过则覆盖（同 requestCode + UPDATE_CURRENT） */
        fun schedule(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = pendingIntent(context)
            val triggerAt = SystemClock.elapsedRealtime() +
                    BatteryLogHelper.SAMPLE_INTERVAL_MIN * 60_000L
            runCatching {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }.onFailure {
                Log.w(TAG, "schedule failed: ${it.message}")
            }
        }

        /** 取消定时采样 */
        fun cancel(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            runCatching { am.cancel(pendingIntent(context)) }
        }

        private fun pendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, BatteryLogReceiver::class.java)
            return PendingIntent.getBroadcast(
                context, REQ, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        Log.i(TAG, "sample tick")
        // 采样与清理都放后台，避免阻塞广播
        Thread {
            runCatching {
                BatteryLogHelper.record(context)
                // 每 96 次（约 24 小时）清理一次过期数据
                if (System.currentTimeMillis() % 96 == 0L) {
                    BatteryLogHelper.prune(context)
                }
            }.onFailure { Log.w(TAG, "tick failed: ${it.message}") }
            // 无论成功与否都排下一次，避免链条断掉
            schedule(context)
        }.start()
    }
}
