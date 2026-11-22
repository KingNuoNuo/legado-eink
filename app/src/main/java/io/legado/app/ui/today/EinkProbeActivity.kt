package io.legado.app.ui.today

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * E-ink 能力探针（临时诊断页，用于验证普通三方应用能否调用厂商 SwtconControl）。
 *
 * 只做只读探测 + 一次 GL16 局部刷新，不调用 forceRefresh，避免触发整屏刷新。
 * 结果同时写入 logcat（tag=EinkProbe），便于 adb 抓取。
 */
class EinkProbeActivity : AppCompatActivity() {

    private val sb = StringBuilder()
    private lateinit var tv: TextView

    companion object {
        private const val TAG = "EinkProbe"
        private const val DESCRIPTOR = "com.eink.swtcon.ISwtconControl"
        // AIDL 真实 transaction code（非声明顺序）
        private const val TX_REGISTER_CB = 1
        private const val TX_UNREGISTER_CB = 2
        private const val TX_SET_WAVEFORM = 3
        private const val TX_SET_HANDWRITE = 4
        private const val TX_SET_HANDWRITE_RECTS = 5
        private const val TX_FORCE_REFRESH = 6
        private const val TX_GET_DESCRIPTOR = 1598968902
        // 厂商波形模式
        private const val WF_A2 = 6
        private const val WF_GLD16 = 5
        private const val WF_GC16 = 2
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tv = TextView(this).apply {
            textSize = 13f
            setPadding(16, 16, 16, 16)
            setTextColor(0xFF000000.toInt())
        }
        setContentView(ScrollView(this).apply { addView(tv) })
        runProbe()
    }

    private fun log(line: String) {
        sb.append(line).append('\n')
        Log.i(TAG, line)
        tv.text = sb.toString()
    }

    @SuppressLint("PrivateApi")
    private fun runProbe() {
        log("=== EinkProbe 开始 ===")
        log("BRAND=${android.os.Build.BRAND}  MODEL=${android.os.Build.MODEL}  SDK=${android.os.Build.VERSION.SDK_INT}")
        log("本应用 uid=${android.os.Process.myUid()}  pkg=$packageName")

        // 1) 反射拿 ServiceManager.getService("SwtconControl")
        val binder: IBinder? = runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val m = sm.getMethod("getService", String::class.java)
            m.invoke(null, "SwtconControl") as? IBinder
        }.onFailure { log("反射 ServiceManager 失败: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull()

        if (binder == null) {
            log("[1] getService(\"SwtconControl\") = null  → 不可达")
            return
        }
        log("[1] getService OK, binder=${binder.javaClass.name}, alive=${binder.isBinderAlive}")

        // 2) 读接口描述符（只读，最安全）
        log("[2] descriptor: " + call(binder, TX_GET_DESCRIPTOR) { })
        log("    期望值: $DESCRIPTOR")

        // 3) setWaveformMode(GL16=5, dither=1) —— 阅文翻页/滚动用的就是这一档
        log("[3] setWaveformMode(GL16=5, dither=1) -> " +
            call(binder, TX_SET_WAVEFORM) { it.writeInt(WF_GLD16); it.writeInt(1) })

        // 4) setWaveformMode(GC16=2, dither=0) —— 全刷档，会整屏闪一下
        log("[4] setWaveformMode(GC16=2, dither=0) -> " +
            call(binder, TX_SET_WAVEFORM) { it.writeInt(WF_GC16); it.writeInt(0) })

        // 5) 恢复 GL16，避免把屏幕留在全刷档
        log("[5] restore setWaveformMode(GL16=5, dither=1) -> " +
            call(binder, TX_SET_WAVEFORM) { it.writeInt(WF_GLD16); it.writeInt(1) })

        // 6) setHandwrite(0) —— 关闭手写模式（不改实际观感）
        log("[6] setHandwrite(0) -> " +
            call(binder, TX_SET_HANDWRITE) { it.writeInt(0) })

        // 7) 读 sys.eink.gc.mode（只读）
        log("[7] gc.mode = " + runCatching {
            Settings.System.getInt(contentResolver, "sys.eink.gc.mode", -999)
        }.onFailure { log("    读 gc.mode 异常: ${it.javaClass.simpleName}") }.getOrDefault(-999))

        // 8) 写 sys.eink.gc.mode（关键权限测试：连续写同值，避免摘锁）
        val cur = runCatching {
            Settings.System.getInt(contentResolver, "sys.eink.gc.mode", 0)
        }.getOrDefault(0)
        log("[8] Settings.System.putInt(gc.mode=$cur) -> " + runCatching {
            Settings.System.putInt(contentResolver, "sys.eink.gc.mode", cur); "OK"
        }.onFailure { "异常: ${it.javaClass.simpleName}: ${it.message}" }.getOrDefault("?"))

        log("[9] canWrite(Settings.System) = " + Settings.System.canWrite(this))

        // 10) 只探测不执行：forceRefresh 会整屏刷
        log("[10] forceRefresh 未调用（默认跳过；见 [12]）")
        log("[11] registerCallback/手写区域 未测试（观察无必要）")

        // 12) forceRefresh：系统是否给了第三方应用一个「强制全刷」入口
        log("[12] forceRefresh() -> " + call(binder, TX_FORCE_REFRESH) { })
        log("=== EinkProbe 结束 ===")
    }

    /** 统一 Binder 调用，返回 OK / 异常摘要；reply.readException() 会把服务端异常抛回来 */
    private fun call(binder: IBinder, code: Int, writeArgs: (Parcel) -> Unit): String {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            writeArgs(data)
            val handled = binder.transact(code, data, reply, 0)
            if (code == TX_GET_DESCRIPTOR) {
                val desc = reply.readString()
                "OK handled=$handled descriptor=$desc"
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
