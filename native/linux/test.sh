#!/usr/bin/env bash
# 在普通 Linux 上测：test.sh <下载和解压用的文件夹>。底座按最严的规矩编译（不许把文件当代码映射）。
set -euo pipefail
H="$(cd "$(dirname "$0")"; pwd)"; W="$1"; mkdir -p "$W/linux/root"; A=$(uname -m); cd "$W"
[ "$A" = aarch64 ] && M="-mgeneral-regs-only -mno-outline-atomics" || M="-mno-implicit-float"
SYS="${SYSROOT:+--sysroot=$SYSROOT}"; clang -O2 -Wall -Wno-misleading-indentation -DSTRICT -ffreestanding -fno-stack-protector -fno-builtin -nostdlib -static -fPIE -fno-asynchronous-unwind-tables $M $SYS -fuse-ld=lld -Wl,--no-pie -Wl,-T,"$H/box.ld" -Wl,-z,max-page-size=65536 -Wl,--build-id=none "$H/box.c" -o box
gcc -O2 -w -pthread -DSTRICT "$H/gate.c" -o gate; gcc -O2 -w "$H/run.c" -o run
U=https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/$A; F=$(curl -fsSL $U/latest-releases.yaml | grep -oE "alpine-minirootfs-[0-9.]+-$A.tar.gz" | sort -u | tail -1); curl -fsSLO "$U/$F"; tar -xzf "$F" -C linux/root; cat /run/systemd/resolve/resolv.conf /etc/resolv.conf 2>/dev/null | grep '^nameserver' | grep -v ' 127\.' | head -3 > linux/root/etc/resolv.conf || true   # 本机上的域名服务环境里连不到
cat > linux/root/root/t.sh <<'T'
set -e; cd /root
for i in 1 2 3; do uname -m; done | uniq -c
apk add --no-cache gcc musl-dev python3 openjdk17-jdk git > log 2>&1 || { tail -5 log; exit 1; }; tail -1 log
cat > small.c <<'E'
// 像 musl 的 posix_spawn 那样，只给子进程 5120 字节的栈；看它下面的内存有没有被踩
#define _GNU_SOURCE
#include <sched.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>
static char area[65536 + 5120] __attribute__((aligned(16)));
static int go(void *x) { char *a[] = {"/bin/true", 0}, *e[] = {0}; (void)x; execve(a[0], a, e); _exit(9); }
int main(void) { memset(area, 0x5a, 65536); int p = clone(go, area + sizeof area, CLONE_VM | CLONE_VFORK | SIGCHLD, 0), s; if (p < 0) { perror("clone"); return 1; } waitpid(p, &s, 0); int bad = 0; for (int i = 0; i < 65536; i++) bad += area[i] != 0x5a; printf("small stack: exit %d, bytes damaged %d\n", WEXITSTATUS(s), bad); return bad || s; }
E
gcc small.c -o small; ./small
printf '#include <stdio.h>\nint main(){puts("c ok");}' > a.c; gcc a.c -o a; ./a
python3 -c 'import subprocess,sqlite3,os;print(subprocess.check_output(["echo","child ok"]));c=sqlite3.connect("/tmp/x.db");c.execute("create table t(a)");c.commit();os.makedirs("/tmp/q/w");os.rename("/tmp/q","/tmp/z");print(os.listdir("/tmp/z"))'
printf 'class A{public static void main(String[] a)throws Exception{System.out.println("java ok "+new String(new ProcessBuilder("uname","-m").start().getInputStream().readAllBytes()).trim());}}' > A.java; javac A.java; java A
git clone -q --depth 1 https://github.com/octocat/Hello-World /tmp/hw; git -C /tmp/hw log --oneline
(echo hi from server | nc -l -p 5678 & sleep 1; nc 127.0.0.1 5678 < /dev/null)
apk add -q shadow; groupadd -g 777 team; useradd -m -g team worker; id worker; python3 ports.py; touch l1; ln l1 l2; stat -c 'links %h' l1; rm l2; stat -c 'links %h' l1; ls -la /tmp | head -5; python3 threads.py | tee th; grep -q 'bad \[\]' th; rm -rf /tmp/hw /tmp/z; echo ALL OK
T
cp "$H/threads.py" "$H/ports.py" linux/root/root/
python3 -m http.server 18765 --bind 0.0.0.0 > /dev/null 2>&1 & trap "kill $!" EXIT; sleep 1   # 环境外面的服务，里面必须连不到
timeout 600 ./run ./box ./gate linux/root -- /bin/sh /root/t.sh | tee out.txt; grep -q "ALL OK" out.txt
