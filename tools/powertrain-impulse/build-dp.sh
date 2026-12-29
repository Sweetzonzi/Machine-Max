#!/usr/bin/env bash
# Build only in a temporary tree. No installation into Spark-Core or Maven Local.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
mm="$(cd "$here/../.." && pwd)"
lbj="${LBJ_ROOT:-$mm/../Libbulletjme}"
spark="${SPARK_ROOT:-$mm/../Spark-Core}"
dest="${OUT_DIR:-$mm/build/axle-native}"
commit=f06cb29c87745558de04482e716a4aff7238807d
target="${1:-desktop}"
jobs="${JOBS:-6}"
case "$target" in
    android|android-lab) ndk="${ANDROID_NDK_ROOT:?Set ANDROID_NDK_ROOT to NDK r30}" ;;
    desktop) jdk="${JAVA_HOME:?Set JAVA_HOME to a native JDK 21}" ;;
    *) echo "Usage: bash $0 [desktop|android|android-lab]" >&2; exit 2 ;;
esac
mkdir -p "$dest"
dest="$(cd "$dest" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
git -C "$lbj" archive "$commit" src/main/native Android.mk Application.mk LICENSE | tar -xf - -C "$work"
src="$work/src/main/native"
cd "$work"
if [[ "$target" != android ]]; then
    # Same two patches as the Windows lab. The Android-only DP build uses unmodified upstream sources.
    for patch in "$spark/tools/native/libbulletjme-compound-contact-tolerance.patch" "$here/axle-hooks.patch"; do
        tr -d '\r' < "$patch" | git apply --no-index -
    done
    cp "$here/AxleRows.inl" "$src/bullet3/BulletDynamics/ConstraintSolver/"
fi
if [[ "$target" == android* ]]; then
    abis=(arm64-v8a armeabi-v7a x86_64)
    "$ndk/ndk-build" -j"$jobs" NDK_PROJECT_PATH="$work" APP_BUILD_SCRIPT="$work/Android.mk" \
        NDK_APPLICATION_MK="$work/Application.mk" APP_ABI="${abis[*]}" APP_PLATFORM=android-24 \
        APP_CPPFLAGS=-DBT_USE_DOUBLE_PRECISION APP_OPTIM=release
    root="$dest/android-dp"
    [[ "$target" == android-lab ]] && root="$dest/android-lab"
    for abi in "${abis[@]}"; do
        dir="$root/natives/bullet_dp/android/$abi"
        mkdir -p "$dir"
        cp "libs/$abi/libbulletjme.so" "$dir/"
    done
    cp LICENSE "$root/"
    echo "$root"
    exit 0
fi
case "$(uname -s)" in
    Linux) os=linux; lib=libaxle-probe.so; link=(-shared -Wl,-z,defs -pthread) ;;
    Darwin) os=darwin; lib=libaxle-probe.dylib; link=(-dynamiclib) ;;
    *) echo 'Use build-native.ps1 for Windows.' >&2; exit 2 ;;
esac
test -r "$jdk/include/$os/jni_md.h" || { echo "Invalid JDK for $os" >&2; exit 2; }
compiler=("${CXX:-c++}")
if [[ "$os" == linux && -n "${MM_LINUX_SYSROOT:-}" ]]; then
    # build-linux-dp.sh passes a complete target sysroot. Use it for both compilation and linking.
    compiler+=("--target=${MM_LINUX_TRIPLE:?}" "--sysroot=$MM_LINUX_SYSROOT" "--gcc-toolchain=$MM_LINUX_SYSROOT/usr")
    link+=(-fuse-ld=lld)
fi
mkdir obj
cd obj
# The Windows script checks the same invariant before compiling all translation units into one directory.
find "$src" -name '*.cpp' -exec basename {} \; | sort | uniq -d > duplicates
if [[ -s duplicates ]]; then cat duplicates >&2; exit 1; fi
find "$src" -name '*.cpp' -print0 | xargs -0 -n 1 -P "$jobs" "${compiler[@]}" -std=c++17 -fPIC -O2 -DNDEBUG \
    -DBT_USE_DOUBLE_PRECISION -I"$jdk/include" -I"$jdk/include/$os" -I"$src/bullet3" -I"$src/bullet3/LinearMath" \
    -I"$src/bullet3/BulletDynamics/Featherstone" -I"$src/v-hacd/public" -I"$src/v-hacd/inc" -I"$src/glue" -c
"${compiler[@]}" "${link[@]}" -o "$lib" ./*.o
cp "$lib" "$dest/$lib"
echo "Axle experiment only $dest/$lib"
