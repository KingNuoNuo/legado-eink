package io.legado.app.ui.file

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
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
import io.legado.app.utils.statusBarHeight
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding

class WebDavFileManageActivity :
    VMBaseActivity<ActivityWebdavFileManageBinding, WebDavManageViewModel>() {

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (swipeBack.onTouchEvent(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    /** 右边缘左滑返回上一级 */
    private val swipeBack by lazy { io.legado.app.ui.today.SwipeBackToHome(this) }

    override val binding by viewBinding(ActivityWebdavFileManageBinding::inflate)
    override val viewModel by viewModels<WebDavManageViewModel>()
    private val fileAdapter by lazy { WebDavFileAdapter() }
    private val currentFiles = mutableListOf<WebDavFile>()
    private val btnSearch: View by lazy { binding.root.findViewById(R.id.btnSearch) }
    private val btnNewFolder: View by lazy { binding.root.findViewById(R.id.btnNewFolder) }
    private val btnMore: View by lazy { binding.root.findViewById(R.id.btnMore) }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        initView()
        initActions()
        if (viewModel.isConfigured) {
            viewModel.upFiles(null)
        } else {
            binding.llSetup.visibility = View.VISIBLE
            binding.tvSetupHint.text = "请先在「备份与服务」中配置 WebDAV"
            if (!getPrefBoolean(KEY_WEBDAV_HINT_SHOWN)) {
                putPrefBoolean(KEY_WEBDAV_HINT_SHOWN, true)
                showConfigGuideDialog()
            }
        }
    }

    private fun showConfigGuideDialog() {
        AlertDialog.Builder(this)
            .setTitle("WebDAV 尚未配置")
            .setMessage("请先在「备份与服务」中设置 WebDAV 服务器地址、账号和密码，然后回到这里即可浏览文件。")
            .setNegativeButton("以后再说", null)
            .setPositiveButton("去配置") { _, _ -> openBackupConfig() }
            .show()
    }

    companion object { private const val KEY_WEBDAV_HINT_SHOWN = "webdavManageHintShown" }

    private fun initView() {
        binding.btnBack.setOnClickListener { finish() }
        // 避开系统状态栏（E-ink 定制系统 fullScreen 未必生效）
        val sbH = statusBarHeight
        binding.llTitleBar.setPadding(
            binding.llTitleBar.paddingLeft, sbH,
            binding.llTitleBar.paddingRight, binding.llTitleBar.paddingBottom
        )
        binding.llTitleBar.layoutParams.height = 48.dpToPx() + sbH
        // Tab：WebDAV 反色块（当前），点本地返回
        binding.tabWebDav.background = getDrawable(R.drawable.bg_tab_active)
        binding.tabWebDav.setTextColor(getColor(R.color.today_paper))
        binding.tabLocal.background = getDrawable(R.drawable.bg_tab_inactive)
        binding.tabLocal.setTextColor(getColor(R.color.today_ink3))
        binding.tabLocal.setOnClickListener { finish() }

        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.addItemDecoration(VerticalDivider(this))
        binding.recyclerView.adapter = fileAdapter
        binding.btnUp.setOnClickListener { viewModel.gotoUp() }
        updatePathText()

        onBackPressedDispatcher.addCallback(this) {
            if (viewModel.canGoUp) viewModel.gotoUp() else finish()
        }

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
        val sb = StringBuilder("WebDAV")
        viewModel.dirStack.filterNotNull().forEach { sb.append(" › ").append(it.displayName) }
        binding.tvPath.text = sb.toString()
    }

    private fun updateSelectionUi() {
        val n = viewModel.selected.size
        binding.tvTitle.text = if (n > 0) "WebDAV 文件   已选 $n 项" else "WebDAV 文件"
        binding.btnCopy.isEnabled = n > 0
        binding.btnCut.isEnabled = n > 0
        binding.btnRename.isEnabled = n == 1
        binding.btnDeleteSel.isEnabled = n > 0
        val clipN = viewModel.clipFiles.size
        binding.btnPaste.isEnabled = clipN > 0
        binding.btnPaste.text = if (clipN > 0) "粘贴 $clipN" else "粘贴"
        fileAdapter.notifyDataSetChanged()
    }

    private fun initActions() {
        binding.btnCopy.setOnClickListener {
            if (viewModel.selected.isNotEmpty()) {
                viewModel.setClipboard(viewModel.selected.toList(), WebDavManageViewModel.ClipMode.COPY)
                toast("已复制 ${viewModel.clipFiles.size} 项")
                updateSelectionUi()
            }
        }
        binding.btnCut.setOnClickListener {
            if (viewModel.selected.isNotEmpty()) {
                viewModel.setClipboard(viewModel.selected.toList(), WebDavManageViewModel.ClipMode.MOVE)
                toast("已剪切 ${viewModel.clipFiles.size} 项")
                updateSelectionUi()
            }
        }
        binding.btnPaste.setOnClickListener {
            viewModel.paste { ok, fail ->
                if (fail == 0) toast("粘贴完成：成功 $ok 项")
                else toast("粘贴：成功 $ok，失败 $fail（目标可能被服务器锁定，稍后重试）")
                updateSelectionUi()
            }
        }
        binding.btnRename.setOnClickListener {
            val one = viewModel.selected.singleOrNull()
            if (one != null) showNameDialog("重命名", one.displayName) { name ->
                viewModel.rename(one, name) { ok -> if (!ok) toast("重命名失败") }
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
                    viewModel.delete(files) { n ->
                        if (n == files.size) toast("已删除 $n 项")
                        else toast("删除 ${files.size} 项：成功 $n，失败 ${files.size - n}（文件可能被服务器锁定）")
                    }
                }.show()
        }
        btnNewFolder.setOnClickListener {
            showNameDialog("新建文件夹", "") { name ->
                viewModel.mkdir(name) { ok ->
                    if (!ok) toast("创建失败（服务器可能不支持 MKCOL）")
                }
            }
        }
        btnMore.setOnClickListener { showMoreMenu() }
        binding.btnSetup.setOnClickListener { openBackupConfig() }

        viewModel.selectionChanged.observe(this) { updateSelectionUi() }
        viewModel.clipboardChanged.observe(this) { updateSelectionUi() }
        val barWidthPx = 80.dpToPx()
        viewModel.pasteProgress.observe(this) { p ->
            val verb = if (viewModel.clipMode == WebDavManageViewModel.ClipMode.MOVE) "移动" else "复制"
            renderProgress(binding.llProgress, binding.tvProgressText, binding.progressBar, barWidthPx, p, verb)
        }
        updateSelectionUi()
    }

    override fun observeLiveBus() {
        viewModel.filesLiveData.observe(this) { list ->
            binding.llSetup.visibility = View.GONE
            binding.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            binding.etSearch.setText("")
            currentFiles.clear()
            currentFiles.addAll(list)
            updatePathText()
            updateFiles()
        }
    }

    private fun updateFiles() {
        val q = binding.etSearch.text?.toString().orEmpty()
        fileAdapter.setItems(if (q.isEmpty()) currentFiles else currentFiles.filter { it.displayName.contains(q) })
    }

    private fun showMoreMenu() {
        val menu = arrayOf("刷新", "全选", "反选", "清空选中", "清空剪贴板", "服务器设置")
        AlertDialog.Builder(this)
            .setTitle("更多操作")
            .setItems(menu) { _, which ->
                when (which) {
                    0 -> viewModel.upFiles()
                    1 -> viewModel.selectAll(currentFiles)
                    2 -> viewModel.invertSelect(currentFiles)
                    3 -> viewModel.exitMultiSelect()
                    4 -> viewModel.clearClipboard()
                    5 -> openBackupConfig()
                }
            }.show()
    }

    private fun openBackupConfig() {
        startActivity(Intent(this, ConfigActivity::class.java)
            .putExtra("configTag", ConfigTag.BACKUP_CONFIG))
        overridePendingTransition(0, 0)
    }

    private fun showNameDialog(title: String, initial: String, onOk: (String) -> Unit) {
        val et = EditText(this).apply {
            setText(initial); setSelection(text.length)
            setTextColor(primaryTextColor); textSize = 16f
        }
        val pad = 20.dpToPx()
        et.setPadding(pad, pad / 2, pad, pad / 2)
        AlertDialog.Builder(this)
            .setTitle(title).setView(et)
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

        override fun registerListener(holder: ItemViewHolder, b: ItemWebdavFileBinding) {
            b.ivCheck.setOnClickListener {
                val item = getItemByLayoutPosition(holder.layoutPosition) ?: return@setOnClickListener
                viewModel.toggleSelect(item)
                EinkRefresh.partial(b.root)
                updateSelectionUi()
            }
            b.root.setOnClickListener {
                val item = getItemByLayoutPosition(holder.layoutPosition) ?: return@setOnClickListener
                if (item.isDir) viewModel.enterDir(item)
                else toast("文件预览暂不支持：${item.displayName}")
            }
        }

        @SuppressLint("SetTextI18n")
        override fun convert(holder: ItemViewHolder, b: ItemWebdavFileBinding,
                             item: WebDavFile, payloads: MutableList<Any>) {
            b.imageView.setImageDrawable(if (item.isDir) folderIcon else fileIcon)
            b.textView.text = item.displayName
            b.tvSize.text = if (item.isDir) "" else formatSize(item.size)
            b.ivCheck.visibility = View.VISIBLE
            b.ivCheck.isSelected = item in viewModel.selected
        }

        private fun formatSize(size: Long): String = when {
            size < 1024 -> "$size B"
            size < 1024 * 1024 -> "%.1f KB".format(size / 1024f)
            else -> "%.1f MB".format(size / 1024f / 1024f)
        }
    }
}
