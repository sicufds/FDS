#!/usr/bin/env bash
# 用法：build.sh <x86_64|aarch64> <输出目录>。做两个安装包，只有目标版本不同（28 和 36）。
set -euo pipefail
ARCH="$1"; OUT="$(mkdir -p "$2"; cd "$2"; pwd)"; HERE="$(cd "$(dirname "$0")"; pwd)"; W="$(mktemp -d)"
SDK="${ANDROID_HOME:-/usr/local/lib/android/sdk}"; BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"; JAR="$SDK/platforms/android-36/android.jar"
ABI=$([ "$ARCH" = aarch64 ] && echo arm64-v8a || echo x86_64); T=https://packages.termux.dev/apt/termux-main; A=https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/$ARCH
curl -fsSL "$T/dists/stable/main/binary-$ARCH/Packages" -o "$W/Packages"
mkdir -p "$W/t" "$W/apk/lib/$ABI" "$W/apk/assets" "$W/cls"
for p in proot libtalloc libandroid-shmem; do
  read -r f s < <(python3 - "$W/Packages" $p <<'P'
import sys
for b in open(sys.argv[1]).read().split('\n\n'):
    d=dict(l.split(': ',1) for l in b.splitlines() if ': ' in l and l[0]!=' ')
    if d.get('Package')==sys.argv[2]: print(d['Filename'],d['SHA256']); break
P
)
  curl -fsSL "$T/$f" -o "$W/$p.deb"; echo "$s  $W/$p.deb" | sha256sum -c -; (cd "$W/t"; ar x "$W/$p.deb"; tar -xf data.tar.*; rm -f data.tar.* control.tar.* debian-binary)
done
P="$W/t/data/data/com.termux/files/usr"; L="$W/apk/lib/$ABI"
cp "$P/bin/proot" "$L/libproot.so"; cp "$P/libexec/proot/loader" "$L/libloader.so"; cp -L "$P/lib/libtalloc.so.2" "$L/libtalloc.so"; cp "$P/lib/libandroid-shmem.so" "$L/"
NDK="${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* | sort -V | tail -1)}"; "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/$ARCH-linux-android30-clang" -O2 -Wall -fPIE -pie -Wl,-z,max-page-size=16384 "$HERE/box.c" -o "$L/libbox.so"; "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/$ARCH-linux-android30-clang" -O2 -Wall -shared -fPIC -Wl,-z,max-page-size=16384 "$HERE/iso.c" -o "$L/libiso.so"; cp "$HERE/attack.c" "$W/apk/assets/attack.bin"
# 安装包里的库名必须以 .so 结尾；长度不变，只把名字的尾巴清零
python3 - "$L/libproot.so" "$L/libtalloc.so" <<'P'
import sys
for f in sys.argv[1:]:
    b=open(f,'rb').read(); n=b'libtalloc.so.2\0'; assert n in b,f; open(f,'wb').write(b.replace(n,b'libtalloc.so\0\0\0'))
P
readelf -d "$L/libproot.so" | grep NEEDED
if [ "${ROOTFS:-alpine}" = ubuntu ]; then
  U=https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release; D=$([ "$ARCH" = aarch64 ] && echo arm64 || echo amd64); curl -fsSL "$U/SHA256SUMS" -o "$W/y"
  read -r s f < <(grep "base-$D.tar.gz" "$W/y" | tr -d '*' | sort -k2 -V | tail -1); curl -fsSL "$U/$f" -o "$W/apk/assets/rootfs.bin"; echo "$s  $W/apk/assets/rootfs.bin" | sha256sum -c -
else
curl -fsSL "$A/latest-releases.yaml" -o "$W/y"; M=$(grep -oE "alpine-minirootfs-[0-9.]+-$ARCH.tar.gz" "$W/y" | sort -u | tail -1)
curl -fsSL "$A/$M" -o "$W/apk/assets/rootfs.bin"; curl -fsSL "$A/$M.sha256" | awk -v f="$W/apk/assets/rootfs.bin" '{print $1"  "f}' | sha256sum -c -
fi
javac -nowarn --release 8 -cp "$JAR" -d "$W/cls" "$HERE"/src/app/fds/linuxprobe/*.java
"$BT/d8" --lib "$JAR" --min-api 26 --output "$W/apk" $(find "$W/cls" -name '*.class')
keytool -genkeypair -keystore "$W/k" -storepass android -keypass android -alias k -keyalg RSA -keysize 2048 -validity 7 -dname "CN=FDS Probe"
mkdir -p "$W/res/values"; echo '<resources><string name="app_name">FDS Linux Probe</string></resources>' > "$W/res/values/strings.xml"; "$BT/aapt2" compile --dir "$W/res" -o "$W/res.zip"
for t in 28 36; do
  "$BT/aapt2" link -o "$W/$t.apk" -I "$JAR" --manifest "$HERE/AndroidManifest.xml" --min-sdk-version 26 --target-sdk-version $t "$W/res.zip"
  (cd "$W/apk"; zip -qr "$W/$t.apk" classes.dex lib assets); "$BT/zipalign" -f -P 16 4 "$W/$t.apk" "$W/a$t.apk"
  "$BT/apksigner" sign --ks "$W/k" --ks-pass pass:android --out "$OUT/probe-$t.apk" "$W/a$t.apk"
done
ls -l "$OUT"/*.apk
