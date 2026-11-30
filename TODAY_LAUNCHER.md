# 阅读EINK —— Legado(阅读Pro) 墨水屏桌面二合一魔改说明

基于 `TZYLXS/yuedu-pro`（Legado 3.23.110211 底座，上游包名 `io.legado.pro`，GPL-3.0）改造。
目标：**一台 Android Go / 32 位墨水屏设备，开机即是桌面，点一下就是阅读器**，
全应用固化为纯黑白、零动画、低刷新，去掉一切与这个目标无关的负担。

---

## 1. 它现在是什么

| 项 | 值 |
|---|---|
| 应用名 | 阅读EINK |
| 包名 | `com.eink.yuedu`（可与官方「阅读」共存；上游 `io.legado.pro` 已卸载） |
| 主入口 | `.ui.today.TodayActivity`，`MAIN + HOME + DEFAULT + LAUNCHER` |
| 原启动页 | `WelcomeActivity` 保留为显式阅读入口，不再是应用图标 |
| 桌面 | 按 HOME 回到今日主屏；BACK 不退出桌面 |
| 阅读 | 点「继续读」直接进 `ReadBookActivity`（自动回退到最近在读的书） |
| 最低系统 | Android 7.0 / API 24，目标 33 |
| ABI | `armeabi-v7a`（32 位），`-PtargetAbi=armv7` |

> 换包名会换掉应用身份，旧数据不会自动跟随。本次迁移做法（设备有 root）：
> 先装新包，force-stop 两个包，把 `/data/data/io.legado.pro/.` 与
> `/sdcard/Android/data/io.legado.pro/.` 复制到新包名目录，把
> `shared_prefs/io.legado.pro_preferences.xml` 改名为 `com.eink.yuedu_preferences.xml`，
> `chown` 成新包 UID 后 **`restorecon -R -v /data/data/com.eink.yuedu/`**（务必递归且不要省略）；
> 验证书架/阅读记录正常，再 `cmd package set-home-activity com.eink.yuedu/.ui.today.TodayActivity`
> 并卸载旧包。数据库中没有写死的旧包路径，Provider authority 用 `${applicationId}` 占位会自动跟随。
>
> **坑（踩过）**：`cp -a` 复制出的文件会继承 shell 的泛化 SELinux 标签，
> 只有 `u:object_r:app_data_file:s0` 而丢了 category `:c512,c768`。应用进程无 category 匹配就
> 无权读写该 prefs，SharedPreferences 会**静默回退到默认值**（全屏变"已关闭"、字号变 1.0 倍、
> 阈值变 10 次），点设置也写不进去。迁移后用 `su -c "ls -Z .../shared_prefs/"` 抽查，
> 每个文件都必须是 `app_data_file:s0:c512,c768`；发现缺 category 就 `restorecon -R` 修复并重启应用。

### 主屏与设计稿「改良版 · 分区网格」的对应（2026-11-18 重排）

| 设计稿 | 实装 |
|---|---|
| 11/18 与 08:05 同一行 / 星期三 · 2026 | `tvDateBig` / `tvTime` 横排，`tvWeek` 另起一行 |
| 状态行：5 格电量 + 百分比靠左、WiFi 靠右 | `llBattery` + `tvBattery`(显示 `100%`)，`tvWifiState` 只此一处、去掉重复图标 |
| 时钟区下一条 2dp 主实线 | 分区靠横线/虚线，不再用底色块 |
| 正在读（透明底，无灰块） | 事件级刷新，只在 onResume / onNewIntent 更新 |
| 《凡人修仙传》/ 章节名单行 | `tvBookTitle` / `tvBookMeta`（纯 `durChapterTitle`）|
| 一条细进度线 + 已读 2% · 上次… | `llProgress` 10 段紧贴无间距（浅灰底 + 墨色填充），`tvReadFoot` 单独一行 |
| 主实线 + 分区虚线 | 阅读区上下各一条 `today_dash_line`，六宫格上下各一条 |
| 六宫格 2 列 × 3 行，图标 + 文字 | 继续读(2dp 墨框主格)/书架、书签/传书、发现/设置；1dp 细框、无 Ripple |
| 长按空白 · 手动全刷 | 留白区 `llIdle` 长按 + 上滑 |
| ↑ 上滑 · 全部应用 | 底部提示单行居中，`AppDrawerActivity` 每页 9 行纯文字 |

> 设计稿六宫格末格是「全部」，但底部上滑已是全部应用；你之前要求桌面直达「发现」，
> 且修过「发现返回回书架」，所以第 5 行第 1 格保留「发现」，「全部」仍走底部上滑。

### 书架与发现：墨水屏纯文字行

- `item_bookshelf_list.xml` + style1/style2 两个 `BooksAdapterList.kt` 同步重写。
- 第一行「书名 + 右侧信息」，第二行「当前章节名」(`durChapterTitle`)；去掉了原先的 `▮▯` 十格刻度。
- 右侧信息按书的类型区分：**网文（在线书源）只显示未读章数「新 N」或「更新中」，不显示百分比**；
  **本地导入书（TXT/EPUB，`isLocal`）才显示百分比**——追更书总章数一直在涨，百分比没有意义。
- `item_find_book.xml` 改序号式纯文字行 + 1dp 分隔线，去掉圆角胶囊与旋转 loading。

### 设置与导航：只保留一个入口

原来的「启动器设置」和「阅读 App 设置」是两套并列入口，还要经过带底部导航的
旧主界面才能摸到书架和发现，层次很割裂。现在收敛成：

- **设置中心**：`TodaySettingsActivity` 是唯一设置入口，按分组列全：
  桌面（全刷阈值 / 立即全刷 / 默认桌面）、阅读（**字体大小** / 其他设置）、
  内容（书源 / 替换规则 / 字典 / TXT 目录 / 书签 / 阅读记录）、
  同步与数据（飞牛同步 / 备份与恢复 / 传书服务 / 文件管理）、关于。
  字体大小原是「阅读设置→主题」二级页里唯一的一项，已直接提到这里，点击弹
  `NumberPickerDialog`（8–16 即 0.8–1.6 倍，含「默认」）。
  不再需要先进旧「我的」页再点设置。
- **字号是真·全局**：`fontScale` 写入 `configuration.fontScale`，所有 `sp` 文字都跟随。
  但桌面三件套（`TodayActivity` / `TodaySettingsActivity` / `AppDrawerActivity`）刻意不继承
  `BaseActivity`，原本收不到这个配置。现给三者补 `attachBaseContext()` → `AppContextWrapper.wrap()`
  （只应用字号/语言、不碰主题，保持纯黑白），并监听 `EventBus.RECREATE` 重建。
  `TodayActivity` 额外在 `onResume` 比对 `fontScale`，因为它常驻后台、可能错过重建事件。
  - **桌面字号封顶 1.2 倍**：桌面布局按默认字号设计，全局字号 >= 1.3 时时钟会溢出换行、
    底部提示被挤出。`AppContextWrapper.wrapHome()/getHomeFontScale()` 把桌面体系字号
    `coerceAtMost(1.2f)`，其余页面仍用完整全局字号。实测全局 1.5 倍下桌面时钟单行、底部提示
    可见；全局 0.8 倍下桌面文字等比缩小。封顶值比对用 `getHomeFontScale()`，避免与全局值不等
    导致 `onResume` 反复 rebuild。
- **导航**：`MainActivity` 隐藏底部导航，新增 `EXTRA_START_TAB`（`0`=书架，`1`=发现）。
  桌面「书架」「发现」直接落到对应页，`realPositions` 收敛为书架 + 发现，
  「我的」页不再挂载；返回键直接回桌面（朗读进行中则退到后台，避免中断）。
- 书架与发现之间仍可左右滑动切换，只是不再有底部 tab。
- 「全部应用」从按钮改为底部提示行可点击 + 留白区上滑，两个入口都保留。

### 书架与发现：墨水屏重做

原来书架是「66×90 封面 + 作者图标 + 未读红点 + 旋转 loading + 水波纹」的卡片式列表，
发现页是「圆角胶囊分类标签 + 旋转 loading」，放在电子纸上既糊又拖影。现在改成：

**书架列表**（`item_bookshelf_list.xml`，style1 / style2 共用）

```
全部
────────────────────────────────────────────
凡人修仙传                            新 999+
第五十六章 墨大夫
────────────────────────────────────────────
三体.txt                                 62%
第 128 章 黑暗森林
────────────────────────────────────────────
```

- 两行：书名（17sp 粗）+ 右侧信息；第二行是当前章节名（`durChapterTitle`，13sp）。
- 右侧信息：**网文显示未读「新 N」/「更新中」，本地书才显示百分比**；原先的
  `▮▯` 十格刻度已去掉——追更书总章数一直涨，百分比/刻度都没有意义。
- 删除：封面 `CoverImageView`、作者/进度/最新章节三个图标、未读红点 `BadgeView`、
  旋转加载 `RotateLoading`、`selectableItemBackground` 水波纹。
- 未读数超过 999 显示 `999+`，避免长书把副标题撑爆。

**发现页**（`item_find_book.xml` / `item_fillet_text.xml`）

- 书源行：纯文字 + 1dp 分隔线，右侧细箭头；加载态从转圈改成静态「分类…」。
- 分类标签去掉圆角胶囊背景，改成纯文字 + 右间距，展开后是一段朴素文字网格。

**容器**：书架与发现都禁用下拉刷新（转圈动画在墨水屏上会拖影），刷新改走标题栏菜单；
RecyclerView 去滚动条、关 overscroll、统一 `today_paper` 白底。

> 发现页需要「带发现规则的书源」才有内容。设备上若只导入了正文书源，
> 会显示「当前没有发现源」，这是数据为空，不是 UI 问题。

**搜索框**（`view_search.xml` / `SearchView.kt` / `bg_searchview.xml`，三处搜索页共用）

- 从「灰色圆角药丸 + 灰放大镜 + 标题栏投影」改成 **2dp 纯黑直角框 + 纸白底 +
  深灰线性放大镜 + 墨色光标**，与桌面主格同一套语言。提交按钮 `>` 关闭（键盘自带搜索键）。
- 周边一并 E-Ink 化（新增 `EinkSearch.kt` 工具）：`SearchActivity` / `SearchContentActivity` /
  `ExploreFragment` 的标题栏背景设纯白（TitleBar 仅对半透明背景加 elevation，纯白无投影）、
  列表边缘光晕透明、停止键改纯墨黑底、历史项长按去掉爆炸动画。
  注意不改整体主题——这些页继承 `BaseActivity`，`initTheme()` 会把主题设回 AppTheme.Light。
- 搜索结果项 `item_search.xml` 重写为纯文字两行（书名+来源数 / 作者 / 最新章 / 简介 +
  1dp 分隔线），删封面、绿点、彩色徽章、标签胶囊；`SearchAdapter` 与 `ExploreShowAdapter`
  同步适配新 binding。书内搜索结果去 accent 彩色高亮（改同色加粗）、去 Ripple。
- 搜索范围对话框 `dialog_search_scope.xml` 的 accent 文字/投影/彩色底一并去色。

### 飞牛同步弹窗：改成按钮列表

`FnReaderConfigDialog` + `dialog_fnreader_config.xml` 原本用的是主题强调色输入框
（`ThemeEditText` 带彩色下划线）+ `AccentTextView` 按钮 + 8 个「16sp 粗标题 + 几百字说明」
的纯文字列表，跟今日设置中心的黑白风格不统一。改成：

- 输入框：`EditText` + `today_cell_line`（1dp 边框纸白底），去掉彩色下划线与 `TextInputLayout`。
- 操作按钮（保存 / 测试连接 / 同步 / 取消）：三个等宽 + 底部一个，`today_cell_line` 边框，
  点击走 `EinkRefresh.attachTap`（瞬时反色，无 Ripple）。
- 功能项：8 个按钮行（`item_fn_button.xml`，标题 + 一行小字），说明压成短句；
  `addMethod()` 从「代码 new 两个 TextView + selectableItemBackground」改为 inflate 按钮布局。
- Toolbar 背景由 `primaryColor` 改为纸白，全弹窗零强调色、零填充块。

### 新增文件

```
app/src/main/java/io/legado/app/ui/today/
  TodayActivity.kt          主屏（HOME）
  AppDrawerActivity.kt      全部应用（分页、零滚动）
  TodaySettingsActivity.kt  今日设置（唯一设置入口，分组列表）
  EinkRefresh.kt            分区刷新 / 瞬时反色 / 全刷计数 / EPD 桥接
  TodayGoMode.kt            Android Go / 低 RAM 判定
app/src/main/res/layout/    activity_today.xml / activity_app_drawer.xml
                            activity_today_settings.xml / item_today_app.xml
app/src/main/res/values/    today_colors.xml / today_styles.xml / today_strings.xml
app/src/main/res/drawable/  today_ic_*.xml (8 个线性矢量) + today_block_*.xml
                            + today_row_line.xml
```

新 Activity **刻意不继承工程的 `BaseActivity`**：后者会 `setTheme` 覆盖纯黑白主题、
还会通过 `upBackgroundImage()` 加载用户自定义背景位图（墨水屏大面积位图 = 残影）。

---

## 2. 四项深度裁剪（本次已实装）

### ① 封面功能：移除

| 动作 | 位置 |
|---|---|
| 封面加载改成**不发任何图片请求**，只保留书名文字占位 | `ui/widget/image/CoverImageView.kt` `load()` |
| 删除封面设置页、封面规则配置及其布局 | `CoverConfigFragment.kt`、`CoverRuleConfigDialog.kt`、`pref_config_cover.xml`、`dialog_cover_rule_config.xml` |
| 移除主题设置里的「封面设置」入口 + `ConfigTag.COVER_CONFIG` 分发 | `pref_config_theme.xml`、`ConfigActivity.kt`、`ConfigTag.kt` |
| **物理删除**换封面弹窗整条链路 | `ui/book/changecover/`（Dialog / ViewModel / Adapter）、`dialog_change_cover.xml`、`item_cover.xml`、`menu/change_cover.xml`、`assets/defaultData/coverRule.json` |
| **物理删除**书籍详情/编辑页的封面控件与回调 | `activity_book_info.xml` / `layout-land` / `activity_book_info_edit.xml`、`BookInfoActivity.showCover()`、`coverChangeTo()`、`BookInfoEditActivity` 重写 |
| **物理删除**分组封面选择 | `GroupEditDialog.kt`、`GroupViewModel.addGroup(cover)`、`dialog_book_group_edit.xml` |
| 删除封面搜索 / 换源规则 / 模糊背景 / 自定义封面的位图解码 | `BookCover.kt`（已缩到 30 行）、`BookInfoViewModel.upCoverByRule()`、`AudioPlayActivity.upCover()`、`WelcomeConfigFragment`、`DefaultData.coverRule` |
| 删除封面相关偏好键与配置读取 | `PreferKey`：`useDefaultCover` / `loadCoverOnlyWifi` / `coverShow*` / `defaultCover*`；`AppConfig.useDefaultCover`、`loadCoverOnlyWifi` |
| 删除冷启动的封面位图初始化 | `App.kt`（`BookCover.toString()`） |
| 删除主题切换时的默认封面解码 | `ThemeConfig.applyDayNight()` |

书籍详情页同时去掉了「模糊封面背景 + 50% 黑色遮罩 + 深色 TitleBar」，
改为纯白底浅色标题栏 —— 原来的灰底白字在电子纸上对比度很差。

**为什么仍保留 `CoverImageView` 这个类和 Glide 依赖**：12 个 layout 里写死了
`<io.legado.app.ui.widget.image.CoverImageView>`，13 个 adapter 调 `ivCover.load(...)`；
硬删会同时触发 AAPT 资源链接失败和 `Unresolved reference`。
更关键的是 `AnalyzeUrl.kt` 用 `GlideUrl` 给书源图片补 Cookie/Header，
`help/glide/**` 还被书源验证码、正文插图查看器、RSS 缩略图、朗读通知栏使用 ——
**删 Glide 依赖会让 16 个 Kotlin 文件编译失败**。
所以做法是「控件退化成只画书名的纯文字占位块、图片请求全关、依赖留着」。

### ② 翻页动画 / 文字颜色 / 背景：移除并固化

| 动作 | 位置 |
|---|---|
| 阅读样式弹窗删掉整块翻页动画 RadioGroup **和「文字/背景样式」方案列表** | `dialog_read_book_style.xml` + `ReadStyleDialog.kt`（重写，删 `StyleAdapter`） |
| **物理删除**背景/文字色配置弹窗及其依赖 | `BgTextConfigDialog.kt`、`BgAdapter.kt`、`dialog_read_bg_text.xml`、`item_bg_image.xml`、`item_read_style.xml` |
| **物理删除**取色器全部代码与依赖 | `lib/prefs/ColorPreference.kt`、`TipConfigDialog` 的页眉页脚取色、`ReadBookActivity` 的 `ColorPickerDialogListener` / `onColorSelected`、`build.gradle` 的 `com.jaredrummler:colorpicker` |
| **物理删除**翻页动画设置入口 | `menu/book_read.xml` 的 `menu_page_anim`、`BaseReadBookActivity.showPageAnimConfig()`、`AutoReadDialog` 设置按钮 + `dialog_auto_read.xml` |
| `ReadBookConfig.pageAnim` 恒 `PageAnim.noAnim(4)` | `ReadBookConfig.kt` |
| `ReadBook.pageAnim()` / `Book.getPageAnim()` 恒 4 | `ReadBook.kt` / `Book.kt` |
| `curTextColor()` 恒 `Color.BLACK`，`curBgDrawable()` 恒纯白 | `ReadBookConfig.Config` |
| 背景类型 / 背景图 / 文字颜色 / 状态栏图标的 setter 全部空实现 | `ReadBookConfig.Config` |
| 删除 14 张 `assets/bg/*.jpg`（约 1.1 MB） | `app/src/main/assets/bg/` |
| `ThemeConfig.getBgImage()` 恒返回 null，不再解码背景位图 | `ThemeConfig.kt` |
| 背景/文字颜色设置入口整条删除 | `BaseReadBookActivity.showBgTextConfig()` 已删，阅读样式弹窗里不再有任何配色入口 |
| 所有 View 动画时长无条件归零 | `AnimationExtensions.loadAnimation()` |
| 阅读菜单进出动画默认关闭 | `ReadMenu.runMenuIn/out` |
| 默认配置改为白底 / 黑字 / 无动画 | `ReadBookConfig.Config` 默认值 |

> 7 个 `PageDelegate` 类和 `ReadView.upPageAnim()` 必须保留：它们是翻页主链路，
> 删任何一个都会 `Unresolved reference` 且无法翻页。固化后 `when` 恒落到
> `NoAnimPageDelegate`。

### ③ 主题模式：去除设置，默认 E-Ink

| 动作 | 位置 |
|---|---|
| `AppConfig.isEInkMode` 改 `const val = true`，删偏好监听赋值 | `AppConfig.kt` |
| `isNightTheme` 恒 false（getter/setter 都固化） | `AppConfig.kt` |
| `ThemeConfig.getTheme()` 恒 `Theme.EInk`；`applyTheme()` 只留纯黑白分支 | `ThemeConfig.kt` |
| `initNightMode()` 恒 `MODE_NIGHT_NO` | `ThemeConfig.kt` |
| 删除「我的」里的主题模式选择项与监听 | `pref_main.xml` + `MyFragment.kt` |
| 删除夜间模式菜单 | `res/menu/theme_config.xml` |
| 删除夜间资源 | `res/values-night/` |
| 删除今日设置里的「墨水屏模式」开关 | `TodaySettingsActivity.kt`（E-Ink 已编译期固化，无需开关） |
| 删除 `themeMode` 偏好键及备份忽略逻辑 | `PreferKey.themeMode`、`BackupConfig.ignoreThemeMode` / `ignoreKeys` / `ignoreTitle` |
| 删除主屏启动时写 `themeMode` 的兜底 | `TodayActivity.ensureEinkMode()` 整段删除 |

`Theme.kt` 枚举五个值全部保留：`BaseActivity` / `VMBaseActivity` / `MenuExtensions` /
`WelcomeActivity` / `BookInfoActivity` / `AudioPlayActivity` 共 8 处引用。

### ④ 主题设置页：只留字体大小

`pref_config_theme.xml` 从 20 项精简到 1 项 `fontScale`；
`ThemeConfigFragment.kt` 从 322 行重写为约 50 行（只处理 `NumberPickerDialog` 字号）。
被移除的：图标切换、启动页样式、沉浸式状态栏、导航栏阴影、封面设置、主题列表、
8 个取色器、白天/夜间背景图、两套主题方案保存。

配套的**死代码也一并物理删除**：6 个禁用的 `Launcher1..6` 启动器别名（Manifest +
`WelcomeActivity` 类声明）、`LauncherIconHelp.kt`、`PreferKey.launcherIcon`、
备份恢复里的 `changeIcon()` 调用、`array_values.xml` 的 `icons` / `theme_mode_v` 数组、
`mipmap-anydpi-v26/launcher1..6.xml` 与 8 个不再被引用的备用图标矢量。

> 注意区分两个「字号」：主题页的 `fontScale` 是全局 UI 缩放（保留）；
> 阅读正文的 `ReadBookConfig.textSize` / `dsbTextSize` 是另一套（保留，排版依赖）。

---

## 3. Android Go / 低内存适配

### 自动生效的轻量路径

`TodayGoMode.isGo()` = `BuildConfig.GO_MODE`（`-PgoMode=true`）**或**
`ActivityManager.isLowRamDevice()`（Android Go 恒 true）。命中后 `App.onCreate()` 跳过：

| 关闭的冷启动重活 | 原开销 |
|---|---|
| `Cronet.preDownload()` | 本分支无 `CronetLoader` 类，纯反射空操作，已直接删 |
| `installGmsTlsProvider()` | Go 设备无 GMS，反射必然失败 |
| `ChineseUtils.preLoad(...)` | 1.11 MB 词典载入 Trie，堆占用数 MB～十余 MB |
| `AppWebDav.downloadAllBookProgress()` | **默认开启**、冷启动全量 `bookDao.all` + 逐本网络请求 |
| `BookHelp.clearInvalidCache()` | 全量载入书架 + 遍历删除缓存目录 |
| `RuleBigDataHelp.clearInvalid()` / `Backup.clearCache()` | 磁盘遍历 |
| `cacheDao.clearDeadline` / `searchBookDao.clearExpired` | SQLite delete |
| `SourceHelp.adjustSortNumber()` | 聚合查询 |
| 封面位图初始化 | 解码默认封面 Drawable |

保留：崩溃处理、通知渠道、`applyDayNight`（已去掉封面解码）、LiveEventBus、
生命周期监听、`AppConfig` 偏好监听、`DefaultData.upVersion()`（首次导入默认书源）、
OkHttp URL handler。

**为什么这件事重要**：桌面是常驻 HOME 进程，Go 设备内存紧张时会被回收，
每次按 HOME 都重跑 `Application.onCreate`。上面这些活原本每次切回桌面都可能重来一遍。

### 构建期轻量项（`-PgoMode=true`）

- `resConfigs "zh"`：只保留中文资源，省约 470 KB 资源表（原 7 套语言）
- `BuildConfig.GO_MODE = true`：强制走轻量路径
- 输出文件名加 `-go` 后缀
- `packaging.jniLibs.useLegacyPackaging = true` 与 Manifest `extractNativeLibs=true` 一致，
  32 位老设备从 APK 解出 `.so`，不走直接映射

### 传书服务

`WebService` 在 Android 8.1+ / Go 上后台启动服务受限，主屏点击「传书」时走
`startForegroundService`（服务 `onCreate` 即 `startForeground`，安全）。
**请从桌面前台点击，不要在后台触发。**

---

## 4. 「阅读」里还有哪些偏重功能可以砍（三档清单）

实测基线（`dist/*.apk`）：armv7 包 **18.7 MB**、6 个 dex 合计约 31.4 MB、
`libarchive-jni.so` 1.57 MB / `librenderscript-toolkit.so` 252 KB /
`libimage_processing_util_jni.so` 21 KB；`assets/web` 1.2 MB、`assets/bg` 1.1 MB。

### 档 1 · 只改初始化/默认值，零编译风险（**本次已做**）

- 冷启动 WebDAV 全量进度同步、词典预载、缓存清理链、Cronet 空反射、封面初始化
- `assets/bg`（1.1 MB）、多语言资源、夜间资源
- 并发默认值建议再降：`AppConfig.threadCount` 16→2~4、`bitmapCacheSize` 50→8~16、
  `preDownloadNum` 10→0~2；`syncBookProgress` 默认改 false
- `useDefaultCover` / `loadCoverOnlyWifi` 等封面开关已随封面功能整体删除
- `auto_refresh` 保持默认 false
- 保证 `FnReaderBridgeBootReceiver` 的 `KEY_BRIDGE` 默认 `"0"`（唯一具备开机自启的常驻前台服务）

### 档 2 · 依赖级裁剪（**第二轮已落地一半**）

| 可砍 | 收益 | 状态 |
|---|---|---|
| renderscript toolkit | 252 KB `.so` | ✅ 已删，`Bitmap.resizeAndRecycle` 改 `createScaledBitmap` |
| markwon 4 件 | ~0.2 MB | ✅ 已删，帮助/更新日志降级纯文本 |
| `MultiDexApplication` + multidex | 少一个 AAR | ✅ 已删，minSdk 24 原生支持 |
| 欢迎页死代码 + `splash_feiniu.jpg` | 282 KB 图 + 整套 Activity | ✅ 已删，`TodayActivity` 是唯一入口 |
| Rhino 多语言 properties | ~60 KB | ✅ `packaging` 排除 |
| R8 裁剪（`-Pr8=true`） | **2.62 MB** | ✅ 已验证可编译，见第 5 节 |
| `me.zhanghai.android.libarchive` | **1.57 MB `.so`** | ✅ 已删：`ArchiveUtils` 改用 `java.util.zip`，只支持 zip/epub |
| media3 / ExoPlayer 整栈 | **APK −1.08 MB（R8 版 12.34 → 11.26 MB），dex 少 2128 个类** | ✅ 已删：听书模块物理移除，在线朗读改用系统 `MediaPlayer` |
| `tc/` 简繁词典 + quick-transfer | 1.18 MB + dex | ⬜ 待定：繁简转换失效（书源 JS 的 `t2s/s2t` 也会失效） |
| `assets/web/vue` | **675 KB** | ✅ 已删：电脑端书架/书源管理失效，`uploadBook` 传书页保留 |
| zxing-lite | ~0.3 MB | ⬜ 待定：扫码导入书源 / 二维码失效 |
| RSS 模块（41 个 kt） | **dex + 26 个资源 + 4 张表** | ✅ 已删：订阅、收藏、阅读记录整块移除，DB 升到 v72 |
| `assets/dtd` | 345 KB | ⬜ 不建议：严苛 EPUB 可能解析失败 |
| `assets/help` | 161 KB | ⬜ 不建议：书源编辑帮助页会空白 |

> ⚠️ 直接删依赖但代码里还有 import 会立刻编译失败：
> `flexbox`（还会导致 15 个 layout 的 AAPT 链接失败）、`androidsvg-aar`（`SvgUtils.kt`）、
> `androidx.webkit`（`WebSettingsExtensions.kt`）、`viewpager2`（`MainActivity` 骨架）。

### 档 3 · **绝对不能删**（书源解析 / 正文读取核心链路）

`modules:rhino`（JS 规则引擎，corejs 分支）、`org.jsoup`、`json-path`、`JsoupXpath`、
`hutool-crypto`（书源 JS 的 AES/MD5/RSA）、`commons-text`（正文反转义）、
`quick-transfer-core`（正文简繁转换，**依赖必须留，只关 preLoad**）、
Glide 至少 `GlideUrl`、OkHttp、Gson、Room、协程、LiveEventBus、
`modules:book`（epublib）、`AnalyzeUrl.kt`、`BookHelp.saveImage()`、
`ImageProvider.kt`（章节插图，不是封面）、`ui/book/read/page/**` 全部。

---

## 5. 构建

### 环境

JDK 17、Android SDK platform 34 / build-tools 34.0.0、Gradle 8.3（wrapper 自动下载）。
本机验证用的 SDK 在 `D:/workbuddy/eink/.android-sdk`，也可用自己的：

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
```

### 命令

```bash
# 32 位 Android Go 版（保守，不裁剪）
./gradlew :app:assembleAppRelease -PtargetAbi=armv7 -PgoMode=true

# 32 位 Android Go + R8 裁剪（最小，推荐；产物多一个 -r8 后缀）
./gradlew :app:assembleAppRelease -PtargetAbi=armv7 -PgoMode=true -Pr8=true

# 只想编译调试包
./gradlew :app:assembleAppDebug -PtargetAbi=armv7 -PgoMode=true
```

Windows 用 `gradlew.bat` 或 `scripts\build_today_armv7.bat`；
脚本后面加 `r8` 参数即可产出裁剪版（`build_today_armv7.bat r8`）。
产物：`app/build/outputs/apk/app/release/yuedu_pro_app_<版本>-armv7-go[-r8].apk`。

**签名**：原仓库 `keystore/yuedu.jks` 不入库。本次已把 `app/build.gradle` 改成
「有 keystore 用正式签名，没有就回退 debug 签名」，因此开箱即可产出可安装 APK；
正式发布请放入自己的 keystore 并改 `signingConfigs`。

### 安装与设为默认桌面

```bash
adb install -r app/build/outputs/apk/app/release/*-armv7-go.apk
adb shell cmd package set-home-activity com.eink.yuedu/.ui.today.TodayActivity
```

或者在 设置 → 应用 → 默认应用 → 主屏幕 里选「阅读EINK」。
部分 Android Go 定制系统锁了默认桌面，此时用上面的 `cmd package` 命令兜底。

### 32 位验证

```bash
# 用 SDK 里的 aapt2 查包内 ABI
$ANDROID_HOME/build-tools/34.0.0/aapt2 dump badging <apk> | grep -E "sdkVersion|targetSdkVersion|native-code|application-label"
adb shell getprop ro.product.cpu.abi          # 设备侧应为 armeabi-v7a
adb shell getprop ro.build.version.sdk        # Go 设备常见 27+
```

期望看到 `sdkVersion:'24'`、`native-code: 'armeabi-v7a'`、label「阅读EINK」。
`extractNativeLibs=true` 会让 32 位设备安装后再存一份 `.so`（约 1.85 MB），
这是兼容性取舍；若设备确认支持 unaligned 直接映射，可关掉省这份空间。

### 本机实测结果（2026-11-18）

```
./gradlew :app:assembleAppDebug :app:assembleAppRelease -PtargetAbi=armv7 -PgoMode=true
→ BUILD SUCCESSFUL，Debug / Release 两套 Kotlin 均编译通过
```

| 产物 | 路径 | 大小 |
|---|---|---|
| **Release · R8 裁剪版（最推荐）** | `dist/yuedu_pro_app_2.6.18.2-armv7-go-r8.apk` | **9.99 MB** |
| Release · 保守版（不开裁剪） | `dist/yuedu_pro_app_2.6.18.2-armv7-go.apk` | 11.96 MB |
| Debug | `app/build/outputs/apk/app/debug/yuedu_pro_app_2.6.18.2-armv7-go.apk` | 本轮未复测（原 20.4 MB） |

`aapt2 dump badging` 实测：

```
package: name='com.eink.yuedu' versionName='2.6.18.2'
sdkVersion:'24'   targetSdkVersion:'33'
application-label:'阅读EINK'
launchable-activity: name='io.legado.app.ui.today.TodayActivity'   ← 唯一启动器入口
native-code: 'armeabi-v7a'      ← 32 位，无 arm64 混入
locales: '--_--' 'zh'          ← -PgoMode=true 只留中文资源
```

Manifest 中 `TodayActivity` 的 intent-filter 含 `MAIN + HOME + DEFAULT + LAUNCHER`；
`zipalign -c 4` 校验通过；包内 `assets/bg` 与 `coverRule.json` 均为 0 条。
APK 内只剩 2 个 armeabi-v7a `.so`：`libarchive-jni.so` 1.57 MB 与
`libimage_processing_util_jni.so` 21 KB（renderscript 的 252 KB 已随封面模糊一起去掉）。

R8 版额外确认：`org.mozilla.javascript.Context`、`com.google.gson.Gson`、
`com.jayway.jsonpath.JsonPath`、`org.jsoup.Jsoup`、`io.legado.app.model.ReadBook`
等反射入口仍在 dex 中；dex 从 31.1 MB 降到 23.0 MB，资源从 1296 个文件降到 1211 个。

移除听书模块后额外确认：

- dex 中 `Landroidx/media3/` 与 `AudioPlayService` 引用均为 **0 条**，类总数 24644 → 21977（少 2667 个）。
- `HttpReadAloudService` 改用系统 `android.media.MediaPlayer` 播本地 mp3 队列，
  **MD5 内容寻址缓存与「播第 N 段时预取第 N+1 段」的顺序预取全部保留**，
  并新增按句切分（40–160 字/片）以降低微软在线 TTS 的首字延迟。
- 删除文件：`help/exoplayer/`、`service/AudioPlayService.kt`、`model/AudioPlay.kt`、
  `ui/book/audio/`（3 个 kt）、`layout/activity_audio_play.xml`、`menu/audio_play.xml`。
- 保留：`androidx.media:media:1.6.0`（通知栏 MediaStyle 与 AudioFocus）、
  `TTSReadAloudService`（系统 TTS 朗读）、`BookType.audio` 与 `Book.isAudio`
  （书源与数据库字段，仅去掉「点开跳到播放页」的分支）。

第四轮（libarchive / Vue 管理页 / RSS）：

- **libarchive**：删依赖与 `LibArchiveUtils.kt`，`ArchiveUtils` 改用 `java.util.zip` 流式解压；
  `archiveFileRegex` 收敛为只匹配 `.zip`；`JsExtensions` 移除 `getRar*` / `get7z*` 六个书源 JS API。
  影响：本地 rar/7z/tar 导入失效，zip/epub 正常；依赖 `java.getRarStringContent` 的书源会返回空串。
- **assets/web/vue**：删 675 KB，`web/index.html` 去掉「书架 / 书源 / 订阅源」入口，只留「传书」；
  `HttpServer` 本身是静态目录服务，无需改路由。
- **RSS**：删 41 个 kt（`model/rss`、`ui/main/rss`、`ui/rss`、`RssSourceController`、
  `RssSourceDebugWebSocket`）、26 个 layout/menu/drawable、`rssSources.json`、`SourceMRssHelp.md`，
  以及 `RssSource/RssArticle/RssStar/RssReadRecord` 四个实体与三个 DAO。
  DB `version 71 → 72`，新增 `migration_71_72` 执行 `DROP TABLE IF EXISTS` 四张表；
  同步清理 `AppDatabase.onOpen` 的 `rssSources` 更新语句、底部导航第 3 个 tab、
  `showRss` 开关、默认首页 `rss` 选项、备份/恢复的 rss 段、`ReaderProvider` 的 rss URI。
  **注意**：`activity_web_view.xml` 原用 `ui.rss.read.VisibleWebView`，已换成标准 `WebView`，
  否则浏览器页会一起失效。

> ⚠️ 当前 Release 包用的是 **debug 签名**（`CN=Android Debug`），因为仓库里没有
> `keystore/yuedu.jks`。自用安装没问题，分发/上架前务必换成自己的正式签名。

---

## 6. 真正的电子纸刷新（可选进阶）

标准 Android **没有** EPD 刷新 API。当前实现能做到的是：把重绘限制在单个 View 的
脏矩形（`EinkRefresh.partial()`）、累计 N 次局部刷新后整屏重绘一次、长按手动全刷。
接入厂商 SDK 才能拿到 A2 / GC16：

```kotlin
// 在 App.onCreate() 或今日主屏初始化时注入
EinkRefresh.epdBridge = object : EinkRefresh.EpdBridge {
    override fun refresh(view: View, full: Boolean) {
        // 例：文石/Onyx
        // EpdController.invalidate(view, if (full) UpdateMode.GC16 else UpdateMode.A2)
        // 其它厂商换成各自的 EpdManager / RefreshController 即可
    }
}
```

今日设置里可调「全刷阈值」（5 / 8 / 12 / 20 次局部刷新）。

---

## 7. 已知限制

- 应用抽屉靠 `<queries>` 的 MAIN+LAUNCHER 声明拿到列表（未用 `QUERY_ALL_PACKAGES`）；
  极少数定制 ROM 可能隐藏部分应用。
- 「传书」依赖 `WebService`，Go 设备上请在桌面前台点击。
- 阅读器内部的书架/书源管理页仍是 Legado 原 UI，只是配色被固化为纯黑白；
  本次未重写这些页面，只砍掉了设置项与重初始化。
- `CoverImageView`（已退化为纯文字占位块）、`BookCover`（已缩到只提供默认占位图）、
  7 个 `PageDelegate`、`Theme` 枚举等保留了骨架，原因见第 2 节，都是编译链路约束，不是遗漏。
- `ContentProvider` 的 `book/cover/query` 接口为第三方兼容保留，只会返回默认占位图。
- 未做真机验证（本机无设备）；编译与产物验证结果见交付说明。

## 8. 许可证

上游 Legado / yuedu-pro 为 **GPL-3.0**。本魔改版属衍生作品，
分发二进制时必须同时提供对应源码并沿用 GPL-3.0；`LICENSE` 已随仓库保留。
