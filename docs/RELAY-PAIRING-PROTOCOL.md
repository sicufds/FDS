# Relay 配对协议草案 v3（Claude 起草，待安全主管审）

范围：Claude 负责的 Relay 服务端 OAuth 适配 + 手机配对/撤销/迁移界面。手机侧鉴权内核（PairingCore、RequestContext）归 GPT，本文只定义两边之间的接口。

## 为什么要 v3
现有 v2 的房间和设备凭证靠管理员写进 FDS_AUTH_ROOMS，普通用户没法自助开通；v1 靠 URL 里的密钥。v3 让每台手机自己证明身份，不需要任何共享秘密。

## 1. 设备身份（手机 ↔ Relay）
- 手机用 Keystore P-256（已有 DeviceTrustKey）。deviceId = base64url(SHA-256(SPKI)) 前 32 位。公开，不是凭证。
- 连接 wss://relay/phone-v3/<deviceId>。Relay 发 {type:challenge, nonce(32B)}；手机回 {type:hello, spki, sig}，sig = ECDSA-P256-SHA256("FDS-RELAY-v3\n" + deviceId + "\n" + origin + "\n" + nonce)。
- Relay 校验：SHA-256(spki) 前缀 == deviceId、签名正确、nonce 单次且 30 秒内。不通过即关闭。由于 deviceId 由公钥哈希得出，别人抢不到这个房间；Relay 无需保存任何秘密。
- 一个房间同时只留最新一条手机连接（沿用现有 PhoneHub 行为）。

## 2. OAuth 端点（外部 AI ↔ Relay），全部由手机决策
- GET /.well-known/oauth-protected-resource/mcp-v3/<id> → resource = origin/mcp-v3/<id>，authorization_servers = [origin/oauth/<id>]。
- GET /.well-known/oauth-authorization-server/oauth/<id> → issuer、authorize/token/register 端点、S256、token_endpoint_auth_methods=[none]。
- POST /oauth/<id>/register（动态注册，公共客户端）：Relay 返回随机 client_id，并把 {client_id, redirect_uris, client_name} 发给手机保存；注册本身不给任何权限。client_name 是自报的，界面上标「对方自称」。
- GET /oauth/<id>/authorize：Relay 只做格式检查，显示一个输入配对码的页面（不带外链脚本，CSP default-src 'none'）。
- POST /oauth/<id>/authorize（配对码 + 完整事务）→ 转手机 {type:oauth, op:submit, code, txn}。手机返回 pendingId 或拒绝。页面显示「请在手机上确认」并轮询 /oauth/<id>/wait?p=pendingId（最长 120 秒）。
- 手机本地生物识别批准后主动发 {type:oauth, op:approved, pendingId, code:authCode}；Relay 把浏览器重定向到 redirect_uri?code&state。拒绝就重定向 error=access_denied。
- POST /oauth/<id>/token（authorization_code / refresh_token）→ 原样转手机 {type:oauth, op:token, form}，手机返回标准 token 响应或 OAuth 错误。Relay 响应 Cache-Control: no-store。
- 手机离线、超时、格式异常：一律失败（fail closed），不回退 v1/v2。

## 3. MCP 调用
- POST /mcp-v3/<id>：没有 Bearer 就 401 + WWW-Authenticate resource_metadata。有就转手机 {type:call, id, tool, args, auth}，由手机验证 token → connectionId，写入 RequestContext；失败返回 {type:result, ok:false, auth:"invalid"}，Relay 转成 401。
- Relay 不缓存、不记录 token；日志只记 deviceId 和状态码。

## 4. Relay 侧限流（和手机侧错 5 次作废叠加）
- 每个 deviceId：authorize 提交 ≤ 10 次/分钟，token ≤ 30 次/分钟，register ≤ 5 次/分钟。

## 5. 剩余风险（明示）
- Relay 能看到 bearer token 和授权码，已失陷的 Relay 可重放；敏感操作靠手机本地确认兜底。
- client_name 是对方自报的，不是已验证身份。

## 6. 需要安全主管确认的
1. 用 Keystore 公钥哈希当 deviceId、握手签名的做法。
2. 手机侧接口形状（op: register / submit / approved / token，call 带 auth）是否和 PairingCore / RequestContext 对得上。
3. 限流数值。
