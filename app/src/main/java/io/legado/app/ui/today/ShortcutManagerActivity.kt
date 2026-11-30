package io.legado.app.ui.today

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import io.legado.app.base.AppContextWrapper
import io.legado.app.databinding.ActivityShortcutManagerBinding
import io.legado.app.databinding.ItemShortcutManageBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.toastOnUi

/**
 * 快捷方式管理：从已安装应用里添加，最多 [AppConfig.MAX_SHORTCUTS] 个；
 * 支持左移/右移排序、移除。顺序与包名列表存入 AppConfig.shortcutPackages。
 */
class ShortcutManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityShortcutManagerBinding
    private val packages = ArrayList<String>()
    /** 右边缘左滑返回上一级 */
    private val swipeBack by lazy { SwipeBackToHome(this) }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (swipeBack.onTouchEvent(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppContextWrapper.wrapHome(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityShortcutManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        overridePendingTransition(0, 0)

        packages.addAll(AppConfig.shortcutPackages)
        EinkRefresh.attachTap(binding.btnAdd) {
            if (packages.size >= AppConfig.MAX_SHORTCUTS) {
                toast("最多添加 ${AppConfig.MAX_SHORTCUTS} 个")
            } else {
                showAddPicker()
            }
        }
        render()
    }

    private fun render() {
        binding.tvCount.text = "${packages.size} / ${AppConfig.MAX_SHORTCUTS}"
        binding.llList.removeAllViews()
        if (packages.isEmpty()) {
            binding.llList.addView(TextView(this).apply {
                text = "还没有快捷方式，点下方「添加应用」开始"
                textSize = 14f
                setTextColor(resources.getColor(io.legado.app.R.color.today_ink3))
                gravity = android.view.Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(120)
                )
            })
            return
        }
        packages.forEachIndexed { index, pkg ->
            val item = ItemShortcutManageBinding.inflate(layoutInflater, binding.llList, false)
            item.tvName.text = labelOf(pkg)
            EinkRefresh.attachTap(item.btnUp, EinkRefresh.Feedback.SMALL) {
                move(index, -1)
            }
            EinkRefresh.attachTap(item.btnDown, EinkRefresh.Feedback.SMALL) {
                move(index, 1)
            }
            EinkRefresh.attachTap(item.btnRemove, EinkRefresh.Feedback.SMALL) {
                packages.removeAt(index)
                save()
                render()
            }
            binding.llList.addView(item.root)
        }
    }

    private fun move(index: Int, delta: Int) {
        val target = index + delta
        if (target !in packages.indices) return
        val p = packages.removeAt(index)
        packages.add(target, p)
        save()
        render()
    }

    private fun save() {
        AppConfig.shortcutPackages = packages.toList()
    }

    private fun labelOf(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(
            packageManager.getApplicationInfo(pkg, 0)
        ).toString()
    }.getOrDefault(pkg)

    /** 弹出已安装应用单选列表，选中的加入快捷方式。 */
    private fun showAddPicker() {
        val pm = packageManager
        val probe = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val candidates = pm.queryIntentActivities(probe, 0)
            .mapNotNull { ri ->
                val info = ri.activityInfo ?: return@mapNotNull null
                val pkg = info.packageName
                if (pkg == packageName || pkg in packages) return@mapNotNull null
                val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
                label to pkg
            }
            .distinctBy { it.second }
            .sortedBy { it.first }

        if (candidates.isEmpty()) {
            toast("没有可添加的应用")
            return
        }

        val labels = candidates.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("添加应用（${packages.size}/${AppConfig.MAX_SHORTCUTS}）")
            .setItems(labels) { _, which ->
                packages.add(candidates[which].second)
                save()
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun toast(msg: String) {
        toastOnUi(msg)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
}
