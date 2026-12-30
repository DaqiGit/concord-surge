#!/usr/bin/env bash
set -euo pipefail

# Build arm64-v8a libconcord_jni.so linking against libconcord.so and sync both .so
# libraries into android/core/src/main/jniLibs/arm64-v8a/.
#
# Usage:
#   scripts/build-jni-android.sh [--profile release|dev] [--api 24]

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JNI_CRATE_DIR="$ROOT_DIR/core-jni"
TARGET="aarch64-linux-android"
CLANG_PREFIX="aarch64-linux-android"
ABI="arm64-v8a"
ANDROID_API="${ANDROID_API:-24}"
PROFILE="release"
RECOMMENDED_NDK="28.2.13676358"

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

export PATH="$HOME/.cargo/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"

for cmd in cargo rustup; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "ERROR: Required tool '$cmd' not found on PATH." >&2
    exit 1
  fi
done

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
LLVM_READELF="${HOST_PREBUILT}/bin/llvm-readelf"

if [[ ! -x "$CLANG" ]]; then
  echo "ERROR: NDK clang wrapper not found at $CLANG" >&2
  exit 1
fi

# A git worktree starts without the ignored native/ outputs, so look in the main checkout as well.
MAIN_CHECKOUT="$(dirname "$(git -C "$ROOT_DIR" rev-parse --path-format=absolute --git-common-dir 2>/dev/null || echo "$ROOT_DIR/.git")")"

# Reuse prebuilt libconcord.so from worktree or main repo cache before falling back to full build.
CONCORD_SO=""
for candidate in \
  "${CONCORD_SO_PATH:-}" \
  "$ROOT_DIR/native/jniLibs/$ABI/libconcord.so" \
  "$MAIN_CHECKOUT/native/jniLibs/$ABI/libconcord.so"; do
  if [[ -n "$candidate" && -f "$candidate" ]]; then
    CONCORD_SO="$candidate"
    break
  fi
done

if [[ -z "$CONCORD_SO" ]]; then
  echo "Prebuilt libconcord.so not found; building via scripts/build-concord-android.sh..."
  "$ROOT_DIR/scripts/build-concord-android.sh" --profile "$PROFILE" --api "$ANDROID_API"
  CONCORD_SO="$ROOT_DIR/native/jniLibs/$ABI/libconcord.so"
fi

CONCORD_LIB_DIR="$(cd "$(dirname "$CONCORD_SO")" && pwd)"

if ! rustup target list --installed | grep -qx "$TARGET"; then
  echo "Installing Rust target $TARGET..."
  rustup target add "$TARGET"
fi

UNDER_TARGET="${TARGET//-/_}"
UPPER_TARGET="$(printf '%s' "$UNDER_TARGET" | tr '[:lower:]' '[:upper:]')"

export ANDROID_NDK_HOME="$NDK_DIR"
export ANDROID_NDK_ROOT="$NDK_DIR"
export "CC_${UNDER_TARGET}=$CLANG"
export "CXX_${UNDER_TARGET}=${CLANG}++"
export "AR_${UNDER_TARGET}=$LLVM_AR"
export "CARGO_TARGET_${UPPER_TARGET}_LINKER=$CLANG"
export CONCORD_LIB_DIR

echo "=== Concord JNI Android Build ==="
echo "  Rust          : $(rustc --version)"
echo "  Android NDK   : $NDK_DIR (API $ANDROID_API)"
echo "  Target / ABI  : $TARGET ($ABI)"
echo "  libconcord.so : $CONCORD_SO"
echo "  Profile       : $PROFILE"
echo "================================="

CARGO_ARGS=(build --target "$TARGET")
if [[ "$PROFILE" == "release" ]]; then
  CARGO_ARGS+=(--release)
  JNI_SO_SRC="$JNI_CRATE_DIR/target/$TARGET/release/libconcord_jni.so"
else
  JNI_SO_SRC="$JNI_CRATE_DIR/target/$TARGET/debug/libconcord_jni.so"
fi

(cd "$JNI_CRATE_DIR" && cargo "${CARGO_ARGS[@]}")

if [[ ! -f "$JNI_SO_SRC" ]]; then
  echo "ERROR: Expected JNI artifact missing: $JNI_SO_SRC" >&2
  exit 1
fi

NATIVE_OUT="$ROOT_DIR/native/jniLibs/$ABI"
ANDROID_OUT="$ROOT_DIR/android/core/src/main/jniLibs/$ABI"
mkdir -p "$NATIVE_OUT" "$ANDROID_OUT"

cp "$JNI_SO_SRC" "$NATIVE_OUT/libconcord_jni.so"
cp "$CONCORD_SO" "$ANDROID_OUT/libconcord.so"
cp "$JNI_SO_SRC" "$ANDROID_OUT/libconcord_jni.so"

for tsnet_candidate in \
  "$ROOT_DIR/native/jniLibs/$ABI/libconcord_tsnet.so" \
  "$MAIN_CHECKOUT/native/jniLibs/$ABI/libconcord_tsnet.so"; do
  if [[ -f "$tsnet_candidate" ]]; then
    cp "$tsnet_candidate" "$ANDROID_OUT/libconcord_tsnet.so"
    break
  fi
done

echo ""
echo "=== Verification (libconcord_jni.so) ==="
ls -lh "$ANDROID_OUT/libconcord_jni.so" "$ANDROID_OUT/libconcord.so"
file "$ANDROID_OUT/libconcord_jni.so"
if [[ -x "$LLVM_READELF" ]]; then
  echo "Dynamic dependencies (NEEDED):"
  "$LLVM_READELF" -d "$ANDROID_OUT/libconcord_jni.so" | grep 'NEEDED' || true
fi
if [[ -x "$LLVM_NM" ]]; then
  echo "Exported JNI symbols:"
  "$LLVM_NM" -D --defined-only "$ANDROID_OUT/libconcord_jni.so" | grep -E ' (JNI_OnLoad|Java_)' || true
fi
