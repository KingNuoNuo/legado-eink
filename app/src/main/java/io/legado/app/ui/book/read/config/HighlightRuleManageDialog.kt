package io.legado.app.ui.book.read.config

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.appDb
import io.legado.app.data.entities.HighlightRule
import io.legado.app.databinding.DialogHighlightRuleManageBinding
import io.legado.app.databinding.ItemHighlightRuleEinkBinding
import io.legado.app.help.HighlightRuleImporter
import io.legado.app.help.HighlightStyle
import io.legado.app.model.ReadBook
import io.legado.app.ui.widget.eink.applyEinkDWindow
import io.legado.app.ui.font.FontSelectDialog
import io.legado.app.lib.dialogs.selector
import io.legado.app.utils.dpToPx
import io.legado.app.utils.GSON
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.share
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 高亮规则管理（Eink 版）。
 *
 * 与上游 `ui/highlight/HighlightRuleActivity` 功能对齐，但布局按本项目 D 标准重画：
 * 黑框白底、胶囊按钮、无阴影，不引入上游那套 Material 卡片与彩色样式预览。
 *
 * 交互：
 * - 点规则行 → 编辑（名称/匹配内容/正则/作用域/样式）
 * - 点行尾 ● / ○ → 启用 / 停用
 * - 底部：新建规则 / 恢复默认 / 关闭
 */
class HighlightRuleManageDialog : BaseDialogFragment(R.layout.dialog_highlight_rule_manage),
    FontSelectDialog.CallBack {

    private val binding by viewBinding(DialogHighlightRuleManageBinding::bind)

    /** 当前编辑规则选中的字体路径（空 = 系统默认），供 FontSelectDialog 回显与回调写入 */
    private var editingFontPath: String = ""
    /** 编辑弹窗里的字体选择行，选中字体后刷新其文字 */
    private var fontRow: TextView? = null

    override val curFontPath: String get() = editingFontPath

    override fun selectFont(path: String) {
        // FontSelectDialog 在后台协程里回调，TextView 必须切回主线程更新，
        // 否则 CalledFromWrongThreadException（ViewRootImpl 报错、界面可能卡住）。
        editingFontPath = path
        fontRow?.post {
            fontRow?.text = "字体：" + fontDisplayName(path)
        }
    }

    /** 由路径取字体显示名；空路径表示系统默认 */
    private fun fontDisplayName(path: String): String =
        if (path.isEmpty()) "系统默认" else java.io.File(path).name

    /** 导入：系统文件选择器读 JSON（兼容 {type:"highlightRule",rules:[]} 与纯数组两种格式） */
    private val importLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val ctx = context ?: return@registerForActivityResult
        runCatching {
            val text = ctx.contentResolver.openInputStream(uri)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IllegalStateException("无法读取文件")
            val rules = parseRules(text)
            if (rules.isEmpty()) throw IllegalStateException("没有解析到规则")
            rules.forEach {
                it.id = 0   // 交给自增主键，避免覆盖本地其它规则
                appDb.highlightRuleDao.insert(it)
            }
            rules.size
        }.onSuccess { count ->
            refresh()
            applyToPage()
            toastOnUi("已导入 $count 条高亮规则")
        }.onFailure {
            toastOnUi("导入失败：${it.localizedMessage}")
        }
    }

    private fun parseRules(text: String): List<HighlightRule> {
        val trimmed = text.trim()
        val array = runCatching {
            when {
                // 1) 上游包格式：{"type":"highlightRule","rules":[...]}
                trimmed.startsWith("{") ->
                    com.google.gson.JsonParser.parseString(trimmed).asJsonObject
                        .getAsJsonArray("rules")

                // 2) 纯数组格式
                trimmed.startsWith("[") ->
                    com.google.gson.JsonParser.parseString(trimmed).asJsonArray

                else -> null
            }
        }.getOrNull() ?: return emptyList()

        val listType = com.google.gson.reflect.TypeToken.getParameterized(
            List::class.java, HighlightRule::class.java
        ).type

        // 3) 第三方简写格式（textColor / underlineMode / targetScope / sampleText）需要字段映射
        val first = array.firstOrNull() as? com.google.gson.JsonObject
        if (first != null && isLegacyFormat(first)) {
            return array.mapNotNull { ele ->
                (ele as? com.google.gson.JsonObject)?.let { toRule(it) }
            }
        }

        return runCatching {
            GSON.fromJson<List<HighlightRule>>(array, listType)
        }.getOrDefault(emptyList()).filterNotNull()
    }

    /** 判断是否为「简写格式」：没有 style 字段，但带 textColor / underlineMode / targetScope / sampleText */
    private fun isLegacyFormat(obj: com.google.gson.JsonObject): Boolean {
        if (obj.has("style")) return false
        return obj.has("textColor") || obj.has("underlineMode") ||
                obj.has("targetScope") || obj.has("sampleText")
    }

    /** 简写格式 → HighlightRule（与内置 assets 的转换规则一致） */
    private fun toRule(obj: com.google.gson.JsonObject): HighlightRule {
        fun str(key: String): String? =
            obj.get(key)?.takeIf { !it.isJsonNull }?.asString

        fun int(key: String): Int? =
            runCatching { obj.get(key)?.asInt }.getOrNull()

        fun flag(key: String, def: Boolean = false): Boolean =
            runCatching { obj.get(key)?.asBoolean ?: def }.getOrDefault(def)

        val scope = int("targetScope") ?: 0
        val mode = int("underlineMode") ?: 0
        val kind = when (mode) {
            1 -> HighlightStyle.Kind.SOLID
            2 -> HighlightStyle.Kind.DASHED
            3 -> HighlightStyle.Kind.DOTTED
            4 -> HighlightStyle.Kind.DOUBLE
            5 -> HighlightStyle.Kind.WAVY
            6 -> HighlightStyle.Kind.DOUBLE
            else -> null
        }
        val style = HighlightStyle(
            textColor = int("textColor") ?: 0,
            underline = kind?.let {
                HighlightStyle.Underline(
                    kind = it,
                    color = int("underlineColor") ?: 0,
                    width = runCatching { obj.get("underlineWidth")?.asFloat }.getOrNull() ?: 1f,
                    distance = runCatching { obj.get("underlineDistance")?.asFloat }.getOrNull() ?: 4f,
                )
            },
        )
        return HighlightRule(
            uuid = str("id") ?: java.util.UUID.randomUUID().toString(),
            name = str("name").orEmpty(),
            pattern = str("pattern").orEmpty(),
            isRegex = flag("isRegex", true),
            isEnabled = flag("enabled", true),
            group = str("group"),
            applyToTitle = scope == 1,
            applyToBody = scope != 1,
            timeoutMillisecond = 1000,
        ).apply { applyStyle(style) }
    }

    /** 导出：写文件 + 系统分享，格式与上游 HighlightRuleActivity 一致 */
    private fun exportRules() {
        val ctx = context ?: return
        runCatching {
            val rules = appDb.highlightRuleDao.allNow()
            if (rules.isEmpty()) throw IllegalStateException("没有可导出的规则")
            val payload = com.google.gson.JsonObject().apply {
                addProperty("type", "highlightRule")
                add("rules", GSON.toJsonTree(rules))
            }
            val json = GSON.toJson(payload)
            val dir = java.io.File(ctx.filesDir, "highlightRules").apply { mkdirs() }
            val name = "highlightRules_" +
                    java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                        .format(java.util.Date()) + ".json"
            val file = java.io.File(dir, name)
            file.writeText(json, Charsets.UTF_8)
            ctx.share(file)
            file.absolutePath
        }.onSuccess { path ->
            toastOnUi("已导出：$path")
        }.onFailure {
            toastOnUi("导出失败：${it.localizedMessage}")
        }
    }

    override fun onStart() {
        super.onStart()
        applyEinkDWindow()
        dialog?.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog?.window?.setGravity(Gravity.BOTTOM)
        setLayout(0.96f, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        binding.btnNew.setOnClickListener { openEditor(null) }
        binding.btnImport.setOnClickListener { importLauncher.launch("*/*") }
        binding.btnExport.setOnClickListener { exportRules() }
        binding.btnEnableAll.setOnClickListener {
            val rules = runCatching { appDb.highlightRuleDao.allNow() }.getOrDefault(emptyList())
            rules.forEach { it.isEnabled = true }
            if (rules.isNotEmpty()) {
                appDb.highlightRuleDao.update(*rules.toTypedArray())
            }
            refresh()
            applyToPage()
        }
        binding.btnReset.setOnClickListener {
            HighlightRuleImporter.ensureDefaultRules(force = true)
            refresh()
            applyToPage()
            toastOnUi("已恢复默认高亮规则")
        }
        binding.btnClose.setOnClickListener { dismissAllowingStateLoss() }
        refresh()
    }

    private fun refresh() {
        val rules = runCatching { appDb.highlightRuleDao.allNow() }.getOrDefault(emptyList())
        binding.tvTitle.text = "高亮规则（${rules.size}）"
        binding.tvHint.text = "点规则行编辑，点行尾圆点启用/停用"
        binding.ruleList.removeAllViews()
        rules.forEach { rule ->
            val item = ItemHighlightRuleEinkBinding.inflate(layoutInflater, binding.ruleList, false)
            item.tvName.text = rule.getDisplayName()
            item.tvPattern.text = buildString {
                append(if (rule.isRegex) "[正则] " else "[文本] ")
                append(rule.pattern)
            }
            val scopeText = when {
                rule.applyToTitle && rule.applyToBody -> "标题+正文"
                rule.applyToTitle -> "仅标题"
                else -> "仅正文"
            }
            item.tvState.text = (if (rule.isEnabled) "● " else "○ ") + scopeText
            item.root.setOnClickListener { openEditor(rule) }
            item.tvState.setOnClickListener {
                rule.isEnabled = !rule.isEnabled
                appDb.highlightRuleDao.update(rule)
                refresh()
                applyToPage()
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 6.dpToPx() }
            binding.ruleList.addView(item.root, lp)
        }
        clampListHeight()
    }

    /**
     * 列表高度按内容收敛：规则少时弹窗自然变矮，规则多时封顶并内部滚动，
     * 保证底部两行按钮始终完整可见（ScrollView 的 maxHeight 属性不生效，只能代码限制）。
     */
    private fun clampListHeight() {
        val ctx = context ?: return
        val maxHeight = (ctx.resources.displayMetrics.heightPixels * 0.6f).toInt()
        binding.ruleScroll.post {
            val content = binding.ruleList.height
            val target = content.coerceIn(0, maxHeight)
            val lp = binding.ruleScroll.layoutParams as? ViewGroup.LayoutParams ?: return@post
            if (lp.height != target) {
                lp.height = target
                binding.ruleScroll.layoutParams = lp
            }
        }
    }

    /** 规则改动后让阅读页重新排版，肉眼立刻能看到效果 */
    private fun applyToPage() {
        // 规则变了要让章节侧的高亮缓存失效，否则会继续用旧匹配结果
        ReadBook.bumpHighlightVersion()
        ReadBook.callBack?.upContent(resetPageOffset = false)
    }

    private fun openEditor(rule: HighlightRule?) {
        val ctx = context ?: return
        val isNew = rule == null
        val editing = rule ?: HighlightRule(
            name = "",
            pattern = "",
            isRegex = true,
            applyToTitle = false,
            applyToBody = true,
        )
        val style = editing.styleObj()
        // 进入编辑器时载入当前规则的字体路径
        editingFontPath = style.resolvedFontPath

        val pad = 16.dpToPx()
        val inkColor = androidx.core.content.ContextCompat.getColor(ctx, R.color.primaryText)
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, 8.dpToPx(), pad, 8.dpToPx())
        }

        fun label(text: String) = TextView(ctx).apply {
            this.text = text
            textSize = 13f
            setTextColor(inkColor)
            alpha = 0.7f
            setPadding(0, 8.dpToPx(), 0, 2.dpToPx())
        }

        val etName = EditText(ctx).apply {
            setText(editing.name)
            hint = "规则名称"
            setSingleLine()
            setTextColor(inkColor)
            setBackgroundResource(R.drawable.bg_eink_field_d)
            setPadding(12.dpToPx(), 8.dpToPx(), 12.dpToPx(), 8.dpToPx())
        }
        val etPattern = EditText(ctx).apply {
            setText(editing.pattern)
            hint = "匹配内容（正则或纯文本）"
            // 固定 2 行高度：正则再长也不撑高弹窗，超出部分框内滚动。
            // setLines 在未 attach 时算出的高度不可靠，这里按字体行高直接锁死。
            setLines(2)
            maxLines = 2
            minLines = 2
            setSingleLine(false)
            setHorizontallyScrolling(false)
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            isVerticalScrollBarEnabled = true
            setTextColor(inkColor)
            setBackgroundResource(R.drawable.bg_eink_field_d)
            setPadding(12.dpToPx(), 8.dpToPx(), 12.dpToPx(), 8.dpToPx())
            val fm = paint.fontMetrics
            val lineHeight = (fm.descent - fm.ascent).coerceAtLeast(textSize)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                // 2 行字 + 上下内边距，正好露出两整行，超出部分框内滚动
                (lineHeight * 2 + 24.dpToPx()).toInt()
            )
        }
        val cbRegex = CheckBox(ctx).apply {
            text = "使用正则表达式"
            isChecked = editing.isRegex
        }
        val cbBold = CheckBox(ctx).apply {
            text = "文字加粗"
            isChecked = style.bold
        }

        val scopeNames = arrayOf("仅正文", "仅标题", "标题+正文")
        var scopeIndex = when {
            editing.applyToTitle && editing.applyToBody -> 2
            editing.applyToTitle -> 1
            else -> 0
        }
        val tvScope = TextView(ctx).apply {
            text = "作用域：${scopeNames[scopeIndex]}"
            textSize = 15f
            setBackgroundResource(R.drawable.bg_eink_field_d)
            setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
        }

        val decoNames = arrayOf("无下划线", "实线", "虚线", "点线", "双线", "波浪线")
        val decoKinds = arrayOf(
            null,
            HighlightStyle.Kind.SOLID,
            HighlightStyle.Kind.DASHED,
            HighlightStyle.Kind.DOTTED,
            HighlightStyle.Kind.DOUBLE,
            HighlightStyle.Kind.WAVY,
        )
        var decoIndex = decoKinds.indexOfFirst { it == style.underline?.kind }
        if (decoIndex < 0) decoIndex = 0
        val tvUnderline = TextView(ctx).apply {
            text = "下划线：${decoNames[decoIndex]}"
            textSize = 15f
            setBackgroundResource(R.drawable.bg_eink_field_d)
            setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
        }

        // 下划线间距：字底到线的距离。之前编辑保存会把它重置成 0，线直接贴住字底，
        // 这里显式暴露档位，并保留规则原有的自定义距离。
        val gapNames = arrayOf("标准", "宽松", "很宽", "极宽")
        val gapValues = floatArrayOf(4f, 6f, 8f, 10f)
        var gapIndex = gapValues.indexOfFirst {
            kotlin.math.abs(it - (style.underline?.distance ?: HighlightStyle.Underline.DEFAULT_DISTANCE)) < 0.01f
        }
        if (gapIndex < 0) gapIndex = 0
        val tvUnderlineGap = TextView(ctx).apply {
            text = "下划线间距：${gapNames[gapIndex]}（${gapValues[gapIndex].toInt()}dp）"
            textSize = 15f
            setBackgroundResource(R.drawable.bg_eink_field_d)
            setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
        }

        var boxEnabled = style.box != null
        val tvBox = TextView(ctx).apply {
            text = if (boxEnabled) "描边：开" else "描边：关"
            textSize = 15f
            setBackgroundResource(R.drawable.bg_eink_field_d)
            setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
        }

        // 字体选择行：点开 FontSelectDialog，选中路径写入 editingFontPath
        val tvFont = TextView(ctx).apply {
            text = "字体：" + fontDisplayName(editingFontPath)
            textSize = 15f
            setBackgroundResource(R.drawable.bg_eink_field_d)
            setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
        }
        fontRow = tvFont

        tvScope.setOnClickListener {
            ctx.selector(title = "作用域", items = scopeNames.toList<CharSequence>()) { _, index ->
                scopeIndex = index
                tvScope.text = "作用域：" + scopeNames[index]
            }
        }
        tvUnderline.setOnClickListener {
            ctx.selector(title = "下划线样式", items = decoNames.toList<CharSequence>()) { _, index ->
                decoIndex = index
                tvUnderline.text = "下划线：" + decoNames[index]
            }
        }
        tvUnderlineGap.setOnClickListener {
            ctx.selector(title = "下划线间距", items = gapNames.toList<CharSequence>()) { _, index ->
                gapIndex = index
                tvUnderlineGap.text =
                    "下划线间距：${gapNames[index]}（${gapValues[index].toInt()}dp）"
            }
        }
        tvBox.setOnClickListener {
            boxEnabled = !boxEnabled
            tvBox.text = if (boxEnabled) "描边：开" else "描边：关"
        }
        tvFont.setOnClickListener {
            showDialogFragment<FontSelectDialog>()
        }

        column.addView(label("名称"))
        column.addView(etName)
        column.addView(label("匹配内容"))
        column.addView(etPattern)
        column.addView(cbRegex)
        column.addView(cbBold)
        column.addView(tvScope, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 8.dpToPx() })
        column.addView(tvUnderline, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 8.dpToPx() })
        column.addView(tvUnderlineGap, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 8.dpToPx() })
        column.addView(tvBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 8.dpToPx() })
        column.addView(tvFont, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 8.dpToPx() })

        // 编辑弹窗按 D 标准自绘：黑框面板 + 44dp 标题栏 + 2dp 标题下划线 + 48dp 黑框按钮行。
        // 不能用系统 AlertDialog —— 那是 Material 外观（无描边、文字按钮），
        // 与阅读器其余 D 标准弹窗不统一。
        val metrics = ctx.resources.displayMetrics
        val contentMaxHeight = (metrics.heightPixels * 0.76f).toInt()
        val scroll = android.widget.ScrollView(ctx).apply {
            isFillViewport = true
            addView(column)
        }

        val panel = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val titleView = TextView(ctx).apply {
            text = if (isNew) "新建高亮规则" else "编辑高亮规则"
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER_VERTICAL
            setTextColor(inkColor)
            setPadding(16.dpToPx(), 0, 16.dpToPx(), 0)
        }
        panel.addView(
            titleView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 44.dpToPx())
        )
        panel.addView(
            View(ctx).apply { setBackgroundResource(R.drawable.bg_eink_title_underline) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 2.dpToPx())
        )
        panel.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, contentMaxHeight)
        )

        val dialog = android.app.Dialog(ctx)
        dialog.setOnDismissListener { fontRow = null }

        fun actionButton(text: String, onClick: () -> Unit) = TextView(ctx).apply {
            this.text = text
            textSize = 16f
            gravity = android.view.Gravity.CENTER
            setTextColor(inkColor)
            setBackgroundResource(R.drawable.bg_tool_btn)
            isClickable = true
            setOnClickListener { onClick() }
        }

        fun saveRule() {
            val pattern = etPattern.text?.toString().orEmpty()
            if (pattern.isBlank()) {
                toastOnUi("匹配内容不能为空")
                return
            }
            editing.name = etName.text?.toString().orEmpty()
            editing.pattern = pattern
            editing.isRegex = cbRegex.isChecked
            editing.applyToTitle = scopeIndex != 0
            editing.applyToBody = scopeIndex != 2
            val kind = decoKinds[decoIndex]
            // 基于原样式 copy，保留 textColor / fontSize / letterSpacing 等本弹窗未暴露的字段，
            // 并写入新选的字体路径。
            // 下划线必须 copy 原 Underline（保留 color / width / distance），
            // 直接 new 会把距离重置为默认值，线就贴回字底了。
            editing.applyStyle(
                style.copy(
                    bold = cbBold.isChecked,
                    underline = kind?.let {
                        (style.underline ?: HighlightStyle.Underline(kind = it))
                            .copy(kind = it, distance = gapValues[gapIndex])
                    },
                    box = if (boxEnabled) HighlightStyle.Deco() else null,
                    fontPath = editingFontPath,
                )
            )
            if (isNew) {
                appDb.highlightRuleDao.insert(editing)
            } else {
                appDb.highlightRuleDao.update(editing)
            }
            refresh()
            applyToPage()
            dialog.dismiss()
        }

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(12.dpToPx(), 8.dpToPx(), 12.dpToPx(), 12.dpToPx())
        }
        val buttons = mutableListOf<TextView>()
        if (!isNew) {
            buttons += actionButton("删除") {
                appDb.highlightRuleDao.delete(editing)
                refresh()
                applyToPage()
                dialog.dismiss()
            }
        }
        buttons += actionButton("取消") { dialog.dismiss() }
        buttons += actionButton("保存") { saveRule() }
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

        dialog.setContentView(panel)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(R.drawable.bg_eink_panel_d)
            val inset = 8.dpToPx()
            decorView.setPadding(inset, inset, inset, inset)
            setDimAmount(0f)
            setLayout(
                (metrics.widthPixels * 0.96f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }
}
