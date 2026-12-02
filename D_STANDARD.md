# 阅读EINK · D 统一视觉标准

目标：所有「菜单 / 弹窗 / 页面」共用同一套视觉规则，不各写一套，避免风格杂乱。

## D 标准定义

统一交互行高：48dp（弹窗设置项、调节行、按钮行、阅读器菜单）；列表页 L / 设置页 G 的既有行高保持各自标准。

统一结构行高：

| 部件 | 行高 | 说明 |
|---|---|---|
| 面板标题栏 | 32dp | 界面/边距/信息/朗读/D 菜单，含其下 2dp 下划线另计 |
| D 菜单列表项 | 32dp | `EinkDMenu` 的 items（右上角菜单） |
| 调节行、按钮行、设置项 | 48dp | 弹窗内可点按行，容纳 40dp 图标框与 24dp 图标 |

统一字号（sp）：

| 层级 | 部件 | 字号 |
|---|---|---|
| L1 | 面板标题 | 17sp 加粗 |
| L2 | 标签页（正文/页眉/页脚） | 16sp |
| L3 | 分组小标题、调节行（DetailSeekBar 标题与数值） | 15sp |
| L4 | 列表项文字、D 菜单列表项、信息弹窗选项行 | 14sp |
| 按钮 | 顶行六按钮、单选按钮、朗读面板底部按钮、所有按钮 | 16sp |
| 朗读面板 | 上/下章、定时、语速、数值、跟随系统 | 14sp |

统一图标：

| 部件 | 规范 | 资源 |
|---|---|---|
| 图标本体 | 24dp vector，一律 `scaleType="center"` 不拉伸 | `ic_reduce` / `ic_add` / `ic_toc` / `ic_play_24dp` 等 |
| 独立图标按钮容器 | 40×40dp（播放、±、上下句），单位一律 dp，不用 sp | `bg_touch_frame` |
| 内嵌图标（按钮文字旁） | 24dp | `dialog_read_aloud.xml` / `view_read_menu.xml` |
| 点按区域 | 所在 48dp 整行或 40dp 图标框，与图标本体大小分离 | — |

统一开关类控件：

| 控件 | 视觉尺寸 | 点按区 | 说明 |
|---|---|---|---|
| 胶囊开关 ThemeSwitch | drawable 44×24dp（vector 固定，不拉伸） | 48dp 高 | 带文字标签的可保持 `match_parent` / `weight`，不强行收窄 |
| 勾选框 SmoothCheckBox | 24×24dp（自绘，尺寸=控件尺寸） | 外层 48dp 行 | 不设 minHeight，避免拉伸圆 |
| 勾选框 ThemeCheckBox | 系统 button drawable | `minHeight=48dp` | — |
| 单选 RadioButton | 系统圆点 24dp | `minHeight=48dp` 或 48dp 固定行 | — |
| 偏好胶囊（G 风格） | 48×48dp | 48dp | `preference_widget_eink_capsule.xml`，不在 D 内 |

> 阅读器底栏 13–20sp 属独立视觉层级（符号最大、辅助最小），不在本规范内。

| 元素 | 规范 | 资源 |
|---|---|---|
| 弹层/面板外框 | 4dp 圆角 + 2dp 纯黑描边 + 纸白底 | `bg_eink_panel_d.xml` |
| 标题下划线 | 标题栏下方 2dp 纯黑线 | `bg_eink_title_underline.xml` |
| 标题文字 | 一律 17sp 加粗（BOLD）：`ToolbarTitle` 样式 + 各代码/布局标题 | `styles.xml` / `EinkDMenu` / 各 dialog |
| 列表项 | D 菜单列表项 32dp；4dp 圆角黑描边常态、按下整行反色（黑框行）；分隔线行属于 L/G 标准，不在 D 内 | `bg_eink_item_d.xml` |
| 搜索框/输入框 | 4dp 圆角 + 2dp 黑描边 + 纸白底 | `bg_searchview.xml` / `bg_eink_field_d.xml` |
| 触控反馈 | 按下 4dp 圆角黑框或整行反色，无 ripple/缩放 | `bg_touch_frame_d.xml` / `EinkRefresh` |
| 遮罩 | 一律关掉（F20），无阴影、无渐变 | `window.setDimAmount(0f)` |

### 标题栏右侧「状态位」（朗读面板起用）

标题行从「一行标题」升级为「左标题 + 右状态位」时按这套走，别再各写一套：

| 元素 | 规范 | 资源 |
|---|---|---|
| 标题行容器 | 32dp 高，横排，`gravity=center_vertical`，中间用 `Space weight=1` 顶开 | — |
| 标题 | 仍为 17sp 加粗，贴左 | — |
| 状态胶囊 | 22dp 高、1dp 纯黑描边、3dp 圆角、14sp、`minWidth=52dp`、左右内边距 8dp | `bg_tts_state_pill.xml` |
| 状态胶囊（异常） | 同上换黑底反白，文字 14sp 白色 | `bg_tts_state_pill_error.xml` |
| 细进度条 | 96×10dp，1dp 纯黑描边轨道，内里 6dp；黑＝已完成，灰＝已就绪，空槽＝未开始 | `AloudBufferBar`（自绘，单 Canvas 出图，避免墨水屏分块刷新错位） |
| 异常提示条 | 36dp 高、黑底反白、圆角 3dp，压在标题下划线下方；默认 `gone`，仅异常时出现；右侧「重试」72×32dp、白描边 | `bg_tts_error_strip.xml` / `bg_touch_frame_inverse.xml` |

> 现状实例：`dialog_read_aloud.xml` 的音频缓冲进度位（见 `朗读缓冲进度改版.md`）。
> 关键约束：状态位只读内存快照 + 局部刷新（`EinkRefresh.partial`），不在观察者里扫盘或查库。


## 统一入口（改一处覆盖一大类）

| 菜单/弹窗种类 | 统一入口 | 覆盖 |
|---|---|---|
| 所有 `alert{}` / `selector{}` 弹窗 | `AndroidAlertBuilder.noDim()` → `applyDStyle()` | 60+ 处 |
| 所有 Preference 二级弹窗（列表/输入/多选） | `lib/prefs/EinkPrefDialog` → `applyDStyle()` | 3 类 |
| 所有 `BaseDialogFragment` 子类 | `BaseDialogFragment.onStart()` + `onViewCreated()` | 50 个 |
| 所有菜单/弹窗标题下划线 | `EinkDMenu` / `applyDStyle()` 内部注入 | 菜单与弹窗（页面标题栏另见 L/G） |
| 所有搜索框 | `bg_searchview.xml` | 11 个页面 |
| 所有输入框 | `ThemeEditText` 背景 | 36 处 |
| 右上角菜单（书源/更多/书架/目录/书签） | `EinkDMenu.show()` | 各入口 |
| 系统 PopupMenu / overflow | `Style.PopupMenu` → `bg_popup_menu.xml`（2dp 描边） | 15+ 处 |
| PopupWindow 动作浮层 | `popup_action.xml` / `popup_action_menu.xml` → D 外框 | 文本操作/动作选择 |
| 自定义 Dialog（Wait/UrlOption/PageKey/NumberPicker） | 各自根布局 / window → D 外框 | 4 类 |
| 权限说明弹窗 | `PermissionActivity` rationale dialog → D 外框 | 权限申请 |

> 翻页条（`EinkPagerStyle` / `EinkListPager`）、分隔线行（`bg_eink_item_l.xml`）属于 **L 标准（列表页）** 与 **G 标准（设置页）**，不属于 D。

### 不适用 D 标准（保持现状）
- `KeyboardToolPop`（贴键盘的全宽工具条，套圆角框反而别扭）
- `Snackbar` / `Toast` / `ProgressDialog`（临时提示与系统进度条，非卡片弹层）

## 公共扩展

- `ui/widget/eink/EinkMenuStyles.kt`：`AlertDialog.applyDStyle()`（外框+下划线+黑按钮）、`addTitleUnderline()`、`showDMenu()`
- `ui/widget/eink/EinkDWindow.kt`：`Dialog.applyEinkDWindow()` / `DialogFragment.applyEinkDWindow()`
- `ui/widget/eink/EinkDMenu.kt`：D 标准菜单弹窗组件
- `ui/widget/eink/EinkPagerStyle.kt`：全局翻页条样式

新增菜单/弹窗时，一律调用上述公共扩展或复用现成资源，不再单独写样式。

## D 标准覆盖范围（菜单 / 弹窗 / 卡片）
- 阅读正文 01–07 全部子菜单、排版面板、8 更多面板
- 书架 / 目录 / 书签右上角菜单
- 所有 alert / selector / Preference 弹窗、各类自定义 Dialog、PopupMenu / PopupWindow 浮层
- 标题栏加粗、搜索框 / 输入框黑描边属于全局视觉，D/L/G 共用

> 列表页（书架/搜索/发现/管理/目录/书源/替换/阅读记录/书签）见 **STYLE_L.md**；
> 设置页（全局设置及下一级）见 **G_STANDARD.md**。二者不在 D 标准内。

## 约束
- 功能项一项不删减
- D 风格交互行高统一为 48dp；正文行间距保持原样
- 翻页按钮跟随全局 `EinkPagerStyle` 设置
