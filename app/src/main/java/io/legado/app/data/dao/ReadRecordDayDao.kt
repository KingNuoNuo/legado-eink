package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.legado.app.data.entities.ReadRecordDay
import io.legado.app.data.entities.ReadRecordDayTotal

/** 按天阅读统计 DAO，服务左滑面板的四卡与七日柱状图。 */
@Dao
interface ReadRecordDayDao {

    /** 读取某书某天已累计的时长（毫秒）；无记录返回 null。 */
    @Query("select dayReadTime from readRecordDay where date = :date and deviceId = :deviceId and bookName = :bookName")
    fun getDayReadTime(date: String, deviceId: String, bookName: String): Long?

    /**
     * 写入/覆盖某书某天的累计值。
     * 用 Room 的 @Insert(REPLACE) 而非 SQLite UPSERT（ON CONFLICT ... DO UPDATE），
     * 后者需 SQLite 3.24+，Android 8.1 自带 3.18 会在 "on" 处报 near "on": syntax error。
     * 累加在调用方完成（读旧值 + 增量 → REPLACE）。
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(vararg record: ReadRecordDay)

    /** 某天全部书的总时长（毫秒）。 */
    @Query("select ifnull(sum(dayReadTime), 0) from readRecordDay where date = :date")
    fun sumByDate(date: String): Long

    /** 某月（yyyy-MM）全部书的总时长（毫秒）。 */
    @Query("select ifnull(sum(dayReadTime), 0) from readRecordDay where date like :monthPrefix || '%'")
    fun sumByMonth(monthPrefix: String): Long

    /** 日期区间内的按天汇总，用于七日柱状图。 */
    @Query(
        """
        select date, sum(dayReadTime) as total
        from readRecordDay
        where date between :startDate and :endDate
        group by date
        order by date
        """
    )
    fun sumRange(startDate: String, endDate: String): List<ReadRecordDayTotal>

    @Query("delete from readRecordDay")
    fun clear()
}
