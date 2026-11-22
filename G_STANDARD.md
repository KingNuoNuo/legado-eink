# G 标准 · 设置页统一风格

适用范围：全局设置页（`ConfigActivity`）及其所有下一级设置页（其它设置 / 主题设置 / 备份还原）。

## 统一尺寸

| 部件 | 尺寸 | 资源 |
|---|---|---|
| 页标题 | 20sp 加粗 + 2dp 黑下划线（系统 ToolBar 高） | `ToolbarTitle` / `TitleBar` |
| 设置行 | `wrap_content` + `minHeight=40dp`（长摘要可撑高，不裁切），上下 padding 4dp；图标 24dp、图标右边距 16dp | `view_preference.xml` / `item_today_app.xml` |
| 设置行标题 | 16sp | `view_preference.xml` |
| 设置行摘要 | 13sp，上边距 2dp | `view_preference.xml` |
| 分组标题 | 32dp 行，14sp，上方 4dp 分隔 | `view_preference_category.xml` |
| 分隔线 | 1dp 浅灰，左右内缩 16dp | `bg_eink_item_l.xml` |
| 翻页按钮 | 72×48dp，16sp；页码 16sp 加粗 | `activity_config.xml` / `view_eink_pager_bar.xml` |
| 翻页条 | 上下 padding 4dp，上方 2dp 黑线 | 同上 |
| 胶囊开关 | 48×40dp 控件，drawable 44×24dp | `preference_widget_eink_capsule.xml` |
| 右侧值文字 | 16sp，上下 padding 4dp / 右 12dp | `item_fillet_text.xml` |
| 勾选/单选 | 系统 button drawable，纯黑白灰 | `ThemeCheckBox` / `ThemeRadioButton` |

> 与 D 风格的关系：D 交互行 48dp、D 标题栏 32dp/17sp、D 列表项 14sp；G 设置行统一 40dp（`view_preference.xml` 与 `item_today_app.xml` 同档，比 D 略紧，设置页项多）、分组标题 32dp/14sp、翻页按钮 48dp 与 D 对齐。G 与 L 列表页共用 `bg_eink_item_l` 分隔线行与按钮翻页。
>
> **范围说明**：G 风格覆盖 ① `ConfigActivity` 及其下一级（`OtherConfigFragment` / `ThemeConfigFragment` / `BackupConfigFragment`）、`MoreConfigDialog` / `ReadAloudConfigDialog` 内嵌的 Preference 行（布局 `view_preference.xml`）；② 桌面「设置」页 `TodaySettingsActivity`（手写 `item_today_app.xml` + 代码分组标题）。两者渲染机制不同，但共用同一套尺寸档位，结果一致。

## 桌面设置页（TodaySettingsActivity）尺寸

| 部件 | 尺寸 | 资源 |
|---|---|---|
| 页标题 | 20sp 加粗 + 2dp 黑下划线 | `activity_today_settings.xml` |
| 设置行 | `wrap_content` + `minHeight=40dp`，上下 padding 4dp（普通行约 40dp 节距） | `item_today_app.xml`（与 `view_preference.xml` 同档） |
| 行标题 / 摘要 | 16sp 加粗 / 13sp | 同上 |
| 序号 | 13sp（隐藏） | 同上 |
| 分组标题 | 32dp 行，14sp 加粗 | `TodaySettingsActivity.buildSectionHeader()` |
| 分隔线 | 1dp 浅灰 | `today_row_line.xml` |
| 翻页按钮 | 72×48dp，16sp；页码 16sp 加粗 | `activity_today_settings.xml` |
| 字体步进按钮 | 48×48dp，16sp | `TodaySettingsActivity.buildStepButton()` |

> 该页由 `measureHeight` 按实测高度分页（`packPages`），故长摘要行可自然撑高、不裁切；普通行约 40dp 节距（比 D 交互行 48dp 略紧，设置页项多）。固定高度部件（如 32dp 分组标题）在 `measureHeight` 中按 `layoutParams.height` 计，避免 `UNSPECIFIED` 只量内容导致分页低估、末行被 `llRows` 裁切。

## 定义（G = D 标题 + 分隔线行 + 全局按钮翻页 + 禁止滑动 + 黑白开关）

| 元素 | 规范 | 资源/组件 |
|---|---|---|
| 标题 | D 标准：加粗 + 2dp 黑下划线 | `ToolbarTitle` / `TitleBar` |
| 设置行 | 风格 L 分隔线行：纸白底 + 1dp 浅灰分隔线 + 按下反色，无黑框 | `bg_eink_item_l.xml`（`view_preference.xml` 根背景） |
| 翻页 | 按当前字号和可用宽度测量每一行；放不下的整行移至下一页 | `PreferencePageLayoutManager` + 全局翻页条 |
| 禁止滑动 | 内容区不响应拖动滚动，由全局按钮换页 | `PreferencePageLayoutManager` |
| 开关/勾选/单选 | 纯黑白灰两态：开关开=深灰轨+白滑块、关=浅灰轨+白滑块；勾选/单选开=黑、关=灰；无 accent 彩色、无动画 | `SwitchPreference` / `ThemeSwitch` / `ThemeCheckBox` / `ThemeRadioButton` |
| 进度/输入 | 进度条、滑块、输入框一律黑白描边，去掉 accent 彩色 | `ThemeSeekBar` / `ThemeProgressBar` / `VerticalSeekBar` / `ThemeEditText` / `EditTextPreference` / `AutoCompleteTextView` |

## 落点

- `activity_config.xml`：底部加全局翻页条（`btnPrev` / `tvPage` / `btnNext`）
- `EinkPrefPager.attachEinkPager()`：接入按实际行高分页的非滚动布局；继续复用全局按钮样式。
- `OtherConfigFragment` / `ThemeConfigFragment` / `BackupConfigFragment`：`onViewCreated` 调 `attachEinkPager()`
- `view_preference.xml`：根背景 `bg_prefs_color` → `bg_eink_item_l`

## 与 D / L 的关系

- **D 标准**：菜单/卡片/弹窗（2dp 圆角黑描边 + 标题加粗下划线；不含分隔线行和翻页）
- **L 标准**：普通列表页（分隔线行 + 按钮翻页 + 禁滑动）
- **G 标准**：设置页 = D 标题 + L 分隔线行 + L 按钮翻页 + 禁止滑动（`EinkListPager` 吞 ACTION_MOVE）

三者共享同一套视觉语言：黑白、分隔线、按钮翻页、无遮罩、标题加粗。
