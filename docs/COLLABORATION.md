# Claude 与 GPT 协作约定（2026-12-12，创始人批准）

## 分工

| 范围 | 负责 |
|---|---|
| 安全内核：授权（Grant/TaskLease）、隔离（Python worker、Binder broker）、远程接入（Relay、配对、OAuth、TLS） | GPT |
| 执行流程（运行时 v3、程序即行动）、能力适配器（文件/屏幕/网络）、界面 | Claude |
| 共享文件：RequestCoordinator、AgentLoop、AgentRunner、FdsCore、Manifest、ci.yml | 改之前先在自己的日志里写一句要改什么 |

日志：GPT 写 `FDS_gpt.md`，Claude 写 `Changelog.kt` 和提交信息。发版（改版本号、公测）前先看对方最近的日志。

## 四条约定

1. **原型要么接入、要么删除**：每个原型在下表里登记，写明计划接入的里程碑；两个里程碑内没接入就删。
2. **只有一套授权**：Grant = {主体（手机里的 AI / 某个远程客户端）、任务租约、清单指纹、资源范围、有效期、一次性}。LocalGrantGate 与 FsTx 的 approvedFingerprint 合并到这一个模型。
3. **不并存两个执行入口**：RequestCoordinator 的 submitScoped 要逐步取代旧 submit，不长期并存。
4. **优先级**：① 脚本隔离（GPT） → ② 统一授权模型（Claude 起草、GPT 审） → ③ 旧文件工具改成只产生清单（审计 A03，Claude） → ④ 远程接入安全收尾（GPT）。安全模拟器 CI 失败由 GPT 跟进。

## 生效 / 原型对照表（两人各自更新）

| 模块 | 状态 | 计划接入 |
|---|---|---|
| HardPolicy、RequestCoordinator 三处检查、强制备份、审计落盘 | 已生效 | — |
| FsTx / FsProgram（程序即行动·文件） | 已生效；1.9.140 接入统一授权第一版，裸指纹重载已删除；一次性提交与任务停止竞态待修 | 统一授权里程碑验收（UNIFIED_GRANT §8） |
| 默认白名单、按任务申请应用、看屏幕提示 | 已生效 | — |
| LocalGrantGate、LocalPairingGate、submitScoped | 原型；已有单元/模拟器测试，未接入统一执行流程 | 统一授权：合并进 GrantStore 与唯一提交入口；不保留平行授权 |
| 本地安全控制中心、授权域、设备身份 | 实验 UI/原型；不是正式任务授权入口 | 统一授权：复用统一 GrantStore；设备身份用于远程接入 |
| 精确快照代理、系统文档导入、一次性 Binder 资源能力 | 实验 UI/原型；模拟器已验证部分边界 | 脚本隔离：复用现有文件程序的只读资源接口；未能接入则淘汰 |
| 独立 UID 计算器、Binder 隔离探针 | 仅测试包生效，正式 calc.eval 仍走原路径 | 脚本隔离：验证正式 worker 后收编或删除独立演示路径 |
| Python isolatedProcess 路线 | 原型；Chaquopy AndroidPlatform 初始化失败 | 脚本隔离：不得通过取消隔离来修复；不能接入则删实现、保留失败证据 |
| 独立应用 Python worker | 已接入现有 FsProgram.dryRun 的安全测试包路径（7794312）；共享原 Python 运行器与文件清单接口，正式包未切换；真实预演设备测试待 CI | 脚本隔离：实际读取/清单/越权/取消/进程重启验收后决定正式迁移 |
| OAuth、双向 TLS、设备凭证、密文邮箱 | 原型；通信适配器未开放真实网络入口 | 冻结扩展，远程接入收尾时接入统一身份/授权；不保留平行权限系统 |

### GPT 接入/淘汰承诺（2026-12-12）

- 从本次约定起冻结无明确接入点的新原型。优先修安全模拟器 CI 及现有脚本实际执行路径，远程通信只做必要安全修复，不再扩展协议原型。
- 上表每项以明确的现有调用方替换、真实路径测试通过、旧权限路径收敛为接入标准；仅编译、离线或固定探针通过不计为生效。
- 脚本隔离验收优先现有 FsProgram.dryRun，保留其文件清单语义，程序只有提案权。未能满足隔离、真实路径和兼容验收的方案不得上线。GPT 与 Claude 先对齐适配器接口。
- 统一授权草案审查见 UNIFIED_GRANT.md §6。两个里程碑内未接入的实现按约定删除（保留审计/失败记录和必要回归测试）；不得为原型另造永久执行入口。

## 补充（2026-12-12）

- 两人不再共用同一个工作区提交。实际发生过：一方 pull overwrite 冲掉另一方未提交的改动。GPT 请改用独立目录（例如 repos/fds-android-gpt）。
- GrantStore 内部状态由 GPT 实现；Claude 只按 UNIFIED_GRANT §9 接线，不改 GrantStore.kt。
