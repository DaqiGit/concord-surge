#!/usr/bin/env bash
set -euo pipefail

# Serve a local APK + auto-generated latest.json over HTTP so Concord Surge on your phones
# can update over Wi-Fi / Tailscale via "应用更新 -> 自定义更新源".
#
# Usage:
#   scripts/serve-local-update.sh [apk_path] [--port 8787] [--version-name 1.2.0] [--version-code 12] [--notes "..."]

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK_PATH=""
PORT="8787"
VER_NAME=""
VER_CODE=""
NOTES="Local build served from $(hostname)"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --port) PORT="${2:?missing port}"; shift 2 ;;
    --version-name) VER_NAME="${2:?missing version-name}"; shift 2 ;;
    --version-code) VER_CODE="${2:?missing version-code}"; shift 2 ;;
    --notes) NOTES="${2:?missing notes}"; shift 2 ;;
    -h|--help) sed -n '3,8p' "$0"; exit 0 ;;
    *)
      if [[ -z "$APK_PATH" ]]; then APK_PATH="$1"; shift; else echo "Unknown arg: $1" >&2; exit 1; fi
      ;;
  esac
done

if [[ -z "$APK_PATH" ]]; then
  if [[ -f "$ROOT_DIR/android/app/build/outputs/apk/release/app-release.apk" ]]; then
    APK_PATH="$ROOT_DIR/android/app/build/outputs/apk/release/app-release.apk"
  else
    APK_PATH="$ROOT_DIR/android/app/build/outputs/apk/debug/app-debug.apk"
  fi
fi

if [[ ! -f "$APK_PATH" ]]; then
  echo "ERROR: APK not found at $APK_PATH" >&2
  exit 1
fi

# Auto-read versionCode / versionName from output-metadata.json next to the APK if not overridden.
META_JSON="$(dirname "$APK_PATH")/output-metadata.json"
if [[ -f "$META_JSON" ]]; then
  if [[ -z "$VER_NAME" ]]; then
    VER_NAME="$(python3 -c "import json; d=json.load(open('$META_JSON')); print(d['elements'][0]['versionName'])" 2>/dev/null || true)"
  fi
  if [[ -z "$VER_CODE" ]]; then
    VER_CODE="$(python3 -c "import json; d=json.load(open('$META_JSON')); print(d['elements'][0]['versionCode'])" 2>/dev/null || true)"
  fi
fi
VER_NAME="${VER_NAME:-1.1.0-local}"
VER_CODE="${VER_CODE:-999999}"

STAGE_DIR="$(mktemp -d "${TMPDIR:-/tmp}/concord-update-serve.XXXXXX")"
trap 'rm -rf "$STAGE_DIR"' EXIT

APK_BASENAME="$(basename "$APK_PATH")"
ln -s "$(cd "$(dirname "$APK_PATH")" && pwd)/$APK_BASENAME" "$STAGE_DIR/$APK_BASENAME"
APK_SHA="$(shasum -a 256 "$APK_PATH" | awk '{print $1}')"
APK_SIZE="$(wc -c < "$APK_PATH" | tr -d ' ')"
PUBLISHED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

python3 - "$STAGE_DIR/latest.json" "$VER_NAME" "$VER_CODE" "$NOTES" "$PUBLISHED_AT" "$APK_BASENAME" "$APK_SIZE" "$APK_SHA" <<'PY'
import json, sys
out, ver_name, ver_code, notes, published, apk_name, apk_size, sha = sys.argv[1:]
manifest = {
    "versionName": ver_name,
    "versionCode": int(ver_code),
    "tagName": f"v{ver_name}",
    "title": f"Concord Surge v{ver_name}",
    "releaseNotes": notes,
    "publishedAt": published,
    "apkUrl": apk_name,
    "apkFileName": apk_name,
    "apkSizeBytes": int(apk_size),
    "sha256": sha,
    "prerelease": False,
}
with open(out, "w", encoding="utf-8") as f:
    json.dump(manifest, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY

echo "=== Concord Surge Local Update Server ==="
echo "  APK          : $APK_PATH ($APK_SIZE bytes)"
echo "  Version      : v$VER_NAME (versionCode=$VER_CODE)"
echo "  SHA-256      : $APK_SHA"
echo "  Manifest URLs (enter any reachable one in Concord Surge -> 应用更新 -> 自定义更新源):"
for ip in $(ifconfig | awk '/inet / && $2 != "127.0.0.1" {print $2}'); do
  echo "    http://${ip}:${PORT}/latest.json"
done
echo "========================================="

exec python3 -m http.server "$PORT" --bind 0.0.0.0 --directory "$STAGE_DIR"
