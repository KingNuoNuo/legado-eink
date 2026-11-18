package io.legado.app.utils

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.documentfile.provider.DocumentFile
import io.legado.app.constant.AppPattern.archiveFileRegex
import splitties.init.appCtx
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * 压缩包处理（仅 zip / epub）
 *
 * 魔改版移除了 libarchive（省 1.57 MB `.so`），改用 JDK 自带 `java.util.zip`，
 * 因此 rar / 7z / tar 不再支持；`.zip` 与 `.epub`（本质也是 zip）不受影响。
 */
@Suppress("unused", "MemberVisibilityCanBePrivate")
object ArchiveUtils {

    const val TEMP_FOLDER_NAME = "ArchiveTemp"

    // 临时目录 下次启动自动删除
    val TEMP_PATH: String by lazy {
        appCtx.externalCache.getFile(TEMP_FOLDER_NAME).createFolderReplace().absolutePath
    }

    fun deCompress(
        archiveUri: Uri,
        path: String = TEMP_PATH,
        filter: ((String) -> Boolean)? = null
    ): List<File> {
        return deCompress(FileDoc.fromUri(archiveUri, false), path, filter)
    }

    fun deCompress(
        archivePath: String,
        path: String = TEMP_PATH,
        filter: ((String) -> Boolean)? = null
    ): List<File> {
        return deCompress(Uri.parse(archivePath), path, filter)
    }

    fun deCompress(
        archiveFile: File,
        path: String = TEMP_PATH,
        filter: ((String) -> Boolean)? = null
    ): List<File> {
        return deCompress(FileDoc.fromFile(archiveFile), path, filter)
    }

    fun deCompress(
        archiveDoc: DocumentFile,
        path: String = TEMP_PATH,
        filter: ((String) -> Boolean)? = null
    ): List<File> {
        return deCompress(FileDoc.fromDocumentFile(archiveDoc), path, filter)
    }

    fun deCompress(
        archiveFileDoc: FileDoc,
        path: String = TEMP_PATH,
        filter: ((String) -> Boolean)? = null
    ): List<File> {
        if (archiveFileDoc.isDir) throw IllegalArgumentException("Unexpected Folder input")
        val name = archiveFileDoc.name
        checkAchieve(name)
        val workPathFileDoc = getCacheFolderFileDoc(name, path)
        val destDir = File(workPathFileDoc.toString()).apply { mkdirs() }
        val files = arrayListOf<File>()

        archiveFileDoc.openReadPfd().getOrThrow().use { pfd ->
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                unzip(input, destDir, filter, files)
            }
        }

        return files
    }

    private fun unzip(
        input: InputStream,
        destDir: File,
        filter: ((String) -> Boolean)?,
        files: MutableList<File>
    ) {
        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val entryName = entry.name
                if (entryName.isNullOrBlank()) continue
                val entryFile = File(destDir, entryName)
                if (!entryFile.canonicalPath.startsWith(destDir.canonicalPath)) {
                    throw SecurityException("压缩文件只能解压到指定路径")
                }
                if (entry.isDirectory) {
                    entryFile.mkdirs()
                    continue
                }
                if (filter != null && !filter.invoke(entryName)) continue
                entryFile.parentFile?.mkdirs()
                entryFile.outputStream().use { out ->
                    zis.copyTo(out)
                }
                files.add(entryFile)
            }
        }
    }

    /* 遍历目录获取文件名 */
    fun getArchiveFilesName(fileUri: Uri, filter: ((String) -> Boolean)? = null): List<String> =
        getArchiveFilesName(FileDoc.fromUri(fileUri, false), filter)

    fun getArchiveFilesName(
        fileDoc: FileDoc,
        filter: ((String) -> Boolean)? = null
    ): List<String> {
        val name = fileDoc.name
        checkAchieve(name)
        val fileNames = mutableListOf<String>()
        return try {
            fileDoc.openReadPfd().getOrThrow().use { pfd ->
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    ZipInputStream(input).use { zis ->
                        while (true) {
                            val entry = zis.nextEntry ?: break
                            if (entry.isDirectory) continue
                            val entryName = entry.name ?: continue
                            if (filter == null || filter.invoke(entryName)) {
                                fileNames.add(entryName)
                            }
                        }
                    }
                }
            }
            fileNames
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun isArchive(name: String): Boolean {
        return archiveFileRegex.matches(name)
    }

    private fun checkAchieve(name: String) {
        if (!isArchive(name))
            throw IllegalArgumentException("Unexpected file suffix: Only zip accepted")
    }

    private fun getCacheFolderFileDoc(
        archiveName: String,
        workPath: String
    ): FileDoc {
        return FileDoc.fromUri(Uri.parse(workPath), true)
            .createFolderIfNotExist(MD5Utils.md5Encode16(archiveName))
    }
}
