package io.legado.app.ui.file

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.legado.app.R
import io.legado.app.help.storage.StorageDirs
import io.legado.app.utils.dpToPx
import io.legado.app.utils.toastOnUi
import java.io.File

/**
 * 应用内目录选择器（D 标准自绘，不用系统 SAF 目录选择器）。
 *
 * 为什么要自己做：
 * 1. 系统选择器在不同 ROM 上外观五花八门，且与阅读器 D 标准（纸白 + 2dp 黑描边）不统一；
 * 2. 各家手机本地目录并不相同，用户需要能直接看到自己机器上的真实路径再挑；
 * 3. 传书 / 字体只需要一个绝对路径，拿 tree uri 反而还要再解析。
 *
 * 用法：DirPickDialog.show(context, startDir, "选择传书目录") { dir -> ... }
 */
object DirPickDialog {

    private const val ROW_HEIGHT_DP = 48

    fun show(
        context: Context,
        startDir: File?,
        title: String = "选择目录",
        onPick: (File) -> Unit
    ) {
        val ctx = context
        val ink = ContextCompat.getColor(ctx, R.color.primaryText)
        val metrics = ctx.resources.displayMetrics

        var current: File = normalize(startDir ?: StorageDirs.defaultRoot(ctx))

        val titleView = TextView(ctx).apply {
            text = title
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(ink)
            setPadding(16.dpToPx(), 0, 16.dpToPx(), 0)
        }

        val pathView = TextView(ctx).apply {
            textSize = 12f
            setTextColor(ink)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            setPadding(16.dpToPx(), 8.dpToPx(), 16.dpToPx(), 8.dpToPx())
        }

        val volumeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16.dpToPx(), 0, 16.dpToPx(), 8.dpToPx())
        }

        val listColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dpToPx(), 8.dpToPx(), 12.dpToPx(), 8.dpToPx())
        }

        val scroll = ScrollView(ctx).apply {
            isFillViewport = false
            addView(listColumn)
        }

        val panel = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(
            titleView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 44.dpToPx())
        )
        panel.addView(
            View(ctx).apply { setBackgroundResource(R.drawable.bg_eink_title_underline) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 2.dpToPx())
        )
        panel.addView(
            pathView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        panel.addView(
            volumeRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        panel.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (metrics.heightPixels * 0.44f).toInt()
            )
        )

        val dialog = android.app.Dialog(ctx)

        fun row(text: String, enabled: Boolean = true, onClick: (() -> Unit)? = null) =
            TextView(ctx).apply {
                this.text = text
                textSize = 16f
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(if (enabled) ink else 0xFF999999.toInt())
                setPadding(16.dpToPx(), 0, 16.dpToPx(), 0)
                setBackgroundResource(R.drawable.bg_eink_item_d)
                if (enabled && onClick != null) {
                    isClickable = true
                    setOnClickListener { onClick() }
                }
            }

        fun render() {
            pathView.text = "${StorageDirs.volumeName(ctx, current)} · ${current.absolutePath}"

            // 存储卷快捷入口：带卡机器可以一键切到存储卡根目录
            volumeRow.removeAllViews()
            StorageDirs.volumes(ctx).forEachIndexed { index, root ->
                val chip = TextView(ctx).apply {
                    text = StorageDirs.volumeName(ctx, root)
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setTextColor(ink)
                    setBackgroundResource(R.drawable.bg_tool_btn)
                    isClickable = true
                    setOnClickListener { current = root; render() }
                }
                volumeRow.addView(
                    chip,
                    LinearLayout.LayoutParams(0, 36.dpToPx(), 1f).apply {
                        if (index > 0) leftMargin = 8.dpToPx()
                    }
                )
            }

            listColumn.removeAllViews()
            fun addRow(view: TextView) {
                listColumn.addView(
                    view,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ROW_HEIGHT_DP.dpToPx()
                    ).apply { bottomMargin = 6.dpToPx() }
                )
            }

            current.parentFile?.let { parent ->
                addRow(row("\u2191 上级目录") { current = parent; render() })
            }
            val dirs = StorageDirs.subDirs(current)
            if (dirs.isEmpty()) {
                addRow(row("（此处没有子目录）", enabled = false))
            } else {
                dirs.forEach { dir ->
                    addRow(row(dir.name) {
                        if (dir.canRead()) {
                            current = dir
                            render()
                        } else {
                            ctx.toastOnUi("无法读取：${dir.name}")
                        }
                    })
                }
            }
            scroll.post { scroll.scrollTo(0, 0) }
        }

        fun actionButton(text: String, onClick: () -> Unit) = TextView(ctx).apply {
            this.text = text
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(ink)
            setBackgroundResource(R.drawable.bg_tool_btn)
            isClickable = true
            setOnClickListener { onClick() }
        }

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(12.dpToPx(), 8.dpToPx(), 12.dpToPx(), 12.dpToPx())
        }
        val buttons = listOf(
            actionButton("新建文件夹") {
                newFolderDialog(ctx, current) {
                    current = it
                    render()
                }
            },
            actionButton("取消") { dialog.dismiss() },
            actionButton("选择此目录") {
                if (!StorageDirs.isWritable(current)) {
                    ctx.toastOnUi("此目录不可写，请换一个")
                    return@actionButton
                }
                onPick(current)
                dialog.dismiss()
            }
        )
        buttons.forEachIndexed { index, button ->
            btnRow.addView(
                button,
                LinearLayout.LayoutParams(0, 48.dpToPx(), 1f).apply {
                    if (index > 0) leftMargin = 8.dpToPx()
                }
            )
        }
        panel.addView(
            btnRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        render()

        dialog.setContentView(panel)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(R.drawable.bg_eink_panel_d)
            val inset = 8.dpToPx()
            decorView.setPadding(inset, inset, inset, inset)
            setDimAmount(0f)
            setLayout(
                (metrics.widthPixels * 0.94f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    /** 新建子目录：同一个 D 面板风格的小输入框 */
    private fun newFolderDialog(context: Context, parent: File, onCreated: (File) -> Unit) {
        val ctx = context
        val ink = ContextCompat.getColor(ctx, R.color.primaryText)
        val metrics = ctx.resources.displayMetrics

        val input = EditText(ctx).apply {
            hint = "文件夹名称"
            textSize = 16f
            setTextColor(ink)
            setSingleLine(true)
            setBackgroundResource(R.drawable.bg_eink_field_d)
            setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
        }

        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 0)
        }
        panel.addView(
            TextView(ctx).apply {
                text = "新建文件夹"
                textSize = 17f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(ink)
                setPadding(16.dpToPx(), 0, 16.dpToPx(), 0)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 44.dpToPx())
        )
        panel.addView(
            View(ctx).apply { setBackgroundResource(R.drawable.bg_eink_title_underline) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 2.dpToPx())
        )
        panel.addView(
            input,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = 16.dpToPx()
                rightMargin = 16.dpToPx()
                topMargin = 12.dpToPx()
                bottomMargin = 4.dpToPx()
            }
        )

        val dialog = android.app.Dialog(ctx)

        fun actionButton(text: String, onClick: () -> Unit) = TextView(ctx).apply {
            this.text = text
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(ink)
            setBackgroundResource(R.drawable.bg_tool_btn)
            isClickable = true
            setOnClickListener { onClick() }
        }

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(12.dpToPx(), 8.dpToPx(), 12.dpToPx(), 12.dpToPx())
        }

        fun create() {
            val name = input.text?.toString()?.trim().orEmpty()
            if (name.isEmpty() || name.contains('/')) {
                ctx.toastOnUi("文件夹名称不合法")
                return
            }
            val dir = File(parent, name)
            val ok = dir.exists() || dir.mkdirs()
            if (!ok) {
                ctx.toastOnUi("创建失败，可能无写入权限")
                return
            }
            dialog.dismiss()
            onCreated(dir)
        }

        listOf(actionButton("取消") { dialog.dismiss() }, actionButton("创建") { create() })
            .forEachIndexed { index, button ->
                btnRow.addView(
                    button,
                    LinearLayout.LayoutParams(0, 48.dpToPx(), 1f).apply {
                        if (index > 0) leftMargin = 8.dpToPx()
                    }
                )
            }
        panel.addView(
            btnRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        dialog.setContentView(panel)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(R.drawable.bg_eink_panel_d)
            val inset = 8.dpToPx()
            decorView.setPadding(inset, inset, inset, inset)
            setDimAmount(0f)
            setLayout(
                (metrics.widthPixels * 0.86f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    /** 起始目录不存在时回退到最近存在的上级，最终回退到存储根目录 */
    private fun normalize(start: File): File {
        var dir: File? = start
        while (dir != null && !(dir.isDirectory && dir.canRead())) {
            dir = dir.parentFile
        }
        return dir ?: File("/")
    }
}
