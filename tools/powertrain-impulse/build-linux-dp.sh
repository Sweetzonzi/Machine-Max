#!/usr/bin/env bash
# Build the DP axle probe on Linux x86-64 (including WSL2) against a private glibc 2.28 sysroot.
# Only verified .deb files are cached. Nothing is installed into the host OS or Spark-Core.
set -euo pipefail
export LC_ALL=C
here="$(cd "$(dirname "$0")" && pwd)"
out="${OUT_DIR:-$here/../../build/axle-native/linux-dp}"
spark="${SPARK_ROOT:-$here/../../../Spark-Core}"
source "$spark/tools/native/linux-sysroot.sh"
case "${1:-x86_64}" in
    x86_64|arm64) arches=("${1:-x86_64}") ;;
    all) arches=(x86_64 arm64) ;;
    *) echo "Usage: bash $0 [x86_64|arm64|all]" >&2; exit 2 ;;
esac
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
prepare_linux_host "$work"
for arch in "${arches[@]}"; do
    prepare_linux_target "$arch"
    export MM_LINUX_TRIPLE="$triple" MM_LINUX_SYSROOT="$sys"
    OUT_DIR="$work/$arch" bash "$here/build-dp.sh" desktop
    so="$work/$arch/libaxle-probe.so"
    clang "--target=$triple" "--sysroot=$sys" "--gcc-toolchain=$sys/usr" -fuse-ld=lld \
        -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" "$here/linux-load.c" -ldl -o "$work/load-$arch"
    "${runner[@]}" "$sys/lib/$triple/ld-2.28.so" --inhibit-cache \
        --library-path "$sys/lib/$triple:$sys/usr/lib/$triple" "$work/load-$arch" "$so" |
        tee "$work/$arch/load.log"
    readelf -W --dyn-syms "$so" | awk '/ UND /{print $8}' |
        grep -oE '(GLIBCXX|GLIBC|GCC|CXXABI)_[.0-9]+' | sort -uV > "$work/$arch/versions.txt"
    mkdir -p "$out/$arch"
    cp "$so" "$work/$arch/load.log" "$work/$arch/versions.txt" "$out/$arch/"
    sha256sum "$out/$arch/libaxle-probe.so"
done
