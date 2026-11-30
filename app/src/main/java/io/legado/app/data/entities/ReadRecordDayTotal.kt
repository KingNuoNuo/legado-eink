package io.legado.app.data.entities

/** 按天阅读时长汇总（七日柱状图查询投影）。 */
data class ReadRecordDayTotal(
    val date: String,
    val total: Long
)
