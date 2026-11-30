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
 *  - dither：全刷传 0
 *
 * 权限实测（com.eink.yuedu，Android 7.1）：Binder 调用可用；
 * `Settings.System` 的 gc.mode 只可读（无 WRITE_SETTINGS），故只能「读锁避让」不能「上锁」。
 *
 * **2026-11-28 变更：取消局部刷新强制 GLD16。**
 * 本固件（SC801a / swtcon_version=4.0）上系统自己就用 GLD16 做局部刷新，
 * App 侧每次刷新再注入一次 setWaveformMode(5,1) 既不会改变波形（实测 11 组参数全部无效），
 * 又会给每次翻页/按键都加一次跨进程 Binder 事务，属于纯开销。
 * 现在局部刷新一律不注入波形，波形选择交还系统默认；只有全刷仍尝试请求 GC16。
 */
object EinkSwtconBridge : EinkRefresh.EpdBridge {

    private const val TAG = "EinkSwtcon"

    private const val SERVICE = "SwtconControl"
    private const val DESCRIPTOR = "com.eink.swtcon.ISwtconControl"
    private const val TX_SET_WAVEFORM = 3

    private const val WF_GC16 = 2      // 全刷，清残影（局部不再注入波形，走系统默认 GLD16）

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
        // 局部刷新：不注入任何波形，交给系统默认（原 GLD16 强制已取消）
        if (!full) return
        val ib = service() ?: return
        if (systemGcBusy(view.context)) {
            Log.i(TAG, "refresh skipped: system GC busy")
            return
        }
        val t0 = System.nanoTime()
        // 全刷仍请求 GC16；本机固件会静默丢弃，其它机型/固件可能有效
        val ok = setWaveformMode(ib, WF_GC16, 0)
        Log.i(TAG, "refresh full=true ok=$ok cost=${(System.nanoTime() - t0) / 1_000_000}ms")
    }
}
