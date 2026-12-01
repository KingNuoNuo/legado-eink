package io.legado.app.model

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * FnParse .nb → Markdown（客户端本地转换）
 *
 * 与服务端 `legado-web/app/server/src/ebook/nb.js` 的解析与拼装规则逐条对齐，
 * 保证同一份 .nb 在客户端转出来的 md 与服务端转的一致（客户端转完后按 .md 上传，
 * 不再依赖服务端 4.0.8 的 .nb 分支）。
 *
 * 容器格式：8B `FNBK1\0\0\0` + int32LE version + int32LE gzip 标志 + 40B bookId + (可选 gzip) JSON NbBook
 */
object FnReaderNb {

    private const val MAGIC = "FNBK1\u0000\u0000\u0000"
    private const val HEADER_LEN = 56
    private const val MIN_LEN = 60

    class NbError(message: String) : Exception(message)

    class Markdown(val name: String, val markdown: String, val chapters: Int, val chars: Int) {
        val bytes: ByteArray
            get() = markdown.toByteArray(Charsets.UTF_8)
    }

    /**
     * 读一份 .nb 并转成 Markdown。
     *
     * @param open 每次调用返回一个新的流（读一次即可，失败会抛出 [NbError]）
     */
    fun toMarkdown(open: () -> InputStream): Markdown {
        val buf = open().use { it.readBytes() }
        if (buf.size < MIN_LEN) throw NbError(".nb 文件过短")
        val magic = String(buf, 0, 8, Charsets.ISO_8859_1)
        if (magic != MAGIC) throw NbError("不是 FnParse .nb 文件")

        val gzipFlag = readIntLe(buf, 12)

        var payload: ByteArray = buf.copyOfRange(HEADER_LEN, buf.size)
        if (gzipFlag != 0) {
            payload = try {
                GZIPInputStream(payload.inputStream()).use { it.readBytes() }
            } catch (e: Exception) {
                throw NbError(".nb 解压失败：${e.message ?: e.javaClass.simpleName}")
            }
        }

        val book = try {
            JSONObject(String(payload, Charsets.UTF_8))
        } catch (e: Exception) {
            throw NbError(".nb JSON 解析失败：${e.message ?: e.javaClass.simpleName}")
        }
        val chapters = book.optJSONArray("chapters") ?: throw NbError(".nb 缺少 chapters")

        val name = book.optString("name").ifEmpty { "未命名" }
        val source = book.optString("source")
        val bookUrl = book.optString("bookUrl")

        val sb = StringBuilder()
        sb.append("# ").append(name).append('\n').append('\n')
        if (source.isNotEmpty()) sb.append("> 来源：").append(source).append('\n')
        if (bookUrl.isNotEmpty()) sb.append("> 地址：").append(bookUrl).append('\n')
        sb.append('\n')

        var chars = 0
        for (i in 0 until chapters.length()) {
            val ch = chapters.optJSONObject(i) ?: continue
            val title = ch.optString("title").trim().ifEmpty { "未命名章节" }
            sb.append("## ").append(title).append('\n').append('\n')
            for (p in parasOf(ch)) {
                sb.append(p.replace("\r", "").trim()).append('\n').append('\n')
                chars += p.length
            }
        }

        val markdown = sb.toString().trim() + "\n"
        return Markdown(name, markdown, chapters.length(), chars)
    }

    /** 段落兼容三种写法：`paras` / `paragraphs` / `text`（与服务端 nb.js 一致） */
    private fun parasOf(ch: JSONObject): List<String> {
        val out = ArrayList<String>()
        val paras = ch.optJSONArray("paras")
        if (paras != null) {
            appendParas(paras, out, objectKeys = true)
            return out
        }
        val paragraphs = ch.optJSONArray("paragraphs")
        if (paragraphs != null) {
            appendParas(paragraphs, out, objectKeys = false)
            return out
        }
        val text = ch.optString("text").ifEmpty { ch.optString("content") }
        if (text.isNotEmpty()) {
            text.split(Regex("\n+")).forEach { s ->
                val t = s.trim()
                if (t.isNotEmpty()) out.add(t)
            }
        }
        return out
    }

    private fun appendParas(arr: JSONArray, out: MutableList<String>, objectKeys: Boolean) {
        for (i in 0 until arr.length()) {
            val p = arr.opt(i)
            val s: String = when (p) {
                is String -> p
                is JSONObject -> if (objectKeys) {
                    p.optString("t").ifEmpty {
                        p.optString("text").ifEmpty { p.optString("content") }
                    }
                } else {
                    p.optString("t")
                }
                else -> ""
            }
            if (s.isNotEmpty()) out.add(s)
        }
    }

    private fun readIntLe(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)
}
