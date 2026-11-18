package io.legado.app.api.controller

import android.util.Base64
import io.legado.app.api.ReturnData
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.http.okHttpClient
import io.legado.app.utils.externalFiles
import splitties.init.appCtx
import java.io.File

/**
 * Web 传书页扩展接口：上传字体、导入朗读引擎规则。
 *
 * 前端用 FormData 提交 data URL（fileName + fileData），与 addLocalBook 一致。
 * 字体存到 externalFiles/font，正是 FontSelectDialog.getLocalFonts() 读取的目录，
 * 上传后在「字体选择」里即可看到；规则落库到 httpTTS 表。
 */
object WebImportController {

    private val fontDir: File
        get() = File(appCtx.externalFiles, "font").apply { if (!exists()) mkdirs() }

    /** 列出已上传的字体（供网页回显） */
    val fonts: ReturnData
        get() {
            val returnData = ReturnData()
            val names = (fontDir.listFiles { f ->
                f.isFile && f.name.matches(Regex("(?i).+\\.[ot]tf"))
            } ?: emptyArray())
                .sortedBy { it.name }
                .map { mapOf("name" to it.name, "size" to it.length()) }
            return returnData.setData(names)
        }

    /** 列出朗读引擎规则名称（供网页回显） */
    val httpTtsNames: ReturnData
        get() {
            val returnData = ReturnData()
            val names = appDb.httpTTSDao.all.map {
                mapOf("id" to it.id, "name" to it.name)
            }
            return returnData.setData(names)
        }

    /** data URL → 字节，兼容 data:...;base64,xxx 与裸 base64 */
    private fun decodeDataUrl(data: String?): ByteArray {
        if (data.isNullOrBlank()) throw IllegalArgumentException("数据不能为空")
        val payload = data.substringAfter("base64,", data)
        return Base64.decode(payload, Base64.DEFAULT)
    }

    /** 上传字体：fileName + fileData(data URL) */
    fun uploadFont(parameters: Map<String, List<String>>): ReturnData {
        val returnData = ReturnData()
        val fileName = parameters["fileName"]?.firstOrNull()
            ?: return returnData.setErrorMsg("fileName 不能为空")
        // 只接受 otf/ttf，且去掉可能携带的路径，避免目录穿越
        val safeName = fileName.substringAfterLast('/').substringAfterLast('\\')
        if (!safeName.matches(Regex("(?i).+\\.[ot]tf"))) {
            return returnData.setErrorMsg("仅支持 .ttf / .otf 字体文件")
        }
        return try {
            val bytes = decodeDataUrl(parameters["fileData"]?.firstOrNull())
            if (bytes.isEmpty()) throw IllegalArgumentException("字体文件为空")
            val target = File(fontDir, safeName)
            target.writeBytes(bytes)
            returnData.setData("已保存字体：$safeName（${bytes.size / 1024} KB）")
        } catch (e: Exception) {
            returnData.setErrorMsg("保存字体失败：${e.localizedMessage}")
        }
    }

    /** 导入朗读引擎规则：postData(JSON 文本/URL) 或 fileData(data URL 的 json) */
    fun importHttpTts(
        postData: String?,
        parameters: Map<String, List<String>>
    ): ReturnData {
        val returnData = ReturnData()
        // multipart 字段在 parameters；裸文本 POST 的 body 在 files["postData"]（此处作为参数传入）
        val rawPost = parameters["postData"]?.firstOrNull() ?: postData
        val rawFile = parameters["fileData"]?.firstOrNull()
        val raw = when {
            !rawPost.isNullOrBlank() -> rawPost.trim()
            !rawFile.isNullOrBlank() ->
                String(decodeDataUrl(rawFile), Charsets.UTF_8).trim()
            else -> return returnData.setErrorMsg("规则内容不能为空")
        }
        return try {
            // 网络导入：若给的是 http(s) 链接，先抓取正文再解析
            val text = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
                fetchUrl(raw)
            } else {
                raw
            }
            val sources = when {
                text.startsWith("[") -> HttpTTS.fromJsonArray(text).getOrThrow()
                text.startsWith("{") -> arrayListOf(HttpTTS.fromJson(text).getOrThrow())
                else -> throw IllegalArgumentException(
                    "规则需为 JSON 对象或数组，收到：${text.take(60)}"
                )
            }
            if (sources.isEmpty()) throw IllegalArgumentException("规则内容为空")
            appDb.httpTTSDao.insert(*sources.toTypedArray())
            returnData.setData("已导入 ${sources.size} 个朗读引擎规则")
        } catch (e: Exception) {
            returnData.setErrorMsg("导入规则失败：${e.localizedMessage}")
        }
    }

    /** 抓取远程规则文本（同步，超时 15s） */
    private fun fetchUrl(url: String): String {
        val request = okhttp3.Request.Builder().url(url).build()
        val response = okHttpClient.newCall(request).execute()
        response.use {
            if (!it.isSuccessful) throw IllegalArgumentException("下载失败：HTTP ${it.code}")
            return it.body?.string()?.trim()
                ?: throw IllegalArgumentException("下载内容为空")
        }
    }
}
