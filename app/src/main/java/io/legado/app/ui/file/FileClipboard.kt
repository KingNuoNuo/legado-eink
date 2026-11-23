package io.legado.app.ui.file

import android.view.View
import android.widget.TextView
import io.legado.app.lib.webdav.Authorization
import io.legado.app.lib.webdav.WebDav
import io.legado.app.lib.webdav.WebDavFile
import java.io.File

/**
 * 跨源文件剪贴板（单例）。
 *
 * 本地文件管理与 WebDAV 文件管理各自是独立 Activity/ViewModel，
 * 剪贴板若放在 ViewModel 里，切换 Tab（Activity）就会丢失。
 * 这里用一个全局单例持有待粘贴项及来源类型，实现跨源：
 *   - WebDAV -> 本地：下载（服务端支持 PROPFIND/GET）
 *   - WebDAV -> WebDAV：原生 COPY / MOVE
 *   - 本地 -> 本地：文件复制/移动
 *   - 本地 -> WebDAV：需要服务端支持 PUT；当前测试服务器不支持，会给明确失败提示
 */
/** 把进度渲染到状态条（E-ink：静态宽度，无动画）。barContainerWidth 是进度条轨道总宽 px */
fun renderProgress(
    container: View,
    text: TextView,
    bar: View,
    barWidthPx: Int,
    progress: FileClipboard.Progress?,
    verb: String
) {
    if (progress == null || progress.total == 0) {
        container.visibility = View.GONE
        return
    }
    container.visibility = View.VISIBLE
    text.text = "正在$verb ${progress.current + 1} / ${progress.total} · ${progress.name}"
    val ratio = (progress.current + 1).toFloat() / progress.total
    val lp = bar.layoutParams
    lp.width = (barWidthPx * ratio).toInt().coerceAtLeast(2)
    bar.layoutParams = lp
}

object FileClipboard {
    enum class Source { LOCAL, WEBDAV }
    enum class Mode { COPY, MOVE }

    data class Entry(
        val source: Source,
        val name: String,
        val isDir: Boolean,
        val localFile: File? = null,
        val webDavFile: WebDavFile? = null
    )

    var mode: Mode? = null
        private set
    var entries: List<Entry> = emptyList()
        private set

    /** WebDAV 复制/移动时需要的授权（从当前 WebDAV 服务器取） */
    var webDavAuthorization: Authorization? = null

    val isEmpty: Boolean get() = entries.isEmpty()

    fun set(entries: List<Entry>, mode: Mode, webDavAuth: Authorization? = null) {
        this.entries = entries
        this.mode = mode
        this.webDavAuthorization = webDavAuth
    }

    fun clear() {
        entries = emptyList()
        mode = null
        webDavAuthorization = null
    }

    /** 进度信息：current=已完成项数，total=总项数，name=当前处理项名 */
    data class Progress(val current: Int, val total: Int, val name: String)

    /**
     * 把剪贴板内容粘贴到本地目录。
     * @param onProgress 进度回调（在调用方线程执行）
     * @return Pair(成功数, 失败数)
     */
    suspend fun pasteToLocal(
        targetDir: File,
        onProgress: (Progress) -> Unit = {}
    ): Pair<Int, Int> {
        val m = mode ?: return 0 to 0
        var ok = 0
        var fail = 0
        val total = entries.size
        entries.forEachIndexed { index, e ->
            onProgress(Progress(index, total, e.name))
            runCatching {
                val dest = uniqueTarget(File(targetDir, e.name), targetDir)
                when (e.source) {
                    Source.LOCAL -> {
                        val src = e.localFile ?: throw IllegalStateException("本地源为空")
                        if (src.isDirectory) {
                            src.copyRecursively(dest, overwrite = true)
                        } else {
                            src.copyTo(dest, overwrite = true)
                        }
                        if (m == Mode.MOVE) src.deleteRecursively()
                    }
                    Source.WEBDAV -> {
                        // WebDAV -> 本地：下载文件
                        val wf = e.webDavFile ?: throw IllegalStateException("WebDAV 源为空")
                        val auth = webDavAuthorization
                            ?: throw IllegalStateException("WebDAV 授权缺失，请先打开 WebDAV 页")
                        if (e.isDir) {
                            // 目录：递归下载
                            downloadDir(WebDav(wf.path, auth), dest)
                        } else {
                            val bytes = WebDav(wf.path, auth).download()
                            dest.writeBytes(bytes)
                        }
                        if (m == Mode.MOVE) WebDav(wf.path, auth).delete()
                    }
                }
                ok++
            }.onFailure { fail++ }
        }
        if (m == Mode.MOVE) clear()
        return ok to fail
    }

    /**
     * 把剪贴板内容粘贴到 WebDAV 目录。
     * @param targetDirUrl 目标目录完整 URL
     * @return Pair(成功数, 失败数)
     */
    suspend fun pasteToWebDav(
        targetDirUrl: String,
        auth: Authorization,
        onProgress: (Progress) -> Unit = {}
    ): Pair<Int, Int> {
        val m = mode ?: return 0 to 0
        var ok = 0
        var fail = 0
        val total = entries.size
        entries.forEachIndexed { index, e ->
            onProgress(Progress(index, total, e.name))
            runCatching {
                val dest = "$targetDirUrl/${e.name}".replace("//", "/").replace(":/", "://")
                when (e.source) {
                    Source.WEBDAV -> {
                        // WebDAV -> WebDAV：原生 COPY / MOVE（服务器支持）
                        val wf = e.webDavFile ?: throw IllegalStateException("WebDAV 源为空")
                        val src = WebDav(wf.path, auth)
                        val success = if (m == Mode.COPY) src.copyTo(dest) else src.moveTo(dest)
                        if (!success) throw IllegalStateException("WebDAV COPY/MOVE 失败")
                    }
                    Source.LOCAL -> {
                        // 本地 -> WebDAV：需要 PUT 上传；当前服务器不支持，明确失败
                        throw UnsupportedOperationException("当前 WebDAV 服务器不支持上传（PUT），无法从本地传入")
                    }
                }
                ok++
            }.onFailure { fail++ }
        }
        if (m == Mode.MOVE) clear()
        return ok to fail
    }

    private fun uniqueTarget(base: File, dir: File): File {
        if (!base.exists()) return base
        val name = base.name.substringBeforeLast('.', base.name)
        val ext = base.name.substringAfterLast('.', "")
        var i = 1
        var f = base
        while (f.exists()) {
            f = if (ext.isEmpty() || name == base.name) {
                File(dir, "${base.name} ($i)")
            } else {
                File(dir, "$name ($i).$ext")
            }
            i++
        }
        return f
    }

    /** 递归下载 WebDAV 目录 */
    private suspend fun downloadDir(dav: WebDav, destDir: File) {
        destDir.mkdirs()
        for (child in dav.listFiles()) {
            val target = File(destDir, child.displayName)
            if (child.isDir) {
                downloadDir(WebDav(child.path, webDavAuthorization!!), target)
            } else {
                target.writeBytes(WebDav(child.path, webDavAuthorization!!).download())
            }
        }
    }
}
