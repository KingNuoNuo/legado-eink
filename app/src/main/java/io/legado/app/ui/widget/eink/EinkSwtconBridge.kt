package io.legado.app.ui.widget.eink

import android.content.Context
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import android.util.Log
import android.view.View
import io.legado.app.ui.today.EinkRefresh

/**
 * 厂商 SwtconControl 桥接：把 [EinkRefresh] 的「局部/全刷」映射到真实 E-ink 波形。
 *
 * 依据（逆向自系统内置阅文墨水屏客户端 `com.eink.swtcon` + `ElinkDeviceUtils`）：
 *  - 服务名 SwtconControl，描述符 com.eink.swtcon.ISwtconControl
 *  - TRANSACTION_setWaveformMode = 3（注意不是声明顺序），入参 (wfMode, dither)
 *  - 波形：GLD16=5（局部，带 dither）、GC16=2（全刷）、DU2=1、A2=6（未采用，残影重）
 *  - dither：局部传 1，全刷传 0
 *  - 厂商每 30 次局部刷新做一次 GC16 全刷，并等待 1200ms 再恢复
 *
 * 权限实测（com.eink.yuedu，Android 7.1）：Binder 调用可用；
 * `Settings.System` 的 gc.mode 只可读（无 WRITE_SETTINGS），故只能「读锁避让」不能「上锁」。
 */
object EinkSwtconBridge : EinkRefresh.EpdBridge {

    private const val TAG = "EinkSwtcon"

    private const val SERVICE = "SwtconControl"
    private const val DESCRIPTOR = "com.eink.swtcon.ISwtconControl"
    private const val TX_SET_WAVEFORM = 3

    private const val WF_GC16 = 2      // 全刷，清残影
    private const val WF_GLD16 = 5     // 局部，带 dither，文字场景厂商默认

    private const val KEY_GC_MODE = "sys.eink.gc.mode"
    private const val GC_MODE_BUSY = 2 // 系统正在做 GC，必须避让

    @Volatile
    private var binder: IBinder? = null

    @Volatile
    private var resolveFailed = false

    private var applied = false

    /** 是否为本桥接支持机型（SPRD + SC801/SC803，与厂商判断一致） */
    private fun supported(): Boolean {
        val brand = android.os.Build.BRAND ?: ""
        val model = android.os.Build.MODEL ?: ""
        return brand.equals("SPRD", true) &&
            (model.contains("SC801") || model.contains("SC803"))
    }

    /** 在 Application.onCreate 里调用；不支持的机型静默跳过 */
    fun install(): Boolean {
        if (applied) return true
        if (!supported()) return false
        EinkRefresh.epdBridge = this
        applied = true
        Log.i(TAG, "installed on ${android.os.Build.MODEL}")
        return true
    }

    private fun service(): IBinder? {
        binder?.let { if (it.isBinderAlive) return it }
        if (resolveFailed) return null
        return runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val get = sm.getMethod("getService", String::class.java)
            (get.invoke(null, SERVICE) as? IBinder)?.takeIf { it.isBinderAlive }
        }.onFailure {
            resolveFailed = true
            Log.w(TAG, "getService failed: ${it.javaClass.simpleName}")
        }.getOrNull()?.also { binder = it }
    }

    /** 系统正在做全刷时不要叠加，否则出现灰屏/闪烁 */
    private fun systemGcBusy(context: Context): Boolean = runCatching {
        Settings.System.getInt(context.contentResolver, KEY_GC_MODE, 0) == GC_MODE_BUSY
    }.getOrDefault(false)

    private fun setWaveformMode(ib: IBinder, mode: Int, dither: Int): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeInt(mode)
            data.writeInt(dither)
            val ok = ib.transact(TX_SET_WAVEFORM, data, reply, 0)
            reply.readException()
            ok
        } catch (t: Throwable) {
            Log.w(TAG, "setWaveformMode($mode) failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    override fun refresh(view: View, full: Boolean) {
        val ib = service() ?: return
        val ctx = view.context
        if (systemGcBusy(ctx)) return
        if (full) {
            setWaveformMode(ib, WF_GC16, 0)
        } else {
            // 局部刷新只发 GL16；全刷节奏由 EinkRefresh.threshold 统一控制，避免两处计数导致全刷翻倍
            setWaveformMode(ib, WF_GLD16, 1)
        }
    }
}
