#!/data/data/com.termux/files/usr/bin/bash
# Concord Surge 请求采集程序 Termux 启动脚本
# 用法：
#   CONCORD_BASE_URL=http://<被采集端-Tailscale-IP>:<端口> \
#   CONCORD_TOKEN_FILE="$HOME/.config/concord-collector/token" \
#   ./termux-start.sh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COLLECTOR="${SCRIPT_DIR}/collector.py"

BASE_URL="${CONCORD_BASE_URL:-http://127.0.0.1:19091}"
DATA_DIR="${CONCORD_DATA_DIR:-${HOME}/.local/share/concord-collector}"
CONFIG_DIR="${CONCORD_CONFIG_DIR:-${HOME}/.config/concord-collector}"
TOKEN_FILE="${CONCORD_TOKEN_FILE:-${CONFIG_DIR}/token}"
DB_PATH="${CONCORD_DB_PATH:-${CONCORD_DB:-${DATA_DIR}/requests.db}}"
LOCK_FILE="${CONCORD_LOCK_FILE:-${DATA_DIR}/requests.db.lock}"
INTERVAL="${CONCORD_POLL_INTERVAL:-${CONCORD_INTERVAL:-10}}"
MAX_IDLE_INTERVAL="${CONCORD_MAX_IDLE_INTERVAL:-30}"
WAIT_MS="${CONCORD_WAIT_MS:-25000}"
LIMIT="${CONCORD_PAGE_LIMIT:-500}"
RETENTION_DAYS="${CONCORD_RETENTION_DAYS:-30}"
MAX_BACKOFF="${CONCORD_MAX_BACKOFF:-300}"
LOG_LEVEL="${CONCORD_LOG_LEVEL:-INFO}"
USE_WAKE_LOCK="${CONCORD_TERMUX_WAKE_LOCK:-1}"

mkdir -p "${DATA_DIR}" "${CONFIG_DIR}"
chmod 700 "${CONFIG_DIR}"

if [[ ! -f "${TOKEN_FILE}" ]]; then
  echo "错误：未找到 token 文件 ${TOKEN_FILE}" >&2
  echo "请先将远程控制器的访问令牌写入该文件，并执行：chmod 600 \"${TOKEN_FILE}\"" >&2
  exit 2
fi

chmod 600 "${TOKEN_FILE}"

WAKE_LOCKED=0
CHILD_PID=""
STOP_SIGNAL=""

cleanup() {
  if [[ "${WAKE_LOCKED}" -eq 1 ]]; then
    WAKE_LOCKED=0
    if command -v termux-wake-unlock >/dev/null 2>&1; then
      termux-wake-unlock || true
    fi
  fi
}

forward_signal() {
  local sig="$1"
  STOP_SIGNAL="${sig}"
  if [[ -n "${CHILD_PID}" ]]; then
    kill "-${sig}" "${CHILD_PID}" 2>/dev/null || true
  fi
}

trap cleanup EXIT
trap 'forward_signal TERM' TERM
trap 'forward_signal INT' INT

if [[ "${USE_WAKE_LOCK}" == "1" ]] && command -v termux-wake-lock >/dev/null 2>&1; then
  if termux-wake-lock; then
    WAKE_LOCKED=1
  fi
fi

python3 "${COLLECTOR}" \
  --base-url "${BASE_URL}" \
  --token-file "${TOKEN_FILE}" \
  --db "${DB_PATH}" \
  --lock-file "${LOCK_FILE}" \
  --interval "${INTERVAL}" \
  --max-idle-interval "${MAX_IDLE_INTERVAL}" \
  --wait-ms "${WAIT_MS}" \
  --limit "${LIMIT}" \
  --retention-days "${RETENTION_DAYS}" \
  --max-backoff "${MAX_BACKOFF}" \
  --log-level "${LOG_LEVEL}" &
CHILD_PID=$!

if [[ -n "${STOP_SIGNAL}" ]]; then
  kill "-${STOP_SIGNAL}" "${CHILD_PID}" 2>/dev/null || true
fi

EXIT_CODE=0
while true; do
  set +e
  wait "${CHILD_PID}"
  EXIT_CODE=$?
  set -e
  if ! kill -0 "${CHILD_PID}" 2>/dev/null; then
    if [[ "${EXIT_CODE}" -gt 128 ]]; then
      set +e
      wait "${CHILD_PID}" 2>/dev/null
      rc=$?
      set -e
      if [[ "${rc}" -ne 127 ]]; then
        EXIT_CODE="${rc}"
      fi
    fi
    break
  fi
done
CHILD_PID=""

exit "${EXIT_CODE}"
