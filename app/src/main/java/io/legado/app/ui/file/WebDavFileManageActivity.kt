package io.legado.app.ui.file

import android.annotation.SuppressLint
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
import io.legado.app.data.appDb
import io.legado.app.data.entities.Server
import io.legado.app.databinding.ActivityWebdavFileManageBinding
import io.legado.app.databinding.ItemWebdavFileBinding
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.webdav.WebDavFile
import io.legado.app.ui.today.EinkRefresh
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.ui.file.utils.FilePickerIcon
import io.legado.app.utils.ConvertUtils
import io.legado.app.utils.dpToPx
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
        // 加载已保存的 WebDAV 服务器（取第一个）
        val servers = runCatching { appDb.serverDao.all }.getOrDefault(emptyList())
            .filter { it.type == Server.TYPE.WEBDAV }
        if (servers.isNotEmpty()) {
            viewModel.initServer(servers.first())
            viewModel.upFiles(null)
        } else {
            binding.llSetup.visibility = View.VISIBLE
        }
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
        binding.btnSetup.setOnClickListener { showConfigDialog() }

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
                    5 -> showConfigDialog()
                }
            }.show()
    }

    private fun showConfigDialog() {
        val etUrl = EditText(this).apply { hint = "http://host:port/path/"; setText(viewModel.currentServer?.getWebDavConfig()?.url ?: "http://10.0.0.5:5005/"); textSize = 15f }
        val etUser = EditText(this).apply { hint = "用户名"; setText(viewModel.currentServer?.getWebDavConfig()?.username ?: ""); textSize = 15f }
        val etPass = EditText(this).apply { hint = "密码"; setText(viewModel.currentServer?.getWebDavConfig()?.password ?: ""); textSize = 15f }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = 16.dpToPx()
            setPadding(p, p, p, p)
            addView(etUrl); addView(etUser); addView(etPass)
        }
        AlertDialog.Builder(this)
            .setTitle("WebDAV 服务器")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存并连接") { _, _ ->
                val cfg = Server.WebDavConfig(
                    etUrl.text.toString().trim(),
                    etUser.text.toString().trim(),
                    etPass.text.toString()
                )
                val s = viewModel.currentServer ?: Server().apply { type = Server.TYPE.WEBDAV }
                s.name = "WebDAV"
                s.type = Server.TYPE.WEBDAV
                s.config = io.legado.app.utils.GSON.toJson(cfg)
                runCatching { appDb.serverDao.insert(s) }
                viewModel.initServer(s)
                viewModel.upFiles(null)
            }.show()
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
