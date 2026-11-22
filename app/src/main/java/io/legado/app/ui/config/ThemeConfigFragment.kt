package io.legado.app.ui.config

import android.os.Bundle
import androidx.preference.Preference
import io.legado.app.R
import io.legado.app.base.AppContextWrapper
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.ui.widget.eink.attachEinkPager
import io.legado.app.ui.widget.number.NumberPickerDialog
import io.legado.app.utils.*

/**
 * 魔改版主题设置：只保留「字体大小」。
 *
 * 原文件 322 行里的图标切换、启动页样式、沉浸式状态栏、导航栏阴影、
 * 封面设置、主题列表、8 个取色器、背景图选择、昼/夜主题保存等逻辑全部删除；
 * 对应的 pref_config_theme.xml 条目也已移除。
 * 主题本身在 AppConfig / ThemeConfig 里固化为 E-Ink 纯黑白。
 */
class ThemeConfigFragment : PreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_config_theme)
        upPreferenceSummary(PreferKey.fontScale)
    }

    override fun onViewCreated(view: android.view.View, savedInstanceState: android.os.Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        attachEinkPager()
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference.key == PreferKey.fontScale) {
            NumberPickerDialog(requireContext())
                .setTitle(getString(R.string.font_scale))
                .setMaxValue(16)
                .setMinValue(8)
                .setValue(10)
                .setCustomButton(R.string.btn_default_s) {
                    putPrefInt(PreferKey.fontScale, 0)
                    recreateActivities()
                }
                .show {
                    putPrefInt(PreferKey.fontScale, it)
                    recreateActivities()
                }
            return true
        }
        return super.onPreferenceTreeClick(preference)
    }

    private fun recreateActivities() {
        postEvent(EventBus.RECREATE, "")
    }

    private fun upPreferenceSummary(preferenceKey: String) {
        val preference = findPreference<Preference>(preferenceKey) ?: return
        if (preferenceKey == PreferKey.fontScale) {
            val fontScale = AppContextWrapper.getFontScale(requireContext())
            preference.summary = getString(R.string.font_scale_summary, fontScale)
        }
    }
}
