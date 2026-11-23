package io.legado.app.ui.file

import android.app.Application
import android.os.Environment
import androidx.lifecycle.MutableLiveData
import io.legado.app.base.BaseViewModel
import io.legado.app.utils.toastOnUi
import java.io.File

class FileManageViewModel(application: Application) : BaseViewModel(application) {

    /** 文件系统根 */
    val fsRoot: File = File(File.separator)

    /**
     * 默认打开位置：内部存储根。
     *
     * 原实现是 getExternalFilesDir(null)?.parentFile（应用私有目录），
     * 导致文件管理只能看到 /storage/emulated/0/Android/data/包名，
     * 既看不到用户文件也无法上溯。这里改为内部存储根，
     * 并允许通过「..」一路返回到文件系统根。
     */
    val rootDoc: File = Environment.getExternalStorageDirectory() ?: fsRoot

    /** 从 fsRoot 之下到当前目录的路径链（不含 fsRoot 本身，根由面包屑 header 表示） */
    var subDocs = mutableListOf<File>()

    val filesLiveData = MutableLiveData<List<File>>()

    /** 当前目录；路径链为空时即文件系统根 */
    val lastDir: File get() = subDocs.lastOrNull() ?: fsRoot

    /** 当前目录是否还能往上返回 */
    val canGoUp: Boolean get() = subDocs.isNotEmpty()

    /** 把路径链初始化为 dir 的各级父目录（不含根） */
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
            // 只要还有上级就给出「..」行，允许上溯到文件系统根。
            // 约定：列表首个元素是 parentFile 自身，代表「..」。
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

    fun delFile(file: File) {
        execute {
            file.delete()
        }.onSuccess {
            upFiles(lastDir)
        }.onError {
            context.toastOnUi(it.localizedMessage)
        }
    }

}
