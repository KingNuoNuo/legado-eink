package io.legado.app.ui.book.read.config

import android.content.DialogInterface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import com.github.liuyueyi.quick.transfer.ChineseUtils
import com.github.liuyueyi.quick.transfer.constants.TransType
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.EventBus
import io.legado.app.constant.PunctuationCompressMode
import io.legado.app.databinding.DialogReadBookStyleBinding
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.font.FontSelectDialog
import io.legado.app.utils.*
import splitties.init.appCtx
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 阅读排版设置。
 * 阅读排版设置：这里只保留字号、字重、行距、缩进等排版项。
 */
class ReadStyleDialog : BaseDialogFragment(R.layout.dialog_read_book_style),
    FontSelectDialog.CallBack {

    private val binding by viewBinding(DialogReadBookStyleBinding::bind)
    private val callBack get() = activity as? ReadBookActivity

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

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        (activity as ReadBookActivity).bottomDialog++
        initView()
        initData()
        initViewEvent()
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        ReadBookConfig.save()
        (activity as ReadBookActivity).bottomDialog--
    }

    private fun initView() = binding.run {
        dsbTextSize.valueFormat = {
            (it + 5).toString()
        }
        dsbTextLetterSpacing.valueFormat = {
            ((it - 50) / 100f).toString()
        }
        dsbLineSize.valueFormat = { ((it - 10) / 10f).toString() }
        dsbParagraphSpacing.valueFormat = { (it / 10f).toString() }
        // 字重：进度 0..30 直接对应 0%..+30%（只有加粗，步进 1%）
        dsbTextWeight.valueFormat = { progress -> "+$progress%" }
    }

    private fun initData() {
        upView()
    }

    private fun initViewEvent() = binding.run {
        chineseConverter.onChanged {
            ChineseUtils.unLoad(*TransType.values())
            postEvent(EventBus.UP_CONFIG, true)
        }
        // 拖动中直接改全局 paint 并重绘正文（不重排 → Eink 不闪、即时可见）
        dsbTextWeight.onProgressChanged = { progress ->
            io.legado.app.ui.book.read.page.provider.ChapterProvider
                .previewTextWeight(progress * 10)
            callBack?.previewTextWeight(progress * 10)
        }
        // 松手落盘并整页重排（负值压缩字宽需要重新排版才能对齐）
        dsbTextWeight.onChanged = { progress ->
            ReadBookConfig.textWeight = progress * 10
            ReadBookConfig.textBold = 0
            postEvent(EventBus.UP_CONFIG, true)
        }
        tvTextFont.setOnClickListener {
            showDialogFragment<FontSelectDialog>()
        }
        tvTextIndent.setOnClickListener {
            context?.selector(
                title = getString(R.string.text_indent),
                items = resources.getStringArray(R.array.indent).toList()
            ) { _, index ->
                ReadBookConfig.paragraphIndent = "　".repeat(index)
                postEvent(EventBus.UP_CONFIG, true)
            }
        }
        tvPadding.setOnClickListener {
            dismissAllowingStateLoss()
            callBack?.showPaddingConfig()
        }
        tvPunctuationCompress.setOnClickListener {
            context?.selector(
                title = "标点挤压",
                items = PUNCTUATION_ITEMS.toList()
            ) { _, index ->
                ReadBookConfig.punctuationCompressMode = PUNCTUATION_MODES[index]
                upPunctuationView()
                postEvent(EventBus.UP_CONFIG, true)
            }
        }
        tvHangingPunctuation.setOnClickListener {
            context?.selector(
                title = "段首标点悬挂",
                items = listOf("开启", "关闭")
            ) { _, index ->
                ReadBookConfig.hangingPunctuation = index == 0
                upPunctuationView()
                postEvent(EventBus.UP_CONFIG, true)
            }
        }
        tvAntialias.setOnClickListener {
            context?.selector(
                title = "抗锯齿",
                items = listOf("关闭", "开启")
            ) { _, index ->
                val enable = index == 1
                io.legado.app.help.config.AppConfig.useAntiAlias = enable
                appCtx.putPrefBoolean(io.legado.app.constant.PreferKey.antiAlias, enable)
                upPunctuationView()
                postEvent(EventBus.UP_CONFIG, true)
            }
        }
        tvTip.setOnClickListener {
            val manager = parentFragmentManager
            dismissAllowingStateLoss()
            val infoDialog = TipConfigDialog()
            infoDialog.setOnDismissListener {
                ReadStyleDialog().show(manager, "readStyleDialog")
            }
            infoDialog.show(manager, "tipConfigDialog")
        }
        dsbTextSize.onChanged = {
            ReadBookConfig.textSize = it + 5
            postEvent(EventBus.UP_CONFIG, true)
        }
        dsbTextLetterSpacing.onChanged = {
            ReadBookConfig.letterSpacing = (it - 50) / 100f
            postEvent(EventBus.UP_CONFIG, true)
        }
        dsbLineSize.onChanged = {
            ReadBookConfig.lineSpacingExtra = it
            postEvent(EventBus.UP_CONFIG, true)
        }
        dsbParagraphSpacing.onChanged = {
            ReadBookConfig.paragraphSpacing = it
            postEvent(EventBus.UP_CONFIG, true)
        }
    }

    private fun upView() = binding.run {
        ReadBookConfig.let {
            dsbTextSize.progress = it.textSize - 5
            dsbTextLetterSpacing.progress = (it.letterSpacing * 100).toInt() + 50
            dsbLineSize.progress = it.lineSpacingExtra
            dsbParagraphSpacing.progress = it.paragraphSpacing
            dsbTextWeight.progress = it.textWeight / 10
        }

        upPunctuationView()
    }

    /** 标点挤压 / 段首悬挂 的当前值回显 */
    private fun upPunctuationView() = binding.run {
        val mode = ReadBookConfig.punctuationCompressMode
        tvPunctuationCompress.text = "挤压:${PUNCTUATION_ITEMS[PUNCTUATION_MODES.indexOf(mode)]}"
        tvHangingPunctuation.text = if (ReadBookConfig.hangingPunctuation) "悬挂:开" else "悬挂:关"
        tvAntialias.text =
            if (io.legado.app.help.config.AppConfig.useAntiAlias) "抗锯齿:开" else "抗锯齿:关"

    }

    override val curFontPath: String
        get() = ReadBookConfig.textFont

    override fun selectFont(path: String) {
        if (path != ReadBookConfig.textFont) {
            ReadBookConfig.textFont = path
            postEvent(EventBus.UP_CONFIG, true)
        }
    }

    companion object {
        private val PUNCTUATION_MODES = listOf(
            PunctuationCompressMode.None,
            PunctuationCompressMode.LineEnd,
            PunctuationCompressMode.Adjacent,
            PunctuationCompressMode.AdjacentLineEnd,
            PunctuationCompressMode.All,
        )
        private val PUNCTUATION_ITEMS = listOf(
            "不挤压", "仅行尾", "相邻标点", "相邻+行尾", "全部全角",
        )
    }

}
