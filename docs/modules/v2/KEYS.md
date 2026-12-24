# v2 第三方公钥与打包约定

本批提供 ModuleKeyPolicy 和 ModuleKeyPreviews，未接通 ModuleTrust.current。通过格式检查或签名验证均不代表已经获得信任。

## 离线打包

1. 使用 P-256 命名曲线的公钥，SPKI DER 内采用未压缩点。导入支持单个 PUBLIC KEY PEM 或单行标准 Base64（保留填充）。拒绝证书、私钥和其他曲线。
2. fingerprintHex 为 SPKI DER 的 SHA-256，64 位小写十六进制。第三方 keyId 取前 48 位以符合 v2 清单。Python 可用 hashlib.sha256(spki_der).hexdigest()[:48]。完整指纹和公钥绑定身份，同号异钥拒绝。不能按显示名或短编号替换已有身份。
3. 离线工具仅需公钥。先填 keyId、文件长度和摘要，再检查并冻结 module.json 字节。待签输入为 ASCII FDS-MODULE-V2、一个零字节、清单原始字节依次拼接。签名方使用 SHA256withECDSA 一次，输出独立 DER 签名。签完不再重排或改换行。没有公钥时只能生成草稿。
4. 第三方只允许 content。精确 ID 和末尾 .* 的子树可混用，合计 1 至 32 项。fds.official 本身及其子树保留。子树在 fds 后至少两段，含 .* 共最多 64 字符，只匹配后代。fds.alice.game.* 不含 fds.alice.game 本身。拒绝重复和交叠，包括其他开发者历史保留的范围。

## 后续接入

- 每个信任库只保留一次预览，计时使用 SystemClock.elapsedRealtime。新预览作废旧预览，120 秒过期。add 先消费 token 和完整指纹，失败或取消重新预览。不能把预览当作批准。
- 使用内核校验后的不可变范围和完整指纹发起 SensitiveConfirm。提交时在同一事务内重查身份、保留范围、撤销及状态代次。其他签名者历史范围由内核读取，不接收界面提供的清单。撤销和卸载不释放归属。
- 验签和后续解析使用同一份内核私有字节。验签后仍须检查清单、内容、发布渠道、签名者、类型、版本与撤销状态。第三方离线分发入口另行接入，禁止自动信任随包公钥。
