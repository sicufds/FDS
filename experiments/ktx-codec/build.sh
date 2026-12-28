#!/usr/bin/env bash
# 把固定版本的 Khronos libktx 和 codec.cpp 编成 libfds_ktx.so。
#   build.sh host <输出目录>      给电脑上的单元测试用（需要 JAVA_HOME）
#   build.sh android <输出目录>   arm64 手机用（需要 ANDROID_HOME 里的 NDK 27.2.12479018）
# 源码固定到 v4.4.2 的提交号；手机上不下载、不运行任何东西。
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
mode="$1"; mkdir -p "$2"; dest="$(cd "$2" && pwd)"
revision=4d6fc70eaf62ad0558e63e8d97eb9766118327a6
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
up="$tmp/up"
export GIT_LFS_SKIP_SMUDGE=1
git init -q "$up"
git -C "$up" remote add origin https://github.com/KhronosGroup/KTX-Software.git
git -C "$up" sparse-checkout set --no-cone '/LICENSE.md' '/LICENSES/' '/include/' '/lib/' '/other_include/' '/utils/' '/external/astc-encoder/LICENSE.txt' '/external/astc-encoder/Source/*' \
    '/external/basisu/LICENSE' '/external/basisu/encoder/' '/external/basisu/transcoder/' '/external/basisu/zstd/' '/external/dfdutils/' '/external/etcdec/'
git -C "$up" fetch -q --no-tags --depth=1 --filter=blob:none origin "$revision"
git -C "$up" checkout -q --detach FETCH_HEAD
test "$(git -C "$up" rev-parse HEAD)" = "$revision"

if [[ "$mode" == android ]]; then
    ndk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin"
    cc="$ndk/aarch64-linux-android30-clang"; cxx="$ndk/aarch64-linux-android30-clang++"
    arch=(-DASTCENC_SVE=0 -DASTCENC_NEON=1 -DASTCENC_SSE=0 -DASTCENC_AVX=0 -DASTCENC_POPCNT=0 -DASTCENC_F16C=0)
    link=(-static-libstdc++ -Wl,-z,max-page-size=16384 -llog); jni=()
else
    cc=cc; cxx=c++
    arch=(-DASTCENC_SVE=0 -DASTCENC_NEON=0 -DASTCENC_SSE=20 -DASTCENC_AVX=0 -DASTCENC_POPCNT=0 -DASTCENC_F16C=0)
    link=(-pthread); jni=(-I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux")
fi
x="$up/external"
flags=(-O2 -g0 -DNDEBUG -fPIC -fvisibility=hidden -ffunction-sections -fdata-sections -ffp-contract=off -fno-strict-aliasing -w
    -DLIBKTX -DKTX_API= -DSUPPORT_SOFTWARE_ETC_UNPACK=1 -DKTX_FEATURE_KTX1 -DKTX_FEATURE_KTX2 -DKTX_FEATURE_WRITE -DKTX_OMIT_VULKAN=1
    -DBASISD_SUPPORT_KTX2_ZSTD=0 -DBASISD_SUPPORT_KTX2=1 -DBASISU_SUPPORT_SSE=0 -DBASISU_SUPPORT_OPENCL=0 "${arch[@]}"
    -I"$up/include" -I"$up/lib" -I"$up/other_include" -I"$up/utils" -I"$x" -I"$x/basisu" -I"$x/basisu/transcoder" -I"$x/basisu/zstd" -I"$x/astc-encoder/Source" -I"$x/dfdutils" "${jni[@]}")
src=("$here/codec.cpp")
for f in astc_codec.cpp basis_encode.cpp basis_transcode.cpp miniz_wrapper.cpp checkheader.c etcunpack.cxx filestream.c glformat_str.c hashlist.c info.c memstream.c strings.c swap.c \
    texture.c texture1.c texture2.c vkformat_check.c vkformat_check_variant.c vkformat_str.c vkformat_typesize.c writer1.c writer2.c; do src+=("$up/lib/$f"); done
src+=("$x/etcdec/etcdec.cxx" "$x/basisu/transcoder/basisu_transcoder.cpp" "$x/basisu/zstd/zstd.c")
for f in createdfd colourspaces interpretdfd printdfd queries vk2dfd; do src+=("$x/dfdutils/$f.c"); done
for f in "$x"/basisu/encoder/*.cpp; do src+=("$f"); done
for f in "$x"/astc-encoder/Source/astcenc_*.cpp; do src+=("$f"); done
mkdir "$tmp/o" "$tmp/gen"
# 官方由 CMake 生成的版本号，会写进 KTX2 的 KTXwriter 一栏
printf '#define LIBKTX_VERSION v4.4.2\n#define LIBKTX_DEFAULT_VERSION v4.4.2\n' > "$tmp/gen/version.h"
flags+=(-I"$tmp/gen")
compile() {
    local f="$1" o="$2"; shift 2
    if [[ "$f" == *.c ]]; then "$CC" -std=gnu11 "$@" -c "$f" -o "$o"; else "$CXX" -std=c++17 "$@" -c "$f" -o "$o"; fi
}
CC="$cc"; CXX="$cxx"
pids=(); n=0
for f in "${src[@]}"; do
    compile "$f" "$tmp/o/$n.o" "${flags[@]}" & pids+=($!); n=$((n + 1))
    if (( ${#pids[@]} >= $(nproc) )); then wait "${pids[0]}"; pids=("${pids[@]:1}"); fi
done
for p in "${pids[@]}"; do wait "$p"; done
"$cxx" -shared -Wl,--no-undefined -Wl,-z,relro,-z,now -Wl,--gc-sections -Wl,--exclude-libs,ALL -s "$tmp"/o/*.o "${link[@]}" -lm -o "$dest/libfds_ktx.so"
nm -D --defined-only "$dest/libfds_ktx.so" | grep ' Java_app_fds_tools_game_TextureCodec_decode0$'
mkdir -p "$dest/licenses"
{ cat "$up/LICENSE.md"; for f in "$up"/LICENSES/*.txt "$x/astc-encoder/LICENSE.txt" "$x/basisu/LICENSE"; do printf '\n\n==== %s ====\n\n' "$(basename "$f")"; cat "$f"; done; } > "$dest/licenses/libktx-LICENSES.txt"
printf 'PASS libfds_ktx %s %s bytes\n' "$mode" "$(stat -c %s "$dest/libfds_ktx.so")"
