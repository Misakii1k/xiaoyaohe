# 小药盒纯原生 Android 架构重构与原生云更新方案（路线 A）

> **当前迭代版本**：`v1.5.0`（`versionCode = 112`，保持 `applicationId = "com.medbox.app"` 与同一 Release 签名证书，支持从 v1.4.3 无缝覆盖安装；待全量视觉与交互验收无误后正式晋升 `v2.0.0`）  
> **开发分支**：`feature/android-native-m3e`（基于 v1.4.3 `24bde3b`）  
> **核心决策**：全面退出 Capacitor / WebView，转向 **纯原生 Kotlin + Jetpack Compose + Material 3 Expressive（Compose Material 3 1.5.0）**；**彻底废除 Web 增量热更新（`web-bundle.zip`）**，全链路切换为 **纯安卓原生 APK 云更新（默认 2 线程断点续传）**。

## 1. 现有 `android/` 原生资产盘点（高复用底座）

`medbox/android/` 已经具备 Kotlin 2.3.10、Java 21、AGP 8.13、Compose、CameraX 与 ZXing 基础，约 40% 的底层能力可直接继承：

| 现有原生文件 | 2.0 处置策略 | 说明 |
|---|---|---|
| `AlarmAudioPlayer.kt` / `AlarmRingService.java` / `MedicationAlarmContract.java` / `MedicationAlarmReceiver.java` / `MedicationAlarmBootReceiver.java` / `ReminderTimeChangeReceiver.java` | **直接复用** | 已经过大量真机打磨的闹钟与响铃引擎，仅需将 `MedicationAlarmPlugin.java` 剥离 Capacitor 接口，改为纯 Kotlin `AlarmScheduler` |
| `MedicationAlarmActivity.kt` | **保留逻辑、升级 UI** | 移除 `io.github.kyant0:backdrop` 液态玻璃依赖，全面换装 M3 Expressive 高对比实色 Compose 界面 |
| `lansync/ResumableHttpDownloader.java` / `ApkIntegrity.java` | **核心复用（升级为纯安卓更新引擎）** | 4 线程 HTTP Range 分片并发 + 断点续传 + SHA-256 校验，剥离 Capacitor 桥接后直接驱动原生 APK 云更新 |
| `lansync/FrameCodec.java` / `LocalIpv4Address.java` / `LanSyncPlugin.java` | **剥离 Capacitor 后复用** | 转为纯 Kotlin `LanSyncManager`（含局域网设备发现、数据同步与局域网 APK 互传） |
| `KeepAliveService.java` / `MedboxAccessibilityService.kt` / `PowerSettingsPlugin.java` / `MedboxTtsPlugin.java` / `MedboxImageSaverPlugin.java` | **剥离 Capacitor 后复用** | 全部去掉 `@CapacitorPlugin` 封装，转为标准 Android Service / Helper 类供 ViewModel 直接调用 |
| `MainActivity.java` | **重写为 `MainActivity.kt`** | 从 `BridgeActivity`（Capacitor WebView）改为纯 `ComponentActivity` + `enableEdgeToEdge()` + `setContent { MedboxApp() }` |
| `lansync/ApkDistributionPlugin.java` | **重构为 `NativeAppUpdater.kt`** | **删除全部 `web-bundle.zip` 解压与基座切换代码**，仅保留原生 APK 下载、SHA-256 校验与系统安装拉起 |

## 2. 纯原生 2.0 技术栈与依赖矩阵

移除 `:capacitor-android`、`:capacitor-cordova-android-plugins`、`androidx.webkit`（迁移完成后移除）与 `io.github.kyant0:backdrop`，确立纯安卓依赖：

- **UI 与设计系统**：
  - `androidx.compose.material3:material3:1.5.0`（M3 Expressive 稳定版：MotionScheme、Connected Button Groups、FloatingToolbar、WavyProgressIndicator、LoadingIndicator、Scroll Fields/TimePicker）
  - `androidx.compose.material3:material3-adaptive-navigation-suite` + **Navigation 3**（自适应手机底栏 / 平板侧边栏）
  - `androidx.compose.material:material-icons-extended` 或按需打包 **Material Symbols Rounded** 矢量资源
- **数据与安全存储**：
  - **Room (SQLite)**：替代 IndexedDB，存放药品、服药计划、打卡日志、库存变动、AI 会话与同步元数据（表结构与现有云端三路合并 JSON 字段 1:1 对齐）
  - **DataStore (Preferences)**：替代 `localStorage`，存放主题模式、动态取色开关、关怀大字模式、扣库存时机、AI 权限与提醒偏好
  - **Android Keystore + EncryptedSharedPreferences / Tink**：替代 `@aparajita/capacitor-secure-storage`，加密存放 AI API Key 与云端登录令牌
- **网络与云端**：
  - **OkHttp 4 + Kotlinx Serialization + Coroutines / Flow**：复用现有 Cloudflare Worker 后端（`xiaoyaohe-cloud` 云同步、账号邮箱验证、家庭药箱、AI 转发与流式 SSE 对话）
- **相机、扫码与本地视觉**：
  - **CameraX + ZXing Core**（已内置，不引入笨重 MLKit 模型）：条码/GS1 效期扫描与药盒拍照裁剪
  - **数药片本地算法**：将 `pillDetection.ts` 的 Otsu + CIE Lab 局部背景算法移植为 Kotlin Bitmap/IntArray 纯计算引擎（性能比 JS 提升数倍），云端回退继续复用 `/api/count-pills`
- **后台调度**：
  - **WorkManager**：替代前台轮询，负责定时自动云同步与静默检查 APK 更新

## 3. 纯安卓云更新体系设计（全面替代 Web 热更新）

彻底放弃 `web-bundle.zip` 增量热更新与 WebView 静态站点更新，构建简洁、可靠、纯原生的 APK 云更新闭环：

### 3.1 服务端分发协议（兼容 v1.4.3 平滑升 v2.0.0）

继续复用零服务器成本的 **GitHub Releases + Cloudflare Pages Functions（`xiaoyaohe.pages.dev`）**：

- **发布产物精简**：每次发版只需上传 2 个文件至 GitHub Release：
  1. `xiaoyaohe-X.Y.Z-android-release.apk`
  2. `xiaoyaohe-X.Y.Z-SHA256SUMS.txt`
  （不再构建和上传 `web-bundle.zip`）
- **`GET /version.json` 协议演进**：
  - 始终返回 `updateScope: "native"`、`minNativeVersionCode: 200`、`version`、`versionCode`、`apkUrl`（指向 `/api/download?tag=vX.Y.Z`）、`fileSize`、`sha256`、`notes`（2~3 条大白话更新说明）。
  - **平滑兼容老用户**：仍停留在 v1.4.3（`versionCode = 111`）的旧客户端读取到 `updateScope: "native"` 且 `minNativeVersionCode = 200 > 111` 后，会自动关闭旧版“轻量热更新”按钮，直接引导用户点击「下载完整包」覆盖安装 v2.0.0！
- **`GET /api/download` 边缘代理**：保持现有 Cloudflare 边缘流式代理（`redirect: 'follow'` + `Range` / `If-Range` / `ETag`），国内手机免直连 GitHub/Azure，直接跑满 4 线程分片下载。

### 3.2 Android 客户端原生更新流程（`NativeAppUpdater`）

```
检查更新 (/version.json)
   │  comparison: remote.versionCode > BuildConfig.VERSION_CODE
   ▼
展示更新提醒（前台：底栏徽标 + 首页 M3 BottomSheet；后台：低优先级静默通道）
   │  展示：新版本号 + APK 大小 + 2~3 条大白话更新说明 + 「立即更新 / 明天提醒 / 跳过此版本」
   ▼
调用 ResumableHttpDownloader（4 线程 Range 分片 + 自动退避重连 + 24h 断点续传）
   │  UI：M3 Expressive LinearWavyProgressIndicator（进度 % / 速率 MB/s / 线程数）
   ▼
ApkIntegrity.verifySha256(apkFile, expectedSha256)
   │  校验失败 → 清理分片并提示重试，绝不拉起损坏包
   ▼
权限检查（canRequestPackageInstalls()，未授权则跳转系统「安装未知应用」设置页）
   │
   ▼
FileProvider + ACTION_VIEW / PackageInstaller 拉起系统原生安装器覆盖升级
```

- **局域网 APK 互传保留**：家庭内一台手机更新到新版后，仍可通过局域网直接将已校验 APK 传给家中长辈手机安装。

## 4. 老用户数据迁移方案（IndexedDB → Room 零丢失）

由于 v1.4.3 用户的本地数据存在 WebView 的 IndexedDB 中，v2.0.0 必须保障覆盖安装后数据不丢失：

1. **云端账号用户（首选无感路径）**：若已登录小药盒云同步账号，登录凭证或首次引导登录即可直接从 `xiaoyaohe-cloud` 拉取全量加密药品、记录与照片至 Room。
2. **纯本地离线用户（v2.0.0 过渡兜底）**：
   - 在 `v2.0.0` 首个纯原生版本中保留一个极轻量的「一次性数据迁移器（`LegacyIndexedDbMigrator`）」：首次启动检测到 `app_webview/Default/IndexedDB` 存在且未迁移时，后台启动无界面 WebView 运行一段 50 行 JS 读取旧 IndexedDB 并通过 `@JavascriptInterface` 分批写入 Room，完成后记录 `migrated_from_v1 = true`。
   - 待主流用户过渡完毕（如 `v2.2.0`），可彻底删除该迁移器与 `webkit` 依赖，实现真正的 0% Web。

## 5. 分阶段施工路线图（Phase 0 → Phase 5）

| 阶段 | 核心交付内容 | 验收门禁 |
|---|---|---|
| **Phase 0：规范与工程底座** | 完成 `design.md` v2.0 与本方案；清理 `android/app/build.gradle` 剥离 Capacitor 与 `backdrop`，接入 Compose Material 3 1.5.0、Navigation 3、Room、DataStore、OkHttp | `./gradlew assembleDebug` 零 WebView 空壳跑通 |
| **Phase 1：M3 Expressive 主题与原生壳层** | 实现 `ui/theme/`（青绿 Seed 色板 + Dynamic Color + 关怀大字 + 动效方案）、5 Tab `NavigationSuiteScaffold`、通用原生控件（Scroll TimePicker、Connected Button Group、Floating Toolbar、BottomSheet） | 浅/深/关怀大字三模式 + 手机/平板双形态预览无溢出 |
| **Phase 2：数据层、迁移器与原生更新** | 完成 Room 全量实体/DAO、DataStore 设置、旧版 IndexedDB 一次性迁移器、纯安卓 `NativeAppUpdater`（复用 `ResumableHttpDownloader`）及服务端 `version.json` 精简 | 单元测试全绿；真机完成从 v1.4.3 → v2.0.0 覆盖安装与数据无损迁移实测 |
| **Phase 3：核心用药闭环** | 原生实现「今日打卡」「药品库 & 批量管理」「添加/编辑药品」「分药向导」「用药日历」「库存管理」与重构后的 M3 Expressive 全屏闹钟页 | 打卡、撤销、分药扣库存、全屏响铃与扫码解锁全链路通畅 |
| **Phase 4：AI 助手、视觉与云/局域网同步** | 移植云端三路合并同步、家庭药箱、局域网同步、31 项 AI 工具编排与流式对话页、CameraX 扫码与 Kotlin 本地数药片引擎 | 云同步、AI 原位打卡卡片、数药片真机实测通过 |
| **Phase 5：发版收口与清理** | 开启 R8 压缩混淆，核验 Release APK 体积与签名一致，更新纯安卓发版脚本（移除 `bundle:web`），发布 `v2.0.0` GitHub Release | 全量单测 + 真机验收 + 线上 `/version.json` & `/api/download` 冒烟通过 |
