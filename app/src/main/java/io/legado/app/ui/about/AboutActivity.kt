package io.legado.app.ui.about

import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.constant.AppConst.appInfo
import io.legado.app.databinding.ActivityAboutBinding
import io.legado.app.databinding.ItemAboutRowBinding
import io.legado.app.ui.today.EinkRefresh
import io.legado.app.ui.widget.dialog.TextDialog
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding
import java.util.Locale

/**
 * 关于：与「设置」一致的纸底、编号行与细分割线。
 * 不提供在线升级；开发人员仅作展示，不可点击。
 */
class AboutActivity : BaseActivity<ActivityAboutBinding>() {

    override val binding by viewBinding(ActivityAboutBinding::inflate)

    private class Row(
        val title: String,
        val sub: String = "",
        val action: (() -> Unit)? = null
    )

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        binding.tvAppName.text = getString(R.string.app_name)
        binding.tvAppVersion.text = "version ${appInfo.versionName}"
        render()
    }

    private fun buildSections(): List<Pair<String, List<Row>>> = listOf(
        getString(R.string.about) to listOf(
            Row(getString(R.string.contributors), getString(R.string.contributors_summary))
        ),
        getString(R.string.other) to listOf(
            Row(getString(R.string.crash_log)) {
                showDialogFragment<CrashLogsDialog>()
            },
            Row(getString(R.string.privacy_policy)) {
                showMdFile(getString(R.string.privacy_policy), "privacyPolicy.md")
            },
            Row(getString(R.string.license)) {
                showMdFile(getString(R.string.license), "LICENSE.md")
            },
            Row(getString(R.string.disclaimer)) {
                showMdFile(getString(R.string.disclaimer), "disclaimer.md")
            }
        )
    )

    private fun render() {
        binding.llRows.removeAllViews()
        var index = 0
        buildSections().forEach { (title, rows) ->
            binding.llRows.addView(buildSectionHeader(title))
            rows.forEach { row ->
                index++
                val item = ItemAboutRowBinding.inflate(layoutInflater, binding.llRows, false)
                item.tvIdx.text = String.format(Locale.CHINA, "%02d", index)
                item.tvName.text = row.title
                if (row.sub.isEmpty()) {
                    item.tvSub.visibility = View.GONE
                } else {
                    item.tvSub.text = row.sub
                }
                row.action?.let { action ->
                    EinkRefresh.attachTap(item.root) { action() }
                }
                binding.llRows.addView(item.root)
            }
        }
    }

    private fun buildSectionHeader(title: String): TextView {
        val density = resources.displayMetrics.density
        return TextView(this).apply {
            text = title
            textSize = 11f
            letterSpacing = 0.18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ContextCompat.getColor(this@AboutActivity, R.color.today_ink2))
            setPadding(0, (10 * density).toInt(), 0, (2 * density).toInt())
        }
    }

    private fun showMdFile(title: String, fileName: String) {
        val mdText = runCatching {
            String(assets.open(fileName).readBytes())
        }.getOrNull() ?: return
        showDialogFragment(TextDialog(title, mdText, TextDialog.Mode.MD))
    }
}
