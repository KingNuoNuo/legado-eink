package io.legado.app.model

import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookHighlight
import io.legado.app.help.HighlightAnchor
import io.legado.app.help.HighlightMatcher
import io.legado.app.help.HighlightRuleMatcher
import io.legado.app.help.HighlightTextBuilder
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.book.read.page.provider.HighlightSpacing

/**
 * 排版内核移植（E1/E2）配套的高亮桥接。
 *
 * 上游这些函数写在 2300 行的 `ReadBook` 里，绑定高亮规则版本号、锚点缓存与重排 Job。
 * Eink 分支的 `ReadBook` 只有 582 行，这里用扩展函数给出**同一语义的精简实现**：
 * - 手动高亮：直接查 `bookHighlightDao`，按 `BookHighlight.bodyStart/bodyEnd` 定位（标题长度偏移已内置）
 * - 高亮规则：暂未接入（`ruleMatchesOfChapter` 返回空），等规则 UI 一起做
 * - 高亮间距：走 `HighlightSpacing.resolve`，尺寸变化时把结果写回 TextChapter 并让调用方重排
 */
internal fun TextChapter.isForBook(book: Book?): Boolean {
    return book != null && chapter.bookUrl == book.bookUrl
}

private fun ReadBook.highlightsOfCurrentChapter(chapter: TextChapter): List<BookHighlight> {
    val currentBook = book ?: return emptyList()
    val chapterUrl = chapter.chapter.url
    return appDb.bookHighlightDao.getByBook(currentBook.bookUrl).filter { highlight ->
        when {
            highlight.chapterUrl == chapterUrl -> true
            highlight.chapterUrl.isBlank() ->
                highlight.chapterIndex == chapter.chapter.index && chapterUrl.isBlank()

            else -> false
        }
    }
}

fun ReadBook.anchoredHighlightsOfChapter(
    chapter: TextChapter,
    layoutTitleLength: Int,
): List<Pair<BookHighlight, HighlightAnchor.Anchor>> {
    // 缓存：章节 + 标题长度 + 高亮版本号三者不变时复用上次结果。
    // 每次翻页每页都会调到这里，直接查库会变成 Room 主线程查询风暴。
    val version = highlightVersion
    chapter.manualHighlightAnchors?.let { cached ->
        if (chapter.manualHighlightAnchorsVersion == version &&
            chapter.manualHighlightAnchorsTitleLength == layoutTitleLength
        ) {
            return cached
        }
    }
    val computed = highlightsOfCurrentChapter(chapter).map { highlight ->
        highlight to HighlightAnchor.Anchor(
            highlight.bodyStart(layoutTitleLength),
            highlight.bodyEnd(layoutTitleLength)
        )
    }
    chapter.manualHighlightAnchors = computed
    chapter.manualHighlightAnchorsVersion = version
    chapter.manualHighlightAnchorsTitleLength = layoutTitleLength
    return computed
}

fun ReadBook.ruleMatchesOfChapter(chapter: TextChapter): List<HighlightRuleMatcher.RuleMatch> {
    val currentBook = book ?: return emptyList()
    if (!chapter.isCompleted || !chapter.isForBook(currentBook)) return emptyList()
    // 规则匹配要建整章纯文本再跑正则，是翻页路径上最贵的一步，必须按版本缓存。
    val version = highlightVersion
    val titleLength = chapter.layoutTitleLength
    chapter.highlightRuleMatches?.let { cached ->
        if (chapter.highlightRuleMatchesVersion == version &&
            chapter.highlightRuleMatchesBookUrl == currentBook.bookUrl &&
            chapter.highlightRuleMatchesTitleLength == titleLength
        ) {
            return cached
        }
    }
    val rules = runCatching {
        appDb.highlightRuleDao.findEnabledByBook(currentBook.name, currentBook.origin)
    }.getOrNull().orEmpty()
    val matches = if (rules.isEmpty()) {
        emptyList()
    } else {
        val text = chapterPlainText(chapter)
        if (text.isBlank()) {
            emptyList()
        } else {
            val matcherRules = rules.map {
                HighlightRuleMatcher.Rule(
                    it.id,
                    it.pattern,
                    it.isRegex,
                    it.styleObj(),
                    it.timeoutMillisecond,
                    applyToTitle = it.applyToTitle,
                    applyToBody = it.applyToBody
                )
            }
            runCatching {
                HighlightRuleMatcher.match(
                    text,
                    matcherRules,
                    titleLength = chapter.layoutTitleLength
                )
            }.getOrDefault(emptyList())
        }
    }
    chapter.highlightRuleMatches = matches
    chapter.highlightRuleMatchesVersion = version
    chapter.highlightRuleMatchesBookUrl = currentBook.bookUrl
    chapter.highlightRuleMatchesTitleLength = titleLength
    return matches
}

/** 用排版结果里的行文本重建章节纯文本（与上游 HighlightTextBuilder 口径一致） */
private fun chapterPlainText(chapter: TextChapter): String {
    chapter.highlightText?.let { return it }
    val text = HighlightTextBuilder.build(
        chapter.pages.flatMap { page ->
            page.lines.map { line ->
                HighlightTextBuilder.LineInput(line.text, line.isParagraphEnd)
            }
        }
    )
    chapter.highlightText = text
    return text
}

fun ReadBook.highlightRangesOfChapter(chapter: TextChapter): List<HighlightMatcher.Range> {
    val rules = ruleMatchesOfChapter(chapter).map {
        HighlightMatcher.Range(it.start, it.end, it.style, it.applyToTitle, it.applyToBody)
    }
    val titleLength = chapter.layoutTitleLength
    val manual = if (titleLength >= 0) {
        anchoredHighlightsOfChapter(chapter, titleLength).map { (highlight, anchor) ->
            HighlightMatcher.Range(
                anchor.start + titleLength,
                anchor.end + titleLength,
                highlight.styleObj()
            )
        }
    } else {
        emptyList()
    }
    return rules + manual
}

fun ReadBook.upHighlightSpacing(
    chapter: TextChapter,
    ranges: List<HighlightMatcher.Range>,
): Boolean {
    if (ranges.isEmpty()) return true
    val spacing = HighlightSpacing.resolve(chapter, ranges)
    if (spacing == chapter.highlightSpacing) return true

    // 防抖动死循环：setContent→upHighlight→upHighlightSpacing→upContent→setContent…
    // 若 resolve 受重排影响在两种近似状态间反复变化，== 因浮点微差永不相等，
    // 就会无限 post 重排占满主线程，表现为翻页卡住。这里记录上一次请求值，
    // 当新值与它近似相等时只更新数据、不再触发新一轮重排。
    val lastRequest = chapter.highlightSpacingRequest
    if (lastRequest != null && lastRequest.isApproximatelyEqual(spacing)) {
        chapter.highlightSpacing = spacing
        return true
    }
    chapter.highlightSpacing = spacing
    chapter.highlightSpacingRequest = spacing
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        callBack?.upContent(resetPageOffset = false)
    }
    return true
}
