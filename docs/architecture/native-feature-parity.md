# 小药盒 Android 原生化功能对等与迁移清单（Native Feature Parity）

> **状态**：阶段 0–10 全量落地（Android 纯原生 Jetpack Compose + M3E 迁移完成，待发布授权）
> **基线分支 / 提交**：`feat/android-native-migration`（起点 `workspace/gpt` @ `6e8d133`，当前基线版本 `1.4.3` / `versionCode 111`，待授权递增发版）
> **专属工作树**：`worktrees/medbox-native`
> **定位**：Android Jetpack Compose 原生重构（阶段 0–10）的业务契约、数据映射、测试对照与验收基线文档。全量业务页面、Room/DataStore/Keystore 数据层、提醒调度、云/局域网同步、31 项 AI 工具、数药片视觉引擎与原生更新均已接入真实数据并去除 Capacitor/Web 主站依赖。

---

## 1. 业务契约与页面/路由全量映射

### 1.1 一级主导航与自适应策略
源码：`src/app/navigation.ts`（`primaryNavigation`）、`src/app/tabPool.ts`（`PRIMARY_TAB_ROUTES`）、`src/app/routeCompatibility.ts`（`compatibilityRedirects`）。

| 序号 | 标识 | 名称 | Web 路由 | 兼容重定向 | Android Compose 导航目标 | 备注 |
|---|---|---|---|---|---|---|
| 1 | `today` | 今日 | `/today` | `/`、`/tools` | `TodayRoute` | 默认首屏；二次点按回顶；支持顶栏家庭药箱切换与右上角 AI 助手入口 |
| 2 | `meds` | 药品 | `/meds` | `/medications` | `MedicationsRoute` | 药品库、搜索、分类、双列卡片、批量管理模式、添加 FAB |
| 3 | `scan` | 分药 | `/scan` | `/scan-sort` | `SortingRoute` | 分药向导、扫一扫认药、拍单录入、拍照数药片、扣库存时机切换、历史分药 |
| 4 | `inventory` | 库存 | `/meds/inventory` | `/inventory` | `InventoryRoute` | 库存健康概览、4 维状态筛选、5 种入库方式、单药调整、流水撤销、分享购药小票 |
| 5 | `settings` | 我的 | `/settings` | — | `SettingsRoute` | 个人头像昵称卡、1×3 数据统计入口、3 组 9 项分层二级设置 |

- **自适应导航**：手机竖屏及矮横屏使用底部 `NavigationBar`；平板/宽屏（`≥ 768dp` 且非矮横屏）使用左侧 `NavigationRail` / 自适应双栏。
- **系统返回键分层（对照 `MainActivity.java:installBackNavigation` + `src/router.ts:handleSystemBack` + `src/ui/backDismiss.ts`）**：
  1. 软键盘开启 → 先隐藏 IME；
  2. 存在弹层（BottomSheet / Dialog / TakeMedModal / AI 助手全屏页 / 全屏相机 / 编药多步向导步骤 3→2→1）→ 逐层关闭或退步；
  3. 处于二级/三级子页 → 返回上级（静态兜底：`/history → /settings`、`/settings/ai/image-gen → /settings/ai`、`/settings/* → /settings`、`/meds/* → /meds`）；
  4. 处于非「今日」一级 Tab → 切回 `TodayRoute`；
  5. 处于「今日」一级 Tab → `moveTaskToBack(true)` 退至后台。

### 1.2 全量二级/三级页面与弹层功能清单

| 路由 / 弹层 | 源码位置 | 核心用户操作 | 错误、空态与权限处理 | 原生阶段归属 & 验收方式 |
|---|---|---|---|---|
| 今日页 `/today` | `src/pages/Today.ts`, `src/ui/TakeMedModal.ts` | 周历选日/左右滑翻周/回今天；进度环；时段筛选；「下一顿」置顶与整组「全部已服」；单药原位打卡/跳过/撤销（5s Undo Snackbar + 触感反馈 + 取消系统通知）；点卡看详情并打卡 | 空库展示零样例空态（引导「+ 添加药品」/「查看用药日历」）；非当日只读；过期药拦截；剂量待复核提示但不阻塞打卡 | 阶段 5：Compose UI 测试（空库/真库/撤销/非当日）+ 阶段 4 事务与真机通知取消 |
| 药品库 `/meds` | `src/pages/MedList.ts` | 搜索（名称/拼音/别名）；分类筛选（全部/日常服用/家庭常备）；双列药盒卡片（实拍/AI展台图 → 本地矢量降级）；批量管理（全选/启用/禁用/改时段/删除确认）；FAB 跳转新增 | 空库无假药；无搜索结果提供「查看全部药品」重置；批量删除二次居中确认且默认聚焦取消；选中态为 2dp 主色描边 | 阶段 5：Compose UI 测试（增删改/批量/窄屏防折行/重启持久化） |
| 新增/编辑药品 `/meds/create`, `/meds/:id` | `src/pages/MedEdit.ts`, `src/ui/BoxPhotoCropSheet.ts` | 3 步向导（1.药盒拍照/四角透视裁剪/AI 增强/拍盒填表/NLU 填表/基本档案；2.剂量结构确认/时段/餐食关系/星期/周期；3.库存/单包装量/包装单位/预警线/效期）；编辑态随时保存与删除 | 查无此药提示并返回；乐观锁防并发覆写；步骤进度采用「单行居中标题 + 极细平滑分段条」；未确认结构剂量显式保留 `doseReviewRequired` | 阶段 5：Compose UI + 仓储事务测试（含周期首日、结构剂量、效期） |
| 批量建档 `/meds/new`, `/meds/batch` | `src/pages/MedBatchAdd.ts` | 空白行新增、多图拍照/相册识药、去重校验、整批原子入库并写入药盒照片 | 必填与重复项校验；单批失败整体回滚；提醒重排失败不阻断建档 | 阶段 5 & 阶段 8：批量事务单测 + 识药 Mock 测试 |
| 分药页 `/scan` | `src/pages/ScanSort.ts`, `src/ui/SortWizard.ts`, `src/ui/MedOnboardWizard.ts` | 「开始分药」拉起逐盒向导（保存草稿、按时段核对每格、TTS 语音播报、按模式决定是否预扣库存）；「扫一扫认药」（CameraX + ZXing）；扣库存时机双模式切换；「拍单录入」；「快速数药片」；历史分药按日折叠展开 | 相机拒权降级为相册识别+重试引导；无排程药引导添加；`sort` 模式预扣校验防重扣与库存不足回滚；`intake` 模式明确提示不预扣 | 阶段 6：分药向导状态恢复测试、双模式防重扣测试、TTS/CameraX 真机实测 |
| 拍照数药片抽屉 | `src/features/pillCounter.ts`, `pillCounterClient.ts`, `pillDetection.ts`, `pillCounterFollowup.ts` | 散落/整板切换、补光灯、1x–4x 缩放平移、手动补点/删点、撤销栈、ROI 区域重数、按住看原图、清点结果回填库存/入库累加/核对分药 | 云端 `/api/count-pills` 需隐私外发同意；云端 200 返回空数组必须回退本地启发式算法复核（禁止盲信为 0）；0 粒禁用确认；跨容器单位拦截 | 阶段 6：Kotlin 移植 `pillDetection` 合成图单测 + 脱敏真机实拍（单侧阴影/桌面反光/边缘干扰/吸塑板）叠加验证 |
| 库存管理 `/meds/inventory` | `src/pages/MedInventory.ts`, `src/pages/inventory/stockInFlows.ts`, `src/features/restockShare.ts` | 健康状态概览卡（过期>缺货>低库存>临期>未录入>充足）；4 项统计与筛选；单药盘点/补货/设为空/按包装(盒/瓶/板/袋/支)切换；聚合 5 种入库（9 图联识、文字订单、连续扫码+GS1效期、批量按盒、单药手录）；操作流水与撤销；批量预扣；购药对账小票（文字/离线绘制 PNG + MediaStore 保存/FileProvider 分享） | 单位兼容性校验；`processInventoryReviewCommits` 顺序防越序；撤回校验防重复回滚；无药空态引导 | 阶段 6：库存事务与补货算法单测 + Compose 浅/深色全状态 UI 测试 + 真机相册保存/分享 |
| 用药历史 `/history` | `src/pages/MedHistory.ts` | 月历视图（窄屏卡片内横向可滚确保 48dp 日格）、月依从率与连续天数、单日计划与打卡明细、90 天内补卡/跳过/清除记录 | 超过 90 天只读；自定义区间超 90 天报范围错误；`MedicationIntakeError` 友好提示 | 阶段 6：90 天边界与历史修订单测 + 窄屏/横屏 Compose UI 测试 |
| 设置首页 `/settings` | `src/pages/settings/index.ts`, `src/ui/AvatarPicker.ts` | 头像与使用人昵称编辑；1×3 数据统计入口；3 组 9 项二级导航及右侧防折行实时状态摘要 | 安全存储异常展示非阻塞告警横幅 | 阶段 7：Compose UI 测试（无截断、≥48dp 热区、重启保值） |
| 时段与提醒 `/settings/reminders` | `src/pages/settings/subpages/RemindersSubpage.ts` | 按需权限缺失跳转条；总提醒开关；4 内置+自定义时段增删改及多时间点；铃声选择与试听（`morning_energy`/`system`）；全屏滑块防误触；扫码确认服药与解绑；扣库存时机；测试提醒 | 离开页面自动停试听；时段冲突显示 `needs-review` 标记；禁用后不静默改数据 | 阶段 4 & 阶段 7：闹钟通道/重排单测 + 真机权限刷新与铃声实测 |
| 外观与播报 `/settings/appearance` | `src/pages/settings/subpages/AppearanceSubpage.ts` | 主题（跟随系统/浅色/深色）、系统动态取色、关怀大字模式；分药 TTS 开关与语速（标准/稍慢） | 离开停止 TTS 播报；开关即时持久化至 DataStore 并同步全屏闹钟偏好 | 阶段 1 & 阶段 7：主题/CareMode Compose 测试 + TTS 真机测试 |
| 权限与后台保活 `/settings/keep-alive` | `src/pages/settings/subpages/KeepAliveSubpage.ts` | 权限体检（待开启置顶、已就绪折叠）：通知、精确闹钟、全屏提醒、悬浮窗、电池白名单、无障碍防切出、OEM 自启动指南 | 拒权时明确降级路径；切回前台自动复检状态；原生化后移除仅保活 WebView 的常驻前台职责 | 阶段 7：真机授权/拒权往返刷新验收 |
| 备份与存储 `/settings/storage` | `src/pages/settings/subpages/StorageSubpage.ts` | JSON 全量导出备份、预扫描预览（`previewBackupImport`）与合并/覆盖导入、查看/清理缓存 | 备份 Zod 校验限制（≤5MB/≤50k 节点/≤12 层），剥离 `inventoryOperationLogId` 等本地字段；非法条目录 warnings 不崩溃 | 阶段 7 & 阶段 8：损坏/超大备份单测 + 导出导入往返测试 |
| AI 助手与设置 `/settings/ai`, `/settings/ai/image-gen`, 全局全屏助手 | `src/ui/AiAssistant.ts`, `src/ai/**`, `src/pages/settings/subpages/AiSubpage.ts`, `ImageGenSubpage.ts` | 全屏对话、2 小时闲置自动新会话、历史会话抽屉切换/删档、动态场景欢迎页、三档权限、多服务商(≤8)管理与故障转移、Chat/Responses 双协议 SSE 流式、思考过程与工具进度条、最多 9 图附件、31 项工具与原位打卡/撤销卡片、生图增强配置 | 未配置模型提供直达设置引导（不报错崩溃）；外发授权按 `(origin, category)` 管控；严禁秘密写入明文 DB/日志/备份 | 阶段 8：Mock HTTP/SSE 服务器协议测试 + 31 项工具 100% 契约测试 + 原位打卡撤销真机验证 |
| 账号与云同步 `/settings/cloud`, 家庭药箱抽屉 | `src/cloud/**` | 邮箱验证码注册与恢复码保存、密码登录、扫码登录单向确认（1.5s 轮询）、修改密码/重置、设备管理、管理员策略、8 类端到端加密三路自动合并同步、加密云备份与恢复、家庭创建/加入/权限位/药箱快照分享/关怀提醒/实时 WSS 推送 | 本机已绑定他号禁止直接覆写（`ownerMismatch`）；配额 50MB 满提示清理；离线排队/退避重连；并发冲突 3 轮自动自愈 | 阶段 8：加解密向量对齐测试 + Mock Worker 协议/冲突测试 + 两台真机云同步实测 |
| 局域网家庭同步 `/settings/sync` | `src/sync/lan/**` | 面对面二维码建房/扫码连接（2 分钟有效）、UDP 38474 自动重发现、TCP 38472/临时端口 24MiB 加密帧同步、按设备切换共用库存、4 项 extras 开关、10 分钟默认自动同步（最短 1 分钟） | 严格限制私网 IPv4；单会话互斥锁；AES-256-GCM AAD 序号防重放；离线/拒权友好提示 | 阶段 8：帧编解码/加密/合并 JVM 单测 + 两台真机局域网配对与同步实测 |
| 应用更新 `/settings/update`, 首页更新弹窗 | `src/pages/settings/panels/AppUpdatePanel.ts`, `HomeUpdateBottomSheet.ts`, `ApkDistributionPlugin.java` | 读取 `/version.json` 与局域网 38473 `INFO` 探针、静默低优先级通知（前台免打扰）、默认 4 线程 HTTP Range 断点续传、SHA-256 + 包名 + 签名证书 + 防降级四重校验、拉起系统安装器 | 校验失败强制删包拦截安装；网络中断最多 6 次退避重连保留 `.part`；终态纯原生 APK 移除 Web Bundle 热更新通道 | 阶段 9：Mock HTTP Range/断流/错包单测 + 真机从 v1.4.3 覆盖升级实测 |
| 关于与诊断 `/settings/about` | `src/pages/settings/subpages/AboutSubpage.ts` | 版本号/关于信息、诊断记录抽屉（查看/复制/清空，不含密钥） | 路由异常兜底页不破坏本地数据 | 阶段 7：UI 与诊断脱敏测试 |

---

## 2. 可独立验收主流程场景矩阵（14 项核心场景）

| 场景编号 | 场景名称 | 前置条件 | 关键操作与原行为真相 | 原生验收标准（阶段门禁） |
|---|---|---|---|---|
| **S01** | 首次空库 | 全新安装无任何旧数据 | 冷启动直达今日页，零预设药品/零示例打卡；5 个主 Tab 均正常显示真实空态引导 | 阶段 5/10：Room 全表计数为 0，Compose UI 测试断言无示例药名出现 |
| **S02** | 已有药品 | 真实导入或手动建档多种药品（含照片、规则、库存） | 药品库双列展示、搜索/分类过滤、详情编辑保存、软删进入回收站与恢复、重启后完整留存 | 阶段 2/3/5：跨进程重启后 Room 计数与图片一致；软删不删 `intake_logs` |
| **S03** | 待服状态 | 当日存在启用且未到期药品规则 | 今日页按「下一顿」置顶高亮待服时段，显示正确剂量/餐食关系，支持单药及整组一键打卡 | 阶段 4/5：Kotlin 排程输出与 TS 参考测试逐项一致，打卡后状态即时刷新 |
| **S04** | 已服可撤销 | 刚完成单药或整组打卡（含今日页与 AI 卡片内） | 原位切换已服状态、取消对应系统通知、弹出 5 秒可撤销 Snackbar；点撤销恢复待服并按规则回滚库存（且不可重复回滚） | 阶段 4/5/8：Room 事务单测验证 8 项防重回滚不变量 + 真机通知栏消失实测 |
| **S05** | 漏服与跳过 | 历史时间点未打卡或主动点击「跳过」 | 过点未处理计入 `missed`，主动跳过计入 `skipped`（不扣库存）；依从率公式 `taken / due` 与 `handled / due` 准确 | 阶段 4/6：日历与历史明细与 TS `calculateAdherence` 输出完全等价 |
| **S06** | 周期用药 | 配置 `cycle: { activeDays, restDays }` 与 `cycleStartDate`（含缺失首日旧数据） | 按 `Date.UTC` 日历差计算停药日（规避 DST 偏移）；停药日不生成 occurrence 且分药页提示停药；缺失首日打 `cycle-start-missing` 标且暂按服药日处理 | 阶段 4：跨夏令时/时区边界 JVM 单测 + 首日复核回归测试 |
| **S07** | 低库存与临期 | 剩余量 ≤ 显式/20% 预警线、剩余 ≤ 7 天、已用完、30 天内临期或已过期 | 健康概览按 `expired > empty > low > days_low > shortfall > expiring` 排序；低库存提醒走普通通道（`IMPORTANCE_DEFAULT`）且 12h 节流；过期当日仍可服、次日拦截 | 阶段 4/6：补货算法与 5 态分类单测 + 浅/深色 Compose 状态卡测试 |
| **S08** | 分药后扣库存（`sort`） | 扣库存模式为 `sort`（默认） | 分药向导完成即调用 `recordPreDeduction` 预扣库存并记 `source='wizard', canUndo=false`；随后确认服药标 `preDeducted=true` 不重复扣；同日调大剂量仅补扣差额、调小提示放回不加回；撤销服药不回滚预扣 | 阶段 4/6：事务单测覆盖先分药后服药、先服药后分药、同日调剂量、连续双击 |
| **S09** | 确认服药后扣库存（`intake`） | 扣库存模式切为 `intake` | 分药向导明确展示「当前模式不扣库存」仅作核对；今日页或提醒确认服药时扣减并双向绑定 `inventoryOperationLogId`；撤销服药同步恢复库存 | 阶段 4/6：双模式切换防重扣集成测试 + UI 提示断言 |
| **S10** | 全功能离线运行 | 设备开启飞行模式 / 断网 | 覆盖升级数据迁移、排程、闹钟响铃、打卡撤销、分药 TTS、库存调整、本地数药片启发式算法、药房小票 PNG 生成全部可用；云同步/AI 给出清晰离线提示不崩溃 | 阶段 3/6/8/10：断网真机全流程验收，零白屏与零未捕获异常 |
| **S11** | 同步冲突收敛 | 两台设备离线分别修改同一药品/库存/打卡 | 云同步字段级三路合并（时间戳优先 + 规范 JSON 字典序决胜、同次打卡去重库存流水、独立补货基于基准重放叠加）；局域网 HLC LWW 合并与 tombstone 防复活 | 阶段 8：冲突矩阵单元测试 + 两台真机实测收敛结果一致 |
| **S12** | 已配对与未配对 | 局域网无配对设备 vs 已配对设备（含 DHCP 换 IP、独立/共用库存开关） | 未配对展示引导与扫码/建房；已配对显示设备列表、单设备共用库存开关、UDP 38474 重发现、自动轮询与忘记设备 | 阶段 8：状态机测试 + 双机局域网配对/换 IP 重连/忘记实测 |
| **S13** | AI 未配置 | 未配置任何对话/生图 API Key | 打开 AI 助手展示动态本地态势欢迎页 + 直达「配置对话模型」快捷入口；识药/处方/增强引导配置；本地规则与本地数药片仍正常运作 | 阶段 8：无 Key 态 Compose UI 与错误回退测试 |
| **S14** | AI 已配置 | 已配置主/备服务商并完成对应外发授权 | 流式回复（Chat/Responses 自动探测与故障转移）、思考与工具进度卡、三档权限拦截、31 项工具全量可用、用药卡原位打卡+5s 撤销、9 图入库、2 小时闲置自动新会话与历史归档 | 阶段 8：31 工具契约测试 + Mock SSE/Responses 测试 + 真机实测 |

---

## 3. 持久化存储契约与 Room / DataStore / Keystore 映射

### 3.1 旧版 Capacitor WebView 来源与 IndexedDB 清单
- **Capacitor 来源**（`capacitor.config.ts`）：`appId: 'com.medbox.app'`，`server.androidScheme: 'https'` → 旧版 WebView 运行来源为 **`https://localhost`**（阶段 3 真机实测确认精确 origin 与 IndexedDB 目录）。
- **主库**：数据库名 `medbox`，版本 **`10`**；所有旧索引均非唯一（`unique: false`）。

| 旧 Object Store | 旧主键 (`keyPath`) | 旧索引 | 目标 Room 表 (`MedboxDatabase`) | 主键 & 索引映射 | 关键字段与迁移要点 |
|---|---|---|---|---|---|
| `meds` | `id` | 无 | `medications` | PK `id`; IDX `(deleted, updated_at)` | 保留 `name`, `dosageText`, `amountPerDose`, `doseQuantity`, `doseUnit`, `doseSourceText`, `doseReviewRequired`, `doseMigrationSuggestionJson`, `slotsJson`, `mealRelsJson`, `mealRelsBySlotJson`, `daysOfWeekJson`, `reminderMode`, `inventoryJson`（含 `packageUnit`/`packageQuantity`/`lowThreshold`/`expiryLocalDate`/`expirySourceTimestamp`/`lastReminderAt`）, `expiryLocalDate`, `identityJson`, `preDeductionJson`, `lastPreDeductedAt`, `notes`, `deleted`, `createdAt`, `updatedAt`, `extraJson`。导入时执行等价 `inflateMed` + `normalizeMedication`（清理旧 `mealRel`、`with_meal`、推导 `expiryLocalDate` 与结构剂量复核标） |
| `rules` | `id` | `byMed (medId)` | `reminder_rules` | PK `id`; IDX `med_id`, `(deleted, enabled)` | 保留 `medId`, `slot`, `time`, `daysOfWeekJson`, `cycleActiveDays`, `cycleRestDays`, `cycleStartDate`, `cycleStartNeedsReview`, `reminderMode`, `escalateJson`, `enabled`, `deleted`, `createdAt`, `updatedAt`, `extraJson` |
| `logs` | `id` | `byDue (dueAt)` | `intake_logs` | PK `id`; IDX `due_at`, `med_id`, `occurrence_id` | 保留 `id`（含 legacy `${ruleId}_${YYYYMMDD}` 兼容）, `occurrenceId`, `scheduleRevisionId`, `sourceRuleId`, `medId`, `slot`, `dueAt`, `status` (`taken`/`skipped`), `actedAt`, `preDeducted`, `inventoryDelta`, `inventoryOperationLogId`, `deleted`, `updatedAt`, `extraJson` |
| `scheduleRevisions` | `id` | `byMed (medId)`, `bySourceRule (sourceRuleId)` | `schedule_revisions` | PK `id`; IDX `med_id`, `(source_rule_id, effective_date)` | **不可变只追加表**；保留 `medId`, `sourceRuleId`, `effectiveDate`, `createdAt`, `enabled`, `slot`, `time`, `daysOfWeekJson`, `cycleJson`, `cycleStartDate`, `doseJson`, `reviewFlagsJson`, `snapshotJson` |
| `inventoryLogs` | `id` | `byMed (medId)`, `byTimestamp (timestamp)` | `inventory_operations` | PK `id`; IDX `(med_id, timestamp)`, `intake_log_id`, `undone_log_id` | 保留 `medId`, `action` (`set`/`add`/`deduct`/`undo`/`mark_empty`), `previousRemaining`, `newRemaining`, `delta`, `unit`, `source` (`manual`/`wizard`/`intake`/`undo`/`batch`/`ai`/`sync`), `canUndo`, `intakeLogId`, `undoneLogId`, `note`, `timestamp`, `extraJson` |
| `reminderPeriods` | `slot` | 无 | `reminder_periods` | PK `slot` | 保留 `slot`, `name`, `isCustom`, `enabled`, `time`, `extraTimesJson`, `mode`, `escalateJson`, `state` (`synced`/`needs-review`), `updatedAt`, `extraJson`；空库首次初始化幂等种入 4 个默认时段 |
| `assistantMessages` | `id` | `byCreatedAt (createdAt)` | `assistant_messages` | PK `id`; IDX `created_at`, `session_id` | 保留 `sessionId`, `role`, `content`, `blocksJson`, `toolStepsJson`, `reasoning`, `createdAt`, `extraJson`；写入后自动裁剪保留最近 200 条；旧无 `sessionId` 记录按时间窗口归组兼容 |
| `photos` | `id` | `byMed (medId)` | `photos`（索引表）+ 应用私有文件目录 `files/med_photos/` | PK `id`; IDX `med_id` | 保留 `medId`, `kind` (`original`/`ai_packshot`), `mimeType`, `filePath`, `byteSize`, `sha256`, `originalFilePath`, `originalSha256`, `at`。**大图二进制不放 SQLite CursorWindow（防 2MB 溢出）也不进同步明文 JSON**；保留压缩标准（标准 ≤720px/220KB，高清 ≤1080px/260KB，懒压缩阈值 280KB） |
| `pushStates` | `id` | 无 | `push_states` | PK `id`; IDX `updated_at` | 保留提醒推送状态与去重键，避免迁移后重复推送 |
| `syncLanMetadata` | `key` | 无 | `sync_lan_metadata` | PK `key` | 保留局域网同步 HLC `counter` 与每条 `entityType:entityId` 元数据，避免迁移后全量重同步或墓碑失效 |
| `medbox-sync-v1` (`accounts`) | 账号 ID | 无 | `cloud_sync_state` | PK `account_id` | 保留云同步游标 `cursor`、`remote`、`base`、`localHashes`、`pushedRevs`，防止覆盖升级后重复拉取/误判冲突 |
| 历史兼容 `outbox` / `syncV2Metadata` | 仅 v1–v5 极旧库可能存在 | — | `legacy_archive_kv`（按需只读归档或安全跳过） | PK `(store_name, record_key)` | 若旧库版本 < 6 检测到该表，完整记录迁移日志并不触发崩溃或重复同步 |

> **Room 演进硬红线**：
> - 全程启用 `exportSchema = true`，schema JSON 检入 `android/app/schemas/`；
> - **严禁使用 `fallbackToDestructiveMigration()`**；
> - 每次版本升级必须提供真实 `Migration` 与 `MigrationTestHelper` 仪器化回归测试；
> - 高频查询字段使用强类型列 + 索引，未识别历史字段保存在受控 `extra_json` 列以实现无损往返。

### 3.1.1 阶段 3 一次性无损迁移协议（已落地于 `nativeapp/migration/`）
- **同源只读导出桥**（`LegacyExportBridge.kt` + `assets/legacy-migration/exporter.{html,js}`）：无界面一次性 WebView 严格锁定在 `https://localhost/__medbox_legacy_migration__/`，屏蔽外网且绝不加载旧 Web 主站；普通表 25 条分批传暂存区，照片（含 `originalBlob`）按 `64KB` 分块落盘并逐块校验最终字节数与 SHA-256。
- **暂存区先验后写**（`LegacyStagingStore.kt`）：先在私有暂存区校验 JSON 语法、各表条目数、主键唯一性与照片 SHA-256，校验全过才进入单一 `db.withTransaction` 幂等落库（兼容 `inflateMed` / `normalizeMedication` 旧字段迁移）。
- **凭据无损直读**（`LegacyCapacitorSecureStorageReader.kt`）：纯 Android 只读解析旧 `WSSecureStorageSharedPreferences` + `AndroidKeyStore` AES-GCM 密文，迁入 `NativeSecretStore`，脱离 Capacitor 插件依赖。
- **双检审计与回退**：提交后从 Room 逐表回读 ID 与磁盘照片 SHA-256 计算全库摘要，100% 匹配才写 `migration_audits.status = 'migration_complete'`；旧数据始终保留不删改；异常或受限环境支持重试与 JSON 备份导入降级通道（`importFromBackupJson`）。

### 3.2 `localStorage` / `SecureStorage` → DataStore / Android Keystore 映射

| 存储类型 | 旧键名 / 前缀 | 目标原生存储 | 说明与安全红线 |
|---|---|---|---|
| **非敏感用户偏好** | `medbox.theme-preference`、`medbox.care-mode.v1`、`medbox_user_avatar_id`、`medbox_user_profile_name`、`medbox:inventory-deduction-mode`、`medbox.sort-tts.*`、`medbox.notifications.enabled.v1`、`medbox.alarm.ringtone.v1`、`medbox.alarm-slide-unlock.v1`、`medbox.alarm-scan-verify.v1`、`medbox.assistant-permission-mode.v1`、`medbox.assistant-prefs.v1`、`medbox.assistant.last-active-at.v1`、`medbox.ai-consent.v2`、`medbox.llmHealth.v2`、`medbox.interactions.acknowledged.v1`、`medbox.diagnostics.v2`、`medbox.dismissed-update-version.v1`、`medbox.update-prompt.last-date.v1`、`medbox.reminder.notification-ids.v1` | `NativePreferencesStore`（Jetpack Preferences DataStore） | 强类型 Key，跨进程重启与覆盖升级持久化；同步维护 `medication_alarm_v1` 供 `MedicationAlarmActivity`/Receiver 在 Direct Boot / 锁屏快速读取 |
| **局域网与云同步非敏感元数据** | `medbox.lan-sync.{device-id,device-name,last-result,auto,auto-silent,interval-minutes,allow-overwrite,extra.*,available-update,last-update-notify}.v1`、`medbox.cloud.device-id.v1`、`medbox.sync.{owner,ownerName,at.*,backup.*,options.*,last.*,meta.*}`、`medbox.family.*` | `NativePreferencesStore` / Room `sync_metadata` | 不含任何配对密钥或会话令牌 |
| **高敏凭据与配对密钥** | `SecureStorage`（前缀 `medbox_`）：`ai-api-key`、`ai-llm-config-v1`、`ai-image-config-v2`、`ai-image-profiles-v1`、`cloud-account-v1`；以及 `medbox.lan-sync.peers.v1` / `medbox.lan-sync.local-auto.v1` 中的共享密钥 | `NativeSecretStore`（Android Keystore AES-256-GCM 封装加密存储，读兼容旧 `@aparajita/capacitor-secure-storage` 键迁移） | **严禁**存入普通 DataStore、Room 明文列、Compose `rememberSaveable`、`Logcat` 或明文备份文件 |

---

## 4. Android 原生桥接、权限与网络端点清单

### 4.1 既有 6 个 Capacitor 插件的原生化去桥路径

| 旧插件 / 组件 | 源码位置 | 保留/重构方式 | 阶段归属 |
|---|---|---|---|
| `MedicationAlarmPlugin` + `Contract` + `Receiver` + `BootReceiver` + `AlarmRingService` + `AlarmAudioPlayer` + `MedicationAlarmActivity` + `MedboxAccessibilityService` | `android/app/src/main/java/com/medbox/app/MedicationAlarm*.java/kt` | 剥离 `PluginCall` 胶水层，重构为直接注入的 `AlarmScheduler` & `AlarmActionStore`（直连 Room 事务，无需轮询队列）；保留 `setAlarmClock`、锁屏全屏、扫码解除、无障碍守护、铃声与关怀大字，**移除 `MedicationAlarmActivity` 中的 `io.github.kyant0:backdrop` 液态玻璃依赖改为实色 M3E 表面** | 阶段 4 & 阶段 9 |
| `LanSyncPlugin` + `FrameCodec` + `LocalIpv4Address` | `android/app/src/main/java/com/medbox/app/lansync/` | 保留 `FrameCodec`（24MiB）与 `LocalIpv4Address`；重构为纯 Kotlin/Java `LanSyncTransportManager`（Flow 事件流），去掉 Capacitor Plugin 壳 | 阶段 8 |
| `ApkDistributionPlugin` + `ResumableHttpDownloader` + `ApkIntegrity` | `android/app/src/main/java/com/medbox/app/lansync/` | 复用 4 线程 `ResumableHttpDownloader` 与 `ApkIntegrity`；新增 `NativeAppUpdater` 完整保留包名+签名+防降级+SHA-256 四重验签、域名白名单、38473 局域网互传；**移除 Web Bundle 热更新逻辑** | 阶段 9 |
| `PowerSettingsPlugin` | `PowerSettingsPlugin.java` | 重构为纯 Kotlin `PowerSettingsHelper` 直接被设置页调用 | 阶段 7 |
| `MedboxTtsPlugin` | `MedboxTtsPlugin.java` | 重构为 `NativeTtsController` 直接被分药向导与设置页调用 | 阶段 6 & 阶段 7 |
| `MedboxImageSaverPlugin` | `MedboxImageSaverPlugin.java` | 重构为 `NativeImageSaver`（MediaStore `Pictures/小药盒` + FileProvider 分享） | 阶段 6 & 阶段 7 |
| `KeepAliveService` | `KeepAliveService.java` | 原生化移除 WebView/JS 定时器后，**撤销常驻保活 WebView 职责**；仅在确有短时前景任务（如主动 LAN 同步主机）时按需声明 | 阶段 7 & 阶段 9 |
| `ReminderTimeChangeReceiver` | `ReminderTimeChangeReceiver.java` | 不再转发给 Capacitor `LocalNotificationRestoreReceiver`，改为直接触发原生 `AlarmScheduler.rescheduleAll()` | 阶段 4 & 阶段 9 |

### 4.2 通知通道红线（必须逐项保留）
- **高优先级用药业务通道**：`medication_alarm_v2`（全屏）、`medication_strong_v3`（增强），`IMPORTANCE_HIGH`，声音由 `AlarmAudioPlayer` (`STREAM_ALARM`) 独占控制。
- **普通库存通道**：`inventory_normal_v1`（`IMPORTANCE_DEFAULT`，无振无灯无服药按钮，点击跳库存页）。
- **静默系统/更新通道**：`app_update_channel`（`IMPORTANCE_LOW` = 2，静音无振、不弹顶层横幅、无服药按钮；**前台活跃时绝不发外部系统通知**，仅刷新应用内状态徽标）。

### 4.3 线上与本地网络端点清单
- **更新与分发**：`GET/HEAD https://xiaoyaohe.pages.dev/version.json`、`GET /api/releases`、`GET/HEAD /api/download?tag=vX.Y.Z`（支持 `Range` / `If-Range` / 强 `ETag`）。
- **云端账号/家庭/同步（共 32 端点）**：经 `https://xiaoyaohe.pages.dev/api/cloud/*` 转发至 `xiaoyaohe-cloud` Worker（`/auth/*` 14 项、`/family/*` 11 项、`/sync/*` 6 项、`WSS /live` 1 项）。
- **视觉数药片**：`POST https://xiaoyaohe.pages.dev/api/count-pills`（Moondream point/detect → Qwen VLM，前端 200 空结果强制本地复核）。
- **AI 中转与联网搜索**：用户自配 OpenAI 兼容端点（`/chat/completions`、`/responses`、`/models`、`/images/edits`、`/images/generations`）、同源转发 `/api/llm-relay/{anzhiyu|anzhiyu-cf}/*`、Exa MCP `https://mcp.exa.ai/mcp?tools=web_search_exa`。
- **局域网端口**：TCP `38472`（自动同步主机）、TCP `38473`（APK 局域网分发与 `MBINFO01` 探针）、UDP `38474`（`MBLAN1:PROBE` 重发现）。

---

## 5. `design/design.md` → Jetpack Compose M3E 映射表

### 5.1 语义令牌映射（严格实色，零液态玻璃）

| `design/design.md` 规范条目 | Web CSS Token（仅 Web 参考） | Android Compose M3E 映射（`nativeapp/ui/theme/`） | 规则归属 |
|---|---|---|---|
| 品牌主色（浅 / 深） | `--color-primary` `#236a55` / `#48a88c` | `MaterialTheme.colorScheme.primary`（动态取色关闭时锁定品牌色板，开启时遵循 Android 12+ `dynamicLight/DarkColorScheme`） | 共用语义 |
| 主色上文本 / 容器 | `--color-on-primary` `#ffffff` / `#0d1a16`; `--color-primary-soft` `#e3ede6` / `#183329` | `onPrimary` / `primaryContainer` / `onPrimaryContainer`（对比度 ≥ 4.5:1） | 共用语义 |
| 实色表面与层级 | `--color-bg` `#f6f8f7`/`#17181d`; `--color-surface-solid` `#ffffff`/`#1e2220`; `--color-border` | `background` / `surface` / `surfaceContainerLow` / `surfaceContainer` / `surfaceContainerHigh` / `outlineVariant`（1.dp 物理描边） | 共用语义（**严禁 `backdrop` / `Modifier.blur` 液态玻璃**） |
| 业务状态色（独立于品牌色） | `tone-ok` / `tone-warn` / `tone-danger` / `tone-info` | `LocalMedboxColors.current.{ok, warn, danger, info}`（每类含 `fg` / `bg` / `border`，亮暗双套，满足 WCAG AA ≥ 4.5:1） | 共用语义 |
| 四时段色（隔离状态色） | `tint-orange/blue/purple/pink` | `LocalMedboxColors.current.{morning, noon, evening, bedtime}`（含 `fg` / `bg`） | 共用语义 |
| 字阶与关怀大字 | `--fs-caption` 14px ~ `--fs-largeTitle` 32px | `medboxTypography(careMode)`：所有文本底线 `>= 14.sp`，关怀模式 ×1.22~1.24 缩放；关键数字声明 `fontFeatureSettings = "tnum"`；支持系统 200% `fontScale` 无裁切 | 共用语义 |
| 形状刻度 | `radius-sm 8` / `md 12` / `lg 16` / `xl 28` / `full` | `Shapes(extraSmall=4.dp, small=8.dp, medium=12.dp, large=16.dp, extraLarge=28.dp)` + `CircleShape` | 共用语义 |
| 触控热区 | `--tap: 48px` | 所有主要可交互控件 `Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)` 或 `minimumInteractiveComponentSize()`（关怀模式 ≥ 52.dp） | 共用语义 |
| 标签防折行 & 轻选中态 | `white-space: nowrap; flex-shrink: 0` / `box-shadow: 0 0 0 2px primary` | 状态/时段 Chip `maxLines = 1, softWrap = false` + `FlowRow` 容器折行；卡片选中态 `BorderStroke(2.dp, primary)` 无整卡涂色/大对勾 | 共用语义 |
| 向导步进条 | 单行居中标题 + 极细分段指示条 | `MedboxStepProgressBar`（单行居中 `步骤 X/N · 标题` + 4.dp 高度平滑圆角分段条） | 共用语义 |
| 减弱动态效果 | `@media (prefers-reduced-motion: reduce)` | 读取 `Settings.Global.ANIMATOR_DURATION_SCALE == 0f` 提供 `LocalReducedMotion`，关闭位移/弹性动画改为瞬时切换 | **Android 专属** |
| Edge-to-Edge 安全区 | `env(safe-area-inset-*)` + `installInsetsBridge` | `enableEdgeToEdge()` + Compose `WindowInsets.safeDrawing` / `statusBars` / `navigationBars` / `displayCutout` / `ime`；严禁页面硬编码魔法高度 | **Android 专属** |
| Web-only 规则（原生不沿用） | CSS 类名（`.btn`, `.card`）、`content-visibility: auto`、`insetsHandling: disable`、WebView 100dvh 补丁、SVG `parseSvg` | 由 Compose `LazyColumn`/`LazyVerticalGrid`、原生 `WindowInsets` 与统一共享组件替代 | **Web-only（不移植）** |

### 5.2 共享 Compose 组件映射（`nativeapp/ui/components/`）
| Web 原语 (`src/ui/primitives/`) | Android Compose 共享组件 | 无障碍与交互契约 |
|---|---|---|
| `createButton`（Primary / Tonal / Outlined / Danger / Text） | `MedboxButton`（`MedboxButtonVariant` + `loading` 态） | ≥48dp 高，加载态自动禁用并播报状态，支持减少动效 |
| 状态/时段胶囊 | `MedboxStatusBadge`、`MedboxSlotChip`、`MedboxFilterChip` | 单行 `maxLines = 1, softWrap = false`，带 `Role.Checkbox/Tab` 与 `selected` 语义 |
| `SegmentedControl` | `MedboxSegmentedControl` | M3 `SingleChoiceSegmentedButtonRow` 或统一等高 ≥48dp 分段控件，TalkBack 播报选中态 |
| `createTimeControl` / `createDateControl` | `MedboxTimePickerSheet` / `MedboxDatePickerSheet` | 基于 Material 3 `TimePicker`/`DatePicker` 封装于底部抽屉，统一中文本地化 |
| `createStepper` | `MedboxStepper` | 减/加按钮 ≥48dp，支持直输数字与步进校验，`contentDescription` 明确标注增减动作 |
| `openBottomSheet` | `MedboxBottomSheet` | 基于 `ModalBottomSheet`，实色 `surfaceContainerLow`，自动消费 `navigationBars` + `ime` insets |
| `toast` (5s Undo) | `MedboxSnackbarHost` | 高对比实色表面 + 5 秒倒计时条 + 可点击「撤销」按钮（≥48dp） |
| `confirmDialog` | `MedboxConfirmDialog` | 危险操作双钮对齐，默认聚焦安全「取消」项 |
| 空态 / 错误态 | `MedboxEmptyState`、`MedboxErrorState` | 清晰图标、简短中文说明与重试/引导主钮，零虚假数据 |

### 5.3 对 `medbox` 分支 `feature/android-native-m3e` 未提交原型的只读审计
- **仅作只读参考（未修改或复制其任何文件）**：
  - 可借鉴方向：青绿品牌 M3 明暗色板 + 独立 `MedboxExtendedColors`（状态色与 4 时段色隔离）、14sp 底线与关怀大字缩放、暴露 `ApkIntegrity` 与 `ResumableHttpDownloader` 供 Kotlin 复用。
  - **必须规避的缺陷**：
    1. `MedboxApp.kt` 含 3 条静态假药样例且药品/分药/库存为占位页，设置项仅存 `rememberSaveable`；
    2. 提前删除 `MainActivity.java` 却仍在 `build.gradle` 保留 Capacitor 与 `io.github.kyant0:backdrop`（违背下线液态玻璃与先建真数据再切入口门禁）；
    3. `NativeAppUpdater.kt` 缺失包名/签名/防降级校验与域名白名单，且把并发线程从 4 降为 2，并与局域网 38473 分发断链。

---

## 6. JS 业务行为 → Kotlin 参考测试映射清单

| 业务领域 | 现有 TS / Android 参考测试（部分代表） | 原生 Kotlin 目标测试（阶段归属） |
|---|---|---|
| 排程、周期、修订、DST 与旧记录兼容 | `tests/medicationSchedule.test.ts`、`tests/dosageScanSortSync.test.ts`、`tests/scanSortPersistence.test.ts`、`tests/medHistory.test.ts` | 阶段 4：`ScheduleProjectionTest.kt`（固定输入输出与 TS 100% 等价）、`CycleAndDstTest.kt`、`HistoryWindowTest.kt` |
| 事务打卡、预扣防重扣、双模式与撤销不变量 | `tests/medicationStorage.test.ts`、`tests/inventoryDeductionMode.test.ts`、`tests/inventoryLogsAndUndo.test.ts`、`tests/inventoryPageHelpers.test.ts`、`tests/restockPlanAndAssistantCardGuard.test.ts` | 阶段 2 & 4 & 6：`MedboxDatabaseMigrationTest.kt`、`IntakeTransactionTest.kt`、`InventoryDeductionModeTest.kt`、`RestockPlanCalculatorTest.kt` |
| 数据迁移（v1.4.3 IndexedDB → Room） | `tests/medPhotos.test.ts`、`tests/secretStorePersistence.test.ts`、`tests/reminderPeriodSettings.test.ts` | 阶段 3：`LegacyIndexedDbMigratorTest.kt`（单元校验/幂等/断流重试）、`LegacyMigrationInstrumentedTest.kt`（真机 v1.4.3 覆盖安装逐表计数+SHA-256 核对） |
| 提醒计划、精确闹钟与通知分级 | `tests/medicationReminderPlan.test.ts`、`tests/reminderTransport.test.ts`、`tests/alarmScanVerify.test.ts`、`tests/alarmSlideUnlock.test.ts`、`MedicationAlarmContractTest.java` | 阶段 4 & 7：`ReminderPlanBuilderTest.kt`、`AlarmContractTest.kt`（修复既有 line 146 emoji 断言漂移）、`NotificationChannelContractInstrumentedTest.kt` |
| 分药向导、TTS、数药片与药盒裁剪 | `tests/sortWizard.test.ts`、`tests/sortTts.test.ts`、`tests/pillDetection.test.ts`、`tests/pillCounterClient.test.ts`、`tests/boxPhotoCrop.test.ts`、`tests/nativeImageSaver.test.ts` | 阶段 6：`PillDetectionEngineTest.kt`（合成图+防空返回复核）、`SortWizardDraftTest.kt` + 脱敏实拍真机坐标核验 |
| UI 设计系统、热区、无障碍与 Edge-to-Edge | `e2e/viewport-overflow.spec.ts`、`e2e/assistant-cards.spec.ts`、`tests/todayUiContracts.test.ts`、`tests/settingsUiContracts.test.ts` | 阶段 1 & 5 & 6 & 7：`MedboxThemeAndComponentsTest.kt`、`TodayScreenUiTest.kt`、`MedicationsUiTest.kt`、`InventoryUiTest.kt`、`SettingsAccessibilityUiTest.kt`（48dp 热区、TalkBack、浅/深/关怀大字/320dp/横屏） |
| AI 助手、31 项工具、权限、流式与中继 | `tests/assistantToolsExtended.test.ts`、`tests/assistantPermissionsAndUndo.test.ts`、`tests/assistantSession.test.ts`、`tests/assistantStreaming.test.ts`、`tests/llmProviderRouting.test.ts`、`tests/llmRelay.test.ts` | 阶段 8：`AssistantToolsParityTest.kt`（31/31 全覆盖断言）、`AssistantPermissionUndoTest.kt`、`SseAndResponsesParserTest.kt`、`AssistantCardCheckInUiTest.kt` |
| 云同步、家庭加密与局域网同步 | `tests/cloudAuth.test.ts`、`tests/cloudSync.test.ts`、`tests/cloudFamilyCrypto.test.ts`、`src/sync/lan/*.test.ts`、`FrameCodecTest.java`、`LanSyncSessionTest.java` | 阶段 8：`CloudCryptoCompatibilityTest.kt`（与 JS PBKDF2/AES-GCM/ECDH 密文互通验证）、`CloudThreeWayMergeTest.kt`、`LanSyncProtocolTest.kt` + Mock HTTP/WSS 服务器测试 |
| 原生更新、续传、验签与零 Web 扫描 | `tests/apkUpdateVerification.test.ts`、`tests/updateRecommendation.test.ts`、`ResumableHttpDownloaderTest.java`、`ApkIntegrityTest.java`、`AppConfigurationTest.java` | 阶段 9 & 10：`NativeAppUpdaterTest.kt`（Range/断流/错包拦截/域名白名单）、`ZeroWebRuntimeVerificationTest.kt` + Release APK 内容与覆盖升级真机检查 |

---

## 7. 迁移前基线运行记录（2026-12-20，`worktrees/medbox-native` @ `6e8d133`）

> 以下为迁移前现有 Web/Capacitor 代码的基线记录，仅用于锁定原行为真相，**不代表任何原生化验收通过**。

| 命令 | 结果 | 关键指标 / 备注 |
|---|---|---|
| `npm test` | **PASS** | `122 passed (122)` 测试文件，`864 passed (864)` 用例 |
| `npm run build` | **PASS** | `tsc --noEmit` 0 错误；Vite 生产构建 7.19s 通过（存在既有 `reminderPeriodsRepo.ts` 动静态混引提示） |
| `npx playwright test --workers=1` | **PASS** | `256 passed (11.1m)`，覆盖 `phone-320`、`phone-390`、`tablet-landscape`、`desktop` 四视口 |
| `.\gradlew.bat :app:testDebugUnitTest` | **31/32 PASS（1 既有基线失败）** | `MedicationAlarmContractTest.snoozeKeepsLegacyFormatForOldPayloads`（line 146）断言 `"⏰ 该吃药了"`，因历史 v1.3.12 文案去 emoji 改为 `"该吃药了"` 未同步测试；其余 31 项（含 `ResumableHttpDownloaderTest`、`ApkIntegrityTest`、`FrameCodecTest` 等）全过，将于阶段 4 统一修复并锁定回归 |
| `.\gradlew.bat :app:assembleDebug` | **PASS** | `BUILD SUCCESSFUL in 45s`（需先在工作树执行 `npx cap sync android` 生成被忽略的 `capacitor-cordova-android-plugins`） |
| 真机状态（`adb devices`） | **已就绪** | `a63f9d0f` — `PHK110`（Android 16 / API 36 / `arm64-v8a`），本地 `medbox/release/xiaoyaohe-1.4.3-android-release.apk`（`21,140,651` 字节）用于真实覆盖升级验证 |

---

## 8. 原生化端到端验收证据与一次性导入器退场计划（Phase 10 收口）

### 8.1 一次性旧版导入器留存与自动移除条件
- **留存代码清单（严格隔离，零日常产品职责）**：
  - `android/app/src/main/java/com/medbox/app/nativeapp/migration/LegacyExportBridge.kt`（全仓唯一引用 `android.webkit.WebView` 的文件，已由 `Phase9UpdateAndZeroWebTest.zeroWebRuntimeAndZeroCapacitorStaticAudit` 锁定守卫）
  - `android/app/src/main/assets/legacy-migration/{exporter.html,exporter.js}`（仅 2 个只读同源导出脚本，打包进 APK）
- **触发条件**：仅当 `MainActivity.hasLegacyCapacitorDataOnDisk()` 检测到磁盘存在未迁移的旧版 `app_webview/.../https_localhost_0.indexeddb.leveldb` 或 `WSSecureStorageSharedPreferences.xml`，且 `!legacyMigrationCompleted` 且 Room `medications` 为空时触发；全新安装与二次启动全程**零 WebView 创建**。
- **计划移除版本**：`v1.6.0`（待 v1.4.3 存量用户完成 2 个大版本过渡后整目录删除 `nativeapp/migration/` 与 `assets/legacy-migration/`）。

### 8.2 体积对比与构成说明
| 构建产物 | 字节数 | MB | 签名 SHA-256 | 体积变化原因 |
|---|---:|---:|---|---|
| 旧版 v1.4.3 Capacitor Release APK | `21,140,651` | `20.16 MB` | `a6b6d925...ba75321` | 含 `assets/public` Web 主站 + Capacitor/Cordova + `backdrop` 液态玻璃 |
| 新版纯原生 M3E Release APK（`minifyEnabled false`） | `21,132,970` | `20.15 MB` | `a6b6d925...ba75321`（100% 一致） | **净减 `7,681` 字节（`-0.01 MB`）**：移除 ~8.5 MB `assets/public` + Capacitor/Cordova + `backdrop`/`shapes`，抵消 Room/DataStore/Navigation/`material-icons-extended` 新增原生 DEX；APK 内零 `assets/public`/零 Capacitor 资产 |

### 8.3 九项端到端验收矩阵
| 验收项 | 自动化与实测证据 | 状态 |
|---|---|---|
| 1. 无样例冒充真实数据 | `Phase5CoreFlowsUiTest` 空库断言 Room 0 条、零示例药名；全部 5 主页直连 Room Flow | 已通过（PHK110 真机） |
| 2. 数据完整迁移 | `MedboxDatabaseMigrationTest` 真实 `MigrationTestHelper` v1→v2；`LegacyMigrationInstrumentedTest` 4/4（真机 WebView `https://localhost` IndexedDB + 150KB 分块照片 + 两次幂等 + 空库 + 崩溃重试）；**PHK110 实测正式包 v1.4.3 → 纯原生 Release APK `adb install -r` 覆盖升级 `Success`，首次冷启 455ms / 二次冷启 302ms，零崩溃** | 已通过（PHK110 真机） |
| 3. 服药与提醒 | `ScheduleAndInventoryParityTest` + `AlarmAndIntakeFlowInstrumentedTest` 2/2 + `PendingAlarmActionReplayer` + `MedicationAlarmBootReceiver`/`ReminderTimeChangeReceiver`；`app_update_channel == IMPORTANCE_LOW` 静默验证 | 自动化通过；Doze 长时间休眠/改系统时区需真机手工复核 |
| 4. 库存/分药 | `MedboxRepositoriesInstrumentedTest` 5/5 + `Phase6SortingHistoryInventoryUiTest` 4/4（分药草稿、预扣 30→28、今日打卡不重扣、5 态筛选、补货、撤销、离线 PNG 小票、数药片防云端 200 空返回本地复核） | 自动化通过；自然光实拍药片需真机目视复核 |
| 5. UI/无障碍 | `MedboxDesignTokensTest` + `MedboxDesignSystemUiTest` 3/3 + `Phase5` 320dp/840dp 平板/关怀 52dp + `Phase7` ≥48dp 热区 + 零液态玻璃静态审计 | 自动化通过；真机 TalkBack 朗读与横屏手势建议用户复核 |
| 6. 云/LAN/AI | `Phase8SyncAndAiProtocolTest`（31/31 AI 工具 100% 注册、PBKDF2/AES-GCM/ECDH/HKDF、三路去重合并、本地 HTTP/SSE 模拟）+ `Phase8AssistantAndBackupUiTest` 4/4（权限三档、加密备份零密钥、本地 TCP 回环双库同步、AI 用药卡原位打卡 + 5s Undo） | 自动化通过；两台实体手机跨设备实网同步需双机手工复核 |
| 7. 原生更新 | `Phase9UpdateAndZeroWebTest`（4 线程 HTTP Range、SHA-256 篡改删包拦截、HTTPS 域名白名单）+ 线上 `https://xiaoyaohe.pages.dev/version.json` & `HEAD /api/download?tag=v1.4.3` 200 实测 + 签名证书 100% 一致 | 已通过 |
| 8. 零 Web 日常运行 | `zeroWebRuntimeAndZeroCapacitorStaticAudit` 0 违规 + Release APK ZIP 扫描 0 禁项（无 `assets/public`、无 Capacitor/Cordova/backdrop） | 已通过 |
| 9. 质量与发布门禁 | JVM 单测 **72/72 PASS**（15 suites）；PHK110 真机仪器化测试 **30/30 PASS**；`:app:lintVitalRelease` & `:app:assembleRelease` PASS；未授权发布前严格保持版本号不变、不推送远端、不复制到桌面 | 已通过 |
