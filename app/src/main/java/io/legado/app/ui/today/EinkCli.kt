package io.legado.app.ui.today

import android.os.IBinder
import android.os.Parcel
import android.util.Log

/**
 * 命令行入口：用于以特定 uid 调用厂商 SwtconControl，验证 GC16 的权限边界。
 *
 * 背景：实测普通应用、priv-app、乃至厂商预装阅读器请求 GC16(2) 都被系统静默丢弃，
 * 只有 GLD16(5) 会真正刷新。本类用于确认「是否只要 uid 足够高就能拿到 GC16」。
 *
 * 用法（需 root）：
 *   su -c "app_process -Djava.class.path=/system/priv-app/EinkReader/EinkReader.apk \
 *          /system/bin io.legado.app.ui.today.EinkCli"
 *
 * 注意：本类必须被 proguard 保留类名与 main 方法，否则 R8 后无法通过类名启动。
 */
object EinkCli {

    private const val TAG = "EinkCli"
    private const val DESCRIPTOR = "com.eink.swtcon.ISwtconControl"
    private const val TX_SET_WAVEFORM = 3
    private const val TX_GET_DESCRIPTOR = 1598968902

    @JvmStatic
    fun main(args: Array<String>) {
        val uid = android.os.Process.myUid()
        println("=== EinkCli ===")
        println("uid=$uid  args=${args.joinToString(" ")}")

        val binder = runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            sm.getMethod("getService", String::class.java)
                .invoke(null, "SwtconControl") as? IBinder
        }.getOrNull()

        if (binder == null) {
            println("getService = null")
            return
        }
        println("binder alive=${binder.isBinderAlive}")
        println("descriptor=" + call(binder, TX_GET_DESCRIPTOR) {})

        // 依次请求：GLD16（已知可用）、GC16（目标）、A2、INIT 候选值
        val modes = listOf(
            "GLD16" to 5,
            "GC16" to 2,
            "A2" to 6,
            "DU2" to 1,
            "INIT候选4" to 4,
            "候选0" to 0,
        )
        for ((name, mode) in modes) {
            val r = call(binder, TX_SET_WAVEFORM) {
                it.writeInt(mode)
                it.writeInt(if (mode == 2) 0 else 1)
            }
            println("$name($mode) -> $r")
            // setWaveformMode 只是设置「下一次刷新用的波形」，没有新帧就不会真正刷新，
            // 因此这里主动制造一次界面更新（input tap），让波形设置被真正消费。
            runCatching {
                Runtime.getRuntime()
                    .exec(arrayOf("input", "tap", "360", "1200"))
                    .waitFor()
            }.onFailure { println("  input 失败: ${it.javaClass.simpleName}") }
            Thread.sleep(500)
        }
        println("=== done，请检查 LIBSWTCON 日志中是否出现 wf_mode=2 ===")
    }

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
