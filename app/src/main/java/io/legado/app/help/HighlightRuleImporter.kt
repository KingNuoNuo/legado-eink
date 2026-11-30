package io.legado.app.help

import com.google.gson.reflect.TypeToken
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.HighlightRule
import io.legado.app.utils.GSON
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.putPrefBoolean
import splitties.init.appCtx

/**
 * 内置高亮规则导入。
 *
 * `assets/defaultData/highlightRules.json` 里是 12 条常用规则（对话、书名号、括号注释、
 * 标题强调等），字段已转换成 `HighlightRule` 的存储格式（style 为 HighlightStyle JSON）。
 * 所有内置样式均为 Eink 友好：文字保持正文黑、仅用黑线/粗细区分，不用彩色（彩色在墨水屏上发灰）。
 */
object HighlightRuleImporter {

    private const val ASSET_PATH = "defaultData/highlightRules.json"
    /** 老用户一次性迁移标记：用新版 Eink 友好样式覆盖内置规则 */
    private const val KEY_EINK_STYLE_MIGRATED = "highlightRuleEinkStyleMigratedV2"

    /** 首次启动时保证内置规则存在；[force] 表示覆盖（清空后重新导入） */
    fun ensureDefaultRules(force: Boolean = false) {
        try {
            val dao = appDb.highlightRuleDao
            if (!force && dao.count() > 0) {
                migrateEinkStyles()
                return
            }
            if (force) dao.deleteAll()
            val rules = loadAssetRules()
            if (rules.isEmpty()) return
            dao.insert(*rules.toTypedArray())
            appCtx.putPrefBoolean(KEY_EINK_STYLE_MIGRATED, true)
        } catch (e: Exception) {
            AppLog.put("内置高亮规则导入失败", e)
        }
    }

    private fun loadAssetRules(): List<HighlightRule> {
        val json = appCtx.assets.open(ASSET_PATH)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        val type = object : TypeToken<List<HighlightRule>>() {}.type
        return GSON.fromJson<List<HighlightRule>>(json, type) ?: emptyList()
    }

    /**
     * 老版本默认规则用彩色 textColor / underline.color，在墨水屏上只能显示成灰阶、文字发灰。
     * 这里用新版 assets 里的 Eink 友好样式覆盖全部内置规则（按 uuid 匹配），
     * 保留用户对该规则的启用状态 / 作用域 / 分组等开关，只换样式。
     * 仅执行一次；用户自建规则不碰。
     */
    private fun migrateEinkStyles() {
        if (appCtx.getPrefBoolean(KEY_EINK_STYLE_MIGRATED, false)) return
        val newStyles = loadAssetRules().associate { it.uuid to it.style }
        if (newStyles.isEmpty()) return
        val dao = appDb.highlightRuleDao
        val all = runCatching { dao.allNow() }.getOrDefault(emptyList())
        var changed = 0
        all.forEach { rule ->
            val newStyle = newStyles[rule.uuid] ?: return@forEach
            if (rule.style == newStyle) return@forEach
            rule.style = newStyle
            changed++
        }
        if (changed > 0) {
            runCatching { dao.update(*all.toTypedArray()) }
            AppLog.put("已将 $changed 条内置高亮规则更新为 Eink 友好样式")
        }
        appCtx.putPrefBoolean(KEY_EINK_STYLE_MIGRATED, true)
    }
}
