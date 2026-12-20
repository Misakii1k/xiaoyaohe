# 小药盒 (medbox) 2.0 纯原生 Android × Material 3 Expressive 设计规范

> **版本**：2.0.0  
> **更新时间**：2026-12-19  
> **适用工程**：`medbox/android/`（纯原生 Kotlin + Jetpack Compose + Compose Material 3 1.5.0 Stable）  
> **定位**：小药盒 2.0 全面安卓化与 UI/UX 的**唯一设计真理源（Single Source of Truth）**。任何页面、组件或原生提醒界面改造必须严格遵守本规范。

## 1. 设计定位与核心铁律

### 1.1 设计基线：M3 Expressive × 适老高清晰度

小药盒 2.0 彻底退出 WebView / Capacitor 跨端模拟时代，全面转向 **Google Material Design 3 Expressive（Compose Material 3 1.5.0 Stable）**，兼顾年轻照护者的原生质感与长辈用户的极端清晰、低认知门槛需求：

- **色阶实色表面，零液态玻璃**：全面禁用 `backdrop` / 高斯模糊 / 半透明毛玻璃叠层，改用 M3 标准 5 档实色表面色阶（`surfaceContainerLowest` → `surfaceContainerHighest`）建立清晰的空间层次，保障中低端安卓机稳定 60/120fps。
- **情绪化表达服务于可读性**：利用 M3 Expressive 的大号强调排版（Emphasized Type Scale）、高对比容器分组（Containment）、大尺寸触控热区与点击形变（Shape Morph），让核心动作（「今日打卡」「全部已服」「添加药品」）在 1 秒内被任何年龄段用户锁定。
- **纯矢量图标，零 Emoji**：全站严禁使用 Emoji 充当功能图标，统一采用 **Material Symbols Rounded**（原生圆角线性/填充双态，导航选中态执行 `FILL 0 → 1` 平滑切换）。
- **原生交互闭环**：遵循 Android 15/16 Edge-to-Edge 全面屏、预测性返回手势（Predictive Back）、系统触觉反馈（`HapticFeedback`）与自绘/M3 统一弹窗体系，严禁混用老旧 Android Views 灰框弹窗。

### 1.2 不可动摇的业务铁律（沿袭自 v1.x）

1. **一触直达与误触撤销**：确认服药在 1 步内完成；打卡后触发 5 秒可撤销 Snackbar（带「撤销」操作），支持立即逆转状态并同步取消对应系统通知。
2. **危险操作二次防误触**：删除药品、清空数据、重置同步统一使用 M3 Center `AlertDialog`，默认视觉焦点落在安全项（取消），确认按钮使用 `error` 语义角色。
3. **提醒通道严格隔离**：
   - **用药强提醒**：独立高优先级闹钟通道（`importance = HIGH` + `FullScreenIntent` + `STREAM_ALARM` 专属音频 + 底部滑动解锁/可选扫码核验）。
   - **系统轻提醒（应用更新/同步提示）**：独立低优先级静默通道（`importance = LOW`，无声无震动，无用药操作按钮）；前台活跃时严禁弹出系统横幅，仅更新应用内徽标（Badge）。
4. **更新说明无黑话**：面向用户的更新弹窗与更新日志（`docs/releases/*.md`）保持 2~3 条大白话要点，严禁出现技术黑话。

## 2. 色彩系统（Material 3 Tonal Color）

### 2.1 主题策略：青绿种子色 + Android 12+ 动态色可选

- **默认品牌种子色（Seed Color）**：沿用小药盒经典青绿 `#236A55`，通过 Material Color Utilities（HCT 色彩空间）派生完整五色板（`primary` / `secondary` / `tertiary` / `neutral` / `error`），保证浅色与深色模式均满足 WCAG 2.2 AA（正文 ≥ 4.5:1，大字与图标 ≥ 3:1）。
- **动态取色（Dynamic Color）**：在 Android 12+（API 31+）设备上，设置页「外观」提供「跟随系统壁纸取色（Material You）」开关，**默认关闭**以保持品牌识别度，用户开启后无缝切换 `dynamicLightColorScheme` / `dynamicDarkColorScheme`。

### 2.2 默认品牌色角色表（Seed `#236A55`）

| Color Role（Compose `MaterialTheme.colorScheme`） | 浅色模式 (Light) | 深色模式 (Dark) | 核心用途 |
|---|---|---|---|
| `primary` | `#236A55` | `#8BD5B8` | 主确认按钮、FAB、选中态主高亮 |
| `onPrimary` | `#FFFFFF` | `#00382A` | 主色填充面上的文字与图标 |
| `primaryContainer` | `#B7F1D8` | `#00513E` | 激活导航药丸、次级强调按钮（Filled Tonal）、重点卡片底 |
| `onPrimaryContainer` | `#002117` | `#B7F1D8` | `primaryContainer` 上的文字与图标 |
| `secondary` | `#4C6359` | `#B3CCC0` | 辅助标签、次级筛选与工具栏图标 |
| `secondaryContainer` | `#CEE9DC` | `#354B42` | 导航栏激活胶囊、连接式按钮组选中项 |
| `tertiary` | `#3E6374` | `#A6CCE0` | 强调对比点缀（AI 助手入口、特别提示） |
| `tertiaryContainer` | `#C2E8FC` | `#264B5B` | AI 助手欢迎提示、辅助信息高亮区 |
| `error` / `errorContainer` | `#BA1A1A` / `#FFDAD6` | `#FFB4AB` / `#93000A` | 漏服、缺药、过期与危险删除操作 |
| `surface`（页面基底） | `#F5FBF6` | `#0F1512` | 页面最底层背景 |
| `surfaceContainerLowest` | `#FFFFFF` | `#0A0F0D` | 高亮内容卡片（今日重点药卡） |
| `surfaceContainerLow` | `#EFF5F0` | `#171D1A` | 标准列表卡片、分组容器、Bottom Sheet 底板 |
| `surfaceContainer` | `#E9EFEA` | `#1B211E` | 导航栏、顶部搜索条、输入容器 |
| `surfaceContainerHigh` | `#E4EAE5` | `#252B28` | 对话框、弹出菜单、选中态强化容器 |
| `surfaceContainerHighest` | `#DEE4DF` | `#303633` | 开关轨道、未填充进度底轨 |
| `onSurface` / `onSurfaceVariant` | `#171D1A` / `#404944` | `#DFE4DF` / `#BFC9C3` | 主正文 / 次要辅助说明 |
| `outline` / `outlineVariant` | `#707974` / `#BFC9C3` | `#89938D` / `#404944` | 描边按钮轮廓 / 极克制的分割线 |

### 2.3 业务语义扩展色（`MedboxExtendedColors`）

在 `MaterialTheme` 外通过 `CompositionLocalProvider` 提供两套业务语义色，禁止与基础界面色混用：

- **状态色**：`ok`（已服/充足）、`warn`（临期/低库存）、`danger`（漏服/过期）、`info`（提示），均包含 `color` / `onColor` / `container` / `onContainer` 四元组。
- **服药时段色**：早（暖琥珀）、午（晴空青）、晚（暮色紫）、睡前（柔玫瑰），仅用于时段徽章与图标底盘，严禁大面积铺底。

## 3. 排版体系（Emphasized Type Scale）与适老化

### 3.1 字体与强调层级

- **字体族**：拉丁与数字优先使用 **Google Sans Flex / Roboto Flex**（开启等宽数字 `tnum` 防止倒计时与库存数抖动），中文回落系统无衬线字体（Noto Sans CJK / 厂商系统黑体）。
- **Expressive 强调字阶**：利用 Compose Material 3 1.5.0 的强调排版风格拉大主次对比，关键数字与药名作为第一视觉主角：

| M3 Typography Role | 标准模式（sp / lineHeight / weight） | 关怀大字模式（×1.24 缩放） | 典型场景 |
|---|---|---|---|
| `displayMedium` (Emphasized) | 36sp / 44sp / Bold | 44sp / 52sp / Bold | 今日达成率大数字、全屏闹钟时间、数药片总数 |
| `headlineMedium` (Emphasized) | 28sp / 36sp / SemiBold | 34sp / 42sp / Bold | 一级页 Flexible Top App Bar 展开大标题 |
| `titleLarge` | 22sp / 28sp / SemiBold | 27sp / 34sp / SemiBold | 二级页顶栏、Bottom Sheet 标题、AlertDialog 标题 |
| `titleMedium` | 18sp / 24sp / SemiBold | 22sp / 28sp / Bold | 药品名称、时段分组标题 |
| `bodyLarge` | 16sp / 24sp / Normal | 20sp / 28sp / Medium | 正文、表单输入、AI 对话正文 |
| `bodyMedium` | 14sp / 20sp / Normal | 17sp / 24sp / Medium | 药品规格、剂量说明、辅助提示 |
| `labelLarge` | 14sp / 20sp / SemiBold | 17sp / 24sp / Bold | 按钮文字、连接式按钮组、导航标签 |
| `labelMedium` | **14sp 底线**（严禁 < 12sp） | 16sp / 20sp / SemiBold | 状态胶囊、时段标签（强制单行防折行） |

### 3.2 适老化与无障碍底线（WCAG 2.2 AA/AAA）

- **触控热区**：常规模式 `≥ 48dp`（Compose `minimumInteractiveComponentSize()` 默认即 48dp），关怀大字模式提升至 `≥ 56dp`。
- **系统字体弹性缩放**：完整响应 Android 系统 `fontScale` 与应用内「关怀大字模式」，所有卡片禁止写死固定高度（`height(...)` 改为 `heightIn(min = ...)`），确保 200% 字号放大不截断、不重叠。
- **状态胶囊防折行**：所有时段与状态标签（`早`、`已服`、`低库存`）设置 `maxLines = 1, softWrap = false`，必要时容器自动换行（`FlowRow`）而非把两字拆成竖排。

## 4. 形状系统（Shapes）与弹簧物理动效（Motion Physics）

### 4.1 形状刻度与交互形变（Shape Morphing）

使用 Compose Material 3 1.5.0 扩展的圆角刻度与 `MaterialShapes`（35 种几何图形）：

- **圆角阶梯**：`extraSmall (4dp)`、`small (8dp)`、`medium (12dp)`、`large (16dp)`、`largeIncreased (20dp)`、`extraLarge (28dp)`、`full (CircleShape)`。
- **交互形变规则**：
  - **按钮按压与切换**：胶囊按钮（`CircleShape`）在按压或选中时，圆角平滑收紧为 `12dp~16dp`（`ButtonDefaults.shapes()`），提供干脆的物理捏合感。
  - **Connected Button Groups（连接式按钮组）**：替代旧版 `SegmentedControl`，外侧保持圆角、相邻内侧采用小圆角，选中项切换时圆角动态扩张为全圆，相邻项同步形变。
  - **加载与进度**：不定长加载采用 M3 Expressive 几何形变 `LoadingIndicator`（在多边形与花瓣形之间旋转形变）；下载更新、今日达成率等长进度条可采用 `LinearWavyProgressIndicator` / `CircularWavyProgressIndicator`（波浪动态进度）。

### 4.2 弹簧物理动效（MotionScheme）

- **全局动效方案**：`MaterialExpressiveTheme(motionScheme = MotionScheme.expressive())`。
  - **Spatial Springs（空间位移/尺寸/形变）**：允许轻微自然过冲，用于按钮形变、FAB 展开、底部抽屉吸附、打卡完成徽章弹出。
  - **Effects Springs（颜色/透明度）**：临界阻尼零过冲，用于卡片状态切色、页面淡入淡出。
- **关怀模式 / 系统减弱动效**：检测到系统 `ANIMATOR_DURATION_SCALE == 0` 或用户开启精简动效时，自动切换为无弹跳或瞬时切换。

## 5. 核心组件与界面模式（全面安卓化映射）

| 业务控件 / 界面元素 | v1.x Web 方案 | 2.0 纯原生 M3 Expressive 组件 |
|---|---|---|
| 顶部标题栏 | 自定义 `.topbar` + 胶囊 | `LargeFlexibleTopAppBar` / `TopAppBar`（支持滚动折叠 + 右侧「AI 助手」Tonal 胶囊） |
| 底部主导航（手机） | 自定义 `.tabbar` | M3 `NavigationBar`（5 项：今日 / 药品 / 分药 / 库存 / 我的，带药丸选中指示器与填充图标） |
| 平板/横屏导航 | CSS 媒体查询侧栏 | `NavigationSuiteScaffold` + `Navigation 3`（自动在底部栏与左侧 `NavigationRail` 间切换） |
| 悬浮主操作 | `.action-dock` | `FloatingToolbar`（悬浮药丸工具栏）+ `FloatingActionButtonMenu`（批量管理/快速入库展开） |
| 分段切换 | `SegmentedControl` | `SingleChoiceConnectedButtonGroup` / `MultiChoiceConnectedButtonGroup` |
| 时间 / 剂量选择 | 自绘 `Pickers.ts` | M3 Expressive **Scroll Time Picker** & **Scroll Fields**（滑动+直输双模式，支持长辈大字） |
| 底部抽屉 | `openBottomSheet` | `ModalBottomSheet`（`28dp` 顶部圆角 + 原生拖拽把手 + `surfaceContainerLow` 实色底板） |
| 列表与设置项 | 自定义 `.settings-subcard` | **Expressive Lists**（分组圆角首尾 20dp、中间 4dp，清晰分隔每组功能） |
| 搜索栏 | 自定义输入框 | **Expressive SearchBar**（实色填充胶囊搜索容器 + 展开联想列表） |
| 更新与下载进度 | 自定义进度条 | `LinearWavyProgressIndicator`（实时展示下载进度、MB/s 速率与 2 线程状态） |

## 6. 核心业务场景原生设计要点

1. **今日服药（Today）**：
   - 顶部为 `LargeFlexibleTopAppBar`（问候语 + 日期 + 右侧 AI 助手入口）与一周横向日期胶囊条。
   - 主进度卡采用 `surfaceContainerLowest` 大圆角卡片（`28dp`）+ `CircularWavyProgressIndicator` 大数字达成率。
   - 待服时段组自动置顶，右侧配 `FilledButton`「全部已服」；单药行采用 Expressive List Item，已服完时段自动折叠沉底。
2. **药品库与库存（Meds & Inventory）**：
   - 顶部保留紧凑 3 指标卡（全部 / 近期 / 需补充），药品列表采用双列大圆角卡片展示高清药盒图与防折行状态胶囊。
   - 批量管理态底部升起 **Horizontal Floating Toolbar**（全选 / 调时段 / 删药），卡片选中态采用 `2dp` `primary` 轮廓边框，保持干净克制。
3. **AI 助手（Assistant）**：
   - 独立全屏原生页面（基于 `LazyColumn` + `imePadding()` 完美贴合输入法），支持多图选择、流式 Markdown 渲染与可折叠工具思考进度卡。
   - 结构化卡片（用药安排卡原位「已服」打卡 + 5 秒撤销 Snackbar、服药统计大数字 + 横向多段分布条、库存预警卡、搜索引用胶囊）全部用原生 Composable 实现。
4. **全屏用药闹钟（`MedicationAlarmActivity`）**：
   - 移除 `io.github.kyant0:backdrop` 液态玻璃依赖，全面重构为高对比 M3 Expressive 深色实色界面：超大 `displayLarge` 时间、清晰药名清单、底部高对比滑动解锁条（或 CameraX 扫码核验），确保暗光与老花眼环境下零误触。

## 7. 工程与验收契约

- **单一设计真理源**：所有颜色、排版、圆角、动效统一定义在 `com.medbox.app.ui.theme`（`Color.kt`、`Type.kt`、`Shape.kt`、`Theme.kt`），页面 Composable 严禁硬编码 `Color(0x...)` 或随意写死字号。
- **交付验收门禁**：
  - `./gradlew testDebugUnitTest`（全量 JVM 单元测试通过）
  - `./gradlew assembleRelease`（正式签名包编译通过，对比前序版本体积）
  - Compose Preview / 真机多规格核验：320dp 窄屏、常规手机、平板横屏、深色模式与「关怀大字模式」均无截断与溢出。
