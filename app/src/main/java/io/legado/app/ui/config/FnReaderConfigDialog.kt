package io.legado.app.ui.config

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookSource
import io.legado.app.databinding.DialogFnreaderConfigBinding
import io.legado.app.databinding.ItemFnButtonBinding
import io.legado.app.help.book.BookHelp
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.dialogs.selector
import io.legado.app.model.FnReaderAutoSync
import io.legado.app.model.FnReaderNb
import io.legado.app.model.FnReaderRemote
import io.legado.app.service.FnReaderBridgeService
import io.legado.app.ui.association.OnLineImportActivity
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.ui.qrcode.QrCodeResult
import io.legado.app.ui.today.EinkRefresh
import io.legado.app.utils.GSON
import io.legado.app.utils.getPrefString
import io.legado.app.utils.openUrl
import io.legado.app.utils.putPrefString
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 接入 FnReader（飞牛 fnOS）服务器
 *
 * 设计对齐 FnReader 的「App 同步接口」：
 * 一次 `GET /api/m/sync` 就能拿到书架、进度、书源概况，所以这个入口以同步为核心，
 * 把导入书源、回传书架与进度、上传缓存、书源双向同步、网页书架、接入手册收在同一个菜单里。
 */
class FnReaderConfigDialog : BaseDialogFragment(R.layout.dialog_fnreader_config) {

    companion object {
        const val KEY_PREF = "fnReaderServerConfig"
        const val KEY_SERVER = "fnReaderServer"
        const val KEY_TOKEN = "fnReaderToken"

        /** 手机解析待命开关（1 = 开），服务常驻时飞牛可以把跑不动的书源派过来 */
        const val KEY_BRIDGE = "fnReaderBridgeOn"

        /** 最近一次心跳拿到的服务器版本号，空 = 当前离线 */
        const val KEY_ONLINE = "fnReaderOnlineVersion"

        /** 客户端「目录先行」开关（1 = 只回目录，0 = 整本上传）；Eink 默认 0，BridgeService 领 TOC 任务时读 */
        const val KEY_TOC_MODE = "fnReaderTocMode"
        /** TRE 代理解析开关；Eink 默认 0（本机解析），避免把 EPUB/MOBI 交给在线设备 */
        private const val KEY_TRE_PROXY = "fnReaderServerTreProxy"

        /** 自动回传（加书/改书/翻页后自动推飞牛）：Eink 版默认关，保持纯手动省电 */
        const val KEY_AUTO_PUSH = "fnReaderAutoPush"

        private const val DOC_SYNC = "https://github.com/TZYLXS/FnReader/blob/main/docs/APP同步接口.md"
        private const val DOC_APK = "https://github.com/TZYLXS/FnReader/blob/main/docs/APK接入.md"
        private const val DOC_PHONE = "https://github.com/TZYLXS/FnReader/blob/main/docs/手机接入API.md"
        private const val DOC_README = "https://github.com/TZYLXS/FnReader/blob/main/README.md"

        /** 推书单批上限（文档 14.5 建议 ≤ 20 本，带 base64 封面时更要收敛） */
        private const val PUSH_BATCH = 15

        /** 封面 base64 的内联上限，超过就不带图（服务端单张上限 8 MB） */
        private const val MAX_COVER_BYTES = 3L * 1024 * 1024

        /** 每轮同步最多现场下载几张在线封面（防几十本书把同步拖成几分钟） */
        private const val MAX_COVER_FETCH = 20

        /** 传书选文件的 MIME：老设备文件管理器常把 mobi 报成 octet-stream，最后用通配兜底 */
        private val UPLOAD_MIMES = arrayOf(
            "application/pdf",
            "application/epub+zip",
            "application/x-mobipocket-ebook",
            "application/vnd.amazon.ebook",
            "text/plain",
            "text/markdown",
            "text/x-markdown",
            "application/octet-stream",
            "*/*"
        )

        /** 下载封面用的 UA：部分源站会拦空 UA / 无 Referer 的请求 */
        private const val COVER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0 Safari/537.36"

        /** 书源双向同步的游标（服务端 serverTime，毫秒），下次按它算增量 */
        const val KEY_SOURCES_SINCE = "fnReaderSourcesSinceMs"

        /** 上次同步成功时本机书源地址快照（JSON 数组），用来识别本机删掉的源并按 §17 推 deleted */
        private const val KEY_SOURCES_SNAPSHOT = "fnReaderSourcesSnapshot"

        /** 缓存上传单次请求体上限（文档 §16.5：服务端 32 MB，留一点余量） */
        private const val MAX_CACHE_REQUEST = 30L * 1024 * 1024

        /** 章节图片单张内联上限，超过就跳过（避免一本漫画把请求体撑爆） */
        private const val MAX_INLINE_IMAGE = 2L * 1024 * 1024
    }

    private val binding by viewBinding(DialogFnreaderConfigBinding::bind)

    /** 探测成功后记住可用的地址，后续各菜单直接复用，避免每次再试一遍 */
    private var resolvedBase: String? = null

    /** 服务端 /api/config 是否读取成功；没读到时开关仍可点，点完直接写回 */
    private var remoteCfgLoaded = false
    // Eink 默认关闭：TOC 目录先行 / TRE 代理解析，用户需要时再手动开启
    private var tocOn = false
    private var treOn = false

    /** 长任务互斥门闩：同一时间只允许一个同步/上传/配对任务，避免连点起多个协程 */
    @Volatile
    private var actionRunning = false

    /** 传书选文件：只读一次，不申请持久化权限 */
    private val pickEbookFile =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) startUploadEbook(uri)
        }

    /** 扫网页端「设置 → 手机接入」二维码：4.0.1 起只带一次性配对码，扫完走 /api/connect/pair */
    private val scanConnect = registerForActivityResult(QrCodeResult()) { text ->
        if (!text.isNullOrBlank()) applyConnectPayload(text)
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        binding.editServer.setText(getPrefString(KEY_SERVER, ""))
        binding.editToken.setText(getPrefString(KEY_TOKEN, ""))
        tocOn = getPrefString(KEY_TOC_MODE, "0") == "1"
        treOn = getPrefString(KEY_TRE_PROXY, "0") == "1"
        EinkRefresh.attachTap(binding.tvSave) {
            // 改了地址必须清掉探测缓存，否则后续菜单仍连旧服务器
            resolvedBase = null
            savePrefs()
            loadRemoteConfig(silent = true)
            toastOnUi("已保存服务器地址与令牌")
        }
        EinkRefresh.attachTap(binding.tvTest) { syncFromServer(silent = false) }
        EinkRefresh.attachTap(binding.tvSync) { syncNow() }
        EinkRefresh.attachTap(binding.tvCancel) { dismiss() }
        binding.tvStatus.text = if (bridgeOn()) {
            val online = getPrefString(KEY_ONLINE, "").orEmpty()
            if (online.isNotEmpty()) {
                "已连接 FnReader $online（保活中）\n本机已登记到网页「设置 → 软总线」，飞牛跑不了的书源会派过来"
            } else {
                "手机解析待命已开启，正在连接服务器…"
            }
        } else {
            getString(R.string.fnreader_sync_idle)
        }
        buildMethods()
        // 开关还开着的话，把服务拉起来（进程被杀后重进设置也能恢复待命）
        if (bridgeOn() && !FnReaderBridgeService.isRun) {
            runCatching { FnReaderBridgeService.start(requireContext()) }
        }
        // 读取服务端 TOC/TRE 配置（静默），开关摘要会据此刷新
        loadRemoteConfig(silent = true)
    }

    private fun savePrefs() {
        putPrefString(KEY_SERVER, binding.editServer.text?.toString()?.trim().orEmpty())
        putPrefString(KEY_TOKEN, binding.editToken.text?.toString()?.trim().orEmpty())
    }

    private fun buildMethods() {
        binding.listMethods.removeAllViews()

        addSection("连接")
        addMethod("扫码接入", "扫网页端「手机接入」二维码，自动填地址并换令牌（4.0.1+）") {
            scanConnect.launch(null)
        }

        addSection("同步")
        addMethod("导入书源", "导入后搜索、目录、正文都走飞牛") { importSources() }
        addMethod("同步书架到飞牛", "新书自动建、重名跳过、回传进度与封面") { uploadProgress() }
        addMethod("立即同步书源与缓存", "手动执行一次书源双向同步 + 缓存上传") { syncNow() }
        addMethod("同步记录", "最近 50 条上传 / 下载 / 删除结果，重启后仍保留") {
            startActivity<FnReaderSyncLogActivity>()
        }

        addSection("功能开关")
        addMethod(
            if (bridgeOn()) "手机解析待命 · 已开启（点此关闭）"
            else "手机解析待命 · 已关闭（点此开启）",
            "飞牛跑不了的书源派给本机解析，需后台常驻"
        ) { toggleBridge() }
        addMethod(
            if (tocOn) "TOC 目录先行 · 已开启（点此关闭）"
            else "TOC 目录先行 · 已关闭（点此开启）",
            "目录先上传、正文按需回传；关闭则整本上传"
        ) { toggleToc() }
        addMethod(
            if (treOn) "TRE 代理解析 · 已开启（点此关闭）"
            else "TRE 代理解析 · 已关闭（点此开启）",
            if (remoteCfgLoaded) "EPUB / MOBI 交给在线设备解析；关闭则只用本机"
            else "服务端设置未读取，切换后直接写入；关闭则只用本机"
        ) { toggleTre() }
        addMethod(
            if (autoPushOn()) "自动回传 · 已开启（点此关闭）"
            else "自动回传 · 已关闭（点此开启）",
            "加书 2 秒 / 翻页 3 秒自动推飞牛；默认关闭以省电"
        ) { toggleAutoPush() }

        addSection("工具")
        addMethod("接入书源桥", "一个「飞牛书库」源读完所有书") { importBridge() }
        addMethod("查看软总线", "哪台设备在代理解析、解析了多少次") { showBus() }
        addMethod("打开飞牛阅读网页", "内置浏览器打开网页书架") { openWebShelf() }
        addMethod("接入手册", "同步接口 / APK / 手机接入 API 三份文档") { showDocs() }
        addMethod("传书到飞牛", "md / nb / pdf / mobi / azw3 / epub / txt；nb 本机转 md 再传") {
            pickEbookFile.launch(UPLOAD_MIMES)
        }
    }

    /** Eink 风格分组小标题：纯文字、无背景色，靠字重和间距区分 */
    private fun addSection(title: String) {
        TextView(requireContext()).apply {
            text = title
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(resources.getColor(R.color.today_ink2, null))
            val d = resources.displayMetrics.density
            setPadding((4 * d).toInt(), (18 * d).toInt(), (4 * d).toInt(), (6 * d).toInt())
        }.also { binding.listMethods.addView(it) }
    }

    private fun autoPushOn(): Boolean = getPrefString(KEY_AUTO_PUSH, "0") == "1"

    private fun toggleAutoPush() {
        val on = !autoPushOn()
        putPrefString(KEY_AUTO_PUSH, if (on) "1" else "0")
        if (!on) FnReaderAutoSync.cancelPendingPushes()
        buildMethods()
        toastOnUi("自动回传已${if (on) "开启" else "关闭"}（关闭后仅手动同步）")
    }

    private fun toggleToc() {
        tocOn = !tocOn
        putPrefString(KEY_TOC_MODE, if (tocOn) "1" else "0")
        buildMethods()
        toastOnUi("TOC 目录先行已${if (tocOn) "开启" else "关闭"}")
    }

    private fun toggleTre() {
        if (!tryStartAction("正在设置 TRE 代理解析")) return
        val previous = treOn
        val base = requireServerAndToken() ?: run {
            finishAction()
            buildMethods()
            return
        }
        val enabling = !treOn
        execute {
            request("POST", "$base/api/config", token(),
                JSONObject().put("treProxy", enabling).toString())
        }.releaseOnFinish().onSuccess { r ->
            if (r.first in 200..299) {
                // 不读响应体覆盖状态：POST /api/config 的返回未必带 treProxy，
                // 以用户本次点击的意图为准，避免刚关掉又被 optBoolean 默认值 true 改回来。
                treOn = enabling
                putPrefString(KEY_TRE_PROXY, if (treOn) "1" else "0")
                buildMethods()
                binding.tvStatus.text = "TRE 代理解析已${if (enabling) "开启" else "关闭"}"
                toastOnUi("TRE 代理解析已${if (enabling) "开启" else "关闭"}")
            } else {
                treOn = previous
                buildMethods()
                binding.tvStatus.text = "设置失败：HTTP ${r.first} ${explain(r.second)}"
                toastOnUi("TRE 代理解析设置失败")
            }
        }.onError {
            treOn = previous
            buildMethods()
            val msg = FnReaderRemote.describeError(it)
            binding.tvStatus.text = "设置失败：$msg"
            toastOnUi("TRE 代理解析设置失败：$msg")
        }
    }

    private fun bridgeOn(): Boolean = getPrefString(KEY_BRIDGE, "0") == "1"

    /** 读取服务端 TOC/TRE 配置（静默）；读不到时开关仍可点，点完直接写回 */
    private fun loadRemoteConfig(silent: Boolean) {
        if (rawServer().isEmpty() || token().isEmpty()) {
            remoteCfgLoaded = false
            return
        }
        // 用 requireServerAndToken 走候选地址探测（1122 / 反代退化），与手动入口口径一致
        val base = requireServerAndToken() ?: return
        execute {
            request("GET", "$base/api/config", token(), null)
        }.onSuccess { r ->
            if (r.first in 200..299) {
                readConfig(r.second)
            } else {
                remoteCfgLoaded = false
                if (!silent) toastOnUi("读取服务端设置失败：HTTP ${r.first}")
            }
        }.onError {
            remoteCfgLoaded = false
            if (!silent) toastOnUi("读取服务端设置失败：${FnReaderRemote.describeError(it)}")
        }
    }

    private fun readConfig(body: String) {
        val obj = runCatching { JSONObject(body) }.getOrNull() ?: return
        remoteCfgLoaded = true
        // Eink：本地开关是唯一权威，不用服务端 treProxy 覆盖（否则「默认关闭」会被服务端默认值翻回开）。
        // 用户主动点开关时 toggleTre() 才会 POST /api/config 写回服务端。
        // 异步读到配置后重建按钮，保证 remoteCfgLoaded 驱动的提示文案是最新的。
        if (isAdded) buildMethods()
    }

    /** 扫码得到的一次性配对码 / 旧版令牌：写入地址与令牌 */
    private fun applyConnectPayload(text: String) {
        val payload = runCatching { JSONObject(text.trim()) }.getOrNull()
        if (payload == null) {
            val plain = text.trim()
            if (plain.startsWith("http://", true) || plain.startsWith("https://", true)) {
                putPrefString(KEY_SERVER, plain)
                // 换了服务器必须清掉旧令牌，否则 loadRemoteConfig 会带旧 token 打新地址
                putPrefString(KEY_TOKEN, "")
                binding.editToken.setText("")
                resolvedBase = null
                binding.editServer.setText(plain)
                savePrefs()
                toastOnUi("已填入服务器地址，访问令牌还要另填")
                // token 已空，loadRemoteConfig 会自行短路，无需带旧令牌发请求
            } else {
                toastOnUi("这不是 FnReader 的接入二维码")
            }
            return
        }
        val type = payload.optString("type")
        if (type.isNotEmpty() && type != "fnreader-connect") {
            toastOnUi("二维码类型不支持：$type")
            return
        }
        val baseStr = FnReaderRemote.normalizeBase(
            payload.optString("base").ifEmpty { payload.optString("url") }
        )
        if (baseStr.isEmpty()) {
            toastOnUi("二维码里没有服务器地址")
            return
        }
        val pairToken = payload.optString("pairToken")
        val legacyToken = payload.optString("token")
        val expiresAt = payload.optLong("expiresAt", 0L)
        if (expiresAt > 0 && System.currentTimeMillis() > expiresAt) {
            toastOnUi("二维码已过期（10 分钟有效），网页端刷新后重扫")
            return
        }
        when {
            pairToken.isNotEmpty() -> {
                if (!tryStartAction("正在与 $baseStr 配对")) return
                execute { FnReaderRemote.pair(baseStr, pairToken, Build.MODEL.orEmpty()) }
                    .releaseOnFinish().onSuccess { info ->
                        saveConnect(info.base, info.token)
                        val where = info.name.ifEmpty { info.base }
                        binding.tvStatus.text = "配对成功，已接入 $where"
                        toastOnUi("配对成功，已接入 $where")
                    }.onError {
                        val msg = FnReaderRemote.describeError(it)
                        binding.tvStatus.text = "配对失败：$msg"
                        toastOnUi("配对失败：$msg")
                    }
            }
            legacyToken.isNotEmpty() -> {
                saveConnect(baseStr, legacyToken)
                toastOnUi("已填入地址与令牌（4.0.0 版二维码）")
            }
            else -> toastOnUi("二维码里既没有配对码也没有令牌")
        }
    }

    private fun saveConnect(base: String, apiToken: String) {
        putPrefString(KEY_SERVER, base)
        putPrefString(KEY_TOKEN, apiToken)
        resolvedBase = null
        binding.editServer.setText(base)
        binding.editToken.setText(apiToken)
        savePrefs()
        loadRemoteConfig(silent = true)
    }

    /** 纯手动同步：执行一次书源双向同步 + 缓存上传（后台不再自动跑） */
    private fun syncNow() {
        if (!tryStartAction("正在同步书源与缓存")) return
        val base = serverBase()
        if (base == null) {
            finishAction()
            toastOnUi("先填服务器地址")
            return
        }
        if (token().isEmpty()) {
            finishAction()
            toastOnUi("先填访问令牌")
            return
        }
        savePrefs()
        // 用 lifecycleScope 绑定的 execute，避免对话框关闭后回调仍访问 binding
        execute {
            FnReaderAutoSync.run(base, token())
        }.releaseOnFinish().onSuccess {
            val s = it.summary()
            val detail = buildString {
                if (s.isNotEmpty()) append(s)
                if (it.uploaded > 0 || it.pulled > 0 || it.deleted > 0) {
                    if (isNotEmpty()) append("\n")
                    append(it.countText())
                }
            }
            binding.tvStatus.text = detail.ifEmpty { "同步完成（服务端未开放相关接口）" }
            toastOnUi(detail.lineSequence().firstOrNull().orEmpty().ifEmpty { "同步完成" })
        }.onError {
            val msg = FnReaderRemote.describeError(it)
            binding.tvStatus.text = "同步失败：$msg"
            toastOnUi("同步失败：$msg")
        }
    }

    /**
     * 手机解析待命开关。开启前先把可用地址定下来（探一次 /api/m/info 同源探测），
     * 免得服务里拿到的是那个恒回 invalid token 的网页代理地址。
     */
    private fun toggleBridge() {
        val ctx = requireContext()
        if (bridgeOn()) {
            putPrefString(KEY_BRIDGE, "0")
            runCatching { FnReaderBridgeService.stop(ctx) }
            buildMethods()
            binding.tvStatus.text = "手机解析待命已关闭"
            toastOnUi("已关闭手机解析待命")
            return
        }
        val base = serverBase() ?: return
        if (token().isEmpty()) {
            toastOnUi("先填访问令牌（FnReader 设置 → 手机接入 里那个）")
            return
        }
        val openBase = resolvedBase ?: base
        putPrefString(KEY_SERVER, openBase)
        // 同步控件文本，避免随后 savePrefs() 把旧地址写回、让服务连错端口
        binding.editServer.setText(openBase)
        putPrefString(KEY_BRIDGE, "1")
        runCatching { FnReaderBridgeService.start(ctx) }
        buildMethods()
        binding.tvStatus.text = "手机解析待命已开启，服务器：$openBase\n" +
            "领任务时会把本机登记到网页「设置 → 软总线」，可以在那边单独暂停"
        toastOnUi("已开启，回飞牛网页搜书即可借用本机解析")
    }

    private fun addMethod(title: String, sub: String, action: () -> Unit) {
        val item = ItemFnButtonBinding.inflate(layoutInflater, binding.listMethods, false)
        item.tvTitle.text = title
        item.tvSub.text = sub
        EinkRefresh.attachTap(item.root) { action() }
        binding.listMethods.addView(item.root)
    }

    /**
     * 长任务开始：置门闩并在状态栏给反馈；已有任务在跑时拒绝，避免连点起多个协程。
     * 结束务必通过 [finishAction] 释放（execute 链尾的 invokeOnCompletion 会兜底）。
     */
    private fun tryStartAction(title: String): Boolean {
        if (actionRunning) {
            toastOnUi("已有任务在运行，请等它完成")
            return false
        }
        actionRunning = true
        binding.tvStatus.text = "$title…"
        return true
    }

    private fun finishAction() {
        actionRunning = false
    }

    /** 挂到 execute 链尾：无论成功 / 失败 / 取消，都释放长任务门闩 */
    private fun <T> Coroutine<T>.releaseOnFinish(): Coroutine<T> {
        invokeOnCompletion { finishAction() }
        return this
    }

    // ---------------- 地址与令牌 ----------------

    private fun rawServer(): String = binding.editServer.text?.toString()?.trim().orEmpty()

    private fun token(): String = binding.editToken.text?.toString()?.trim().orEmpty()

    /**
     * 规范化服务器地址：缺协议补 http://；只保留用户填的端口与路径，不擅自拼 /app/legado-web
     * （FnReader 1.7.31.1 起接入地址就是「局域网IP:1122」直连，网页代理的 5666 不再推荐）
     *
     * 公网 / 域名用 http 时令牌是明文（文档「外网访问 → 安全要点」），这里只提示、不拦。
     */
    private fun serverBase(): String? {
        var s = rawServer()
        if (s.isEmpty()) {
            toastOnUi("先填服务器地址，例如 http://192.168.5.110:1122")
            return null
        }
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) {
            s = "http://$s"
        }
        s = s.trimEnd('/')
        runCatching {
            val uri = Uri.parse(s)
            val scheme = uri.scheme.orEmpty().lowercase()
            val host = uri.host.orEmpty()
            if (scheme == "http" && !isLanHost(host)) {
                toastOnUi("提醒：这不是内网地址，请用 https，否则令牌在网络上是明文")
            }
        }
        savePrefs()
        return s
    }

    /** 内网 / 本机地址：http 可以接受；其余（域名、公网 IP）建议走 https */
    private fun isLanHost(host: String): Boolean {
        if (host.isEmpty() || host == "localhost") return true
        val parts = host.split(".")
        if (parts.size != 4) return false
        val nums = parts.mapNotNull { it.toIntOrNull() } 
        if (nums.size != 4 || nums.any { it !in 0..255 }) return false
        return nums[0] == 10 || nums[0] == 127 ||
                (nums[0] == 192 && nums[1] == 168) ||
                (nums[0] == 172 && nums[1] in 16..31)
    }

    /**
     * 依次尝试的地址：用户填的 → 同主机的 1122（FnReader 默认端口）→ 同主机 + /app/legado-web
     * 只填了 5666 的网页代理地址也能连上，因为会自动退化到 1122 去探。
     */
    private fun candidateBases(): List<String> {
        val base = serverBase() ?: return emptyList()
        val list = arrayListOf(base)
        runCatching {
            val uri = Uri.parse(base)
            val host = uri.host ?: return@runCatching
            val scheme = uri.scheme ?: "http"
            val port = if (uri.port > 0) uri.port else 80
            if (port != 1122) list.add("$scheme://$host:1122")
            val hasAppPath = base.contains("/app/", true)
            if (!hasAppPath) list.add("$base/app/legado-web")
        }
        return list
    }

    private fun requireServerAndToken(needToken: Boolean = true): String? {
        val bases = candidateBases()
        if (bases.isEmpty()) return null
        if (needToken && token().isEmpty()) {
            toastOnUi("先填访问令牌（FnReader 设置 → 手机接入 里那个）")
            return null
        }
        return resolvedBase ?: bases.first()
    }

    /** 自己调用的同步接口：令牌走请求头，不落在 URL 里 */
    private fun syncApi(base: String): String =
        "$base/api/m/sync?full=0"

    /** 书源数组（文档 2）：与 Legado 导出格式一致的数组，可直接导入 */
    private fun sourcesUrl(base: String): String =
        "$base/api/m/sources.json?all=1&token=${Uri.encode(token())}"

    // ---------------- 同步 ----------------

    private class SyncOutcome(
        val okBase: String?,
        val code: Int,
        val body: String,
        val triedUrl: String,
        val merged: String?
    )

    private fun syncFromServer(silent: Boolean) {
        if (!tryStartAction("正在测试连接")) return
        val bases = candidateBases()
        if (bases.isEmpty()) {
            finishAction()
            return
        }
        if (token().isEmpty()) {
            finishAction()
            toastOnUi("先填访问令牌（FnReader 设置 → 手机接入 里那个）")
            return
        }
        // 先给个反馈，避免点下去像没反应
        binding.tvStatus.text = "同步中…（正在连接 ${bases.first()}）"
        execute {
            var lastCode = 0
            var lastBody = ""
            var lastUrl = bases.first()
            var okBase: String? = null
            var merged: String? = null
            for (base in bases) {
                val result = runCatching { request("GET", syncApi(base), token(), null) }.getOrNull()
                if (result == null) {
                    lastUrl = base
                    lastBody = "连接不上"
                    continue
                }
                lastCode = result.first
                lastBody = result.second
                lastUrl = base
                if (result.first in 200..299 && result.second.trim().startsWith("{")) {
                    okBase = base
                    // 书架、进度真正落到本地库（书架上没有的补进去，进度比本地新才覆盖）
                    merged = mergeShelfAndProgress(result.second)
                    break
                }
            }
            SyncOutcome(okBase, lastCode, lastBody, lastUrl, merged)
        }.releaseOnFinish().onSuccess { result ->
            val okBase = result.okBase
            if (okBase != null) {
                resolvedBase = okBase
                binding.editServer.setText(okBase)
                putPrefString(KEY_SERVER, okBase)
                val summary = summaryOf(result.body)
                binding.tvStatus.text = if (result.merged != null) "$summary\n${result.merged}" else summary
                if (!silent) toastOnUi(result.merged ?: "同步完成")
            } else {
                // 用上游 explainCode：§18 广域网登录门禁（4.0.3+）能给出「先网页登录 / 扫码接入」提示，
                // 而不是笼统报「令牌不对」
                val reason = FnReaderRemote.explainCode(result.code, result.body)
                binding.tvStatus.text = "同步失败：$reason\n试过：${result.triedUrl}"
                if (!silent) toastOnUi("同步失败：$reason")
            }
        }.onError {
            val msg = FnReaderRemote.describeError(it)
            binding.tvStatus.text = "连接失败：$msg"
            toastOnUi("连接失败：$msg")
        }
    }

    /** 本地是否有这本书的 .nb 缓存（下过） */
    private fun hasCache(book: Book): Boolean = runCatching {
        val dir = File(BookHelp.cachePath, book.getFolderName())
        dir.isDirectory && dir.listFiles()?.any { it.name.endsWith(".nb") } == true
    }.getOrDefault(false)

    /**
     * 把 /api/m/sync 的 shelf 与 progress 合并进本地书架：具体逻辑在 FnReaderAutoSync.mergeShelf
     * （同名不同源的书只留一本，本地有 .nb 缓存的优先，其余副本连同进度并过去后删掉）。
     */
    private fun mergeShelfAndProgress(body: String): String? {
        val r = FnReaderAutoSync.mergeShelf(body) ?: return null
        val tail = "（本地书架 ${appDb.bookDao.all.size} 本）"
        return if (r.isEmpty()) "书架无变化$tail" else "$r$tail"
    }

    /**
     * 服务端出错时可能回一段纯文本（如 invalid token），翻成用户能照着做的中文
     */
    private fun explain(body: String): String {
        val plain = body.trim()
        val lower = plain.lowercase()
        return when {
            // §18：4.0.3 起广域网默认需登录，先提示去网页登录 / 扫码，而不是笼统说令牌不对
            lower.contains("\"login\"") || lower.contains("\"auth\"") ||
                lower.contains("accessmode") || plain.contains("登录") ->
                "服务端开了登录校验（4.0.3 起广域网默认必须登录）：网页登录后在「设置 → 手机接入」取令牌，或用「扫码接入」换令牌"
            lower.contains("invalid token") || plain.contains("token 无效") ||
                plain.contains("token无效") || lower.contains("unauthorized") ->
                "令牌不对或已被重置（FnReader 设置 → 手机接入 → 重置后要在 App 里重新填）。" +
                    "顺带确认地址是应用自己的端口：http://IP:1122"
            lower.contains("<html") || plain.startsWith("<") ->
                "地址返回的是网页。这里只填 http://IP:端口（默认 1122），反代的话填 https://域名"
            plain.isEmpty() -> "服务器没有返回内容（可能是端口不对或服务没起来）"
            else -> plain.take(80)
        }
    }

    /** 把 /api/m/sync 的响应压成几行概况 */
    private fun summaryOf(body: String): String = runCatching {
        val obj = JSONObject(body)
        val sources = obj.optJSONObject("sources")
        val time = obj.optLong("serverTime")
        val timeText = if (time > 0) {
            SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(time))
        } else {
            "-"
        }
        buildString {
            append("已连接 ${obj.optString("app", "FnReader")} ${obj.optString("version", "")}")
            append("　服务器时间 $timeText")
            append("\n书架 ${obj.optInt("shelfCount")} 本")
            append("　进度 ${obj.optInt("progressCount")} 条")
            append("\n书源 ${sources?.optInt("total") ?: 0} 个")
            append("（启用 ${sources?.optInt("enabled") ?: 0}）")
            if (obj.optBoolean("incr")) append("　增量")
        }
    }.getOrElse { "服务器返回的不是同步 JSON：${explain(body)}" }

    // ---------------- 各接入方式 ----------------

    private fun importSources() {
        val base = requireServerAndToken() ?: return
        val url = sourcesUrl(base)
        // OnLineImportActivity 只认 legado://import/bookSource?src=…，直接丢 http 地址会被当成没 src 参数而立刻退出
        val link = "legado://import/bookSource?src=${Uri.encode(url)}"
        startActivity<OnLineImportActivity> { data = Uri.parse(link) }
    }

    /**
     * 书源桥：服务端把书架/书源/缓存打包成一个「飞牛书库」源，
     * 导入后搜索、详情、目录、正文全部由飞牛执行（/api/m/legado 下的三条接口），本机零解析。
     */
    private fun importBridge() {
        val base = requireServerAndToken() ?: return
        val url = "$base/api/m/booksource?token=${Uri.encode(token())}"
        val link = "legado://import/bookSource?src=${Uri.encode(url)}"
        startActivity<OnLineImportActivity> { data = Uri.parse(link) }
        // 不在状态栏里回显带令牌的地址，只显示接口
        binding.tvStatus.text = "正在导入书源桥…\n$base/api/m/booksource（令牌放在请求里）"
    }

    /**
     * 软总线（文档 11）：网页端维护的「解析设备」清单。App 领任务时报 id/name/model/ver
     * 就会出现在这里；这个条目只做展示，暂停某台仍走网页设置。
     */
    private fun showBus() {
        if (!tryStartAction("正在读取软总线")) return
        val base = requireServerAndToken(needToken = false) ?: run { finishAction(); return }
        execute {
            request("GET", "$base/api/bus", token(), null)
        }.releaseOnFinish().onSuccess { r ->
            if (r.first !in 200..299) {
                toastOnUi("查不到软总线：HTTP ${r.first}")
                return@onSuccess
            }
            val obj = runCatching { JSONObject(r.second) }.getOrNull()
            val devices = obj?.optJSONArray("devices") ?: JSONArray()
            val text = buildString {
                for (i in 0 until devices.length()) {
                    val d = devices.optJSONObject(i) ?: continue
                    append("· ").append(d.optString("name").ifEmpty { d.optString("id") })
                    append(if (d.optBoolean("online")) "　在线" else "　离线")
                    if (!d.optBoolean("enabled", true)) append("　已暂停")
                    append("　代理解析 ").append(d.optInt("handled")).append(" 次")
                    val ver = d.optString("version")
                    if (ver.isNotEmpty()) append("　v").append(ver)
                    append("\n")
                }
                if (isEmpty()) append("还没有设备报到：在「功能开关」里开启「手机解析待命」后，这里会出现本机")
                val pending = obj?.optInt("pending") ?: 0
                if (pending > 0) append("\n排队中的任务：$pending")
            }
            alert {
                setTitle("软总线")
                setMessage(text.trimEnd())
                okButton()
            }
        }.onError {
            toastOnUi("查不到软总线：${FnReaderRemote.describeError(it)}")
        }
    }

    /**
     * ③ 全部同步到飞牛书架（对齐文档 9 / 13 / 14：先 /api/m/books 把 NAS 没有的书推上去，带封面，再回传进度）
     *
     * - 本机每一本有书名的书都参与同步，不再像 1.4 那样「飞牛没有这本书就跳过」
     * - 飞牛书架上已有同名的书直接跳过，不再往 NAS 里塞第二本同名书
     * - 本机自己被多个源收录的同名书也只留一本
     * - 封面：在线封面给 coverUrl；本机缓存的封面图转 base64 走 coverData，NAS 落盘到 covers/
     */
    private fun uploadProgress() {
        if (!tryStartAction("正在同步书架到飞牛")) {
            return
        }
        val base = requireServerAndToken() ?: run { finishAction(); return }
        execute {
            val (code, body) = request("GET", syncApi(base), token(), null)
            if (code !in 200..299) throw IllegalStateException("读取飞牛书架失败：${explain(body)}")

            val shelf = runCatching { JSONObject(body).optJSONArray("shelf") }.getOrNull() ?: JSONArray()
            val shelfUrls = HashSet<String>()
            val shelfNames = HashSet<String>()
            val shelfCovers = HashMap<String, String>()
            for (i in 0 until shelf.length()) {
                val o = shelf.optJSONObject(i) ?: continue
                val url = o.optString("bookUrl")
                val name = o.optString("name")
                if (url.isNotEmpty()) {
                    shelfUrls.add(url)
                    shelfCovers[url] = o.optString("coverUrl")
                }
                if (name.isNotEmpty()) shelfNames.add(normName(name))
            }

            val sourceIndex = buildSourceIndex()
            val local = appDb.bookDao.flowAll().first()
                .filter { it.bookUrl.isNotEmpty() && !it.bookUrl.startsWith("file:") && it.name.isNotBlank() }
            val picked = LinkedHashMap<String, Book>()
            var localDup = 0
            var badUrl = 0
            for (book in local) {
                // 搜索页 / 临时跳转不是书籍详情页，推上去服务端也取不到目录（文档 13.1）
                if (looksLikeSearchUrl(book.bookUrl)) {
                    badUrl++
                    continue
                }
                val key = normName(book.name)
                val prev = picked[key]
                if (prev != null) {
                    localDup++
                    // 同名不同源：留本地有 .nb 缓存（下过的）那本，其次最近在读的
                    if (hasCache(book) && !hasCache(prev)) {
                        picked[key] = book
                    } else if (hasCache(book) == hasCache(prev) && book.durChapterTime > prev.durChapterTime) {
                        picked[key] = book
                    }
                    continue
                }
                picked[key] = book
            }
            // 一条书源都匹配不到的书，origin 只能留空（文档 13.1 允许，但网页端取不到目录）
            var noOrigin = 0
            for (b in picked.values) if (sourceIndex.resolve(b).first.isEmpty()) noOrigin++

            val toPush = ArrayList<Book>()
            val toProgress = ArrayList<Book>()
            var skipped = 0
            var coverFix = 0
            for ((key, book) in picked) {
                when {
                    shelfUrls.contains(book.bookUrl) -> {
                        toProgress.add(book)
                        // 飞牛书架已有这本书但没有封面：把封面补推一次
                        // （/api/m/books 按 bookUrl 合并，只覆盖传上去的字段；带 coverData 时 NAS 落盘）
                        if (needsCoverFix(shelfCovers[book.bookUrl]) && hasCover(book)) {
                            toPush.add(book)
                            coverFix++
                        }
                    }
                    shelfNames.contains(key) -> skipped++
                    else -> {
                        toPush.add(book)
                        toProgress.add(book)
                    }
                }
            }

            // 源站图片多带防盗链，网页端直接引用常是空白：先下载一份 base64 一起推上去
            val coverData = fetchCoverData(toPush)
            var added = 0
            var shelfTotal = shelf.length()
            if (toPush.isNotEmpty()) {
                // 文档 14.5：单批 ≤ 20 本；带 base64 封面时请求体会变大，更该分批
                for (batch in toPush.chunked(PUSH_BATCH)) {
                    val arr = JSONArray()
                    batch.forEach { arr.put(pushJson(it, sourceIndex, coverData[it.bookUrl])) }
                    val payload = JSONObject().apply { put("books", arr) }.toString()
                    val push = request("POST", "$base/api/m/books", token(), payload)
                    if (push.first !in 200..299) throw IllegalStateException("推书失败：${explain(push.second)}")
                    val obj = runCatching { JSONObject(push.second) }.getOrNull()
                    added += obj?.optInt("added") ?: 0
                    shelfTotal = obj?.optInt("total") ?: (shelf.length() + added)
                }
            }

            val items = JSONArray()
            toProgress.forEach { book ->
                items.put(JSONObject().apply {
                    put("bookUrl", book.bookUrl)
                    put("name", book.name)
                    put("author", book.author)
                    put("index", book.durChapterIndex)
                    put("pos", book.durChapterPos)
                    put("title", book.durChapterTitle ?: "")
                })
            }
            var progressUpdated = items.length()
            var refilled = 0
            if (items.length() > 0) {
                val pr = request(
                    "POST",
                    "$base/api/m/progress/batch",
                    token(),
                    JSONObject().apply { put("items", items) }.toString()
                )
                if (pr.first !in 200..299) throw IllegalStateException("回传进度失败：${explain(pr.second)}")
                val obj = runCatching { JSONObject(pr.second) }.getOrNull()
                progressUpdated = obj?.optInt("updated") ?: items.length()
                // 规范 9：item 里没带 name 且书不存在时会在 missing 里返回 bookUrl；这里兜底补推一次
                val missing = obj?.optJSONArray("missing") ?: JSONArray()
                if (missing.length() > 0) {
                    val byUrl = picked.values.associateBy { it.bookUrl }
                    val retry = ArrayList<Book>()
                    for (i in 0 until missing.length()) {
                        val url = missing.optString(i)
                        byUrl[url]?.let { retry.add(it) }
                    }
                    if (retry.isNotEmpty()) {
                        for (batch in retry.chunked(PUSH_BATCH)) {
                            val arr = JSONArray()
                            batch.forEach { arr.put(pushJson(it, sourceIndex, coverData[it.bookUrl])) }
                            val body = JSONObject().apply { put("books", arr) }.toString()
                            val push = request("POST", "$base/api/m/books", token(), body)
                            if (push.first !in 200..299) {
                                throw IllegalStateException("补推飞牛未收下的书失败：${explain(push.second)}")
                            }
                            val pr2 = runCatching { JSONObject(push.second) }.getOrNull()
                            val addNow = pr2?.optInt("added") ?: 0
                            added += addNow
                            shelfTotal += addNow
                            refilled += batch.size
                        }
                    }
                }
            }

            buildString {
                append("全部同步完成：新增 $added 本　更新 $progressUpdated 条进度")
                if (refilled > 0) append("　补推 $refilled 本")
                if (coverFix > 0) append("　补封面 $coverFix 本")
                if (skipped > 0) append("　重名跳过 $skipped 本")
                if (localDup > 0) append("　本机重复 $localDup 本")
                if (badUrl > 0) append("　非详情页跳过 $badUrl 本")
                if (noOrigin > 0) append("　无匹配书源 $noOrigin 本")
                append("\n飞牛书架共 $shelfTotal 本（已发送 ${toProgress.size} 本进度，origin=bookSourceUrl）")
            }
        }.releaseOnFinish().onSuccess { summary ->
            binding.tvStatus.text = summary
            toastOnUi(summary.replace("\n", "　"))
        }.onError {
            val msg = FnReaderRemote.describeError(it)
            binding.tvStatus.text = "全部同步失败：$msg"
            toastOnUi("全部同步失败：$msg")
        }
    }

    /**
     * [LEGACY 死代码，勿接回] 旧版手工上传缓存（文档 §16）：把 book_cache 里已缓存的章节原文原样发给 /api/m/cache。
     * 合并 4.0.15.1 后书源/缓存同步统一走 FnReaderAutoSync.run()（菜单「立即同步」），
     * 本方法与其下的 syncSourcesBoth() 已无任何调用点，保留仅为对照，勿再接回旧契约
     * （syncSourcesBoth 的 deleted 是对象数组，与当前 AutoSync 的字符串数组契约相反）。
     */
    private fun uploadCache() {
        val base = requireServerAndToken() ?: return
        binding.tvStatus.text = "上传缓存中…（扫描本机 book_cache）"
        execute {
            val sourceIndex = buildSourceIndex()
            val books = appDb.bookDao.flowAll().first()
                .filter { it.bookUrl.isNotEmpty() && !it.bookUrl.startsWith("file:") && it.name.isNotBlank() }
            // 缓存书同样把在线封面下载下来，网页端 cache/<书名> 也有封面
            val coverData = fetchCoverData(books)
            var pushed = 0
            var chapterCount = 0
            var imageCount = 0
            var bytes = 0L
            var skipped = 0
            var failed = 0
            val detail = StringBuilder()
            for (book in books) {
                val folder = File(BookHelp.cachePath, book.getFolderName())
                if (!folder.isDirectory) continue
                val files = folder.listFiles { f -> f.isFile && f.name.endsWith(".nb", true) }
                    .orEmpty()
                if (files.isEmpty()) continue
                val payload = cacheJson(book, folder, files, sourceIndex, coverData[book.bookUrl])
                if (payload == null) {
                    skipped++
                    continue
                }
                val encoded = payload.toString()
                if (encoded.length > MAX_CACHE_REQUEST) {
                    skipped++
                    continue
                }
                val r = runCatching {
                    request("POST", "$base/api/m/cache", token(), encoded, readTimeoutMs = 60000)
                }.getOrNull()
                if (r == null || r.first !in 200..299) {
                    failed++
                    continue
                }
                val o = runCatching { JSONObject(r.second) }.getOrNull()
                if (o == null || !o.optBoolean("ok", true)) {
                    failed++
                    continue
                }
                pushed++
                chapterCount += o.optInt("chapters", files.size)
                imageCount += o.optInt("images", 0)
                bytes += o.optLong("bytes", encoded.toByteArray(Charsets.UTF_8).size.toLong())
                if (detail.length < 240) {
                    detail.append(folder.name)
                        .append("　").append(o.optInt("chapters", files.size)).append(" 章\n")
                }
            }
            buildString {
                append("缓存上传完成：上传 $pushed 本　共 $chapterCount 章　图片 $imageCount 张")
                if (skipped > 0) append("　过大跳过 $skipped 本")
                if (failed > 0) append("　失败 $failed 本")
                append("\n飞牛落盘 ${bytes / 1024} KB，网页阅读已改读本地文件")
                if (pushed == 0) append("\n本机还没有已缓存的章节：先在阅读里下载几章再点这里")
                if (detail.isNotEmpty()) append("\n").append(detail.toString().trimEnd())
            }
        }.onSuccess { summary ->
            binding.tvStatus.text = summary
            toastOnUi(summary.lineSequence().first())
        }.onError {
            val msg = FnReaderRemote.describeError(it)
            binding.tvStatus.text = "上传缓存失败：$msg"
            toastOnUi("上传缓存失败：$msg")
        }
    }

    /**
     * ⑧ 传书：把本机一个电子书文件直接推给飞牛（文档 §17）。
     * 上传令牌由 FnReaderRemote 每次现取，面板里不放这个字段——服务端重置过也不影响。
     */
    private fun startUploadEbook(uri: Uri) {
        if (!tryStartAction("正在准备传书")) return
        val base = requireServerAndToken() ?: run { finishAction(); return }
        val tk = token()
        val ctx = requireContext()
        val name = ebookName(uri)
        val size = ebookSize(uri)
        val isNb = name.endsWith(".nb", true)
        binding.tvStatus.text = if (isNb) "本机把 .nb 转 Markdown…$name" else "传书中…$name"
        execute {
            // .nb 由客户端按 FNBK1 流式转成临时 md 文件再传：
            // 原始大小预检 + 解压上限 + 结果直接落盘，不把整本文件攒在堆里。
            var nbChapters = 0
            var nbChars = 0
            val uploadName: String
            val uploadSize: Long
            val open: () -> InputStream
            var mdFile: FnReaderNb.MarkdownFile? = null
            if (isNb) {
                val md = FnReaderNb.toMarkdownFile({
                    ctx.contentResolver.openInputStream(uri)
                        ?: throw FnReaderRemote.RemoteException("读不到这个文件：$name")
                }, size)
                mdFile = md
                nbChapters = md.chapters
                nbChars = md.chars
                val bookName = md.name.ifEmpty { name.substringBeforeLast('.') }.ifEmpty { name }
                uploadName = "$bookName.md"
                uploadSize = md.bytes
                open = { java.io.FileInputStream(md.file) }
            } else {
                uploadName = name
                uploadSize = size
                open = {
                    ctx.contentResolver.openInputStream(uri)
                        ?: throw FnReaderRemote.RemoteException("读不到这个文件：$name")
                }
            }
            val r = try {
                FnReaderRemote.uploadEbook(base, tk, uploadName, uploadSize, open)
            } finally {
                mdFile?.delete()
            }
            val status = r.optString("status")
            val sha = r.optString("sha1")
            val dup = r.optBoolean("duplicate", false)
            buildString {
                if (dup) {
                    append("未重复上传：").append(r.optString("name", uploadName))
                    append("\n服务端已有同名同大小文件，沿用它，网页书架里可以直接读")
                } else {
                    append(if (isNb) "已转 Markdown 上传：" else "已传：")
                        .append(r.optString("name", uploadName))
                    val bytes = r.optLong("size", uploadSize)
                    if (bytes > 0) {
                        append("（")
                            .append(String.format(Locale.US, "%.1f", bytes / 1024.0 / 1024.0))
                            .append(" MB）")
                    }
                    if (isNb) {
                        append("\n.nb 已由客户端解析成 md（")
                            .append(nbChapters).append(" 章 / ").append(nbChars).append(" 字）")
                    }
                    append("\n")
                    when {
                        status == "complete" -> append("飞牛已入库并解析完成，网页书架里可以直接读")
                        sha.isEmpty() -> append("服务端已接收文件，但还没入库（")
                            .append(status.ifEmpty { "discovered" }).append("）：稍等重扫一次")
                        else -> {
                            append("飞牛已入库（").append(status.ifEmpty { "queued" }).append("）")
                            append("，本机「手机解析待命」开着就由手机解析，解析完网页书架就能读")
                        }
                    }
                }
                if (sha.isNotEmpty()) append("\nsha1 ").append(sha)
            }
        }.releaseOnFinish().onSuccess { summary ->
            binding.tvStatus.text = summary
            toastOnUi(summary.lineSequence().first())
        }.onError {
            val msg = FnReaderRemote.describeError(it)
            binding.tvStatus.text = "传书失败：$msg"
            toastOnUi("传书失败：$msg")
        }
    }

    /** 文件选择器给的文件名，取不到就用 URI 末段 */
    private fun ebookName(uri: Uri): String {
        var name: String? = null
        runCatching {
            requireContext().contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0) }
        }
        return name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "ebook"
    }

    /** 文件大小，取不到返回 0（服务端按 chunked 收） */
    private fun ebookSize(uri: Uri): Long {
        var size = 0L
        runCatching {
            requireContext().contentResolver
                .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) size = c.getLong(0) }
        }
        return size
    }

    /** 一本书的 /api/m/cache 载荷：章节原文 + 图片 + 封面（字段见文档 §16.1） */
    private fun cacheJson(
        book: Book,
        folder: File,
        files: Array<out File>,
        index: SourceIndex,
        cover: Pair<String, String>? = null
    ): JSONObject? {
        val chapters = JSONArray()
        for (f in files) {
            val index = f.name.take(5).toIntOrNull() ?: continue
            val raw = runCatching { f.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            chapters.put(JSONObject().apply {
                put("index", index)
                put("title", appDb.bookChapterDao.getChapter(book.bookUrl, index)?.title ?: "")
                put("file", f.name)
                put("raw", raw)
            })
        }
        if (chapters.length() == 0) return null
        val images = JSONArray()
        val imgDir = File(folder, "images")
        if (imgDir.isDirectory) {
            imgDir.listFiles()?.filter { it.isFile && it.length() in 1L..MAX_INLINE_IMAGE }
                ?.forEach { img ->
                    val data = runCatching { img.readBytes() }.getOrNull() ?: return@forEach
                    images.put(JSONObject().apply {
                        put("name", img.name)
                        put("data", Base64.encodeToString(data, Base64.NO_WRAP))
                    })
                }
        }
        val (origin, originName) = index.resolve(book)
        return JSONObject().apply {
            put("layout", "legado")
            put("book", JSONObject().apply {
                put("bookUrl", book.bookUrl)
                put("name", book.name)
                put("author", book.author)
                // origin 仍是书源真实地址；补不上就留空，正文靠 chapters[].raw 也能离线读
                put("origin", origin)
                if (originName.isNotEmpty()) put("originName", originName)
                book.intro?.takeIf { it.isNotEmpty() }?.let { put("intro", it.take(500)) }
                put("durChapterIndex", book.durChapterIndex)
            })
            (cover ?: localCover(book))?.let { (mime, data) ->
                put("coverMime", mime)
                put("coverData", data)
            }
            put("chapters", chapters)
            if (images.length() > 0) put("images", images)
        }
    }

    /**
     * ⑨ 书源双向同步（文档 §17，lastUpdateTime 大的一方生效）。
     *
     * 首次（本地没记过 serverTime）：走一次性接口 POST /api/m/sources 按 bookSourceUrl 合并上传，
     * 只把服务端 serverTime 记成下次的 since。**不能**把「本机全量 + since=0」推给
     * /api/m/sources/sync —— 服务端会把这种全量推送当成整库快照，删掉本机没有的源（实测丢过 258 条）。
     * 之后每次：本地有改动（lastUpdateTime > since）就 POST 增量，服务端更进的版本会进 pull 回来；
     * 本地没改动就只 GET 增量，把服务端新增/修改的源落回本地。
     */
    private fun syncSourcesBoth() {
        val base = requireServerAndToken() ?: return
        binding.tvStatus.text = "书源双向同步中…（读取本地书源）"
        execute {
            val since = getPrefString(KEY_SOURCES_SINCE, "0")?.toLongOrNull() ?: 0L
            val parts = appDb.bookSourceDao.flowAll().first()
            var pushed = 0
            var applied = 0
            var skipped = 0
            var pulled = 0
            var removed = 0
            var total = 0
            var truncated = false
            val first = since <= 0L
            val currentUrls = parts.map { normSourceUrl(it.bookSourceUrl) }.toHashSet()
            var pushedDeleted = 0

            if (first) {
                // 首次：本机上千条源按 URL 合并上传（§17.5 + 13.2），不做整库替换
                val all = ArrayList<BookSource>()
                for (p in parts) {
                    appDb.bookSourceDao.getBookSource(p.bookSourceUrl)?.let { all.add(it) }
                }
                if (all.isNotEmpty()) {
                    val body = JSONArray().also { arr ->
                        all.forEach { arr.put(sourceJson(it)) }
                    }.toString()
                    val r = request("POST", "$base/api/m/sources", token(), body, readTimeoutMs = 180000)
                    if (r.first !in 200..299) throw IllegalStateException(explain(r.second))
                    val obj = JSONObject(r.second)
                    pushed = all.size
                    applied = obj.optInt("added")
                    skipped = obj.optInt("updated")
                    total = obj.optInt("total", total)
                }
                // 只为拿 serverTime 当下次的 since：since=现在，服务端不会回全量
                val stamp = request("GET", "$base/api/m/sources/sync?since=${System.currentTimeMillis()}", token(), null)
                if (stamp.first in 200..299) {
                    val obj = JSONObject(stamp.second)
                    total = obj.optInt("total", total)
                    putPrefString(
                        KEY_SOURCES_SINCE,
                        obj.optLong("serverTime", System.currentTimeMillis()).toString()
                    )
                } else {
                    putPrefString(KEY_SOURCES_SINCE, System.currentTimeMillis().toString())
                }
            } else {
                val changed = ArrayList<BookSource>()
                for (p in parts) {
                    if (p.lastUpdateTime > since) {
                        appDb.bookSourceDao.getBookSource(p.bookSourceUrl)?.let { changed.add(it) }
                    }
                }
                // §17.2：本机删掉的源也要告诉服务端（带 lastUpdateTime），否则下一轮 pull 又把它拉回来
                val goneUrls = readSourceSnapshot().filter { it.isNotEmpty() && it !in currentUrls }
                if (changed.isNotEmpty() || goneUrls.isNotEmpty()) {
                    val payload = JSONObject().apply {
                        put("since", since)
                        put("updated", JSONArray().also { arr ->
                            changed.forEach { arr.put(sourceJson(it)) }
                        })
                        put("deleted", JSONArray().also { arr ->
                            goneUrls.forEach { u ->
                                arr.put(JSONObject().apply {
                                    put("bookSourceUrl", u)
                                    put("lastUpdateTime", System.currentTimeMillis())
                                })
                            }
                        })
                    }.toString()
                    val r = request("POST", "$base/api/m/sources/sync", token(), payload, readTimeoutMs = 180000)
                    if (r.first !in 200..299) throw IllegalStateException(explain(r.second))
                    val obj = JSONObject(r.second)
                    pushed = changed.size
                    pushedDeleted = goneUrls.size
                    applied = obj.optInt("applied")
                    skipped = obj.optInt("skipped")
                    pulled += mergePull(obj.optJSONArray("pull"))
                    removed += applyPullDeleted(obj.optJSONArray("pullDeleted"))
                    total = obj.optInt("total", total)
                    truncated = obj.optBoolean("truncated")
                    putPrefString(
                        KEY_SOURCES_SINCE,
                        obj.optLong("serverTime", System.currentTimeMillis()).toString()
                    )
                } else {
                    val r = request("GET", "$base/api/m/sources/sync?since=$since", token(), null, 120000)
                    if (r.first !in 200..299) throw IllegalStateException(explain(r.second))
                    val obj = JSONObject(r.second)
                    pulled += mergePull(obj.optJSONArray("sources"))
                    total = obj.optInt("total", total)
                    truncated = obj.optBoolean("truncated")
                    putPrefString(
                        KEY_SOURCES_SINCE,
                        obj.optLong("serverTime", System.currentTimeMillis()).toString()
                    )
                }
            }

            // 记下这次本机有的书源地址，下一轮用它识别「本机删掉的源」
            saveSourceSnapshot(currentUrls)

            buildString {
                if (first) {
                    append("书源同步完成（首次接入）：合并上传 $pushed 个（新增 $applied　更新 $skipped）")
                } else {
                    append("书源同步完成：推送 $pushed 个（采纳 $applied　跳过 $skipped）　拉取 $pulled 个")
                }
                if (pushedDeleted > 0) append("　推送删除 $pushedDeleted 个")
                if (removed > 0) append("　服务端删除 $removed 个")
                append("\n飞牛书源 $total 个　本地 ${appDb.bookSourceDao.allCount()} 个")
                if (truncated) append("\n服务端返回被截断，再点一次继续")
            }
        }.onSuccess { summary ->
            binding.tvStatus.text = summary
            toastOnUi(summary.lineSequence().first())
        }.onError {
            val msg = FnReaderRemote.describeError(it)
            binding.tvStatus.text = "书源同步失败：$msg"
            toastOnUi("书源同步失败：$msg")
        }
    }

    /** 把服务端更进的源按 bookSourceUrl 覆盖回本地（§17.1 / §17.2 的 pull），返回写入条数 */
    private suspend fun mergePull(arr: JSONArray?): Int {
        if (arr == null) return 0
        var n = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val src = runCatching { GSON.fromJson(o.toString(), BookSource::class.java) }
                .getOrNull() ?: continue
            if (src.bookSourceUrl.isEmpty()) continue
            appDb.bookSourceDao.insert(src)
            n++
        }
        return n
    }

    /** 服务端删掉的源同步删本地（pullDeleted），返回删除条数 */
    private suspend fun applyPullDeleted(arr: JSONArray?): Int {
        if (arr == null) return 0
        var n = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("bookSourceUrl")
            if (url.isEmpty()) continue
            appDb.bookSourceDao.delete(url)
            n++
        }
        return n
    }

/** 书名归一化：去书名号、空白（含全角）、大小写，用于「重名跳过」判定 */
    private fun normName(name: String): String =
        name.replace("《", "").replace("》", "")
            .replace("\u3000", "")
            .replace(Regex("\\s+"), "")
            .lowercase()

    /**
     * 只有 http(s) 封面飞牛那边能拉到（或至少能当 URL 存着）；
     * 本机生成的封面是图片缓存 / file: 路径，这种要走 base64 上传，不能当 URL 发。
     */
    /** 服务端封面仍是源站外链（不是 /api/covers/ 下的本地副本）就当缺封面，补推一次 */
    private fun needsCoverFix(serverCover: String?): Boolean {
        val cv = serverCover.orEmpty().trim()
        return cv.isEmpty() || !cv.contains("/api/covers/")
    }

    private fun remoteCover(url: String?): String? =
        url?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }

    /** 本机有封面吗（在线 URL 或本地图片文件都算） */
    private fun hasCover(book: Book): Boolean =
        remoteCover(book.coverUrl) != null || localCover(book) != null

    /**
     * 读本机封面文件，返回 mime 与 base64。阅读把封面缓存在应用私有目录，
     * 这里直接读文件；超过上限或读不出来就放弃（服务端单张上限 8 MB）。
     */
    private fun localCover(book: Book): Pair<String, String>? {
        val url = book.coverUrl?.trim().orEmpty()
        if (url.isEmpty() || remoteCover(url) != null || url.startsWith("content://", true)) return null
        val file = File(url.removePrefix("file://"))
        if (!file.isFile || file.length() <= 0 || file.length() > MAX_COVER_BYTES) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val mime = coverMimeOf(bytes) ?: return null
        return mime to Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun coverMimeOf(bytes: ByteArray): String? = when {
        bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "image/png"
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
        bytes.size >= 6 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "image/gif"
        bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        else -> null
    }

    /**
     * 在线封面下载：本机没有封面文件时，把书里的封面地址抓下来转 base64。
     * 源站图片常有防盗链 / 需要 Referer，网页端直接引用会白图，落一份到 NAS 才稳。
     */
    private suspend fun fetchCoverData(books: Collection<Book>): Map<String, Pair<String, String>> =
        coroutineScope {
            val jobs = books.asSequence()
                .filter { remoteCover(it.coverUrl) != null && localCover(it) == null }
                .distinctBy { it.bookUrl }
                .take(MAX_COVER_FETCH)
                .map { book -> book.bookUrl to async(Dispatchers.IO) { downloadCover(book) } }
                .toList()
            val map = HashMap<String, Pair<String, String>>()
            for ((url, job) in jobs) job.await()?.let { map[url] = it }
            map
        }

    private fun downloadCover(book: Book): Pair<String, String>? {
        val url = remoteCover(book.coverUrl) ?: return null
        // 实测有两种站：① 完全不看 Referer（带任何 Referer 反被 403，如 gdbzkz.la）；
        // ② 必须带自己域名的 Referer（如部分 txt 站）。所以先空着试，再退图片域名、书源地址。
        val refs = ArrayList<String>()
        refs.add("")
        val imgHost = hostOfUrl(url)
        if (imgHost != null) refs.add("https://$imgHost/")
        val origin = book.origin.orEmpty().trim()
        if (origin.startsWith("http://", true) || origin.startsWith("https://", true)) {
            refs.add(if (origin.endsWith("/")) origin else "$origin/")
        }
        for (ref in refs.ifEmpty { listOf("") }) {
            val data = fetchCoverBytes(url, ref) ?: continue
            return data
        }
        return null
    }

    /** 抓一张封面图（8 秒超时、上限 MAX_COVER_BYTES），成功返回 mime + base64 */
    private fun fetchCoverBytes(url: String, referer: String): Pair<String, String>? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", COVER_UA)
            conn.setRequestProperty("Accept", "image/*")
            // 不让服务端对图片再压一层（有些站 gzip_static 会把 jpg 预先压成 .gz）
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (referer.isNotEmpty()) conn.setRequestProperty("Referer", referer)
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { ins ->
                val out = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var total = 0L
                while (true) {
                    val n = ins.read(chunk)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_COVER_BYTES) return null
                    out.write(chunk, 0, n)
                }
                out.toByteArray()
            }
            // 真遇到服务端硬把图片 gzip 了（Content-Encoding 写死 / 忽略 identity），这里解一层再判格式
            val raw = if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte())
                gunzip(bytes) else bytes
            if (raw.size < 8 || raw.size > MAX_COVER_BYTES) return null
            val mime = coverMimeOf(raw) ?: return null
            mime to Base64.encodeToString(raw, Base64.NO_WRAP)
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    /** 解 gzip（解压后再卡一次体积上限，防止解压炸弹） */
    private fun gunzip(bytes: ByteArray): ByteArray = runCatching {
        GZIPInputStream(ByteArrayInputStream(bytes)).use { ins ->
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = ins.read(chunk)
                if (n <= 0) break
                total += n
                if (total > MAX_COVER_BYTES) return bytes
                out.write(chunk, 0, n)
            }
            out.toByteArray()
        }
    }.getOrDefault(bytes)

    /**
     * 书源索引：把「bookSourceUrl → (url, 名字)」「host → 同宿主书源」建好后，
     * 推书时用它把 origin 补成书源真实地址（文档 13/14：服务端靠 origin 取目录和正文）。
     */
    private class SourceIndex(
        private val byUrl: Map<String, Pair<String, String>>,
        private val byHost: Map<String, List<Pair<String, String>>>
    ) {
        /** @return origin（真实 bookSourceUrl）与 originName；匹配不到返回空串，绝不写占位名 */
        fun resolve(book: Book): Pair<String, String> {
            val raw = book.origin.orEmpty().trim()
            val name = book.originName.orEmpty().trim()
            val key = normSourceUrl(raw)
            if (!isPlaceholderOrigin(raw) && (byUrl.containsKey(key) || raw.startsWith("http"))) {
                val hit = byUrl[key]
                val realName = hit?.second?.takeIf { !isPlaceholderOrigin(it) }
                    ?: name.takeIf { !isPlaceholderOrigin(it) }
                    ?: ""
                return (hit?.first ?: raw) to realName
            }
            // 规则 2：origin 拿不到时，用 bookUrl 的 host 去书源列表里匹配 bookSourceUrl 的 host
            val host = hostOfUrl(book.bookUrl)
            if (host != null) {
                val list = byHost[host]
                if (!list.isNullOrEmpty()) {
                    val best = list.firstOrNull { it.second == name } ?: list.first()
                    return best
                }
            }
            if (!isPlaceholderOrigin(name)) {
                val hits = byUrl.values.filter { it.second == name }
                if (hits.size == 1) return hits[0]
            }
            return "" to ""
        }
    }

    /** 建书源索引：只用 bookSourcePart 的地址与名称，不逐条查库 */
    private suspend fun buildSourceIndex(): SourceIndex {
        val parts = appDb.bookSourceDao.flowAll().first()
        val byUrl = HashMap<String, Pair<String, String>>()
        val byHost = HashMap<String, MutableList<Pair<String, String>>>()
        for (p in parts) {
            val url = p.bookSourceUrl
            if (url.isBlank()) continue
            val pair = url to p.bookSourceName
            byUrl[normSourceUrl(url)] = pair
            val host = hostOfUrl(url) ?: continue
            byHost.getOrPut(host) { ArrayList() }.add(pair)
        }
        return SourceIndex(byUrl, byHost)
    }

    /** 本机书源地址快照（上次同步成功时记的），用来识别本机删掉的源 */
    private fun readSourceSnapshot(): Set<String> = runCatching {
        val raw = getPrefString(KEY_SOURCES_SNAPSHOT, "").orEmpty()
        if (raw.isEmpty()) emptySet() else {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { normSourceUrl(arr.optString(it)) }.toSet()
        }
    }.getOrDefault(emptySet())

    private fun saveSourceSnapshot(urls: Collection<String>) {
        putPrefString(
            KEY_SOURCES_SNAPSHOT,
            JSONArray().also { arr -> urls.forEach { arr.put(it) } }.toString()
        )
    }

    /** 推给 /api/m/sources 或 /sources/sync 的一个书源：lastUpdateTime 缺失时补当前时间（§17.1） */
    private fun sourceJson(src: BookSource): JSONObject =
        JSONObject(GSON.toJson(src)).apply {
            if (optLong("lastUpdateTime", 0L) <= 0L) {
                put("lastUpdateTime", System.currentTimeMillis())
            }
        }

    /** 推给 /api/m/books 的一本书：origin 必须是书源真实地址（文档 13/14 / 回传规范 §1.3） */
    private fun pushJson(
        book: Book,
        index: SourceIndex,
        cover: Pair<String, String>? = null
    ): JSONObject {
        val (origin, originName) = index.resolve(book)
        return JSONObject().apply {
            put("bookUrl", book.bookUrl)
            put("name", book.name)
            put("author", book.author)
            put("origin", origin)
            if (originName.isNotEmpty()) put("originName", originName)
            remoteCover(book.coverUrl)?.let { put("coverUrl", it) }
            (cover ?: localCover(book))?.let { (mime, data) ->
                put("coverMime", mime)
                put("coverData", data)
            }
            book.intro?.takeIf { it.isNotEmpty() }?.let { put("intro", it.take(500)) }
            if (book.totalChapterNum > 0) put("totalChapterNum", book.totalChapterNum)
            put("index", book.durChapterIndex)
            book.durChapterTitle?.takeIf { it.isNotEmpty() }?.let { put("title", it) }
        }
    }

    private fun openWebShelf() {
        val base = requireServerAndToken(needToken = false) ?: return
        startActivity<WebViewActivity> {
            putExtra("url", base)
            putExtra("title", "FnReader")
        }
    }

    private fun showDocs() {
        val docs = arrayListOf(
            "App 同步接口（sync/sources.json/进度）",
            "APK 接入（书源导入与接口对应）",
            "手机接入 API（/api/m/* 全表）",
            "README（总体说明）"
        )
        val urls = arrayListOf(DOC_SYNC, DOC_APK, DOC_PHONE, DOC_README)
        requireContext().selector(docs) { _, index ->
            openInBrowser(urls[index])
        }
    }

    private fun openInBrowser(url: String) {
        try {
            requireContext().openUrl(Uri.parse(url))
        } catch (e: Exception) {
            toastOnUi("没有可用的浏览器：${e.localizedMessage}")
        }
    }

    // ---------------- 网络请求 ----------------

    /** @return HTTP 状态码 to 响应文本（前 400 字用于提示） */
    private fun request(
        method: String,
        url: String,
        token: String,
        jsonBody: String?,
        readTimeoutMs: Int = 12000
    ): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 6000
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("X-Api-Token", token)
            conn.setRequestProperty("Accept", "application/json")
            if (jsonBody != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                (conn.outputStream as OutputStream).use { out ->
                    out.write(jsonBody.toByteArray(Charsets.UTF_8))
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to body
        } finally {
            conn?.disconnect()
        }
    }

}


// ---------------- 书源地址工具（补 origin 用） ----------------

/** 这些值都不是真实书源地址，一律当「没填」处理 */
private val ORIGIN_PLACEHOLDERS = setOf(
    "", "手机端", "本地", "未知", "导入", "默认", "loc_book", "local", "null", "none"
)

private fun isPlaceholderOrigin(value: String?): Boolean =
    (value ?: "").trim().lowercase() in ORIGIN_PLACEHOLDERS

/** 书源地址归一化：去空白、去尾部斜杠、转小写，用于判断两边是不是同一个源 */
private fun normSourceUrl(url: String?): String =
    (url ?: "").trim().trimEnd('/').lowercase()

/** 取 URL 的 host（去 www.），解析失败返回 null */
private fun hostOfUrl(url: String?): String? {
    val s = (url ?: "").trim()
    if (s.isEmpty()) return null
    val h = runCatching { URI(s).host }.getOrNull() ?: runCatching {
        Regex("https?://([^/:?#]+)").find(s)?.groupValues?.get(1)
    }.getOrNull()
    return h?.lowercase()?.removePrefix("www.")?.takeIf { it.isNotBlank() }
}

/** 搜索页 / 临时跳转不是书籍详情页，推上去服务端取不到目录（文档 13.1） */
private fun looksLikeSearchUrl(url: String): Boolean {
    val s = url.lowercase()
    return s.contains("/search") || s.contains("?q=") || s.contains("&q=") ||
            s.contains("?wd=") || s.contains("?keyword=") || s.contains("?key=") ||
            s.contains("/so/") || s.contains("s?ie=")
}
