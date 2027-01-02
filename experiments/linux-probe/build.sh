#!/usr/bin/env bash
# 用法：build.sh <x86_64|aarch64> <输出目录>。做两个安装包，只有目标版本不同（28 和 36）。
set -euo pipefail
ARCH="$1"; OUT="$(mkdir -p "$2"; cd "$2"; pwd)"; HERE="$(cd "$(dirname "$0")"; pwd)"; W="$(mktemp -d)"
SDK="${ANDROID_HOME:-/usr/local/lib/android/sdk}"; BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"; JAR="$SDK/platforms/android-36/android.jar"
ABI=$([ "$ARCH" = aarch64 ] && echo arm64-v8a || echo x86_64); A=https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/$ARCH
mkdir -p "$W/apk/lib/$ABI" "$W/apk/assets" "$W/cls"
L="$W/apk/lib/$ABI"; NDK="${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* | sort -V | tail -1)}"; bash "$HERE/../../native/linux/build.sh" "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin" "$ARCH" "$L"; cp "$HERE/attack.c" "$W/apk/assets/attack.bin"
if [ "${ROOTFS:-alpine}" = ubuntu ]; then
  U=https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release; D=$([ "$ARCH" = aarch64 ] && echo arm64 || echo amd64); curl -fsSL "$U/SHA256SUMS" -o "$W/y"
  read -r s f < <(grep "base-$D.tar.gz" "$W/y" | tr -d '*' | sort -k2 -V | tail -1); curl -fsSL "$U/$f" -o "$W/apk/assets/rootfs.bin"; echo "$s  $W/apk/assets/rootfs.bin" | sha256sum -c -
else
curl -fsSL "$A/latest-releases.yaml" -o "$W/y"; M=$(grep -oE "alpine-minirootfs-[0-9.]+-$ARCH.tar.gz" "$W/y" | sort -u | tail -1)
curl -fsSL "$A/$M" -o "$W/apk/assets/rootfs.bin"; curl -fsSL "$A/$M.sha256" | awk -v f="$W/apk/assets/rootfs.bin" '{print $1"  "f}' | sha256sum -c -
fi
javac -nowarn --release 8 -cp "$JAR" -d "$W/cls" $(find "$HERE/src" -name "*.java") "$HERE/../../app/src/main/java/app/fds/linux/LinuxNative.java"
"$BT/d8" --lib "$JAR" --min-api 26 --output "$W/apk" $(find "$W/cls" -name '*.class')
keytool -genkeypair -keystore "$W/k" -storepass android -keypass android -alias k -keyalg RSA -keysize 2048 -validity 7 -dname "CN=FDS Probe"
mkdir -p "$W/res/values"; echo '<resources><string name="app_name">FDS Linux Probe</string></resources>' > "$W/res/values/strings.xml"; "$BT/aapt2" compile --dir "$W/res" -o "$W/res.zip"
for t in 28 36; do
  "$BT/aapt2" link -o "$W/$t.apk" -I "$JAR" --manifest "$HERE/AndroidManifest.xml" --min-sdk-version 26 --target-sdk-version $t "$W/res.zip"
  (cd "$W/apk"; zip -qr "$W/$t.apk" classes.dex lib assets); "$BT/zipalign" -f -P 16 4 "$W/$t.apk" "$W/a$t.apk"
  "$BT/apksigner" sign --ks "$W/k" --ks-pass pass:android --out "$OUT/probe-$t.apk" "$W/a$t.apk"
done
ls -l "$OUT"/*.apk
