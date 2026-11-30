package io.legado.app.data.entities

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * 按天阅读统计：左滑面板「今日 / 本月 / 七日柱状图」的数据来源。
 *
 * 与原 [ReadRecord]（每书全生命周期累计）正交：
 *  - readRecord 主键 = deviceId + bookName，记录"这本书总共读了多久"
 *  - readRecordDay 主键 = date + deviceId + bookName，记录"这本书当天读了多少"
 *
 * 历史数据无法回填，从升级安装当天起累计；因此"累计"卡仍读 readRecord.allTime。
 */
@Entity(tableName = "readRecordDay", primaryKeys = ["date", "deviceId", "bookName"])
data class ReadRecordDay(
    /** yyyy-MM-dd（本地时区） */
    val date: String = "",
    val deviceId: String = "",
    val bookName: String = "",
    /** 当天该书阅读增量，单位毫秒 */
    @ColumnInfo(defaultValue = "0")
    var dayReadTime: Long = 0L,
    /** 当天该书阅读字数（预留，当前写入端暂不统计，默认 0） */
    @ColumnInfo(defaultValue = "0")
    var dayWords: Long = 0L
)
