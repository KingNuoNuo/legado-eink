package io.legado.app.model

import org.json.JSONArray
import org.json.JSONObject
import splitties.init.appCtx
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStreamWriter
import java.util.zip.GZIPInputStream

/**
 * FnParse .nb → Markdown（客户端本地转换）
 *
 * 与服务端 `legado-web/app/server/src/ebook/nb.js` 的解析与拼装规则逐条对齐，
 * 保证同一份 .nb 在客户端转出来的 md 与服务端转的一致（客户端转完后按 .md 上传，
 * 不再依赖服务端 4.0.8 的 .nb 分支）。
 *
 * 容器格式：8B `FNBK1\0\0\0` + int32LE version + int32LE gzip 标志 + 40B bookId + (可选 gzip) JSON NbBook
 *
 * 内存约束（Eink 设备堆小，且 .nb 可能来自不可信来源）：
 * - 原始文件超过 [MAX_NB_BYTES] 直接拒绝，不整本读进堆；
 * - gzip 解压通过 [LimitedInputStream] 卡 [MAX_INFLATED_BYTES]，防解压炸弹；
 * - 拼装结果直接写临时 md 文件（[toMarkdownFile]），不在内存里攒整本 StringBuilder。
 */
object FnReaderNb {

    private const val MAGIC = "FNBK1\u0000\u0000\u0000"
    private const val HEADER_LEN = 56
    private const val MIN_LEN = 60

    /**
     * 原始 .nb 上限：24 MB。Eink 设备堆预算保守（项目内 MAX_CACHE_REQUEST 也只有 30 MB），
     * 正常网文小说单本 .nb 远小于此；超过多半是损坏或恶意文件，直接拒绝比 OOM 好。
     */
    private const val MAX_NB_BYTES = 24L * 1024 * 1024
    /**
     * gzip 解压后 JSON 上限：32 MB，防解压炸弹（几十 KB 的 .nb 宣称解压出几百 MB）。
     * 峰值堆 ≈ 原始 24MB + 解压 32MB + JSON 字符串 32MB，md 本身已流式写临时文件不再占堆。
     */
    private const val MAX_INFLATED_BYTES = 32L * 1024 * 1024

    class NbError(message: String) : Exception(message)

    class Markdown(val name: String, val markdown: String, val chapters: Int, val chars: Int) {
        val bytes: ByteArray
            get() = markdown.toByteArray(Charsets.UTF_8)
    }

    /**
     * 流式转换结果：md 落在临时文件里，调用方用 [MarkdownFile.open] 取上传流，用完调 [MarkdownFile.delete]。
     */
    class MarkdownFile(
        val file: File,
        val name: String,
        val chapters: Int,
        val chars: Int
    ) {
        val bytes: Long get() = file.length()
        fun open(): InputStream = FileInputStream(file)
        fun delete() { runCatching { file.delete() } }
    }

    /**
     * 读一份 .nb，流式转成临时 Markdown 文件。避免整本大文件常驻堆内存。
     *
     * @param open 每次调用返回一个新的流（只读一次）
     * @param rawSize 原始文件大小（>0 时先做上限预检，避免打开超大文件）
     */
    fun toMarkdownFile(open: () -> InputStream, rawSize: Long = -1L): MarkdownFile {
        if (rawSize > MAX_NB_BYTES) {
            throw NbError(".nb 文件 ${rawSize / 1024 / 1024} MB，超过本地处理上限 ${MAX_NB_BYTES / 1024 / 1024} MB")
        }
        // 读 header + 剩余 payload：限长流保证 readBytes 不会超过 MAX_NB_BYTES
        val buf = LimitedInputStream(open(), MAX_NB_BYTES).use { it.readBytes() }
        if (buf.size < MIN_LEN) throw NbError(".nb 文件过短")
        val magic = String(buf, 0, 8, Charsets.ISO_8859_1)
        if (magic != MAGIC) throw NbError("不是 FnParse .nb 文件")

        val gzipFlag = readIntLe(buf, 12)
        // 非 gzip 时直接从 buf 的 offset 构造 JSON 字符串，不额外 copyOfRange 造副本
        val jsonText: String = if (gzipFlag != 0) {
            try {
                val inflated = LimitedInputStream(
                    GZIPInputStream(ByteArrayInputStream(buf, HEADER_LEN, buf.size - HEADER_LEN)),
                    MAX_INFLATED_BYTES
                ).use { it.readBytes() }
                String(inflated, Charsets.UTF_8)
            } catch (e: NbError) {
                throw e
            } catch (e: Exception) {
                throw NbError(".nb 解压失败：${e.message ?: e.javaClass.simpleName}")
            }
        } else {
            val len = buf.size - HEADER_LEN
            if (len > MAX_INFLATED_BYTES) {
                throw NbError(".nb 内容超过 ${MAX_INFLATED_BYTES / 1024 / 1024} MB 上限")
            }
            String(buf, HEADER_LEN, len, Charsets.UTF_8)
        }

        val book = try {
            JSONObject(jsonText)
        } catch (e: Exception) {
            throw NbError(".nb JSON 解析失败：${e.message ?: e.javaClass.simpleName}")
        }
        val chapters = book.optJSONArray("chapters") ?: throw NbError(".nb 缺少 chapters")
        val name = book.optString("name").ifEmpty { "未命名" }
        val source = book.optString("source")
        val bookUrl = book.optString("bookUrl")

        // 直接写临时文件，不在内存里攒整本 md
        val tmp = runCatching {
            File.createTempFile("fnreader-nb-", ".md", appCtx.cacheDir)
        }.getOrElse { throw NbError("建不了临时文件：${it.message}") }
        var chars = 0
        try {
            FileOutputStream(tmp).use { fos ->
                BufferedWriter(OutputStreamWriter(fos, Charsets.UTF_8)).use { w ->
                    w.write("# "); w.write(name); w.write("\n\n")
                    if (source.isNotEmpty()) { w.write("> 来源："); w.write(source); w.write("\n") }
                    if (bookUrl.isNotEmpty()) { w.write("> 地址："); w.write(bookUrl); w.write("\n") }
                    w.write("\n")
                    for (i in 0 until chapters.length()) {
                        val ch = chapters.optJSONObject(i) ?: continue
                        val title = ch.optString("title").trim().ifEmpty { "未命名章节" }
                        w.write("## "); w.write(title); w.write("\n\n")
                        for (p in parasOf(ch)) {
                            w.write(p.replace("\r", "").trim()); w.write("\n\n")
                            chars += p.length
                        }
                    }
                    w.write("\n") // 对应旧实现 trim() + "\n" 的收尾
                }
            }
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            throw NbError(".nb 转 Markdown 写盘失败：${e.message ?: e.javaClass.simpleName}")
        }
        return MarkdownFile(tmp, name, chapters.length(), chars)
    }

    /**
     * 兼容入口：转成内存里的 Markdown（仅用于小文件 / 调用方明确需要字符串的场景）。
     * 传书链路请用 [toMarkdownFile]，避免整本 md 常驻堆。
     */
    fun toMarkdown(open: () -> InputStream): Markdown {
        val f = toMarkdownFile(open)
        return try {
            val text = f.open().use { it.readBytes().toString(Charsets.UTF_8) }
            Markdown(f.name, text, f.chapters, f.chars)
        } finally {
            f.delete()
        }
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

    /**
     * 读取/解压累计字节上限。超过就抛 [NbError]，在 readBytes 把整块吞进堆之前拦住。
     */
    private class LimitedInputStream(
        private val src: InputStream,
        private val limit: Long
    ) : InputStream() {
        private var read = 0L
        override fun read(): Int {
            val b = src.read()
            if (b >= 0 && ++read > limit) throw NbError("数据超过 ${limit / 1024 / 1024} MB 上限，已中止")
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = src.read(b, off, len)
            if (n > 0) {
                read += n
                if (read > limit) throw NbError("数据超过 ${limit / 1024 / 1024} MB 上限，已中止")
            }
            return n
        }
        override fun close() = src.close()
    }
}
