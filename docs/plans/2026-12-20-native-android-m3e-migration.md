# 小药盒 Android 原生化实施计划

> **执行须知**：由接手的实现 Agent 按阶段执行，逐阶段检查、测试和提交。所有开发先在分配给该 Agent 的专属 worktree 中进行。不要覆盖其他 worktree 的未提交内容。

**目标**：将 Android 应用从 Capacitor WebView 迁移为以 Kotlin、Jetpack Compose 和 Material 3 Expressive 为核心的原生应用，日常使用不再依赖 Web 页面，同时保留并无损迁移现有用户数据。

**架构**：原生 Compose 页面通过用例和 Repository 访问 Room、DataStore 与 Android 系统服务。先并行建设原生功能和一次性旧数据导入器，只有真实数据、业务流程、提醒、同步、AI、更新和迁移都通过验收后，才把原生 Activity 设为正式入口。导入器如确需 WebView，只用于读取旧版 `https://localhost` IndexedDB 数据，不承载新版本页面。

**技术栈**：Kotlin、Jetpack Compose、Material 3 Expressive、Navigation 3 或项目采用的官方 Compose 导航方案、Room、DataStore、Android Keystore、Coroutines/Flow、WorkManager、CameraX、ZXing、OkHttp。

---

## 1. 当前状态与计划边界

- 本计划以 `worktrees/medbox-gpt` 的 `workspace/gpt` 分支为执行基线。该分支当前 Android 版本为 `1.4.3` / `versionCode 111`。
- 正式入口是 `android/app/src/main/java/com/medbox/app/MainActivity.java`，继承 `BridgeActivity`，并注册提醒、局域网、更新、TTS、图片保存和省电设置插件。
- Android Manifest 的启动 Activity 是 `.MainActivity`。`capacitor.config.ts` 使用 `androidScheme: 'https'`，旧端 IndexedDB 的来源需要按真实运行环境验证，导入时应保持同一来源。
- IndexedDB 对象仓库在 `src/db/connection.ts`，包括 `meds`、`rules`、`logs`、`photos`、`pushStates`、`scheduleRevisions`、`syncLanMetadata`、`inventoryLogs`、`reminderPeriods`、`assistantMessages`，以及兼容旧库时处理的 `outbox`、`syncV2Metadata`。
- 数据契约以 `src/db/schema.ts`、`src/db/repositories/`、`src/domain/` 和现有 `src/ai/` 工具定义为准。不能用静态样例、云端登录或空数据代替本地离线能力。
- 另有 `feature/android-native-m3e` 工作树存在未提交 Compose 原型改动。它可用于阅读和比对，不可直接覆盖、清理或 cherry-pick 未提交文件。执行前先按 `AGENTS.md` 核对分支、工作目录、交接记录和工作树状态。
- 设计依据是 `design/design.md`。原规范含 CSS 和 WebView 专属条目，实施时要补充 Compose 对照和原生验收要求，不能把 CSS 类名当作原生控件实现要求。
- 本计划范围是 Android APK 的原生化。若仍需独立网页端，应让它作为独立客户端运行，不能成为 Android 应用启动或核心业务的依赖。

## 2. 目标架构与不可破坏的业务约束

### Android 运行时目标

1. 正式入口使用 `ComponentActivity` 和 Compose `setContent`。用户日常页面不使用 WebView、HTML、JavaScript 或远端网页。
2. Compose 页面只通过 ViewModel/use case/Repository 读写数据。不要把数据库访问、提醒调度、网络同步和 Compose 状态直接混在页面函数中。
3. Room 持有药品、规则、计划版本、打卡、库存操作、提醒设置、AI 会话、照片索引和同步元数据。DataStore 持有普通偏好。令牌和 AI 密钥放 Android Keystore 保护的安全存储。
4. 保留真正的 Android 能力：精确提醒、重启和时区变化后的重排、静默系统通知、TTS、CameraX、局域网同步、APK 下载与校验、系统安装器。
5. 终态 APK 不打包 Web 页面、不加载远端页面、不依赖 Web 增量包。旧数据迁移桥如需 WebView，必须无界面、一次性、只读旧 `https://localhost` 数据并且可以在迁移完成后移除。

### 业务契约

- 今日打卡必须原位完成，可撤销，取消对应系统提醒；库存按当前“分药后扣”或“确认服药后扣”策略且只扣一次。
- 排程必须尊重四个时段、周几、周期用药、时区、夏令时、历史规则修订和旧记录兼容键。
- 分药向导保存草稿、显示每格核对、支持播报；预扣库存和服药后扣库存不可重复扣减。
- 库存记录每次调整、来源、撤销关系和关联服药记录。不能只改显示数字。
- AI 保留当前工具权限、流式回复、会话历史、工具过程、结构化卡片和卡片内原位打卡。
- 云端和局域网同步保留现有加密字段、三路合并、冲突收敛、设备配对和离线工作能力。
- 更新通知保持静默低优先级，APK 经过 SHA-256 校验后再交给系统安装器。Android 端不再下载或应用 Web Bundle。
- UI 采用实色 Material 语义表面，移除 Liquid Glass；所有主要可操作区域至少 48dp，支持系统字号、TalkBack、减少动态效果、暗色主题和 Android 15/16 edge-to-edge。
- 不生成示例药品或示例服药记录。不用伪造数据填充空态。

## 3. 阶段与执行任务

每个阶段都要先写或更新相应测试，再实现，再运行验收命令。阶段结束后做代码审查并提交一个可回退的功能提交。不得把多个未验证阶段堆成一次巨大提交。

### 阶段 0：建立业务基线和迁移清单

**主要文件**

- Create `docs/architecture/native-feature-parity.md`
- Review `design/design.md`
- Review `src/db/connection.ts`, `src/db/schema.ts`, `src/db/repositories/`
- Review `src/domain/medicationSchedule.ts`, `src/features/`, `src/sync/`, `src/cloud/`, `src/ai/`
- Review `android/app/src/main/AndroidManifest.xml` and `android/app/src/main/java/com/medbox/app/`

**工作内容**

1. 列出每个当前页面、用户操作、持久化仓库、系统桥接、网络端点、错误和权限请求。
2. 将主流程标成可独立验收的场景。至少覆盖首次空库、已有药品、待服、已服可撤销、漏服/跳过、周期用药、低库存、分药后扣库存、服药后扣库存、离线、同步冲突、已配对与未配对、AI 未配置和 AI 已配置。
3. 记录 IndexedDB 每个仓库的主键、索引、字段、旧字段迁移、软删除策略及照片大小特征。
4. 为 JavaScript 业务行为建立参考测试清单，明确每项 Kotlin 实现对应的现有测试或新测试。
5. 将 `design/design.md` 的 Material 语义映射为 Compose 令牌和组件规则，标记 Web-only 规则与 Android 专属规则。

**验收**

- 清单逐项覆盖上述业务契约，且每项都有源码位置、原行为说明和原生验收方式。
- 当前 `npm test`、`npm run build` 和 `npx playwright test --workers=1` 作为迁移前 Web 基线记录结果。它们不算原生验收。

### 阶段 1：搭建原生模块和 Material 3 Expressive 设计系统

**主要文件**

- Modify `android/build.gradle`, `android/variables.gradle`, `android/app/build.gradle`
- Modify `android/app/src/main/AndroidManifest.xml` only to add non-launcher native preview/test entry if needed
- Create `android/app/src/main/java/com/medbox/app/nativeapp/ui/theme/Color.kt`
- Create `android/app/src/main/java/com/medbox/app/nativeapp/ui/theme/Type.kt`
- Create `android/app/src/main/java/com/medbox/app/nativeapp/ui/theme/Shape.kt`
- Create `android/app/src/main/java/com/medbox/app/nativeapp/ui/theme/MedboxTheme.kt`
- Create `android/app/src/main/java/com/medbox/app/nativeapp/ui/components/`
- Create Compose preview and accessibility tests under `android/app/src/test/` and `android/app/src/androidTest/`

**工作内容**

1. 先确认现有 Kotlin、AGP、Gradle、Compose、Material 3、Room、DataStore、KSP 版本兼容矩阵，再锁定版本。不要直接复制另一工作树的依赖号。
2. 原生 UI 先以独立非启动入口运行，旧正式入口保持不变。禁止这阶段移除 Capacitor。
3. 实现品牌青绿色板、系统动态颜色、浅/深色、care mode、正文/数字字阶、形状刻度、状态语义色、surface/elevation 和减少动效支持。
4. 建立共享 Compose 组件。至少包括 Filled/Tonal/Outlined/Danger/Text 按钮、时段与状态 Chip、Segmented Control、时间/日期选择、Stepper、Bottom Sheet、Snackbar/Undo、空态、确认对话框和错误状态。
5. 明确 Compose 最小可触摸尺寸 48dp。自定义组件统一处理 TalkBack label、role、focus 和键盘操作。
6. 通过 WindowInsets 正确处理状态栏、导航栏、cutout、IME、手势导航和横屏。不要把 safe area 作为页面私有魔法数字。

**验收**

- `cd android; .\\gradlew.bat :app:assembleDebug` 通过。
- 浅色、深色、动态色、关怀大字、手机竖屏、横屏和平板预览通过。
- Compose UI 测试确认 48dp 热区、TalkBack 标签、主题和边到边安全区。

### 阶段 2：Room 数据层、偏好存储和领域仓库

**主要文件**

- Create `android/app/src/main/java/com/medbox/app/nativeapp/data/MedboxDatabase.kt`
- Create `android/app/src/main/java/com/medbox/app/nativeapp/data/entity/`
- Create `android/app/src/main/java/com/medbox/app/nativeapp/data/dao/`
- Create `android/app/src/main/java/com/medbox/app/nativeapp/data/repository/`
- Create `android/app/src/main/java/com/medbox/app/nativeapp/data/preferences/NativePreferencesStore.kt`
- Create `android/app/schemas/` and check exported Room schema into Git
- Add migration and repository tests under `android/app/src/test/` and `android/app/src/androidTest/`

**表与字段要求**

- `medications` 对应 `meds`。包含原 ID、名称、规格、自由文本剂量、经确认的结构剂量、时段、餐食关系、星期、提醒模式、库存、到期日、药品身份、创建/更新时间、软删除和预扣字段。
- `reminder_rules` 对应 `rules`，保留周期、周期开始日、升级策略、enabled/deleted 和更新时间。
- `intake_logs` 对应 `logs`，保留 occurrence/revision/sourceRule ID、dueAt、状态、确认时间、库存效果、预扣标记和更新时间。
- `schedule_revisions` 对应 `scheduleRevisions`。修订只追加，不覆盖历史生效边界。
- `inventory_operations` 对应 `inventoryLogs`，保留动作、前后库存、差值、来源、撤销关系和 intake 关联。
- `reminder_periods` 对应 `reminderPeriods`，保留自定义名称、额外时间、启用、提醒模式、升级策略、复核状态和更新时间。
- `assistant_messages` 对应 `assistantMessages`，保留 sessionId、消息内容、结构化 blocks、工具步骤和时间。
- `photos` 存储 `photos` 内容。保留原图、AI 展台图类型和恢复用原图，不把照片字节放入同步 JSON。
- `push_states`、`sync_lan_metadata`、旧库存在时的 `outbox`/`syncV2Metadata` 也要迁移，不能导致重复推送或重复同步。
- 每张表使用 Room schema version 和真实迁移，不允许 `fallbackToDestructiveMigration()`。可用列保存高频查询字段，并保留兼容未知字段的受控 JSON payload，具体取舍需在 schema review 中说明。

**工作内容**

1. 建立 Entity、DAO、Room 数据库和 Flow 查询。
2. 建立领域 Repository 与事务型用例，UI 不直接依赖 DAO。
3. 用 DataStore 保存主题、动态颜色、care mode、库存扣减时机、TTS、同步偏好等非敏感设置。
4. 把 AI 密钥、云登录令牌和高敏权限记录单独迁入 Keystore 保护的凭据仓库，不放进普通 DataStore 或 Room 明文列。
5. 为确认服药、撤销、库存预扣、补扣和分药操作设计 Room 事务，保证打卡日志、库存变动和撤销记录原子一致。
6. 导出 Room schema 并写真实 `MigrationTestHelper` 测试。测试升级至少覆盖旧 schema、重复执行迁移、软删除和未知/旧字段。

**验收**

- Repository 单元测试与 Android Room migration 测试通过。
- 连续执行同一写入不会产生重复 ID、重复库存扣减或重复提醒状态。
- 数据库版本迁移失败时旧数据仍可恢复，禁止清空数据库兜底。

### 阶段 3：v1.4.3 IndexedDB 一次性无损导入

**主要文件**

- Create `android/app/src/main/java/com/medbox/app/nativeapp/migration/LegacyIndexedDbMigrator.kt`
- Create `android/app/src/main/java/com/medbox/app/nativeapp/migration/LegacyExportBridge.kt`
- Create `android/app/src/main/assets/legacy-migration/` only for the minimal exporter resource if required
- Add migration status UI in `nativeapp/ui/migration/`
- Add instrumentation tests under `android/app/src/androidTest/java/com/medbox/app/nativeapp/migration/`
- Update `docs/architecture/native-feature-parity.md`

**工作内容**

1. 确认旧 Capacitor Android 的 IndexedDB origin、数据库名、object store、localStorage keys 和照片存储格式。来源必须与 `capacitor.config.ts` 和真机数据实测一致。
2. 在旧 origin 下运行一次性、只读 exporter，按批次导出每个 object store。大图分块写临时文件，避免 Base64 一次性塞进 WebView bridge。
3. Android 侧先写临时导入区，校验 JSON、条目数、ID 唯一性、图片长度和 SHA-256，再在 Room 事务内导入。
4. 迁移记录须包含开始/完成时间、源版本、各表计数、摘要校验、错误阶段和可重试标记。只有所有校验通过才能写 `migration_complete`。
5. 导入器严格幂等。中途崩溃可重试，重试不能重复打卡、重复扣库存、重复照片或提醒。不得在导入成功前删除、改写或清理旧 IndexedDB。
6. 验证云端用户与纯本地用户、离线用户、空库用户、损坏数据、照片大文件、相同 ID 重复运行和权限被拒绝路径。
7. 给用户展示清晰的迁移进度、完成摘要和可恢复错误，不显示技术堆栈。

**验收**

- 从真实 v1.4.3 安装状态覆盖升级，逐表比较数量、ID、关键字段、库存和照片摘要。
- 断网迁移成功；进程被杀后可继续；导入中途异常可重试；旧数据始终保留至校验成功。
- 全量数据重复迁移两次后，Room 记录数和摘要完全一致。
- 若平台限制导致同源 IndexedDB 无法读取，先修正桥接设计或提供用户可验证的备份导入流程，不得跳过迁移直接上线。

### 阶段 4：排程、提醒、打卡和库存领域服务

**主要文件**

- Create `nativeapp/domain/schedule/`
- Create `nativeapp/domain/intake/`
- Create `nativeapp/domain/inventory/`
- Create `nativeapp/platform/reminders/AlarmScheduler.kt`
- Refactor or wrap `MedicationAlarmContract.java`, `MedicationAlarmReceiver.java`, `MedicationAlarmBootReceiver.java`, `ReminderTimeChangeReceiver.java`
- Keep `MedicationAlarmActivity.kt` as the current native reminder surface while migrating its visual rules
- Add unit and instrumentation tests for DST, timezone, exact alarms, boot, restore and transaction behavior

**工作内容**

1. 将 `src/domain/medicationSchedule.ts` 的 occurrence 生成规则移植为 Kotlin，并用同一组固定输入/输出测试锁定等价性。
2. 覆盖周计划、cycle、首日复核、历史 schedule revisions、legacy log ID、夏令时和时区变更。
3. 将提醒调度从 Capacitor Plugin 依赖改成普通 Android service/scheduler，保留权限解释、exact-alarm 检查、重启重排、系统时间变化和 package replaced 重排。
4. 打卡写入在单一 Room 事务中创建/更新 IntakeLog，正确扣库存、建立 operation link、取消对应通知并保存撤销数据。
5. 撤销在 5 秒窗口内恢复原日志与库存状态，且对预扣记录遵守现有“预扣不重复回滚”的契约。
6. 更新通知用独立低优先级静默 channel；前台活跃时不发系统横幅。用药业务提醒保留既有高优先级响铃逻辑。

**验收**

- Kotlin 排程输出与现有 TS 参考测试逐项一致。
- 真机在 Doze、重启、改时区、改系统时间、升级后都按计划响铃，且确认服药可准确取消对应通知。
- 验证“分药后扣库存”和“确认服药后扣库存”两种策略，覆盖撤销和重复点击。

### 阶段 5：原生主壳、今日页、药品库与编辑流程

**主要文件**

- Create `nativeapp/MainActivity.kt` and `nativeapp/MedboxApp.kt`
- Create `nativeapp/ui/navigation/`
- Create `nativeapp/ui/today/`
- Create `nativeapp/ui/medications/`
- Create ViewModels in `nativeapp/ui/` or `nativeapp/feature/`
- Add Compose UI tests for empty, populated, loading, error and care-mode states

**工作内容**

1. 实现自适应主导航。手机显示底部导航，宽屏使用适配导航栏；五个主入口按设计文档保持一致。
2. 首个业务页迁移今日页，从 Room 排程 Flow 读取真实 occurrence，按全部/时段筛选。
3. 实现一键确认、跳过、撤销、通知取消、状态刷新和进度统计。使用真实仓库，空数据展示空态。
4. 迁移药品库、搜索、分类、排序、卡片、库存状态和批量选择。
5. 迁移新增/编辑药品表单，完整保留剂量结构确认、提醒规则、餐食关系、到期日、图片和药品身份。
6. 组件严格复用阶段 1 组件。长名称自然换行，状态徽章不可拆行；紧凑网格只使用轻选中描边。

**验收**

- Compose UI 测试包含空库和迁移后真实数据，不依赖虚构预览数据完成生产逻辑。
- 添加、编辑、删除、撤销删除、批量改动和重启后状态恢复通过。
- 320dp 宽屏、200% 字号、TalkBack、键盘、浅/深/动态色和横屏都可操作。

### 阶段 6：分药、历史和完整库存

**主要文件**

- Create `nativeapp/ui/sorting/`
- Create `nativeapp/ui/history/`
- Create `nativeapp/ui/inventory/`
- Create corresponding use cases and ViewModels under `nativeapp/domain/` and `nativeapp/ui/`
- Add camera/stock counting tests under `androidTest/`

**工作内容**

1. 分药向导按时段核对 occurrence，保存可恢复草稿，明确显示是否会在当前模式预扣库存。
2. 迁移药品计划选择和执行、提交前校验、已分药态、语音播报和异常恢复。
3. 历史页按本地日期展示打卡和分药记录，修正操作遵循现有 ID/修订逻辑，日历支持窄屏和横屏。
4. 库存页迁移概览、低库存/临期状态、补货/盘点、批量改量、操作记录、撤销和库存健康统计。
5. 复用 CameraX 扫码能力。把数药片算法由 `src/ai/pillDetection.ts` 对照移植为 Kotlin，合成图验证后再使用脱敏真实手机照片检查单侧阴影、桌面反光、边缘干扰。

**验收**

- 分药、库存和服药记录跨重启保持一致，不出现重复预扣。
- 数药片结果覆盖标准、反光、倾斜、边缘干扰、吸塑板等样本，并能人工修正。
- 仪表板、空态、低库存、耗尽库存、临期和已完成状态逐一通过浅/深色 UI 测试。

### 阶段 7：设置、权限、个人资料和本机工具

**主要文件**

- Create `nativeapp/ui/settings/`
- Create `nativeapp/platform/security/`
- Refactor existing `PowerSettingsPlugin.java`, `MedboxTtsPlugin.java`, `MedboxImageSaverPlugin.java` into direct Kotlin/service calls or replace them
- Review `android/app/src/main/AndroidManifest.xml` permissions and service declarations

**工作内容**

1. 迁移外观、关怀大字、提醒时段、提醒策略、通知/电池保活、TTS、扣库存时机、备份、缓存、诊断、更新、账号和关于页面。
2. Android 权限由原生界面按需申请。权限解释直白，拒绝权限时有可用回退路径。
3. DataStore 保存非敏感偏好。Keystore 保护令牌和密钥。禁止把秘密放进 Compose SavedState、日志、Room 明文或备份文件。
4. 迁移头像和本地图片处理。通过 MediaStore 保存图片，保留用户授权和撤销语义。
5. 将前台保活服务只用于确有系统要求的功能。移除仅为了维持 WebView/JS timer 的保活职责。

**验收**

- 设置值在进程重启和应用升级后保留，系统权限更改后界面能刷新。
- 通知通道等级、声音、振动、前后台行为与业务契约逐项实测。
- 所有设置子页无截断、重叠和小于 48dp 的主要操作区。

### 阶段 8：云同步、局域网、AI 助手与备份

**主要文件**

- Create `nativeapp/sync/cloud/`
- Create `nativeapp/sync/lan/`
- Create `nativeapp/ai/`
- Create `nativeapp/ui/assistant/`
- Review `src/cloud/`, `src/sync/`, `src/ai/`, `src/tools/`, `android/app/src/main/java/com/medbox/app/lansync/`
- Add protocol and fake-server tests under `android/app/src/test/` and Android UI tests under `androidTest/`

**工作内容**

1. 移植账号、邮箱验证、家庭成员、配对设备、加密快照、三路合并、冲突恢复和同步偏好。
2. 将局域网发现/传输改成普通 Android service/manager，保持 pairing、校验、断点恢复、权限和互发提醒语义。
3. 将当前 AI 路由、供应商适配、SSE/Responses 解析、工具权限校验、工具输入输出和历史卡片逐项登记，再移植到 Kotlin。不要只做聊天外观。
4. 结构化卡片必须连到原生 Repository/use case，待服药卡支持原位打卡并显示可撤销结果。
5. 迁移图片附件选择、语音/图像能力和备份导入导出；保留加密、数据版本、失败重试和恢复校验。
6. 使用模拟 Worker/HTTP server 验证分页、Range、HTTP 错误、超时、冲突、过期令牌和断网恢复。

**验收**

- 至少完成已有 AI 工具清单的 100% 功能对照，不允许未迁移工具静默消失。
- 真机完成两台手机的云同步和局域网同步全流程，核对数据收敛和照片同步规则。
- AI 结构化卡、会话归档/切换/删除、工具失败、取消和密钥安全全部实测。

### 阶段 9：原生更新和旧 WebView 退场

**主要文件**

- Create `nativeapp/update/NativeAppUpdater.kt`
- Review `android/app/src/main/java/com/medbox/app/lansync/ResumableHttpDownloader.java`
- Review `android/app/src/main/java/com/medbox/app/lansync/ApkIntegrity.java`
- Modify `functions/api/download.ts`, `public/version.json`, `scripts/release.mjs`, `scripts/gen-version.mjs`, release checks only when server protocol needs change
- Modify `android/app/src/main/AndroidManifest.xml`, `android/settings.gradle`, `android/app/build.gradle`, `android/app/capacitor.build.gradle` at final entry cutover
- Update `docs/releases/GUIDE.md` and the release checklist

**工作内容**

1. 原生更新读取版本清单、显示静默提醒、断点下载 APK、校验 SHA-256、申请安装权限并拉起系统安装器。
2. 兼容老版本从 v1.4.3 通过现有渠道安装纯原生版本。APK 使用相同 `applicationId` 和经过验证的 Release 签名证书。
3. 更新下载错误要能续传/重试。校验失败不得安装。更新通知不得使用用药高优先级通道。
4. 仅在所有业务和迁移门禁通过后，将 launcher `MainActivity` 切换为原生 `ComponentActivity`。
5. 移除 Capacitor、Cordova 插件、Web Bundle/热更新、WebView 前台保活、JS bridge、PWA-only Android 资产及已替代插件。保留仍需用的纯 Android Java/Kotlin 能力。
6. 重新审查权限、provider、service、receiver、ProGuard、备份和崩溃上报配置，删除不再需要的项。

**验收**

- Release APK 不包含 `assets/public` Web 主站、HTML/JS/CSS bundle 或 Capacitor/cordova runtime。
- 代码扫描显示核心启动链不创建 WebView。若保留一次性导入器，必须单独列出其代码、触发条件和移除版本。
- 覆盖安装验证包名、签名、应用数据、提醒和 Room 迁移全部保留。
- APK 体积与现有 v1.4.3 正式 APK 对比，并解释增减原因。

### 阶段 10：端到端验收和发布收口

**主要文件**

- Update `design/design.md`
- Update `docs/architecture/native-feature-parity.md`
- Update `docs/releases/GUIDE.md` and create a concise `docs/releases/X.Y.Z.md`
- Update package/version files only when the release gate is authorized
- Add/maintain `android/app/src/androidTest/` coverage for migrated flows

**验收矩阵**

| 验收项 | 必须证据 |
|---|---|
| 无样例冒充真实数据 | 冷启动空库和迁移真实库的 UI/DB 断言 |
| 数据完整迁移 | v1.4.3 覆盖安装记录、各表计数/主键/字段/照片摘要和二次启动检查 |
| 服药与提醒 | 真机闹钟、锁屏、Doze、重启、时区变化、响铃、确认、撤销、准确取消通知 |
| 库存/分药 | 两种扣减策略、预扣、撤销、补货、编辑剂量和重复触控测试 |
| UI/无障碍 | Compose UI tests + 真机 TalkBack、字号、主题、横屏、手势导航、cutout |
| 云/LAN/AI | 两台真机同步、冲突、离线恢复、AI 工具和原位打卡 |
| 更新 | APK Range 续传、SHA-256 错包拦截、安装授权、签名一致和覆盖升级 |
| 零 Web 日常运行 | Release APK 内容检查、启动链检查、断网运行检查、无 WebView 用户流程 |
| 质量与发布 | `./gradlew :app:testDebugUnitTest :app:assembleDebug`、Android instrumentation、全量审查、release size/hash/signature、线上下载端点实测 |

**发布注意**

- 迁移未达门禁时，不切 launcher、不移除现行 Web 入口、不发布空壳原生 APK。
- 发布版本号依据当前正式版本和仓库版本规则确定。每次远端 push 前按项目规则递增版本号和 versionCode，并完成完整 GitHub Release，不单独推裸 tag。
- 产物只写入 `release/` 并按 SOP 上云，严禁复制到用户桌面。
- 设备真实行为需在有用药闹钟权限、手势导航、cutout 和不同 Android 版本的设备上验收。浏览器、Compose Preview 和模拟数据不替代真机验证。

## 4. 执行顺序与并行边界

严格顺序为：**阶段 0 → 1 → 2 → 3 → 4 → 5 → 6 → 7 → 8 → 9 → 10**。

在同一专属 worktree 中，设计令牌、Room schema 和迁移协议属于共享边界，不能让两个 Agent 同时各自定义。可并行的独立工作建议如下：

- 数据层稳定后，可并行实现 AI UI 与相机/数药片引擎，但共用同一 Repository/API 合同。
- 排程事务和提醒调度通过评审后，可并行迁移 Today UI 与 Reminder Settings UI。
- LAN 与云同步可并行，但只能共用同一 Room transaction 和 conflict repository。
- 每个并行工作都在独立 worktree/分支，集成前由主实现 Agent review、跑全套测试并更新交接记录。

不要并行改 `MainActivity` launcher、Room schema、migration marker 或 release version。

## 5. 交接给执行 Agent 的启动清单

1. `git status --short --branch`、`git log -5 --oneline`、`git worktree list`。
2. 读取根 `AGENTS.md`、`docs/worktrees/README.md`、`docs/handoffs/CURRENT.md` 和执行者自己的 handoff。
3. 确认分支/目录与 Agent 映射一致。先读而不改另一个 worktree 的未提交 Compose 原型。
4. 完成阶段 0 的 parity matrix 和当前 Web/Android 基线，先提交清单。
5. 每个阶段使用小步提交。每次结束更新 `docs/handoffs/<agent>.md`，注明文件、命令、结果、剩余事项和最新 commit。
6. 每次遇到迁移错误、Room schema 变化或提醒行为变化，先加回归测试，再做修复。禁止破坏性 Git 命令、数据库 destructive fallback、清理未知文件或提前切换正式入口。

## 6. 原生化完成定义

只有同时满足以下条件，才能称为完成并请求用户验收：

1. Android 正式入口是 Compose 原生 Activity，Release APK 不含用户可见 Web UI 或依赖 Web 页面运行的功能。
2. 所有当前核心页面和业务操作在真实 Room/DataStore 数据上工作，空态、错误态、离线和恢复路径均实现。
3. v1.4.3 用户覆盖安装后本地数据无损进入原生数据层，且迁移可重复、可验证、不会清旧数据。
4. 提醒、通知、库存、分药、同步、AI、相机、备份和 APK 更新均通过功能测试及指定真机验收。
5. Compose 无障碍、动态字号、48dp 热区、主题、edge-to-edge、性能和材料设计验收通过。
6. 更新文档、发版文件、测试和交接记录全部一致，包签名/版本/线上下载端点均验收通过。
7. 任何暂留 WebView 只用于一次性旧数据读取，并有自动移除条件；不承担日常产品功能。
