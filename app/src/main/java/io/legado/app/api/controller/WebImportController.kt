package io.legado.app.api.controller

import io.legado.app.api.ReturnData
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.http.okHttpClient

/**
 * Web 页扩展接口：导入朗读引擎规则。
 *
 * 传书 / 传字体已合并进应用内「文件管理」（自己选目录、导入、复制移动删除），
 * 所以这里不再提供上传书籍、上传字体的接口。
 */
object WebImportController {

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
        return android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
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
