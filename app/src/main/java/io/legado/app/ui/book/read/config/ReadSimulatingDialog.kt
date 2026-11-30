package io.legado.app.ui.book.read.config

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.appDb
import io.legado.app.databinding.DialogReadSimulatingEinkBinding
import io.legado.app.help.book.simulatedTotalChapterNum
import io.legado.app.model.ReadBook
import io.legado.app.ui.widget.eink.applyEinkDWindow
import io.legado.app.utils.dpToPx
import io.legado.app.utils.setLayout
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * 模拟追读设置（移植自支线，D 标准弹窗）。
 *
 * 语义：让连载书按「起始章节 + 天数 × 每日章数」推算“已解锁到第几章”，
 * 用于书架/目录呈现真实追更进度。数据落在 `Book.ReadConfig` 的
 * readSimulating / startDate / startChapter / dailyChapters 四个字段上。
 */
class ReadSimulatingDialog : BaseDialogFragment(R.layout.dialog_read_simulating_eink) {

    private val binding by viewBinding(DialogReadSimulatingEinkBinding::bind)

    override fun onStart() {
        super.onStart()
        applyEinkDWindow()
        dialog?.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog?.window?.setGravity(Gravity.BOTTOM)
        setLayout(0.96f, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val book = ReadBook.book
        if (book == null) {
            dismissAllowingStateLoss()
            return
        }
        val cfg = book.config
        refresh()

        binding.rowEnable.setOnClickListener {
            cfg.readSimulating = !cfg.readSimulating
            if (cfg.readSimulating) {
                if (cfg.startDate.isNullOrBlank()) cfg.startDate = LocalDate.now().toString()
                if (cfg.startChapter == null) cfg.startChapter = book.durChapterIndex
            }
            refresh()
        }
        binding.rowStartChapter.setOnClickListener {
            inputNumber("起始章节（0 表示从第 1 章开始）", cfg.startChapter ?: 0) { value ->
                cfg.startChapter = value.coerceAtLeast(0)
                cfg.startDate = LocalDate.now().toString()
                refresh()
            }
        }
        binding.rowDaily.setOnClickListener {
            inputNumber("每日章数", cfg.dailyChapters) { value ->
                cfg.dailyChapters = value.coerceIn(0, 50)
                refresh()
            }
        }
        binding.btnSave.setOnClickListener {
            book.readConfig = cfg
            CoroutineScope(Dispatchers.IO).launch {
                appDb.bookDao.update(book)
            }
            ReadBook.callBack?.upContent(resetPageOffset = false)
            toastOnUi("已保存模拟追读设置")
            dismissAllowingStateLoss()
        }
        binding.btnClose.setOnClickListener { dismissAllowingStateLoss() }
    }

    private fun refresh() {
        val book = ReadBook.book ?: return
        val cfg = book.config
        binding.tvEnable.text = if (cfg.readSimulating) "开" else "关"
        binding.tvStartChapter.text = (cfg.startChapter ?: 0).toString()
        binding.tvDaily.text = cfg.dailyChapters.toString()
        val simulated = book.simulatedTotalChapterNum()
        binding.tvCurrent.text = buildString {
            append("当前推算：第 ")
            append(simulated)
            append(" 章 / 共 ")
            append(book.totalChapterNum)
            append(" 章")
            if (cfg.readSimulating && !cfg.startDate.isNullOrBlank()) {
                append("（起始日 ")
                append(cfg.startDate)
                append("）")
            }
        }
    }

    private fun inputNumber(title: String, current: Int, onOk: (Int) -> Unit) {
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            setText(current.toString())
            setPadding(32, 24, 32, 24)
            inputType = InputType.TYPE_CLASS_NUMBER
            setSelection(text.length)
        }
        AlertDialog.Builder(ctx)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("确定") { _, _ ->
                input.text?.toString()?.toIntOrNull()?.let(onOk)
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
