# FDS Wi-Fi Probe 0.3.1（独立实验）

**非正式版**，独立 applicationId `app.fds.experiment.wifiprobe.v4`（单独安装，不覆盖 0.1/0.2/0.3），只使用 Android 公共 Wi-Fi API。不使用 Shell、Root、Shizuku、ADB、VPN，不修改系统调试设置或 FDS 权限。无互联网权限，不上传信息，无持久化网络建议；热点凭据不进入日志。用户必须自己确认系统连接提示。

## 研究归档（2026-12-21）

**状态：暂停，未达到 FDS Bridge 正式集成条件。** 单台真实 Android 16（SDK 36）手机声明 STA+AP 并发支持，但不支持本地双 STA。系统成功创建本地热点；连接实验的普通请求等待约 45.031 秒后不可用，没有观察到成功连接。用户确认了系统连接窗口，不能把失败简单归为未授权。2.4 GHz 配置返回 {1=0}，两次扫描结果刷新且无自身 SSID 匹配；当时并未单独确认新样本所属频段。

最终 0.3.1 的 5 GHz 实验：热点 589 ms 启动，返回配置 {2=0}（非实际射频测量），扫描请求 607 ms 受理；6569 ms 广播 updated=true，但没有热点启动后的新扫描样本，也没有目标频段新样本。等待至 10613 ms 后缓存仍无新样本，10621 ms 释放本次网络资源。最终结果为“不确定”，修复了旧版提前结束，但不能据此断定芯片、固件或 Android 框架不支持自连。

没有证明单设备、无外部 Wi-Fi 的 Shell 启动成立；不能作为对所有 Android 手机的不可行性证明。暂停后保留实验源码及构建工具，不加入正式版、不自动重试、不采用伪造系统网络状态或系统漏洞。Bridge 的正常能力与可选高级授权继续独立，重启研究需要新证据或明确不同的设备/平台条件。

## 0.3.1 修正
0.3 在真实 SDK 36 设备上：2.4 GHz 两次有效扫描无同名匹配。5 GHz 三次均在请求后约 64–112 ms 收到 updated=false 且没有新样本，属于不确定结果，不是自身热点不可见的证据。0.3.1 不因这种广播结束，而等待最多 10 秒并检查目标频段新样本；缺少证据时明确输出“不确定”。无额外重试或权限提升。实际测试中临时热点返回 securityType=2（WPA3-SAE Transition），但仍保留开放网络风险提示，不能假设所有设备都加密。
 
## 0.3 实验组
- 默认加密热点：沿用系统生成的密码，目标 SSID 精确匹配，并用公开隐藏网络探测提示发起定向扫描；正常系统确认，不保证可发现目标。
- 2.4 GHz / 5 GHz：API 36 的公开 `startLocalOnlyHotspotWithConfiguration` 和 `setChannels`，0 表示系统自动选择该频段内的信道。默认 builder 为开放本地热点（公开密码配置 API 需要 36.1），故只在用户单独确认且私人可信环境执行可见性扫描；不请求连接、不激活 ADB、无互联网共享，扫描结束或热点启动后最多 12 秒即释放。开始请求整体最长 30 秒，迟到预约也会释放。系统如果未实际遵循配置，日志仅记录返回配置，不宣称测得真实射频信道。
- 每次只运行一组；固定频段强制增强扫描并要求位置许可，用户应先关闭无线调试和个人热点。不要在公众环境使用开放测试；可跳过固定频段仅测加密定向连接。

## 测试
1. 关闭已有个人热点，保留移动数据和 Wi-Fi，断开外部 Wi-Fi。
2. 打开 Probe，点击开始，按系统要求授权附近设备（Android 13+）或位置（Android 11–12；系统可能还需要打开定位）。
3. 默认选中增强扫描：Android 要求精确位置权限且定位开关开启才允许读取 Wi-Fi 扫描结果。仅对比该次临时热点同名匹配与扫描时间，不读取 GPS、不保存或显示附近网络名、MAC、位置或凭据。授权不通过会停止；用户可自行取消勾选运行普通实验。
4. 记录 H1、S0/S1（主动扫描及缓存新鲜度）、H2、H3、S2 与耗时。若未声明 STA+AP 并发只测试 H1。S1 是系统扫描广播，不保证来自本次请求；同名不等于验证了 BSSID。窗口失焦仅为辅助信息，不证明用户确认。
5. 实验自动结束或手动停止，复制诊断报告。最终是否真正恢复移动网络由系统管理；网络环境变化可能短暂中断连接。

H3 仅证明系统为应用提供了匹配网络；不能当成全局 Wi-Fi 或 ADB 已可用。H3 失败不能单独定位是芯片、固件、框架、权限还是用户拒绝。Probe 不尝试启动调试服务。正式集成前需在多台真实手机确认。

## 构建
Java 17 / Gradle 8.11.1 / AGP 8.9.1 / Android SDK 36。进入本目录运行 `gradle assembleDebug`，输出 `build/outputs/apk/debug/FdsWifiProbe-debug.apk`（实际文件名以 Gradle 为准）。仓库单独的手动 CI 构建并上传测试 APK，绝不发布正式版或使用生产签名。

## 参考
- https://source.android.com/docs/core/connect/wifi-sta-ap-concurrency
- https://developer.android.com/reference/android/net/wifi/WifiManager
- https://developer.android.com/develop/connectivity/wifi/wifi-bootstrap
- https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/adb/AdbDebuggingManager.java
