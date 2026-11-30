package io.legado.app.help.storage

import android.content.Context
import android.net.Uri
import android.os.Environment
import io.legado.app.utils.RealPathUtil
import io.legado.app.utils.cnCompare
import java.io.File

/**
 * 存储目录定位。
 *
 * 不写死 /sdcard：不同设备的本地目录并不一样——
 * 内部存储可能是 /storage/emulated/0，也可能挂在 /storage/emulated/<用户id>；
 * 带卡机器还有 /storage/XXXX-XXXX；老机型甚至只有 /mnt/sdcard。
 *
 * 所以统一由系统接口枚举真实可读的存储卷（[volumes]），
 * 具体目录交给用户在应用内自己挑（见 ui/file/DirPickDialog）。
 */
object StorageDirs {

    /** 系统主外部存储（内部存储），仅作兜底 */
    @Suppress("DEPRECATION")
    val primaryRoot: File get() = Environment.getExternalStorageDirectory()

    /**
     * 枚举本机真实可用的存储卷根目录，内部存储在最前。
     * getExternalFilesDirs 会为每块可用的外部存储返回一项
     * （形如 /storage/XXXX-XXXX/Android/data/<pkg>/files），
     * 截掉 /Android/ 之后就是该卷根目录，比硬编码可靠。
     */
    fun volumes(context: Context): List<File> {
        val roots = LinkedHashMap<String, File>()
        fun add(file: File?) {
            if (file == null) return
            if (!file.isDirectory || !file.canRead()) return
            runCatching { roots[file.canonicalPath] = file }
        }
        add(primaryRoot)
        runCatching {
            context.getExternalFilesDirs(null).forEach { dir ->
                val path = dir?.absolutePath ?: return@forEach
                val cut = path.indexOf("/Android/")
                add(if (cut > 0) File(path.substring(0, cut)) else dir)
            }
        }
        return roots.values.toList()
    }

    /** 默认根目录：优先内部存储 */
    fun defaultRoot(context: Context): File =
        primaryRoot.takeIf { it.isDirectory && it.canRead() }
            ?: volumes(context).firstOrNull()
            ?: File("/")

    /** 卷名：内部存储 / 存储卡 */
    fun volumeName(context: Context, dir: File): String {
        val target = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        val primary = runCatching { primaryRoot.canonicalPath }
            .getOrDefault(primaryRoot.absolutePath)
        if (target == primary || target.startsWith("$primary/")) return "内部存储"
        return "存储卡"
    }

    /** 该目录当前能否真实写入：建一个探针文件再删掉 */
    fun isWritable(dir: File?): Boolean {
        if (dir == null || !dir.isDirectory) return false
        return runCatching {
            val probe = File(dir, ".legado_write_${System.currentTimeMillis()}")
            val ok = probe.createNewFile()
            probe.delete()
            ok
        }.getOrDefault(false)
    }

    /**
     * 解析偏好里保存的目录。
     * 兼容老版本直接存 content:// tree uri 的情况（转成真实路径）。
     */
    fun fromPreference(context: Context, raw: String?): File? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.startsWith("content://")) {
            return runCatching {
                RealPathUtil.getPath(context, Uri.parse(value))
            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { File(it) }
        }
        if (value.startsWith("file://")) {
            return runCatching { File(Uri.parse(value).path ?: return null) }.getOrNull()
        }
        return File(value)
    }

    /** 列子目录（过滤隐藏项），按名称排序 */
    fun subDirs(dir: File): List<File> {
        val list = runCatching {
            dir.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
        }.getOrNull() ?: return emptyList()
        return list.sortedWith { a, b -> a.name.cnCompare(b.name) }
    }
}
