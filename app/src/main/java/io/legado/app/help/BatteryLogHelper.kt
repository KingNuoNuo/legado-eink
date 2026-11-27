package io.legado.app.help

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 独立耗电记录。
 *
 * 背景：这台 SC801 的 ROM 精简了 batterystats（Discharge step 记录为空），
 * 且 power_profile.xml 电流模型不全，导致大量耗电被计入 Unaccounted（实测一次
 * 9 小时待机里 Unaccounted 占 168 mAh / 总掉电 259 mAh）。改 power_profile 需要
 * 重打包 framework-res，风险高且不省电，所以这里绕开 Android 的统计模型，直接
 * 记录硬件电流计的读数。
 *
 * 数据来源分两层，互为兜底：
 *   1. BatteryManager 的 BATTERY_CHANGED（等级/电压/温度，无需任何权限，最可靠）
 *   2. sysfs /sys/class/power_supply/battery/ 的 current_now、charge_counter
 *      （芯片直读的真实电流与库仑计；直读被 SELinux 拦时退回 su）
 *
 * 采样由 AlarmManager 每 15 分钟触发一次（setAndAllowWhileIdle），
 * 单次只读几个文件，开销约 1-2ms，对续航影响可忽略。
 * 数据以 CSV 追加写入私有目录，保留最近 7 天。
 */
object BatteryLogHelper {
    private const val TAG = "BatteryLog"
    private const val CSV_NAME = "battery_log.csv"
    private const val MAX_KEEP_DAYS = 7
    /** 采样间隔（分钟） */
    const val SAMPLE_INTERVAL_MIN = 15

    private const val SYSFS = "/sys/class/power_supply/battery"

    data class Sample(
        val ts: Long,
        /** 放电电流 mA（放电为正，充电为负），null 表示读不到 */
        val currentMa: Int?,
        val voltageMv: Int?,
        val capacity: Int,
        /** 库仑计 μAh，null 表示读不到 */
        val chargeUah: Long?,
        val tempC: Float?,
        val screenOn: Boolean,
        val deviceIdle: Boolean,
        val charging: Boolean
    )

    /** 统计摘要 */
    data class Summary(
        val sampleCount: Int,
        val hours: Float,
        /** 平均值，仅统计放电样本 */
        val avgCurrentMa: Float?,
        /** 按平均电流估算的满电续航小时数 */
        val estHours: Float?,
        /** 观测到的最大放电电流 */
        val peakCurrentMa: Int?
    )

    private fun csvFile(context: Context) =
        File(context.filesDir, CSV_NAME)

    // ───────────────────────── 采样 ─────────────────────────

    fun sample(context: Context): Sample? {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val screenOn = pm?.isInteractive ?: true
        // isDeviceIdleMode 是公开 API，不需要权限
        val idle = pm?.isDeviceIdleMode ?: false

        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1

        val sticky = context.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val voltage = sticky?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }
        val tempRaw = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL

        val capacity = if (level >= 0) level else {
            // 兜底：从 sysfs 读
            readSysfs("capacity")?.toIntOrNull() ?: return null
        }

        // sysfs 两个值：先直读，失败走 su
        val rawCur = readSysfs("current_now")
        val rawCharge = readSysfs("charge_counter")
        val currentUa = rawCur?.toLongOrNull()
        val chargeUah = rawCharge?.toLongOrNull()

        return Sample(
            ts = System.currentTimeMillis(),
            // current_now 放电为负，这里转成"放电为正"
            currentMa = currentUa?.let { (-it / 1000).toInt() },
            voltageMv = voltage,
            capacity = capacity,
            chargeUah = chargeUah,
            tempC = tempRaw?.let { it / 10f },
            screenOn = screenOn,
            deviceIdle = idle,
            charging = charging
        )
    }

    /**
     * 读 sysfs。直读不行（SELinux）时退回 su 一次性读取。
     * 注意：这里刻意不做 ls/stat，直接 cat——实测 stat 被拒但 cat 可用。
     */
    private fun readSysfs(name: String): String? {
        val path = "$SYSFS/$name"
        runCatching { File(path).readText().trim() }
            .onSuccess { if (it.isNotEmpty()) return it }
        // 退回 su
        return runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat $path"))
            val out = p.inputStream.bufferedReader().use { it.readText() }.trim()
            p.waitFor()
            out.ifEmpty { null }
        }.onFailure {
            Log.w(TAG, "read $name failed: ${it.message}")
        }.getOrNull()
    }

    // ───────────────────────── 存取 ─────────────────────────

    /** 采样并追加到 CSV；返回是否成功 */
    fun record(context: Context): Boolean {
        val s = sample(context) ?: return false
        return runCatching {
            val f = csvFile(context)
            if (!f.exists()) {
                f.writeText("ts,current_ma,voltage_mv,capacity,charge_uah,temp_c,screen_on,idle,charging\n")
            }
            f.appendText(
                listOf(
                    s.ts,
                    s.currentMa ?: "",
                    s.voltageMv ?: "",
                    s.capacity,
                    s.chargeUah ?: "",
                    s.tempC?.let { String.format(Locale.US, "%.1f", it) } ?: "",
                    if (s.screenOn) 1 else 0,
                    if (s.deviceIdle) 1 else 0,
                    if (s.charging) 1 else 0
                ).joinToString(",") + "\n"
            )
            true
        }.onFailure {
            Log.w(TAG, "record failed: ${it.message}")
        }.getOrDefault(false)
    }

    /** 读取最近 N 小时的样本 */
    fun loadRecent(context: Context, hours: Int): List<Sample> {
        val f = csvFile(context)
        if (!f.exists()) return emptyList()
        val since = System.currentTimeMillis() - hours * 3600_000L
        return runCatching {
            f.readLines().drop(1).mapNotNull { line ->
                val c = line.split(",")
                if (c.size < 9) return@mapNotNull null
                val ts = c[0].toLongOrNull() ?: return@mapNotNull null
                if (ts < since) return@mapNotNull null
                Sample(
                    ts = ts,
                    currentMa = c[1].toIntOrNull(),
                    voltageMv = c[2].toIntOrNull(),
                    capacity = c[3].toIntOrNull() ?: return@mapNotNull null,
                    chargeUah = c[4].toLongOrNull(),
                    tempC = c[5].toFloatOrNull(),
                    screenOn = c[6] == "1",
                    deviceIdle = c[7] == "1",
                    charging = c[8] == "1"
                )
            }
        }.getOrDefault(emptyList())
    }

    /** 汇总最近 N 小时 */
    fun summary(context: Context, hours: Int = 24): Summary {
        val list = loadRecent(context, hours)
        if (list.isEmpty()) return Summary(0, 0f, null, null, null)
        val span = (list.last().ts - list.first().ts) / 3600_000f
        val discharge = list.filter { !it.charging && (it.currentMa ?: 0) > 0 }
        val avg = discharge.mapNotNull { it.currentMa }.takeIf { it.isNotEmpty() }
            ?.average()?.toFloat()
        return Summary(
            sampleCount = list.size,
            hours = span,
            avgCurrentMa = avg,
            estHours = avg?.takeIf { it > 0 }?.let { 1900f / it },
            peakCurrentMa = discharge.mapNotNull { it.currentMa }.maxOrNull()
        )
    }

    /** 清理超过保留期的行 */
    fun prune(context: Context) {
        val f = csvFile(context)
        if (!f.exists()) return
        runCatching {
            val cutoff = System.currentTimeMillis() - MAX_KEEP_DAYS * 24 * 3600_000L
            val lines = f.readLines()
            if (lines.size <= 1) return
            val kept = ArrayList<String>(lines.size)
            kept.add(lines.first())
            lines.drop(1).forEach { line ->
                val ts = line.substringBefore(',').toLongOrNull()
                if (ts != null && ts >= cutoff) kept.add(line)
            }
            if (kept.size != lines.size) {
                f.writeText(kept.joinToString("\n", postfix = "\n"))
                Log.i(TAG, "pruned ${lines.size - kept.size} old rows")
            }
        }.onFailure { Log.w(TAG, "prune failed: ${it.message}") }
    }

    /** 清空日志 */
    fun clear(context: Context) {
        runCatching { csvFile(context).delete() }
    }

    /** 摘要的一行文字，供设置页展示 */
    fun summaryText(context: Context): String {
        val s = summary(context, 24)
        if (s.sampleCount == 0) return "暂无记录 · 待机 15 分钟后生成"
        val avg = s.avgCurrentMa
        if (avg == null) return "已记录 ${s.sampleCount} 次 · 无放电样本"
        val est = s.estHours?.let { "${it.toInt()} 小时" } ?: "—"
        return String.format(
            Locale.US,
            "均值 %.0f mA · 预估续航 %s · %d 次采样",
            avg, est, s.sampleCount
        )
    }

    /** 最近一条记录的时间，供调试 */
    fun lastSampleTime(context: Context): String {
        val list = loadRecent(context, 24 * 30)
        val last = list.lastOrNull() ?: return "无"
        return SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(last.ts))
    }
}
