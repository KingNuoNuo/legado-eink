package io.legado.app.ui.file

import android.app.Application
import android.os.Environment
import androidx.lifecycle.MutableLiveData
import io.legado.app.base.BaseViewModel
import io.legado.app.utils.toastOnUi
import java.io.File

class FileManageViewModel(application: Application) : BaseViewModel(application) {

    /** 粘贴进度；null 表示不在进行中 */
    val pasteProgress = MutableLiveData<FileClipboard.Progress?>()

    /** 文件系统根 */
    val fsRoot: File = File(File.separator)

    /**
     * 默认打开位置：内部存储根（原实现是应用私有目录，导致只能看到应用目录）。
     */
    val rootDoc: File = Environment.getExternalStorageDirectory() ?: fsRoot

    /** 从 fsRoot 之下到当前目录的路径链（不含根，根由面包屑 header 表示） */
    var subDocs = mutableListOf<File>()

    val filesLiveData = MutableLiveData<List<File>>()

    /** 当前目录；路径链为空时即文件系统根 */
    val lastDir: File get() = subDocs.lastOrNull() ?: fsRoot

    val canGoUp: Boolean get() = subDocs.isNotEmpty()

    // ---- 多选态 ----
    /** 是否处于多选模式 */
    val multiSelect = MutableLiveData<Boolean>().apply { value = false }
    /** 已选中文件的有序集合 */
    val selected = linkedSetOf<File>()
    /** 选中变化通知（携带数量，供 UI 更新标题与按钮可用态） */
    val selectionChanged = MutableLiveData<Int>()

    // ---- 剪贴板 ----
    enum class ClipMode { COPY, MOVE }
    var clipMode: ClipMode? = null
    var clipFiles: List<File> = emptyList()
    /** 剪贴板变化通知：null 表示清空 */
    val clipboardChanged = MutableLiveData<Int>()

    fun initPathChain(dir: File) {
        subDocs.clear()
        val chain = generateSequence(dir) { it.parentFile }
            .takeWhile { it != fsRoot }
            .toList()
            .asReversed()
        subDocs.addAll(chain)
    }

    fun upFiles(parentFile: File?) {
        execute {
            parentFile ?: return@execute emptyList()
            val list = arrayListOf<File>()
            // 只要还有上级就给出「..」行，允许一路上溯到文件系统根
            if (parentFile.parentFile != null) {
                list.add(parentFile)
            }
            parentFile.listFiles()?.sortedWith(
                compareBy({ it.isFile }, { it.name })
            )?.let { list.addAll(it) }
            list
        }.onStart {
            filesLiveData.postValue(emptyList())
        }.onSuccess {
            filesLiveData.postValue(it ?: emptyList())
        }.onError {
            context.toastOnUi(it.localizedMessage)
        }
    }

    fun refresh() = upFiles(lastDir)

    // ---- 多选操作 ----
    fun enterMultiSelect(first: File) {
        multiSelect.value = true
        selected.clear()
        selected.add(first)
        selectionChanged.value = selected.size
    }

    fun exitMultiSelect() {
        multiSelect.value = false
        selected.clear()
        selectionChanged.value = 0
    }

    fun toggleSelect(file: File) {
        if (file in selected) selected.remove(file) else selected.add(file)
        selectionChanged.value = selected.size
    }

    fun selectAll(files: List<File>) {
        files.filter { it.parentFile != null && it.name != ".." }.forEach { selected.add(it) }
        selectionChanged.value = selected.size
    }

    fun invertSelect(files: List<File>) {
        files.filter { it.parentFile != null && it.name != ".." }.forEach {
            if (it in selected) selected.remove(it) else selected.add(it)
        }
        selectionChanged.value = selected.size
    }

    fun setClipboard(files: List<File>, mode: ClipMode) {
        clipFiles = files
        clipMode = mode
        clipboardChanged.value = files.size
        // 写入全局剪贴板，供切到 WebDAV Tab 后跨源粘贴
        FileClipboard.set(
            files.map {
                FileClipboard.Entry(
                    source = FileClipboard.Source.LOCAL,
                    name = it.name,
                    isDir = it.isDirectory,
                    localFile = it
                )
            },
            if (mode == ClipMode.COPY) FileClipboard.Mode.COPY else FileClipboard.Mode.MOVE
        )
        exitMultiSelect()
    }

    fun clearClipboard() {
        clipFiles = emptyList()
        clipMode = null
        clipboardChanged.value = 0
        FileClipboard.clear()
    }

    /**
     * 粘贴到当前目录。
     * @param onConflict 冲突时回调，返回 true=覆盖，false=跳过（简化版：一律自动重命名避免覆盖）
     */
    fun paste(targetDir: File, onDone: (Int, Int) -> Unit) {
        if (FileClipboard.isEmpty) {
            // 兼容：若全局为空但本地 VM 有旧数据（理论上不会发生）
            if (clipFiles.isEmpty()) return
            setClipboard(clipFiles, clipMode ?: ClipMode.COPY)
        }
        pasteProgress.postValue(FileClipboard.Progress(0, FileClipboard.entries.size, ""))
        execute {
            FileClipboard.pasteToLocal(targetDir) { p -> pasteProgress.postValue(p) }
        }.onSuccess { (ok, fail) ->
            if (FileClipboard.mode == FileClipboard.Mode.MOVE) clearClipboard()
            pasteProgress.postValue(null)
            refresh()
            onDone(ok, fail)
        }.onError {
            pasteProgress.postValue(null)
            context.toastOnUi(it.localizedMessage)
        }
    }

    /** 目标存在同名时自动加 (1)(2)… */
    private fun uniqueTarget(src: File, dir: File): File {
        var target = File(dir, src.name)
        if (!target.exists()) return target
        val name = src.name.substringBeforeLast('.', src.name)
        val ext = src.name.substringAfterLast('.', "")
        var i = 1
        while (target.exists()) {
            val newName = if (ext.isEmpty() || name == src.name) {
                "${src.name} ($i)"
            } else {
                "$name ($i).$ext"
            }
            target = File(dir, newName)
            i++
        }
        return target
    }

    private fun copyRecursively(src: File, dest: File) {
        if (src.isDirectory) {
            dest.mkdirs()
            src.listFiles()?.forEach { copyRecursively(it, File(dest, it.name)) }
        } else {
            src.copyTo(dest, overwrite = true)
        }
    }

    fun rename(file: File, newName: String, onDone: (Boolean) -> Unit) {
        execute {
            if (newName.isBlank()) return@execute false
            val dest = File(file.parentFile, newName)
            if (dest.exists()) return@execute false
            file.renameTo(dest)
        }.onSuccess {
            refresh()
            onDone(it)
        }.onError {
            context.toastOnUi(it.localizedMessage)
            onDone(false)
        }
    }

    fun mkdir(name: String, onDone: (Boolean) -> Unit) {
        execute {
            if (name.isBlank()) return@execute false
            File(lastDir, name).mkdirs()
        }.onSuccess {
            refresh()
            onDone(it)
        }.onError {
            onDone(false)
        }
    }

    fun deleteFiles(files: List<File>, onDone: (Int) -> Unit) {
        execute {
            var n = 0
            files.forEach { if (it.deleteRecursively()) n++ }
            n
        }.onSuccess {
            exitMultiSelect()
            refresh()
            onDone(it)
        }.onError {
            context.toastOnUi(it.localizedMessage)
        }
    }

    fun delFile(file: File) = deleteFiles(listOf(file)) { }
}
