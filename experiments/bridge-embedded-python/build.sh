#!/usr/bin/env bash
# S2.1: build a fixed upstream commit, run synthetic Linux tests, link Android ABIs.
# Nothing is downloaded or executed by FDS at runtime. Temporary outputs are not APKs.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
revision=647c8b96cae7e202c7a020395b7cfe65e5b8ce04
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
upstream="$tmp/upstream"
git init -q "$upstream"
git -C "$upstream" remote add origin https://github.com/micropython/micropython.git
git -C "$upstream" fetch --no-tags --depth=1 origin "$revision"
git -C "$upstream" checkout --detach FETCH_HEAD
test "$(git -C "$upstream" rev-parse HEAD)" = "$revision"
test -f "$upstream/LICENSE"

build_one() {
    local name="$1" compiler="$2" mode="$3"
    local work="$tmp/$name"
    mkdir "$work"
    cp "$here/mpconfigport.h" "$work/"
    printf 'MICROPYTHON_TOP = %s\ninclude $(MICROPYTHON_TOP)/ports/embed/embed.mk\n' "$upstream" > "$work/Makefile"
    # Run qstr and module generation with the respective target preprocessor.
    make -C "$work" CC="$compiler" -j2
    local embed="$work/micropython_embed"
    test -f "$embed/genhdr/qstrdefs.generated.h"
    # Build exactly the official example's generated C source layout, except stdout.
    local -a src=()
    mapfile -t src < <(find "$embed/py" "$embed/port" "$embed/shared/runtime" -type f -name '*.c' ! -name mphalport.c | LC_ALL=C sort)
    test "${#src[@]}" -gt 50
    local -a flags=(-std=gnu11 -O2 -g0 -DNDEBUG -fPIC -fno-common -I"$work" -I"$embed" -I"$embed/port" -I"$here")
    if [[ "$mode" == host ]]; then
        "$compiler" "${flags[@]}" "$here/runtime.c" "$here/smoke.c" "${src[@]}" -lm -o "$work/smoke"
        for test in arithmetic output exception heap no-files no-network; do
            timeout 15 "$work/smoke" "$test"
            printf 'PASS host %s\n' "$test"
        done
    else
        "$compiler" "${flags[@]}" -shared -Wl,--no-undefined -Wl,-z,relro,-z,now \
            "$here/runtime.c" "$here/jni.c" "${src[@]}" -lm -o "$work/libfds_embed_python.so"
        "$ndk/bin/llvm-readelf" -h "$work/libfds_embed_python.so"
        "$ndk/bin/llvm-readelf" -h "$work/libfds_embed_python.so" | grep -Eq "$([[ "$name" == arm64-v8a ]] && printf AArch64 || printf 'X86-64|Advanced Micro Devices X86-64')"
        "$ndk/bin/llvm-nm" -D --defined-only "$work/libfds_embed_python.so" | grep -E ' fds_compute_once$'
        "$ndk/bin/llvm-nm" -D --defined-only "$work/libfds_embed_python.so" | grep -E ' Java_app_fds_core_isolation_EmbeddedPythonRuntime_executeNative$'
        printf 'PASS Android %s link (not device execution)\n' "$name"
    fi
}

build_one host "$(command -v cc)" host
if [[ "${1:-}" == --android || "${1:-}" == --android-package ]]; then
    sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    test -n "$sdk"
    ndk="$sdk/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64"
    test -x "$ndk/bin/aarch64-linux-android30-clang"
    test -x "$ndk/bin/x86_64-linux-android30-clang"
    build_one arm64-v8a "$ndk/bin/aarch64-linux-android30-clang" android
    build_one x86_64 "$ndk/bin/x86_64-linux-android30-clang" android
    if [[ "${1:-}" == --android-package ]]; then
        package_dir="$here/../../app/build/generated/fdsEmbeddedPython"
        # Only a new generated directory; no overwriting or deleting existing build outputs.
        test ! -e "$package_dir" && test ! -L "$package_dir"
        mkdir -p "$package_dir/jniLibs/arm64-v8a" "$package_dir/jniLibs/x86_64" "$package_dir/assets/licenses"
        for abi in arm64-v8a x86_64; do
            cp "$tmp/$abi/libfds_embed_python.so" "$package_dir/jniLibs/$abi/"
        done
        cp "$upstream/LICENSE" "$package_dir/assets/licenses/MicroPython-LICENSE.txt"
        # 贴图编解码组件（libktx）放进同一个生成目录，一起打进正式包
        bash "$here/../ktx-codec/build.sh" android "$package_dir/jniLibs/arm64-v8a"
        mv "$package_dir/jniLibs/arm64-v8a/licenses/libktx-LICENSES.txt" "$package_dir/assets/licenses/"
        rmdir "$package_dir/jniLibs/arm64-v8a/licenses"
        printf 'PASS prepared test-only APK inputs and license\n'
    fi
fi
