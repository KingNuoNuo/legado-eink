package io.legado.app

import io.legado.app.help.HighlightGeometry
import io.legado.app.help.HighlightStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 高亮规则下划线与字底的间距。
 *
 * 回归背景：距离默认是 0，规则编辑弹窗保存时还会用 `Underline(kind)` 重建样式、
 * 把 distance 重置成 0，线就压在基线上贴着字底；这里把「贴字」统一归一到默认留白，
 * 并让渲染端按字号保证最小间隙。
 */
class HighlightUnderlineGapTest {

    private val default = HighlightStyle.Underline.DEFAULT_DISTANCE

    @Test
    fun `zero distance falls back to default gap`() {
        val underline = HighlightStyle.Underline(distance = 0f).normalized()
        assertEquals(default, underline.distance, 0.001f)
        assertTrue(underline.distance >= HighlightStyle.Underline.MIN_DISTANCE)
    }

    @Test
    fun `legacy three dp distance is lifted to default gap`() {
        val underline = HighlightStyle.Underline(distance = 3f).normalized()
        assertEquals(default, underline.distance, 0.001f)
    }

    @Test
    fun `explicit wider gap is kept`() {
        val underline = HighlightStyle.Underline(distance = 6f).normalized()
        assertEquals(6f, underline.distance, 0.001f)
    }

    @Test
    fun `out of range distance is clamped`() {
        assertEquals(
            HighlightStyle.Underline.MAX_DISTANCE,
            HighlightStyle.Underline(distance = 99f).normalized().distance,
            0.001f
        )
        assertEquals(
            default,
            HighlightStyle.Underline(distance = Float.NaN).normalized().distance,
            0.001f
        )
    }

    @Test
    fun `distance never smaller than ratio of text size`() {
        // 100px 字号 -> 至少 28px 间隙，即使规则只给了 4dp（dp=1px 时）
        val gap = HighlightGeometry.highlightUnderlineDistancePx(
            distanceDp = 4f,
            textSizePx = 100f,
            dp = 1f
        )
        assertEquals(28f, gap, 0.001f)
    }

    @Test
    fun `distance follows configured dp for normal text size`() {
        // 24px 字号 -> 最小 6.72px，配置 4dp 生效
        val gap = HighlightGeometry.highlightUnderlineDistancePx(
            distanceDp = 4f,
            textSizePx = 24f,
            dp = 1f
        )
        assertEquals(6.72f, gap, 0.01f)
    }

    @Test
    fun `underline render bottom leaves room below baseline`() {
        val baseline = 30f
        val bottom = HighlightGeometry.underlineRenderBottom(
            baseline = baseline,
            distancePx = 4f,
            strokeWidthPx = 1f,
            kind = HighlightStyle.Kind.SOLID
        )
        assertTrue(bottom > baseline + 4f)
    }
}
