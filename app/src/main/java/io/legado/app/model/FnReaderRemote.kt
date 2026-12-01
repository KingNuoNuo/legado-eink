package io.legado.app.model

import android.net.Uri
import android.util.Log
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.SearchBook
import io.legado.app.model.webBook.WebBook
import io.legado.app.utils.HtmlFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * FnReader 手机端解析桥（服务端 v1.7.26 起，1.8.x 增加软总线）
 *
 * 有些书源要 WebView 或加密接口，飞牛那边跑不了，就把任务丢给手机：
 *   GET  /api/m/remote/pending?wait=&limit=&id=&name=&model=&ver=   领任务（长轮询）
 *   POST /api/m/remote/result                                       回结果
 * 任务类型：search / toc / content（用本机书源规则执行）/ rank（代抓榜单页，文档 §15）。
 *
 * 令牌一律走请求头 X-Api-Token，不放进 URL——URL 会进浏览器历史、反向代理和
 * 服务器日志，令牌留在里面等于一直明文外泄。文档「外网访问 → 安全要点」也是这个口径。
 */
object FnReaderRemote {

    class RemoteException(message: String) : Exception(message)

    /** 任务缺少书源地址：直接跳过，不向服务端回传失败，避免刷「解析失败」通知 */
    class SkipJobException(message: String) : Exception(message)

    data class Job(
        val id: String,
        val type: String,
        val payload: JSONObject,
        val age: Long,
        /** 服务端按「设备实测 + 任务类」建模后下发的执行预算（毫秒）；0 表示老服务端没给 */
        val timeoutMs: Long = 0L
    )

    /**
     * 领任务的结果。2.6.12 起服务端会判定本机是否为「调试设备」，2.6.13 又放宽了判定
     * （ID 含 bus-debug/busmon/monitor/mock/fake/e2e/debug，或名称含「调试/监控/测试机」），
     * 调试设备的回传一律被丢弃，所以这里把 debug 一起带回来，由调用方提示用户改设备 ID / 名称。
     */
    data class Pending(
        val jobs: List<Job>,
        val debug: Boolean
    )

    /** 补协议、去尾部斜杠；空串原样返回 */
    fun normalizeBase(raw: String): String {
        var s = raw.trim().trimEnd('/')
        if (s.isEmpty()) return s
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) {
            s = "http://$s"
        }
        return s
    }

    /**
     * 领任务。wait 最多 30 秒，服务端没有任务就挂着等。
     *
     * 1.8.0 起带上 id / name / model / ver，服务端会自动把本机登记成
     * 「软总线」里的解析设备（网页 设置 → 软总线 能看到它、也能单独暂停它）。
     * 2.6.19 起再带上能力上报（cores / mem / inflight / supports）：
     * 服务端据此给初值分并按任务类切分额度，不再把所有新设备当 50 分处理。
     */
    suspend fun poll(
        base: String,
        token: String,
        waitMs: Int = 15000,
        limit: Int = 5,
        deviceId: String = "",
        deviceName: String = "",
        deviceModel: String = "",
        appVer: String = "",
        cores: Int = 0,
        memMb: Int = 0,
        maxInflight: Int = 0,
        supports: List<String> = emptyList()
    ): Pending = withContext(Dispatchers.IO) {
        val query = StringBuilder("?wait=$waitMs&limit=$limit")
        if (deviceId.isNotEmpty()) query.append("&id=").append(Uri.encode(deviceId))
        if (deviceName.isNotEmpty()) query.append("&name=").append(Uri.encode(deviceName))
        if (deviceModel.isNotEmpty()) query.append("&model=").append(Uri.encode(deviceModel))
        if (appVer.isNotEmpty()) query.append("&ver=").append(Uri.encode(appVer))
        if (cores > 0) query.append("&cores=").append(cores)
        if (memMb > 0) query.append("&mem=").append(memMb)
        if (maxInflight > 0) query.append("&inflight=").append(maxInflight)
        if (supports.isNotEmpty()) {
            query.append("&supports=").append(Uri.encode(supports.joinToString(",")))
        }
        val url = "$base/api/m/remote/pending$query"
        val (code, body) = request("GET", url, token, null, waitMs + 15000)
        if (code !in 200..299) throw RemoteException(explain(code, body))
        val obj = runCatching { JSONObject(body) }.getOrNull()
            ?: throw RemoteException("返回的不是任务 JSON：${body.take(80)}")
        val array = obj.optJSONArray("jobs")
            ?: throw RemoteException("返回的不是任务 JSON：${body.take(80)}")
        val jobs = (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let {
                Job(
                    id = it.optString("id"),
                    type = it.optString("type"),
                    payload = it.optJSONObject("payload") ?: JSONObject(),
                    age = it.optLong("age"),
                    timeoutMs = it.optLong("timeoutMs", 0L)
                )
            }
        }.filter { it.id.isNotEmpty() && it.type.isNotEmpty() }
        Pending(jobs = jobs, debug = obj.optBoolean("debug", false))
    }

    /**
     * 心跳 / 探活：GET /api/m/info。返回服务器版本号，失败抛异常。
     * 服务里定时调一次，保证「连上了就一直在线」而不只是开局能连。
     */
    suspend fun info(base: String, token: String): String = withContext(Dispatchers.IO) {
        val url = "$base/api/m/info"
        val (code, body) = request("GET", url, token, null, 10000)
        if (code !in 200..299) throw RemoteException(explain(code, body))
        val obj = runCatching { JSONObject(body) }.getOrNull()
            ?: throw RemoteException("返回的不是 JSON：${body.take(60)}")
        obj.optString("version").ifEmpty { obj.optString("app", "FnReader") }
    }

    /**
     * 回结果：成功带 data，失败带 error。
     */
    suspend fun submit(
        base: String,
        token: String,
        id: String,
        ok: Boolean,
        data: JSONObject? = null,
        error: String? = null,
        deviceId: String = ""
    ): Unit = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("id", id)
            // 服务端要按设备统计「这活是哪台机器干的」，缺了就在 recent 里查无此人
            if (deviceId.isNotEmpty()) put("deviceId", deviceId)
            put("ok", ok)
            if (data != null) put("data", data)
            if (!error.isNullOrBlank()) put("error", error)
        }
        val url = "$base/api/m/remote/result"
        val (code, body) = request("POST", url, token, payload.toString(), 20000)
        if (code !in 200..299) throw RemoteException(explain(code, body))
        // 2.6.12 起：本机若被判为调试设备，服务端返回 {ok:true, accepted:false, ignored:true}，
        // 结果被直接丢弃、任务还在等真正的设备。这里必须当失败抛出去，否则会误以为传成功了。
        val obj = runCatching { JSONObject(body) }.getOrNull()
        if (obj != null && obj.optBoolean("ignored", false)) {
            val why = obj.optString("reason").ifEmpty { "调试设备结果已忽略" }
            throw RemoteException(
                "$why：本机设备 ID 或名称命中调试规则" +
                    "（ID 含 bus-debug/busmon/monitor/mock/fake/e2e/debug，或名称含「调试」「监控」「测试机」），" +
                    "改动其一后重连即可正常回传"
            )
        }
        // 2.6.17 起结果幂等，服务端 ok 可能回字符串：
        //  - duplicate：同一任务已回传过，服务端不重复触发业务，属正常，不重试也不报错；
        //  - stale：30 秒领取锁过期后任务被别的设备领走，本次回传被丢弃，同样无需重试。
        if (obj != null) {
            when (obj.opt("ok")) {
                "duplicate", "stale" -> return@withContext
            }
        }
    }

    /**
     * 下载电子书原文件到本地缓存。支持断点续传：已有部分文件就带 Range 接着下。
     * fileUrl 可能是相对路径（/api/m/ebook/file/xxx）。
     */
    suspend fun downloadToFile(
        base: String,
        token: String,
        fileUrl: String,
        dest: File,
        expectedSize: Long = 0
    ): File = withContext(Dispatchers.IO) {
        val url = if (fileUrl.startsWith("http://", true) || fileUrl.startsWith("https://", true)) {
            fileUrl
        } else {
            base.trimEnd('/') + "/" + fileUrl.trimStart('/')
        }
        if (expectedSize > 0 && dest.exists() && dest.length() == expectedSize) return@withContext dest
        dest.parentFile?.mkdirs()
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 10000
            conn.readTimeout = 90000
            if (token.isNotEmpty()) conn.setRequestProperty("X-Api-Token", token)
            val start = if (dest.exists()) dest.length() else 0L
            if (start > 0) conn.setRequestProperty("Range", "bytes=$start-")
            val code = conn.responseCode
            if (code !in 200..299) {
                val body = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                throw RemoteException(explain(code, body))
            }
            val append = start > 0 && code == 206
            conn.inputStream.use { input ->
                java.io.FileOutputStream(dest, append).use { output ->
                    input.copyTo(output)
                }
            }
            if (expectedSize > 0 && dest.length() != expectedSize) {
                throw RemoteException("文件下载不完整：${dest.length()} / $expectedSize")
            }
            dest
        } finally {
            conn?.disconnect()
        }
    }

    /** 上传一个电子书 JSON 分片（明文 JSON，服务端限制 8MB/片） */
    suspend fun uploadEbookPart(
        base: String,
        token: String,
        sha1: String,
        seq: Int,
        total: Int,
        json: String
    ): JSONObject = withContext(Dispatchers.IO) {
        val url = "$base/api/m/ebook/part?sha1=$sha1&seq=$seq&total=$total"
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10000
            conn.readTimeout = 60000
            conn.doOutput = true
            if (token.isNotEmpty()) conn.setRequestProperty("X-Api-Token", token)
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val bytes = json.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw RemoteException(explain(code, body))
            runCatching { JSONObject(body) }.getOrDefault(JSONObject())
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * 单章按需回传（toc-only 模式的补章接口）
     * `POST /api/m/ebook/chapter?sha1=&index=`，请求体见 FnReaderEbook.buildChapter。
     */
    suspend fun uploadEbookChapter(
        base: String,
        token: String,
        sha1: String,
        index: Int,
        json: String
    ): JSONObject = withContext(Dispatchers.IO) {
        val url = "$base/api/m/ebook/chapter?sha1=$sha1&index=$index"
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10000
            conn.readTimeout = 30000
            conn.doOutput = true
            if (token.isNotEmpty()) conn.setRequestProperty("X-Api-Token", token)
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val bytes = json.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw RemoteException(explain(code, body))
            runCatching { JSONObject(body) }.getOrDefault(JSONObject())
        } finally {
            conn?.disconnect()
        }
    }

    // ---------------- 传书（本机电子书推给飞牛，2.4.0 起） ----------------

    /** 本地兜底清单：服务端没返回 formats 时才用（prc/azw 按 mobi 处理） */
    private val LOCAL_UPLOAD_EXTS = setOf("pdf", "mobi", "prc", "azw", "azw3", "epub", "txt")

    /**
     * 传书允许的扩展名：以服务端 `GET /api/ebook/upload` 返回的 `formats` 为准
     * （4.0.3 起带 `md`，4.0.5 起带 `nb`，由服务端转 md），没返回或为空时回落到本地清单。
     * 服务端加格式客户端自动跟上，不用两边各改一次。
     */
    private fun allowedUploadExts(info: JSONObject): Set<String> {
        val arr = info.optJSONArray("formats")
        if (arr != null && arr.length() > 0) {
            val out = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim().removePrefix(".").lowercase()
                if (s.isNotEmpty()) out.add(s)
            }
            if (out.isNotEmpty()) return out
        }
        return LOCAL_UPLOAD_EXTS
    }

    /**
     * 传书配置：`GET /api/ebook/upload`（走 X-Api-Token）→ `{enabled, token, dir, maxMB, formats, endpoint}`
     *
     * 上传令牌和读写令牌是两把：`uploadToken` 会被 `POST /api/ebook/upload/reset-token` 换掉，
     * 服务端重建 config 时也会重新随机生成，所以**每次现取**，不缓存、不写死。
     */
    suspend fun fetchUploadInfo(base: String, token: String): JSONObject = withContext(Dispatchers.IO) {
        val (code, body) = request("GET", "$base/api/ebook/upload", token, null, 20000)
        if (code !in 200..299) throw RemoteException(explain(code, body))
        runCatching { JSONObject(body.ifEmpty { "{}" }) }.getOrDefault(JSONObject())
    }

    /**
     * 传书：`POST /api/m/ebook/upload?name=<文件名>`，body 必须是裸二进制（服务端拒绝 multipart）。
     *
     * 上传令牌现取；遇上 `401 code:"upload-token"` 说明令牌刚被重置，重取一遍再试一次。
     *
     * @param open 每次调用都要能返回一个新的流（重试时会再要一次）
     * @param size 文件字节数，<= 0 时改用 chunked 上传
     */
    suspend fun uploadEbook(
        base: String,
        apiToken: String,
        fileName: String,
        size: Long,
        open: () -> InputStream
    ): JSONObject = withContext(Dispatchers.IO) {
        val info = fetchUploadInfo(base, apiToken)
        if (!info.optBoolean("enabled", true)) {
            throw RemoteException("服务端已关闭客户端传书（设置 → 手机接入 → 传书）")
        }
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val allowed = allowedUploadExts(info)
        if (ext !in allowed) {
            throw RemoteException("服务端只接收 " + allowed.joinToString(" / ") + "，这个文件是 .$ext")
        }
        val maxMB = info.optInt("maxMB", 1024)
        if (maxMB > 0 && size > maxMB.toLong() * 1024 * 1024) {
            throw RemoteException("文件 ${size / 1024 / 1024} MB，超过服务端上限 $maxMB MB")
        }
        var token = info.optString("token")
        if (token.isEmpty()) {
            throw RemoteException("服务端没返回上传令牌：去「设置 → 手机接入 → 传书令牌」重置一次")
        }
        repeat(2) { attempt ->
            val (code, body) = postEbookFile(base, token, fileName, size, open)
            if (code in 200..299) {
                return@withContext runCatching { JSONObject(body) }.getOrDefault(JSONObject())
            }
            val tag = runCatching { JSONObject(body).optString("code") }.getOrDefault("")
            if (attempt == 0 && code == 401 && tag == "upload-token") {
                // 令牌刚被换掉：重取一次再试，别让用户以为接口坏了
                token = fetchUploadInfo(base, apiToken).optString("token")
                if (token.isEmpty()) throw RemoteException(uploadError(code, body))
            } else {
                throw RemoteException(uploadError(code, body))
            }
        }
        throw RemoteException("传书失败：令牌取到就被重置了，再点一次即可")
    }

    /** 裸 body 上传一次，返回 (状态码, 响应文本) */
    private fun postEbookFile(
        base: String,
        uploadToken: String,
        fileName: String,
        size: Long,
        open: () -> InputStream
    ): Pair<Int, String> {
        val url = "$base/api/m/ebook/upload?name=${URLEncoder.encode(fileName, "UTF-8")}"
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10000
            conn.readTimeout = 120000
            conn.doOutput = true
            conn.setRequestProperty("X-Upload-Token", uploadToken)
            // 4.0.8 起服务端把 .md 当一等格式：按扩展名给对的 Content-Type，其余仍走二进制
            val ext = fileName.substringAfterLast('.', "").lowercase()
            conn.setRequestProperty(
                "Content-Type",
                if (ext == "md" || ext == "markdown") "text/markdown; charset=utf-8"
                else "application/octet-stream"
            )
            if (size > 0) {
                conn.setFixedLengthStreamingMode(size)
            } else {
                conn.setChunkedStreamingMode(64 * 1024)
            }
            open().use { input ->
                conn.outputStream.use { out -> input.copyTo(out, 64 * 1024) }
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to body
        } finally {
            conn?.disconnect()
        }
    }

    /** 传书失败提示：优先用服务端给的 error，再兜底通用文案 */
    private fun uploadError(code: Int, body: String): String {
        val err = runCatching { JSONObject(body).optString("error") }.getOrDefault("")
        return err.ifEmpty { explain(code, body) }
    }

    /**
     * 执行一个任务，返回要回传给服务端的 data。
     */
    suspend fun execute(job: Job): JSONObject = withContext(Dispatchers.IO) {
        when (job.type) {
            "search" -> search(job.payload)
            "toc" -> toc(job.payload)
            "content" -> content(job.payload)
            "rank" -> rank(job.payload)
            "bookinfo" -> bookInfo(job.payload)
            // 2.6.17 起 bookinfo 拆成 cover / intro 两个任务并行下发
            "cover" -> cover(job.payload)
            "intro" -> intro(job.payload)
            else -> throw RemoteException("不支持的任务类型：${job.type}")
        }
    }

    // ---------------- 三种任务 ----------------

    private fun source(sourceUrl: String): BookSource {
        if (sourceUrl.isBlank()) {
            Log.d("FnReaderRemote", "skipped empty source")
            throw SkipJobException("任务里没有书源地址")
        }
        appDb.bookSourceDao.getBookSource(sourceUrl)?.let { return it }
        // 飞牛库里存的地址和本机可能差个结尾斜杠 / http(s)，按归一化再找一遍
        val key = normalizeUrl(sourceUrl)
        appDb.bookSourceDao.allTextEnabled.firstOrNull {
            normalizeUrl(it.bookSourceUrl) == key
        }?.let { return it }
        throw RemoteException("本机没有这个书源，先在「导入书源」里加进来：$sourceUrl")
    }

    private fun normalizeUrl(url: String): String =
        url.trim().lowercase()
            .removePrefix("https://")
            .removePrefix("http://")
            .trimEnd('/')

    private suspend fun search(payload: JSONObject): JSONObject {
        val bs = source(payload.optString("source"))
        val key = payload.optString("key")
        if (key.isEmpty()) throw RemoteException("任务里没有搜索关键词")
        val kw = key.trim()
        var list = runCatching { WebBook.searchBookAwait(bs, key, 1) }.getOrDefault(emptyList())
        if (list.isEmpty()) {
            // 顶点小说这类站按 IP 限流「搜索间隔15秒」，服务端批量派发时常常抓到空结果页；
            // 站点不给结果时先用本机书架里同源、同名的书兜底，服务端就能把这本书搜出来
            list = localShelfMatch(bs, kw)
        }
        val books = JSONArray()
        list.forEach { b ->
            books.put(JSONObject().apply {
                put("name", b.name)
                put("author", b.author)
                put("bookUrl", b.bookUrl)
                put("coverUrl", b.coverUrl.orEmpty())
                put("intro", b.intro.orEmpty())
                put("kind", b.kind.orEmpty())
                put("lastChapter", b.latestChapterTitle.orEmpty())
                put("origin", b.origin)
                put("originName", b.originName)
            })
        }
        return JSONObject().put("books", books)
    }

    /**
     * 站点搜索被限流 / 关键词命中不到时，拿本机书架里同一书源的书兑底：
     * 书名包含关键词即可，字段齐全，服务端能直接建书并取目录。
     */
    private fun localShelfMatch(bs: BookSource, key: String): List<SearchBook> {
        val normKey = key.replace(" ", "").lowercase()
        if (normKey.isEmpty()) return emptyList()
        return appDb.bookDao.all
            .filter { book ->
                book.name.isNotBlank() &&
                    book.origin == bs.bookSourceUrl &&
                    book.name.replace(" ", "").lowercase().contains(normKey)
            }
            .take(10)
            .map { book ->
                SearchBook(
                    bookUrl = book.bookUrl,
                    origin = book.origin,
                    originName = book.originName,
                    name = book.name,
                    author = book.author,
                    kind = book.kind,
                    coverUrl = book.coverUrl,
                    intro = book.intro,
                    latestChapterTitle = book.latestChapterTitle
                )
            }
    }

    private suspend fun toc(payload: JSONObject): JSONObject {
        val bs = source(payload.optString("source"))
        val bookUrl = payload.optString("bookUrl")
        if (bookUrl.isEmpty()) throw RemoteException("任务里没有书籍地址")
        val book = Book(
            bookUrl = bookUrl,
            tocUrl = bookUrl,
            origin = bs.bookSourceUrl,
            originName = bs.bookSourceName
        ).apply {
            name = payload.optString("name")
            author = payload.optString("author")
        }
        val result = WebBook.getChapterListAwait(bs, book)
        val chapters = FnReaderToc.normalize(result.getOrThrow())
        val array = JSONArray()
        chapters.forEachIndexed { index, chapter ->
            array.put(JSONObject().apply {
                put("index", index)
                put("title", chapter.title)
                put("url", chapter.url)
            })
        }
        return JSONObject().put("chapters", array).put("normalized", true)
    }

    private suspend fun content(payload: JSONObject): JSONObject {
        val bs = source(payload.optString("source"))
        val chapterUrl = payload.optString("chapterUrl")
        if (chapterUrl.isEmpty()) throw RemoteException("任务里没有章节地址")
        val bookUrl = payload.optString("bookUrl").ifEmpty { chapterUrl }
        val book = Book(
            bookUrl = bookUrl,
            tocUrl = bookUrl,
            origin = bs.bookSourceUrl,
            originName = bs.bookSourceName
        )
        val chapter = BookChapter(
            url = chapterUrl,
            title = payload.optString("title"),
            baseUrl = bookUrl,
            bookUrl = bookUrl,
            index = payload.optInt("index", 0)
        )
        val text = WebBook.getContentAwait(
            bookSource = bs,
            book = book,
            bookChapter = chapter,
            needSave = false
        )
        // 3.4.3 §17.8：正文除 paragraphs 外再回一份 markdown（段落之间空行拼接），
        // 服务端阅读页按 markdown 渲染；paragraphs 保持原样，旧服务端忽略新字段不受影响。
        val paragraphs = JSONArray()
        val markdown = StringBuilder()
        text.split("\n").forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isNotEmpty()) {
                paragraphs.put(trimmed)
                if (markdown.isNotEmpty()) markdown.append("\n\n")
                markdown.append(trimmed)
            }
        }
        return JSONObject().apply {
            put("paragraphs", paragraphs)
            put("markdown", markdown.toString())
            put("title", chapter.title)
        }
    }

    // ---------------- 详情/简介补全（bookinfo，服务端 2.0.0 新增） ----------------

    /*
     * 服务端抓简介这条路是残的（起点详情页 202 反爬、晋江字体混淆），所以缺简介时把任务丢给手机：
     * payload={bookUrl, source, name, author}。手机用本机书源的详情规则抓完回传，
     * 字段全部可选，拿不到就省略——回空串服务端会当成「这书没简介」不再重试，所以宁缺勿滥。
     */
    private suspend fun bookInfo(payload: JSONObject): JSONObject {
        val info = fetchMediaBook(payload)
        val introText = info.intro?.let { plainText(it) }
        return JSONObject().apply {
            if (!introText.isNullOrBlank()) put("intro", introText)
            info.author?.takeIf { it.isNotBlank() }?.let { put("author", it) }
            info.coverUrl?.takeIf { it.isNotBlank() }?.let { put("coverUrl", it) }
            info.kind?.takeIf { it.isNotBlank() }?.let { put("kind", it) }
            info.wordCount?.takeIf { it.isNotBlank() }?.let { put("wordCount", it) }
            info.latestChapterTitle?.takeIf { it.isNotBlank() }?.let { put("lastChapter", it) }
            if (info.totalChapterNum > 0) put("totalChapterNum", info.totalChapterNum)
        }
    }

    /**
     * 2.6.17 起把 bookinfo 拆成 cover / intro 两个任务并行下发（payload 与 bookinfo 相同：
     * {bookUrl, source, name, author}）。bookinfo / cover / intro 共用这一次详情抓取，
     * 再按任务类型只回对应字段；拿不到的字段省略，服务端会自动回退到 bookinfo，不要硬塞空串。
     */
    private suspend fun fetchMediaBook(payload: JSONObject): Book {
        val bookUrl = payload.optString("bookUrl")
        if (bookUrl.isEmpty()) throw RemoteException("任务里没有书籍详情页地址")
        val bs = matchSource(payload.optString("source"), bookUrl)
        val book = Book(
            bookUrl = bookUrl,
            tocUrl = bookUrl,
            origin = bs.bookSourceUrl,
            originName = bs.bookSourceName
        ).apply {
            name = payload.optString("name")
            author = payload.optString("author")
        }
        return WebBook.getBookInfoAwait(bs, book)
    }

    /** 只取封面：服务端读 data.coverUrl（或 data.url），取不到就回空对象 */
    private suspend fun cover(payload: JSONObject): JSONObject {
        val info = fetchMediaBook(payload)
        return JSONObject().apply {
            info.coverUrl?.takeIf { it.isNotBlank() }?.let { put("coverUrl", it) }
        }
    }

    /** 只取简介与元数据：字段全部可选，拿不到就省略 */
    private suspend fun intro(payload: JSONObject): JSONObject {
        val info = fetchMediaBook(payload)
        val introText = info.intro?.let { plainText(it) }
        return JSONObject().apply {
            if (!introText.isNullOrBlank()) put("intro", introText)
            info.author?.takeIf { it.isNotBlank() }?.let { put("author", it) }
            info.kind?.takeIf { it.isNotBlank() }?.let { put("kind", it) }
            info.wordCount?.takeIf { it.isNotBlank() }?.let { put("wordCount", it) }
            info.latestChapterTitle?.takeIf { it.isNotBlank() }?.let { put("lastChapter", it) }
            if (info.totalChapterNum > 0) put("totalChapterNum", info.totalChapterNum)
        }
    }

    /**
     * bookinfo 的书源可能没给地址（服务端只存了书源 URL，有时是空的），
     * 这时按 bookUrl 的 host 去本机书源里捞一个能用的。
     */
    private fun matchSource(sourceUrl: String, bookUrl: String): BookSource {
        if (sourceUrl.isNotEmpty()) {
            runCatching { source(sourceUrl) }.getOrNull()?.let { return it }
        }
        val host = runCatching { URL(bookUrl).host }.getOrNull()
        if (!host.isNullOrEmpty()) {
            appDb.bookSourceDao.all.firstOrNull { candidate ->
                runCatching { URL(candidate.bookSourceUrl).host }.getOrNull() == host
            }?.let { return it }
        }
        throw RemoteException("没有匹配的书源：${sourceUrl.ifEmpty { host.orEmpty() }}")
    }

    /** 富文本简介转纯文本：`<br>` 换成换行，标签全去，再压掉多余的空白行 */
    private fun plainText(html: String): String {
        var text = runCatching { HtmlFormatter.formatKeepImg(html, null) }.getOrElse { html }
        text = text.replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
        return text.lines()
            .joinToString("\n") { it.trim() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    // ---------------- 榜单（rank） ----------------

    /*
     * 服务端抓起点榜单常被反爬挡住（返回 202 挑战页），文档 §15 说「软总线有在线手机就先让手机抓」，
     * 于是建一个 type=rank、payload={url} 的任务丢下来，手机抓完把结构化的 books 回上去。
     * 服务端拿到 data 后直接当 /api/daily 的结果用，所以这里必须给 source / url / books。
     */
    private suspend fun rank(payload: JSONObject): JSONObject {
        val url = payload.optString("url").ifEmpty { "https://www.qidian.com/rank/recom/" }
        val html = httpGetText(url)
        // 起点被反爬时会返回一段很短的挑战页，解析它只会得到空气，尽早报错让服务端换源
        if (html.length < 10000) {
            throw RemoteException("榜单页只拿到 ${html.length} 字节，八成被反爬拦了：$url")
        }
        val doc = Jsoup.parse(html, url)
        val books = JSONArray()
        val seen = HashSet<String>()
        when {
            url.contains("zongheng.com") -> doc.select(".zh-modules-rank-book").forEach { el ->
                val a = el.selectFirst(".book-rank--title-text a") ?: return@forEach
                val name = (a.attr("title").ifEmpty { a.text() }).trim()
                val href = a.attr("href").trim()
                if (name.isEmpty() || href.isEmpty()) return@forEach
                val abs = href.toAbsolute(url)
                if (!seen.add(abs)) return@forEach
                books.put(JSONObject().apply {
                    put("name", name)
                    put("url", abs)
                    put("author", el.selectFirst(".auther")?.text()?.trim().orEmpty())
                    put("score", el.selectFirst(".rank-content-default__rank-text")?.text()?.trim().orEmpty())
                    put("cover", "")
                })
            }
            url.contains("17k.com") -> doc.select("a[href*=\"/book/\"]").forEach { a ->
                val href = a.attr("href").trim()
                if (!Regex("/book/\\d+\\.html").containsMatchIn(href)) return@forEach
                val name = (a.attr("title").ifEmpty { a.text() }).trim()
                if (name.isEmpty() || name.length > 40) return@forEach
                val abs = href.toAbsolute(url)
                if (!seen.add(abs)) return@forEach
                books.put(JSONObject().apply {
                    put("name", name)
                    put("url", abs)
                    put("author", "")
                    put("score", "")
                    put("cover", "")
                })
            }
            else -> doc.select(".book-img-text li, .rank-list li").forEach { li ->
                // 起点推荐榜：书名在 h2 a 里，作者在 .author 里，封面取第一个 img
                val a = li.selectFirst("h2 a, .book-mid-info h2 a") ?: return@forEach
                val name = a.text().trim()
                val href = a.attr("href").trim()
                if (name.isEmpty() || href.isEmpty()) return@forEach
                val abs = href.toAbsolute(url)
                if (!seen.add(abs)) return@forEach
                books.put(JSONObject().apply {
                    put("name", name)
                    put("url", abs)
                    put("author", li.selectFirst(".author a, .author")?.text()?.trim().orEmpty())
                    put("cover", li.selectFirst("img")?.attr("src")?.trim().orEmpty())
                    put("score", "")
                })
            }
        }
        if (books.length() == 0) throw RemoteException("榜单页解析出 0 本书，页面结构可能变了：$url")
        // 服务端拿 rank 序号当榜单名次，这里按抓取顺序补上
        for (i in 0 until books.length()) books.getJSONObject(i).put("rank", i + 1)
        return JSONObject().apply {
            put("source", if (url.contains("zongheng.com")) "纵横" else if (url.contains("17k.com")) "17K" else "起点")
            put("url", url)
            put("books", books)
        }
    }

    /** 抓一段网页文本（榜单页用）：浏览器 UA、跟随跳转、8 秒超时 */
    private fun httpGetText(url: String): String {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "Chrome/120.0.0.0 Mobile Safari/537.36"
            )
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw RemoteException("榜单页返回 HTTP $code")
            return body
        } finally {
            conn?.disconnect()
        }
    }

    /** 相对链接补成绝对地址（榜单页里的 href 多半是 /book/xxx） */
    private fun String.toAbsolute(base: String): String {
        if (startsWith("http://", true) || startsWith("https://", true)) return this
        if (startsWith("//")) return "https:" + this
        val root = runCatching { java.net.URI(base).let { "${it.scheme}://${it.host}" } }.getOrNull() ?: ""
        return if (startsWith("/")) root + this else root + "/" + this
    }

    // ---------------- 网络 ----------------

    /** @return HTTP 状态码 to 响应文本 */
    /**
     * 后台自动同步（书源 / 缓存）用的裸请求。返回 (状态码, 响应体)，
     * 非 2xx 由调用方决定是「不支持」还是「失败」。
     */
    suspend fun fetch(
        method: String,
        url: String,
        token: String,
        jsonBody: String? = null,
        readTimeoutMs: Int = 30000
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        request(method, url, token, jsonBody, readTimeoutMs)
    }

    /** 把 HTTP 状态码翻成人话，供自动同步的失败提示复用 */
    fun explainCode(code: Int, body: String): String = explain(code, body)

    /** 扫码配对结果：一次性 pairToken 换回的 apiToken 与规范化后的地址 */
    data class PairInfo(val base: String, val token: String, val name: String)

    /**
     * POST /api/connect/pair（文档 §17.9，4.0.1 起）：一次性配对码换令牌。
     * 配对码 10 分钟过期、单次使用，失败按 IP 限流（10 次 / 10 分钟）。
     * 4.0.0 的二维码里带的还是 apiToken，走不到这里，由界面直接写入。
     */
    suspend fun pair(base: String, pairToken: String, deviceName: String = ""): PairInfo =
        withContext(Dispatchers.IO) {
            val root = normalizeBase(base)
            if (root.isEmpty()) throw RemoteException("二维码里没有服务器地址")
            val body = JSONObject().apply {
                put("pairToken", pairToken)
                if (deviceName.isNotEmpty()) put("name", deviceName)
            }.toString()
            val (code, text) = request("POST", "$root/api/connect/pair", "", body, 15000)
            val obj = runCatching { JSONObject(text) }.getOrNull()
            val token = obj?.optString("token").orEmpty()
            if (code in 200..299 && obj != null && obj.optBoolean("ok", true) && token.isNotEmpty()) {
                return@withContext PairInfo(
                    base = normalizeBase(obj.optString("base").ifEmpty { root }),
                    token = token,
                    name = obj.optString("name")
                )
            }
            throw RemoteException(pairError(code, text))
        }

    /** 配对失败的原因：403 = 过期/已用，429 = 同一 IP 试太多次，404 = 服务端还没升级 */
    private fun pairError(code: Int, body: String): String {
        val lower = body.lowercase()
        return when {
            code == 403 || lower.contains("expired") || lower.contains("used") ->
                "配对码已过期或已被使用（二维码 10 分钟内有效且只能换一次，刷新网页端二维码再扫）"
            code == 429 ->
                "尝试太频繁被限流（同一 IP 10 分钟最多 10 次），过一会儿再扫"
            code == 404 -> "服务端没有 /api/connect/pair（版本低于 4.0.1），请先把飞牛端升级"
            body.isBlank() -> "配对失败（HTTP $code）"
            else -> "配对失败（HTTP $code）${body.take(80)}"
        }
    }
    private fun request(
        method: String,
        url: String,
        token: String,
        jsonBody: String?,
        readTimeoutMs: Int
    ): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 8000
            conn.readTimeout = readTimeoutMs
            if (token.isNotEmpty()) conn.setRequestProperty("X-Api-Token", token)
            conn.setRequestProperty("Accept", "application/json")
            if (jsonBody != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { out -> out.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to body
        } finally {
            conn?.disconnect()
        }
    }

    private fun explain(code: Int, body: String): String {
        val plain = body.trim()
        val lower = plain.lowercase()
        return when {
            // 4.0.3 起默认广域网模式：除 /api/health、/api/login、/api/connect/pair 外都要过登录门禁
            code == 401 && (lower.contains("\"login\"") || lower.contains("\"auth\"") ||
                lower.contains("accessmode") || lower.contains("登录")) ->
                "服务端开了登录校验（4.0.3 起广域网默认必须登录）：网页登录后在「设置 → 手机接入」取令牌，或用 App 的「扫码接入」换令牌"
            code == 401 || lower.contains("invalid token") || lower.contains("unauthorized") ->
                "令牌不对或已被重置（FnReader 设置 → 手机接入 → 重置后，App 里要重新填）"
            code == 403 -> "令牌没有访问这个接口的权限（HTTP 403）"
            code == 404 -> "接口不存在：地址里可能带了多余的路径（HTTP 404）"
            // 2.1.0 起：安装/升级后没在网页确认缓存位置，领任务会一直被 409 挡住
            code == 409 && (lower.contains("needconfirm") || lower.contains("缓存") || lower.contains("setup")) ->
                "飞牛还没确认缓存保存位置：去网页端「设置 → 缓存目录」点一次确认，App 不用改配置"
            plain.isEmpty() -> "服务端没有返回内容（HTTP $code）"
            plain.startsWith("<") -> "地址返回的是网页，不是手机接口"
            code >= 500 -> "服务端出错（HTTP $code）${plain.take(60)}"
            else -> "HTTP $code ${plain.take(80)}"
        }
    }

    /**
     * 把网络异常翻成用户能对照着排查的一句话：
     * 地址不通 / 端口不对 / 证书不受信任，三种原因的处理办法完全不同。
     */
    fun describeError(e: Throwable): String = when (e) {
        is RemoteException -> e.message ?: "请求失败"
        is java.net.SocketTimeoutException -> "等待超时（服务端没响应：端口被挡、服务卡住或网络太慢）"
        is java.net.UnknownHostException -> "找不到主机（地址写错，或手机 DNS 解析不了这个域名）"
        is java.net.ConnectException -> "连不上端口（服务没起来 / 端口不对 / 防火墙拦了）"
        is javax.net.ssl.SSLException -> "证书不受信任（自签或已过期；先换内网 http 地址确认能通）"
        is java.io.IOException -> "网络错误：${e.message ?: e.javaClass.simpleName}"
        else -> e.message ?: e.javaClass.simpleName
    }

}
