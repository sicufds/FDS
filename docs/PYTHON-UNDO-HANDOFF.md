# Python 写前钩子（2c01c95）

1. 只接真实 code_ws，普通脚本没有手机工具桥。主进程同步调用 UndoStore.beforeChange(taskId, "Python", file)。新建记缺失，改名记录源和目标。内联脚本也走同一回调。保留用户关闭备份的设置，超限或备份失败拒绝写入。
2. PythonUndo.bind 启动时读取 Grants.current.taskId 用于分组，未绑定任务时每次运行生成 UUID。接入统一任务时请传入调用方的撤回组 ID，区分并发外部请求和断点续跑。基线 UndoStore 用实例锁，接线时请共用存储实例或统一加锁。
3. 本补丁保留 UndoLog.captureStrict/capture 的整目录快照。切换 Python 时要同时移除这两处 Python 快照，保留 JS 原行为。过渡期会双写，请勿对同一操作执行两种撤回。接入新额度和清理时保护在途任务。
4. FsProgram 在临时目录预演，未注册回调。手机文件的提交、操作记录和撤回仍由 FsTx 管理。生产包禁止同身份运行 Python 的开关保持不变。
5. 基线 UndoStore.undo 缺少写后状态和对象校验。启用 UI 前请合入配套校验补丁或同等实现。目录改名、链接和无法确定目标的描述符修改保守拒绝。CPython 审计事件无法覆盖原生库直接写入。
6. 本地执行 python3 scripts/test-undo-hook.py、PythonUndoTest 和 UndoStoreTest。设备上还要验证 :py 同步 IPC、重跑、备份失败、超时杀进程以及 FsProgram 预演不产生撤回对象。

## 已叠加校验补丁

Python 写入仍走 beforeChange。forPython 绑定本次运行，备份与 pending 凭证同次写入，收到执行结果后才记录写后 SHA-256 或 missing。索引锁改为进程内共享。撤回前核验整组选中路径和备份，单文件先写同目录临时文件再替换。迁移请保留 post 字段。旧版无 post 的记录仍没有写后保护。超时或断连会留下待核实记录，界面应展示并允许人工核对。多文件恢复未提供断电原子性。
