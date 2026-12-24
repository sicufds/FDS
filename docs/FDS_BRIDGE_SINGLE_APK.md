# FDS Bridge S1 — 单 APK 原生隔离运行时实验

## 目标与取舍

一个用户可安装的 APK，宿主仍持有现有 Core 与角色授权；计算通过 Android 的 isolatedProcess 独立 UID 运行，以 bindIsolatedService 每任务创建实例，非普通 :process。无额外 APK、无 Shell、无设备 broker。工作区/电话终端不由脚本直接访问。仅安全测试包启用；未注册为模型工具，不宣称正式可使用。

既有证据：docs/UNIFIED_GRANT.md §原型淘汰，Chaquopy AndroidPlatform 构造调用 SharedPreferences，而 isolatedProcess 中 UserManager 不可用。因此不改权限、不补过该 Android 安全限制、不以同 UID 脚本为回退。原双 APK Worker 是对照组，不删除。S1 先复用已内置 LuaJ，以真实脚本证明单 APK 运行链路，不等于 Python 已完成。

## S1

- IsolatedComputeService：禁止导出、测试包条件、Binder 固定接口及宿主 UID 核验；拒绝共享 UID、网络许可、宿主 canary 访问、FD、任意工具回调。每实例一次，最多 8192 source 字符；文本 Lua 编译，不装载任意 bytecode，不开放 Java bridge、io/os/package/require/loadfile。
- 独立 5 s Java watchdog，显式取消发同一 Binder，自杀仅当前进程；host 15 s 等待限制，SingleFlight 持槽直至操作确实退出。成功要等精确 Binder 死亡；旧进程仍活隔离，失败不重试。没有通用授权接口或模型可选择的 UID。
- 输出 4000 字符，限制解码前读取 Lua 字符串前缀，不调用用户定义 tostring。LuaJ 各类对象及标准库分配仍可能引起进程内 OOM，尚没有可信的每任务内存硬预算；本实验只输合成数据，不能发布成通用任意不可信代码执行器。
- CI 在未安装 companion 的安全模拟器先执行 IsolatedComputeTest，再安装原 Worker 并跑全量 suite；关键用例必须在为实际设备运行生成的报告中通过。调试 instrumentation APK 是测试工件，并非面向用户的运行依赖。

## S2 — Python 路线，S1 通过后

优先评估 MicroPython 官方 embed port：将固定版本源码构建为 APK 内 JNI native library，从已签名资源启动，无 SharedPreferences、无宿主私有目录、固定预分配 VM heap；先证明独立 UID 的合成 Python print 和数学运算。禁用文件系统、网络、FFI 与宿主回调，保留独立看门狗与进程退出证明。固定上游版本/源代码校验、license 和 ABI 构建证据；不在设备运行时下载或加载额外二进制。MicroPython 是 Python 子集，不能声称兼容 CPython/pandas/Pillow/openpyxl；如需完整兼容，再研究冻结标准库的 CPython 嵌入方式和受限模块。Lua 与 Python 的授权都必须走既有 Core；S2 通过前不替换已经验证的 Worker。

资料：https://developer.android.com/guide/topics/manifest/service-element
https://developer.android.com/reference/android/content/Context#bindIsolatedService(android.content.Intent,int,java.lang.String,java.util.concurrent.Executor,android.content.ServiceConnection)
https://github.com/micropython/micropython/tree/master/examples/embedding

## S2.2 — APK 内嵌 Python 与隔离进程验证

- 固定 MicroPython v1.26.1 源码提交 `647c8b96cae7e202c7a020395b7cfe65e5b8ce04`；`bash experiments/bridge-embedded-python/build.sh --android-package` 先跑宿主合成测试、链接两种 Android ABI，然后生成 debug APK 的 JNI 库和上游许可文件。生成目录必须不存在；不要在生成与打包之间执行 Gradle clean。
- 仅 `-PfdsSecurityEmulator=true -PfdsEmbeddedPython=true` 启用；真机 ARM64 测试另加 `-PfdsSecurityArm64=true`。禁止生产签名 profile 与 release variant 携带实验运行时。默认关闭。
- Python 和 Lua 共用一次性隔离 UID、同一套 UID/权限检查、Binder 生命周期、5 s watchdog、15 s host deadline、取消与旧进程死亡证据；独立运行指令，不可回退共享 UID。Python 固定 2 MiB VM heap（不等于整个进程内存硬限制）、4000 字节输出、不执行文件或网络 API。
- 手动 `security-emulator.yml` 选择 `embedded_python=true`，在未安装 companion 的模拟器上先跑 Lua 与 Python 四个新增用例，再跑旧 Worker 回归。失败或缺少必测项即失败。S2.2 仅为实验构建；待 CI 与 ARM64 真机通过、Core 授权路由另行评审后才考虑生产替换。
