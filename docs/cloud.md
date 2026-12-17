# 账号、同步与家庭药箱

## 在设备上使用

- 离线使用无需账号。在「我的 → 账号与云端同步」使用邮箱接收 6 位验证码注册，先单独保存恢复码。忘记密码时可用恢复码重置密码，其他设备随后需要重新登录；已有老用户名账号仍可直接登录。
- 首次登录会把本机药箱关联到该账号，并开始同步。请在自己的设备上操作。退出登录仍保留本机数据和关联。网页版关闭标签页后可能需要重新登录。
- 默认同步药品、计划、打卡、库存、时段、药盒照片和个人资料。主题、对话、模型配置和助手密钥需分别开启。开启仅 Wi-Fi 上传后，无法识别网络类型时照片和包含照片的备份也会等待。
- 两台设备同时修改同一类数据时，系统会按字段级三路合并与最新修改时间自动同步最新结果，无需手动逐条确认冲突；同时采用并发上传与未变更跳过机制提升大数据量同步速度。
- 默认每天同步后备份一次，内容未变时会复用近期备份。备份保留 30 天，每个账号默认共享 50 MB 空间。恢复时先备份现有数据，再替换备份中属于已开启类别的对应记录。只有本机有的记录会保留。
- 在账号页创建家庭，生成一次性家庭邀请。家人可用它注册或加入，7 天内有效，重新生成会替换上次邀请。在「今日 → 家庭」选择成员，单独选出要分享的药品和是否分享历史。代打卡需要本人确认。关怀消息依赖联网和应用运行状态，不能替代用药闹钟。

## 本地验证

使用 Node 24，在项目根目录运行以下命令。浏览器用例把请求转给本地 Worker 代码和内存 SQLite 数据库，隔离实时连接，不使用线上账号。

```sh
npm run typecheck
npx tsc -p cloud
npm test -- tests/cloudSync.test.ts tests/cloudFamily.test.ts tests/cloudFamilyCrypto.test.ts
npx playwright test cloud-account cloud-workflow
```

## 部署前核对

1. 云服务使用单独的 Cloudflare Worker。核对 `cloud/wrangler.jsonc` 的 D1 数据库和 LIVE 对象绑定。在新环境中先创建自己的数据库并替换数据库标识。已有数据库先备份。
2. 在目标数据库依次应用 `cloud/auth.sql`、`cloud/sync.sql`、`cloud/family.sql`。家庭邀请依赖账号表和触发器。
3. 核对 `cloud/worker.ts` 允许的网页和 Android 来源、`src/cloud/api.ts` 中的地址以及 `index.html` 允许的实时连接地址。部署 Worker 时使用 `cloud/wrangler.jsonc` 配置。客户端通过小药盒域名下的 /api/cloud 访问服务。更换 Worker 时同步修改 functions/api/cloud/[[path]].ts 中的目标地址。单独发布 Pages 不会更新 Worker。
4. 默认通过 Cloudflare 原生 Email Sending（`send_email` 绑定，`EMAIL_FROM=noreply@xiaoyaohe.zuotiba.cc.cd`）发送 6 位邮箱注册验证码，亦支持备选 Resend 密钥（`RESEND_API_KEY` + `EMAIL_FROM`）。管理员可在账号页「注册与验证管理」中在线切换允许注册、邮箱验证与邀请码开关。不要在仓库或日志中保存发信密钥、邀请码、恢复码或用户资料。
5. 发布前用专用测试账号验证注册、跨设备同步、恢复、家庭提醒和断线重连。另用两台 Android 真机检查锁屏、后台和回到前台后的行为。内存数据库测试无法证明线上绑定、实时连接或系统后台调度可用。
