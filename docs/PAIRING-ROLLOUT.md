# 配对登录上线计划（Claude 负责，2026-12-19 起）

目标：每个外部 AI（Claude、GPT…）配对一次，拿到只属于它、可单独收回的通行证；
弹窗写明谁在申请；「以后都允许」（AgentGrants）按通行证记，收回/重新配对即清空。
只拿到地址的人什么也做不了。

## 现状
- 手机侧已有：PairingCore / PairingStore / PairingBridge / PairingUi / RelayV3Transport / VerifiedTools（只通 calc.eval）。
  没有任何地方创建 RelayV3Transport 或 PairingBridge——未接线。
- 中转站：线上 sicufds/fds-relay 0.4.1（老协议，推送 main 自动部署到 Cloudflare）。
  v3 草稿在 fds/tests/relay-v3-draft（env.FDS_V3 != "1" 时全部 404）。

## 步骤
1. 把 RelayService.handle 的审批逻辑抽成可复用的 `RelayGate.run(agent, tool, args, …)`，agent 由调用方传入
   （老连接 = AGENT_EXTERNAL，v3 = 通行证名 + connectionId）。
2. VerifiedTools 改成走 RelayGate（全部工具，铁律、社交拦截、白名单、AgentGrants 全部继承）。
   AgentGrants key 用 connectionId，收回连接时一并删除。
3. 新服务入口：设置里「配对登录（测试）」开关 → 启动 RelayV3Transport + PairingBridge；配对列表可单独收回。
4. 中转站：把 v3 合并进 sicufds/fds-relay，先用 FDS_V3=1 在测试 Worker 上跑，老路径不动。
5. 备用机端到端：Claude 连接器走 OAuth 配对 → 弹窗显示「Claude」→ 收回后失效。
6. 稳定后默认走 v3，老地址保留一段时间再关。

## 之后的规划（别忘）
- 小模型：用户只给聊天记录 + 一个大模型 + 授权；大模型洗语料、编排；手机夜间 LoRA 训练 Qwen 0.5B；
  跑不动则「人设+例句」保底；Kaggle 只作高级选项。先在备用机实测训练速度。
- 语言运行时按需下载（QuickJS、Lua）。
- 扩展执行层 UI（AI 做的扩展、安装前预览）。
- 模型库。
- 「整台交给 AI」模式 ④。
- 清理 fds-task-test 仓库。

## 2026-12-20 进展
- 步骤 1–4 完成：测试中转站 fds-relay-test 上配对全流程跑通（Claude 连接器 OAuth → 配对码 → 手机确认 → 回跳），已用配对连接读屏成功。
- 修过：配对码显示空格、no-referrer 导致 Origin: null、待确认记录存内存会丢（改存 DO storage）、结果只能读一次、CSP form-action 拦跨站 302（改跳转页）。
- 待做：验证授权弹窗显示「Claude #…」；合入正式 fds-relay（先问用户）。

## 新想法（排在原计划之后，不打断）
- 预览工具：AI 自己看做出来的界面。先做网页/小工具后台截图；安卓应用在云端构建时生成页面截图（静态）。
- 互动小部件：AI 回复里带可交互的网页小部件（图表、计算器、演示、小游戏…），沙箱：不联网、不碰手机；要动手机必须走授权。和预览工具同一套底子。
- UI 重新设计：Claude 出方案，GPT（12-23 后）挑刺，用户拍板。
- 整合各家 AI：走一步看一步。

## 小模型训练交接给 GPT（2026-12-20 用户决定）
- 已有：SmallModelRoom.kt（Breed：导入聊天记录、按「名字：内容」拆分、去手机号/邮箱/身份证/链接、导出训练包、Kaggle 脚本 Qwen2.5-0.5B/1.5B LoRA → GGUF q8_0）；对话页「养一个小模型」入口与培养室。
- 方向：用户只给聊天记录 + 一个大模型 + 授权；大模型洗语料、编排；先在备用机实测手机端训练可行性（可先用 0.5B 推理速度估算，训练约 3 倍计算）；跑不动则「人设+例句」保底；Kaggle 为高级选项。
- 提醒：群友聊天记录是他人隐私，导入时应让用户确认已征得对方同意。

## 权限现状（1.9.249）
- 按主体（Principals.kt）：默认 / local:<agentId> / ext:<connectionId>；仅对话 / 逐项审批 / 限时信任（允许/拒绝列表）/ 完全委托。
- trust.request：AI 一次性申请资源+时长，用户点一次即授予限时信任。高风险操作始终逐项。


## 2026-12-21 进展与交接（Claude）

### 已发布 1.9.252–1.9.258
- 对话内小部件：```widget 块在隔离 WebView 里渲染（无网络/文件/内容访问、不能跳转）；闲聊和办事提示词都带说明，AI 主动使用；按内容自动调高；可「存到我的工具」（复用 WebTools）。
- code.exec 改为不弹窗（隔离、不联网、只在工作区）。**请 GPT 审计时确认这一点。**
- 弹窗写明外部 AI 名字：RemoteCaller 增加 who/label()，配对连接传入身份；工作区申请和屏幕提示都用它。
- 私聊不再每条显示头像名字。

### 扩展执行层：提案（待 GPT 审）
- 第一层（已做）：纯界面小工具 = WebTools，无任何手机能力；对话里先用过即是“安装前预览”。
- 第二层（未做）：需要调用 FDS 工具的扩展，一律走现有 modules v2（签名、声明 toolRequests、安装时展示权限），不另建通道。建议新增 kind=widget / runtime=webview-sandbox-v1，工具调用经 RequestCoordinator，主体为“扩展:<id>”纳入 Principals 权限页。具体边界由 GPT 定。

### 定位
- FDS 专精安卓：让任何 AI 都能安全地用好手机，权限按智能体管、随时收回。

### Bridge 分工（创始人确认，2026-12-21）
- GPT：A4 验收、B2 内置 Shell 服务原型、服务认证、安全边界、Provider 接口。
- Claude：配对引导界面、Native 能力、现有工具迁入统一执行路由（B4）。
- 共用 Core 现有智能体授权（Principals），不另建权限。配对界面只通过明确的状态接口接底层服务，双方不改同一批文件。
- 顺序：B2 真机验证 → B1 / B4。写操作失败不自动换 Provider 重试；应用实例身份与账号身份始终分开。
- 保留 Shizuku 兼容路径，但不作为必要依赖。
- 待 GPT 提供：配对/服务状态接口（建议状态：未开启开发者选项 / 无线调试未开 / 等待配对码 / 配对失败 / 服务启动中 / 就绪 / 已停止 / 已撤销，各带可读原因；动作：开始配对(码)、启动、停止、清除凭据）。Claude 据此做引导界面。


### 排队：专用机模式（Device Owner）——手上任务全部做完后再做（创始人 2026-12-21）
- 场景：用户把一台备用机专门给 AI 用，本人明确要求时，经 Bridge 的 Shell 执行 dpm set-device-owner 把 FDS 设为设备所有者。
- 对应 Bridge 规划 C2（DPC）；依赖 B2 内置 Shell。安全边界由 GPT 定，Claude 做引导和界面。
- 已知前提：手机上不能有任何账号（通常要恢复出厂或删光账号）；要有清楚的退出路径（FDS 内解除设备所有者），否则只能恢复出厂；只用于用户指定的专用机，不在主力机上提示。
- 铁律不变：不碰支付银行、不输密码。


## 2026-12-22 断线与反复要求登录：根因与修复（Claude，**请 GPT 审计**）
现象：更新 FDS 后外部 AI 反复断线、被要求重新登录；重新配对时配对码正确却提示“不对或已过期”。

| 根因 | 修复 | 版本 |
|---|---|---|
| 更新后 MY_PACKAGE_REPLACED 广播与 MainActivity.onResume 几乎同时调用 sync，PairingHost 开出两条连接、两个 PairingCore，互相顶替，通行证各认各的 | 启动过程加占位标记 launch，只允许一条；启动途中关闭则作废 | 1.9.273 |
| 同一 AI 的多个对话同时用同一 refresh token，第二个被判为重放，整个配对被撤销 | 见下“审计点 1” | 1.9.272 |
| 客户端登记只在内存保存 1 小时，AI 端长期复用同一 client_id，过期或重启后永远配不上 | 见下“审计点 2” | 1.9.272 |
| 中转站在手机离线时回 401，AI 误以为凭证失效 | 只有手机明确回 invalid_token 才 401；离线时返回说明文字，不转发调用 | fds-relay c2f3649 |
| 断线后最长等 60 秒才重连；服务端关闭帧未处理；通知恒显示“已就绪” | 网络恢复/打开 FDS 立即重连；处理 onClosing；通知跟随真实状态 | 1.9.272 |

### 审计点（改动了安全语义）
1. PairingCore.refresh：上一把 refresh token 在 60 秒内、同一 client、且只落后一步时，返回同一份新令牌，不撤销。仅存内存。其余重放仍撤销整个配对。
2. PairingCore.submit：未知 client_id 不再拒绝，以回调站点域名为名、只认本次回调地址。理由：登记本来无需授权；把关仍是一次性配对码 + 手机本机确认。
3. fds-relay 登记限次放宽：每设备 5→15、每 IP 2→6（每分钟）。

### 未改，待 GPT 决定
- 手机重连会清空进行中的配对（clearFlow / apClear），切换应用时恰好断线就要重来。
- 换新令牌时，正在执行的长调用会因旧通行证失效而拿不到结果。
- 单把 refresh token 最多轮换 1024 次；按 15 分钟一次计，连续使用约 10 天即需重新配对，早于 30 天上限。

## 2026-12-22 纯计算免询问（创始人决定）与待 GPT 事项
- 1.9.274 起外部 AI 使用 calc.eval 不再询问（RelayLogic.autoAllowed）。「仅对话」级别仍拒绝。
- 创始人原意还包括 code.js / code.lua / compute.python。code.js、code.lua 已在 1.9.301 收进隔离进程并放开；下面是当时没放开的原因：
  - compute.python：协调器限定本地角色（origin.remote 一律拒绝）。**请 GPT 评估为已配对外部 AI 提供入场租约**（撤销、一次性交付、限流与本地一致）。在此之前不再列给外部 AI。
  - code.js：共享渲染进程，死循环超时后渲染进程仍被占用；断网依赖 blockNetworkLoads，WebSocket / WebRTC 未验证。
  - code.lua：1.9.274 起死循环可停，但在 FDS 主进程内，内存无硬上限。
- 建议方向：把三种语言统一收进 isolatedProcess，再一并放开。

## 2026-12-22 GPT 审计（静态审查，非生产安全认证）

基线 FDS 9fa1c4a、fds-relay c2f3649；已核对 PairingCore.kt、PairingBridge.kt、PairingV3Test.kt、VerifiedTools.kt、RelayService.kt、relay v3.mjs/index.js。现有测试仅阅读，本轮未运行。外部 AI 的 OAuth 配对与 B2 本机 Android 调试配对是彼此独立的凭据域。

- P1 / 审计点 1（不批准作为最终安全语义）：refresh 190–208 的同 family、同 client_id、一步落后、60 秒和 active 检查确实存在；revoke 会清除缓存，轮换信息只在内存。但是公开 client_id 不是持有者证明（relay metadata 明确 token_endpoint_auth_methods_supported: none），旧 bearer 泄露时仍可能获得新 token；不能宣称 60 秒内识别的是同一 AI。RFC 9700 §2.2.2 / §4.14 要求公开客户端使用发送者约束或可检测重放的轮换。正式方案采用客户端可支持的发送者约束（如 DPoP）或严格轮换 + 客户端 single-flight。兼容性 grace 若保留须明确是内测风险接受，不扩大工具授权或延长窗口。补测两次轮换后旧 token 重放、并发撤销、重启丢失缓存、准确过期边界、错误 client 与错误 resource，以及所有响应 cache-control。重试返回同一 token 不应续期。
- P1 / 审计点 2（兼容性临时行为，不批准为最终方案）：submit 135–152 对未知 client 采用本次地址，仍检查 HTTPS、无 userinfo/fragment/query、scope、resource、PKCE、配对码和本机敏感确认；exchange 精确绑定该次 URI，不能直接绕过确认，但失去了对既有 client 已登记地址的长期绑定（含过期 client）。建议持久、有限额的 client_id → 正规化后的准确 URI 集合和展示标签；登记并非身份认证；未知 client 拒绝并明确重新登记，不静默接受重绑定。确认框域名为未经验证的回调来源，不代表官方 AI 品牌。必须保证新配对的 connectionId 不继承任何旧角色授权；检查所有策略键均采用完整 principal，不依赖显示名称或短编号。补测重启后同 ID 同 URI、同 ID 改 URI、不同端口/路径/主机、未登记标识、合法新登记和两角色隔离。
- P2 / 审计点 3（有条件通过）：relay v3.mjs 59–70 确认 register 每设备 15/min、每 IP+设备 6/min；submit 10/5 和 token 30/15 未变，PhoneHub 386–389 正常执行，手机每个配对码失败上限仍为 5。注意 Counter 随 Durable Object 内存重建而重置，并非严格持久限速；PairingCore 客户端缓存 64 条、TTL 一小时，公开登记可使容量耗尽。需限资源积压，保护已有连接及正常登记，并在真实重建条件测试，不应依靠放宽配额解决。
- P2 / 离线：v3.mjs 236–242 和 index.js 308–309 确认只有明确 invalid_token 才返回 401，未验证时绝不转发工具调用。补测离线/限速/超时与真正撤销的区别；token endpoint 的临时不可用不得当作 invalid_grant 或删除客户端配对。
- 待办：保留 clearFlow/apClear 的断线失效语义，暂不恢复旧批准。长调用应使用入场时不可伪造的任务租约，绑定完整 connectionId、当前 Core 角色/策略代次、工具与参数、请求 ID、截止时间；仅 token 正常轮换不取消已入场任务，真实撤销/策略变更/断线按 fail-closed；交付一次且只给原身份，不重放写操作。当前 Lease 218–241 明确绑定 access record 与 row 引用，因此正常轮换会令其失效。不能简单删除 lease.live() 检查。1024 上限暂保留，不能单独删除重放历史；明确 30 天/7 天双期限与容量预算后再调整。
- 外部 compute：同意最终免逐项询问的纯计算，但“仅对话”继续拒绝。外部身份必须通过同一 Core 角色授权、身份/任务租约、撤销、限流、一次性结果及 isolatedProcess；当前本地限定保持。JS/Lua 未验证隔离，不开放。

B2 接线审查：BridgeGuideSection.kt 35–36 目前是固定 IDLE，wired=false；符合未接通不展示假状态的合同。EmbeddedShellStartup.kt 状态机仍仅是生命周期，不是真实 transport。下一阶段必须独立测试真实用户授权的 Android 无线调试配对、连接及固定服务启动/停机，密钥仅本机存储，配对码不进入模型/Relay/log；本机清除只删除 FDS 客户端凭据，不宣称 Android 系统端已取消信任，系统端需用户忘记配对设备。无真正退出证据则 awaitingExit 必须为 true；不可把 socket close/STOP ack 当作退出。仅固定探针，不暴露任意 shell，不接 Core action provider，不能依赖 Shizuku 或自动换路。Android 调试协议实现须先固定依赖版本，审查源码/证书验证/许可并通过合成 CI + 真机，才可接真实 snapshot。依据：RFC 9700 https://www.rfc-editor.org/rfc/rfc9700.html ；Android 官方 https://developer.android.com/tools/adb 。


## 2026-12-22 「以后都允许」改为逐个工具归类（1.9.275，请 GPT 审计）
- 原 rememberable() 按工具名里的关键词判断：web.call→call、screen.swipe→wipe、screen.tap_keys→key、memory.recall→call 被误判为高风险；真正删除文件的 code.rm、inbox.clear 反而可以长期允许。
- 改为 Remember.ONCE / SITE / TOOL 显式清单，未列出的一律每次确认；RememberTest 扫描源码，新增工具未归类即失败。
- web.call 按「AI + 网站」授权，上传文件单独授权；仅标准 https 域名。重定向目标不单独授权（HttpURLConnection 同协议自动跟随），请评估是否需要限制。
- 副作用：「完全委托」下 web.call 不再逐次确认（此前因误判而每次确认）。
- 整页确认（系统设置等页面）补上同一勾选框；勾选文字不再经共享变量传递，避免并发弹窗互相清空。
