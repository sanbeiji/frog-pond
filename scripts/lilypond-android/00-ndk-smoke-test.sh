#!/usr/bin/env bash
# Task 1 Deliverable: Compiles and verifies an Android NDK (API 30, Bionic) smoke-test binary.
# Queries Android system properties via Bionic's <sys/system_properties.h> to prove native execution.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

SMOKE_WORK="$BUILD_WORK/00-ndk-smoke-test"
mkdir -p "$SMOKE_WORK"

SMOKE_SRC="$SMOKE_WORK/ndk_smoke_test.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <sys/system_properties.h>

int main(int argc, char **argv) {
    char sdk_ver[PROP_VALUE_MAX] = {0};
    char model[PROP_VALUE_MAX] = {0};
    char abi[PROP_VALUE_MAX] = {0};

    __system_property_get("ro.build.version.sdk", sdk_ver);
    __system_property_get("ro.product.model", model);
    __system_property_get("ro.product.cpu.abi", abi);

    long page_size = sysconf(_SC_PAGESIZE);

    printf("FrogPond NDK Smoke Test OK | ABI=%s | Bionic_API=%d | Device_SDK=%s | Model=%s | PageSize=%ld\n",
           abi[0] ? abi : "unknown",
           __ANDROID_API__,
           sdk_ver[0] ? sdk_ver : "unknown",
           model[0] ? model : "unknown",
           page_size);

    for (int i = 1; i < argc; ++i) {
        printf("arg[%d]=%s\n", i, argv[i]);
    }
    return 0;
}
EOF

OUT_BIN="$DIST_DIR/ndk-smoke-test"
OUT_SO="$DIST_DIR/libndk_smoke_test.so"

echo "==> Compiling Android NDK smoke test for $ABI ($NDK_TRIPLE)..."
"$CC" $CFLAGS -fPIE -pie $LDFLAGS "$SMOKE_SRC" -o "$OUT_BIN"
"$STRIP" --strip-unneeded "$OUT_BIN"
chmod 0755 "$OUT_BIN"
cp -f "$OUT_BIN" "$OUT_SO"
chmod 0755 "$OUT_SO"

verify_elf_bionic_and_16k "$OUT_BIN"

write_meson_cross_file "$DIST_DIR/meson-cross-$ABI.ini" >/dev/null

ls -lh "$OUT_BIN" "$OUT_SO"
mark_step_done "00-ndk-smoke-test"
echo "==> Task 1 NDK smoke test build complete: $OUT_BIN"
