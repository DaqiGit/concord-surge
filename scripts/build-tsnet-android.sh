#!/usr/bin/env bash
set -euo pipefail

# Build arm64-v8a libconcord_tsnet.so (Concord's lazy-loaded Tailscale/tsnet Go c-shared library)
# and sync it into native/jniLibs/arm64-v8a/ and android/core/src/main/jniLibs/arm64-v8a/.
#
# Usage:
#   scripts/build-tsnet-android.sh [--api 26]

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CONCORD_DIR="${CONCORD_DIR:-$ROOT_DIR/third_party/concord}"
TSNET_GO_DIR="$CONCORD_DIR/crates/tsnet/go"
ABI="arm64-v8a"
CLANG_PREFIX="aarch64-linux-android"
ANDROID_API="${ANDROID_API:-26}"
RECOMMENDED_NDK="28.2.13676358"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --api)
      ANDROID_API="${2:?missing value for --api}"
      shift 2
      ;;
    -h|--help)
      sed -n '3,8p' "$0"
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      exit 1
      ;;
  esac
done

export PATH="/opt/homebrew/bin:/usr/local/go/bin:/usr/local/bin:$PATH"
GO_BIN="${GO:-go}"
if ! command -v "$GO_BIN" >/dev/null 2>&1; then
  echo "ERROR: Go toolchain not found on PATH (or via GO env)." >&2
  exit 1
fi

if [[ ! -f "$TSNET_GO_DIR/go.mod" ]]; then
  echo "ERROR: Concord tsnet Go sources not found at $TSNET_GO_DIR." >&2
  exit 1
fi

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
LLVM_NM="${HOST_PREBUILT}/bin/llvm-nm"

if [[ ! -x "$CLANG" ]]; then
  echo "ERROR: NDK clang wrapper not found at $CLANG" >&2
  exit 1
fi

NATIVE_OUT="$ROOT_DIR/native/jniLibs/$ABI"
ANDROID_OUT="$ROOT_DIR/android/core/src/main/jniLibs/$ABI"
mkdir -p "$NATIVE_OUT" "$ANDROID_OUT"

TMP_OUT="$(mktemp -d "${TMPDIR:-/tmp}/concord-tsnet-build.XXXXXX")"
cleanup() {
  rm -rf "$TMP_OUT"
}
trap cleanup EXIT

TAGS="$(tr '\n' ' ' < "$TSNET_GO_DIR/omit-tags.txt" | xargs)"

echo "=== Concord tsnet Android Build ==="
echo "  Go          : $(GOTOOLCHAIN=local "$GO_BIN" version)"
echo "  Android NDK : $NDK_DIR (API $ANDROID_API)"
echo "  ABI         : $ABI"
echo "  Source      : $TSNET_GO_DIR"
echo "==================================="

(
  cd "$TSNET_GO_DIR"
  CGO_ENABLED=1 \
  GOOS=android \
  GOARCH=arm64 \
  CC="$CLANG" \
  GOTOOLCHAIN=local \
  "$GO_BIN" build \
    -buildmode=c-shared \
    -trimpath \
    -buildvcs=false \
    -mod=readonly \
    -tags "$TAGS" \
    -ldflags "-s -w -buildid=" \
    -o "$TMP_OUT/libconcord_tsnet.so" \
    .
)

if [[ ! -f "$TMP_OUT/libconcord_tsnet.so" ]]; then
  echo "ERROR: Expected build artifact missing: $TMP_OUT/libconcord_tsnet.so" >&2
  exit 1
fi

cp "$TMP_OUT/libconcord_tsnet.so" "$NATIVE_OUT/libconcord_tsnet.so"
cp "$TMP_OUT/libconcord_tsnet.so" "$ANDROID_OUT/libconcord_tsnet.so"

echo ""
echo "=== Verification (libconcord_tsnet.so) ==="
ls -lh "$ANDROID_OUT/libconcord_tsnet.so"
file "$ANDROID_OUT/libconcord_tsnet.so"
if [[ -x "$LLVM_NM" ]]; then
  echo "Exported cts_* symbols:"
  "$LLVM_NM" -D --defined-only "$ANDROID_OUT/libconcord_tsnet.so" | grep ' cts_' || true
fi
