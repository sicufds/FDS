# 独立 Linux 环境：可行性试验

回答一个问题：同一个应用里，隔离进程能不能跑完整的 Linux，装工具、编译、运行，而且碰不到 FDS 自己。引擎在 `native/linux`。
用一次性的包名和密钥，不进 FDS，不发布。在 Actions 的「Linux Probe」里用模拟器跑，同时在 ARM 机器上跑引擎本身。
