package io.legado.app.ui.file

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.PopupMenu
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.constant.AppConst
import io.legado.app.databinding.ActivityFileManageBinding
import io.legado.app.databinding.ItemFileBinding
import io.legado.app.databinding.ItemPathPickerBinding
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.ui.file.utils.FilePickerIcon
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.ui.today.EinkRefresh
import io.legado.app.utils.ConvertUtils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.applyTint
import io.legado.app.utils.openFileUri
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import java.io.File

class FileManageActivity : VMBaseActivity<ActivityFileManageBinding, FileManageViewModel>() {

    override val binding by viewBinding(ActivityFileManageBinding::inflate)
    override val viewModel by viewModels<FileManageViewModel>()
    private val dirParent = ".."
    private val searchView: SearchView by lazy {
        binding.titleBar.findViewById(R.id.search_view)
    }
    private val pathAdapter by lazy { PathAdapter() }
    private val fileAdapter by lazy { FileAdapter() }
    private val currentFiles = arrayListOf<File>()

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        initView()
        initSearchView()
        initActions()
        viewModel.initPathChain(viewModel.rootDoc)
        pathAdapter.setItems(viewModel.subDocs)
        viewModel.upFiles(viewModel.rootDoc)
    }

    private fun initView() {
        binding.tabWebDav.setOnClickListener {
            startActivity(android.content.Intent(this, WebDavFileManageActivity::class.java))
        }
        binding.rvPath.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        binding.rvPath.adapter = pathAdapter
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.addItemDecoration(VerticalDivider(this))
        binding.recyclerView.adapter = fileAdapter
        onBackPressedDispatcher.addCallback(this) {
            when {
                viewModel.clipFiles.isNotEmpty() -> viewModel.clearClipboard()
                viewModel.multiSelect.value == true -> viewModel.exitMultiSelect()
                viewModel.canGoUp -> gotoLastDir()
                else -> finish()
            }
        }
    }

    override fun observeLiveBus() {
        viewModel.filesLiveData.observe(this) {
            searchView.setQuery("", false)
            currentFiles.clear()
            currentFiles.addAll(it)
            updateFiles()
        }
    }

    private fun initSearchView() {
        searchView.applyTint(primaryTextColor)
        searchView.queryHint = getString(R.string.screen) + " • " + getString(R.string.file_manage)
        searchView.onActionViewExpanded()
        searchView.isSubmitButtonEnabled = true
        searchView.clearFocus()
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = false
            override fun onQueryTextChange(newText: String?): Boolean {
                updateFiles()
                return false
            }
        })
    }

    /** 绑定多选操作栏与粘贴条 */
    private fun initActions() {
        binding.btnCopy.setOnClickListener {
            if (viewModel.selected.isNotEmpty()) {
                viewModel.setClipboard(viewModel.selected.toList(), FileManageViewModel.ClipMode.COPY)
                toast("已复制 ${viewModel.clipFiles.size} 项")
            }
        }
        binding.btnCut.setOnClickListener {
            if (viewModel.selected.isNotEmpty()) {
                viewModel.setClipboard(viewModel.selected.toList(), FileManageViewModel.ClipMode.MOVE)
                toast("已剪切 ${viewModel.clipFiles.size} 项")
            }
        }
        binding.btnRename.setOnClickListener {
            val one = viewModel.selected.singleOrNull()
            if (one != null) showNameDialog("重命名", one.name) { name ->
                viewModel.rename(one, name) { ok ->
                    if (!ok) toast("重命名失败（名称为空或已存在）")
                }
            } else {
                toast("重命名仅支持选中一项")
            }
        }
        binding.btnDeleteSel.setOnClickListener {
            val files = viewModel.selected.toList()
            if (files.isEmpty()) return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle("删除")
                .setMessage("删除 ${files.size} 项？此操作不可恢复")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除") { _, _ ->
                    viewModel.deleteFiles(files) { n -> toast("已删除 $n 项") }
                }
                .show()
        }
        binding.btnMore.setOnClickListener { showMoreMenu(it) }
        binding.btnPaste.setOnClickListener {
            viewModel.paste(viewModel.lastDir) { ok, fail ->
                toast("粘贴完成：成功 $ok 项，失败 $fail 项")
            }
        }
        binding.btnClearClipboard.setOnClickListener { viewModel.clearClipboard() }

        viewModel.multiSelect.observe(this) { multi ->
            binding.llActions.visibility = if (multi) View.VISIBLE else View.GONE
            binding.titleBar.title = if (multi) "已选 ${viewModel.selected.size} 项" else getString(R.string.file_manage)
            // 多选态隐藏搜索框（searchView 在 TitleBar 的 contentLayout 中）
            searchView.visibility = if (multi) View.GONE else View.VISIBLE
            fileAdapter.notifyDataSetChanged()
        }
        viewModel.selectionChanged.observe(this) { n ->
            binding.titleBar.title = "已选 $n 项"
            fileAdapter.notifyDataSetChanged()
        }
        viewModel.clipboardChanged.observe(this) { n ->
            binding.llClipboard.visibility = if (n > 0) View.VISIBLE else View.GONE
            if (n > 0) {
                val mode = if (viewModel.clipMode == FileManageViewModel.ClipMode.MOVE) "移动" else "复制"
                binding.tvClipboardInfo.text = "剪贴板：$n 项（$mode）"
            }
        }
        val barWidthPx = 80.dpToPx()
        viewModel.pasteProgress.observe(this) { p ->
            val verb = if (viewModel.clipMode == FileManageViewModel.ClipMode.MOVE) "移动" else "复制"
            renderProgress(binding.llProgress, binding.tvProgressText, binding.progressBar, barWidthPx, p, verb)
        }
    }

    private fun showMoreMenu(anchor: View) {
        val menu = arrayOf("新建文件夹", "刷新", "全选", "反选", "退出多选")
        AlertDialog.Builder(this)
            .setTitle("更多操作")
            .setItems(menu) { _, which ->
                when (which) {
                    0 -> showNameDialog("新建文件夹", "") { name ->
                        viewModel.mkdir(name) { ok -> if (!ok) toast("创建失败") }
                    }
                    1 -> viewModel.refresh()
                    2 -> viewModel.selectAll(if (viewModel.canGoUp) currentFiles.drop(1) else currentFiles)
                    3 -> viewModel.invertSelect(if (viewModel.canGoUp) currentFiles.drop(1) else currentFiles)
                    4 -> viewModel.exitMultiSelect()
                }
            }
            .show()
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

    private fun updateFiles() {
        if (searchView.query.isNotEmpty() && currentFiles.isNotEmpty()) {
            // 「..」行（首项）始终保留，其余按关键字过滤
            val upRow = if (currentFiles.first().parentFile != null) listOf(currentFiles.first()) else emptyList()
            fileAdapter.setItems(upRow + currentFiles.drop(1).filter {
                it.name.contains(searchView.query)
            })
        } else {
            fileAdapter.setItems(currentFiles)
        }
    }

    private fun gotoLastDir() {
        if (viewModel.subDocs.isEmpty()) return
        viewModel.exitMultiSelect()
        viewModel.subDocs.removeLastOrNull()
        pathAdapter.setItems(viewModel.subDocs)
        viewModel.upFiles(viewModel.lastDir)
    }

    @SuppressLint("SetTextI18n")
    inner class PathAdapter :
        RecyclerAdapter<File, ItemPathPickerBinding>(this@FileManageActivity) {

        private val arrowIcon = ConvertUtils.toDrawable(FilePickerIcon.getArrow())

        init {
            addHeaderView {
                ItemPathPickerBinding.inflate(inflater, it, false).apply {
                    textView.text = "/"
                    imageView.setImageDrawable(arrowIcon)
                    root.setOnClickListener {
                        viewModel.exitMultiSelect()
                        viewModel.subDocs.clear()
                        setItems(viewModel.subDocs)
                        viewModel.upFiles(viewModel.fsRoot)
                    }
                }
            }
        }

        override fun getViewBinding(parent: ViewGroup): ItemPathPickerBinding {
            return ItemPathPickerBinding.inflate(inflater, parent, false).apply {
                imageView.setImageDrawable(arrowIcon)
            }
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemPathPickerBinding) {
            binding.root.setOnClickListener {
                viewModel.exitMultiSelect()
                viewModel.subDocs = viewModel.subDocs.subList(0, holder.layoutPosition)
                setItems(viewModel.subDocs)
                viewModel.upFiles(viewModel.lastDir)
            }
        }

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemPathPickerBinding,
            item: File,
            payloads: MutableList<Any>
        ) {
            binding.textView.text = item.name
        }
    }

    inner class FileAdapter : RecyclerAdapter<File, ItemFileBinding>(this@FileManageActivity) {
        private val upIcon = ConvertUtils.toDrawable(FilePickerIcon.getUpDir())!!
        private val folderIcon = ConvertUtils.toDrawable(FilePickerIcon.getFolder())!!
        private val fileIcon = ConvertUtils.toDrawable(FilePickerIcon.getFile())!!

        override fun getViewBinding(parent: ViewGroup): ItemFileBinding {
            return ItemFileBinding.inflate(inflater, parent, false)
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemFileBinding) {
            binding.root.setOnClickListener {
                val item = getItemByLayoutPosition(holder.layoutPosition) ?: return@setOnClickListener
                if (viewModel.multiSelect.value == true && item != getItemByLayoutPosition(0)) {
                    // 多选态：点选切换（排除「..」行，即列表首元素）
                    viewModel.toggleSelect(item)
                    EinkRefresh.partial(binding.root)
                    return@setOnClickListener
                }
                if (item == getItemByLayoutPosition(0) && item.parentFile != null) { // .. 行
                    gotoLastDir()
                } else if (item.isDirectory) {
                    viewModel.exitMultiSelect()
                    viewModel.subDocs.add(item)
                    pathAdapter.setItems(viewModel.subDocs)
                    viewModel.upFiles(item)
                } else {
                    openFileUri(
                        FileProvider.getUriForFile(
                            this@FileManageActivity,
                            AppConst.authority,
                            item
                        )
                    )
                }
            }
            binding.root.setOnLongClickListener { view ->
                val item = getItemByLayoutPosition(holder.layoutPosition)
                if (item != null && item != getItemByLayoutPosition(0)) {
                    viewModel.enterMultiSelect(item)
                    EinkRefresh.partial(binding.root)
                }
                true
            }
        }

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemFileBinding,
            item: File,
            payloads: MutableList<Any>
        ) {
            when {
                item == getItemByLayoutPosition(0) && item.parentFile != null -> {
                    binding.imageView.setImageDrawable(upIcon)
                    binding.textView.text = dirParent
                }
                item.isDirectory -> {
                    binding.imageView.setImageDrawable(folderIcon)
                    binding.textView.text = item.name
                }
                else -> {
                    binding.imageView.setImageDrawable(fileIcon)
                    binding.textView.text = item.name
                }
            }
            // 多选态：显示勾选框（空框 / 实心勾），「..」行不显示
            val isUpRow = item == getItemByLayoutPosition(0) && item.parentFile != null
            val multi = viewModel.multiSelect.value == true
            binding.ivCheck.visibility = if (multi && !isUpRow) View.VISIBLE else View.GONE
            if (multi && !isUpRow) {
                binding.ivCheck.isSelected = item in viewModel.selected
            }
        }
    }
}
