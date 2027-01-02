# 独立 Linux 环境的引擎

同一个应用、不需要 root，环境里的程序跑在 `isolatedProcess` 里：系统给它另一个身份，没有任何权限，读不到 FDS 的文件，也碰不到 FDS 的进程。

- `box.c`（libfdsbox.so）：每个程序的底座。隔离进程不能自己打开文件夹、联网、运行下载来的程序，它接住这些系统调用，转给管家。
- `gate.c`（libfdsgate.so）：管家，在 FDS 身份下。只在给定的文件夹里做事，路径一段一段自己走，符号链接自己解释。
- `jni.c`、`spawn.h`（libfdslinux.so）：给应用的入口。`wire.h`：两边的话。

安全不靠 `box.c`：环境里的代码可以把它整个改掉，能做的事仍然只有「隔离进程本来就能做的」加「管家肯做的」。所以审查的重点是 `gate.c`。

- `gate.c` 只许连环境自己开的本机端口：FDS 和别的应用在本机开的服务连不到。

FDS 这一侧在 `app/src/main/java/app/fds/linux`。FDS 从不直接打开环境文件夹里的路径：要改什么都让环境自己改，文件进出用 tar 流，逐项核对（`LinuxFiles`）。

`run.c` 只用来在普通 Linux 上测试。已知做不到：硬链接改成复制，没有 O_TMPFILE、扩展属性、setuid，改归属一律算成功。
