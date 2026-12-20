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
