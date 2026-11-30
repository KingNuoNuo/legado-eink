package io.legado.app.ui.file

import android.annotation.SuppressLint
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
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
import io.legado.app.ui.file.utils.FilePickerIcon
import io.legado.app.ui.today.EinkRefresh
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.utils.ConvertUtils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.statusBarHeight
import io.legado.app.utils.openFileUri
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import java.io.File

class FileManageActivity : VMBaseActivity<ActivityFileManageBinding, FileManageViewModel>() {

    override val binding by viewBinding(ActivityFileManageBinding::inflate)
    override val viewModel by viewModels<FileManageViewModel>()
    /** 右边缘左滑返回上一级 */
    private val swipeBack by lazy { io.legado.app.ui.today.SwipeBackToHome(this) }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (swipeBack.onTouchEvent(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    private val pathAdapter by lazy { PathAdapter() }
    private val fileAdapter by lazy { FileAdapter() }
    private val currentFiles = arrayListOf<File>()
    // TitleBar 的 contentLayout 是 inflate 进 TitleBar 内部的，ViewBinding 不覆盖，用 findViewById
    private val btnSearch: View by lazy { binding.root.findViewById(R.id.btnSearch) }
    private val btnNewFolder: View by lazy { binding.root.findViewById(R.id.btnNewFolder) }
    private val btnMore: View by lazy { binding.root.findViewById(R.id.btnMore) }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        initView()
        initActions()
        viewModel.initPathChain(viewModel.rootDoc)
        pathAdapter.setItems(viewModel.subDocs)
        viewModel.upFiles(viewModel.rootDoc)
        warnIfAllFilesAccessMissing()
    }

    /**
     * Android 11+ 未授予「管理所有文件」时，复制到存储根/自定义目录会失败。
     * 只弹提示，不跳转设置页；用户可自行到 系统设置 → 应用 → 阅读EINK 开启。
     */
    private fun warnIfAllFilesAccessMissing() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (Environment.isExternalStorageManager()) return
        AlertDialog.Builder(this)
            .setTitle("文件访问权限不足")
            .setMessage(
                "当前未获得「允许管理所有文件」权限，复制到部分目录会失败。" +
                    "请到 系统设置 → 应用 → 阅读EINK → 允许管理所有文件 开启后重试。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun initView() {
        binding.btnBack.setOnClickListener { finish() }
        // 避开系统状态栏（E-ink 定制系统 fullScreen 未必生效）
        val sbH = statusBarHeight
        binding.llTitleBar.setPadding(
            binding.llTitleBar.paddingLeft, sbH,
            binding.llTitleBar.paddingRight, binding.llTitleBar.paddingBottom
        )
        binding.llTitleBar.layoutParams.height = 48.dpToPx() + sbH
        // Tab：本地反色块（当前），点击 WebDAV 进入独立 Activity
        binding.tabLocal.background = getDrawable(R.drawable.bg_tab_active)
        binding.tabLocal.setTextColor(getColor(R.color.today_paper))
        binding.tabWebDav.background = getDrawable(R.drawable.bg_tab_inactive)
        binding.tabWebDav.setTextColor(getColor(R.color.today_ink3))
        binding.tabWebDav.setOnClickListener {
            startActivity(android.content.Intent(this, WebDavFileManageActivity::class.java))
        }

        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.addItemDecoration(VerticalDivider(this))
        binding.recyclerView.adapter = fileAdapter

        binding.btnUp.setOnClickListener { gotoLastDir() }
        updatePathText()

        // 返回键：返回上级 > 退出（不再拦截剪贴板/多选）
        onBackPressedDispatcher.addCallback(this) {
            if (viewModel.canGoUp) gotoLastDir() else finish()
        }

        // 搜索：点「搜索」就地展开输入框，不新增行
        btnSearch.setOnClickListener {
            binding.etSearch.visibility = View.VISIBLE
            binding.tvPath.visibility = View.GONE
            binding.etSearch.requestFocus()
        }
        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { updateFiles() }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.etSearch.setOnEditorActionListener { _, _, _ ->
            binding.etSearch.visibility = View.GONE
            binding.tvPath.visibility = View.VISIBLE
            binding.etSearch.setText("")
            true
        }
    }

    private fun updatePathText() {
        val chain = viewModel.subDocs.map { it.name }
        // 内部存储根（…/storage/emulated/0）只显示「内部存储」，更深目录才逐段列出
        val atOrBelowRoot = viewModel.lastDir.absolutePath.startsWith(viewModel.rootDoc.absolutePath)
        val parts = if (atOrBelowRoot) {
            val rootIdx = chain.indexOf("0")
            chain.drop(rootIdx + 1)
        } else {
            chain.takeLast(2)
        }
        binding.tvPath.text = (listOf("内部存储") + parts).joinToString(" › ")
    }

    private fun updateSelectionUi() {
        val n = viewModel.selected.size
        // 标题追加「已选 N 项」，不替换标题
        binding.tvTitle.text = if (n > 0) "${getString(R.string.file_manage)}   已选 $n 项"
        else getString(R.string.file_manage)
        // 底部按钮启用态：复制/剪切/重命名/删除需有选中
        binding.btnCopy.isEnabled = n > 0
        binding.btnCut.isEnabled = n > 0
        binding.btnRename.isEnabled = n == 1
        binding.btnDeleteSel.isEnabled = n > 0
        // 粘贴：有剪贴板即可用（带项数角标）
        val clipN = viewModel.clipFiles.size
        binding.btnPaste.isEnabled = clipN > 0
        binding.btnPaste.text = if (clipN > 0) "粘贴 $clipN" else "粘贴"
        fileAdapter.notifyDataSetChanged()
    }

    private fun initActions() {
        binding.btnCopy.setOnClickListener {
            if (viewModel.selected.isNotEmpty()) {
                viewModel.setClipboard(viewModel.selected.toList(), FileManageViewModel.ClipMode.COPY)
                toast("已复制 ${viewModel.clipFiles.size} 项")
                updateSelectionUi()
            }
        }
        binding.btnCut.setOnClickListener {
            if (viewModel.selected.isNotEmpty()) {
                viewModel.setClipboard(viewModel.selected.toList(), FileManageViewModel.ClipMode.MOVE)
                toast("已剪切 ${viewModel.clipFiles.size} 项")
                updateSelectionUi()
            }
        }
        binding.btnPaste.setOnClickListener {
            viewModel.paste(viewModel.lastDir) { ok, fail ->
                toast("粘贴完成：成功 $ok 项，失败 $fail 项")
                updateSelectionUi()
            }
        }
        binding.btnRename.setOnClickListener {
            val one = viewModel.selected.singleOrNull()
            if (one != null) showNameDialog("重命名", one.name) { name ->
                viewModel.rename(one, name) { ok -> if (!ok) toast("重命名失败（名称为空或已存在）") }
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
                }.show()
        }
        btnNewFolder.setOnClickListener {
            showNameDialog("新建文件夹", "") { name ->
                viewModel.mkdir(name) { ok -> if (!ok) toast("创建失败") }
            }
        }
        btnMore.setOnClickListener { showMoreMenu() }

        viewModel.selectionChanged.observe(this) { updateSelectionUi() }
        viewModel.clipboardChanged.observe(this) { updateSelectionUi() }
        val barWidthPx = 80.dpToPx()
        viewModel.pasteProgress.observe(this) { p ->
            val verb = if (viewModel.clipMode == FileManageViewModel.ClipMode.MOVE) "移动" else "复制"
            renderProgress(binding.llProgress, binding.tvProgressText, binding.progressBar, barWidthPx, p, verb)
        }
        updateSelectionUi()
    }

    override fun observeLiveBus() {
        viewModel.filesLiveData.observe(this) {
            binding.etSearch.setText("")
            currentFiles.clear()
            currentFiles.addAll(it)
            updatePathText()
            updateFiles()
        }
    }

    private fun showMoreMenu() {
        val menu = arrayOf("刷新", "全选", "反选", "清空选中", "清空剪贴板")
        AlertDialog.Builder(this)
            .setTitle("更多操作")
            .setItems(menu) { _, which ->
                when (which) {
                    0 -> viewModel.refresh()
                    1 -> viewModel.selectAll(if (viewModel.canGoUp) currentFiles.drop(1) else currentFiles)
                    2 -> viewModel.invertSelect(if (viewModel.canGoUp) currentFiles.drop(1) else currentFiles)
                    3 -> viewModel.exitMultiSelect()
                    4 -> viewModel.clearClipboard()
                }
            }.show()
    }

    private fun showNameDialog(title: String, initial: String, onOk: (String) -> Unit) {
        val et = EditText(this).apply {
            setText(initial)
            setSelection(text.length)
            setTextColor(getColor(R.color.today_ink))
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
        val q = binding.etSearch.text?.toString().orEmpty()
        if (q.isNotEmpty() && currentFiles.isNotEmpty()) {
            val upRow = if (viewModel.canGoUp) listOf(currentFiles.first()) else emptyList()
            fileAdapter.setItems(upRow + currentFiles.drop(1).filter { it.name.contains(q) })
        } else {
            fileAdapter.setItems(currentFiles)
        }
    }

    private fun gotoLastDir() {
        if (viewModel.subDocs.isEmpty()) return
        viewModel.subDocs.removeLastOrNull()
        pathAdapter.setItems(viewModel.subDocs)
        viewModel.upFiles(viewModel.lastDir)
    }

    @SuppressLint("SetTextI18n")
    inner class PathAdapter : RecyclerAdapter<File, ItemPathPickerBinding>(this@FileManageActivity) {
        private val arrowIcon = ConvertUtils.toDrawable(FilePickerIcon.getArrow())
        init {
            addHeaderView {
                ItemPathPickerBinding.inflate(inflater, it, false).apply {
                    textView.text = "/"
                    imageView.setImageDrawable(arrowIcon)
                    root.setOnClickListener {
                        viewModel.subDocs.clear()
                        setItems(viewModel.subDocs)
                        viewModel.upFiles(viewModel.fsRoot)
                    }
                }
            }
        }
        override fun getViewBinding(parent: ViewGroup): ItemPathPickerBinding =
            ItemPathPickerBinding.inflate(inflater, parent, false).apply { imageView.setImageDrawable(arrowIcon) }
        override fun registerListener(holder: ItemViewHolder, b: ItemPathPickerBinding) {
            b.root.setOnClickListener {
                viewModel.subDocs = viewModel.subDocs.subList(0, holder.layoutPosition)
                setItems(viewModel.subDocs)
                viewModel.upFiles(viewModel.lastDir)
            }
        }
        override fun convert(holder: ItemViewHolder, b: ItemPathPickerBinding, item: File, payloads: MutableList<Any>) {
            b.textView.text = item.name
        }
    }

    inner class FileAdapter : RecyclerAdapter<File, ItemFileBinding>(this@FileManageActivity) {
        private val upIcon = ConvertUtils.toDrawable(FilePickerIcon.getUpDir())!!
        private val folderIcon = ConvertUtils.toDrawable(FilePickerIcon.getFolder())!!
        private val fileIcon = ConvertUtils.toDrawable(FilePickerIcon.getFile())!!

        override fun getViewBinding(parent: ViewGroup): ItemFileBinding =
            ItemFileBinding.inflate(inflater, parent, false)

        override fun registerListener(holder: ItemViewHolder, b: ItemFileBinding) {
            // 点勾选框：切换选中
            b.ivCheck.setOnClickListener {
                val item = getItemByLayoutPosition(holder.layoutPosition) ?: return@setOnClickListener
                if (isUpRow(holder.layoutPosition, item)) return@setOnClickListener
                viewModel.toggleSelect(item)
                EinkRefresh.partial(b.root)
                updateSelectionUi()
            }
            // 点行：打开目录 / 文件
            b.root.setOnClickListener {
                val item = getItemByLayoutPosition(holder.layoutPosition) ?: return@setOnClickListener
                if (isUpRow(holder.layoutPosition, item)) {
                    gotoLastDir()
                } else if (item.isDirectory) {
                    viewModel.subDocs.add(item)
                    pathAdapter.setItems(viewModel.subDocs)
                    viewModel.upFiles(item)
                } else {
                    openFileUri(FileProvider.getUriForFile(
                        this@FileManageActivity, AppConst.authority, item))
                }
            }
        }

        /** 「..」行 = 列表首项且当前可上溯 */
        private fun isUpRow(pos: Int, item: File): Boolean =
            pos == 0 && viewModel.canGoUp && item == currentFiles.firstOrNull()

        override fun convert(holder: ItemViewHolder, b: ItemFileBinding, item: File, payloads: MutableList<Any>) {
            val up = isUpRow(holder.layoutPosition, item)
            when {
                up -> {
                    b.imageView.setImageDrawable(upIcon)
                    b.textView.text = "返回上级"
                    b.tvSub.text = ""
                }
                item.isDirectory -> {
                    b.imageView.setImageDrawable(folderIcon); b.textView.text = item.name
                    b.tvSub.text = "${item.listFiles()?.size ?: 0} 项"
                }
                else -> {
                    b.imageView.setImageDrawable(fileIcon); b.textView.text = item.name
                    b.tvSub.text = formatSize(item.length())
                }
            }
            // 勾选框常驻；「..」行不显示（INVISIBLE 保持占位对齐）
            b.ivCheck.visibility = if (up) View.INVISIBLE else View.VISIBLE
            if (!up) b.ivCheck.isSelected = item in viewModel.selected
        }

        private fun formatSize(s: Long): String = when {
            s < 1024 -> "$s B"
            s < 1024 * 1024 -> "%.1f KB".format(s / 1024f)
            else -> "%.1f MB".format(s / 1024f / 1024f)
        }
    }
}
