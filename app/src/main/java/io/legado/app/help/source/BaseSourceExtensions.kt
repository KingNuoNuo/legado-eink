package io.legado.app.help.source

import com.script.ScriptBindings
import com.script.SharedGlobalStateHandle
import io.legado.app.data.entities.BaseSource
import io.legado.app.model.SharedJsScope
import io.legado.app.utils.MD5Utils
import kotlin.coroutines.CoroutineContext

/**
 * 移植自支线 `help/source/BaseSourceExtensions.kt`。
 * 本地没有 RssSource / SourceType，故只保留与 JS 单文件书源相关的三个函数。
 */

fun BaseSource.getShareScope(coroutineContext: CoroutineContext? = null): ScriptBindings? {
    return SharedJsScope.getScope(jsLib, coroutineContext)
}

fun BaseSource.getSharedGlobalStateKey(): SharedGlobalStateHandle? {
    val library = jsLib?.takeIf { it.isNotBlank() } ?: return null
    val key = "${MD5Utils.md5Encode(library)}:${javaClass.name}:${MD5Utils.md5Encode(getKey())}"
    return ScriptBindings.getSharedGlobalStateHandle(key)
}

fun BaseSource.clearSharedGlobalState() {
    getSharedGlobalStateKey()?.let(ScriptBindings::removeSharedGlobalState)
}
