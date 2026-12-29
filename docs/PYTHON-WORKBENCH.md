# Python 工作台

本机 Python 后台任务：智能体通过 `python.*` 工具提交，用户在「插件 → 其他 → Python 工作台」提交，用的是同一份任务记录。

## 边界

- 运行时是 PyBox（CPython 3.14.2 的 WebAssembly 版），只在系统 WebView 的隔离进程里运行。**不得新增第二套 Python 运行时，不得为兼容旧 WebView 改用与 FDS 同一 UID 的进程。** 需要 WebAssembly JSPI（WebView 137 以上），没有时 `python.info` 返回 `enabled=false` 和原因。
- 代码和手机之间只有 `PyBroker` 一条通道：只认任务登记过的输入（别名）和输出（文件名）。没有网络、手机操作、应用私有文件和工作区里的其他文件。
- 隔离环境交回的任何内容都不可信：句柄、位置、长度、文件名、额度都由宿主核对。
- 每次读取前核对：权限是否仍有效、文件大小和修改时间是否与登记时一致。变了就拒绝（`source_changed`、`permission_denied`），不换路径重试。
- 加密的包内文件只报状态，不解密。

## 模块

| 文件 | 作用 |
|---|---|
| core/isolation/PyBox.kt `task()` | 启动隔离环境，转交读、写和询问；超时或停止时关闭隔离环境 |
| src/main/python/fds_task.py | 脚本里的 `import fds` |
| core/pytask/PyBroker.kt | 输入、包内文件、输出、检查点、结果 |
| core/pytask/PyTaskStore.kt | 任务登记簿和日志（filesDir/pytask） |
| core/pytask/PyTasks.kt | 排队、运行、停止、恢复 |
| core/pytask/PyTaskService.kt | 前台服务和进度通知 |
| core/pytask/PyTaskTools.kt | `python.*` 工具 |
| core/pytask/PyTaskPage.kt | 手机界面 |

## 状态

排队 → 正在启动 → 运行中 → 已完成 / 运行失败 / 已停止 / 运行超时 / 意外中断。每次改动都核对 attempt，晚到的结果不能覆盖已经结束的任务。FDS 重新启动时，没跑完的任务一律记为意外中断，不会自动重跑；有检查点时可以继续。

停止：先让 `fds.cancelled()` 返回真，3 秒后仍未结束就关闭隔离环境。

检查点：同时记下每个输出写到哪里及其 SHA-256。恢复时核对代码和输入的摘要、已写出的内容，截到检查点的位置再接着写。恢复不会还原 Python 的调用栈，脚本要自己用 `load_checkpoint()` 跳过已完成的部分。

## 上限

同时运行 1 个，排队 8 个；默认 120 秒，最长 30 分钟；内存默认 512 MB，用户可在工作台设为 1、2、4 GB（智能体不能改）；输出默认 128 MB，最多 512 MB；结果 64 KB；日志保留最近 1 MB；包内单个文件 64 MB；记录保留 7 天。输入文件不限大小，按段读取。

## 样例

```json
{"tool":"python.task_start","args":{"request_id":"sample-001","code":"import fds, hashlib\nh = hashlib.sha256()\nwith fds.open_input('sample') as f:\n    for chunk in iter(lambda: f.read(1048576), b''):\n        h.update(chunk)\nfds.result({'sha256': h.hexdigest()})","inputs":[{"alias":"sample","source":"files/sample.bin"}],"wait_ms":8000}}
```

已安装应用的资源：先用 `archive.extract` 取到工作区再作为输入；只需查找或比较时，直接用 `archive.search`、`archive.snapshot`、`archive.diff`，它们支持 `安装包:包名/assets/…`。

## 库

自带：Pillow、openpyxl、pypdf。代码 import 时才载入：NumPy、lz4、msgpack、protobuf、construct。版本和校验值固定在 tools/pywasm/prepare.py，不支持运行时安装。zstd 使用标准库 `compression.zstd`。未提供：py7zr（7z 可用 `fds.iter_entries`、`fds.open_entry` 读取）、orjson、pandas。

## 与任务书的差异

- 任务书建议的 Chaquopy、自打包 CPython、独立原生看门狗没有采用：Chaquopy 在 isolatedProcess 中无法启动（见 isolated-script-migration.md），现有隔离进程已能可靠终止死循环。
- `python.run` 并入 `python.task_start` 的 `wait_ms`；`python.packages`、`python.install` 并入 `python.info`（库随包提供，无需安装）；`archive.read_range`、`archive.batch_inspect`、`resource.list` 由 `file.read`、`archive.inspect`、`file.list` 承担。
- 系统回收 FDS 后任务不会自动恢复，由用户或智能体决定是否继续。

## 测试

单元测试 `PyTaskTest`、`PackScanTest`；设备测试 `PyTaskDeviceTest`（在 Launcher Test 里用 apis=["37.2"] 运行，更早的系统镜像 WebView 过旧会跳过）。
