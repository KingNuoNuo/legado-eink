# third_party 说明（maven 本地仓库）

## htmlunit-core-js 5.3.0-legado.4

支线 fork 的 Rhino（HtmlUnit core-js 分支）构件，未发布到 Maven Central，
按上游做法内置在仓库里，由 `settings.gradle` 的
`maven { url = uri("$rootDir/third_party/maven") }` 解析。

- 构件：`htmlunit-core-js-5.3.0-legado.4.jar`（1900654 字节）
- 校验与来源：见同目录 `SOURCE.md`（SHA-256 `d720f342…`，对应源码 revision 也在里面）
- **当前为上游原始二进制，未做任何本地修改。**

## 历史：曾经的 VarHandle 补丁（已撤销）

Eink 分支最初保持 `minSdk 24`，而该构件的
`org.htmlunit.corejs.javascript.SlotMapOwner$ThreadedAccess` 用
`java.lang.invoke.VarHandle` 做槽位表 CAS，D8/R8 在 min-api < 26 时会直接失败：

```
D8: MethodHandle.invoke and MethodHandle.invokeExact are only supported
starting with Android O (--min-api 26)
```

当时的做法是用 stub 源码重编那一个 class，把 CAS 换成 `synchronized` 后替换进 jar。

**现在 `minSdk` 已提升到 26（Android 8.0+），补丁不再需要**：
`third_party/patch-src`、`third_party/patch-out` 已删除，jar 恢复为上游原始二进制。
如果将来需要回退到 minSdk 24，可以按上面的思路重新打补丁，或直接使用
`orig-backup` 之外的方案——注意此时必须重新处理 VarHandle 那条路径。
