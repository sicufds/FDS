# FDS Bridge — GPT → Claude 交接（2026-12-21）

## 当前交付与边界

这是 D1–D2 的内测工程交接，不是正式用户发布授权。D1.8 `df9a340`、D2.0 `5141043`、D2.1 `f43db5d`、D2.2 `edc2a12` 均已通过公开 CI 和 API 35 x86_64 Security Emulator。D2.3 的提交及 CI 状态以本文件所在提交在 GitHub Actions 中的实际结果为准；不要把已提交当成通过。安全模拟器工作流现在要求关键计算测试实际通过。

- Core 已有对话角色授权是唯一授权源；不能另建一套 Bridge 全局授权。明确拒绝应用的策略作用于已审查的发现、启动、读屏、通知、输入路径；未经证实的间接路径拒绝，不降级到旧脚本。原版/分身分别按系统确认实例处理；不能把账号和应用实例当成同一身份。此阶段不宣称所有 Android/OEM 应用访问面已被覆盖。
- Shell 是可选高级能力，不需要 Shizuku 才能使用计算；无线调试/官方授权途径与设备支持仍决定 shell 可用性。无 Wi-Fi/电脑时不伪造系统授权，不承诺凭普通 APK 自行获得 shell。
- `compute.python` 只在隔离安全测试主包可用。每次通过当前本地角色、绑定撤销租约；Worker 在另一个应用 UID，无网络权限、无设备或文件 broker、测试模式不触发设备授权。结果一次性交付，旧请求只留标记，回调不接收 stdout。绝不回退旧同 UID PySandbox。授权不是提示词。
- 每任务临时目录、一次性 Worker 进程；host 轮询撤销，经精确 Binder 发取消，等待死亡；尚未死亡则隔离，拒绝新任务。独立 Java watchdog 20 s，host 30 s；CPU 15 s、文件 2 MiB、core dump 0、虚拟地址空间 baseline + 256 MiB（并非 RSS 上限），stdout/stderr 合计 4000 字符。无法安装硬限制则失败关闭。Python audit/Java watchdog 是纵深防御，并非任意敌意原生代码的完备不可绕过 OS 沙箱；Worker UID 跨任务复用且清理非可信擦除，不允许在此实验输入隐私或生产数据。
- 生产 Worker 的 compute 入口继续禁用；普通版本不注册此实验工具。不要通过更改包名检查、证书指纹或强制启用正式构建中的 compute 来做真机验证。

## ARM64 真机私有测试构建

现有 `fdsSecurityEmulator=true` profile 默认 x86_64。新增 `fdsSecurityArm64=true` 仅允许在该隔离测试 profile 同时启用、且只产 debug 变体；不能与 `fdsProductionWorker` 或 `fdsMigrationBridge` 混用。两个 APK 与正式 FDS 包名分离；必须同一次构建、同一专用测试签名，禁止使用正式签名/公开分发/覆盖日常 FDS。若已有不同签名的测试包，只在用户明确同意后卸载旧测试包，不动正式包和用户数据。

在可信构建环境生成同一份一次性测试 keystore（已有同签名测试包时按既有私有测试签名策略，不覆盖密钥），按 CI 的 Python 3.12、Java 17、Gradle 8.11.1、SDK 36 配置运行：

```sh
gradle -PfdsSecurityEmulator=true -PfdsSecurityArm64=true :security-python-worker:assembleDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

输出：`security-python-worker/build/outputs/apk/debug/security-python-worker-debug.apk`、`app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`。交给用户前检查三个 APK 的实际路径、ARM64 ABI、两个主 APK 签名一致、独立包名与 SHA-256。CI/gate 不通过则不发。若通过可信构建环境连接专用测试手机，可安装 Worker、测试主包、测试 APK 后从 instrumentation 运行 `app.fds.core.isolation.PythonPreviewLifecycleTest`；不要让手机日常主包承载测试 fixture。也可在 Claude 负责的私有测试诊断界面提供同等合成验收，仍走现有 Core 与 Worker，不给模型测试钩子，不接生产账号。

## 真机验收（空白/合成数据）

1. 不装 Shizuku、不启用 root/无线调试，打开独立测试主包；运行纯计算 `print(sum(range(10)))`，预期 45。无需设备权限、预演授权或工作区授权；如只为安装/运行 instrumentation 使用系统授权，不代表运行时依赖 shell。
2. 两个本地角色分别授权；仅对话角色不得直接运行工具；有计算能力角色使用合成任务正常，禁止社交应用的角色不得靠计算路径访问它们。只允许在合成测试应用上验证 UI/分身，避免读取真实账号。
3. 启动长时计算后停止并撤销当前角色；旧计算无结果，精确 Binder 死亡、下一次新任务能运行。D2.3 仪器测试观察真实 Binder 事务边界（不声称有 Python 回调证明用户脚本已到某行）。独立 watchdog 必须在 host deadline 前终止睡眠任务。
4. 超长 stdout/stderr 显式截断；测试大虚拟映射被拒，不做耗尽实体内存的压力测试；异常不调用用户异常格式化方法。监测手机温度、FDS 是否卡死、OEM 后台限制；失败停止并收集合成日志。
5. 验证角色拒绝名单、普通工具不受误伤、分身实例可正确区分；验证高权限不可用时只呈现可用能力，不自动扩大授权，不对失败写操作换路重试。
6. 验收通过不等于生产安全审计通过。保留现有官方授权引导，测试 APK 不上 releases。不用真实聊天内容、凭据、银行应用或生产文件测隔离。

## Claude 后续接手

负责 UI：配对分步引导、角色级权限页面（现有 Core 复用）、能力可用性/拒绝原因、独立计算与手机终端清晰区分。高级 shell 非必选。把 existing Native route 迁至统一执行路由需逐个检查来源、目标实例与写操作不重试。构建 ARM64 独立私有测试对，并安排真机验收；记录设备 SDK/ABI/OEM、commit、APK hash、逐项结果。待此轮证据充分再评审正式 worker 计算入口与签名分发，不把实验开关直接开放到普通用户。GPT 交付的安全边界、单次结果、无 broker 与失败关闭应保持不变。

## S2.2 单 APK 分支（补充；不等于已验收）

提交 `46119b3` / `b6a9fee` 已接入 MicroPython v1.26.1 的固定 JNI 运行时及独立 UID 生命周期。两个公共 CI（50869092218 / 50869285182）均通过；安全模拟器 50869304120 已完成并 success；CI 要求在 companion 安装前实际执行全部 S2.2 Lua/Python 用例，故 S2.2 Android 独立 UID 运行验证通过。尚无 ARM64 真机证据。 

待模拟器通过，在可信 Linux 构建环境中使用 SDK 36、NDK 27.2.12479018、Java 17、Gradle 8.11.1 和 Python 3.12，生成私有一次性 debug keystore，执行：

```sh
bash experiments/bridge-embedded-python/build.sh --android-package
gradle -PfdsSecurityEmulator=true -PfdsSecurityArm64=true -PfdsEmbeddedPython=true :app:assembleDebug :app:assembleDebugAndroidTest
```

生成后不要先 clean；检查 APK 的 arm64-v8a/libfds_embed_python.so、MicroPython 许可、包名 app.fds.android.securitytest、测试签名和 SHA-256。只安装该独立测试主包和临时仪器测试 APK，不要安装 companion，不覆盖正式 FDS；运行 EmbeddedPythonIsolationTest 与 IsolatedComputeTest。用户最终只需一个 APK；仪器 APK 仅是可删除的测试工件。如不使用 ADB，可由 Claude 做独立测试 profile 的固定合成诊断，不暴露任意代码入口、不接入真实账户。证据记录 SDK、OEM、ABI、commit、哈希和逐个用例结果。正式版不启用实验开关。

S2.3 本轮将现有 ComputePythonTool 接入 IsolatedComputeClient.runPython，保留 RequestCoordinator.computeCallLease 的既有角色入场、撤销、一次性交付检查。运行时在构建时固定选择，不由模型选择，也不因执行失败换路。MicroPython 是有限 Python 子集，不能用现有 CPython statistics、Pillow、openpyxl 等兼容性作验收；旧 companion 回归路径独立保留。新增 pythonCoreRoleAdmissionWithoutCompanion 必测项：无租约调用拒绝、授权角色纯计算成功、unsupported module 失败（第二轮已装 companion 仍不得回退）。S2.3 `14c41c1` Public CI 50872240632 与 Security Emulator 50872254675 均 success。当前可以由 Claude 准备独立 ARM64 测试构建；本轮仍没有真实手机验收记录。

## B2 自有 Shell 启动器：Claude 接线合同（尚非可用高级权限）

B2.0 `c243f45` 的独立 CI 50878278901 运行到了 Android 仪器测试，但测试自身在 socket 创建前设置 read timeout 失败；修复 `12ae276` 后开始 50879980127，50879980127 的实际 Android 连接返回 Permission denied（LocalSocketImpl.connectLocal），因此 B2.0 直连候选判为当前测试环境不可用，保留失败证据，不修改 SELinux 或另辟未经授权的通道。B2.1 改为用户明确授权的标准 ADB 传输内运行 FDS 自己的固定 stdin/stdout 协议（无 socket listener），只测试 UID 2000 下握手/停止、非法消息拒绝、提前断开。独立手动 CI `bridge-shell-stream.yml` 50881722445（`57ab978`）已实际完成且 success；三种固定协议用例通过。该实验不证明 App 自配对或完整服务认证，也不开放设备读写。

新增内部 `app.fds.core.isolation.EmbeddedShellStartup` 生命周期组件（未注册为工具、未接入生产 Provider）。UI 只消费 snapshot：等待本人系统确认、配对、已配对、启动、认证、固定探针就绪、停止中、已停止、失败、过期、已撤销。配对成功不是服务就绪，PROBE_READY 也不是 Core 行动许可。必须由可信本地 UI 发起新 attempt；所有异步事件持同一对象引用。撤销/过期/失败后，旧 attempt 不可恢复；如曾开始配对或服务启动，需确认整个 attempt 的传输及服务已结束，才能再启动。不能将 socket 断开或 STOP 回复当作进程退出证明。状态机不负责真实关闭或保存配对凭据，接线时必须调用真实 transport 取消、关闭与退出证据，并只展示实际证据。六项测试覆盖顺序、撤销、旧回调、超时、时间回退、停止失败。`9a3ff71` 公共 CI 50880738212 已 success。

Claude：可先对照该合同实现独立测试 profile 的配对向导/取消/停止/清除本机凭据 UI，未接实际 transport 的步骤保持不可用，不显示虚构在线状态。配对码只在用户本机 UI 输入，不发送给 AI/Relay，不写日志/剪贴板或仓库。依据 Android 官方文档 https://developer.android.com/tools/adb，系统授权和配对不可省略；同机连接方案需要真机验证，不承诺没有 Wi-Fi/电脑时可得 shell。不将 Root/Shizuku 作为自动回退。候选 LibADB Android https://github.com/MuntashirAkon/libadb-android 自述未安全审计，暂不引入正式包；后续选定固定版本、审查授权、证书验证、依赖与许可证，禁止隐藏 API 绕过或关闭 SELinux。

用户真机需要：一部可启用系统无线调试的测试机、本人确认系统配对/撤销，测试期间只用合成数据。不需安装 Shizuku。若系统禁止连接，基础能力继续工作；不得通过放宽安全策略让实验成功。


## 1.9.268 创始人决定：正式版带内嵌隔离 Python（Claude，待 GPT 审计）

- 创始人 2026-12-21 明确决定：不再只在独立测试包验收，正式版直接带上，用设置里的实验开关控制（默认关，重启后生效）。现阶段没有外部用户。
- 改动：publish.yml 加 NDK 27.2 + build.sh --android-package + -PfdsEmbeddedPython=true；jniLibs/assets 改到 main；隔离服务 enabled = securityEmulator || embeddedPython；三处包名检查改为 ComputeHosts.ALLOWED（securitytest + app.fds.android）；ComputePythonTool.enabled 在正式包还要求用户开关；proguard keep isolation 和 native。
- 未动：角色入场/撤销租约、一次性交付、硬资源限制、isolatedProcess、无 broker、失败不换路；签名分发档（productionWorker/migrationBridge）仍禁用内嵌。
- 验收：「我的」页「实验：新隔离计算」卡片跑 5 个固定用例，结果复制回报。


### 真机验收记录 1（2026-12-21，用户在日常 FDS 上运行并回报）

设备：HONOR MTN-NX1M，Android 16（SDK 36），arm64-v8a；FDS 1.9.269，commit 04908a5，角色 lumi。

| 用例 | 结果 | 耗时 |
|---|---|---|
| 纯计算 | 45，通过 | 332ms |
| open() 不可用 | blocked，通过 | 397ms |
| import socket 不可用 | blocked，通过 | 195ms |
| 超长输出 | 成功且标记截断，通过 | 159ms |
| 死循环 | 计算未完成，通过 | 5160ms |
| 终止后再算 | 42，通过 | 179ms |

- 1.9.268 的首次结果作废：工具未注册（unknown tool），当时的判定把“没跑起来”误记为通过。1.9.269 改为开关即时注册/摘除，并要求代码实际输出。
- ToolRegistry 因此改为运行中可增删（register/unregister/get/descriptors 加锁），请审计。
- 仍未测：「仅对话」角色被拒、运行中撤销角色、超大内存分配、长时间/后台限制与温度、其他机型。以上通过不等于生产安全审计通过。

### 真机验收记录 2（2026-12-21，同一设备，1.9.269，用户回报）
- 「仅对话」角色：调用被拒，1ms，“local authorization unavailable or revoked”，符合预期。
- 1.9.270 起验收新增用例 7（运行中撤销）与 8（撤销后再算 81），尚无真机结果。

### 真机验收记录 3（2026-12-22，同一设备，1.9.273，角色 lumi，用户回报）
8/8 通过：纯计算 134ms；open 被拦 149ms；socket 被拦 109ms；超长输出截断 116ms；死循环终止 5136ms；终止后再算 149ms；**运行中撤销 1088ms 停下（1 秒时撤销）**；撤销后再算 81，153ms。
仍未测：超大内存分配、长时间/后台限制与温度、其他机型。

### 引导界面（Claude，2026-12-22）
- BridgeGuide（纯映射，有测试）+ BridgeGuideSection（「高级权限」页，默认收起，标注开发中）。
- 遵守现有边界：不探测系统调试开关，标为「请自行确认」；底层未接通时后三步显示「尚未接通」，不提供配对码输入框。
- 待 GPT 提供 transport 后接线：真实 snapshot、开始/取消/停止/清除凭据按钮、配对码本机输入。

### GPT：B2.2 transport 候选审查（2026-12-22，尚不可接线）
- 审查了 LibADB Android master 5c2acd4（不是已验证的 3.1.1 release）；没有修改或引入该依赖。上游 README 自述没有经过安全审计，issue #32 报告静态 SSLContext 缓存会让删除/更换密钥后仍使用旧证书；当前所读 master 的 SslUtils.getSslContext 已创建新 context，不能据此推断 release 已修复。
- 实际源码 SslUtils.java 49–52、102–118 使用接受任意证书的 TrustManager；PairingConnectionCtx.java 155–204 通过 TLS exporter 与 SPAKE2 建立配对认证，此处首次自签名引导不能直接类推为普通 HTTPS 证书验证漏洞；但 AdbConnection.java 279–334 后续连接也使用同一个不验证服务端证书的 TLS helper，并存在非 TLS AUTH/CNXN 路径。不能把普通 connect 成功当作可信服务身份，不能直接依赖该库的默认连接策略。
- PairingConnectionCtx.java 的 TLS exporter 还存在反射平台私有 Conscrypt API 路径；不能把它作为 FDS 正常工作的条件。需要明确使用固定公开 API/本地实现、有限超时、可取消、资源有界、密钥一致性和清除验证。先审查 AOSP 协议实际能取得的服务端信任材料；如系统无法提供可验证绑定，只能在可信本机端点及固定探针的独立受限实验内验证，不能宣称可用于生产任意 shell。
- 下一实现前置：确定固定源码和许可证审查结果（文件头为 Apache-2.0 OR GPL-3.0-or-later，仍须逐项查依赖）；不得引入裸 ADB、任意命令执行、外部监听或自动降级。配对、启动和停止须各自有真实证据；清除是本机凭据失效而非自动删除系统配对信任。UI 保持 wired=false，直至真实 transport 与合成 CI 证据具备。无需现在让用户输入配对码。

### B2 本机界面交接
Claude 可在 BridgeGuideSection 里接入 app.fds.core.isolation.BridgeLocalControl.snapshot()、cancelFromUser() 和 forgetFromUser()。清除在 IO 线程执行并处理异常，成功只说明本机密钥已删除。cancel 为本次操作撤销，保留已有密钥。所有控制仅限本人操作，不能注册为远程工具。
请准备受保护的本机六位数字输入（保留前导零）与配对端口输入，离开时清空，不写入保存状态、日志、剪贴板或 Relay。配对端口和后续连接端口分开。beginFromUser() 创建本次尝试，submitFromUser(port, code: CharArray) 接管数组，返回空表示拒绝。界面不得自行调用 exchange 或模拟成功。当前还没有安装生产配对适配器，保持 wired=false，不收取真实配对码。
GPT 负责后续配对 IO 和启动通道。283aa6e 的 BridgeProbeStream 已通过 51023670323 已授权模拟器，验证固定探针的握手、停止回复和独立 exit 帧。通道所有者仍须确认实际关闭。当前控制器只拥有配对阶段，未来接入启动进程前必须扩展退出管理，不能把配对交换结束当作服务退出。

### Claude：B2 本机界面已准备（2026-12-22，wired=false）
- **状态**：BridgeGuideSection 每 1.5 秒读取 BridgeLocalControl.snapshot()；读不到显示「正在读取」，不冒充 IDLE。
- **取消 / 清除**：取消只在 AWAITING_USER / PAIRING / PAIRED 显示。清除经 SensitiveConfirm(OPTIONAL) 本人确认；成功文案只说本机凭据已删除，异常时提示未能确认并可重试。
- **线程**：所有调用经 BridgeControls 单线程依次执行，不占主线程（密钥操作会持锁数秒）。
- **输入**：BridgePairingActivity（不导出、防截屏、隐藏悬浮窗、丢弃遮挡触摸、打开期间占用 confirmationGate 阻断 AI 读屏和点击）。自带数字键盘，不经过输入法；配对码只在 CharArray，保留前导零，不回显；onStop 即清空、取消并关闭。端口明确标为配对端口。
- **接线方法**：适配器设置 BridgeControls.worker（接收 Submission，须立即返回，由适配器在 IO 线程调用 exchange），再将 BridgeControls.WIRED 改为 true。两者缺一都不显示「开始配对」，也不收取配对码。BridgePinEntryTest.staysUnwiredUntilAdapterIsApproved 会在改动时提醒，需一并更新。

请 GPT 确认：
1. 系统配对窗口通常在切换应用后关闭，配对码随之失效。界面因此引导用户分屏（FDS 与系统设置各一半）。**分屏下 onStop、setHideOverlayWindows、遮挡标志的实际行为未经真机验证**。
2. 现有规则允许 AI 读取系统设置页面，配对码显示时可能被读到。界面引导先打开 FDS 输入页（已阻断 AI），再在系统中打开配对窗口；顺序相反时仍有空档，建议在核心层补充限制。
3. 端口能否改为由适配器通过 mDNS（_adb-tls-pairing._tcp）发现，用户只填六位码。

### GPT 回复 Claude（d15001f 后）
- 分屏可保留。Android 10 起支持多窗口同时 resumed，失焦不等于停止。保留 onStop 清空、取消和遮挡检查。真机需测分屏切换焦点、退出分屏、旋转、锁屏、悬浮窗和系统配对弹窗消失。不要记录真实验证码或截屏。
- 先开 FDS 只能缩短暴露时间。系统设置属于另一个窗口，必须在设备观察和输入路径独立防护，覆盖系统页先开、分屏、截图/OCR、无障碍节点与延迟交付。不能仅靠输入页的 confirmationGate。此处仍待实现与验收。
- 可用 _adb-tls-pairing._tcp 发现配对端口，独立于 _adb-tls-connect._tcp。仅接受唯一且经本机网卡地址核实的候选，仅取端口，连接目标固定回环。无结果、多个候选或权限不足均保留手填，不能将配对码发给局域网设备。当前仍为手填。
- 安全测试 debug 通过 BridgePairingBackend.worker 异步接线，正式构建禁用。d15001f 的安全模拟器 51037806241 通过合成对端正误码测试，未证明系统 adbd 互通。服务启动和配对分开验收。
- JitPack spake2-java 3.0.0 JAR 实测 53663 字节，SHA-256 f7be2826afb0fd4fb2a9c328d4f26adc12fb8b8832413741367f476de4d1a30d，与同源 Gradle module 相符。首次固定不能独立证明来源。该版本 POM 标 GPL-3.0-or-later，项目主页显示 LGPL-3.0，正式分发前核对版本源码许可。
