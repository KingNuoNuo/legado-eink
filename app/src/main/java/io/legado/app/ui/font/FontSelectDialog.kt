package io.legado.app.ui.font

import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.AppLog
import io.legado.app.databinding.DialogFontSelectBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.storage.StorageDirs
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.permission.Permissions
import io.legado.app.lib.permission.PermissionsCompat
import io.legado.app.ui.file.DirPickDialog
import io.legado.app.ui.widget.eink.applyEinkDWindow
import io.legado.app.utils.FileDoc
import io.legado.app.utils.FileUtils
import io.legado.app.utils.applyTint
import io.legado.app.utils.cnCompare
import io.legado.app.utils.externalFiles
import io.legado.app.utils.list
import io.legado.app.utils.listFileDocs
import io.legado.app.utils.setLayout
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.launch
import java.io.File

/**
 * 字体选择对话框
 *
 * 字体目录不写死：各手机本地目录不一样，改成应用内自己列目录、用户自己挑
 * （[DirPickDialog]），选择结果存 AppConfig.fontFolder，Web 传字体也写到同一目录。
 */
class FontSelectDialog : BaseDialogFragment(R.layout.dialog_font_select),
    Toolbar.OnMenuItemClickListener,
    FontAdapter.CallBack {
    private val fontRegex = Regex("(?i).*\\.[ot]tf")
    private val binding by viewBinding(DialogFontSelectBinding::bind)
    private val adapter by lazy {
        val curFontPath = callBack?.curFontPath ?: ""
        FontAdapter(requireContext(), curFontPath, this)
    }

    override fun onStart() {
        super.onStart()
        applyEinkDWindow()
        dialog?.window?.setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(0.9f, 0.9f)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        binding.toolBar.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        binding.toolBar.setTitle(R.string.select_font)
        binding.toolBar.inflateMenu(R.menu.font_select)
        binding.toolBar.menu.applyTint(requireContext())
        binding.toolBar.setOnMenuItemClickListener(this)
        binding.recyclerView.layoutManager = LinearLayoutManager(context)
        binding.recyclerView.adapter = adapter

        val dir = StorageDirs.fromPreference(requireContext(), AppConfig.fontFolder)
        if (dir != null && dir.isDirectory && dir.canRead()) {
            loadFontFilesByPermission(dir.absolutePath)
        } else {
            openFolder()
        }
    }

    override fun onMenuItemClick(item: MenuItem?): Boolean {
        when (item?.itemId) {
            R.id.menu_default -> {
                val requireContext = requireContext()
                alert(titleResource = R.string.system_typeface) {
                    items(
                        requireContext.resources.getStringArray(R.array.system_typefaces).toList()
                    ) { _, i ->
                        AppConfig.systemTypefaces = i
                        onDefaultFontChange()
                        dismissAllowingStateLoss()
                    }
                }
            }
            R.id.menu_other -> {
                openFolder()
            }
        }
        return true
    }

    /** 应用内目录选择：列出本机真实目录，由用户自己挑字体目录 */
    private fun openFolder() {
        lifecycleScope.launch(Main) {
            val ctx = context ?: return@launch
            val start = StorageDirs.fromPreference(ctx, AppConfig.fontFolder)
                ?: StorageDirs.defaultRoot(ctx)
            DirPickDialog.show(ctx, start, "选择字体目录") { dir ->
                AppConfig.fontFolder = dir.absolutePath
                loadFontFilesByPermission(dir.absolutePath)
            }
        }
    }

    private fun getLocalFonts(): ArrayList<FileDoc> {
        val result = ArrayList<FileDoc>()
        // 1) 应用私有 font 目录（旧版传书落盘位置，保留兼容）
        runCatching {
            val privatePath = FileUtils.getPath(requireContext().externalFiles, "font")
            result.addAll(File(privatePath).listFileDocs { it.name.matches(fontRegex) })
        }
        // 2) 用户自己选的字体目录（文件管理里「设为本机字体目录」也写这个偏好）
        runCatching {
            val picked = StorageDirs.fromPreference(requireContext(), AppConfig.fontFolder)
                ?: File(StorageDirs.defaultRoot(requireContext()), "fonts")
            if (picked.exists()) {
                result.addAll(picked.listFileDocs { it.name.matches(fontRegex) })
            }
        }
        return ArrayList(result.distinctBy { it.name })
    }

    private fun loadFontFilesByPermission(path: String) {
        PermissionsCompat.Builder()
            .addPermissions(*Permissions.Group.STORAGE)
            .rationale(R.string.tip_perm_request_storage)
            .onGranted {
                loadFontFiles(
                    FileDoc.fromFile(File(path))
                )
            }
            .request()
    }

    private fun loadFontFiles(fileDoc: FileDoc) {
        execute {
            val fontItems = fileDoc.list {
                it.name.matches(fontRegex)
            } ?: ArrayList()
            mergeFontItems(fontItems, getLocalFonts())
        }.onSuccess {
            adapter.setItems(it)
        }.onError {
            AppLog.put("加载字体文件失败\n${it.localizedMessage}", it)
            toastOnUi("getFontFiles:${it.localizedMessage}")
        }
    }

    private fun mergeFontItems(
        items1: ArrayList<FileDoc>,
        items2: ArrayList<FileDoc>
    ): List<FileDoc> {
        val items = ArrayList(items1)
        items2.forEach { item2 ->
            var isInFirst = false
            items1.forEach for1@{ item1 ->
                if (item2.name == item1.name) {
                    isInFirst = true
                    return@for1
                }
            }
            if (!isInFirst) {
                items.add(item2)
            }
        }
        return items.sortedWith { o1, o2 ->
            o1.name.cnCompare(o2.name)
        }
    }

    override fun onFontSelect(docItem: FileDoc) {
        execute {
            callBack?.selectFont(docItem.toString())
        }.onSuccess {
            dismissAllowingStateLoss()
        }
    }

    private fun onDefaultFontChange() {
        callBack?.selectFont("")
    }

    private val callBack: CallBack?
        get() = (parentFragment as? CallBack) ?: (activity as? CallBack)

    interface CallBack {
        fun selectFont(path: String)
        val curFontPath: String
    }
}
