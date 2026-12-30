#!/usr/bin/env bash
set -euo pipefail

# Build arm64-v8a libconcord.so from third_party/concord and export C ABI header + JSON-RPC schema.
# Usage:
#   scripts/build-concord-android.sh [--profile release|dev] [--api 24] [--skip-ca-bundle]

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CONCORD_DIR="${CONCORD_DIR:-$ROOT_DIR/third_party/concord}"
OUT_DIR="${OUT_DIR:-$ROOT_DIR/native}"
CACHE_DIR="${CACHE_DIR:-$ROOT_DIR/.cache/concord-build}"

TARGET="aarch64-linux-android"
CLANG_PREFIX="aarch64-linux-android"
ABI="arm64-v8a"
ANDROID_API="${ANDROID_API:-24}"
PROFILE="release"
SKIP_CA_BUNDLE=0
RECOMMENDED_NDK="28.2.13676358"

# Pinned CA bundle from third_party/concord/.github/actions/ca-bundle/action.yml
CA_BUNDLE_NAME="cacert-2026-09-25.pem"
CA_BUNDLE_URL="https://curl.se/ca/${CA_BUNDLE_NAME}"
CA_BUNDLE_SHA256="a41b5d356aea97a529fe27e0f7316d2f9d946d75927476cf9cf1b90637d00505"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --profile)
      PROFILE="${2:?missing value for --profile}"
      shift 2
      ;;
    --api)
      ANDROID_API="${2:?missing value for --api}"
      shift 2
      ;;
    --skip-ca-bundle)
      SKIP_CA_BUNDLE=1
      shift
      ;;
    -h|--help)
      sed -n '3,7p' "$0"
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      exit 1
      ;;
  esac
done

if [[ ! -f "$CONCORD_DIR/Cargo.toml" ]]; then
  echo "ERROR: Concord source not found at $CONCORD_DIR." >&2
  echo "Run: git submodule update --init --recursive" >&2
  exit 1
fi

# --- 1. Auto-detect PATH essentials (Rust, Homebrew, CMake) ---
export PATH="$HOME/.cargo/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"

require_cmd() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "ERROR: Required tool '$1' not found on PATH." >&2
    exit 1
  fi
}

require_cmd cargo
require_cmd rustup
require_cmd cmake

sha256_file() {
  if command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  elif command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    echo "ERROR: Neither shasum nor sha256sum found on PATH." >&2
    exit 1
  fi
}

# --- 2. Auto-detect JDK 17 (useful for Gradle / sdkmanager / verification) ---
detect_jdk17() {
  local candidates=(
    "${JAVA_HOME:-}"
    "/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
    "/usr/local/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
  )
  if command -v /usr/libexec/java_home >/dev/null 2>&1; then
    local mac_jdk
    mac_jdk="$(/usr/libexec/java_home -v 17 2>/dev/null || true)"
    [[ -n "$mac_jdk" ]] && candidates+=("$mac_jdk")
  fi
  for dir in "${candidates[@]}"; do
    if [[ -n "$dir" && -x "$dir/bin/java" ]]; then
      echo "$dir"
      return 0
    fi
  done
  return 1
}

if JDK_HOME="$(detect_jdk17)"; then
  export JAVA_HOME="$JDK_HOME"
  export PATH="$JAVA_HOME/bin:$PATH"
else
  echo "WARN: JDK 17 not found (not required for Rust cross-compile, but needed for Gradle/sdkmanager)." >&2
fi

# --- 3. Auto-detect Android SDK & NDK ---
detect_sdk() {
  local candidates=(
    "${ANDROID_SDK_ROOT:-}"
    "${ANDROID_HOME:-}"
    "$HOME/Library/Android/sdk"
    "$HOME/Android/Sdk"
  )
  for dir in "${candidates[@]}"; do
    if [[ -n "$dir" && -d "$dir" ]]; then
      echo "$dir"
      return 0
    fi
  done
  return 1
}

detect_ndk() {
  local sdk_dir="$1"
  local candidates=(
    "${ANDROID_NDK_ROOT:-}"
    "${ANDROID_NDK_HOME:-}"
    "${sdk_dir:+$sdk_dir/ndk/$RECOMMENDED_NDK}"
  )
  for dir in "${candidates[@]}"; do
    if [[ -n "$dir" && -d "$dir/toolchains/llvm/prebuilt" ]]; then
      echo "$dir"
      return 0
    fi
  done
  if [[ -n "$sdk_dir" && -d "$sdk_dir/ndk" ]]; then
    local latest
    latest="$(ls -1 "$sdk_dir/ndk" | sort -V | tail -n 1 || true)"
    if [[ -n "$latest" && -d "$sdk_dir/ndk/$latest/toolchains/llvm/prebuilt" ]]; then
      echo "$sdk_dir/ndk/$latest"
      return 0
    fi
  fi
  return 1
}

SDK_DIR="$(detect_sdk || true)"
NDK_DIR="$(detect_ndk "$SDK_DIR" || true)"
if [[ -z "$NDK_DIR" ]]; then
  echo "ERROR: Android NDK not found. Install ndk;$RECOMMENDED_NDK via sdkmanager." >&2
  exit 1
fi

HOST_PREBUILT="$(ls -d "$NDK_DIR"/toolchains/llvm/prebuilt/*/ | head -n 1)"
HOST_PREBUILT="${HOST_PREBUILT%/}"
CLANG="${HOST_PREBUILT}/bin/${CLANG_PREFIX}${ANDROID_API}-clang"
LLVM_AR="${HOST_PREBUILT}/bin/llvm-ar"
LLVM_NM="${HOST_PREBUILT}/bin/llvm-nm"

if [[ ! -x "$CLANG" ]]; then
  echo "ERROR: NDK clang wrapper not found at $CLANG" >&2
  exit 1
fi

# --- 4. Verify Rust target for active toolchain in third_party/concord ---
if ! (cd "$CONCORD_DIR" && rustup target list --installed | grep -qx "$TARGET"); then
  echo "Installing Rust target $TARGET for Concord toolchain..."
  (cd "$CONCORD_DIR" && rustup target add "$TARGET")
fi

# --- 4.5. Apply local concord patches (idempotent) ---
if [[ -d "$ROOT_DIR/patches" ]]; then
  for patch_file in "$ROOT_DIR"/patches/concord-*.patch; do
    [[ -f "$patch_file" ]] || continue
    if git -C "$CONCORD_DIR" apply --check --reverse "$patch_file" >/dev/null 2>&1; then
      echo "Concord patch already applied: $(basename "$patch_file")"
    else
      echo "Applying concord patch: $(basename "$patch_file")"
      git -C "$CONCORD_DIR" apply "$patch_file"
    fi
  done
fi

# --- 5. Prepare CA bundle (restored on exit to keep submodule clean) ---
CA_RESTORE=0
cleanup() {
  if [[ "$CA_RESTORE" -eq 1 ]]; then
    git -C "$CONCORD_DIR" checkout -- assets/ca-certificates.crt >/dev/null 2>&1 || true
  fi
  if [[ -n "${TOOLCHAIN_CMAKE:-}" && -f "${TOOLCHAIN_CMAKE:-}" ]]; then
    rm -f "$TOOLCHAIN_CMAKE"
  fi
}
trap cleanup EXIT

mkdir -p "$CACHE_DIR"
if [[ "$SKIP_CA_BUNDLE" -eq 0 ]]; then
  CACHED_CA="$CACHE_DIR/$CA_BUNDLE_NAME"
  if [[ ! -f "$CACHED_CA" ]]; then
    echo "Downloading pinned Mozilla CA bundle ($CA_BUNDLE_NAME)..."
    curl -fsSL --retry 3 -o "$CACHED_CA" "$CA_BUNDLE_URL"
  fi
  ACTUAL_SHA="$(sha256_file "$CACHED_CA")"
  if [[ "$ACTUAL_SHA" != "$CA_BUNDLE_SHA256" ]]; then
    echo "ERROR: CA bundle SHA-256 mismatch!" >&2
    echo "  Expected: $CA_BUNDLE_SHA256" >&2
    echo "  Actual:   $ACTUAL_SHA" >&2
    rm -f "$CACHED_CA"
    exit 1
  fi
  cp "$CACHED_CA" "$CONCORD_DIR/assets/ca-certificates.crt"
  CA_RESTORE=1
fi

# --- 6. Configure NDK cross-compilation environment (matches Concord CI & FlClash) ---
UNDER_TARGET="${TARGET//-/_}"
UPPER_TARGET="$(printf '%s' "$UNDER_TARGET" | tr '[:lower:]' '[:upper:]')"

TOOLCHAIN_CMAKE="$(mktemp "${TMPDIR:-/tmp}/concord-android-${ABI}.XXXXXX.cmake")"
cat > "$TOOLCHAIN_CMAKE" <<EOF
set(ANDROID_ABI "${ABI}")
set(ANDROID_PLATFORM "android-${ANDROID_API}")
include("${NDK_DIR}/build/cmake/android.toolchain.cmake")
EOF

export ANDROID_NDK_HOME="$NDK_DIR"
export ANDROID_NDK_ROOT="$NDK_DIR"
export "CC_${UNDER_TARGET}=$CLANG"
export "CXX_${UNDER_TARGET}=${CLANG}++"
export "AR_${UNDER_TARGET}=$LLVM_AR"
export "CARGO_TARGET_${UPPER_TARGET}_LINKER=$CLANG"
export "CMAKE_TOOLCHAIN_FILE_${UNDER_TARGET}=$TOOLCHAIN_CMAKE"
export "BINDGEN_EXTRA_CLANG_ARGS_${UNDER_TARGET}=--sysroot=${HOST_PREBUILT}/sysroot --target=${CLANG_PREFIX}${ANDROID_API}"
export BORING_BSSL_RUST_CPPLIB="c++_static"
export CONCORD_PRODUCT_NAME="${CONCORD_PRODUCT_NAME:-ConcordSurge}"
export CFLAGS="${CFLAGS:-} -DNDEBUG"
export CXXFLAGS="${CXXFLAGS:-} -DNDEBUG"

CONCORD_COMMIT="$(git -C "$CONCORD_DIR" rev-parse --short=12 HEAD)"
RUSTC_VERSION="$(cd "$CONCORD_DIR" && rustc --version)"
CMAKE_VERSION="$(cmake --version | head -n 1)"

echo "=== Concord Android Build ==="
echo "  Concord commit : $CONCORD_COMMIT"
echo "  Rust           : $RUSTC_VERSION"
echo "  CMake          : $CMAKE_VERSION"
echo "  JDK            : ${JAVA_HOME:-<not set>}"
echo "  Android NDK    : $NDK_DIR (API $ANDROID_API)"
echo "  Target / ABI   : $TARGET ($ABI)"
echo "  Profile        : $PROFILE"
echo "============================="

CARGO_ARGS=(build --locked --target "$TARGET" -p concord-android)
if [[ "$PROFILE" == "release" ]]; then
  CARGO_ARGS+=(--release)
  SO_SRC="$CONCORD_DIR/target/$TARGET/release/libconcord.so"
else
  SO_SRC="$CONCORD_DIR/target/$TARGET/debug/libconcord.so"
fi

(cd "$CONCORD_DIR" && cargo "${CARGO_ARGS[@]}")

if [[ ! -f "$SO_SRC" ]]; then
  echo "ERROR: Expected build artifact missing: $SO_SRC" >&2
  exit 1
fi

# --- 7. Export libconcord.so, concord.h, and schema/api.json ---
mkdir -p "$OUT_DIR/jniLibs/$ABI" "$OUT_DIR/include" "$OUT_DIR/schema"

SO_DST="$OUT_DIR/jniLibs/$ABI/libconcord.so"
cp "$SO_SRC" "$SO_DST"
cp "$CONCORD_DIR/schema/api.json" "$OUT_DIR/schema/api.json"

cat > "$OUT_DIR/include/concord.h" <<'EOF'
/*
 * Concord Android C ABI header.
 * Derived from:
 *   - third_party/concord/bins/android/src/abi.rs
 *   - third_party/concord/crates/ffi/src/abi.rs
 *   - third_party/concord/crates/ffi/src/callback.rs
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
#ifndef CONCORD_ANDROID_H
#define CONCORD_ANDROID_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef void (*ConcordThreadStartFn)(void *context);
typedef void (*ConcordReleaseFn)(void *context);
typedef bool (*ConcordDeliverFn)(void *context, const uint8_t *data, size_t len);

/*
 * VpnService callbacks invoked by Concord from any core worker thread.
 * String parameters (source/target) are NUL-terminated "host:port" strings.
 */
typedef struct ConcordPlatformHost {
    void *context;
    /* Protects socket fd from VPN routing loop (VpnService.protect). */
    bool (*protect)(void *context, int32_t fd);
    /* Returns owning Android UID for (protocol, source, target), or -1 if unknown. */
    int32_t (*resolve_uid)(
        void *context,
        int32_t protocol,
        const char *source,
        const char *target
    );
    /*
     * Writes UTF-8 Android package name for uid into buffer[0..capacity] and returns
     * its byte length (0 if unknown). If return value > capacity, Concord resizes and
     * retries once.
     */
    size_t (*resolve_package)(
        void *context,
        int32_t uid,
        uint8_t *buffer,
        size_t capacity
    );
    /* Called once Concord drops this platform host (nullable). */
    ConcordReleaseFn release;
} ConcordPlatformHost;

/* Starts the process-global Concord runtime once. Returns 0 on success, -1 on failure. */
int32_t concord_start(ConcordThreadStartFn on_thread_start, void *context);

/* Registers or clears (when host == NULL) the active Android VpnService platform host. */
int32_t concord_set_platform_host(const ConcordPlatformHost *host);

/* Opens a JSON-RPC 2.0 callback session. Returns session handle (>0) or 0 if not started. */
uint64_t concord_open_callback(
    ConcordDeliverFn deliver,
    void *context,
    ConcordReleaseFn release
);

/* Sends one complete UTF-8 JSON-RPC 2.0 frame to a session. Returns 1 if queued, 0 otherwise. */
int32_t concord_send(uint64_t session, const uint8_t *data, size_t len);

/* Closes a JSON-RPC 2.0 session and cancels its active subscriptions. */
void concord_close(uint64_t session);

/* Transfers ownership of a TUN file descriptor to Concord; returns handle for tun.start or 0. */
uint64_t concord_adopt_fd(int32_t fd);

/* Optional Dart FFI symbols exported by concord-ffi (unused by native Kotlin/JNI hosts). */
int32_t concord_init_dart_api(const void *data);
uint64_t concord_open(int64_t port);

#ifdef __cplusplus
}
#endif

#endif /* CONCORD_ANDROID_H */
EOF

# --- 8. Verify output binary ---
echo ""
echo "=== Verification ==="
ls -lh "$SO_DST"
file "$SO_DST"
if [[ -x "$LLVM_NM" ]]; then
  echo "Exported concord_* symbols:"
  "$LLVM_NM" -D --defined-only "$SO_DST" | grep ' concord_' || true
fi
echo ""
echo "Exported artifacts:"
echo "  Library : $SO_DST"
echo "  Header  : $OUT_DIR/include/concord.h"
echo "  Schema  : $OUT_DIR/schema/api.json"
