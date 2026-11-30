package io.legado.app.model.jsSource

import androidx.collection.LruCache
import com.script.CompiledScript
import com.script.ScriptBindings
import com.script.buildScriptBindings
import com.script.rhino.RhinoContext
import com.script.rhino.RhinoScriptEngine
import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.BookSource
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.CacheManager
import io.legado.app.help.JsExtensions
import io.legado.app.help.http.CookieStore
import io.legado.app.help.source.getShareScope
import io.legado.app.utils.GSON
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.htmlunit.corejs.javascript.Context
import org.htmlunit.corejs.javascript.NativeJSON
import org.htmlunit.corejs.javascript.Scriptable
import org.htmlunit.corejs.javascript.ScriptableObject
import org.htmlunit.corejs.javascript.Undefined
import org.htmlunit.corejs.javascript.VarScope
import org.htmlunit.corejs.javascript.Wrapper
import org.htmlunit.corejs.javascript.Function as JsFunction
import kotlin.coroutines.CoroutineContext

/**
 * 纯 JS 单文件源执行器（移植自支线 `model/jsSource/JsSourceEngine.kt`）。
 *
 * Eink 裁剪点：
 * - 去掉 `BatchContentContext` / `callContentBatch`（本地无批量正文上下文，脚本缺 getContentBatch 时走单章）
 * - 共享作用域改走本地 `BaseSource.getShareScope(coroutineContext)`，不再单独取 crypto scope
 * 每次调用新建 scope（并发隔离）：绑定 → 挂共享原型 → eval 主脚本 → eval 调用表达式。
 */
class JsSourceEngine(
    private val source: BookSource,
    private val coroutineContext: CoroutineContext? = null,
) : JsExtensions {

    override fun getSource(): BaseSource = source

    /** 调用顶层函数并归一化返回值;函数缺失抛出明确错误 */
    fun callFunction(name: String, args: List<Pair<String, Any?>>): String? {
        val scope = buildScope(args)
        if (ScriptableObject.getProperty(scope, name) !is JsFunction) {
            throw NoStackTraceException("JS源缺少函数 $name")
        }
        val callExpr = "$name(${args.joinToString(", ") { it.first }})"
        val raw = compile(callExpr).eval(scope, coroutineContext)
        return normalizeJsResult(raw, coroutineContext)
    }

    /** 调用可选顶层函数:缺失返回 null(单次 eval,不做 hasFunction 预探测) */
    fun callFunctionIfExists(name: String, args: List<Pair<String, Any?>>): String? {
        val scope = buildScope(args)
        if (ScriptableObject.getProperty(scope, name) !is JsFunction) {
            return null
        }
        val callExpr = "$name(${args.joinToString(", ") { it.first }})"
        val raw = compile(callExpr).eval(scope, coroutineContext)
        return normalizeJsResult(raw, coroutineContext)
    }

    private fun buildScope(args: List<Pair<String, Any?>>): ScriptBindings {
        val mainJs = source.mainJs
        if (mainJs.isNullOrBlank()) throw NoStackTraceException("mainJs 为空,不是JS源")
        val bindings = buildScriptBindings { b ->
            b["java"] = this
            b["source"] = source
            b["sourceApi"] = source
            b["baseUrl"] = source.getKey()
            b["cookie"] = CookieStore
            b["cache"] = CacheManager
            args.forEach { (k, v) -> b[k] = v }
        }
        val shared = source.getShareScope(coroutineContext)
        val scope = if (shared == null) {
            RhinoScriptEngine.getRuntimeScope(bindings)
        } else {
            bindings.apply { chainTo(shared) }
        }
        compile(mainJs).eval(scope, coroutineContext)
        return scope
    }

    companion object {

        /**
         * 主脚本与调用表达式共用的编译缓存。挂在 companion object 上被所有实例共享，
         * 用 androidx LruCache（内部方法自带 synchronized）承载并发。
         */
        private val scriptCache = LruCache<String, CompiledScript>(64)

        private fun compile(js: String): CompiledScript {
            scriptCache[js]?.let { return it }
            return RhinoScriptEngine.compile(js).also { scriptCache.put(js, it) }
        }

        /**
         * JS 返回值归一化：String 原样；null/Undefined→null；
         * NativeObject/NativeArray 等 Scriptable 走引擎自身 JSON.stringify；
         * 其余包装对象走 GSON。
         */
        fun normalizeJsResult(result: Any?, coroutineContext: CoroutineContext? = null): String? {
            var value = result
            if (value is Wrapper) value = value.unwrap()
            return when {
                value == null || value is Undefined -> null
                value is String -> value
                value is CharSequence -> value.toString()
                value is Scriptable ->
                    stringifyScriptable(value, coroutineContext) ?: GSON.toJson(value)

                else -> GSON.toJson(value)
            }
        }

        private fun stringifyScriptable(
            value: Scriptable,
            coroutineContext: CoroutineContext? = null,
        ): String? {
            val topScope = value.parentScope?.let { ScriptableObject.getTopLevelScope(it) }
                ?: return null
            val cx = Context.enter() as RhinoContext
            val previousCoroutineContext = cx.coroutineContext
            val previousAllowScriptRun = cx.allowScriptRun
            if (coroutineContext != null && coroutineContext[Job] != null) {
                cx.coroutineContext = coroutineContext
            }
            cx.allowScriptRun = true
            cx.recursiveCount++
            try {
                cx.checkRecursive()
                val raw = try {
                    NativeJSON.stringify(cx, topScope, value, null, null)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw NoStackTraceException("JS返回值 JSON.stringify 失败: ${e.message}")
                }
                return RhinoScriptEngine.unwrapReturnValue(raw) as? String
            } finally {
                cx.recursiveCount--
                cx.allowScriptRun = previousAllowScriptRun
                cx.coroutineContext = previousCoroutineContext
                Context.exit()
            }
        }
    }
}

/** 供编译期提醒：VarScope 是引擎 eval 的作用域类型 */
internal typealias JsScope = VarScope
