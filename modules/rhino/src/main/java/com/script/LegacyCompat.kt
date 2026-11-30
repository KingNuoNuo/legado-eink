package com.script

/**
 * Eink 版兼容层。
 *
 * 本地（Eink 分支）有几十处调用点仍按旧 API 名字写：`SimpleBindings()` + `RhinoScriptEngine.getScriptContext()`。
 * 支线把内核换成了 HtmlUnit core-js 分支后，绑定类型统一为 [ScriptBindings]（本身即 VarScope/TopLevel）。
 * 这里用类型别名把旧名字指到新类型，配合 RhinoScriptEngine.getScriptContext 的成员兼容函数，
 * 让 Eink 侧调用点零改动即可编译，语义与旧版一致（绑定即求值作用域）。
 */
typealias SimpleBindings = ScriptBindings
