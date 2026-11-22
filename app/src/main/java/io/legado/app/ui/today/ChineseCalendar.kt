package io.legado.app.ui.today

import java.util.Calendar

/**
 * 轻量农历 / 干支 / 生肖换算，覆盖 1900–2100。
 * 数据为通用的 lunarInfo 压缩表（每年一条，十六进制编码闰月与大小月）。
 * 仅用于桌面显示「十月十四 丙午年马」这类信息，不引入外部依赖。
 */
object ChineseCalendar {

    // 1900–2100 每年：大小月(12bit) + 闰月大小 + 闰月月份
    private val LUNAR_INFO = intArrayOf(
        0x04bd8, 0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2,
        0x04ae0, 0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977,
        0x04970, 0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970,
        0x06566, 0x0d4a0, 0x0ea50, 0x06e95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950,
        0x0d4a0, 0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557,
        0x06ca0, 0x0b550, 0x15355, 0x04da0, 0x0a5d0, 0x14573, 0x052d0, 0x0a9a8, 0x0e950, 0x06aa0,
        0x0aea6, 0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0,
        0x096d0, 0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b5a0, 0x195a6,
        0x095b0, 0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570,
        0x04af5, 0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x05ac0, 0x0ab60, 0x096d5, 0x092e0,
        0x0c960, 0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5,
        0x0a950, 0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930,
        0x07954, 0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530,
        0x05aa0, 0x076a3, 0x096d0, 0x04bd7, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45,
        0x0b5a0, 0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0,
        0x14b63, 0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06b20, 0x1a6c4, 0x0aae0,
        0x0a2e0, 0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4,
        0x052d0, 0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0,
        0x0b273, 0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d160,
        0x0e968, 0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a2d0, 0x0d150, 0x0f252,
        0x0d520
    )

    private val MONTH_CN = arrayOf("正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊")
    private val DAY_CN = arrayOf(
        "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
        "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
        "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十"
    )
    private val GAN = arrayOf("甲", "乙", "丙", "丁", "戊", "己", "庚", "辛", "壬", "癸")
    private val ZHI = arrayOf("子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥")
    private val ZODIAC = arrayOf("鼠", "牛", "虎", "兔", "龙", "蛇", "马", "羊", "猴", "鸡", "狗", "猪")

    private const val BASE_YEAR = 1900
    private val BASE_CAL = Calendar.getInstance().apply {
        clear(); set(BASE_YEAR, Calendar.JANUARY, 31)
    }

    private fun leapMonth(y: Int): Int = LUNAR_INFO[y - BASE_YEAR] and 0xf
    private fun leapDays(y: Int): Int =
        if (leapMonth(y) != 0) if ((LUNAR_INFO[y - BASE_YEAR] and 0x10000) != 0) 30 else 29 else 0
    private fun monthDays(y: Int, m: Int): Int =
        if ((LUNAR_INFO[y - BASE_YEAR] and (0x10000 shr m)) != 0) 30 else 29
    private fun yearDays(y: Int): Int {
        var sum = 348
        var i = 0x8000
        while (i > 0x8) {
            if ((LUNAR_INFO[y - BASE_YEAR] and i) != 0) sum++
            i = i shr 1
        }
        return sum + leapDays(y)
    }

    /** 返回 农历月(1..12)、日(1..30)、是否闰月、干支年、生肖。 */
    data class Lunar(val month: Int, val day: Int, val leap: Boolean,
                     val ganZhiYear: String, val zodiac: String)

    fun of(c: Calendar): Lunar {
        val gzYear = c.get(Calendar.YEAR)
        val idx = ((gzYear - 4) % 60 + 60) % 60
        val ganZhiYear = GAN[idx % 10] + ZHI[idx % 12]
        val zodiac = ZODIAC[idx % 12]

        // 距基准日天数
        var offset = ((c.timeInMillis - BASE_CAL.timeInMillis) / 86400000L).toInt()
        var y = BASE_YEAR
        while (y < 2101 && offset >= yearDays(y)) {
            offset -= yearDays(y); y++
        }
        var leap = false
        var m = 1
        while (m <= 12) {
            val lm = leapMonth(y)
            if (lm in 1..m - 1 && !leap) {
                if (offset < leapDays(y)) { leap = true; break }
                offset -= leapDays(y)
            }
            val d = monthDays(y, m)
            if (offset < d) break
            offset -= d; m++
        }
        return Lunar(m, offset + 1, leap, ganZhiYear, zodiac)
    }

    /** 「十月十四」——农历月日（闰月加「闰」）。 */
    fun monthDayText(l: Lunar): String {
        val m = if (l.leap) "闰" + MONTH_CN[l.month - 1] else MONTH_CN[l.month - 1]
        return "${m}月${DAY_CN[l.day - 1]}"
    }

    /** 「丙午年马」——干支年 + 生肖。 */
    fun yearZodiacText(l: Lunar): String = "${l.ganZhiYear}年${l.zodiac}"
}
