package io.legado.app.ui.file

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.databinding.ActivityWebdavFileManageBinding
import io.legado.app.databinding.ItemWebdavFileBinding
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.webdav.WebDavFile
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.today.EinkRefresh
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.ui.file.utils.FilePickerIcon
import io.legado.app.utils.ConvertUtils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding

class WebDavFileManageActivity :
    VMBaseActivity<ActivityWebdavFileManageBinding, WebDavManageViewModel>() {

    override val binding by viewBinding(ActivityWebdavFileManageBinding::inflate)
    override val viewModel by viewModels<WebDavManageViewModel>()
    private val fileAdapter by lazy { WebDavFileAdapter() }
    /** 当前列表数据（RecyclerAdapter.items 是 private，自己维护一份供全选/反选用） */
    private val currentFiles = mutableListOf<WebDavFile>()

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        initView()
        initActions()
        // 直接使用「备份与服务」里的 WebDAV 配置（SharedPreferences）
        if (viewModel.isConfigured) {
            viewModel.upFiles(null)
        } else {
            binding.llSetup.visibility = View.VISIBLE
            binding.tvSetupHint.text = "请先在「备份与服务」中配置 WebDAV"
            // 首次进入未配置时弹一次引导框（SP 标记，之后只保留静态提示）
            if (!getPrefBoolean(KEY_WEBDAV_HINT_SHOWN)) {
                putPrefBoolean(KEY_WEBDAV_HINT_SHOWN, true)
                showConfigGuideDialog()
            }
        }
    }

    /** 首次进入的 WebDAV 配置引导弹窗（只弹一次） */
    private fun showConfigGuideDialog() {
        AlertDialog.Builder(this)
            .setTitle("WebDAV 尚未配置")
            .setMessage("请先在「备份与服务」中设置 WebDAV 服务器地址、账号和密码，然后回到这里即可浏览文件。")
            .setNegativeButton("以后再说", null)
            .setPositiveButton("去配置") { _, _ -> openBackupConfig() }
            .show()
    }

    companion object {
        private const val KEY_WEBDAV_HINT_SHOWN = "webdavManageHintShown"
    }

    private fun initView() {
        binding.tabLocal.setOnClickListener { finish() }
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.addItemDecoration(VerticalDivider(this))
        binding.recyclerView.adapter = fileAdapter
        binding.btnUp.setOnClickListener { viewModel.gotoUp() }
        onBackPressedDispatcher.addCallback(this) {
            when {
                viewModel.clipFiles.isNotEmpty() -> viewModel.clearClipboard()
                viewModel.multiSelect.value == true -> viewModel.exitMultiSelect()
                viewModel.canGoUp -> viewModel.gotoUp()
                else -> finish()
            }
        }
    }

    private fun initActions() {
        binding.btnCopy.setOnClickListener {
            if (viewModel.selected.isNotEmpty()) {
                viewModel.setClipboard(viewModel.selected.toList(), WebDavManageViewModel.ClipMode.COPY)
                toast("已复制 ${viewModel.clipFiles.size} 项")
            }
        }
        binding.btnCut.setOnClickListener {
            if (viewModel.selected.isNotEmpty()) {
                viewModel.setClipboard(viewModel.selected.toList(), WebDavManageViewModel.ClipMode.MOVE)
                toast("已剪切 ${viewModel.clipFiles.size} 项")
            }
        }
        binding.btnRename.setOnClickListener {
            val one = viewModel.selected.singleOrNull()
            if (one != null) showNameDialog("重命名", one.displayName) { name ->
                viewModel.rename(one, name) { ok -> if (!ok) toast("重命名失败") }
            } else toast("重命名仅支持选中一项")
        }
        binding.btnDeleteSel.setOnClickListener {
            val files = viewModel.selected.toList()
            if (files.isEmpty()) return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle("删除")
                .setMessage("删除 ${files.size} 项？此操作不可恢复")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除") { _, _ ->
                    viewModel.delete(files) { n ->
                        if (n == files.size) toast("已删除 $n 项")
                        else toast("删除 ${files.size} 项：成功 $n，失败 ${files.size - n}（文件可能被服务器锁定）")
                    }
                }.show()
        }
        binding.btnMore.setOnClickListener { showMoreMenu() }
        binding.btnPaste.setOnClickListener {
            viewModel.paste { ok, fail ->
                if (fail == 0) toast("粘贴完成：成功 $ok 项")
                else toast("粘贴：成功 $ok，失败 $fail（目标可能被服务器锁定，稍后重试）")
            }
        }
        binding.btnClearClipboard.setOnClickListener { viewModel.clearClipboard() }
        binding.btnSetup.setOnClickListener { openBackupConfig() }

        viewModel.multiSelect.observe(this) { multi ->
            binding.llActions.visibility = if (multi) View.VISIBLE else View.GONE
            binding.titleBar.title = if (multi) "已选 ${viewModel.selected.size} 项" else "WebDAV 文件"
            fileAdapter.notifyDataSetChanged()
        }
        viewModel.selectionChanged.observe(this) { n ->
            binding.titleBar.title = "已选 $n 项"
            fileAdapter.notifyDataSetChanged()
        }
        viewModel.clipboardChanged.observe(this) { n ->
            binding.llClipboard.visibility = if (n > 0) View.VISIBLE else View.GONE
            if (n > 0) {
                val mode = if (viewModel.clipMode == WebDavManageViewModel.ClipMode.MOVE) "移动" else "复制"
                binding.tvClipboardInfo.text = "剪贴板：$n 项（$mode）"
            }
        }
        val barWidthPx = 80.dpToPx()
        viewModel.pasteProgress.observe(this) { p ->
            val verb = if (viewModel.clipMode == WebDavManageViewModel.ClipMode.MOVE) "移动" else "复制"
            renderProgress(binding.llProgress, binding.tvProgressText, binding.progressBar, barWidthPx, p, verb)
        }
    }

    override fun observeLiveBus() {
        viewModel.filesLiveData.observe(this) { list ->
            binding.llSetup.visibility = View.GONE
            binding.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            currentFiles.clear()
            currentFiles.addAll(list)
            fileAdapter.setItems(list)
            binding.tvPath.text = viewModel.currentDir?.displayName ?: "/"
        }
    }

    private fun showMoreMenu() {
        val menu = arrayOf("新建文件夹", "刷新", "全选", "反选", "退出多选", "服务器设置")
        AlertDialog.Builder(this)
            .setTitle("更多操作")
            .setItems(menu) { _, which ->
                when (which) {
                    0 -> showNameDialog("新建文件夹", "") { name ->
                        viewModel.mkdir(name) { ok -> if (!ok) toast("创建失败") }
                    }
                    1 -> viewModel.upFiles()
                    2 -> viewModel.selectAll(currentFiles)
                    3 -> viewModel.invertSelect(currentFiles)
                    4 -> viewModel.exitMultiSelect()
                    5 -> openBackupConfig()
                }
            }.show()
    }

    /** 跳转到「备份与服务」里的 WebDAV 配置（应用内统一入口） */
    private fun openBackupConfig() {
        startActivity(
            Intent(this, ConfigActivity::class.java)
                .putExtra("configTag", ConfigTag.BACKUP_CONFIG)
        )
        overridePendingTransition(0, 0)
    }

    private fun showNameDialog(title: String, initial: String, onOk: (String) -> Unit) {
        val et = EditText(this).apply {
            setText(initial)
            setSelection(text.length)
            setTextColor(primaryTextColor)
            textSize = 16f
        }
        val pad = 20.dpToPx()
        et.setPadding(pad, pad / 2, pad, pad / 2)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(et)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ -> onOk(et.text.toString().trim()) }
            .show()
    }

    private fun toast(msg: String) = application.toastOnUi(msg)

    inner class WebDavFileAdapter :
        RecyclerAdapter<WebDavFile, ItemWebdavFileBinding>(this@WebDavFileManageActivity) {
        private val folderIcon = ConvertUtils.toDrawable(FilePickerIcon.getFolder())!!
        private val fileIcon = ConvertUtils.toDrawable(FilePickerIcon.getFile())!!

        override fun getViewBinding(parent: ViewGroup): ItemWebdavFileBinding =
            ItemWebdavFileBinding.inflate(layoutInflater, parent, false)

        override fun registerListener(holder: ItemViewHolder, binding: ItemWebdavFileBinding) {
            binding.root.setOnClickListener {
                val item = getItemByLayoutPosition(holder.layoutPosition) ?: return@setOnClickListener
                if (viewModel.multiSelect.value == true) {
                    viewModel.toggleSelect(item)
                    EinkRefresh.partial(binding.root)
                    return@setOnClickListener
                }
                if (item.isDir) viewModel.enterDir(item)
                else toast("文件预览暂不支持：${item.displayName}")
            }
            binding.root.setOnLongClickListener { view ->
                val item = getItemByLayoutPosition(holder.layoutPosition)
                if (item != null) {
                    viewModel.enterMultiSelect(item)
                    EinkRefresh.partial(view)
                }
                true
            }
        }

        @SuppressLint("SetTextI18n")
        override fun convert(
            holder: ItemViewHolder,
            binding: ItemWebdavFileBinding,
            item: WebDavFile,
            payloads: MutableList<Any>
        ) {
            binding.imageView.setImageDrawable(if (item.isDir) folderIcon else fileIcon)
            binding.textView.text = item.displayName
            binding.tvSize.text = if (item.isDir) "" else formatSize(item.size)
            val multi = viewModel.multiSelect.value == true
            binding.ivCheck.visibility = if (multi) View.VISIBLE else View.GONE
            if (multi) binding.ivCheck.isSelected = item in viewModel.selected
        }

        private fun formatSize(size: Long): String = when {
            size < 1024 -> "$size B"
            size < 1024 * 1024 -> "%.1f KB".format(size / 1024f)
            else -> "%.1f MB".format(size / 1024f / 1024f)
        }
    }
}
