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
