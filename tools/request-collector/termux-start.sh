#!/data/data/com.termux/files/usr/bin/bash
# Concord Surge 请求采集程序 Termux 启动脚本
# 用法：
#   CONCORD_BASE_URL=http://127.0.0.1:19091 \
#   CONCORD_TOKEN_FILE="$HOME/.config/concord-collector/token" \
#   ./termux-start.sh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COLLECTOR="${SCRIPT_DIR}/collector.py"

BASE_URL="${CONCORD_BASE_URL:-http://127.0.0.1:19091}"
DATA_DIR="${CONCORD_DATA_DIR:-${HOME}/.local/share/concord-collector}"
CONFIG_DIR="${CONCORD_CONFIG_DIR:-${HOME}/.config/concord-collector}"
TOKEN_FILE="${CONCORD_TOKEN_FILE:-${CONFIG_DIR}/token}"
DB_PATH="${CONCORD_DB_PATH:-${DATA_DIR}/requests.db}"
LOCK_FILE="${CONCORD_LOCK_FILE:-${DATA_DIR}/requests.db.lock}"
INTERVAL="${CONCORD_POLL_INTERVAL:-30}"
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
cleanup() {
  if [[ "${WAKE_LOCKED}" -eq 1 ]] && command -v termux-wake-unlock >/dev/null 2>&1; then
    termux-wake-unlock || true
  fi
}
trap cleanup EXIT

if [[ "${USE_WAKE_LOCK}" == "1" ]] && command -v termux-wake-lock >/dev/null 2>&1; then
  termux-wake-lock || true
  WAKE_LOCKED=1
fi

exec python3 "${COLLECTOR}" \
  --base-url "${BASE_URL}" \
  --token-file "${TOKEN_FILE}" \
  --db "${DB_PATH}" \
  --lock-file "${LOCK_FILE}" \
  --interval "${INTERVAL}" \
  --limit "${LIMIT}" \
  --retention-days "${RETENTION_DAYS}" \
  --max-backoff "${MAX_BACKOFF}" \
  --log-level "${LOG_LEVEL}"
