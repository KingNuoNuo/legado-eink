package io.legado.app.ui.today

import android.annotation.SuppressLint
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * E-ink 能力探针（临时诊断页）。
 *
 * 目标：确认普通/特权应用在和厂商 SwtconControl 交互时，到底哪些波形模式真正生效。
 * 结论必须看系统日志（LIBSWTCON "update start wf_mode=X (NAME)"），因为
 * setWaveformMode 对无效模式也返回 OK，不能作为生效依据。
 *
 * 注意：release 版 R8 会剥离 Log.i/w/d/v，所以本页用 Log.e 输出（e 已从剥离列表中移除），
 * 同时把结果写进界面，避免只能依赖 logcat。
 */
class EinkProbeActivity : AppCompatActivity() {

    private val sb = StringBuilder()
    private lateinit var tv: TextView

    companion object {
        private const val TAG = "EinkProbe"
        private const val CB_DESCRIPTOR = "com.eink.swtcon.ISwtconCallback"
        private const val DESCRIPTOR = "com.eink.swtcon.ISwtconControl"

        // AIDL 真实 transaction code（非声明顺序）
        private const val TX_REGISTER_CB = 1
        private const val TX_UNREGISTER_CB = 2
        private const val TX_SET_WAVEFORM = 3
        private const val TX_SET_HANDWRITE = 4
        private const val TX_SET_HANDWRITE_RECTS = 5
        private const val TX_FORCE_REFRESH = 6
        private const val TX_GET_DESCRIPTOR = 1598968902

        private const val WF_A2 = 6
        private const val WF_GLD16 = 5
        private const val WF_GC16 = 2
    }

    /** 回调 Binder：接收系统下发的 handleMessage(msg) */
    private val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == 1) {
                data.enforceInterface(CB_DESCRIPTOR)
                val msg = data.readInt()
                log("[cb] handleMessage($msg)")
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tv = TextView(this).apply {
            textSize = 12f
            setPadding(12, 12, 12, 12)
            setTextColor(0xFF000000.toInt())
        }
        setContentView(ScrollView(this).apply { addView(tv) })
        // 后台线程执行，避免 sleep 阻塞主线程触发 ANR
        Thread {
            runCatching { runProbe() }
                .onFailure { log("探针异常: ${it.javaClass.simpleName}: ${it.message}") }
        }.start()
    }

    @SuppressLint("SetTextI18n")
    private fun log(line: String) {
        sb.append(line).append('\n')
        Log.e(TAG, line)
        runOnUiThread { tv.text = sb.toString() }
    }

    @SuppressLint("PrivateApi")
    private fun runProbe() {
        log("=== EinkProbe 开始 ===")
        log("BRAND=${android.os.Build.BRAND} MODEL=${android.os.Build.MODEL} SDK=${android.os.Build.VERSION.SDK_INT}")
        log("uid=${android.os.Process.myUid()}  pkg=$packageName")

        val binder: IBinder? = runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            sm.getMethod("getService", String::class.java)
                .invoke(null, "SwtconControl") as? IBinder
        }.onFailure { log("反射 ServiceManager 失败: ${it.javaClass.simpleName}") }.getOrNull()

        if (binder == null) {
            log("[1] getService = null → 不可达")
            return
        }
        log("[1] getService OK, alive=${binder.isBinderAlive}")
        log("[2] " + call(binder, TX_GET_DESCRIPTOR) { })

        // ---- A. 注册回调前的基线：GC16 应当不执行 ----
        log("\n--- A. 注册回调前 ---")
        log("GC16(2): " + call(binder, TX_SET_WAVEFORM) { it.writeInt(WF_GC16); it.writeInt(0) })
        Thread.sleep(600)

        // ---- B. 注册 ISwtconCallback ----
        log("\n--- B. 注册 ISwtconCallback ---")
        log("registerCallback: " + call(binder, TX_REGISTER_CB) { it.writeStrongBinder(callback) })
        Thread.sleep(600)

        // ---- C. 注册后重测关键模式 ----
        log("\n--- C. 注册回调后重测 ---")
        for ((name, mode) in listOf(
            "GC16" to WF_GC16,
            "GLD16" to WF_GLD16,
            "A2" to WF_A2,
        )) {
            log("$name($mode): " + call(binder, TX_SET_WAVEFORM) { it.writeInt(mode); it.writeInt(0) })
            Thread.sleep(500)
        }

        // ---- D. 扩展扫描 1..20，找 INIT / DU 等未知编号 ----
        log("\n--- D. 模式扫描 1..20 (dither=1) ---")
        for (mode in 1..20) {
            call(binder, TX_SET_WAVEFORM) { it.writeInt(mode); it.writeInt(1) }
            log("已发送 mode=$mode")
            Thread.sleep(250)
        }

        // ---- E. 收尾 ----
        log("\n--- E. 收尾 ---")
        call(binder, TX_SET_WAVEFORM) { it.writeInt(WF_GLD16); it.writeInt(1) }
        log("unregisterCallback: " + call(binder, TX_UNREGISTER_CB) { it.writeStrongBinder(callback) })
        log("=== EinkProbe 结束（请对照系统日志 LIBSWTCON 记录）===")
    }

    /** 统一 Binder 调用；reply.readException() 会把服务端异常抛回 */
    private fun call(binder: IBinder, code: Int, writeArgs: (Parcel) -> Unit): String {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            writeArgs(data)
            val handled = binder.transact(code, data, reply, 0)
            if (code == TX_GET_DESCRIPTOR) {
                "OK desc=${reply.readString()}"
            } else {
                reply.readException()
                "OK handled=$handled"
            }
        } catch (t: Throwable) {
            "异常 ${t.javaClass.simpleName}: ${t.message}"
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
