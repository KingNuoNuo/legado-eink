package io.legado.app.model.jsSource

import io.legado.app.data.entities.BookSource

/**
 * 移植支线 `model/jsSource/JsSourceReview.kt` 的**能力查询子集**。
 *
 * 上游这个文件 226 行，负责 JS 源段评（摘要/详情/回复）的编译期能力判定与运行调用，
 * 依赖 `ReviewRuleParser`（本地没有段评解析器）。Eink 分支本轮只移植排版内核，
 * 段评能力先统一返回 false，排版时按「无段评」处理；等段评体系移植时再补实现。
 */
object JsSourceReview {

    fun hasReviewCapability(source: BookSource): Boolean = false

    fun hasReplyCapability(source: BookSource): Boolean = false

    fun hasReviewRepliesCapability(source: BookSource): Boolean = false
}
