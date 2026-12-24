# FDS 脚本执行隔离迁移

**2026-12-24 现状（1.9.302）**：JavaScript、Lua 和普通 Python 都在隔离进程里运行。JavaScript 用 androidx.javascriptengine（系统 WebView 的隔离进程，见 JsBox.kt），与插件共用一条连接、各用各的环境；Lua 用 LuaBoxService（isolatedProcess，每次运行一个新进程）。测试见 CodeIsolationDeviceTest、PythonIsolationDeviceTest。

Python 用 Pyodide（CPython 的 WebAssembly 版），放进 JavaScript 用的同一个隔离进程：

- 打包时由 tools/pywasm/prepare.py 按写死的版本和校验值下载，改掉用不了的几处，放进 assets/py。换版本时一起改校验值；写法变了会直接报错，不会悄悄用错。
- 工作区的文件：先给全部文件的清单，内容只给猜得到会用的。代码打开了没给的文件，就记下来，补上以后从头重跑。隔离环境里的运行没有任何外部效果，所以重跑是安全的。
- 改动：跑完才列出来，由 PyTree 检查、备份、写回。
- 启动：第一次用过以后，在后台把启动好的内存和编译好的库存到 files/pybox，每个版本做一次。电脑上启动从 2 秒降到 0.4 秒。快照不能超过 30 MB。
- 只有一条线：threading 和线程池改成当场跑完。

手机脚本（code.phone）和文件程序（FsProgram）从 1.9.305 起也在这里（PyBox.runLive）：Python 用 WebAssembly 的 JSPI 停在原地等宿主回答。它们不能重跑（调用过的工具已经生效），所以文件在打开时才现拿；ws.import、ws.export 前后把两边的工作区对齐。每次工具调用仍由原来的回调处理，权限不变。WebView 没有 JSPI（137 以下）时，在脚本开始之前改用旧的 PySandboxService。贴图工具（fds_tex）是普通 Python 的库，1.9.302 起已经隔离。下文是此前的记录。

## 当前实际边界

- PySandboxService 运行在 :py 进程，但 manifest 未声明 isolatedProcess；仍与宿主共享 UID。
- PySandbox.kt 的 MSG_RUN 接受工作区路径、脚本入口和 bridge 开关。ScriptBridge 接受 tool + args 字符串，宿主回调调用对应处理器。现有 Python 审计钩子与调用确认属于纵深防御，不是 OS 权限隔离。
- CodeWorkspaceTools.kt / CodeExecTool：普通工作区 Python。
- PhoneScriptTool.kt / AgentLoop.kt：手机脚本通过 ScriptCapable 执行，子调用进入现有工具路径；screen.* 前缀及额外工具集合不是独立资源授权。
- core/kernel/fs/FsProgram.kt：文件程序预演使用临时工作区，宿主支持受 FsGuard / FsTx 限制的文件系统回调，不能直接把原有路径接口迁入零信任 worker。
- TexTools.kt、WorkExam.kt：同样使用旧 PySandbox，迁移必须验证功能兼容。
- 旧路径保留，不声称已实现零信任。

## 本轮运行时验收

独立测试 APK 中启用 IsolatedPythonProbeService，non-exported、isolatedProcess=true，固定无参数 Binder 操作。检查调用 UID、同步事务、接口、无 FD、无额外数据；检查自身 UID、网络权限和宿主 canary 访问。仅尝试使用 Chaquopy AndroidPlatform 启动 Python，运行 APK 内固定 fds_isolated_probe.digest_hex("010203")，验证正确摘要。无外来代码、workspace、ScriptBridge、路径或任意工具调用，不在生产包启用。

若 Python 无法启动，设备测试必须失败并记录固定诊断状态。不得通过给予宿主私有目录访问、复用宿主 UID、恢复无限制 bridge 或关闭测试换取通过。测试只验证运行时兼容性与已检查的 OS 权限；不证明任意 Python 代码安全。

## 下一阶段验收门槛

1. 运行时：先在隔离 UID 下证明初始化、导入固定模块和计算。若现有运行时依赖宿主目录，研究独立运行时打包方案；不要直接迁移旧脚本。
2. 数据：只给每个任务必要的签名资源，优先使用 LocalSnapshotBroker 与一次性资源能力；不传宿主路径、通用文件句柄或全局权限。
3. 调用：固定能力协议，实际调用校验本地授权链、资源 ID、期限、请求序号、任务归属；取消与死亡关闭能力。不得接受脚本自报 UID 或从字符串名称推导权限。
4. 生命周期：限制任务并发、输入输出和等待期限；真实 worker 退出与迟到调用需单独测试。等待超时不是执行停止。具有副作用的请求不得因未知结果自动重试。
5. 迁移：先纯计算，再只读资源处理，最后有副作用的设备/文件操作。每个模块有独立测试、取消路径、失败关闭及回滚；生产开关待实际验收。
6. 验证：模拟器报告、实体设备测试和架构说明分别记录证据。FDS 宿主同 UID 代码、Android OS、签名更新及明确的可信 Broker 仍是信任边界，不能宣称完全无信任根。

## 2026-12-12：原运行时失败与独立应用备选方案

1e0c0e6 / 48968405261 实测28项中27通过、1失败：pythonRuntimeMustExecuteUnderIsolatedUidWithoutHostPermissions 已通过UID、INTERNET和canary断言，固定计算返回 START_OR_EXECUTION_FAILED；原logcat未包含具体启动异常，不能确定根因。Chaquopy 17.2.0 运行时存在依赖应用私有目录的资源初始化，可能与isolatedProcess不具备可写应用私有目录冲突，待分阶段诊断。原探针增加PLATFORM/START/IMPORT/EXECUTE及有限异常类型，严格RUNTIME_OK门槛保留。

备选方案为独立应用UID（不是isolatedProcess）：security-python-worker Gradle模块只在fdsSecurityEmulator=true时包含，独立包app.fds.android.pythonworker、独立数据目录、无shared UID、源码manifest无uses-permission、无Activity/Provider，使用公开测试签名及signature权限保护唯一导出固定探针服务。只允许精确宿主测试包UID、同签名且UID下包集合精确匹配；清除Binder调用身份后检查自己的权限/宿主canary/自己的临时文件，并启动Chaquopy执行APK内固定合成摘要。宿主仅安全测试debug源集申请探针权限和可见性；模拟器CI先构建安装worker，再运行全量原有测试，不安装用户设备、不打包正式APK、不上传worker APK。新增跨应用实际Binder验收，检查安装UID/签名/网络权限、私有数据隔离、运行时存储及固定计算，并拒绝额外参数。

此备选只验证Python能否在不继承宿主权限的独立应用UID内运行；独立应用有自己的持久数据、可能通过系统IPC等间接使用资源，不具有isolatedProcess的临时UID与同等SELinux限制。公开测试签名不可用于生产。无用户脚本、无通用桥、无真实资源交付；生产需单独设计签名/安装信任、生命周期、任务与存储隔离、网络/IPC威胁及授权代理。若备选成功而原测试仍失败，整体严格设备验收仍红，不能宣称完全隔离通过。

参考：https://chaquo.com/chaquopy/doc/current/android.html 、https://chaquo.com/chaquopy/doc/current/faq.html 。

## 独立应用运行时的实际验收及授权数据处理
ced5cb3/48969866830 实测29项28通过1失败；isolatedProcess Python在AndroidPlatform构造阶段 PLATFORM_FAILED_RUNTIME，未定位更精确原因；独立应用UID测试 separatePackageRuntimeWorksWithoutHostDataOrNetworkPermission 实际通过。保留原严格测试，不将备选结果等同isolatedProcess。
新增 SeparatePythonSnapshotJob，仅securitytest包，从本地owner接一份固定签名snapshot.read请求，复制proof、检查独立worker准确包/UID/签名/无shared UID/无requested permissions/无INTERNET，明确绑定固定组件，先验签消费序号，再交付最多16KiB授权快照字节，交付前和结果返回前复查授权及资源。worker固定DIGEST_BYTES IPC校验宿主准确UID、签名、包集合、同步事务、FD与长度，只执行APK内固定SHA256函数，返回摘要；不提供私钥、proof、路径、脚本源码或callback。宿主单任务等待10秒、绑定5秒、无重试，无底层硬取消；撤销与IPC交付存在窗口，worker持有独立持久目录并可能保留已交付数据。当前只在合成数据设备测试中调用；不能把授权读取自动解释成向任意独立应用导出真实数据。正式迁移需用户明确授权执行目的/接收方、私有签名或独立固定公钥pin与可验证更新、进程/任务状态清理、限制间接IPC与持久数据，并审计全部合并Manifest。现有app/debug.keystore是公开测试签名，绝不用于新生产worker信任。
新增2项设备测试（共31），验证实际跨UID Python签名范围计算与重放/错误资源/坏签名/撤销/移除/关闭；固定Python函数9项离线检查通过，待CI。

## 用途隔离：读取与跨应用摘要
211aeb7设备30/31，新增跨应用数据测试均通过，唯一已知失败仍是isolatedProcess的AndroidPlatform构造。新权限snapshot.digest.python-test绑定固定实验接收方及摘要操作，独立资源集合pythonDigestIds，原snapshot.read不能用于交付Python应用；两者分别签名、审核与委派，FDS-PAIRING-v5绑定两类集合。即使同时授予两种工具，也不能交换资源用途。控制中心明确接收方及已交付内容不可召回，复核资源存在。新回归测试待CI，仍无任意脚本、真实Agent或MCP入口。
