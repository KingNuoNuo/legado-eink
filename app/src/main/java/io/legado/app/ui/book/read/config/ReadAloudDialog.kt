package io.legado.app.ui.book.read.config

import android.content.DialogInterface
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.databinding.DialogReadAloudBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.model.AloudBuffer
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.today.EinkRefresh
import io.legado.app.utils.*
import io.legado.app.utils.viewbindingdelegate.viewBinding
import java.util.Locale


class ReadAloudDialog : BaseDialogFragment(R.layout.dialog_read_aloud) {

    private companion object {
        /** 语速存储沿用旧的整数偏移：实际倍速 = (值 + 5) / 10，故 0.1× = -4，3.0× = 25 */
        const val RATE_MIN = -4
        const val RATE_MAX = 25
        const val TIMER_STEP = 5
        const val TIMER_MAX = 180

        /**
         * 语速落库是即时的（面板数字马上变），但「重新合成」要合并连点：
         * 改一次语速等于整轮缓存全部失效重下，连点 5 次就是 5 轮全量请求，
         * TTS 源很容易被刷成 429/超时。攒 400ms 只发一次。
         */
        const val RATE_COMMIT_DELAY = 400L
    }

    private val rateCommitHandler = Handler(Looper.getMainLooper())
    private var rateCommitPending = false
    private val rateCommitTask = Runnable {
        rateCommitPending = false
        if (view == null) return@Runnable
        ReadAloud.upTtsSpeechRate(requireContext())
    }

    private val callBack: CallBack? get() = activity as? CallBack
    private val binding by viewBinding(DialogReadAloudBinding::bind)

    /** 常态文本色：异常态反白后用它还原 */
    private var bufferTextColor = Color.BLACK

    override fun onStart() {
        super.onStart()
        dialog?.window?.run {
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setBackgroundDrawableResource(android.R.color.transparent)
            decorView.setPadding(8.dpToPx(), 0, 8.dpToPx(), 8.dpToPx())
            val attr = attributes
            attr.dimAmount = 0.0f
            attr.gravity = Gravity.BOTTOM
            attributes = attr
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        (activity as ReadBookActivity).bottomDialog--
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        (activity as ReadBookActivity).bottomDialog++
        val bg = requireContext().bottomBackground
        val isLight = ColorUtils.isColorLight(bg)
        val textColor = requireContext().getPrimaryTextColor(isLight)
        binding.run {
            tvPre.setTextColor(textColor)
            tvNext.setTextColor(textColor)
            ivPlayPrev.setColorFilter(textColor)
            ivPlayPause.setColorFilter(textColor)
            ivPlayNext.setColorFilter(textColor)
            ivStop.setColorFilter(textColor)
            ivTimerReduce.setColorFilter(textColor)
            ivTimerAdd.setColorFilter(textColor)
            tvTimer.setTextColor(textColor)
            ivTtsSpeechReduce.setColorFilter(textColor)
            tvTtsSpeed.setTextColor(textColor)
            tvTtsSpeedValue.setTextColor(textColor)
            ivTtsSpeechAdd.setColorFilter(textColor)
            ivCatalog.setColorFilter(textColor)
            tvCatalog.setTextColor(textColor)
            ivMainMenu.setColorFilter(textColor)
            tvMainMenu.setTextColor(textColor)
            ivToBackstage.setColorFilter(textColor)
            tvToBackstage.setTextColor(textColor)
            ivSetting.setColorFilter(textColor)
            tvSetting.setTextColor(textColor)
            cbTtsFollowSys.setTextColor(textColor)
            tvTtsBufferState.setTextColor(textColor)
            tvAloudTitle.setTextColor(textColor)
            tvEngineLabel.setTextColor(textColor)
            tvEngineChoose.setTextColor(textColor)
        }
        initData()
        initBufferBar()
        initEngineSwitch()
        initEvent()
    }

    private fun initData() = binding.run {
        upPlayState()
        cbTtsFollowSys.isChecked = requireContext().getPrefBoolean("ttsFollowSys", true)
        upTtsSpeechRateEnabled(!cbTtsFollowSys.isChecked)
        upTimerValue()
        upBufferState()
    }

    /**
     * 标题右侧「音频缓冲进度位」：重试按钮复用「改语速」通道，
     * 已合成的片段直接命中缓存，只补失败段。
     */
    private fun initBufferBar() = binding.run {
        bufferTextColor = tvTtsBufferState.currentTextColor
        tvTtsBufferRetry.setOnClickListener {
            AloudBuffer.clearError()
            ReadAloud.upTtsSpeechRate(requireContext())
            upBufferState()
        }
    }

    /**
     * 引擎快捷切换：一个候选 = (显示名, 引擎值)。
     * 引擎值用 SpeakEngineDialog 的同一套编码：
     *  - 系统默认 = null
     *  - 系统 TTS = GSON(SelectItem(label, name))
     *  - HTTP TTS = id.toString()
     */
    private data class EngineItem(val label: String, val value: String?) {
        /** 选择弹窗里显示的名字带上当前标记，选中项一眼可见 */
        override fun toString(): String = label
    }

    private fun initEngineSwitch() = binding.run {
        upEngineName()
        // 整行 48dp 容器可点，点按区与「跟随系统」开关一致
        llEngineChoose.setOnClickListener { showEngineSelector() }
    }

    /**
     * 候选列表 = 系统默认 + 系统 TTS 引擎 + 全部 HTTP TTS。
     * 「晓晓」这类自定义 HTTP TTS 都从 appDb.httpTTSDao.all 取，
     * 之前上弹菜单只露出两行是被 dialog 窗口裁剪了，不是数据缺失。
     */
    private fun engineItems(): List<EngineItem> {
        val items = ArrayList<EngineItem>()
        items.add(EngineItem(getString(R.string.tts_engine_system_default), null))
        runCatching {
            val tts = TextToSpeech(requireContext(), null)
            tts.engines?.forEach {
                items.add(EngineItem(it.label, GSON.toJson(SelectItem(it.label, it.name))))
            }
            tts.shutdown()
        }
        appDb.httpTTSDao.all.forEach { items.add(EngineItem(it.name, it.id.toString())) }
        return items
    }

    private fun engineNameOf(value: String?): String {
        if (value == null) return getString(R.string.tts_engine_system_default)
        if (StringUtils.isNumeric(value)) {
            return appDb.httpTTSDao.getName(value.toLong())
                ?: getString(R.string.tts_engine_system_default)
        }
        return GSON.fromJsonObject<SelectItem<String>>(value).getOrNull()?.title
            ?: getString(R.string.tts_engine_system_default)
    }

    /** 名字取 ReadAloud.ttsEngine（书本级优先），切换瞬间显示「切换中…」 */
    private fun upEngineName(name: String? = null) {
        binding.tvEngineChoose.text = name ?: engineNameOf(ReadAloud.ttsEngine)
    }

    /**
     * 标准选择弹窗（context.selector）：居中、D 标准外框、每行点按区与
     * 「跟随系统」开关一样是整行，不再用会被裁剪的 PopupWindow 上弹菜单。
     */
    private fun showEngineSelector() {
        val items = engineItems()
        val labels = items.map { it.label } + getString(R.string.tts_engine_manage)
        requireContext().selector(getString(R.string.tts_engine), labels) { _, index ->
            if (index < items.size) {
                applyEngine(items[index])
            } else {
                showDialogFragment(SpeakEngineDialog(object : SpeakEngineDialog.CallBack {
                    override fun upSpeakEngineSummary() = upEngineName()
                }))
            }
        }
    }

    /**
     * 切换引擎（走「仅本书」语义）：取消待办 → 立刻显示「切换中…」→
     * 400ms 去抖后写回书本并重建朗读类。已合成片段仍会因缓存键含引擎 url 而失效，
     * 这是换源固有代价，去抖只为避免连点连着重置多轮。
     */
    private fun applyEngine(item: EngineItem) {
        upEngineName(getString(R.string.tts_engine_switching))
        rateCommitHandler.removeCallbacks(engineCommitTask)
        pendingEngine = item
        rateCommitHandler.postDelayed(engineCommitTask, RATE_COMMIT_DELAY)
    }

    private var pendingEngine: EngineItem? = null
    private val engineCommitTask = Runnable {
        val item = pendingEngine ?: return@Runnable
        pendingEngine = null
        if (view == null) return@Runnable
        ReadBook.book?.setTtsEngine(item.value)
        upEngineName(item.label)
        ReadAloud.upReadAloudClass()
        EinkRefresh.partial(binding.tvEngineChoose)
    }

    private fun initEvent() = binding.run {
        llMainMenu.setOnClickListener {
            callBack?.showMenuBar()
            dismissAllowingStateLoss()
        }
        llSetting.setOnClickListener {
            ReadAloudConfigDialog().show(childFragmentManager, "readAloudConfigDialog")
        }
        tvPre.setOnClickListener { ReadBook.moveToPrevChapter(upContent = true, toLast = false) }
        tvNext.setOnClickListener { ReadBook.moveToNextChapter(true) }
        ivStop.setOnClickListener {
            ReadAloud.stop(requireContext())
            dismissAllowingStateLoss()
        }
        ivPlayPause.setOnClickListener { callBack?.onClickReadAloud() }
        ivPlayPrev.setOnClickListener { ReadAloud.prevParagraph(requireContext()) }
        ivPlayNext.setOnClickListener { ReadAloud.nextParagraph(requireContext()) }
        llCatalog.setOnClickListener { callBack?.openChapterList() }
        llToBackstage.setOnClickListener { callBack?.finish() }
        cbTtsFollowSys.setOnCheckedChangeListener { _, isChecked ->
            AppConfig.ttsFlowSys = isChecked
            upTtsSpeechRateEnabled(!isChecked)
            // 切换“跟随系统”需要重载 TTS 引擎才能拿到系统语速；同样走合并通道，避免与连点叠加
            commitSpeechRate()
        }
        ivTtsSpeechReduce.setOnClickListener {
            setSpeechRate(AppConfig.ttsSpeechRate - 1)
        }
        ivTtsSpeechAdd.setOnClickListener {
            setSpeechRate(AppConfig.ttsSpeechRate + 1)
        }
        ivTimerReduce.setOnClickListener { changeTimer(-TIMER_STEP) }
        ivTimerAdd.setOnClickListener { changeTimer(TIMER_STEP) }
    }

    private fun upTtsSpeechRateEnabled(enabled: Boolean) {
        binding.run {
            tvTtsSpeedValue.visible(enabled)
            upRateUi()
        }
    }

    /** 语速：写配置 → 立刻刷新数值 → 合并连点后再通知服务重建 */
    private fun setSpeechRate(value: Int) {
        val next = value.coerceIn(RATE_MIN, RATE_MAX)
        if (next != AppConfig.ttsSpeechRate) {
            AppConfig.ttsSpeechRate = next
            commitSpeechRate()
        }
        upRateUi()
        EinkRefresh.partial(binding.tvTtsSpeedValue)
    }

    /**
     * 语速/跟随系统的改动合并成一次服务调用。
     * 每次都把上一次的待办撤掉，最后一次点击后 [RATE_COMMIT_DELAY] 才真正触发重建；
     * 单点也会延迟 400ms，换来的是连点不再产生 N 轮全量重合成。
     */
    private fun commitSpeechRate() {
        rateCommitPending = true
        rateCommitHandler.removeCallbacks(rateCommitTask)
        rateCommitHandler.postDelayed(rateCommitTask, RATE_COMMIT_DELAY)
    }

    override fun onDestroyView() {
        rateCommitHandler.removeCallbacks(rateCommitTask)
        rateCommitHandler.removeCallbacks(engineCommitTask)
        // 面板被关掉时把攒着的那次改动补发出去，否则「点完语速/引擎马上关面板」会丢掉
        if (rateCommitPending && isAdded) {
            rateCommitPending = false
            ReadAloud.upTtsSpeechRate(requireContext())
        }
        pendingEngine?.let { item ->
            pendingEngine = null
            ReadBook.book?.setTtsEngine(item.value)
            ReadAloud.upReadAloudClass()
        }
        super.onDestroyView()
    }

    private fun upRateUi() = binding.run {
        val v = AppConfig.ttsSpeechRate.coerceIn(RATE_MIN, RATE_MAX)
        tvTtsSpeedValue.text = String.format(Locale.US, "%.1f×", (v + 5) / 10f)
        val enabled = !cbTtsFollowSys.isChecked
        ivTtsSpeechReduce.isEnabled = enabled && v > RATE_MIN
        ivTtsSpeechAdd.isEnabled = enabled && v < RATE_MAX
    }

    /** 定时：0 = 关闭；运行中按剩余时间加减，否则按已保存的设定值 */
    private fun changeTimer(delta: Int) {
        val base = if (BaseReadAloudService.timeMinute > 0) {
            BaseReadAloudService.timeMinute
        } else {
            AppConfig.ttsTimer
        }
        val next = (base + delta).coerceIn(0, TIMER_MAX)
        AppConfig.ttsTimer = next
        ReadAloud.setTimer(requireContext(), next)
        upTimerValue()
        EinkRefresh.partial(binding.tvTimer)
    }

    private fun upTimerValue() = binding.run {
        val minute = if (BaseReadAloudService.timeMinute > 0) {
            BaseReadAloudService.timeMinute
        } else {
            AppConfig.ttsTimer
        }
        tvTimer.text = if (minute <= 0) {
            getString(R.string.aloud_timer_zero)
        } else {
            getString(R.string.aloud_timer_minutes, minute)
        }
        ivTimerReduce.isEnabled = minute > 0
        ivTimerAdd.isEnabled = minute < TIMER_MAX
    }

    private fun upPlayState() {
        if (!BaseReadAloudService.pause) {
            binding.ivPlayPause.setImageResource(R.drawable.ic_pause_24dp)
            binding.ivPlayPause.contentDescription = getString(R.string.pause)
        } else {
            binding.ivPlayPause.setImageResource(R.drawable.ic_play_24dp)
            binding.ivPlayPause.contentDescription = getString(R.string.audio_play)
        }
        val bg = requireContext().bottomBackground
        val isLight = ColorUtils.isColorLight(bg)
        val textColor = requireContext().getPrimaryTextColor(isLight)
        binding.ivPlayPause.setColorFilter(textColor)
    }

    /**
     * 渲染标题右侧的缓冲状态位。
     *
     * 读的是 [AloudBuffer] 的快照，事件只负责叫醒（节流派发在 model 层做，
     * 见 缓存进度ANR修复.md 的教训）。四态：
     *  - 未朗读 / 播报中（本地 TTS 无缓冲队列，进度条隐藏）
     *  - 缓冲中（ready 还没满，进度条灰段 = 已就绪）
     *  - 就绪（本章剩余片段已全部落盘）
     *  - 异常（有片段合成失败、已静音兜底）→ 胶囊反白 + 顶部提示条 + 重试
     */
    private fun upBufferState() {
        if (view == null) return
        binding.run {
            val total = AloudBuffer.total
            val ready = AloudBuffer.ready
            val played = AloudBuffer.played
            val failed = AloudBuffer.failed
            val running = BaseReadAloudService.isRun
            val error = running && failed > 0
            tvTtsBufferState.text = when {
                !running -> getString(R.string.tts_buffer_idle)
                total <= 0 -> if (BaseReadAloudService.pause) {
                    getString(R.string.tts_buffer_local_paused)
                } else {
                    getString(R.string.tts_buffer_local)
                }

                failed > 0 -> getString(R.string.tts_buffer_error, ready, total)
                ready <= 0 -> getString(R.string.tts_buffer_starting)
                ready >= total -> getString(R.string.tts_buffer_ready, ready, total)
                else -> getString(R.string.tts_buffer_progress, ready, total)
            }
            tvTtsBufferState.setBackgroundResource(
                if (error) R.drawable.bg_tts_state_pill_error else R.drawable.bg_tts_state_pill
            )
            tvTtsBufferState.setTextColor(if (error) Color.WHITE else bufferTextColor)
            // 本地 TTS 没有缓冲队列：整条进度条收起，只留状态胶囊
            abTtsBuffer.visible(total > 0)
            if (total > 0) {
                abTtsBuffer.setRatio(
                    ready.toFloat() / total,
                    played.toFloat() / total
                )
            }
            llTtsBufferError.visible(error)
            if (error) {
                tvTtsBufferError.text = getString(
                    if (AloudBuffer.fatalError) {
                        R.string.tts_buffer_error_fatal
                    } else {
                        R.string.tts_buffer_error_strip
                    },
                    failed
                )
            }
            // 只刷这块脏矩形，别整窗重绘
            EinkRefresh.partial(abTtsBuffer)
            EinkRefresh.partial(tvTtsBufferState)
        }
    }


    override fun observeLiveBus() {
        observeEvent<Int>(EventBus.ALOUD_STATE) {
            upPlayState()
            upBufferState()
        }
        observeEvent<Int>(EventBus.READ_ALOUD_DS) { upTimerValue() }
        observeEvent<Int>(EventBus.ALOUD_BUFFER) { upBufferState() }
    }

    interface CallBack {
        fun showMenuBar()
        fun openChapterList()
        fun onClickReadAloud()
        fun finish()
    }
}