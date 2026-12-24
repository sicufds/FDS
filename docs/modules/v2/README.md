# 模块 v2 接口

资料模块的制作、验签、安装与导出已接入主程序。1.9.220 起请参考 [扩展包说明](FDSMOD.md)。下方保留接口设计记录。脚本样例只用于离线格式测试，不开放安装、启用和执行。

## Claude 可立即接线

- 生产界面只取 app.fds.modules.ModuleGateway.current。snapshot() 读缓存，observe 收到首帧及变化，界面销毁时调用返回的取消函数。ready=false 只显示“未启用”。假数据只用于预览和测试。
- 按 Item 展示 installed 与 candidate 的版本、签名者、文件类型、大小、能力和工具范围差异。标题、摘要和原因按纯文本显示，不生成链接。只给 availableActions 中的操作提供按钮。
- INSTALL、UPDATE 取 candidate.ref，其他动作取 installed.ref。没有对应引用不提交。request 传当前 Activity、Command(snapshot.revision, ref, action) 和结果回调。STALE 时刷新，禁止自动重试。以新快照为准。revision 是本机状态标识。
- Claude 负责界面、离线打包辅助和开发者文档。安全内核负责生产解析、可信展示数据、签名者名称、最终确认、安装与撤销。界面不读取原始包，不接受外部传入的批准结果。

## 格式

以 module.schema.json 和两个目录的 module.json 为准。Python 3 安装 jsonschema 4.18 或更新版本后，在本目录运行 python3 check_v2.py 和 python3 test_v2.py。额外传入的文件只检查清单格式。样例未签名，工具不执行包内代码。

- UTF-8 无 BOM，清单最多 64 KiB，拒绝重复键、未知字段、非整数字面量和路径重复。最多 64 个文件，每个最多 1 MiB，合计最多 8 MiB。按原始字节计算大小及 SHA-256。只收列出的普通文本文件，不接受链接、归档、二进制和额外文件。
- content 只含 reference、example、prompt，均为不可信资料。明确选用才可读取，不自动上传，不覆盖系统或开发者指令，不授予任何工具。模块材料参与的任务须保留来源，不能借模型转述取得宿主权限。
- script 的 entry 必须是清单中列出的 Python 文件。input.read 只读本次明确交给它的输入，output.propose 只提交建议。工具申请示例只定义 calc.eval 的 single-expression，当前一律拒绝。不提供宿主路径、网络、密钥、任意依赖安装或旧 Python 执行入口。禁止远程加载 DEX、JAR、SO。

## 内核实现约定（待实现）

1. 独立 v2 目录沿用 v1 的 channel、revision、expiresAt、keyId、modules、revokedKeyIds、blockedManifestSha256，schemaVersion 为 2。每项绑定 id、kind、versionCode、manifestSha256、moduleKeyId。kind 只取 content 或 script。仅由宿主从指定源获取，包不得指定下载地址。
2. 目录与清单分别使用 P-256、SHA256withECDSA、独立 DER 签名。签名输入分别为 ASCII FDS-CATALOG-V2 或 FDS-MODULE-V2，接一个零字节，再接原始 JSON 字节。摘要只对原始 JSON 计算。禁止重排再验。keyId 只索引宿主信任表，分别校验角色、渠道、模块 ID 和类型。拒绝自带信任根。
3. 验目录签名、有效期、修订号和撤销记录，再核清单摘要、签名与目录各字段。持久保存各渠道最高目录修订及每个模块最高版本和对应摘要，同号异摘要或回退均拒绝。卸载保留这些记录和撤销信息。状态损坏时停止使用。
4. 私有暂存，流式核对长度和摘要，持久化同步、原子切换，崩溃恢复只接受完整已验证状态。提交前重查版本、撤销、状态及确认对象。安装和更新默认停用，启用单独确认，旧授权不继承。停用、卸载、撤销立即作废任务与句柄，卸载只清模块私有内容。
5. 宿主绑定模块引用、任务、调用方和资源。协调器解析实际工具和目标，包括间接调用。有效权限取签名声明、宿主策略、任务与用户批准、当前资源权限的交集。未知拒绝。执行副作用和回传前重验，外传逐次确认。沙箱不能直接调用工具。

## TOOL-INVENTORY 初审

- FdsCore 注册的 CalcTool 需补 calc.eval。当前注册处未见 life.note 和 debug.needs_approval，勿当作在线工具。
- core/ai/Unified.kt 中 file.write、file.edit 会按位置分发到 code 或 fs。按真实目标授权，保留原始调用来源。
- tools/dev/GitHubTools.kt 中 gh.pull 会写入并可能覆盖工作区，gh.artifact 会落盘并可能解压，gh.diff 返回路径差异。不能统归网络只读。
- tools/ext/ExtMoreTools.kt 中 web.ask_result 取回既有任务结果，须核对结果归属与当前调用方。
- 请 Claude 在测试中导出不同构建的实际注册 ID、别名和动态注册项做差集。以上为局部静态复核，清单本身不参与放行。
