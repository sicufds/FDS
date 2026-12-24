# Relay v3 草稿（仅供审查，未部署）

Claude 写的 fds-relay v3 改动副本，放在这里给安全主管审查。fds-relay 仓库 main 推送会触发部署，所以审完前不推。

- v3.mjs：设备握手、OAuth 端点路由、次数控制、配对页
- index.js：接入点（env.FDS_V3 !== "1" 时 v3 全部 404），PhoneHub 增加 v3 握手/转发/等待
- v3.test.mjs：Node 22 下已跑过：50 组随机 P-256 密钥握手、错 nonce/origin/公钥拒绝、DER→raw、/authorize 参数、次数窗口
