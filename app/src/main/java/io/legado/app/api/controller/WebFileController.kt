package io.legado.app.api.controller

import android.util.Base64
import io.legado.app.api.ReturnData
import io.legado.app.help.config.AppConfig
import io.legado.app.help.storage.StorageDirs
import io.legado.app.model.localBook.LocalBook
import splitties.init.appCtx
import java.io.File

/**
 * Web「文件管理」后端（取代原来的「上传书籍」「上传字体」两个独立页面）。
 *
 * 各手机本地目录不一样，所以目录不由服务端写死：
 * 前端通过 /file/list 逐级浏览手机真实目录，自己挑位置，
 * 再在该目录里上传书籍 / 字体、复制、移动、删除。
 *
 * 所有路径都限定在系统枚举出的存储卷之内，避免误操作系统分区。
 */
object WebFileController {

    private val bookRegex = Regex("(?i).+\\.(txt|epub|umd|mobi|azw3|pdf)$")
    private val fontRegex = Regex("(?i).+\\.(ttf|otf)$")

    private fun roots(): List<File> = StorageDirs.volumes(appCtx)

    /** 路径安全校验：必须在某个存储卷内 */
    private fun safeDir(path: String?): File? {
        val raw = path?.trim().orEmpty()
        val base = if (raw.isEmpty()) {
            // Web 文件管理默认固定进内部存储根，不沿用上次目录
            StorageDirs.defaultRoot(appCtx)
        } else {
            File(raw)
        }
        val canonical = runCatching { base.canonicalPath }.getOrNull() ?: return null
        val inside = roots().any { root ->
            val r = runCatching { root.canonicalPath }.getOrNull() ?: return@any false
            canonical == r || canonical.startsWith("$r/")
        }
        val resolved = File(canonical)
        return if (inside && resolved.isDirectory) resolved else null
    }

    /** 当前目录内容 + 存储卷清单 + 当前字体目录，页面一次拿全 */
    fun list(path: String?): ReturnData {
        val dir = safeDir(path) ?: return ReturnData().setErrorMsg("目录不可访问")
        AppConfig.webFileDir = dir.absolutePath
        val entries = (dir.listFiles() ?: emptyArray())
            .filter { !it.name.startsWith(".") }
            .sortedWith(compareBy({ it.isFile }, { it.name.lowercase() }))
            .map {
                mapOf(
                    "name" to it.name,
                    "path" to it.absolutePath,
                    "isDir" to it.isDirectory,
                    "size" to (if (it.isFile) it.length() else 0L),
                    "isBook" to (it.isFile && it.name.matches(bookRegex)),
                    "isFont" to (it.isFile && it.name.matches(fontRegex))
                )
            }
        return ReturnData().setData(
            mapOf(
                "path" to dir.absolutePath,
                "parent" to dir.parentFile?.absolutePath,
                "fontDir" to AppConfig.fontFolder,
                "roots" to roots().map {
                    mapOf(
                        "path" to it.absolutePath,
                        "name" to StorageDirs.volumeName(appCtx, it)
                    )
                },
                "entries" to entries
            )
        )
    }

    /** 把当前目录设为字体目录（App 字体选择会读这个） */
    fun setFontDir(path: String?): ReturnData {
        val dir = safeDir(path) ?: return ReturnData().setErrorMsg("目录不可访问")
        AppConfig.fontFolder = dir.absolutePath
        return ReturnData().setData("字体目录已设为 ${dir.absolutePath}")
    }

    /**
     * 上传书籍 / 字体：multipart 二进制（file 字段）+ path + toShelf。
     * 兼容旧版 data URL（fileData 字段），但主路径走 multipart：
     * NanoHTTPD 对 urlencoded POST 有 1MB 限制，base64 大文件会解析失败，
     * multipart 则由 NanoHTTPD 落临时文件，无此限制。
     */
    fun upload(
        parameters: Map<String, List<String>>,
        files: Map<String, String> = emptyMap()
    ): ReturnData {
        val returnData = ReturnData()
        val dir = safeDir(parameters["path"]?.firstOrNull())
            ?: return returnData.setErrorMsg("目录不可访问")
        val rawName = parameters["fileName"]?.firstOrNull()
            ?: return returnData.setErrorMsg("fileName 不能为空")
        val name = rawName.substringAfterLast('/').substringAfterLast('\\')
        if (name.isBlank() || name == "." || name == "..") {
            return returnData.setErrorMsg("文件名不合法")
        }
        return try {
            val bytes: ByteArray
            val tmpPath = files["file"]
            if (!tmpPath.isNullOrBlank()) {
                // multipart：NanoHTTPD 已把上传内容写入临时文件
                bytes = java.io.File(tmpPath).readBytes()
            } else {
                // 兼容旧版 data URL（小文件）
                val payload = parameters["fileData"]?.firstOrNull()
                    ?: return returnData.setErrorMsg("fileData 不能为空")
                bytes = Base64.decode(payload.substringAfter("base64,", payload), Base64.DEFAULT)
            }
            if (bytes.isEmpty()) throw IllegalArgumentException("文件为空")
            val target = uniqueTarget(dir, name)
            target.writeBytes(bytes)
            val toShelf = parameters["toShelf"]?.firstOrNull() != "false"
            val msg = StringBuilder("已保存 ${target.name}（${bytes.size / 1024} KB）")
            if (toShelf && target.name.matches(bookRegex)) {
                runCatching { LocalBook.importFiles(android.net.Uri.fromFile(target)) }
                    .onSuccess { msg.append("，已加入书架") }
                    .onFailure { msg.append("，加入书架失败：${it.localizedMessage}") }
            }
            AppConfig.webFileDir = dir.absolutePath
            returnData.setData(msg.toString())
        } catch (e: Exception) {
            // Android 11+ 未授予「管理所有文件」时，往存储根目录/自定义目录写会 EPERM。
            // 不跳转设置页，只在错误里明确告诉用户去哪开权限、或改存到 Download。
            val hint = if (e.localizedMessage?.contains("EPERM", ignoreCase = true) == true ||
                e.localizedMessage?.contains("Operation not permitted", ignoreCase = true) == true
            ) {
                "；请到系统设置 → 应用 → 阅读EINK → 允许管理所有文件，或把上传目录改到 Download"
            } else {
                ""
            }
            returnData.setErrorMsg("保存失败：${e.localizedMessage}$hint")
        } finally {
            // 清掉 NanoHTTPD 临时文件
            files["file"]?.let { runCatching { java.io.File(it).delete() } }
        }
    }

    /** 新建文件夹：path + name */
    fun mkdir(parameters: Map<String, List<String>>): ReturnData {
        val returnData = ReturnData()
        val dir = safeDir(parameters["path"]?.firstOrNull())
            ?: return returnData.setErrorMsg("目录不可访问")
        val name = parameters["name"]?.firstOrNull()?.trim().orEmpty()
        if (name.isBlank() || name.contains('/')) {
            return returnData.setErrorMsg("文件夹名称不合法")
        }
        val target = File(dir, name)
        if (target.exists()) return returnData.setErrorMsg("同名文件夹已存在")
        return if (target.mkdirs()) returnData.setData("已创建 $name")
        else returnData.setErrorMsg("创建失败，可能无写入权限")
    }

    /** 删除：paths(JSON 数组) */
    fun delete(parameters: Map<String, List<String>>): ReturnData {
        val returnData = ReturnData()
        val paths = parsePaths(parameters["paths"]?.firstOrNull())
            ?: return returnData.setErrorMsg("paths 不能为空")
        var ok = 0
        var fail = 0
        paths.forEach { p ->
            val f = checkedChild(p)
            if (f != null && f.deleteRecursively()) ok++ else fail++
        }
        return returnData.setData("已删除 $ok 项" + if (fail > 0) "，失败 $fail 项" else "")
    }

    /** 复制 / 移动：paths(JSON 数组) + dest + mode(copy|move) */
    fun paste(parameters: Map<String, List<String>>): ReturnData {
        val returnData = ReturnData()
        val destDir = safeDir(parameters["dest"]?.firstOrNull())
            ?: return returnData.setErrorMsg("目标目录不可访问")
        val paths = parsePaths(parameters["paths"]?.firstOrNull())
            ?: return returnData.setErrorMsg("paths 不能为空")
        val move = parameters["mode"]?.firstOrNull() == "move"
        var ok = 0
        var fail = 0
        paths.forEach { p ->
            val src = checkedChild(p)
            if (src == null) {
                fail++
                return@forEach
            }
            val target = uniqueTarget(destDir, src.name)
            var done = false
            runCatching {
                if (src.isDirectory) {
                    src.copyRecursively(target, overwrite = false)
                    if (move) src.deleteRecursively()
                    done = true
                } else if (move) {
                    done = src.renameTo(target)
                } else {
                    src.copyTo(target, overwrite = false)
                    done = true
                }
            }.onFailure { done = false }
            if (done) ok++ else fail++
        }
        return returnData.setData(
            (if (move) "已移动 $ok 项" else "已复制 $ok 项") +
                if (fail > 0) "，失败 $fail 项" else ""
        )
    }

    /** 任意路径 → 存储卷内的真实 File（用于删除/粘贴的源） */
    private fun checkedChild(path: String?): File? {
        val raw = path?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val canonical = runCatching { File(raw).canonicalPath }.getOrNull() ?: return null
        val inside = roots().any { root ->
            val r = runCatching { root.canonicalPath }.getOrNull() ?: return@any false
            canonical.startsWith("$r/")
        }
        if (!inside) return null
        return File(canonical).takeIf { it.exists() }
    }

    private fun uniqueTarget(dir: File, name: String): File {
        var target = File(dir, name)
        if (!target.exists()) return target
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (target.exists()) {
            target = File(
                dir,
                if (ext.isEmpty()) "$name ($i)" else "$base ($i).$ext"
            )
            i++
        }
        return target
    }

    private fun parsePaths(json: String?): List<String>? {
        val text = json?.trim().orEmpty()
        if (text.isEmpty()) return null
        return runCatching {
            io.legado.app.utils.GSON.fromJson(text, Array<String>::class.java).toList()
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }
}
