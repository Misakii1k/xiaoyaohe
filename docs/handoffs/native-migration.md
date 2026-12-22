# Android Native Migration Handoff

Tool: Antigravity (Native Android Migration)
Worktree: `D:\Desktop_Archive\日常工具箱手机端网页端\worktrees\medbox-native`
Branch: `feat/android-native-migration` (based on `workspace/gpt` @ `6e8d133`)
Product Baseline Version: `1.4.3` (`versionCode 111`)
Device Connected: `a63f9d0f` — `PHK110` (Android 16 / API 36 / `arm64-v8a`)
Updated: 2026-12-20

---

## Phase 0：建立业务基线与迁移清单（DONE）

- **范围**：在独立工作树 `worktrees/medbox-native` 建立全量业务、数据、桥接、网络端点、Compose 令牌映射与测试对照清单；不改动 `medbox/`（`feature/android-native-m3e`）及 `worktrees/medbox-gpt/`。
- **交付文件**：
  - `docs/architecture/native-feature-parity.md`
  - `docs/handoffs/native-migration.md`
- **基线验证（迁移前参考，不算原生验收）**：
  - `npm test`：PASS（122 files / 864 tests）
  - `npm run build`：PASS（typecheck 0 error + Vite build）
  - `npx playwright test --workers=1`：PASS（256/256 across 4 viewports, 11.1m）
  - `.\gradlew.bat :app:testDebugUnitTest`：31/32 PASS（记录 1 项既有基线漂移：`MedicationAlarmContractTest.java:146` 断言 `"⏰ 该吃药了"`，留待阶段 4 修复）
  - `.\gradlew.bat :app:assembleDebug`：PASS（`BUILD SUCCESSFUL in 45s`）
- **版本与打包说明**：本阶段为文档与基线盘点，不递增版本号、不生成发布 APK、不推送远端。
- **下一步**：进入阶段 1（搭建原生模块、锁定依赖兼容矩阵、建立 Material 3 Expressive 设计系统与共享组件、编写预览与无障碍/48dp/Edge-to-Edge Compose UI 测试并在真机验收）。

---

## Phase 1：原生模块与 Material 3 Expressive 设计系统（DONE，待真机重连补跑 UI 实测）

- **依赖兼容矩阵（经 Google Maven & Maven Central POM 实测锁定，兼容 AGP 8.13.0 / Gradle 8.14.3 / compileSdk 36 / Kotlin 2.3.10）**：
  - `androidx.compose.*` `1.10.3`、`androidx.compose.material3:material3` + `material3-adaptive-navigation-suite` `1.4.0`、`material-icons-extended` `1.7.8`、`lifecycle` `2.9.4`、`kotlinx-coroutines` `1.10.2`、`kotlinx-serialization` `1.8.1`、`KSP2` `2.3.6`、`Room` `2.7.2`、`DataStore` `1.2.0`、`Navigation Compose` `2.9.6`、`WorkManager` `2.10.5`、`OkHttp` `4.12.0`。
  - 保留原有 Capacitor 依赖与 `.MainActivity` 启动入口不变；仅在 `AndroidManifest.xml` 增加非 launcher 的 `NativeDesignPreviewActivity`（`exported=false`）。
- **交付文件**：
  - `android/variables.gradle`, `android/build.gradle`, `android/app/build.gradle`, `android/app/src/main/AndroidManifest.xml`
  - `android/app/src/main/java/com/medbox/app/nativeapp/ui/theme/{Color,Type,Shape,MedboxTheme}.kt`
  - `android/app/src/main/java/com/medbox/app/nativeapp/ui/components/{MedboxButtons,MedboxChips,MedboxSegmentedControl,MedboxStepper,MedboxPickers,MedboxSheetsAndDialogs,MedboxFeedback,MedboxScaffold,NativeDesignPreview}.kt`
  - `android/app/src/main/java/com/medbox/app/nativeapp/NativeDesignPreviewActivity.kt`
  - `android/app/src/test/java/com/medbox/app/nativeapp/ui/theme/MedboxDesignTokensTest.kt`
  - `android/app/src/androidTest/java/com/medbox/app/nativeapp/ui/MedboxDesignSystemUiTest.kt`
- **验证结果**：
  - `.\gradlew.bat :app:assembleDebug`：PASS（`BUILD SUCCESSFUL`）
  - `.\gradlew.bat :app:testDebugUnitTest --tests "...MedboxDesignTokensTest"`：PASS（浅/深色品牌及 4 态/4 时段实色 WCAG AA ≥ 4.5:1、14sp 底线、关怀大字缩放、`tnum` 等宽数字、48dp/52dp 热区与形状刻度全部通过）
  - `.\gradlew.bat :app:assembleDebugAndroidTest`：PASS
  - `.\gradlew.bat :app:connectedDebugAndroidTest`（`MedboxDesignSystemUiTest`）：执行安装前 USB 设备 `a63f9d0f` 断开（`device not found`），待真机重连后随阶段 2 `MigrationTestHelper` 一并真机实测。
- **下一步**：进入阶段 2（Room 数据层、导出 schema、`MigrationTestHelper`、Preferences DataStore、Keystore 凭据仓库与事务型领域仓库）。

---

## Phase 2：Room 数据层、偏好存储、Keystore 凭据库与领域仓库（DONE，待真机重连补跑仪器化迁移/事务测试）

- **架构与 Schema 设计**：
  - 全量覆盖旧 IndexedDB 主库 10 表 + 云同步增量状态 `cloud_sync_state` + 极旧库归档 `legacy_archive_kv` + 迁移审计 `migration_audits`（共 13 张 Room 表）。
  - 高频查询字段（如 `deleted`、`updated_at`、`expiry_local_date`、`med_id`、`due_at`、`occurrence_id`、`source_rule_id`、`effective_date`、`timestamp`、`session_id`）建强类型索引列；嵌套子对象与未知历史字段保在受控 `*_json` / `extra_json` 列。
  - 照片二进制落盘应用私有目录 `files/med_photos/`，Room `photos` 表仅保存索引、路径与 SHA-256，防止 SQLite CursorWindow 溢出与同步明文泄漏。
  - 启用 KSP2 `room.schemaLocation` 导出真实 schema v1 (`1.json`) 与 v2 (`2.json`) 并检入 `android/app/schemas/`；`MedboxDatabase` 提供幂等 `MIGRATION_1_2`，严格禁止 `fallbackToDestructiveMigration()`（已加入单测守卫）。
- **偏好与安全边界**：
  - `NativePreferencesStore`（Preferences DataStore）仅保存非敏感设置；
  - `NativeSecretStore` 使用 `AndroidKeyStore` 256-bit `AES/GCM/NoPadding`（AAD 绑定 key 名、SHA-256 哈希文件名、原子 rename 落盘至 `noBackupFilesDir`）隔离保存 AI 密钥、云账号令牌与局域网配对密钥。
- **交付文件**：
  - `android/app/build.gradle`
  - `android/app/schemas/com.medbox.app.nativeapp.data.MedboxDatabase/{1,2}.json`
  - `android/app/src/main/java/com/medbox/app/nativeapp/data/MedboxDatabase.kt`
  - `android/app/src/main/java/com/medbox/app/nativeapp/data/entity/*.kt`（10 文件，13 实体）
  - `android/app/src/main/java/com/medbox/app/nativeapp/data/dao/*.kt`（10 DAO）
  - `android/app/src/main/java/com/medbox/app/nativeapp/data/preferences/NativePreferencesStore.kt`
  - `android/app/src/main/java/com/medbox/app/nativeapp/data/security/NativeSecretStore.kt`
  - `android/app/src/main/java/com/medbox/app/nativeapp/data/repository/{InventoryUnitRules,MedicationRepository,IntakeAndInventoryRepository,AssistantRepository,PhotoStorageRepository}.kt`
  - `android/app/src/test/java/com/medbox/app/nativeapp/data/DataLayerUnitTest.kt`
  - `android/app/src/androidTest/java/com/medbox/app/nativeapp/data/{MedboxDatabaseMigrationTest,MedboxRepositoriesInstrumentedTest}.kt`
- **验证结果**：
  - `.\gradlew.bat :app:kspDebugKotlin :app:assembleDebug :app:assembleDebugAndroidTest`：PASS（`1.json` & `2.json` 均成功导出，App 与 AndroidTest APK 均编过）
  - `.\gradlew.bat :app:testDebugUnitTest --tests "com.medbox.app.nativeapp.*"`：PASS（10/10 全部通过：覆盖设计令牌 WCAG AA 对比度、单位兼容、过期边界、排程快照确定性、防重回滚队列、AES-GCM AAD 防篡改、导出 Schema 存在性与禁用 destructive fallback）
  - `connectedDebugAndroidTest`（真机 `PHK110` / Android 16 实测）：
    - `MedboxDatabaseMigrationTest`：**1/1 PASS**（真实 `MigrationTestHelper` v1→v2 + 幂等重试 + 软删除 + 未知 `extra_json` 保留）
    - `MedboxRepositoriesInstrumentedTest`：**5/5 PASS**（幂等打卡、防双倍回滚、双模式预扣、过期回滚、软删恢复、200 条裁剪、真实 AndroidKeyStore AES-GCM）
    - `MedboxDesignSystemUiTest`：首轮 2/3 PASS，捕获 `MedboxSnackbarCard` 将 5s 消失耦合在帧动画导致减弱动效下提前关闭的缺陷；已修复（解耦墙钟 `delay(totalMs)` 与进度动画）并重新通过 `assembleDebug` + `assembleDebugAndroidTest`，待下次真机连接复测 9/9。
- **下一步**：进入阶段 3（v1.4.3 IndexedDB 一次性无损导入：同源只读分块导出桥、临时区校验与 SHA-256 核对、幂等 Room 事务导入、迁移状态 UI 与覆盖升级测试）。

---

## Phase 3：v1.4.3 IndexedDB 一次性无损导入（DONE，待真机重连跑同源 WebView 实测）

- **交付文件**：
  - `android/app/src/main/assets/legacy-migration/{exporter.html,exporter.js}`（最小无界面只读同源导出器，25 条分批 + 64KB 照片分块 + 原始二进制 SHA-256）
  - `android/app/src/main/java/com/medbox/app/nativeapp/migration/{LegacyMigrationModels,LegacyStagingStore,LegacyCapacitorSecureStorageReader,LegacyExportBridge,LegacyIndexedDbMigrator}.kt`
  - `android/app/src/main/java/com/medbox/app/nativeapp/ui/migration/MigrationStatusScreen.kt`
  - `android/app/src/test/java/com/medbox/app/nativeapp/migration/LegacyIndexedDbMigratorUnitTest.kt`
  - `android/app/src/androidTest/java/com/medbox/app/nativeapp/migration/LegacyMigrationInstrumentedTest.kt`
  - 更新 `docs/architecture/native-feature-parity.md`
- **关键契约**：
  - 仅在 `https://localhost/__medbox_legacy_migration__/` 只读运行，屏蔽外网且绝不加载旧版主站；不删除或改写旧库；
  - 暂存区先验 JSON 语法、各表计数、ID 唯一性及照片长度/SHA-256，单事务幂等落库（兼容 `inflateMed`/`normalizeMedication` 旧字段），回读全库核对摘要一致后才写 `migration_complete`；
  - 纯 Android 直读旧 `WSSecureStorageSharedPreferences` + `AndroidKeyStore` 密文迁入 `NativeSecretStore`，并内置 JSON 备份导入兜底通道。
- **验证结果**：
  - `.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest`：PASS
  - `.\gradlew.bat :app:testDebugUnitTest --tests "com.medbox.app.nativeapp.*"`：PASS（全部通过）
  - `LegacyMigrationInstrumentedTest`（真实 `https://localhost` WebView IndexedDB 150KB 分块照片 + 两次幂等迁移 + 空库 + 崩溃重试 + 备份兜底）：已编译打包待真机在线补跑。
- **下一步**：进入阶段 4（排程引擎 100% 等价移植、原生精确闹钟调度器与重排、通知通道分级与静默更新通道、打卡与撤销用例闭环）。

---

## Phase 4：排程、提醒、打卡与库存领域服务（DONE，待真机重连连同阶段 1/3 一并跑仪器化测试）

- **交付文件**：
  - `android/app/src/main/java/com/medbox/app/nativeapp/domain/schedule/{MedicationScheduleEngine,ReminderPlanBuilder}.kt`（1:1 移植 `medicationSchedule.ts` 与 `medicationReminderPlan.ts`，覆盖周几、周期用药、首日复核、历史不可变修订、legacy log ID、DST/时区、自定义时段与多时间点、4 次重推上限）
  - `android/app/src/main/java/com/medbox/app/nativeapp/domain/inventory/InventoryDomainService.kt`（1:1 移植剂量建议、日耗推算、低库存阈值与 `calculateRestockPlan` 补货优先级）
  - `android/app/src/main/java/com/medbox/app/nativeapp/domain/intake/IntakeUseCases.kt`（单药/整组打卡、跳过、5 秒撤销与通知取消/重排闭环）
  - `android/app/src/main/java/com/medbox/app/AlarmContractBridge.java`、`android/app/src/main/java/com/medbox/app/nativeapp/platform/reminders/{NativeNotificationChannels,AlarmScheduler,NativeAlarmRescheduleHelper}.kt`（纯 Android 调度解耦 Capacitor，严格隔离 `app_update_channel` 低优先级静默通道与前台免打扰门控）
  - 更新 `MedicationAlarmBootReceiver.java`（保留旧恢复同时联动原生 Room 重排）与修复既有基线 `MedicationAlarmContractTest.java:146` 漂移断言
  - `android/app/src/test/java/com/medbox/app/nativeapp/domain/ScheduleAndInventoryParityTest.kt`
  - `android/app/src/androidTest/java/com/medbox/app/nativeapp/domain/AlarmAndIntakeFlowInstrumentedTest.kt`
- **验证结果**：
  - `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`：全仓 Android JVM 单测（含全部既有 32 项 + 阶段 1–4 全部新增测试）**50/50 PASS**，`BUILD SUCCESSFUL`。
  - 真机 `PHK110`（Android 16 / API 36）全量仪器化测试：`am instrument -w -e package com.medbox.app.nativeapp` → **`OK (15 tests)` in 8.976s**（`MedboxDesignSystemUiTest` 3/3、`MedboxDatabaseMigrationTest` 1/1、`MedboxRepositoriesInstrumentedTest` 5/5、`LegacyMigrationInstrumentedTest` 4/4 含真实 `https://localhost` WebView IndexedDB 150KB 分块迁移与两次幂等、`AlarmAndIntakeFlowInstrumentedTest` 2/2）。

---

## Phase 5：原生主壳、今日页、药品库与 3 步编辑流程（DONE）

- **交付文件**：
  - `android/app/build.gradle`（新增 `navigation-compose:2.9.6`）
  - `android/app/src/main/AndroidManifest.xml`（新增非启动 `.nativeapp.MainActivity`，`android:exported="false"`，正式启动入口保持旧 `.MainActivity` 不变）
  - `android/app/src/main/java/com/medbox/app/nativeapp/{NativeAppContainer,MedboxApp,MainActivity}.kt`（自适应导航：手机底部 `NavigationBar` / 平板宽屏 `NavigationRail`、返回键分层回退、真实 DataStore 驱动主题/动态色/关怀大字、接入旧数据迁移入口）
  - `android/app/src/main/java/com/medbox/app/nativeapp/ui/navigation/MedboxDestinations.kt`（5 主入口 + 全部二级路由）
  - `android/app/src/main/java/com/medbox/app/nativeapp/ui/today/{TodayViewModel,TodayScreen}.kt`（真实 Room 5 源 Flow 排程投射、周历、进度卡、时段筛选、「下一顿」高亮、单药/整组打卡、跳过、5 秒撤销、详情底抽屉、零假药空态）
  - `android/app/src/main/java/com/medbox/app/nativeapp/ui/medications/{MedicationsViewModel,MedicationsScreen,MedEditViewModel,MedEditScreen}.kt`（搜索/分类/排序、响应式双列网格、居中垂直流 + 2dp 主色轻描边批量选择、批量启用/停用/改时段/软删 + 5 秒撤销恢复、3 步向导完整覆盖档案/照片/身份/结构化剂量确认/时段与精确时间/星期/周期用药/库存与有效期）
  - `android/app/src/test/java/com/medbox/app/nativeapp/Phase5NavigationAndStateTest.kt`
  - `android/app/src/androidTest/java/com/medbox/app/nativeapp/ui/Phase5CoreFlowsUiTest.kt`
- **验证结果**：
  - `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`：全仓 JVM 单测全绿，`BUILD SUCCESSFUL`，原生代码 0 编译警告。
  - 真机 `PHK110`（Android 16 / API 36）全量仪器化测试：`am instrument -w -e package com.medbox.app.nativeapp` → **`OK (20 tests)` in 20.151s**（含阶段 5 新增 5 项全真测试：空库零假药、新建→今日打卡→5 秒撤销→编辑→批量删→5 秒撤销恢复真实落库、840dp 平板切换 `NavigationRail`、暗色关怀模式 52dp 热区、320dp 窄屏无崩无截断；顺带修复进入批量模式时旧 Snackbar 遮挡底部批量栏的交互问题）。

---

## Phase 6：分药、历史、完整库存与数药片视觉引擎（DONE）

- **交付文件**：
  - `android/app/build.gradle`（新增 `okhttp:4.12.0`）
  - `android/app/src/main/java/com/medbox/app/nativeapp/platform/tts/NativeTtsController.kt`（纯 Kotlin 中文 TTS 引擎，替代 `MedboxTtsPlugin`）
  - `android/app/src/main/java/com/medbox/app/nativeapp/platform/media/NativeImageSaver.kt`（纯 Kotlin MediaStore 存相册与 FileProvider 分享，替代 `MedboxImageSaverPlugin`）
  - `android/app/src/main/java/com/medbox/app/nativeapp/platform/scanner/NativeBarcodeScanner.kt`（CameraX + ZXing 多码制扫码组件与手动兜底）
  - `android/app/src/main/java/com/medbox/app/nativeapp/domain/pills/{PillDetectionEngine,PillCounterOrchestrator}.kt`（1:1 移植数药片 3.0/4.0 本地视觉引擎 + 云端 `/api/count-pills` 防 HTTP 200 空结果盲信自动本地复核编排 + 坐标叠加渲染器）
  - `android/app/src/main/java/com/medbox/app/nativeapp/domain/sorting/SortDraftStore.kt`（按本地日期原子持久化的可恢复分药草稿）
  - `android/app/src/main/java/com/medbox/app/nativeapp/domain/inventory/RestockReceiptRenderer.kt`（纯离线 Canvas/Bitmap 购药对账小票 PNG 渲染器）
  - `android/app/src/main/java/com/medbox/app/nativeapp/ui/sorting/{SortingViewModel,SortingScreen}.kt`（扣库存模式明确展示/切换、逐盒分药向导、每格核对、TTS 播报/慢速、CameraX 扫码、交互式点按修正数药片与写回库存）
  - `android/app/src/main/java/com/medbox/app/nativeapp/ui/history/{HistoryViewModel,HistoryScreen}.kt`（近 7/30/90 天、油墨简洁达成率多段条、横滚 ≥48dp 本地日期日历、打卡+分药记录、90 天补卡/跳过/清除修正）
  - `android/app/src/main/java/com/medbox/app/nativeapp/ui/inventory/{InventoryViewModel,InventoryScreen}.kt`（健康概览、5 态筛选、单药/批量补货盘点、完整操作流水与防双倍回滚撤销、购药计划与小票 PNG 预览/保存/分享）
  - 更新 `NativeAppContainer.kt`、`MedboxApp.kt`
  - `android/app/src/test/java/com/medbox/app/nativeapp/domain/Phase6PillAndSortingParityTest.kt`
  - `android/app/src/androidTest/java/com/medbox/app/nativeapp/ui/Phase6SortingHistoryInventoryUiTest.kt`
- **验证结果**：
  - `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`：全仓 JVM 单测全绿（含数药片 3.0 亮/暗/渐变/单侧投影+柔边反光+黑边干扰、4.0 吸塑板 2×5 与混装聚类、云端 200 空结果自动本地复核、TTS 播报文案与分药草稿日期隔离）。
  - 真机 `PHK110`（Android 16 / API 36）全量仪器化测试：`am instrument -w -e package com.medbox.app.nativeapp` → **`OK (24 tests)` in 26.961s**（含阶段 6 新增 4 项真机测试：分药草稿恢复→预扣 30→28→今日打卡不重扣、暗色库存 5 态筛选+补货+流水撤销+离线 PNG 小票校验、历史 ≥48dp 日格与 90 天修正、真实 Android Canvas 阴影场景数药片与坐标叠加图验证）。
  - 注：真实自然光/台面实拍手机药片照片待阶段 10 真机综合验收时现场拍摄/导入进一步目视复核。

---

## Phase 7：设置、权限、个人资料与本机工具（DONE）

- **交付文件**：
  - `android/app/src/main/java/com/medbox/app/nativeapp/platform/power/NativePowerSettings.kt`（纯 Kotlin 替代 `PowerSettingsPlugin`，涵盖电池优化白名单、通知/精确闹钟/锁屏全屏/悬浮窗直达与小米/华为/OPPO/一加/vivo 自启动防杀设置及应用详情兜底）
  - `android/app/src/main/java/com/medbox/app/nativeapp/platform/security/NativeSecurityAndStorageService.kt`（本机私有头像读写、Room/照片/缓存存储统计、安全清理临时缓存与未引用孤立图片、通知通道分级校验、严禁泄漏任何 Keystore 密钥的脱敏系统诊断报告）
  - `android/app/src/main/java/com/medbox/app/nativeapp/ui/settings/{SettingsViewModel,SettingsScreen}.kt`（设置首页 + 9 个分层子页：提醒时段与闹钟策略、外观/关怀大字/TTS 语音播报、权限与后台保活 + `ON_RESUME` 自动刷新、AI 权限与 Keystore 硬件加密密钥、数据迁移与存储清理、局域网/云同步偏好、软件更新与关于诊断）
  - 更新 `NativeAppContainer.kt`、`MedboxApp.kt`（全路由接入并移除旧临时设置桩）
  - `android/app/src/test/java/com/medbox/app/nativeapp/Phase7PlatformAndSecurityUnitTest.kt`（含静态断言守卫：原生代码零引用 `KeepAliveService`、DataStore 键零包含密钥字段）
  - `android/app/src/androidTest/java/com/medbox/app/nativeapp/ui/Phase7SettingsAndPermissionsUiTest.kt`（并顺带加固阶段 5/6/7 测试 `RuleChain` 关闭顺序）
- **验证结果**：
  - `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`：全仓 JVM 单测全绿，`BUILD SUCCESSFUL`。
  - 真机 `PHK110`（Android 16 / API 36）全量仪器化测试：`am instrument -w -e package com.medbox.app.nativeapp` → **`OK (26 tests)` in 31.795s**（实测覆盖昵称/主题/关怀大字持久化、AI Key 仅落盘 `AndroidKeyStore` 绝不进入 DataStore 或脱敏诊断报告、Android 16 真实通道分级 `app_update_channel == IMPORTANCE_LOW` 静默无声无振 vs `medication_alarm` 高优先级、全设置行 ≥ 48dp 热区）。
- **下一步**：进入阶段 8（云同步 E2EE 加密互通与三路合并、局域网纯 Android 同步管理器、AI 助手全部 31 项工具 + SSE 流式 + 原位打卡卡片、本地加密备份导入导出与 MockWebServer 协议测试）。

---

## Phase 8：云同步、局域网同步、AI 助手（31 项工具与原位打卡）与加密备份（DONE）

- **交付文件**：
  - `android/app/src/main/java/com/medbox/app/nativeapp/sync/cloud/{CloudCrypto,CloudThreeWayMerger,CloudSyncClient}.kt`（PBKDF2 60万次 + AES-256-GCM 密钥包装 + ECDH P-256 65B 未压缩公钥 + HKDF 家庭消息加密、同次离线打卡去重及基于基准重放可交换库存流水的三路合并器、强制 `ownerMismatch` 校验与 Keystore 隔离存储的 OkHttp 云同步客户端）
  - `android/app/src/main/java/com/medbox/app/nativeapp/sync/lan/{LanSyncCrypto,LanSyncManager}.kt`（与 `src/sync/lan/crypto.ts` 协议对齐的 HKDF + AES-256-GCM 加密帧、私网 IPv4 校验、TCP 38472 双向加密交换、UDP 38474 `MBLAN1:PROBE` 重发现、已配对设备存 Keystore、Room 单事务合并）
  - `android/app/src/main/java/com/medbox/app/nativeapp/sync/backup/LocalBackupService.kt`（≤5 MiB 限额、可选 PBKDF2 + AES-256-GCM 密码加密、绝不导出任何 Keystore 密钥、预扫描非破坏式合并导入）
  - `android/app/src/main/java/com/medbox/app/nativeapp/ai/{AssistantModels,AssistantToolRegistry,LlmStreamingClient}.kt`（**100% 注册并实现全部 31 项 AI 工具**、Balanced/Strict/Readonly 三档权限、会话撤销栈、Chat Completions + Responses API 双协议 SSE 流式解析与多图附件）
  - `android/app/src/main/java/com/medbox/app/nativeapp/ui/assistant/{AssistantViewModel,AssistantScreen}.kt`（纯实色 M3E 界面零液态玻璃、2 小时闲置自动新会话、历史抽屉、未配密钥态本地快捷指令与引导、**用药安排卡内嵌原位「已服」按钮 + 自动取消通知 + 5 秒可撤销 Snackbar**、大字达成率 + 紧凑多段彩条统计卡、防折行库存卡）
  - 更新 `NativeAppContainer.kt`、`MedboxApp.kt`（移除 `SecondaryBackStubScreen`，全路由接入）、`NativePreferencesStore.kt`、`SettingsViewModel.kt`、`SettingsScreen.kt`（云同步登录/退出/增量检查、局域网设备配对/探测/同步、本地加密备份导出与预扫描合并导入）与 6 张 Room Entity `@Serializable`
  - `android/app/src/test/java/com/medbox/app/nativeapp/Phase8SyncAndAiProtocolTest.kt`
  - `android/app/src/androidTest/java/com/medbox/app/nativeapp/ui/Phase8AssistantAndBackupUiTest.kt`
- **验证结果**：
  - `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`：全仓 JVM 单测 **69/69 PASS**（含 31/31 工具 100% 对照断言、PBKDF2/AES-GCM/ECDH/HKDF 互通与防篡改、离线同次打卡去重与独立补货重放交换律/幂等律、本地 HTTP 服务器模拟 `/auth/login`、`ownerMismatch` 409、`/sync/pull`、`/sync/push` 冲突、Chat Completions & Responses SSE 流式与 401/429 错误）。
  - 真机 `PHK110`（Android 16 / API 36）全量仪器化测试：`am instrument -w -e package com.medbox.app.nativeapp` → **`OK (30 tests)` in 41.706s**（含阶段 8 新增 4 项真机实测：31 工具三档权限拦截与 `undo_last_assistant_action` 撤销、明文/加密备份零密钥泄漏与非破坏式合并导入、真实本机回环 TCP 加密双库同步收敛、AI 助手用药卡内嵌原位「已服」打卡→取消闹钟通知→扣库存 15→14→5 秒 Undo 恢复 15 与会话抽屉）。
  - 注：两台实体手机跨设备实网云同步与局域网同步留待阶段 10 真机综合验收清单由用户双机复核。
- **下一步**：进入阶段 9（原生更新器 `NativeAppUpdater`、闹钟页彻底移除 `io.github.kyant0:backdrop` 液态玻璃、门禁核验后切换 `MainActivity` 为原生入口并退场 Capacitor/Cordova/Web 主站）。

---

## Phase 9：原生更新器与旧 WebView / Capacitor 彻底退场（DONE）

- **交付文件**：
  - `android/app/src/main/java/com/medbox/app/lansync/{ApkIntegrity,ResumableHttpDownloader}.java`（提升为 `public`、新增流式 `sha256File` 与内置 `formatBytes`，彻底解除对 `ApkDistributionPlugin` 的耦合）
  - `android/app/src/main/java/com/medbox/app/nativeapp/update/NativeAppUpdater.kt`（纯原生 APK 更新器：读取 `/version.json`、强制 HTTPS + 官方域名白名单 `xiaoyaohe.pages.dev`、4 线程 HTTP Range 断点续传、SHA-256 + 包名 + 签名证书 + 防降级四重验签且错包立删、局域网 38473 探针、静默低优先级通知前台免打扰、`canRequestPackageInstalls` + `FileProvider` 系统安装器拉起；**彻底移除 Web Bundle 热更新通道**）
  - `android/app/src/main/java/com/medbox/app/nativeapp/platform/reminders/PendingAlarmActionReplayer.kt`（将锁屏闹钟页/通知栏挂起的「已服/跳过」动作直连 Room 事务并精确 acknowledge）
  - `android/app/src/main/java/com/medbox/app/MedicationAlarmActivity.kt`（彻底移除 `io.github.kyant0:backdrop` 与 `shapes` 液态玻璃滤镜，改为纯实色 M3E 胶囊按钮 + 1dp 物理微边框 + ≥48dp/52dp 热区）
  - `android/app/src/main/java/com/medbox/app/nativeapp/MainActivity.kt`（切换为正式 `MAIN/LAUNCHER` 入口，冷启动零 WebView 实例化，仅当检测到未迁移旧版 `https_localhost_0.indexeddb.leveldb` 或 `WSSecureStorageSharedPreferences.xml` 且 Room 为空时才拉起一次性只读导入器；`onResume` 自动重放锁屏闹钟动作并重排精确闹钟）
  - 清理旧系统组件与依赖：更新 `AndroidManifest.xml`、`settings.gradle`、`app/build.gradle`、`proguard-rules.pro`、`MedicationAlarmBootReceiver.java`、`MedicationAlarmContract.java`、`ReminderTimeChangeReceiver.java`；**删除** `MainActivity.java`、`KeepAliveService.java`、6 个 `*Plugin.java`、`LanSyncSessionTest.java`、`assets/public/` 与 `capacitor.*.json`（仅保留最小只读一次性 `assets/legacy-migration/exporter.{html,js}`，移除目标版本 `v1.6.0`）
  - 接线 `NativeAppContainer.kt`、`MedboxApp.kt`、`SettingsViewModel.kt`、`SettingsScreen.kt`（软件更新子页全流程检查/4 线程下载/四重校验/安装）
  - `android/app/src/test/java/com/medbox/app/nativeapp/Phase9UpdateAndZeroWebTest.kt`
- **验证结果**：
  - `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease`：**BUILD SUCCESSFUL**，JVM 单测 **72/72 PASS**（15 suites，含 4 线程 HTTP Range 下载校验、SHA-256 篡改删包拦截、HTTPS 白名单、全仓零 Capacitor/零 backdrop/零 `assets/public`/核心启动链零 WebView 静态审计）。
  - 真机 `PHK110`（Android 16 / API 36）纯原生无 Capacitor 包全量仪器化测试：`am instrument -w -e package com.medbox.app.nativeapp` → **`OK (30 tests)` in 38.65s**。
  - **Release APK 体积、内容与签名比对**：
    - 旧版 v1.4.3 Release APK：`21,140,651` 字节（`20.16 MB`），签名 SHA-256：`a6b6d925609abff7c65f1688a34b91bd3fdb603921f43a8e9ede880edba75321`
    - 新版纯原生 Release APK：`21,132,970` 字节（`20.15 MB`，**净减 `7,681` 字节 / `-0.01 MB`**），SHA-256：`35323e777b3672981f524120a70d2b13493b01a11b6b144cc3ba4089b8e64eb9`；签名 SHA-256 与 v1.4.3 **100% 一致**；APK 仅含 `assets/dexopt/baseline.prof{,m}` 与 `assets/legacy-migration/exporter.{html,js}`，禁项扫描 `0`。
- **下一步**：进入阶段 10（真机 `PHK110` 执行真实 v1.4.3 Release APK → 纯原生 Release APK 覆盖升级验证、断网冷启动、无障碍/UI 检查、同步更新 `design/design.md`、`docs/architecture/native-feature-parity.md`、`docs/releases/GUIDE.md` 并汇总 9 项验收矩阵）。

---

## Phase 10：端到端真机验收与文档收口（DONE，待用户授权后执行版本递增与线上发版）

- **交付文件**：
  - `design/design.md`（升级至 v2.1.0，同步 Android 纯原生 Jetpack Compose + M3E 组件映射、无障碍/热区/实色微质感与原生门禁命令）
  - `docs/architecture/native-feature-parity.md`（更新至阶段 0–10 全量落地，登记一次性旧版导入器留存清单及 `v1.6.0` 移除计划、APK 体积构成与 9 项验收矩阵）
  - `docs/releases/GUIDE.md`（更新 Android 端纯原生 4 线程断点下载 + 四重验签更新链路，明确 Android 端不再使用 Web Bundle 热更新）
  - `docs/handoffs/native-migration.md`（全阶段验收记录与待用户手工复核项透明说明）
- **真机 `PHK110`（Android 16 / API 36）真实正式包覆盖升级实测**：
  1. 卸载 Debug 包 → 安装官方 `medbox/release/xiaoyaohe-1.4.3-android-release.apk` → 启动 v1.4.3 Capacitor（PID `28320`）生成旧 WebView Profile；
  2. 直接执行 `adb install -r` 覆盖安装新版纯原生 Release APK（`21,132,970` 字节，证书 SHA-256 `a6b6d925...ba75321` 与 v1.4.3 100% 一致）→ **`Success`**；
  3. 覆盖后首次冷启 `com.medbox.app/.nativeapp.MainActivity`：`LaunchState: COLD`, `TotalTime: 455ms`, PID `29738`, UI 树命中原生文本 `True`, `AndroidRuntime:E` 零崩溃；
  4. 强停后二次冷启：`LaunchState: COLD`, **`TotalTime: 302ms`**, PID `30218`, `AndroidRuntime:E` 零崩溃；
  5. Release 真机 `dumpsys notification` 通道实测：`medication_alarm_v2` (`mImportance=4`, `mVibrationEnabled=true`, `mShowBanner=true`)、`inventory_normal_v1` (`mImportance=3`, `mSound=null`, `mShowBanner=false`)、`app_update_channel` (`mImportance=2`, `mSound=null`, `mLights=false`, `mVibrationEnabled=false`, `mShowBanner=false`, `mShowBadge=false`)。
- **线上只读端点核验**：
  - `GET https://xiaoyaohe.pages.dev/version.json` → `HTTP 200`（`version: 1.4.3`, `versionCode: 111`, `updateScope: native`）；
  - `HEAD https://xiaoyaohe.pages.dev/api/download?tag=v1.4.3` → `HTTP 200`, `Content-Length=21140651`, `Accept-Ranges=bytes`。
- **发版门禁与待用户真机手工复核项**：
  - 严格遵守发布红线：未获用户明确发布授权前，**未递增版本号/versionCode、未推送远端、未创建 GitHub Release、未向用户桌面复制任何构建产物**，亦未改动 `medbox/` 与 `worktrees/medbox-gpt/`。
  - 需用户线下双机/真实环境复核的物理场景：① 两台实体手机跨设备实网云同步与局域网同步；② 长时间 Doze 深度息屏及手动切换系统时区后的精确响铃；③ 真机 TalkBack 语音朗读与手势导航/横屏操作；④ 自然光台面与单侧投影实拍药片照片清点。

---

## Phase 11：动效体系与界面文案精简（DONE，未推送）

- **范围**：全站动效令牌与转场、控件 / 列表 / 状态切换动效；全界面文案精简（删除自证式表述、冗余解释与技术黑话）。不改动数据层、领域逻辑与测试契约（仅 1 处断言随文案同步）。
- **动效（用户明确要求：不要淡入淡出式弱渐变，要看得见的强过渡）**：
  - `ui/theme/Motion.kt`（新建）：`MedboxMotion` 令牌（180 / 260 / 320 / 140ms、五条缓动、按压 0.96、视差 1/4）、`medboxTween` / `medboxSpring`（系统关闭动画时自动 `snap()`）、页面转场 `medboxAxisEnter/Exit`（主标签同向横移 1/3 屏宽）、`medboxPushEnter/Exit`、`medboxPopEnter/Exit`（二级页整屏右滑 + 1/4 视差）、页内状态 `medboxStateTransitions()`（0.6 倍缩放弹出，弹簧阻尼 0.6）、`medboxRiseTransitions()`、`LazyItemScope / LazyGridItemScope.medboxAnimateItem()`、`Modifier.medboxPressScale()`。
  - `MedboxApp.kt` NavHost 接入方向性标签转场与 push / pop；`MedboxButtons` / `MedboxSegmentedControl` / `MedboxSheetsAndDialogs` / `MedboxChips` 接入按压缩放、滑块指示器、选中色过渡。
  - 今日、药品库、药品编辑、分药、库存、历史、设置、AI 助手 8 个界面接入列表 / 卡片 / 状态动效；分药「列表 ↔ 向导」改为纵向滑入滑出；设置「发现新版本」卡片与 AI 助手待确认卡片出现 / 消失带过渡；AI 助手用药卡原位「已服」按钮切为已服徽标带缩放过渡。
- **文案精简（19 个文件）**：8 个界面文件 + `SettingsViewModel` / `AssistantViewModel` / `NativeAppUpdater` / `MigrationStatusScreen` / `NativeSecurityAndStorageService` / `SortingViewModel` / `TodayViewModel` / `HistoryViewModel` / `CloudSyncClient` / `LanSyncManager` / `RestockReceiptRenderer`；原则：删自证式表述、冗余解释与技术黑话（Keystore、AlarmManager、PBKDF2 / AES、HTTP Range、SHA-256、IPv4 网段、线程数等），保留破坏性确认的后果说明与无障碍描述。
- **验证结果**：
  - `.\gradlew.bat :app:compileDebugKotlin`：PASS
  - `.\gradlew.bat :app:testDebugUnitTest`：PASS（`BUILD SUCCESSFUL`；同步将 `Phase9UpdateAndZeroWebTest` 对更新器提示语的断言由 `SHA-256` 改为 `校验失败`）
  - `.\gradlew.bat :app:assembleDebug`：PASS
  - 仪器化测试与真机验收：本轮未跑（改动为纯 UI 动效与文案，未触及数据层）
- **未做 / 待用户拍板**：
  - 动效强度需真机目视确认（当前主标签为 1/3 屏宽同向滑动 + 淡入淡出，二级页为整屏右滑 + 1/4 视差）。
  - Debug 包与设备上现有 Release 包签名不同，无法直接覆盖安装；真机验收需另出 Release 包。
  - 版本号未动、未推送远端、未创建 GitHub Release、未向用户桌面复制任何构建产物。
---

## Phase 12：动效改为 Material 3 expressive 那套（DONE，未推送）

- **范围**：页面转场、卡片到详情页的容器变形、预测式返回、控件动效。只动表现层，不动数据层与领域逻辑。
- **一个必须记住的事实**：material3 1.4.0 里 `MotionScheme` 和 `MaterialExpressiveTheme` 都是 internal，App 代码拿不到库里的动效规范。所以 `ui/theme/Motion.kt` 按库 expressive 令牌的同一组弹簧参数落地（数值从库字节码读出：空间 默认 0.8/380、快 0.6/800、慢 0.8/200；效果 默认 1.0/1600、快 1.0/3800）。库自带控件仍用库自己的动效。
- **交付文件**：
  - `ui/theme/Motion.kt`（重写）：去掉固定时长与缓动曲线，改为弹簧；`medboxSpatial` / `medboxSpatialSlow` / `medboxEffects` / `medboxEffectsFast`；转场 `medboxSharedAxisXEnter/Exit`（主标签，30dp 同向位移 + 交叉淡入）、`medboxFadeThroughEnter/Exit`（其余页面，92% 缩放淡入）、`medboxContainerEnter/Exit`（容器变形页只做交叉淡入）；页内状态、列表位移同样换成弹簧。系统关闭动画时仍然全部 `snap()`。
  - `MedboxApp.kt`：`NavHost` 包进 `SharedTransitionLayout`，按路由选择转场；返回手势由 NavHost 自带的预测式返回驱动。
  - `ui/navigation/MedboxSharedTransition.kt`（新建）：`medboxShared(key)`，两端用同一个 key 即可做容器变形。
  - `ui/medications/MedicationsScreen.kt` / `MedEditScreen.kt`：药品卡片与编辑页根容器配对（`med_<id>`）。
  - `ui/settings/SettingsScreen.kt`：设置行与子页根容器配对。
  - `ui/components/MedboxSegmentedControl.kt`：换成库自带 `SingleChoiceSegmentedButtonRow` + `SegmentedButton`（跑道形、选中带对勾、形状变形），保留 `itemTagPrefix` 测试标签。
  - `ui/components/MedboxButtons.kt`、`MedboxChips.kt` 等：去掉自定义按压缩放和按钮圆角变化，只留库自带涟漪。
  - `androidTest/.../MedboxDesignSystemUiTest.kt`：分段按钮角色断言由 `Role.Tab` 改为库自带的 `Role.RadioButton`。
- **验证结果**：
  - `:app:compileDebugKotlin` PASS；`:app:testDebugUnitTest` PASS；`:app:assembleRelease` PASS（`21,149,354` 字节）。
  - 真机 `a63f9d0f`（PHK110，Android 16）覆盖安装成功，启动无崩溃；logcat 无应用异常。
  - 把系统动画放慢 6 倍后连拍确认：设置行 → 子页容器变形（前进、返回都正常）；左缘滑动返回时容器跟随手势收缩（预测式返回生效）；主标签切换为 30dp 同向位移 + 交叉淡入；分段控件为库原生外观。
  - 药品卡片 → 编辑页的容器变形**未在真机上验证**：当时药箱为空，没有卡片可点。它与设置行用的是同一套机制。
  - 仪器化测试本轮未跑（Debug 包与设备上的正式包签名不同，覆盖安装会丢数据）。
- **未做 / 待用户拍板**：
  - 静态外观没有向参考图靠拢（卡片 1px 描边、顶栏样式、列表行版式都没动），因为这与项目现有规则冲突，需要用户同意。
  - 版本号未动、未推送远端、未向用户桌面复制任何构建产物。
