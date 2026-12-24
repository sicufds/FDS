# GPT 研发协作日志

## 2026-12-21 · Bridge D1.3
共享文件登记：修改 RequestCoordinator 的结果缓存绑定，防止其他对话角色或无角色调用复用已完成请求的数据；仅缓存安全边界，不改变授权模式、设备执行器或 UI。新增 ConversationRolePolicyTest 回归测试。Claude 的执行流程和界面不改。

## 2026-12-21 · Bridge D1.4
共享文件登记：在 RequestCoordinator 的本地角色 RoleAdmission 以及 Principals 中接入显式应用拒绝名单，先覆盖 device.open_app（同包原版/分身）。不改允许名单信任语义、审批 UI、远程权限或执行器；新增 Coordinator 实际入场拒绝测试。追加范围：复用已存在的 ScopedResourceContext/ReadScreenTool 单窗口包名过滤，覆盖存在应用拒绝项的本地角色的 screen.read；不返回共享元素快照。其他读屏/截图/点击与间接访问尚未覆盖。

## 2026-12-21 · Bridge D1.5
共享文件登记：RequestCoordinator 中将存在明确应用拒绝项的本地角色接入通知、结构化元素读取既有 scope；暂拒绝无法证明来源或未经审查的屏幕、剪贴板读取及社交收件箱路径。NotificationTools 在读取 extras 前过滤系统包名、返回前复核。普通角色及远程授权语义不改。

## 2026-12-21 · Bridge D1.6
共享文件登记：RequestCoordinator 本地角色接入受限 screen.tap；只允许真实前台窗口绑定的唯一文字节点，拒绝共享快照编号、坐标、自动滚动和重试。不改授权存储或审批界面。

## 2026-12-21 · Bridge D1.7
共享文件登记：RequestCoordinator 接入受限 screen.type_text；复用 D1.6 窗口安全检查，入场记录系统实际焦点节点，执行时核验仍是原节点。仅一次 ACTION_SET_TEXT，拒绝密码框、自动选框、剪贴板和手势回退。原授权模式、界面不改。

## 2026-12-21 · Bridge D1.8
共享文件登记：Principals、RequestCoordinator、AgentLoop 接入受限角色的间接应用路径限制；旧同 UID 脚本、V3 程序预演和未验证的委派/系统跳转暂拒绝。复用作用域过滤应用发现；device.open_link 对明确授权且唯一解析的组件执行一次显式启动，不改普通角色直达体验。

## 2026-12-21 · Bridge D2.0
共享文件登记：FdsCore/RequestCoordinator 接入仅安全模拟器 profile 的 compute.python，单次本地角色入场证明 + 可跨控制线程检查的撤销租约；只传代码和结果，不授权设备、工作区/文件 broker，不回退旧 PySandbox。不改变正式 Worker/发布 profile；添加单测和真 Worker 的集成测试。

## 2026-12-21 · Bridge D2.1
共享文件登记：RequestCoordinator 的 compute.python 结果改成一次性交付，完成缓存仅保留终结标记；返回前复核角色及停止代数，观察回调不接收计算输出。新增回归测试；普通工具、正式 Worker 与 UI 不改。

## 2026-12-21 · Bridge D2.2
共享文件登记：共享 Python runner 仅 compute 分支增加内核虚拟地址空间增量硬限制、非 seek 输出缓冲以及显式截断标记，错误摘要不调用用户异常格式化方法；ComputePythonTool 传播标记。选择 256 MiB 地址空间增长预算（不是 RSS），无法设置即拒绝执行；真 Worker 仪器测试验证。旧 runner/正式 profile/UI 不改。

## 2026-12-21 · Bridge D2.3 / 交接
共享文件登记：SeparatePythonFilePreview 增加仅测试 profile 的可信宿主事务观察入口（不修改 IPC 协议、不传给 Python、不提供设备 broker），真 Worker 集成测试针对途中撤销、精确 Binder 死亡、后续请求与独立看门狗。正式 Worker/UI 不改。补充 settings/app/worker Gradle 仅现有隔离测试 profile 的 ARM64 debug 选项（fdsSecurityArm64，禁止和正式 profile 混用），CI 明确要求关键真 Worker 测试实际通过。交接见 docs/FDS_BRIDGE_HANDOFF.md。

## 2026-12-21 · Bridge S1 / 单 APK 实验
共享文件登记：新建 IsolatedComputeService/Client，复用 Android 原生隔离 UID 与已内置 LuaJ（仅合成测试，非 Python 完整兼容或正式工具）。Manifest 仅安全测试 profile 启用、不导出；真实设备测试先在未安装独立 Worker 时运行。保留双包基准及正式权限安全检查；不改 Claude 的配对 UI/执行路由。

## 2026-12-21 · Bridge S2.1 / 嵌入式 Python 运行时
S1 866a28f 公共 CI 与安全模拟器均通过。S2.1 独立实验目录和单独 CI：固定 MicroPython v1.26.1 完整 commit，构建最小 embed port、2 MiB VM heap、4000 字节输出、不依赖 Android 系统服务。先验收宿主固定合成脚本与 x86_64/ARM64 Android native 链接，未接 APK/正式工具，不改权限路由。

## 2026-12-21 · Bridge S2.2 / 单 APK Python 接线
S2.1 f0d7c41 公共 CI 与原生运行时工作流均通过。改 IsolatedComputeService/Client、app Gradle 与安全模拟器工作流；嵌入式 Python 仅额外显式 opt-in 的隔离 debug APK，固定 JNI 字节协议、构建时打包 native 与 MIT license；新测试在无 companion 时验收 UID/文件网络拒绝、堆、输出、异常、撤销、看门狗、下一任务。正式包/角色授权/Claude UI 不改，不回退旧解释器。

## 2026-12-21 · Bridge S2.3 / B2.0
S2.2 `b6a9fee` 与 S2.3 `14c41c1` 的公共 CI、安全模拟器均通过；后者验证 Core 入场和无 companion 的真实运行。ARM64 真机尚未验收。
B2.0 自有 Shell 服务启动路径独立实验：仅 disposable emulator 下由已授权 CI ADB 以 UID 2000 启动有界 native probe，双方核对 OS socket peer UID；协议只有固定 HELLO/STOP，无任意命令、设备资料、模型调用、配对凭据或生产入口。明确实验尚不证明手机自配对，不改 Shizuku 兼容 Provider、现有 Core、正式分发或 Claude UI。新增独立手动 CI，失败保留证据不绕过 SELinux。
