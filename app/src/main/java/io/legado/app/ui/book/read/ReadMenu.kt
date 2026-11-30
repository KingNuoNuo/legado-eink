package io.legado.app.ui.book.read

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View.OnClickListener
import android.view.View.OnLongClickListener
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import android.view.animation.Animation
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isGone
import androidx.core.view.isVisible
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.ViewReadMenuBinding
import io.legado.app.help.IntentData
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.*
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.info.BookInfoActivity
import io.legado.app.ui.today.EinkRefresh
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.ui.widget.seekbar.SeekBarChangeListener
import io.legado.app.utils.*
import splitties.views.*

/**
 * 阅读界面菜单
 */
class ReadMenu @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {
    companion object {
        /** 亮度按钮步进（约 10%），范围 1..255 */
        private const val BRIGHTNESS_STEP = 5
        private const val BRIGHTNESS_MIN = 1
        private const val BRIGHTNESS_MAX = 255
        /** 关灯状态标记，以及关灯前记住的亮度 */
        private const val PREF_LIGHT_OFF = "readLightOff"
        private const val PREF_LIGHT_BRIGHTNESS = "readLightBrightness"
    }

    var cnaShowMenu: Boolean = false
    private val callBack: CallBack get() = activity as CallBack
    private val binding = ViewReadMenuBinding.inflate(LayoutInflater.from(context), this, true)
    private var confirmSkipToChapter: Boolean = false
    private val menuTopIn: Animation by lazy {
        loadAnimation(context, R.anim.anim_readbook_top_in)
    }
    private val menuTopOut: Animation by lazy {
        loadAnimation(context, R.anim.anim_readbook_top_out)
    }
    private val menuBottomIn: Animation by lazy {
        loadAnimation(context, R.anim.anim_readbook_bottom_in)
    }
    private val menuBottomOut: Animation by lazy {
        loadAnimation(context, R.anim.anim_readbook_bottom_out)
    }
    private val immersiveMenu: Boolean
        get() = AppConfig.readBarStyleFollowPage && ReadBookConfig.durConfig.curBgType() == 0
    private var bgColor: Int = if (immersiveMenu) {
        kotlin.runCatching {
            Color.parseColor(ReadBookConfig.durConfig.curBgStr())
        }.getOrDefault(context.bottomBackground)
    } else {
        context.bottomBackground
    }
    private var textColor: Int = if (immersiveMenu) {
        ReadBookConfig.durConfig.curTextColor()
    } else {
        context.getPrimaryTextColor(ColorUtils.isColorLight(bgColor))
    }

    private var bottomBackgroundList: ColorStateList = Selector.colorBuild()
        .setDefaultColor(bgColor)
        .setPressedColor(ColorUtils.darkenColor(bgColor))
        .create()
    private var onMenuOutEnd: (() -> Unit)? = null
    private val showBrightnessView
        get() = context.getPrefBoolean(
            PreferKey.showBrightnessView,
            true
        )
    /** D 标准书源操作小窗：4dp 圆角外框 + 标题下划线，动态显隐与原来一致。 */
    private fun showSourceMenu() {
        val hasLogin = !ReadBook.bookSource?.loginUrl.isNullOrEmpty()
        val canPay = hasLogin && ReadBook.curTextChapter?.isVip == true
                && ReadBook.curTextChapter?.isPay != true
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (hasLogin) items.add(context.getString(R.string.login) to { callBack.showLogin() })
        if (canPay) items.add(context.getString(R.string.chapter_pay) to { callBack.payAction() })
        items.add(context.getString(R.string.edit_book_source) to { callBack.openSourceEditActivity() })
        items.add(context.getString(R.string.disable_book_source) to { callBack.disableSource() })

        val ink = context.getPrimaryTextColor(ColorUtils.isColorLight(context.bottomBackground))
        val root = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(12.dpToPx(), 6.dpToPx(), 12.dpToPx(), 8.dpToPx())
            setBackgroundResource(R.drawable.bg_eink_panel_d)
        }
        val title = android.widget.TextView(context).apply {
            text = context.getString(R.string.book_source)
            // D 标准 L1：标题 17sp 加粗、32dp 行、垂直居中
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ink)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8.dpToPx(), 2.dpToPx(), 8.dpToPx(), 4.dpToPx())
        }
        val titleWrap = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(title, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 32.dpToPx()))
            addView(android.view.View(context).apply { setBackgroundResource(R.drawable.bg_eink_title_underline) },
                android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 2.dpToPx()))
        }
        root.addView(titleWrap, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        lateinit var dialog: AlertDialog
        dialog = AlertDialog.Builder(context).setView(root).create()
        items.forEachIndexed { index, (label, action) ->
            val row = android.widget.TextView(context).apply {
                text = label
                // D 标准 L4：列表项 14sp、32dp 行高
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                setPadding(8.dpToPx(), 0, 8.dpToPx(), 0)
                setTextColor(ink)
                setBackgroundResource(R.drawable.bg_touch_frame_d)
            }
            root.addView(row, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 32.dpToPx()))
            if (index < items.lastIndex) {
                root.addView(android.view.View(context).apply { setBackgroundColor(context.getColor(R.color.today_ink)) },
                    android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1.dpToPx()))
            }
            EinkRefresh.attachTap(row, EinkRefresh.Feedback.ROW) {
                dialog.dismiss()
                action()
            }
        }
        dialog.setOnShowListener {
            dialog.window?.run {
                setBackgroundDrawableResource(R.drawable.bg_eink_panel_d)
                setDimAmount(0f)
            }
        }
        dialog.show()
    }
    private val menuInListener = object : Animation.AnimationListener {
        override fun onAnimationStart(animation: Animation) {
            // 方案 A：书源名留在顶栏第一行；亮度过按钮组控制，不再有侧边竖条
            binding.tvSourceAction.isGone = false
            upBrightnessText()
            callBack.upSystemUiVisibility()
        }

        @SuppressLint("RtlHardcoded")
        override fun onAnimationEnd(animation: Animation) {
            val navigationBarHeight =
                if (ReadBookConfig.hideNavigationBar) {
                    activity?.navigationBarHeight ?: 0
                } else {
                    0
                }
            binding.run {
                root.padding = 0
                when (activity?.navigationBarGravity) {
                    Gravity.BOTTOM -> root.bottomPadding = navigationBarHeight
                    Gravity.LEFT -> root.leftPadding = navigationBarHeight
                    Gravity.RIGHT -> root.rightPadding = navigationBarHeight
                }
            }
            callBack.upSystemUiVisibility()
            if (!LocalConfig.readMenuHelpVersionIsLast) {
                callBack.showReadMenuHelp()
            }
        }

        override fun onAnimationRepeat(animation: Animation) = Unit
    }
    private val menuOutListener = object : Animation.AnimationListener {
        // 墨水屏：不再有全屏点击关闭层，无需在此解绑点击
        override fun onAnimationStart(animation: Animation) = Unit

        override fun onAnimationEnd(animation: Animation) {
            this@ReadMenu.invisible()
            binding.titleBar.invisible()
            binding.bottomMenu.invisible()
            cnaShowMenu = false
            onMenuOutEnd?.invoke()
            callBack.upSystemUiVisibility()
        }

        override fun onAnimationRepeat(animation: Animation) = Unit
    }

    init {
        initView()
        upBrightnessState()
        bindEvent()
    }

    private fun initView(reset: Boolean = false) = binding.run {
        initAnimation()
        if (immersiveMenu) {
            val lightTextColor = ColorUtils.withAlpha(ColorUtils.lightenColor(textColor), 0.75f)
            titleBar.setTextColor(textColor)
            titleBar.setBackgroundColor(bgColor)
            titleBar.setColorFilter(textColor)
            tvChapterName.setTextColor(lightTextColor)
            tvChapterUrl.setTextColor(lightTextColor)
        } else if (reset) {
            val bgColor = context.primaryColor
            val textColor = context.primaryTextColor
            titleBar.setTextColor(textColor)
            titleBar.setBackgroundColor(bgColor)
            titleBar.setColorFilter(textColor)
            tvChapterName.setTextColor(textColor)
            tvChapterUrl.setTextColor(textColor)
        }
        // 方案 A：书名 / 换源 / 刷新 / 缓存 等 toolbar 内容隐藏，功能收进底部「更多」列表
        titleBar.toolbar.isVisible = false
        // llBottomBg 背景交给布局里的 bg_eink_panel_top（顶部 2dp 黑线代替阴影），此处不再覆盖
        // 触控反馈由布局的 bg_touch_frame 提供按下 2dp 黑框，不再用状态色 selector
        // 顶部「更多」按钮：弹出更多功能面板（原关闭按钮位置）
        tvMenuClose.setOnClickListener { showMoreMenu() }
        // 菜单是全屏覆盖层，中间空白区的点击到不了下层 ReadView；
        // 这里由根布局承接「点中间关闭」，子控件（顶部/底部按钮）有各自点击不会冒泡到根。
        binding.vwMenuRoot.isClickable = true
        binding.vwMenuRoot.setOnClickListener { runMenuOut() }
        tvPre.setTextColor(textColor)
        tvNext.setTextColor(textColor)
        ivCatalog.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvCatalog.setTextColor(textColor)
        ivReadAloud.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvReadAloud.setTextColor(textColor)
        ivFont.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvFont.setTextColor(textColor)
        ivSetting.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvSetting.setTextColor(textColor)
        // 亮度：滑条改为「− 灯泡 亮度 xx% +」按钮组
        tvBrightnessMinus.setOnClickListener { stepBrightness(-BRIGHTNESS_STEP) }
        tvBrightnessPlus.setOnClickListener { stepBrightness(BRIGHTNESS_STEP) }
        ivLightToggle.setOnClickListener { toggleLight() }
        upBrightnessText()
        upLightState()
        if (AppConfig.showReadTitleBarAddition) {
            titleBarAddition.visible()
        } else {
            titleBarAddition.gone()
        }
    }

    fun reset() {
        upColorConfig()
        initView(true)
    }

    fun refreshMenuColorFilter() {
        if (immersiveMenu) {
            binding.titleBar.setColorFilter(textColor)
        }
    }

    private fun upColorConfig() {
        bgColor = if (immersiveMenu) {
            kotlin.runCatching {
                Color.parseColor(ReadBookConfig.durConfig.curBgStr())
            }.getOrDefault(context.bottomBackground)
        } else {
            context.bottomBackground
        }
        textColor = if (immersiveMenu) {
            ReadBookConfig.durConfig.curTextColor()
        } else {
            context.getPrimaryTextColor(ColorUtils.isColorLight(bgColor))
        }
        bottomBackgroundList = Selector.colorBuild()
            .setDefaultColor(bgColor)
            .setPressedColor(ColorUtils.darkenColor(bgColor))
            .create()
    }

    fun upBrightnessState() {
        // 方案 A：亮度改用「−/+」按钮，不再有自动亮度图标与滑条
        setScreenBrightness(AppConfig.readBrightness.toFloat())
        upBrightnessText()
        upLightState()
    }

    /** 是否处于关灯态 */
    private fun isLightOff() = context.getPrefBoolean(PREF_LIGHT_OFF, false)

    /** 灯泡图标：开灯实心、关灯浅色 */
    private fun upLightState() {
        val off = isLightOff()
        binding.ivLightToggle.alpha = if (off) 0.35f else 1f
    }

    /** 一键开关背景灯：关灯记住当前亮度并调到最低；开灯恢复记忆亮度 */
    private fun toggleLight() {
        context.putPrefBoolean("brightnessAuto", false)
        if (isLightOff()) {
            // 开灯：恢复记忆亮度
            val restore = context.getPrefInt(PREF_LIGHT_BRIGHTNESS, BRIGHTNESS_MAX)
            AppConfig.readBrightness = restore.coerceIn(BRIGHTNESS_MIN, BRIGHTNESS_MAX)
            context.putPrefBoolean(PREF_LIGHT_OFF, false)
        } else {
            // 关灯：记住当前亮度，调到最低
            context.putPrefInt(PREF_LIGHT_BRIGHTNESS, AppConfig.readBrightness)
            AppConfig.readBrightness = BRIGHTNESS_MIN
            context.putPrefBoolean(PREF_LIGHT_OFF, true)
        }
        setScreenBrightness(AppConfig.readBrightness.toFloat())
        upBrightnessText()
        upLightState()
        EinkRefresh.partial(binding.ivLightToggle)
        EinkRefresh.partial(binding.tvBrightnessValue)
    }

    /** 亮度按钮：每次调整 5 个百分点，存储仍用 0..255。关灯态下调整会自动开灯。 */
    private fun stepBrightness(delta: Int) {
        if (isLightOff()) {
            // 关灯时调整亮度 → 自动开灯并恢复记忆亮度，再在记忆亮度基础上调整
            context.putPrefBoolean(PREF_LIGHT_OFF, false)
            AppConfig.readBrightness = context.getPrefInt(PREF_LIGHT_BRIGHTNESS, BRIGHTNESS_MAX)
                .coerceIn(BRIGHTNESS_MIN, BRIGHTNESS_MAX)
            upLightState()
            EinkRefresh.partial(binding.ivLightToggle)
        }
        val percent = (brightnessPercent() + delta).coerceIn(0, 100)
        val next = ((percent * BRIGHTNESS_MAX + 50) / 100)
            .coerceIn(BRIGHTNESS_MIN, BRIGHTNESS_MAX)
        if (next == AppConfig.readBrightness && !brightnessAuto()) return
        context.putPrefBoolean("brightnessAuto", false)
        AppConfig.readBrightness = next
        setScreenBrightness(next.toFloat())
        upBrightnessText()
        EinkRefresh.partial(binding.tvBrightnessValue)
    }

    private fun brightnessPercent() = (AppConfig.readBrightness * 100 + BRIGHTNESS_MAX / 2) / BRIGHTNESS_MAX

    private fun upBrightnessText() {
        binding.tvBrightnessValue.text =
            "${context.getString(R.string.brightness)} ${brightnessPercent()}%"
    }

    /**
     * 设置屏幕亮度
     */
    fun setScreenBrightness(value: Float) {
        activity?.run {
            var brightness = BRIGHTNESS_OVERRIDE_NONE
            if (!brightnessAuto() && value != BRIGHTNESS_OVERRIDE_NONE) {
                brightness = value
                if (brightness < 1f) brightness = 1f
                brightness /= 255f
            }
            val params = window.attributes
            params.screenBrightness = brightness
            window.attributes = params
        }
    }

    /** 墨水屏：菜单只有两态显隐，不做位移/淡入；anim 参数保留以兼容调用点 */
    fun runMenuIn(@Suppress("UNUSED_PARAMETER") anim: Boolean = false) {
        this.visible()
        binding.titleBar.visible()
        binding.bottomMenu.visible()
        menuInListener.onAnimationStart(menuBottomIn)
        menuInListener.onAnimationEnd(menuBottomIn)
    }

    fun runMenuOut(
        @Suppress("UNUSED_PARAMETER") anim: Boolean = false,
        onMenuOutEnd: (() -> Unit)? = null
    ) {
        this.onMenuOutEnd = onMenuOutEnd
        if (this.isVisible) {
            menuOutListener.onAnimationStart(menuBottomOut)
            menuOutListener.onAnimationEnd(menuBottomOut)
        }
    }

    private fun brightnessAuto(): Boolean {
        return context.getPrefBoolean("brightnessAuto", true) || !showBrightnessView
    }

    private fun bindEvent() = binding.run {
        titleBar.toolbar.setOnClickListener {
            ReadBook.book?.let {
                context.startActivity<BookInfoActivity> {
                    putExtra("name", it.name)
                    putExtra("author", it.author)
                }
            }
        }
        val chapterViewClickListener = OnClickListener {
            if (ReadBook.isLocalBook) {
                return@OnClickListener
            }
            if (AppConfig.readUrlInBrowser) {
                context.openUrl((tvChapterUrl.tag as? String).orEmpty().substringBefore(",{"))
            } else {
                context.startActivity<WebViewActivity> {
                    val url = (tvChapterUrl.tag as? String).orEmpty()
                    putExtra("title", tvChapterName.text)
                    putExtra("url", url)
                    IntentData.put(url, ReadBook.bookSource?.getHeaderMap(true))
                }
            }
        }
        val chapterViewLongClickListener = OnLongClickListener {
            if (ReadBook.isLocalBook) {
                return@OnLongClickListener true
            }
            context.alert(R.string.open_fun) {
                setMessage(R.string.use_browser_open)
                okButton {
                    AppConfig.readUrlInBrowser = true
                }
                noButton {
                    AppConfig.readUrlInBrowser = false
                }
            }
            true
        }
        tvChapterName.setOnClickListener(chapterViewClickListener)
        tvChapterName.setOnLongClickListener(chapterViewLongClickListener)
        // 网址整行可点（40dp 触控区）
        llChapterUrl.setOnClickListener(chapterViewClickListener)
        llChapterUrl.setOnLongClickListener(chapterViewLongClickListener)
        //书源操作（D 标准小窗）
        tvSourceAction.onClick {
            showSourceMenu()
        }
        // 方案 A：亮度滑条与章节进度滑条已删除（亮度改按钮，进度看页脚页码）

        // 搜索 / 自动翻页 / 替换 / 夜间 已并入底部「更多」列表，这里不再各占一个图标

        //上一章
        tvPre.setOnClickListener { ReadBook.moveToPrevChapter(upContent = true, toLast = false) }

        //下一章
        tvNext.setOnClickListener { ReadBook.moveToNextChapter(true) }

        //目录
        llCatalog.setOnClickListener {
            runMenuOut {
                callBack.openChapterList()
            }
        }

        //朗读
        llReadAloud.setOnClickListener {
            runMenuOut {
                callBack.onClickReadAloud()
            }
        }
        llReadAloud.onLongClick {
            runMenuOut {
                callBack.showReadAloudDialog()
            }
        }
        //界面
        llFont.setOnClickListener {
            runMenuOut {
                callBack.showReadStyle()
            }
        }

        //设置：直接进阅读设置面板（更多功能已移到顶部按钮）
        llSetting.setOnClickListener { runMenuOut { callBack.showMoreSetting() } }
    }

    /**
     * D 标准操作面板：2 列网格按钮，高度按内容自适应（WRAP_CONTENT），
     * 不再写死屏幕高度 0.72，避免底部大片空白。
     * 每个按钮独立黑框，整框反色按压反馈。
     */
    private fun showMoreMenu() {
        val entries = listOf(
            context.getString(R.string.search_content),
            context.getString(R.string.auto_next_page),
            context.getString(R.string.replace_rule_title),
            context.getString(R.string.change_origin),
            context.getString(R.string.refresh),
            context.getString(R.string.offline_cache),
            context.getString(R.string.bookmark_add),
            "高亮规则",
            "模拟追读",
            "重新分段"
        )
        val ink = context.getPrimaryTextColor(ColorUtils.isColorLight(context.bottomBackground))
        val root = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            // D 标准：面板内边距收紧，避免四周留白过大
            setPadding(12.dpToPx(), 6.dpToPx(), 12.dpToPx(), 8.dpToPx())
            setBackgroundResource(R.drawable.bg_eink_panel_d)
        }
        // 标题 + 下划线
        val title = android.widget.TextView(context).apply {
            text = context.getString(R.string.more)
            // D 标准 L1：标题 17sp 加粗
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ink)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8.dpToPx(), 2.dpToPx(), 8.dpToPx(), 4.dpToPx())
        }
        val titleWrap = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(title, android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, 32.dpToPx()))
            addView(android.view.View(context).apply {
                setBackgroundResource(R.drawable.bg_eink_title_underline)
            }, android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, 2.dpToPx()))
        }
        root.addView(titleWrap, android.widget.LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT))

        // 2 列网格：每行两个按钮框
        val grid = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, 4.dpToPx(), 0, 0)
        }
        val btnH = 48.dpToPx()
        val gapX = 8.dpToPx()
        val gapY = 3.dpToPx()
        var row: android.widget.LinearLayout? = null
        lateinit var dialog: AlertDialog
        dialog = AlertDialog.Builder(context).setView(root).create()

        entries.forEachIndexed { index, label ->
            if (index % 2 == 0) {
                row = android.widget.LinearLayout(context).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                }
            }
            val btn = android.widget.TextView(context).apply {
                text = label
                // D 标准：按钮 16sp
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(ink)
                setBackgroundResource(R.drawable.bg_tool_btn)
            }
            val cellLp = android.widget.LinearLayout.LayoutParams(
                0, btnH, 1f).apply {
                if (index % 2 == 0) rightMargin = gapX / 2 else leftMargin = gapX / 2
            }
            row!!.addView(btn, cellLp)
            EinkRefresh.attachTap(btn, EinkRefresh.Feedback.ROW) {
                dialog.dismiss()
                when (index) {
                    0 -> runMenuOut { callBack.openSearchActivity(null) }
                    1 -> runMenuOut { callBack.autoPage() }
                    2 -> callBack.openReplaceRule()
                    3 -> runMenuOut { callBack.changeSource() }
                    4 -> runMenuOut { callBack.refreshChapter() }
                    5 -> runMenuOut { callBack.openDownloadDialog() }
                    6 -> runMenuOut { callBack.callAddBookmark() }
                    7 -> callBack.showHighlightRules()
                    8 -> callBack.showReadSimulating()
                    else -> callBack.toggleReSegment()
                }
            }
            if (index % 2 == 1 || index == entries.lastIndex) {
                grid.addView(row, android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, btnH).apply {
                    bottomMargin = gapY
                })
                row = null
            }
        }
        root.addView(grid, android.widget.LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT))

        dialog.setOnShowListener {
            dialog.window?.run {
                setBackgroundDrawableResource(R.drawable.bg_eink_panel_d)
                setDimAmount(0f)
                // 贴着顶部「更多」按钮下方弹出（按钮底边约 68dp，留一点缝）
                setGravity(Gravity.TOP)
                val lp = attributes
                lp.y = 38.dpToPx()
                attributes = lp
                // 高度按内容自适应，不写死 0.72
                setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        }
        dialog.show()
    }

    private fun initAnimation() {
        menuTopIn.setAnimationListener(menuInListener)
        menuTopOut.setAnimationListener(menuOutListener)
    }

    fun upBookView() {
        // 方案 A 顶栏三行：书源 / 章节名 / 网址（网址整行可点）
        binding.titleBar.title = ""
        binding.tvSourceAction.text =
            context.getString(R.string.reader_source_button, ReadBook.bookSource?.bookSourceName ?: "—")
        binding.tvSourceAction.isGone = ReadBook.isLocalBook
        ReadBook.curTextChapter?.let {
            binding.tvChapterName.text = it.title
            binding.tvChapterName.visible()
            if (ReadBook.isLocalBook) {
                binding.llChapterUrl.gone()
            } else {
                binding.tvChapterUrl.tag = it.chapter.getAbsoluteURL()
                // tvChapterUrl 可能在「无章节」分支被 gone 过，这里必须显式恢复
                binding.tvChapterUrl.visible()
                binding.llChapterUrl.visible()
            }
            upSeekBar()
            binding.tvPre.isEnabled = ReadBook.durChapterIndex != 0
            binding.tvNext.isEnabled = ReadBook.durChapterIndex != ReadBook.chapterSize - 1
        } ?: let {
            binding.tvChapterName.gone()
            binding.llChapterUrl.gone()
        }
    }

    /** 方案 A：章节进度滑条已删除，页码改由页脚显示 */
    fun upSeekBar() = Unit

    fun setSeekPage(seek: Int) = Unit

    fun setAutoPage(autoPage: Boolean) {
        // 自动翻页入口已并入「更多」列表，状态由 ReadBook 侧维护，菜单不再切换图标
    }

    private fun upBrightnessVwPos() {
        // 方案 A：左侧亮度竖条已删除，不再需要左右换位
    }

    interface CallBack {
        fun autoPage()
        fun openReplaceRule()
        fun openChapterList()
        fun openSearchActivity(searchWord: String?)
        fun openSourceEditActivity()
        fun showReadStyle()
        fun showMoreSetting()
        fun showReadAloudDialog()
        fun upSystemUiVisibility()
        fun onClickReadAloud()
        fun showReadMenuHelp()
        fun showLogin()
        fun payAction()
        fun disableSource()
        fun skipToChapter(index: Int)

        // 方案 A：toolbar 隐藏后，这些入口改从底部「更多」列表进入
        fun changeSource()
        fun refreshChapter()
        fun openDownloadDialog()

        /** 高亮规则管理面板 */
        fun showHighlightRules()

        /** 模拟追读设置面板 */
        fun showReadSimulating()

        /** 切换重新分段（重排正文） */
        fun toggleReSegment()
        fun callAddBookmark()
    }

}
