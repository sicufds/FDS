# 原位文本覆盖与撤回，第一批

入口为 app.fds.core.kernel.fs.PhoneDirect。只处理当前授权目录内现有的普通 UTF-8 文件。原件和目标各至多 1 MiB，拒绝含 NUL、非法 UTF-8、已知二进制扩展名和无变化的操作。路径为手机存储相对路径，保留空格。不要把“手机:”提示词前缀传入内核。

## 编辑器

- IO 线程调用 readSource(ctx: Context, path: String): Source。Source 含 path、text、sha256，均为 String。内容仅用于本地展示，不上传或写日志。
- IO 线程调用 preview(ctx: Context, source: Source, newText: String): Plan。使用打开时的 Source 以检测编辑期间的外部更改。另有 preview(ctx: Context, path: String, newText: String): Plan，适合直接以当前磁盘内容为基线的提案。展示 diff 时必须核对旧内容的摘要。
- Plan.fingerprint 为 String，Plan.changes 为 List<Change>，本批只有一项。Change 含 path、beforeSha256、afterSha256 三个 String 和 beforeBytes、afterBytes 两个 Long。estimateBackupBytes(plan: Plan): Long 是备份保守上界，暂存空间另计 afterBytes。撤回不会生成可重做副本。
- 展示原始路径、差异和空间提示。用户修改提案后必须重新预演。requestCommit(ctx: Context, plan: Plan, onResult: (String) -> Unit) 接收同一个 Plan，调用 SensitiveConfirm 后由内核在工作线程执行，回调在主线程。五分钟失效，一次使用。结果文案用于展示，刷新时重新读取文件及历史。异常或拒绝时禁止回退为旧工具直写。

## 历史

- IO 线程调用 history(ctx: Context): List<Record>。Record 含 id: String、time: Long、title: String、paths: List<String>、undone: Boolean、pending: Boolean。只列当前授权范围内的原位事务。不要直接使用 UndoStore.undo 或 FsTx.undo。
- 未撤回且非待核实的记录可在 IO 线程调用 previewUndo(ctx: Context, id: String): Plan，再走同一 requestCommit。pending 及未决账本提示人工核对，不自动重试。原位记录不应在通用工作区撤回列表重复展示。
- 活动任务按任务及路径保留首份原件。无活动任务时，每次本机用户确认构成一次独立操作。连续覆盖同一路径撤回到首次写入前。系统回收站不再额外复制。
- 手机路径的 file.write / file.edit 经 Unified 转到 fs.write / fs.edit。已有文件在协调器工具审批之后另走 SensitiveConfirm。确认页展示转义后的变更范围，原文超过 1200 个 UTF-16 单元时标注截断，新片段完整展示，格式控制符替换为可见标记。本人确认仅唤醒原工作线程，等待上限 100 秒。中断、授权撤销、计划过期、备份失败均不回退到直接写。无内置任务句柄的外部调用也必须有协调器准入和本人验证，每次独立记账。
- fs.write 新建仍走普通工具审批和 UndoLog，以 CREATE_NEW 独占创建。恢复时检查当前权限与写后摘要。新建不是原子覆盖，创建后索引失败或中断可能留下空文件或部分内容，请核对后再处理。旧记录没有写后摘要，无法追溯补验。Python、ws.export 保持原路径，不向脚本开放内部 replace_text/restore_text 操作码。

## 验收

1. 跑 PhoneSwapTest、UndoStoreTest、FsTxTest 和 JournalScan 相关测试。Security Emulator 新增 PhoneDirectDeviceTest，覆盖模拟外部存储上的同目录替换和真实目录同步。
2. 确认期间改动文件、撤销权限、停止任务或触发升级，原件应保留。提交后再改文件，撤回应拒绝。原子移动或目录同步失败不允许降级成截断覆盖。
3. 文件系统没有跨应用的比较并替换保证。重读摘要和最终检查减小竞态窗口，不能阻止其他应用同一瞬间改写。移动前异常可记录 failed_clean；移动开始后无法核实时保留 pending，账本阻断冲突。进程被杀可能留下隐藏的暂存文件，待后续恢复和清理流程处理。
4. 新账本格式要和扫描器同时上线。旧版本无法识别原位操作，不要降级跨版本写入。批量、大文件、脚本提案、任务结束清理及待核实备份的人工释放均不在此补丁内。
