package io.legado.app.ui.book.read.page.api

abstract class PageFactory<DATA>(protected val dataSource: DataSource) {

    abstract fun moveToFirst()

    abstract fun moveToLast()

    abstract fun moveToNext(upContent: Boolean): Boolean

    abstract fun moveToPrev(upContent: Boolean): Boolean

    abstract val nextPage: DATA

    abstract val prevPage: DATA

    abstract val curPage: DATA

    abstract val nextPlusPage: DATA

    abstract fun hasNext(): Boolean

    abstract fun hasPrev(): Boolean

    abstract fun hasNextPlus(): Boolean

    /** 资源刷新中（上游新增，Eink 侧恒为 false） */
    open val isRefreshingResources: Boolean get() = false
}