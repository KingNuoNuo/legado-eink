package io.legado.app.help

import android.util.Base64
import splitties.init.appCtx
import java.io.File

/**
 * Web 传书页的公共存储逻辑：把前端提交的 data URL 存到内部存储根目录。
 *
 * 约定目录（用户要求）：
 *   书籍 → /sdcard/books
 *   字体 → /sdcard/fonts
 *
 * 设备是 Android 8.1，应用已授予 WRITE_EXTERNAL_STORAGE，
 * 用 Environment.getExternalStorageDirectory() 取根目录，避免硬编码 /sdcard。
 */
object WebUploadHelper {
    val booksDir: File
        get() = File(android.os.Environment.getExternalStorageDirectory(), "books").apply {
            if (!exists()) mkdirs()
        }

    val fontsDir: File
        get() = File(android.os.Environment.getExternalStorageDirectory(), "fonts").apply {
            if (!exists()) mkdirs()
        }

    /** data URL（或裸 base64）→ 字节 */
    fun decode(data: String?): ByteArray {
        if (data.isNullOrBlank()) throw IllegalArgumentException("数据不能为空")
        val payload = data.substringAfter("base64,", data)
        return Base64.decode(payload, Base64.DEFAULT)
    }

    /**
     * 保存上传文件到指定目录，返回目标 File。
     * 文件名去掉路径防止目录穿越。
     */
    fun save(dir: File, rawName: String, data: String?): File {
        val name = rawName.substringAfterLast('/').substringAfterLast('\\')
        if (name.isBlank() || name == "." || name == "..") {
            throw IllegalArgumentException("文件名不合法")
        }
        val bytes = decode(data)
        if (bytes.isEmpty()) throw IllegalArgumentException("文件为空")
        val target = File(dir, name)
        target.writeBytes(bytes)
        return target
    }

    @Suppress("DEPRECATION")
    fun externalRoot() = android.os.Environment.getExternalStorageDirectory()
}
