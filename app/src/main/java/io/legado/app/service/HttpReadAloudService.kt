package io.legado.app.service

import android.app.PendingIntent
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.lifecycleScope
import com.script.ScriptException
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.data.entities.HttpTTS
import io.legado.app.exception.ConcurrentException
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.model.AloudBuffer
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.utils.FileUtils
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.printOnDebug
import io.legado.app.utils.servicePendingIntent
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Response
import org.htmlunit.corejs.javascript.WrappedException
import java.io.File
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import kotlin.coroutines.coroutineContext

/**
 * 在线朗读（微软 / 阿里 / 百度等 HTTP TTS）
 *
 * 播放层使用系统 [MediaPlayer]，零外部依赖。
 * 缓冲由自有逻辑承担：
 * 1. 整段合成结果落盘，文件名按「章节 + TTS 地址 + 语速 + 文本」做 MD5 内容寻址，重复朗读直接复用；
 * 2. 播放第 N 段时，第 N+1 段已在后台向 TTS 服务请求，形成顺序预取；
 * 3. 长段落按句切分，首句更早返回，降低首字延迟。
 */
class HttpReadAloudService : BaseReadAloudService() {

    /**
     * HTTP TTS 走网络流式请求，息屏后 CPU 休眠会直接掐断连接导致朗读中断，
     * 因此不论用户是否在设置里关闭唤醒锁，这里都强制持有。
     */
    override val forceWakeLock: Boolean = true

    companion object {
        /** 片段最小字数，避免切得过碎导致请求数暴涨 */
        private const val MIN_PIECE_LENGTH = 40

        /** 片段最大字数，超过则尝试按句切分 */
        private const val MAX_PIECE_LENGTH = 160

        private const val SENTENCE_END = "。！？!?；;…\n"
    }

    private data class SpeakSegment(
        val file: File,
        /** 片段文本在所属段落内的起始偏移 */
        val textOffset: Int,
        /** 片段文本长度 */
        val textLength: Int,
        /** 是否为所属段落的最后一片 */
        val isParagraphEnd: Boolean,
        /** 所属播放轮次；换页/换章后会自增，旧轮次的回调一律丢弃 */
        val generation: Int
    )

    /**
     * 待合成片段：本轮开始前一次性排好，用来给缓冲进度位提供分母。
     * [offset] 是该片段在所属段落内的起始偏移，[isParagraphEnd] 决定播完后是否推进段落。
     */
    private data class PiecePlan(
        val text: String,
        val offset: Int,
        val isParagraphEnd: Boolean
    )

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val segmentQueue = ArrayDeque<SpeakSegment>()
    private val queueLock = Any()
    private var currentSegment: SpeakSegment? = null
    private var mediaPlayer: MediaPlayer? = null
    private var released = false

    /** 播放轮次：每次 stopPlayback（换页/换章/改语速）都自增，用来作废在途的 MediaPlayer 回调 */
    private var generation = 0

    private val ttsFolderPath: String by lazy {
        cacheDir.absolutePath + File.separator + "httpTTS" + File.separator
    }
    private var speechRate: Int = AppConfig.speechRatePlay + 5
    private var downloadTask: Coroutine<*>? = null
    private var progressJob: Job? = null
    private var downloadErrorNo: Int = 0
    private var playErrorNo = 0
    private val downloadTaskActiveLock = Mutex()

    override fun onDestroy() {
        super.onDestroy()
        downloadTask?.cancel()
        stopPlayback()
        released = true
        Coroutine.async {
            removeCacheFile()
        }
    }

    override fun play() {
        pageChanged = false
        stopPlayback()
        if (!requestFocus()) return
        if (contentList.isEmpty()) {
            AppLog.putDebug("朗读列表为空")
            ReadBook.readAloud()
        } else {
            super.play()
            downloadAndPlayAudios()
        }
    }

    override fun playStop() {
        stopPlayback()
        downloadTask?.cancel()
        // 兜底：停止播放即释放唤醒锁；若是段落切换，后续 play() 会重新获取
        releaseWakeLockIfHeld()
    }

    private fun playNext() {
        val list = contentList
        val index = nowSpeak
        if (index !in list.indices) {
            // 换页/换章时旧音频的 onCompletion 先到、列表已被替换：丢弃这次推进，
            // 由新一轮 play() 重建队列继续（否则会 contentList[nowSpeak] 越界崩溃）
            AppLog.putDebug("朗读推进越界已忽略 nowSpeak=$index size=${list.size}")
            return
        }
        readAloudNumber += list[index].length + 1 - paragraphStartPos
        paragraphStartPos = 0
        if (index < list.lastIndex) {
            nowSpeak = index + 1
        } else {
            nextChapter()
        }
    }

    /**
     * 顺序合成整页文本，每完成一片就入队；播放器空闲时立即开始播。
     *
     * 面板标题右侧的「缓冲进度」分子分母都在这里产生：先用 [buildPiecePlan] 一次性
     * 排出本轮全部片段（纯文本切分，不碰网络/磁盘），再逐段合成并把结果写进
     * [AloudBuffer]。TTS 源坏掉时不再"静音继续、界面无声无息"——失败段会被计数，
     * 面板随即翻成异常态并给出重试入口。
     */
    private fun downloadAndPlayAudios() {
        stopPlayback()
        downloadTask?.cancel()
        downloadTask = execute {
            downloadTaskActiveLock.withLock {
                ensureActive()
                val httpTts = ReadAloud.httpTTS ?: throw NoStackTraceException("tts is null")
                // 本轮播放的轮次号：期间若换页/换章（stopPlayback 自增）则本批片段全部作废
                val gen = generation
                val plan = buildPiecePlan()
                AloudBuffer.start(plan.size)
                for (piece in plan) {
                    ensureActive()
                    if (gen != generation) return@withLock
                    val speakText = piece.text.replace(AppPattern.notReadAloudRegex, "")
                    val fileName = md5SpeakFileName(piece.text)
                    var silentReason: String? = null
                    if (speakText.isEmpty()) {
                        AppLog.put("阅读段落内容为空，使用无声音频代替。\n朗读文本：${piece.text}")
                        createSilentSound(fileName)
                    } else if (!hasSpeakFile(fileName)) {
                        try {
                            val inputStream = getSpeakStream(httpTts, speakText)
                            if (inputStream != null) {
                                createSpeakFile(fileName, inputStream)
                            } else {
                                createSilentSound(fileName)
                                silentReason = "TTS 无音频返回，已用静音续播"
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // 致命：连续失败已放弃本轮合成 → 面板提示条说"已暂停"
                            AloudBuffer.fail(e.localizedMessage, fatal = true)
                            pauseReadAloud()
                            return@withLock
                        }
                    }
                    if (silentReason != null) {
                        AloudBuffer.fail(silentReason)
                    } else {
                        AloudBuffer.readyOne()
                    }
                    enqueue(
                        SpeakSegment(
                            file = getSpeakFileAsMd5(fileName),
                            textOffset = piece.offset,
                            textLength = piece.text.length,
                            isParagraphEnd = piece.isParagraphEnd,
                            generation = gen
                        )
                    )
                }
            }
        }.onError {
            AppLog.put("朗读下载出错\n${it.localizedMessage}", it, true)
        }
    }

    /**
     * 排出本轮要合成/播放的全部片段（带段内字符偏移与"是否段末"）。
     * 只做字符串切分，可直接在协程线程跑；段落偏移越界时跳过该段而不是崩。
     */
    private fun buildPiecePlan(): List<PiecePlan> {
        val list = contentList
        if (list.isEmpty()) return emptyList()
        val start = nowSpeak.coerceIn(0, list.lastIndex)
        val plan = ArrayList<PiecePlan>()
        for (index in start until list.size) {
            var text = list[index]
            var offset = 0
            if (paragraphStartPos > 0 && index == start) {
                if (paragraphStartPos >= text.length) continue
                text = text.substring(paragraphStartPos)
                offset = paragraphStartPos
            }
            val pieces = splitToPieces(text)
            pieces.forEachIndexed { pieceIndex, piece ->
                plan.add(PiecePlan(piece, offset, pieceIndex == pieces.lastIndex))
                offset += piece.length
            }
        }
        return plan
    }

    /**
     * 长段落按句末标点切分，让第一句更快合成出声。
     */
    private fun splitToPieces(text: String): List<String> {
        if (text.length <= MAX_PIECE_LENGTH) return listOf(text)
        val pieces = ArrayList<String>()
        val builder = StringBuilder()
        for (ch in text) {
            builder.append(ch)
            if (ch in SENTENCE_END && builder.length >= MIN_PIECE_LENGTH) {
                pieces.add(builder.toString())
                builder.clear()
            }
        }
        if (builder.isNotEmpty()) pieces.add(builder.toString())
        return pieces.ifEmpty { listOf(text) }
    }

    private fun enqueue(segment: SpeakSegment) {
        synchronized(queueLock) {
            segmentQueue.addLast(segment)
        }
        mainHandler.post { playQueued() }
    }

    private fun playQueued() {
        if (released || pause || currentSegment != null) return
        while (true) {
            val next = synchronized(queueLock) { segmentQueue.removeFirstOrNull() } ?: return
            if (next.generation != generation) continue   // 上一轮遗留，跳过
            currentSegment = next
            playSegment(next)
            return
        }
    }

    private fun playSegment(segment: SpeakSegment) {
        val player = MediaPlayer()
        mediaPlayer = player
        try {
            player.setDataSource(segment.file.absolutePath)
            player.setOnPreparedListener { mp ->
                playErrorNo = 0
                if (pause || segment.generation != generation) return@setOnPreparedListener
                mp.start()
                upPlayPos(segment)
            }
            player.setOnCompletionListener {
                if (segment.generation != generation) {
                    // 上一轮的片段播完，此时段落列表已被换页/换章替换，不能再推进
                    return@setOnCompletionListener
                }
                currentSegment = null
                progressJob?.cancel()
                releasePlayer()
                AloudBuffer.playedOne()
                if (segment.isParagraphEnd) {
                    playNext()
                }
                playQueued()
            }
            player.setOnErrorListener { _, what, extra ->
                if (segment.generation != generation) {
                    return@setOnErrorListener true
                }
                AppLog.put("朗读错误 what=$what extra=$extra\n${segment.file.name}")
                currentSegment = null
                progressJob?.cancel()
                releasePlayer()
                playErrorNo++
                if (playErrorNo >= 5) {
                    toastOnUi("朗读连续5次错误, 最后一次错误代码($what/$extra)")
                    AppLog.put("朗读连续5次错误, 最后一次错误代码($what/$extra)", null, true)
                    ReadAloud.pause(this)
                } else {
                    if (segment.isParagraphEnd) {
                        playNext()
                    }
                    playQueued()
                }
                true
            }
            player.prepareAsync()
        } catch (e: Exception) {
            AppLog.put("朗读播放出错\n${e.localizedMessage}", e)
            currentSegment = null
            releasePlayer()
            playErrorNo++
            if (segment.isParagraphEnd) {
                playNext()
            }
            playQueued()
        }
    }

    private fun releasePlayer() {
        val player = mediaPlayer ?: return
        mediaPlayer = null
        runCatching { player.reset() }
        runCatching { player.release() }
    }

    private fun stopPlayback() {
        // 先自增轮次：在途的 MediaPlayer 回调（onCompletion/onError）随即失效，
        // 避免它们拿到新页面的 contentList 却用旧的 nowSpeak 推进而越界
        generation++
        // 缓冲快照属于「本轮」，换页/换章/停止后立刻清空，避免面板显示上一页的数字
        AloudBuffer.reset()
        progressJob?.cancel()
        synchronized(queueLock) {
            segmentQueue.clear()
        }
        currentSegment = null
        releasePlayer()
    }

    private suspend fun getSpeakStream(
        httpTts: HttpTTS,
        speakText: String
    ): InputStream? {
        while (true) {
            try {
                val analyzeUrl = AnalyzeUrl(
                    httpTts.url,
                    speakText = speakText,
                    speakSpeed = speechRate,
                    source = httpTts,
                    headerMapF = httpTts.getHeaderMap(true)
                )
                var response = analyzeUrl.getResponseAwait()
                coroutineContext.ensureActive()
                val checkJs = httpTts.loginCheckJs
                if (checkJs?.isNotBlank() == true) {
                    response = analyzeUrl.evalJS(checkJs, response) as Response
                }
                response.headers["Content-Type"]?.let { contentType ->
                    val ct = httpTts.contentType
                    if (contentType == "application/json") {
                        throw NoStackTraceException(response.body!!.string())
                    } else if (ct?.isNotBlank() == true) {
                        if (!contentType.matches(ct.toRegex())) {
                            throw NoStackTraceException("TTS服务器返回错误：" + response.body!!.string())
                        }
                    }
                }
                coroutineContext.ensureActive()
                response.body!!.byteStream().let { stream ->
                    downloadErrorNo = 0
                    return stream
                }
            } catch (e: Exception) {
                when (e) {
                    is CancellationException -> throw e
                    is ConcurrentException -> delay(e.waitTime.toLong())
                    is ScriptException, is WrappedException -> {
                        AppLog.put("js错误\n${e.localizedMessage}", e, true)
                        e.printOnDebug()
                        throw e
                    }

                    is SocketTimeoutException, is ConnectException -> {
                        downloadErrorNo++
                        if (downloadErrorNo > 5) {
                            val msg = "tts超时或连接错误超过5次\n${e.localizedMessage}"
                            AppLog.put(msg, e, true)
                            throw e
                        }
                    }

                    else -> {
                        downloadErrorNo++
                        val msg = "tts下载错误\n${e.localizedMessage}"
                        AppLog.put(msg, e)
                        e.printOnDebug()
                        if (downloadErrorNo > 5) {
                            val msg1 = "TTS服务器连续5次错误，已暂停阅读。"
                            AppLog.put(msg1, e, true)
                            throw e
                        } else {
                            AppLog.put("TTS下载音频出错，使用无声音频代替。\n朗读文本：$speakText")
                            break
                        }
                    }
                }
            }
        }
        return null
    }

    private fun md5SpeakFileName(content: String): String {
        return MD5Utils.md5Encode16(textChapter?.title ?: "") + "_" +
                MD5Utils.md5Encode16("${ReadAloud.httpTTS?.url}-|-$speechRate-|-$content")
    }

    private fun createSilentSound(fileName: String) {
        val file = createSpeakFile(fileName)
        file.writeBytes(resources.openRawResource(R.raw.silent_sound).readBytes())
    }

    private fun hasSpeakFile(name: String): Boolean {
        return FileUtils.exist("${ttsFolderPath}$name.mp3")
    }

    private fun getSpeakFileAsMd5(name: String): File {
        return File("${ttsFolderPath}$name.mp3")
    }

    private fun createSpeakFile(name: String): File {
        return FileUtils.createFileIfNotExist("${ttsFolderPath}$name.mp3")
    }

    private fun createSpeakFile(name: String, inputStream: InputStream) {
        FileUtils.createFileIfNotExist("${ttsFolderPath}$name.mp3").outputStream().use { out ->
            inputStream.use {
                it.copyTo(out)
            }
        }
    }

    /**
     * 移除缓存文件
     */
    private fun removeCacheFile() {
        val titleMd5 = MD5Utils.md5Encode16(textChapter?.title ?: "")
        FileUtils.listDirsAndFiles(ttsFolderPath)?.forEach {
            val isSilentSound = it.length() == 2160L
            if ((!it.name.startsWith(titleMd5)
                        && System.currentTimeMillis() - it.lastModified() > 600000)
                || isSilentSound
            ) {
                FileUtils.delete(it.absolutePath)
            }
        }
    }

    override fun pauseReadAloud(abandonFocus: Boolean) {
        super.pauseReadAloud(abandonFocus)
        progressJob?.cancel()
        runCatching { mediaPlayer?.pause() }
    }

    override fun resumeReadAloud() {
        super.resumeReadAloud()
        if (pageChanged) {
            play()
        } else {
            val player = mediaPlayer
            if (player != null) {
                runCatching { player.start() }
                currentSegment?.let { upPlayPos(it) }
            } else {
                mainHandler.post { playQueued() }
            }
        }
    }

    private fun upPlayPos(segment: SpeakSegment) {
        progressJob?.cancel()
        val chapter = textChapter ?: return
        val player = mediaPlayer ?: return
        val duration = runCatching { player.duration }.getOrDefault(0)
        if (duration <= 0 || segment.textLength <= 0) {
            upTtsProgress(readAloudNumber + segment.textOffset + 1)
            return
        }
        val startPos = runCatching { player.currentPosition }.getOrDefault(0)
        progressJob = lifecycleScope.launch {
            val sleep = (duration.toLong() / segment.textLength).coerceAtLeast(1L)
            var i = segment.textLength * startPos / duration
            while (isActive && i <= segment.textLength) {
                val absolute = readAloudNumber + segment.textOffset + i
                if (absolute > chapter.getReadLength(pageIndex + 1)) {
                    pageIndex++
                    if (pageIndex < chapter.pageSize) {
                        ReadBook.moveToNextPage()
                    }
                }
                upTtsProgress(absolute)
                i++
                delay(sleep)
            }
        }
    }

    /**
     * 更新朗读速度
     */
    override fun upSpeechRate(reset: Boolean) {
        downloadTask?.cancel()
        stopPlayback()
        speechRate = AppConfig.speechRatePlay + 5
        downloadAndPlayAudios()
    }

    override fun aloudServicePendingIntent(actionStr: String): PendingIntent? {
        return servicePendingIntent<HttpReadAloudService>(actionStr)
    }
}
