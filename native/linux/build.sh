#!/usr/bin/env bash
# build.sh <NDK 的 bin 目录> <x86_64|aarch64> <输出目录>：libfdsbox.so 和 libfdsgate.so 是程序，起这个名字是因为系统只解出 lib*.so
set -euo pipefail
B="$1"; A="$2"; O="$3"; cd "$(dirname "$0")"; mkdir -p "$O"; CC="$B/$A-linux-android30-clang"
if [ "$A" = aarch64 ]; then M="-mgeneral-regs-only -mno-outline-atomics"; else M="-mno-implicit-float"; fi
"$CC" -O2 -Wall -Wno-misleading-indentation -ffreestanding -fno-stack-protector -fno-builtin -nostdlib -static -fPIE -fno-asynchronous-unwind-tables $M -fuse-ld=lld -Wl,--no-pie -Wl,-T,box.ld -Wl,-z,max-page-size=65536 -Wl,--build-id=none -Wl,-z,separate-code -s box.c -o "$O/libfdsbox.so"
"$CC" -O2 -Wall -Wno-misleading-indentation -Wno-unused-result -fPIE -pie -Wl,-z,max-page-size=16384 -s gate.c -o "$O/libfdsgate.so"
"$CC" -O2 -Wall -Wno-misleading-indentation -shared -fPIC -Wl,-z,max-page-size=16384 -s jni.c -o "$O/libfdslinux.so"
