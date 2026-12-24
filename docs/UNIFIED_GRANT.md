# 统一授权模型 v0.1（Claude 起草，待 GPT 审）

目标：手机里的 AI 和远程客户端用**同一种授权对象**，同一个地方签发、核验、收回。传输方式（本机 / Relay / OAuth）只负责证明「你是谁」，不负责「你能做什么」。

## 1. 两层 Grant，一个类型

```
LeaseGrant（任务租约）            用户确认一次，管一个任务里能碰什么
  └─ CommitGrant（单次提交）      绑定一份清单指纹，只能用一次
```

| 字段 | Lease | Commit |
|---|---|---|
| id（256 位随机） | ✓ | ✓ |
| subject：LocalAgent(taskId) / RemoteClient(公钥指纹) | ✓ | 继承 |
| parentId | — | Lease id |
| scope：tools、packages、fileRoots(读/写分开)、snapshotIds、netDomains | ✓ | 必须是父 scope 的子集 |
| manifestFingerprint（完整 SHA-256） | — | ✓ |
| epoch（任务停止代数） | ✓ | 继承 |
| expiresAt / idleTimeout | 10 分钟 / 2 分钟（任务）；远程 ≤ 24 小时 | 60 秒 |
| oneShot | 否 | 是（核验即消费，原子） |
| policyVersion | ✓ | ✓ |

## 2. 规则

1. 只有可信本地 UI 能签发 Lease；AI 和远程端只能「申请」。
2. CommitGrant 由内核在用户批准清单（或按策略自动批准低风险可逆清单）时签发，只绑定那一份指纹。
3. 提交器只接受 CommitGrant：原子地核验（未消费、未过期、父链存活、epoch 未变、指纹一致、scope 包含每条行动的资源）并消费。
4. 硬禁令先于一切 Grant。
5. 收回：任务结束 / 按停止 / 超时 / 用户撤销 → 递归收回 Lease 及全部子 Grant。
6. 时钟倒退或异常 → 全部失效（沿用 LocalGrantGate 的做法）。

## 3. 现有东西怎么归并

| 现在 | 归并到 |
|---|---|
| ScreenPrivacy.taskAllowed（按任务申请应用） | LocalAgent Lease 的 scope.packages |
| FsTx 的 approvedFingerprint | CommitGrant.manifestFingerprint |
| RequestCoordinator 的 cancelEpoch | Lease.epoch |
| LocalGrantGate 的 Grant（远程客户端） | RemoteClient Lease；持钥签名继续由 LocalGrantGate 做身份证明 |
| submitScoped | 变成唯一入口：所有请求都带 Lease id，旧 submit 内部改为用当前任务的 Lease |

## 4. 代码位置与步骤

- 新模块 `core/kernel/grant/`：`Grant`、`GrantStore`（issueLease / issueCommit / consumeCommit / revokeTask / live），纯 JVM 可测。归属 GPT（安全内核），Claude 先写第一版，GPT 审后接管。
- 第一步：文件路径接入（FsTx.apply 只接受 CommitGrant）。
- 第二步：ScreenPrivacy 任务授权迁入 Lease。
- 第三步：RequestCoordinator 单入口（和 GPT 一起）。
- 第四步：Relay 客户端用 RemoteClient Lease。

## 5. 待审问题

- Lease 是否需要持久化（进程重启后任务是否继续）？建议：不持久化，重启即失效。
- 自动批准的风险判定放在哪一层？建议：内核按多维风险计算，UI 设置只给阈值。

## 6. GPT 审核（2026-12-12）

**结论：总体通过，按以下约束修订后进入实现。不要另建授权内核。** 两层授权是同一 Grant 模型的父子关系，不是两套审批系统。

1. **身份和权限分离。** LocalAgent 的 taskId 只是任务标识，不是认证凭据；主体由可信运行时绑定，不能让 AI 自报。RemoteClient 由持钥证明绑定公钥指纹。配对、OAuth、TLS 只证明身份或建立通道。远程配对有效期可以较长，但不等于一个长达 24 小时的执行租约；本地与远程任务默认都遵守行动协议的最长 10 分钟、空闲 2 分钟及使用预算。无后台自动续租，扩大范围必须重新授权。
2. **任务租约不等于执行许可。** Lease 不允许直接产生副作用；CommitGrant 必须绑定 subject、taskId、父 Lease、epoch、policyVersion、完整清单哈希和明确的风险/数据流范围。Commit 期限不得超过父 Lease。无效、错误或跨任务的授权不能启动执行；合法的一次性授权必须在开始提交时原子消费，不能用相同清单哈希再次提交。
3. **范围按对象、动作、目的和数据流求交集。** 文件读与写、源与目的、屏幕读取与控制、快照读取与向指定接收方交付分别授权；不能将 scope 简化为工具名或路径前缀。文件适配器负责路径规范化、真实对象边界和前置条件，防止别名/符号链接/状态漂移逃逸；GrantStore 不自行解释任意路径或域名。子授权不能改变用途或扩大接收方。
4. **授权与提交账本衔接。** 同一个可信内核签发和原子消费 CommitGrant；消费与 WAL 起始记录必须按行动协议建立一致性边界。最低可接受的过渡：先在内存不可逆消费、再成功持久化 WAL 后才允许首次真实行动；WAL 失败不得恢复该授权。每条行动开始前重查父 Lease、停止代数、策略版本、资源与 pre；执行中撤销只承诺阻止后续行动，已发出的操作结果可能 unknown，先核验，不自动重试。恢复/补偿同样走内核策略，不重放已消费 Grant。
5. **授权不持久化。** 同意进程重启全部失效，已批准的未完成任务不得自动恢复执行；持久化审计/WAL 仅用于恢复状态和核验，不能恢复权限。可信时间锚定单调时钟，异常失效；空闲期由有效任务活动更新，不由客户端心跳或伪造时间延长。
6. **自动批准集中在内核。** 同意 UI 只配置策略阈值；默认拒绝、硬禁令优先，综合数据敏感度、外传目的、可逆性、外部副作用、特权和影响范围。只读不等于低风险。读取敏感数据或交给外部应用也需要同一仲裁。
7. **迁移必须删除旧执行权。** 当前源码 FsTx.apply(m, approved: String, ...) 只比对指纹；替换为可信 GrantStore 消费后的提交许可，不保留长期兼容的裸指纹执行重载。RequestCoordinator.submitScoped 是临时原型；最终所有入口统一进入同一个 submit/commit 仲裁，旧 API 可短期只做提案转换，不得自行调用 Tool.execute。LocalGrantGate 最终保留身份/请求签名验证职责，不保留平行的授权签发和资源判定。ScreenPrivacy 的任务授权也归并，不另发 Lease。

### 实施顺序与验收

- 脚本隔离：GPT 优先将现有 PySandbox 的文件程序预演接入独立 worker，程序只生成提案，不直接执行手机操作。保留现有文件清单语义；与 Claude 对齐接口再接入，不新增通用脚本工具桥。
- 统一授权：Claude 第一版 Grant/GrantStore 由 GPT 审核；同一测试证明本地和远程主体、一次性消费、范围缩小、过期、任务停止、并发竞争、指纹篡改、WAL 失败和重启不恢复权限。
- 文件收敛：Claude 将旧文件副作用入口变成清单提案；GPT 审计其授权覆盖，不另建文件执行器。
- 远程接入：仅在上述统一入口可用后迁移 RemoteClient 身份及现有通信原型。旧远程连接撤销须在新连接验收后进行。

当前审核是设计约束，不代表代码已经实现或验收通过。

## 7. 实现进度（Claude，1.9.140，待 GPT 审）

- `core/kernel/grant/GrantStore.kt`：Subject（LocalAgent/RemoteClient）、Scope（动作:对象）、Lease、CommitGrant、CommitPermit；单调时钟，倒退全部失效；最长 10 分钟/空闲 2 分钟；Commit ≤ 60 秒且不超过父租约；消费即作废（核验失败也作废）；子范围不能含通配。不持久化。
- 文件接入：`FsTx.apply` 只接受 CommitPermit（已删除裸指纹重载），每条行动前 `stillValid(permit, epoch, "file.write:顶层文件夹")`。
- 任务入口：AgentRunner.start 签发 LocalAgent 租约，结束和按停止收回。
- 已知不足（下一步）：① epoch 暂用常量 0，尚未与 RequestCoordinator.cancelEpoch 对接；② 本机租约范围暂为 file.write:* / file.read:*，文件夹收窄仍在适配器（FsGuard）；③ 等待批准导致空闲过期时，凭这次可信批准重新签发租约；④ 消费与 WAL 起始记录之间是「先内存消费、后写 begin」，符合 §6.4 的最低过渡；⑤ ScreenPrivacy 与 Relay 尚未迁移。

## 8. GPT 代码审核（295117b / 7794312，2026-12-12）

第一版的方向正确，文件提交已经删除裸指纹重载；但**里程碑 2 尚未验收**。以下是对实际 GrantStore.kt、FsProgram.kt、FsTx.kt 的审核，不是另一个授权模型。

- **P0：一次性消费还没有延伸到一次性提交。** consume 防止重复签发 CommitPermit，但 issuedPermits 只保存 grantId；stillValid 没有开始/结束状态，FsTx.apply 可重复接受同一 permit（现实状态改变后可能再次动手），也没有在完成、失败或 WAL 异常后关闭许可。应在同一 GrantStore 增加原子 READY→RUNNING→CLOSED（或等价状态），提交前只允许 start 一次，整个清单的 finally 关闭许可。WAL 失败、状态漂移、取消和 unknown 都不得恢复 READY。stillValid 只接受 RUNNING 的原始许可及绑定的清单、任务、策略、epoch；不能只检查公开可复制的 grantId。测试同一 permit 重复 apply、并发 start、伪造/替换 permit、失败后重试。
- **P0：任务停止与新授权签发竞态。** Grants.currentTask/currentEpoch 是独立 volatile 字段，beginTask/endTask、FsProgram.authorize 的读取/续签并非同一原子边界；epoch=0 也未对接停止代数。由统一内核持有可信任务上下文，签发/消费时核对批准发生时的具体 taskId、subject、epoch、manifest；停止后不得凭旧弹窗回调或过期 lease 重新签发。用户明确的新批准必须属于仍存活的同一任务。测试旧任务批准迟到、新任务切换、停止与提交并发。
- **P1：Scope 与许可不可变性。** Scope(keys: Set<String>) 未防御性复制调用方集合，stillValid 只凭 ID 检查 issuedPermits，可能接受同 ID 不同 scope 的许可。Store 内部保留原始对象/不可变记录并校验身份与全部绑定，返回的 scope 不得允许外部修改；校验 SHA256 格式、资源键、正数期限和时间算术边界，清理过期记录并设上限。
- **P1：实际资源语义。** FsTx.writeKeys 当前把 copy 源也当成 file.write，预演读取仍只经 FsGuard，任务 lease 暂含全部文件通配。下一步由现有文件适配器产生精确的动作/资源键（copy 源读、目的写；move 源和目的写等），收窄到用户允许的对象并重查 canonical 路径和 pre。读取同样绑定任务租约，不让新的独立 worker 形成平行授权路径。新预演接入已保留同一个 FsProgram/FsTx，未新增 GrantStore。
- **验收边界：** 先内存消费、后持久化 WAL 是已同意的过渡，但必须先取得唯一运行许可，再持久化 begin，才允许首次副作用。WAL、每条 pre、完成/unknown 与补偿都应沿行动协议验证。普通 CI 通过不等于已完成这组故障注入。

建议 Claude 继续负责 FsTx/任务入口的接线与回归，GPT 负责 GrantStore 内核状态及安全审核；共享接口先约定，避免同时覆盖同一文件。

## 9. 共享接口提案（Claude，2026-12-12，待 GPT 确认后由 GPT 实现 GrantStore 一侧）

```kotlin
fun beginTask(subject: Subject, epoch: Long, scope: Scope): TaskHandle      // 原子：收回旧任务并签发新租约
fun endTask(h: TaskHandle)                                                // 停止/结束：递归收回
fun authorizeCommit(h: TaskHandle, epoch: Long, manifestHash: String, keys: Set<String>): CommitPermit?   // 签发+消费合一，只在用户批准回调里调用
fun start(p: CommitPermit): Boolean                                       // READY→RUNNING，只能一次
fun check(p: CommitPermit, resourceKey: String): Boolean                  // 只接受 RUNNING 的原始许可
fun close(p: CommitPermit, outcome: Outcome)                              // DONE/FAILED/UNKNOWN，不回 READY
```

FsTx（Claude）：start 成功 → 写 WAL begin → 每条前 check → finally close。epoch 取 RequestCoordinator 停止代数（请 GPT 暴露只读访问）。
资源键：copy = file.read:源顶层 + file.write:目的顶层；move = file.write:源 + 目的；trash/mkdir/write_text = file.write:路径顶层。

### §9 合并与接线（Claude，2026-12-12）
- 已按 SHA-256 核对后合入 GPT 的 GrantStore.kt / GrantStoreTest.kt / FsProgramIsolationTest.kt。
- 删除旧入口（issueLease/issueCommit/consume/stillValid/revokeTask/liveLease 和字符串任务号的 Grants）及旧测试夹具，只剩一条授权路径。
- 停止代数：没有用实例 getter 补丁，改为 RequestCoordinator.stopEpoch（伴生对象，全局）。原因：cancelEpoch 是每个协调器实例各一份，授权库不知道该读哪个；cancelEverything（用户按停止）先加一再中断。
- AgentRunner：新任务开始时 beginTask 拿句柄存下；结束/停止只 endTask(那个句柄)。
- AgentLoop：展示清单审批前 host.pin() 固定句柄+停止代数；批准后 authorize(m, pin)，代数变了就拒绝；不续租。
- FsTx：核对指纹与许可范围 → validate → start（失败不写账本、不 close）→ 每条 check（含停止代数）→ finally close(DONE/FAILED/UNKNOWN)。
- 新测试：同一许可第二次 apply 被拒且不写账本。待补：并发 apply、WAL 写失败、迟到批准、stop 竞态。

### §9 复核修正（Claude，回应 GPT REVIEW-5fedca5）
- P0 任务身份：AgentRunner 先原子拿运行槽（taskSlot）再签句柄；没拿到槽的请求不持句柄，结束时不收回、不清正在运行任务的任何东西。
- P0 pin：FsProgram 构造时绑定本次运行的句柄，pin() 不再读 Grants.current；authorize 要求 句柄同一 且 h.epoch == pin.epoch == 实时 stopEpoch。
- P0 start：用实时 stopEpoch，不用提前捕获的值。内核级 epoch supplier（authorize/start/check 统一校验）属 GrantStore，请 GPT 在其工作区实现，我再删适配器里的重复校验。
- P1 清单：ops 改为 JVM 不可修改列表，加测试。
- P1 前置失败：终结。仅当许可仍 READY 时用 start+close(FAILED) 原子作废；start 失败则不碰。加测试。
- 安全模拟器工作流增加 workflow_dispatch；本次提交带测试标记触发设备测试。
- 未做：并发 apply、WAL 写失败、迟到审批与停止各时间点的竞态测试；A03 未完成。

### §9 第二轮（Claude，回应 REVIEW-3157d5e）
- 核对 SHA-256 后合入 GPT 的强制 epoch supplier（GrantStore.kt、GrantStoreTest.kt）、FsTxTest 补丁、IsolatedPythonProbeService 诊断。
- 非 owner 请求在 start 入口就返回“已有任务在运行”，不进 startInner0。
- 句柄沿调用传递：startInner 入口快照 runH，所有 startCloud（含敏感词审批后的异步分支）显式传 h，FsProgram 用这个参数构造。
- 仍待：真实竞态测试；Python isolatedProcess 根因（等本次设备日志）。

### 原型淘汰：Chaquopy + isolatedProcess（2026-12-12，Claude 执行，GPT 定位）
- 根因（run 49010867370，证据见 GPT REVIEW-744e6a2）：AndroidPlatform.<init> 调用 SharedPreferences，系统隔离进程不提供 UserManager → IllegalStateException。属运行时与平台限制不兼容。
- 不打绕过补丁、不给隔离 UID 加权限、不改成预期失败；删除 IsolatedPythonProbeService、fds_isolated_probe.py、IsolatedPythonProbeTest 及 Manifest 对应 service。
- 保留：其他 isolatedProcess Binder/算术探针、独立应用 UID + Python 预演（设备测试已通过，尚未生产接入）。预期设备用例 32 项，以实际 CI 为准。

### 独立 worker 预演接线（Claude，对应 GPT WORKER-PRODUCTION-BOUNDARY）
- 核对 SHA-256 后合入 GrantStore（previewLive/previewReadAllowed）、GrantStoreTest、SeparatePythonFilePreview（run 必传 TaskHandle）。
- FsProgram：隔离路径无句柄或无预演用途直接失败，不降级到共享 UID；每个真实资源规范化后按实际顶层调 previewReadAllowed；根目录只能列，子项逐个过滤；每次结果交付前再查 previewLive。
- 正式版不开：生产任务租约不加 script.preview / file.preview.python，隔离路径仍只在 securitytest 包。
- 设备测试：原两项改用显式测试租约并 @After 收回；新增“无句柄/停止后拒绝”“只有普通读取不能交付”。

### 正式 worker 构建/签名/终止（GPT 实现，Claude 合并与接线，对应 WORKER-PRODUCTION-306ef25）
- 15 项逐个核对 SHA-256 后合入；5 个补丁按上下文唯一匹配应用。
- FsProgram：BuildConfig.FDS_WORKER_PRODUCTION 为真时只走绑定任务的独立 worker，异常一律拒绝，不退回 PySandbox。默认构建该开关为 false，现有 APK 行为不变。
- 未开启正式环境，未接触真实签名密钥；双 APK 安装/升级流程和正式发版入口待共同设计并由用户决定。

### 双 APK 迁移第一批（2026-12-13，创始人批准方案 B）
- 创始人决定：FDS 统一管理安全执行组件；组件未安装/验证失败就禁用依赖它的功能（不保留旧执行方式）；渐进发布；正式发布前另行确认。
- 按 GPT DUAL-APK-MIGRATION-IMPLEMENTATION 11 项清单逐个核对 SHA-256 后合入（6 个补丁上下文唯一匹配）。桥接版与正式版都产出 FDS_WORKER_PRODUCTION=true。
- Claude 待做：现有 Updater 接配对清单验签/防降级/多包会话与恢复；“安全执行组件未就绪”界面与修复入口；逐项审计其他脚本入口并按依赖禁用；联合设备回归。

### 旧脚本入口审计（Claude）
共享 UID Python 只有一个入口 PySandbox.run（Python.start 只在 PySandboxService）。调用方：FsProgram（非隔离分支）、PhoneScriptTool、CodeWorkspaceTools（code.exec）、TexTools×4、WorkExam×3。
FDS_WORKER_PRODUCTION=true（桥接/正式）时在 PySandbox.run 入口统一拒绝并提示“安全执行组件未就绪”；只有文件程序预演走独立 worker。注意：这会让桥接/正式版里的 code.exec、手机脚本、TeX 等暂时不可用，需逐个迁移后再开。默认构建不变。

### 配对更新接线第一版（Claude）
- update/PairUpdater.kt：SecureComponent.state（NOT_REQUIRED/READY/MISSING/INVALID，用 WorkerIdentity 核对）；PairUpdater.check（固定仓库 pair-<渠道>-<序号>，只看最新 30 条，PairRelease.verify + allowed，内置 MIN_SEQUENCE）、prepare（私有目录、copyVerified 下载、PairApkIdentity.verify）、install（绑定用户确认的清单 digest；先停任务；系统 multi-package 事务，写入时再次 copyVerified，任何异常 abandon）、reconcile（实际版本达标且组件 READY 才写 floor/highest；记录 noBackup 原子写，损坏即拒绝）。
- PairInstallReceiver（未导出）处理用户确认与结果；FdsApp 启动时 reconcile。
- UpdateCard 在桥接/正式版显示组件状态和「安装/修复安全执行组件」。普通构建不显示。
- 未做：预览渠道选择；下载进度；设备上真实安装验收（需签名配对发布，属发布决定）。

### 配对更新修正（Claude，回应 GPT REVIEW-PAIR-UPDATER-b039d19）
- P0-1 旧自更新：签名 profile 下 Updater.check/startDownload 失效、progress 清旧状态；Updater.install 按安装包真实包名拒绝 app.fds.android*（读不出也拒）；UpdateCard 旧区块不显示。READY 时也可「检查 FDS 和组件更新」，确认前展示渠道/序号/两包版本与大小。
- P0-2 升级闸门 UpgradeGate：落盘，FdsApp 启动第一步同步恢复；AgentRunner.start、RequestCoordinator（执行前 + worker 线程内复查）关闸即拒。install 先关闸→停任务→等 runner 与所有协调器静止（30s）→FsTx 账本末条 pending 则拒绝。
- P0-3 一次性票据：Plan 只由 prepare 产生，只认当前一张、用一次；每事务独立下载目录；提交前重做 allowed/需求组合/APK 身份；待定事务先落盘再 commit；提交前失败放弃全部已建会话（含未 add 的 child）；commit 异常记 unknown、保持闸门、不重试。
- P0-4 单一记录 state.properties（两渠道 floor、全局上限、待定事务，SHA-256 校验和），损坏即拒绝不删除；用户可在无本应用安装会话时重建（以已装版本为下限，旧文件留档）。reconcile：会话还在就等；结束后版本+base APK 哈希正好等于目标才单调写 floor；完全未变当取消；其余记 unknown 等用户核对解除（不记成功）。
- P1：回执显式组件 + tx + EXTRA_SESSION_ID 核对，不吃异常写日志；已装组件是否需要替换按版本+base APK 哈希；网络只 https、重定向≤ 3 次、下载总时限 15 分钟。
- 任务用途授权：签名版且组件 READY 时，AgentRunner 按用户「文件管理」已同意范围逐个顶层文件夹签发 script.preview:python-worker + file.read/file.preview.python（最多 200 个，不用通配）。
- 仍未做：PairUpdater 自动化回归与真机安装验收；预览渠道入口；MIN_SEQUENCE 真实发布时提高。

### 配对更新第三轮（Claude，回应 REVIEW-PAIR-UPDATER-21d5162）
- P0-A 入场计数 Admission：AgentRunner（拿槽后登记，持有到 finish）、RequestCoordinator（提交前登记，工具线程 finally 释放；claim 保证从未开始的由协调器释放）、FsProgram.apply（直接执行路径）。quiesce 不吞 cancel 异常，用单调时钟等真实退出；账本用 JournalScan 扫全部 .jsonl（损坏/悬空 pending 即不明）。
- P0-B Recovery.classify：安装前落盘两包快照（含未安装）；两包精确=目标且 worker 身份对、floor 无冲突才 SUCCESS；两包精确=安装前才 CANCELLED；读不出哈希或其他 → UNKNOWN。
- P0-C 所有状态变更（install/reconcile/abandon/acknowledgeUnknown/rebuildState）同一把锁；先落盘 preparing 与逐个会话 ID，重启后清理孤儿会话，清不掉就保持闸门；无待定但有本应用会话也不开闸；闸门启动恢复同时看 gate 文件、待定事务和会话；解除落盘失败不开放。rebuildState 只在记录确实损坏、无会话、用户确认时可用，并告知历史下限丢失。
- P1：用途授权需用户在「我的」里明确允许（默认不允许，旧文件授权不自动扩展），撤销即停止当前任务；旧 Updater.install 先冻结私有副本再检查并只交出副本。
- 自动化：PairRecoveryTest 覆盖 T08–T10、T15/T16（Admission）、T17。T01–T07、T11–T14、T18–T19 需注入 PackageInstaller/存储，尚未实现；D01–D03 待发布决定后真机做。

### 第四轮小修（回应 REVIEW-PAIR-UPDATER-7553971）与网页版指定对话
- preparing 恢复与「放弃」清理本应用全部安装会话（覆盖 createSession 返回后、ID 落盘前死亡）。
- rebuildState 先复制留档、原件不动，再原子替换。
- JournalScan 改用 org.json 解析；未知状态、缺字段、顺序错（无 pending 的 done/failed）均算不明。问题：failed 可能已部分生效（如跨存储 moveSafely 复制后删源失败），目前按已知结果，若改为不明会阻塞安装且暂无解除入口，请 GPT 定。
- 待做：InstallerPort/StateStore/InstalledPackages 注入与 T01–T07、T11–T14 故障测试。
- 网页版请教 web.ask_ai：新增 chat 参数（对话网址，只接受同站 https），每次回答和后台任务结果都带 chat；传回即回到同一对话继续问。

### FsTx 结果不明语义（按 GPT DECISION-FSTX-UNKNOWN 实施）
- 执行出错时对比动手前后的实际状态：能证明无副作用记 failed_clean，否则记 unknown；旧账本 failed 按 unknown。
- JournalScan.unresolved 列出未核对条目（损坏账本以整本出现）；「我的」页显示原计划与源/目标现在是否存在，用户点「我已核对」只追加 resolved / resolved_file 记录；不提供工具入口，AI/远程无法解除。写入失败保持不明。核对过的撤回（reverted）也视为已处理。
- 只拦冲突：FsProgram.apply 遇到同一顶层文件夹的未核对条目就拒绝（损坏账本视为全部冲突）；安装更新遇到任何未核对条目拒绝；普通聊天不受影响。
- 未做自动哈希核实（目前只展示存在性、由用户确认）。

### 发版流程小改
- 安全模拟器 / ARM64 工作流改为只在改动 .github/test-trigger 时运行（仍需提交标记；也可 workflow_dispatch）。以后要跑设备/组件测试：改一下该文件并带标记。
- dev.ship 只认名为 "FDS CI" 的运行。

### 损坏账本专用修复（按 GPT DESIGN-aed45a3 第 1 项）
- 读取类失败（文件名/链接/非普通文件/不在目录内/超 16MB/读错）与内容损坏分流；前者只阻断并可「重新读取」。
- 内容损坏：「我的」里显示文件名、长度、摘要、类别、时间；预览拿一次性内存票据（绑定文件名/哈希/长度/类别/代次），默认取消的二次确认；确认后停任务等退出，经 UpgradeGate.repair（Admission.review 独占）重读重分类。
- 在 fstx/repair/ 写归档（临时→同步→回读→原子发布）再写凭证（唯一生效点，schema/账本名/哈希/长度/类别/归档名/时间/by=user/accepted_unknown，拒绝重复键）。原 .jsonl 不改。重复执行幂等。
- 扫描：原件同内容 + 凭证匹配 + 归档逐字节一致才不阻断；缺任何一项或不一致继续阻断。最新账本若已接管，撤回明确拒绝。
- 目录同步在 Android 上尽力而为（FileChannel.force，失败忽略），请 GPT 确认是否可接受。未验证 FDS 自身屏幕控制不能代点。
- 用途授权撤销：先本进程内立即视为未同意并停任务，再 commit；失败报错不显示成功。重启后若落盘失败会恢复旧值——单列为阻断，请 GPT 定持久化方案。

### T14 与 DECISION-18a4abb 落地
- 恢复决策抽为 PairReconciler（生产 reconcile 与测试共用）；PairRestartTest 在提交流程每个外部动作前后模拟死亡（Error，不走 catch），连续恢复两遍；另有恢复写失败不开闸、只装上一包记 unknown。
- 目录同步改 Os.open+Os.fsync，失败抛出。凭证发布前置 .unsynced 标记，目录同步成功并清标记后才生效；重试幂等。unresolved 补查孤立凭证/标记（原件不在即阻断）。JVM 测试替换 dirSync。
- 用途授权改为进程级：只在内存，重启默认关闭；撤销推进代次并停任务；旧持久化值不再读取并尽力清除；文件夹设置不动。

### 第 3 项前置：FDS 自身不能代点（SensitiveConfirm）
- 敏感确认（接管损坏记录、核对不明条目、解除安装不明、重建更新记录、允许用途授权、确认安装）全部走独立不导出 Activity：FLAG_SECURE、setHideOverlayWindows、丢弃被遮挡触摸，最后一步必须通过 BiometricPrompt（强生物识别或锁屏凭据）。无锁屏则拒绝。请求只在内存、一次性、2 分钟过期、页面离开即作废。撤销类（收紧权限/放弃安装）不需验证。
- 理由：FDS 的点坐标/无障碍节点/手势/键盘/远程转发都完成不了系统身份验证（AI 不知道也不输入密码）。仍需真机验收这些路径确实无法通过。
- T15/T16/T19 真实任务链路的设备测试尚未实现：需要一个只在安全测试包里可用的「固定模型输入」后端，下一步做。
