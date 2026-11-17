#!/usr/bin/env bash
# Common Android NDK cross-compilation environment and helper functions for FrogPond.
# Target: Android API 30+ (Android 11+), 16 KB page alignment, static sysroot archives (.a).
set -euo pipefail

LILYPOND_ANDROID_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$LILYPOND_ANDROID_DIR/../.." && pwd)"

export ABI="${ABI:-arm64-v8a}"
export ANDROID_API="${ANDROID_API:-30}"
export ANDROID_NDK_VERSION="${ANDROID_NDK_VERSION:-r27c}"
export LILYPOND_VERSION="${LILYPOND_VERSION:-2.24.4}"
export GUILE_VERSION="${GUILE_VERSION:-3.0.11}"

case "$ABI" in
  arm64-v8a)
    export TARGET_TRIPLE="aarch64-linux-android"
    export NDK_TRIPLE="aarch64-linux-android${ANDROID_API}"
    export GUILE_TARGET_TRIPLE="aarch64-linux-gnu"
    export MESON_CPU_FAMILY="aarch64"
    export MESON_CPU="aarch64"
    export ELF_MACHINE_EXPECTED="AArch64"
    ;;
  x86_64)
    export TARGET_TRIPLE="x86_64-linux-android"
    export NDK_TRIPLE="x86_64-linux-android${ANDROID_API}"
    export GUILE_TARGET_TRIPLE="x86_64-linux-gnu"
    export MESON_CPU_FAMILY="x86_64"
    export MESON_CPU="x86_64"
    export ELF_MACHINE_EXPECTED="Advanced Micro Devices X86-64"
    ;;
  *)
    echo "Error: Unsupported ABI '$ABI' (expected arm64-v8a or x86_64)" >&2
    exit 1
    ;;
esac

export BUILD_ROOT="${BUILD_ROOT:-$PROJECT_ROOT/build/lilypond-android}"
export SYSROOT="$BUILD_ROOT/sysroot/$ABI"
export STAMP_DIR="$SYSROOT/.stamps"
export HOST_PREFIX="$BUILD_ROOT/host"
export SRC_CACHE="$BUILD_ROOT/sources"
export BUILD_WORK="$BUILD_ROOT/work/$ABI"
export DIST_DIR="$BUILD_ROOT/dist/$ABI"
export NDK_CACHE_DIR="$BUILD_ROOT/ndk"

mkdir -p \
  "$SYSROOT/include" \
  "$SYSROOT/lib/pkgconfig" \
  "$SYSROOT/share/pkgconfig" \
  "$SYSROOT/bin" \
  "$STAMP_DIR" \
  "$HOST_PREFIX/bin" \
  "$SRC_CACHE" \
  "$BUILD_WORK" \
  "$DIST_DIR" \
  "$NDK_CACHE_DIR"

ensure_android_ndk() {
  # 1. Explicit ANDROID_NDK_ROOT / ANDROID_NDK_HOME if valid
  local candidate="${ANDROID_NDK_ROOT:-${ANDROID_NDK_HOME:-}}"
  if [[ -n "$candidate" && -d "$candidate/toolchains/llvm/prebuilt/linux-x86_64" ]]; then
    export ANDROID_NDK_ROOT="$candidate"
    echo "==> Using Android NDK at $ANDROID_NDK_ROOT"
    return 0
  fi

  # 2. Pre-installed NDK r27c (27.2.12479018) on GitHub Actions Ubuntu runners
  local sdk_root="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
  if [[ -d "$sdk_root/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64" ]]; then
    export ANDROID_NDK_ROOT="$sdk_root/ndk/27.2.12479018"
    echo "==> Using pre-installed Android NDK r27c at $ANDROID_NDK_ROOT"
    return 0
  fi

  # 3. Download and cache official Android NDK r27c from dl.google.com
  local cached_ndk="$NDK_CACHE_DIR/android-ndk-${ANDROID_NDK_VERSION}"
  if [[ ! -d "$cached_ndk/toolchains/llvm/prebuilt/linux-x86_64" ]]; then
    local zip_path="$NDK_CACHE_DIR/android-ndk-${ANDROID_NDK_VERSION}-linux.zip"
    echo "==> Downloading Android NDK ${ANDROID_NDK_VERSION} from dl.google.com..."
    curl -fL --retry 3 \
      "https://dl.google.com/android/repository/android-ndk-${ANDROID_NDK_VERSION}-linux.zip" \
      -o "$zip_path"
    unzip -q "$zip_path" -d "$NDK_CACHE_DIR"
    rm -f "$zip_path"
  fi
  export ANDROID_NDK_ROOT="$cached_ndk"
  echo "==> Using cached Android NDK at $ANDROID_NDK_ROOT"
}

setup_ndk_toolchain() {
  ensure_android_ndk
  export TOOLCHAIN="$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64"
  if [[ ! -d "$TOOLCHAIN/bin" ]]; then
    echo "Error: NDK LLVM toolchain not found at $TOOLCHAIN/bin" >&2
    exit 1
  fi

  export BUILD_TRIPLE="${BUILD_TRIPLE:-$(gcc -dumpmachine 2>/dev/null || echo x86_64-linux-gnu)}"
  export PATH="$HOST_PREFIX/bin:$TOOLCHAIN/bin:$PATH"
  export REAL_CC="$TOOLCHAIN/bin/${NDK_TRIPLE}-clang"
  export REAL_CXX="$TOOLCHAIN/bin/${NDK_TRIPLE}-clang++"
  export CC="$HOST_PREFIX/bin/${NDK_TRIPLE}-clang-sysroot"
  export CXX="$HOST_PREFIX/bin/${NDK_TRIPLE}-clang++-sysroot"

  # Wrap target NDK Clang with LIBRARY_PATH and C_INCLUDE_PATH scoped strictly to target invocations
  # so Meson's `clang --print-search-dirs` / `find_library('iconv')` / `find_library('intl')`
  # discover $SYSROOT/lib/*.a and $SYSROOT/include/*.h without polluting host `gcc` (CC_FOR_BUILD).
  cat > "$CC" <<EOF
#!/usr/bin/env bash
export LIBRARY_PATH="$SYSROOT/lib\${LIBRARY_PATH:+:\$LIBRARY_PATH}"
export C_INCLUDE_PATH="$SYSROOT/include\${C_INCLUDE_PATH:+:\$C_INCLUDE_PATH}"
exec "$REAL_CC" "\$@"
EOF
  chmod 0755 "$CC"

  cat > "$CXX" <<EOF
#!/usr/bin/env bash
export LIBRARY_PATH="$SYSROOT/lib\${LIBRARY_PATH:+:\$LIBRARY_PATH}"
export C_INCLUDE_PATH="$SYSROOT/include\${C_INCLUDE_PATH:+:\$C_INCLUDE_PATH}"
export CPLUS_INCLUDE_PATH="$SYSROOT/include\${CPLUS_INCLUDE_PATH:+:\$CPLUS_INCLUDE_PATH}"
exec "$REAL_CXX" "\$@"
EOF
  chmod 0755 "$CXX"

  export CPP="$CC -E"
  export AR="$TOOLCHAIN/bin/llvm-ar"
  export AS="$TOOLCHAIN/bin/llvm-as"
  export LD="$TOOLCHAIN/bin/ld.lld"
  export RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
  export STRIP="$TOOLCHAIN/bin/llvm-strip"
  export NM="$TOOLCHAIN/bin/llvm-nm"
  export OBJCOPY="$TOOLCHAIN/bin/llvm-objcopy"
  export OBJDUMP="$TOOLCHAIN/bin/llvm-objdump"
  export READELF="$TOOLCHAIN/bin/llvm-readelf"

  export COMMON_CFLAGS="-O2 -fPIC -ffunction-sections -fdata-sections -Wno-error=format-security -Wno-error=format-nonliteral -I$SYSROOT/include"
  export COMMON_CXXFLAGS="$COMMON_CFLAGS"
  export COMMON_CPPFLAGS="-I$SYSROOT/include"
  export COMMON_LDFLAGS="-L$SYSROOT/lib -Wl,--gc-sections -Wl,-z,max-page-size=16384"
  export CXX_STATIC_LIBSTDCPP="-static-libstdc++"

  export CFLAGS="$COMMON_CFLAGS"
  export CXXFLAGS="$COMMON_CXXFLAGS"
  export CPPFLAGS="$COMMON_CPPFLAGS"
  export LDFLAGS="$COMMON_LDFLAGS"

  # Force --static so Autotools PKG_CHECK_MODULES includes Libs.private for static .a archives.
  export PKG_CONFIG="pkg-config --static"
  export PKG_CONFIG_PATH="$SYSROOT/lib/pkgconfig:$SYSROOT/share/pkgconfig"
  export PKG_CONFIG_LIBDIR="$PKG_CONFIG_PATH"
  export NPROC="${NPROC:-$(nproc 2>/dev/null || echo 4)}"
}

fetch_source() {
  local name="$1"
  local url="$2"
  local filename="$3"
  local fallback_url="${4:-}"
  local out="$SRC_CACHE/$filename"
  if [[ -f "$out" ]]; then
    echo "==> [$name] Using cached source archive: $out"
    return 0
  fi
  echo "==> [$name] Downloading $url..."
  if ! curl -fL --retry 3 --connect-timeout 20 "$url" -o "$out.tmp"; then
    if [[ -z "$fallback_url" ]]; then
      rm -f "$out.tmp"
      return 1
    fi
    echo "==> [$name] Primary mirror failed; retrying fallback $fallback_url..."
    # Explicit returns keep this correct even when called from an `if` (where errexit is suspended).
    if ! curl -fL --retry 3 --connect-timeout 20 "$fallback_url" -o "$out.tmp"; then
      rm -f "$out.tmp"
      return 1
    fi
  fi
  mv "$out.tmp" "$out"
}

# Runs a command in a pristine *host* (build machine) environment: the Android NDK compilers,
# target CFLAGS/LDFLAGS, sysroot pkg-config paths, and ABI variable cannot leak into host builds
# such as the native GUILE_FOR_BUILD toolchain.
run_host_env() {
  env -i \
    HOME="${HOME:-/tmp}" \
    PATH="$HOST_PREFIX/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin" \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    TERM=dumb \
    SHELL=/bin/bash \
    TMPDIR="${TMPDIR:-/tmp}" \
    "$@"
}

# Prints the tail of an Autotools config.log so CI logs show *why* ./configure failed.
dump_config_log() {
  local log="${1:-config.log}"
  if [[ -f "$log" ]]; then
    echo "==> Last 150 lines of $log:" >&2
    tail -n 150 "$log" >&2 || true
  else
    echo "==> No config.log found at $log" >&2
  fi
}

# Runs a parallel make; on failure, retries serially with V=1 so the first real error is
# readable in CI logs (and so a rare parallel-build race does not fail the whole job).
# Usage: run_make_with_serial_retry <label> <make-command...> [make args...]
run_make_with_serial_retry() {
  local label="$1"
  shift
  if ! "$@" -j"$NPROC"; then
    echo "==> Parallel make for $label failed; retrying serially (V=1) for clear diagnostics..." >&2
    "$@" -j1 V=1
  fi
}

extract_source() {
  local archive="$1"
  local dest_dir="$2"
  rm -rf "$dest_dir"
  mkdir -p "$dest_dir"
  tar -xf "$archive" -C "$dest_dir" --strip-components=1
}

# Unsets ABI while invoking GNU Autotools ./configure so Android's ABI=arm64-v8a
# never collides with package-internal ABI variables (such as GMP's ABI=64).
run_autotools_configure() {
  env -u ABI ./configure \
    --host="$TARGET_TRIPLE" \
    --build="$BUILD_TRIPLE" \
    --prefix="$SYSROOT" \
    --enable-static \
    --disable-shared \
    "$@"
}

# Removes Libtool .la files from $SYSROOT/lib so hardcoded build paths cannot poison downstream links.
clean_libtool_la_files() {
  rm -f "$SYSROOT/lib"/*.la
}

is_step_done() {
  local step="$1"
  [[ -f "$STAMP_DIR/${step}.done" ]]
}

mark_step_done() {
  local step="$1"
  date -u +"%Y-%m-%dT%H:%M:%SZ" > "$STAMP_DIR/${step}.done"
}

write_meson_cross_file() {
  local cross_file="${1:-$BUILD_WORK/meson-cross-$ABI.ini}"
  cat > "$cross_file" <<EOF
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$AR'
strip = '$STRIP'
ranlib = '$RANLIB'
pkgconfig = 'pkg-config'

[built-in options]
c_args = ['-O2', '-fPIC', '-ffunction-sections', '-fdata-sections', '-Wno-error=format-security', '-Wno-error=format-nonliteral', '-I$SYSROOT/include']
cpp_args = ['-O2', '-fPIC', '-ffunction-sections', '-fdata-sections', '-Wno-error=format-security', '-Wno-error=format-nonliteral', '-I$SYSROOT/include']
c_link_args = ['-L$SYSROOT/lib', '-Wl,--gc-sections', '-Wl,-z,max-page-size=16384']
cpp_link_args = ['-L$SYSROOT/lib', '-Wl,--gc-sections', '-Wl,-z,max-page-size=16384', '-static-libstdc++']

[properties]
needs_exe_wrapper = true
growing_stack = false
have_c99_vsnprintf = true
have_c99_snprintf = true
have_unix98_printf = true
pkg_config_libdir = '$SYSROOT/lib/pkgconfig:$SYSROOT/share/pkgconfig'

[host_machine]
system = 'android'
cpu_family = '$MESON_CPU_FAMILY'
cpu = '$MESON_CPU'
endian = 'little'
EOF
  echo "$cross_file"
}

run_meson_setup() {
  local build_dir="$1"
  local src_dir="$2"
  shift 2
  local cross_file
  cross_file="$(write_meson_cross_file)"
  rm -rf "$build_dir"
  env -u ABI meson setup "$build_dir" "$src_dir" \
    --cross-file="$cross_file" \
    --prefix="$SYSROOT" \
    --libdir="lib" \
    --buildtype=release \
    --default-library=static \
    "$@"
}

verify_elf_bionic_and_16k() {
  local elf_path="$1"
  echo "==> Verifying ELF headers for $elf_path..."
  if [[ ! -f "$elf_path" ]]; then
    echo "Error: Binary not found at $elf_path" >&2
    exit 1
  fi

  local header_info
  header_info="$("$READELF" -W -h -l -d "$elf_path")"

  if ! grep -q "$ELF_MACHINE_EXPECTED" <<<"$header_info"; then
    echo "Error: Expected machine '$ELF_MACHINE_EXPECTED' in $elf_path" >&2
    echo "$header_info" >&2
    exit 1
  fi

  if ! grep -q "/system/bin/linker64" <<<"$header_info"; then
    echo "Error: Expected Android Bionic interpreter /system/bin/linker64 in $elf_path" >&2
    echo "$header_info" >&2
    exit 1
  fi

  if ! grep -q "Shared library: \[libc.so\]" <<<"$header_info"; then
    echo "Error: Expected DT_NEEDED [libc.so] in $elf_path" >&2
    echo "$header_info" >&2
    exit 1
  fi

  if ! grep -E "LOAD.*(0x0*4000|0x0*10000)$" <<<"$header_info" >/dev/null; then
    echo "Error: Expected >= 16 KB (0x4000) LOAD segment alignment in $elf_path" >&2
    echo "$header_info" >&2
    exit 1
  fi

  echo "==> ELF verification passed: Bionic /system/bin/linker64 + >= 16 KB page alignment."
}

compile_and_verify_c_smoke() {
  local name="$1"
  local src_file="$2"
  shift 2
  local out_bin="$BUILD_WORK/smoke-${name}"
  echo "==> [$name] Compiling & verifying Bionic smoke test..."
  "$CC" $CFLAGS -fPIE -pie "$src_file" $LDFLAGS "$@" -o "$out_bin"
  "$STRIP" --strip-unneeded "$out_bin"
  chmod 0755 "$out_bin"
  verify_elf_bionic_and_16k "$out_bin"
}
