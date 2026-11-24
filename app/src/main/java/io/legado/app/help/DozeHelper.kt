package io.legado.app.help

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Doze 启用助手。
 *
 * 背景：SC801 的 ROM 在编译期把 doze 禁用（mLightEnabled=false / mDeepEnabled=false），
 * 设备从不进入深度空闲，息屏后 CPU 空转不睡（待机放电 Idle 项占约 34%）。
 * 运行期执行 `dumpsys deviceidle enable all` 可临时开启，但重启后失效，
 * 因此需要在每次开机后重新执行一次（App 是 HOME 桌面，开机即启动）。
 *
 * 需要 root：通过 su 执行 dumpsys。无 root 时静默跳过，不影响其它功能。
 */
object DozeHelper {
    private const val TAG = "DozeHelper"
    private const val CMD_ENABLE = "dumpsys deviceidle enable all"
    private const val CMD_CHECK = "dumpsys deviceidle enabled"

    /** 当前 doze 是否已启用（1=启用，0=禁用） */
    fun isEnabled(): Boolean {
        val out = runSu(CMD_CHECK)
        Log.e(TAG, "check -> ${out?.trim()}")
        return out?.trim()?.startsWith("1") == true
    }

    /**
     * 启用 doze。已有 root 且当前未启用时才执行，避免每次开机多跑命令。
     * @return true 表示执行后处于启用状态
     */
    fun ensureEnabled(): Boolean {
        Log.e(TAG, "ensureEnabled start")
        if (isEnabled()) {
            Log.e(TAG, "already enabled")
            return true
        }
        val r = runSu(CMD_ENABLE)
        Log.e(TAG, "enable cmd out=$r")
        val ok = isEnabled()
        Log.e(TAG, "enable result=$ok")
        return ok
    }

    private fun runSu(cmd: String): String? = runCatching {
        val process = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
        val out = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
        val err = BufferedReader(InputStreamReader(process.errorStream)).use { it.readText() }
        val code = process.waitFor()
        Log.e(TAG, "su[$cmd] exit=$code err=${err.take(120)}")
        out
    }.onFailure {
        Log.e(TAG, "su failed: ${it.javaClass.simpleName}: ${it.message}")
    }.getOrNull()
}
