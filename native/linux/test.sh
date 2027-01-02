#!/usr/bin/env bash
# 在普通 Linux 上测：test.sh <下载和解压用的文件夹>。底座按最严的规矩编译（不许把文件当代码映射）。
set -euo pipefail
H="$(cd "$(dirname "$0")"; pwd)"; W="$1"; mkdir -p "$W/linux/root"; A=$(uname -m); cd "$W"
[ "$A" = aarch64 ] && M="-mgeneral-regs-only -mno-outline-atomics" || M="-mno-implicit-float"
SYS="${SYSROOT:+--sysroot=$SYSROOT}"; clang -O2 -Wall -Wno-misleading-indentation -DSTRICT -ffreestanding -fno-stack-protector -fno-builtin -nostdlib -static -fPIE -fno-asynchronous-unwind-tables $M $SYS -fuse-ld=lld -Wl,--no-pie -Wl,-T,"$H/box.ld" -Wl,-z,max-page-size=65536 -Wl,--build-id=none "$H/box.c" -o box
gcc -O2 -w -pthread "$H/gate.c" -o gate; gcc -O2 -w "$H/run.c" -o run
U=https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/$A; F=$(curl -fsSL $U/latest-releases.yaml | grep -oE "alpine-minirootfs-[0-9.]+-$A.tar.gz" | sort -u | tail -1); curl -fsSLO "$U/$F"; tar -xzf "$F" -C linux/root; cp /etc/resolv.conf linux/root/etc/
cat > linux/root/root/t.sh <<'T'
set -e; cd /root
apk add --no-cache gcc musl-dev python3 openjdk17-jdk git > log 2>&1 || { tail -5 log; exit 1; }; tail -1 log
printf '#include <stdio.h>\nint main(){puts("c ok");}' > a.c; gcc a.c -o a; ./a
python3 -c 'import subprocess,sqlite3,os;print(subprocess.check_output(["echo","child ok"]));c=sqlite3.connect("/tmp/x.db");c.execute("create table t(a)");c.commit();os.makedirs("/tmp/q/w");os.rename("/tmp/q","/tmp/z");print(os.listdir("/tmp/z"))'
printf 'class A{public static void main(String[] a)throws Exception{System.out.println("java ok "+new String(new ProcessBuilder("uname","-m").start().getInputStream().readAllBytes()).trim());}}' > A.java; javac A.java; java A
git clone -q --depth 1 https://github.com/octocat/Hello-World /tmp/hw; git -C /tmp/hw log --oneline
(echo hi from server | nc -l -p 5678 & sleep 1; nc 127.0.0.1 5678 < /dev/null)
ls -la /tmp | head -5; rm -rf /tmp/hw /tmp/z; echo ALL OK
T
timeout 600 ./run ./box ./gate linux/root -- /bin/sh /root/t.sh | tee out.txt; grep -q "ALL OK" out.txt
