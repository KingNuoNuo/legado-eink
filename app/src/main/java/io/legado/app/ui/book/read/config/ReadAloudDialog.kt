package io.legado.app.ui.book.read.config

import android.content.DialogInterface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.EventBus
import io.legado.app.databinding.DialogReadAloudBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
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
    }

    private val callBack: CallBack? get() = activity as? CallBack
    private val binding by viewBinding(DialogReadAloudBinding::bind)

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
        }
        initData()
        initEvent()
    }

    private fun initData() = binding.run {
        upPlayState()
        cbTtsFollowSys.isChecked = requireContext().getPrefBoolean("ttsFollowSys", true)
        upTtsSpeechRateEnabled(!cbTtsFollowSys.isChecked)
        upTimerValue()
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
            // 切换“跟随系统”需要重载 TTS 引擎，才能拿到系统语速
            ReadAloud.upTtsSpeechRate(requireContext())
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

    /** 语速：写配置 → 立刻刷新数值 → 通知服务实时生效 */
    private fun setSpeechRate(value: Int) {
        val next = value.coerceIn(RATE_MIN, RATE_MAX)
        if (next != AppConfig.ttsSpeechRate) {
            AppConfig.ttsSpeechRate = next
            ReadAloud.upTtsSpeechRate(requireContext())
        }
        upRateUi()
        EinkRefresh.partial(binding.tvTtsSpeedValue)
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


    override fun observeLiveBus() {
        observeEvent<Int>(EventBus.ALOUD_STATE) { upPlayState() }
        observeEvent<Int>(EventBus.READ_ALOUD_DS) { upTimerValue() }
    }

    interface CallBack {
        fun showMenuBar()
        fun openChapterList()
        fun onClickReadAloud()
        fun finish()
    }
}