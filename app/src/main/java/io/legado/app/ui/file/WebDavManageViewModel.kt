package io.legado.app.ui.file

import android.app.Application
import androidx.lifecycle.MutableLiveData
import io.legado.app.base.BaseViewModel
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.webdav.Authorization
import io.legado.app.lib.webdav.WebDav
import io.legado.app.lib.webdav.WebDavFile
import io.legado.app.utils.getPrefString
import io.legado.app.utils.toastOnUi

/**
 * WebDAV 文件管理 ViewModel（独立于本地 ViewModel，避免互相污染）。
 *
 * 配置直接复用「备份与服务」里的 WebDAV 设置（SharedPreferences：web_dav_url / web_dav_account / web_dav_password / webDavDir），不再单独配置。
 * 文件树用 WebDavFile.path（完整 URL）作为 id。
 */
class WebDavManageViewModel(application: Application) : BaseViewModel(application) {

    /** 粘贴进度；null 表示不在进行中 */
    val pasteProgress = MutableLiveData<FileClipboard.Progress?>()

    val filesLiveData = MutableLiveData<List<WebDavFile>>()

    /** 当前目录（null 表示根） */
    var currentDir: WebDavFile? = null
    /** 目录栈，root 为 null */
    val dirStack = mutableListOf<WebDavFile?>()

    val canGoUp: Boolean get() = dirStack.isNotEmpty()

    // 多选 / 剪贴板（与本地版同构）
    val multiSelect = MutableLiveData<Boolean>().apply { value = false }
    val selected = linkedSetOf<WebDavFile>()
    val selectionChanged = MutableLiveData<Int>()
    enum class ClipMode { COPY, MOVE }
    var clipMode: ClipMode? = null
    var clipFiles: List<WebDavFile> = emptyList()
    val clipboardChanged = MutableLiveData<Int>()

    /** WebDAV 根 URL：与 AppWebDav 的拼接规则一致（web_dav_url + webDavDir/） */
    private val rootUrl: String
        get() {
            var url = context.getPrefString(PreferKey.webDavUrl)?.trim().takeUnless { it.isNullOrEmpty() }
                ?: "https://dav.jianguoyun.com/dav/"
            if (!url.endsWith("/")) url = "$url/"
            val dir = AppConfig.webDavDir?.trim()
            if (!dir.isNullOrEmpty()) url = "$url$dir/"
            return url
        }

    /** 是否已配置（账号密码非空） */
    val isConfigured: Boolean
        get() = !context.getPrefString(PreferKey.webDavAccount).isNullOrBlank() &&
                !context.getPrefString(PreferKey.webDavPassword).isNullOrBlank()

    /** 复用备份与服务的账号密码构造授权 */
    private fun auth(): Authorization? {
        val account = context.getPrefString(PreferKey.webDavAccount)
        val password = context.getPrefString(PreferKey.webDavPassword)
        if (account.isNullOrBlank() || password.isNullOrBlank()) return null
        return runCatching { Authorization(account, password) }.getOrNull()
    }

    fun upFiles(dir: WebDavFile? = currentDir) {
        val a = auth()
        if (a == null) {
            filesLiveData.postValue(emptyList())
            return
        }
        val url = dir?.path ?: rootUrl
        if (url.isNullOrBlank()) {
            filesLiveData.postValue(emptyList())
            return
        }
        execute {
            WebDav(url, a).listFiles().sortedWith(compareBy({ !it.isDir }, { it.displayName }))
        }.onStart {
            filesLiveData.postValue(emptyList())
        }.onSuccess {
            android.util.Log.e("WebDavManage", "listFiles url=$url count=${it?.size ?: 0}")
            filesLiveData.postValue(it ?: emptyList())
        }.onError {
            android.util.Log.e("WebDavManage", "load failed url=$url : ${it.javaClass.name}: ${it.message}")
            it.printStackTrace()
            context.toastOnUi("WebDAV 加载失败：${it.localizedMessage}")
            filesLiveData.postValue(emptyList())
        }
    }

    fun enterDir(file: WebDavFile) {
        currentDir = file
        dirStack.add(file)
        exitMultiSelect()
        upFiles(file)
    }

    fun gotoUp() {
        if (dirStack.isEmpty()) return
        dirStack.removeAt(dirStack.lastIndex)
        currentDir = dirStack.lastOrNull()
        exitMultiSelect()
        upFiles(currentDir)
    }

    fun gotoRoot() {
        dirStack.clear()
        currentDir = null
        exitMultiSelect()
        upFiles(null)
    }

    // ---- 多选 ----
    fun enterMultiSelect(first: WebDavFile) {
        multiSelect.value = true
        selected.clear()
        selected.add(first)
        selectionChanged.value = 1
    }

    fun exitMultiSelect() {
        multiSelect.value = false
        selected.clear()
        selectionChanged.value = 0
    }

    fun toggleSelect(f: WebDavFile) {
        if (f in selected) selected.remove(f) else selected.add(f)
        selectionChanged.value = selected.size
    }

    fun selectAll(files: List<WebDavFile>) {
        files.forEach { selected.add(it) }
        selectionChanged.value = selected.size
    }

    fun invertSelect(files: List<WebDavFile>) {
        files.forEach { if (it in selected) selected.remove(it) else selected.add(it) }
        selectionChanged.value = selected.size
    }

    fun setClipboard(files: List<WebDavFile>, mode: ClipMode) {
        clipFiles = files
        clipMode = mode
        clipboardChanged.value = files.size
        FileClipboard.set(
            files.map {
                FileClipboard.Entry(
                    source = FileClipboard.Source.WEBDAV,
                    name = it.displayName,
                    isDir = it.isDir,
                    webDavFile = it
                )
            },
            if (mode == ClipMode.COPY) FileClipboard.Mode.COPY else FileClipboard.Mode.MOVE,
            webDavAuth = auth()
        )
        exitMultiSelect()
    }

    fun clearClipboard() {
        clipFiles = emptyList()
        clipMode = null
        clipboardChanged.value = 0
        FileClipboard.clear()
    }

    /** 拼接目标 URL */
    private fun childUrl(parent: WebDavFile?, name: String): String {
        val base = (parent?.path ?: rootUrl).trimEnd('/')
        return "$base/$name"
    }

    fun paste(onDone: (Int, Int) -> Unit) {
        val a = auth() ?: return
        val targetUrl = (currentDir?.path ?: rootUrl).trimEnd('/')
        if (targetUrl.isBlank()) return
        pasteProgress.postValue(FileClipboard.Progress(0, FileClipboard.entries.size, ""))
        execute {
            FileClipboard.pasteToWebDav(targetUrl, a) { p -> pasteProgress.postValue(p) }
        }.onSuccess { (ok, fail) ->
            if (FileClipboard.mode == FileClipboard.Mode.MOVE) clearClipboard()
            pasteProgress.postValue(null)
            upFiles()
            onDone(ok, fail)
        }.onError {
            pasteProgress.postValue(null)
            context.toastOnUi("粘贴失败：${it.localizedMessage}")
        }
    }

    fun mkdir(name: String, onDone: (Boolean) -> Unit) {
        val a = auth() ?: return onDone(false)
        execute {
            if (name.isBlank()) return@execute false
            val target = childUrl(currentDir, name)
            WebDav(target, a).makeAsDir()
        }.onSuccess {
            upFiles()
            onDone(it)
        }.onError { onDone(false) }
    }

    fun rename(file: WebDavFile, newName: String, onDone: (Boolean) -> Unit) {
        val a = auth() ?: return onDone(false)
        execute {
            if (newName.isBlank()) return@execute false
            val target = childUrl(currentDir, newName)
            WebDav(file.path, a).moveTo(target)
        }.onSuccess {
            upFiles()
            onDone(it)
        }.onError { onDone(false) }
    }

    fun delete(files: List<WebDavFile>, onDone: (Int) -> Unit) {
        val a = auth() ?: return onDone(0)
        execute {
            var n = 0
            files.forEach { if (runCatching { WebDav(it.path, a).delete() }.getOrDefault(false)) n++ }
            n
        }.onSuccess {
            exitMultiSelect()
            upFiles()
            onDone(it)
        }.onError { onDone(0) }
    }
}
