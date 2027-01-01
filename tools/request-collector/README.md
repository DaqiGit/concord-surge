# Concord Surge 请求采集程序 (`request-collector`)

仅依赖 Python 3 标准库的增量采集程序，用于定时拉取 Concord Surge 只读导出接口 `GET /api/v1/connections/export`，并将未折叠的原始已结束连接持久化到 SQLite（WAL 模式），支持在 Android Termux（aarch64）与 macOS 上运行。

## 前置准备

1. 在 Concord Surge 的 **更多 → 远程控制 (MCP / CLI)** 中：
   - 开启 **启用远程控制**（访问权限保持 **只读** 即可）；
   - 开启 **请求增量导出**（默认关闭，开启后会缓冲未折叠的完整上网记录）；
   - 如通过局域网或 Tailscale 访问，将监听范围改为 `0.0.0.0`（本机 Termux 可保持 `127.0.0.1`）。
2. 将访问令牌写入仅当前用户可读的 `600` 文件（禁止通过命令行参数传递 token）：

```bash
mkdir -p ~/.config/concord-collector
chmod 700 ~/.config/concord-collector
printf '%s\n' '<你的控制器 Token>' > ~/.config/concord-collector/token
chmod 600 ~/.config/concord-collector/token
```

> 程序启动时会强制检查 token 文件权限，若组/其他用户有任意读写执行位将拒绝启动；token 不会出现在命令行参数或日志输出中。

## 快速运行

### macOS / Linux

```bash
python3 tools/request-collector/collector.py \
  --base-url http://100.64.0.10:19091 \
  --token-file ~/.config/concord-collector/token \
  --db ./requests.db \
  --interval 30 \
  --retention-days 30
```

只跑一轮（自动连续翻页直到 `hasMore=false`）后退出：

```bash
python3 tools/request-collector/collector.py \
  --base-url http://127.0.0.1:19091 \
  --token-file ~/.config/concord-collector/token \
  --db ./requests.db \
  --once
```

### Android Termux (aarch64)

```bash
pkg install python sqlite
chmod +x tools/request-collector/termux-start.sh

# 本机回环采集（同一台手机上运行 Concord Surge 与 Termux）
CONCORD_BASE_URL="http://127.0.0.1:19091" \
CONCORD_TOKEN_FILE="$HOME/.config/concord-collector/token" \
  ./tools/request-collector/termux-start.sh
```

可通过环境变量调整参数：

| 环境变量 | 命令行参数 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `CONCORD_BASE_URL` | `--base-url` | `http://127.0.0.1:19091` | 控制器地址（本机、局域网或 Tailscale） |
| `CONCORD_TOKEN_FILE` | `--token-file` | （必填） | 权限 `600` 的 token 文件路径 |
| `CONCORD_DB_PATH` | `--db` | `./requests.db` | SQLite 数据库路径（WAL 模式） |
| `CONCORD_LOCK_FILE` | `--lock-file` | `<db>.lock` | 单实例 `flock` 锁文件 |
| `CONCORD_POLL_INTERVAL` | `--interval` | `30` | 轮询间隔（秒） |
| `CONCORD_PAGE_LIMIT` | `--limit` | `500` | 单页拉取上限（`1..1000`） |
| `CONCORD_RETENTION_DAYS` | `--retention-days` | `30` | 数据保留天数，`0` 表示不清理 |
| `CONCORD_MAX_BACKOFF` | `--max-backoff` | `300` | 设备不可达时的指数退避上限（秒） |
| `CONCORD_LOG_LEVEL` | `--log-level` | `INFO` | 日志级别 |

## 可靠性设计

- **原子提交与去重**：每页数据、缺口记录与游标在同一个 SQLite `BEGIN IMMEDIATE` 事务内提交；`connections` 表以 `(instance_id, seq)` 建唯一约束，重复拉取自动 `INSERT OR IGNORE`。
- **缺口与重启追踪**：当核心重启（`instance_id` 变化）、游标过旧（`cursor_expired`）或上游流丢弃时，缺口信息写入独立的 `export_gaps` 表并自动续传新实例。
- **退避与退出**：手机休眠或不可达时按指数退避并封顶；收到 `SIGTERM` / `SIGINT` 立即唤醒并干净关闭数据库与锁文件。

## 数据分析 SQL

仓库附带 [queries.sql](queries.sql)，包含：
1. 重试最多的应用与域名
2. 每分钟请求/拒绝次数趋势
3. `REJECT-DROP` 不同拦截方式（`post_handshake_hold` vs `pre_connect_drop` vs `reject`）对比
4. 缺口审计

```bash
sqlite3 -header -column ./requests.db < tools/request-collector/queries.sql
```

## 运行单元测试

```bash
python3 -m unittest discover -s tools/request-collector -p 'test_*.py' -v
```
