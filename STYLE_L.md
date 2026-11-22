# 风格 L · 列表页统一标准

适用页面（9 类）：书架、搜索、发现、管理页、目录、书源、替换规则、阅读记录、书签。

## 统一尺寸（方案 A · 克制统一）

| 部件 | 尺寸 | 资源 |
|---|---|---|
| 设置行 | `wrap_content` + 统一根 padding 8dp | 9 个 `item_*.xml` |
| 主体文字 | 16sp | 各 item |
| 次要说明文字 | 13sp（与 G 摘要同档） | `item_drawer_app.xml` / `item_bookmark.xml` |
| 书签行主次 | 分组头 16sp 加粗 accent（`BookmarkDecoration`）；章节名 14sp 加粗为主；书签原句、正文摘要 13sp 次要淡色 | `item_bookmark.xml` |
| 行图标 | 24dp | 发现页箭头、目录勾选 |
| 操作按钮图标框 | 40×40dp（编辑 / 更多 / 勾选） | 书源 / 替换规则 |
| 小圆点 / 进度条 | 8dp / 25dp（语义不同，保留） | 书源 |
| 开关类 | 视觉 24dp + `minHeight=48dp` 点按区 | `ThemeCheckBox` / `ThemeSwitch` |
| 分隔线 | 1dp 浅灰，左右内缩 16dp | `bg_eink_item_l.xml` |
| 翻页按钮 | 72×48dp，16sp；页码 16sp 加粗 | `view_eink_pager_bar.xml` |
| 翻页条 | 上下 padding 4dp | 同上 |

> 与 D/G 的关系：D 交互行 48dp、G 设置行 40dp、L 列表行约 46dp（padding 8dp + 16sp 文字）；三套风格共用 24dp 图标、40dp 按钮框、48dp 翻页/开关点按区、1dp 分隔线。`EinkPageLayout.rowHeightDp` 按实测分页，不硬改。

## 定义

| 元素 | 规范 | 资源/组件 |
|---|---|---|
| 行样式 | 纸白底 + 底部 1dp 浅灰分隔线（左右内缩），无黑框；按下整行反色 | `bg_eink_item_l.xml` |
| 翻页 | 固定条数整页替换，底部「上一页 / 页码 / 下一页」按钮，跟随全局 `EinkPagerStyle` | `EinkListPager` / `EinkPageLayout` + `view_eink_pager_bar.xml` |
| 禁止滑动 | 关 nested scroll、禁 overscroll、吞 ACTION_MOVE，只能按钮翻页 | `EinkListPager` / `EinkPageLayout` 自动处理 |

## 各页面状态

| 页面 | 行样式 | 翻页 | 禁滑动 |
|---|---|---|---|
| 书架（列表/网格） | ✅ 分隔线 | ✅ EinkListPager | ✅ |
| 搜索 | ✅ bg_eink_item_l | ✅ EinkListPager | ✅ |
| 发现 | ✅ bg_eink_item_l | ✅ EinkListPager（本次接入） | ✅ |
| 目录 | ✅ bg_eink_item_l | ✅ EinkListPager（本次接入） | ✅ |
| 阅读记录 | ✅ bg_eink_item_l | ✅ EinkPageLayout | ✅ |
| 书签 | ✅ bg_eink_item_l | ✅ EinkPageLayout | ✅ |
| 书源管理 | ✅ bg_eink_item_l | ⚠️ 保留拖拽排序 | ⚠️ 保留长按拖动 |
| 替换规则 | ✅ bg_eink_item_l | ⚠️ 保留拖拽排序 | ⚠️ 保留长按拖动 |
| 管理页（整理书籍） | ✅ bg_eink_item_l | ⚠️ 保留拖拽排序 | ⚠️ 保留长按拖动 |

## 关于 3 类管理页的取舍

书源管理、替换规则、整理书籍这 3 页的核心操作是**长按拖拽排序 / 滑动多选**（`DragSelectTouchHelper` + `ItemTouchHelper`）。
风格 L 的"禁滑动"会吞掉 ACTION_MOVE，导致拖拽排序与滑动多选完全失效。

因此这 3 页采取折中：**行样式统一为风格 L 分隔线行，但保留拖拽/多选手势，不接按钮翻页**。
如果必须严格禁滑动，需要牺牲这 3 页的拖拽排序能力——按产品取舍决定。
