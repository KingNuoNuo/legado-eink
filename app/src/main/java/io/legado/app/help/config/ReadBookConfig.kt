package io.legado.app.help.config

import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.annotation.Keep
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.PageAnim
import io.legado.app.constant.PreferKey
import io.legado.app.help.DefaultData
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.utils.BitmapUtils
import io.legado.app.utils.FileUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.compress.ZipUtils
import io.legado.app.utils.createFolderReplace
import io.legado.app.utils.externalCache
import io.legado.app.utils.externalFiles
import io.legado.app.utils.fromJsonArray
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.getCompatColor
import io.legado.app.utils.getFile
import io.legado.app.utils.getMeanColor
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.hexString
import io.legado.app.utils.printOnDebug
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefInt
import io.legado.app.utils.resizeAndRecycle
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.io.File

/**
 * 阅读界面配置
 */
@Keep
object ReadBookConfig {
    const val configFileName = "readConfig.json"
    const val shareConfigFileName = "shareReadConfig.json"
    val configFilePath = FileUtils.getPath(appCtx.filesDir, configFileName)
    val shareConfigFilePath = FileUtils.getPath(appCtx.filesDir, shareConfigFileName)
    val configList: ArrayList<Config> = arrayListOf()
    lateinit var shareConfig: Config
    var durConfig
        get() = getConfig(styleSelect)
        set(value) {
            configList[styleSelect] = value
            if (shareLayout) {
                shareConfig = value
            }
        }

    var bg: Drawable? = null
    var bgMeanColor: Int = 0
    val textColor: Int get() = durConfig.curTextColor()

    init {
        initConfigs()
        initShareConfig()
    }

    @Synchronized
    fun getConfig(index: Int): Config {
        if (configList.size < 5) {
            resetAll()
        }
        return configList.getOrNull(index) ?: configList[0]
    }

    fun initConfigs() {
        val configFile = File(configFilePath)
        var configs: List<Config>? = null
        if (configFile.exists()) {
            try {
                val json = configFile.readText()
                configs = GSON.fromJsonArray<Config>(json).getOrThrow()
            } catch (e: Exception) {
                AppLog.put("读取排版配置文件出错", e)
            }
        }
        (configs ?: DefaultData.readConfigs).let {
            configList.clear()
            configList.addAll(it)
        }
    }

    fun initShareConfig() {
        val configFile = File(shareConfigFilePath)
        var c: Config? = null
        if (configFile.exists()) {
            try {
                val json = configFile.readText()
                c = GSON.fromJsonObject<Config>(json).getOrThrow()
            } catch (e: Exception) {
                e.printOnDebug()
            }
        }
        shareConfig = c ?: configList.getOrNull(5) ?: Config()
    }

    fun upBg(width: Int, height: Int) {
        val drawable = durConfig.curBgDrawable(width, height)
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            bgMeanColor = drawable.bitmap.getMeanColor()
        } else if (drawable is ColorDrawable) {
            bgMeanColor = drawable.color
        }
        val tmp = bg
        bg = drawable
        (tmp as? BitmapDrawable)?.bitmap?.recycle()
    }

    fun save() {
        Coroutine.async {
            synchronized(this) {
                GSON.toJson(configList).let {
                    FileUtils.delete(configFilePath)
                    FileUtils.createFileIfNotExist(configFilePath).writeText(it)
                }
                GSON.toJson(shareConfig).let {
                    FileUtils.delete(shareConfigFilePath)
                    FileUtils.createFileIfNotExist(shareConfigFilePath).writeText(it)
                }
            }
        }
    }

    fun getAllPicBgStr(): ArrayList<String> {
        val list = arrayListOf<String>()
        configList.forEach {
            if (it.bgType == 2) {
                list.add(it.bgStr)
            }
            if (it.bgTypeNight == 2) {
                list.add(it.bgStrNight)
            }
            if (it.bgTypeEInk == 2) {
                list.add(it.bgStrEInk)
            }
        }
        return list
    }

    fun deleteDur(): Boolean {
        if (configList.size > 5) {
            configList.removeAt(styleSelect)
            if (styleSelect > 0) {
                styleSelect -= 1
            }
            return true
        }
        return false
    }

    private fun resetAll() {
        DefaultData.readConfigs.let {
            configList.clear()
            configList.addAll(it)
            save()
        }
    }

    //配置写入读取
    var readBodyToLh = appCtx.getPrefBoolean(PreferKey.readBodyToLh, true)
    var autoReadSpeed = appCtx.getPrefInt(PreferKey.autoReadSpeed, 10)
        set(value) {
            field = value
            appCtx.putPrefInt(PreferKey.autoReadSpeed, value)
        }
    var styleSelect = appCtx.getPrefInt(PreferKey.readStyleSelect)
        set(value) {
            field = value
            if (appCtx.getPrefInt(PreferKey.readStyleSelect) != value) {
                appCtx.putPrefInt(PreferKey.readStyleSelect, value)
            }
        }
    var shareLayout = appCtx.getPrefBoolean(PreferKey.shareLayout)
        set(value) {
            field = value
            if (appCtx.getPrefBoolean(PreferKey.shareLayout) != value) {
                appCtx.putPrefBoolean(PreferKey.shareLayout, value)
            }
        }

    /**
     * 两端对齐
     */
    val textFullJustify get() = appCtx.getPrefBoolean(PreferKey.textFullJustify, true)

    /**
     * 底部对齐
     */
    val textBottomJustify get() = appCtx.getPrefBoolean(PreferKey.textBottomJustify, true)
    var hideStatusBar = appCtx.getPrefBoolean(PreferKey.hideStatusBar)
    var hideNavigationBar = appCtx.getPrefBoolean(PreferKey.hideNavigationBar)
    var useZhLayout = appCtx.getPrefBoolean(PreferKey.useZhLayout)

    val config get() = if (shareLayout) shareConfig else durConfig

    var bgAlpha: Int
        get() = config.bgAlpha
        set(value) {
            config.bgAlpha = value
        }

    // 固化：无翻页动画。翻页 delegate 仍保留（阅读主链路依赖），只是恒走 NoAnimPageDelegate
    var pageAnim: Int
        get() = PageAnim.noAnim
        set(@PageAnim.Anim value) {}

    var textFont: String
        get() = config.textFont
        set(value) {
            config.textFont = value
        }

    var textBold: Int
        get() = config.textBold
        set(value) {
            config.textBold = value
        }

    /**
     * 字重偏移（单位 0.1%，范围 -100..+300）：
     * - 0 = 正常字重
     * - 正值 = 笔画加粗（FILL_AND_STROKE + strokeWidth）
     * - 负值 = 笔画变细（STROKE 描边，Android 8.x 没有真正的细体字重）
     * 与旧的 [textBold]（0/1/2）并存：textWeight 优先，为 0 时回退旧逻辑。
     */
    var textWeight: Int
        get() = config.textWeight
        set(value) {
            config.textWeight = value
        }

    var textSize: Int
        get() = config.textSize
        set(value) {
            config.textSize = value
        }

    var letterSpacing: Float
        get() = config.letterSpacing
        set(value) {
            config.letterSpacing = value
        }

    var lineSpacingExtra: Int
        get() = config.lineSpacingExtra
        set(value) {
            config.lineSpacingExtra = value
        }

    var paragraphSpacing: Int
        get() = config.paragraphSpacing
        set(value) {
            config.paragraphSpacing = value
        }

    var headerTextSize: Int
        get() = config.headerTextSize
        set(value) {
            config.headerTextSize = value
        }

    var footerTextSize: Int
        get() = config.footerTextSize
        set(value) {
            config.footerTextSize = value
        }

    /**
     * 标题位置 0:居左 1:居中 2:隐藏
     */
    var titleMode: Int
        get() = config.titleMode
        set(value) {
            config.titleMode = value
        }
    var titleSize: Int
        get() = config.titleSize
        set(value) {
            config.titleSize = value
        }

    /**
     * 是否标题居中
     */
    val isMiddleTitle get() = titleMode == 1

    var titleTopSpacing: Int
        get() = config.titleTopSpacing
        set(value) {
            config.titleTopSpacing = value
        }

    var titleBottomSpacing: Int
        get() = config.titleBottomSpacing
        set(value) {
            config.titleBottomSpacing = value
        }

    var paragraphIndent: String
        get() = config.paragraphIndent
        set(value) {
            config.paragraphIndent = value
        }

    var underline: Boolean
        get() = config.underline
        set(value) {
            config.underline = value
        }

    // —— 排版内核移植（E1）：上游要求的配置面，读写落在 Config 上 ——
    var titleFont: String
        get() = config.titleFont
        set(value) {
            config.titleFont = value
        }

    var titleBold: Int
        get() = config.titleBold
        set(value) {
            config.titleBold = value
        }

    var titleLineSpacingExtra: Int
        get() = config.titleLineSpacingExtra
        set(value) {
            config.titleLineSpacingExtra = value
        }

    var splitChapterTitle: Boolean
        get() = config.splitChapterTitle
        set(value) {
            config.splitChapterTitle = value
        }

    var titleNumberSize: Int
        get() = config.titleNumberSize
        set(value) {
            config.titleNumberSize = value
        }

    var titleNumberColor: Int
        get() = config.titleNumberColor
        set(value) {
            config.titleNumberColor = value
        }

    var titleNumberSpacing: Int
        get() = config.titleNumberSpacing
        set(value) {
            config.titleNumberSpacing = value
        }

    /** 标题字色：0 表示跟随正文颜色；ChapterProvider 直接把它当 Paint.color，返回 0 会画成透明 */
    var titleTextColor: Int
        get() = config.titleTextColor.takeIf { it != 0 } ?: textColor
        set(value) {
            config.titleTextColor = value
        }

    /** 章节序号字色：0 回退到标题色 */
    var titleNumberTextColor: Int
        get() = config.titleNumberTextColor.takeIf { it != 0 } ?: titleTextColor
        set(value) {
            config.titleNumberTextColor = value
        }


    var textAccentColor: Int
        get() = config.textAccentColorStr.takeIf { it.isNotBlank() }?.let {
            runCatching { android.graphics.Color.parseColor(it) }.getOrNull()
        } ?: textColor
        set(value) {
            config.textAccentColorStr = String.format("#%06X", 0xFFFFFF and value)
        }

    var underlineMode: Int
        get() = config.underlineMode
        set(value) {
            config.underlineMode = value
        }

    var underlineColor: Int
        get() = config.underlineColor
        set(value) {
            config.underlineColor = value
        }

    var underlineColorSet: Boolean
        get() = config.underlineColorSet
        set(value) {
            config.underlineColorSet = value
        }

    var underlineWidth: Float
        get() = config.underlineWidth
        set(value) {
            config.underlineWidth = value
        }

    var underlineDistance: Float
        get() = config.underlineDistance
        set(value) {
            config.underlineDistance = value
        }

    var underlineBodyEnabled: Boolean
        get() = config.underlineBodyEnabled
        set(value) {
            config.underlineBodyEnabled = value
        }

    var underlineTitleEnabled: Boolean
        get() = config.underlineTitleEnabled
        set(value) {
            config.underlineTitleEnabled = value
        }

    var reviewIconColor: Int
        get() = config.reviewIconColor
        set(value) {
            config.reviewIconColor = value
        }

    var reviewIconSvg: String
        get() = config.reviewIconSvg
        set(value) {
            config.reviewIconSvg = value
        }

    var reviewIconScale: Int
        get() = config.reviewIconScale
        set(value) {
            config.reviewIconScale = value
        }

    /** 标题居右（titleMode==3） */
    val isRightTitle: Boolean get() = titleMode == 3

    /** 解析后的标题字体：空值表示跟随正文 */
    val resolvedTitleFont: String get() = config.titleFont.takeIf { it.isNotBlank() } ?: textFont

    /** 标点挤压模式 */
    var punctuationCompressMode: io.legado.app.constant.PunctuationCompressMode
        get() = io.legado.app.constant.PunctuationCompressMode.fromKey(config.punctuationCompressKey)
        set(value) {
            config.punctuationCompressKey = value.key
        }

    /** 兼容上游直接读 Boolean 的调用点 */
    val punctuationCompress: Boolean get() = punctuationCompressMode.enabled
    /** 段首标点悬挂 */
    var hangingPunctuation: Boolean
        get() = config.hangingPunctuation
        set(value) {
            config.hangingPunctuation = value
        }


    var paddingBottom: Int
        get() = config.paddingBottom
        set(value) {
            config.paddingBottom = value
        }

    var paddingLeft: Int
        get() = config.paddingLeft
        set(value) {
            config.paddingLeft = value
        }

    var paddingRight: Int
        get() = config.paddingRight
        set(value) {
            config.paddingRight = value
        }

    var paddingTop: Int
        get() = config.paddingTop
        set(value) {
            config.paddingTop = value
        }

    var headerPaddingBottom: Int
        get() = config.headerPaddingBottom
        set(value) {
            config.headerPaddingBottom = value
        }

    var headerPaddingLeft: Int
        get() = config.headerPaddingLeft
        set(value) {
            config.headerPaddingLeft = value
        }

    var headerPaddingRight: Int
        get() = config.headerPaddingRight
        set(value) {
            config.headerPaddingRight = value
        }

    var headerPaddingTop: Int
        get() = config.headerPaddingTop
        set(value) {
            config.headerPaddingTop = value
        }

    var footerPaddingBottom: Int
        get() = config.footerPaddingBottom
        set(value) {
            config.footerPaddingBottom = value
        }

    var footerPaddingLeft: Int
        get() = config.footerPaddingLeft
        set(value) {
            config.footerPaddingLeft = value
        }

    var footerPaddingRight: Int
        get() = config.footerPaddingRight
        set(value) {
            config.footerPaddingRight = value
        }

    var footerPaddingTop: Int
        get() = config.footerPaddingTop
        set(value) {
            config.footerPaddingTop = value
        }

    var showHeaderLine: Boolean
        get() = config.showHeaderLine
        set(value) {
            config.showHeaderLine = value
        }

    var showFooterLine: Boolean
        get() = config.showFooterLine
        set(value) {
            config.showFooterLine = value
        }

    fun getExportConfig(): Config {
        val exportConfig = durConfig.copy()
        if (shareLayout) {
            exportConfig.textFont = shareConfig.textFont
            exportConfig.textBold = shareConfig.textBold
            exportConfig.textSize = shareConfig.textSize
            exportConfig.letterSpacing = shareConfig.letterSpacing
            exportConfig.lineSpacingExtra = shareConfig.lineSpacingExtra
            exportConfig.paragraphSpacing = shareConfig.paragraphSpacing
            exportConfig.titleMode = shareConfig.titleMode
            exportConfig.titleSize = shareConfig.titleSize
            exportConfig.titleTopSpacing = shareConfig.titleTopSpacing
            exportConfig.titleBottomSpacing = shareConfig.titleBottomSpacing
            exportConfig.paddingBottom = shareConfig.paddingBottom
            exportConfig.paddingLeft = shareConfig.paddingLeft
            exportConfig.paddingRight = shareConfig.paddingRight
            exportConfig.paddingTop = shareConfig.paddingTop
            exportConfig.headerPaddingBottom = shareConfig.headerPaddingBottom
            exportConfig.headerPaddingLeft = shareConfig.headerPaddingLeft
            exportConfig.headerPaddingRight = shareConfig.headerPaddingRight
            exportConfig.headerPaddingTop = shareConfig.headerPaddingTop
            exportConfig.footerPaddingBottom = shareConfig.footerPaddingBottom
            exportConfig.footerPaddingLeft = shareConfig.footerPaddingLeft
            exportConfig.footerPaddingRight = shareConfig.footerPaddingRight
            exportConfig.footerPaddingTop = shareConfig.footerPaddingTop
            exportConfig.showHeaderLine = shareConfig.showHeaderLine
            exportConfig.showFooterLine = shareConfig.showFooterLine
            exportConfig.tipHeaderLeft = shareConfig.tipHeaderLeft
            exportConfig.tipHeaderMiddle = shareConfig.tipHeaderMiddle
            exportConfig.tipHeaderRight = shareConfig.tipHeaderRight
            exportConfig.tipFooterLeft = shareConfig.tipFooterLeft
            exportConfig.tipFooterMiddle = shareConfig.tipFooterMiddle
            exportConfig.tipFooterRight = shareConfig.tipFooterRight
            exportConfig.tipColor = shareConfig.tipColor
            exportConfig.headerMode = shareConfig.headerMode
            exportConfig.footerMode = shareConfig.footerMode
        }
        return exportConfig
    }

    suspend fun import(byteArray: ByteArray): Result<Config> {
        return kotlin.runCatching {
            withContext(IO) {
                val configZipPath = FileUtils.getPath(appCtx.externalCache, "readConfig.zip")
                FileUtils.delete(configZipPath)
                val zipFile = FileUtils.createFileIfNotExist(configZipPath)
                zipFile.writeBytes(byteArray)
                val configDir = appCtx.externalCache.getFile("readConfig")
                configDir.createFolderReplace()
                ZipUtils.unZipToPath(zipFile, configDir)
                val configFile = configDir.getFile(configFileName)
                val config: Config = GSON.fromJsonObject<Config>(configFile.readText()).getOrThrow()
                if (config.textFont.isNotEmpty()) {
                    val fontName = FileUtils.getName(config.textFont)
                    val fontPath =
                        FileUtils.getPath(appCtx.externalFiles, "font", fontName)
                    if (!FileUtils.exist(fontPath)) {
                        configDir.getFile(fontName).copyTo(File(fontPath))
                    }
                    config.textFont = fontPath
                }
                if (config.bgType == 2) {
                    val bgName = FileUtils.getName(config.bgStr)
                    config.bgStr = bgName
                    val bgPath = FileUtils.getPath(appCtx.externalFiles, "bg", bgName)
                    if (!FileUtils.exist(bgPath)) {
                        val bgFile = configDir.getFile(bgName)
                        if (bgFile.exists()) {
                            bgFile.copyTo(File(bgPath))
                        }
                    }
                    config.bgStr = bgPath
                }
                if (config.bgTypeNight == 2) {
                    val bgName = FileUtils.getName(config.bgStrNight)
                    config.bgStrNight = bgName
                    val bgPath = FileUtils.getPath(appCtx.externalFiles, "bg", bgName)
                    if (!FileUtils.exist(bgPath)) {
                        val bgFile = configDir.getFile(bgName)
                        if (bgFile.exists()) {
                            bgFile.copyTo(File(bgPath))
                        }
                    }
                    config.bgStrNight = bgPath
                }
                if (config.bgTypeEInk == 2) {
                    val bgName = FileUtils.getName(config.bgStrEInk)
                    config.bgStrEInk = bgName
                    val bgPath = FileUtils.getPath(appCtx.externalFiles, "bg", bgName)
                    if (!FileUtils.exist(bgPath)) {
                        val bgFile = configDir.getFile(bgName)
                        if (bgFile.exists()) {
                            bgFile.copyTo(File(bgPath))
                        }
                    }
                    config.bgStrEInk = bgPath
                }
                return@withContext config
            }
        }
    }

    @Keep
    data class Config(
        var name: String = "",
        // —— 排版内核移植（E1）新增字段，缺省值对齐上游，老配置文件缺字段时由 Gson 走默认值 ——
        var titleFont: String = "",
        var titleBold: Int = -1,
        var titleLineSpacingExtra: Int = 0,
        var splitChapterTitle: Boolean = false,
        var titleNumberSize: Int = 0,
        var titleNumberColor: Int = 0,
        var titleNumberSpacing: Int = 0,
        var titleTextColor: Int = 0,
        var titleNumberTextColor: Int = 0,
        var textAccentColorStr: String = "",
        var underlineMode: Int = 0,
        var underlineColor: Int = 0,
        var underlineColorSet: Boolean = false,
        var underlineWidth: Float = 1.5f,
        var underlineDistance: Float = 2f,
        var underlineBodyEnabled: Boolean = true,
        var underlineTitleEnabled: Boolean = true,
        var reviewIconColor: Int = 0,
        var reviewIconSvg: String = "",
        var reviewIconScale: Int = 100,
        var hangingPunctuation: Boolean = true,
        var punctuationCompressKey: String = "adjacentLineEnd",
        var bgStr: String = "#FFFFFF",//背景（固化白底）
        var bgStrNight: String = "#FFFFFF",
        var bgStrEInk: String = "#FFFFFF",//EInk背景
        var bgAlpha: Int = 100,//背景透明度
        var bgType: Int = 0,//白天背景类型 0:颜色, 1:assets图片, 2其它图片
        var bgTypeNight: Int = 0,//夜间背景类型
        var bgTypeEInk: Int = 0,//EInk背景类型
        private var darkStatusIcon: Boolean = true,//白天是否暗色状态栏
        private var darkStatusIconNight: Boolean = false,//晚上是否暗色状态栏
        private var darkStatusIconEInk: Boolean = true,
        private var textColor: String = "#000000",
        private var textColorNight: String = "#000000",
        private var textColorEInk: String = "#000000",
        private var pageAnim: Int = 4,//翻页动画（固化无动画）
        private var pageAnimEInk: Int = 4,
        var textFont: String = "",//字体
        var textBold: Int = 0,//是否粗体字 0:正常, 1:粗体, 2:细体
        var textWeight: Int = 0,//字重偏移，单位 0.1%，-100..+300（负细正粗）
        var textSize: Int = 20,//文字大小
        var letterSpacing: Float = 0.1f,//字间距
        var lineSpacingExtra: Int = 12,//行间距
        var paragraphSpacing: Int = 2,//段距
        var headerTextSize: Int = 12,//页眉文字大小(sp)
        var footerTextSize: Int = 12,//页脚文字大小(sp)
        var titleMode: Int = 0,//标题位置 0:居左 1:居中 2:隐藏
        var titleSize: Int = 0,
        var titleTopSpacing: Int = 0,
        var titleBottomSpacing: Int = 0,
        var paragraphIndent: String = "　　",//段落缩进
        var underline: Boolean = false, //下划线
        var paddingBottom: Int = 6,
        var paddingLeft: Int = 16,
        var paddingRight: Int = 16,
        var paddingTop: Int = 6,
        var headerPaddingBottom: Int = 0,
        var headerPaddingLeft: Int = 16,
        var headerPaddingRight: Int = 16,
        var headerPaddingTop: Int = 0,
        var footerPaddingBottom: Int = 6,
        var footerPaddingLeft: Int = 16,
        var footerPaddingRight: Int = 16,
        var footerPaddingTop: Int = 6,
        var showHeaderLine: Boolean = false,
        var showFooterLine: Boolean = true,
        var tipHeaderLeft: Int = ReadTipConfig.time,
        var tipHeaderMiddle: Int = ReadTipConfig.none,
        var tipHeaderRight: Int = ReadTipConfig.battery,
        var tipFooterLeft: Int = ReadTipConfig.chapterTitle,
        var tipFooterMiddle: Int = ReadTipConfig.none,
        var tipFooterRight: Int = ReadTipConfig.pageAndTotal,
        var tipColor: Int = 0,
        var tipDividerColor: Int = -1,
        var headerMode: Int = 0,
        var footerMode: Int = 0
    ) {

        // 固化黑字：文字颜色设置已移除，setter 保留空实现以兼容旧调用
        fun setCurTextColor(color: Int) {}

        fun curTextColor(): Int = Color.BLACK

        fun setCurStatusIconDark(isDark: Boolean) {}

        fun curStatusIconDark(): Boolean = true

        // 固化无翻页动画
        fun setCurPageAnim(@PageAnim.Anim anim: Int) {}

        fun curPageAnim(): Int = PageAnim.noAnim

        // 固化白底：背景设置已移除
        fun setCurBg(bgType: Int, bg: String) {}

        fun curBgStr(): String = "#FFFFFF"

        fun curBgType(): Int = 0

        /** 固化纯白背景：不再读取 assets/bg、不再解码任何位图 */
        fun curBgDrawable(width: Int, height: Int): Drawable = ColorDrawable(Color.WHITE)
    }
}
