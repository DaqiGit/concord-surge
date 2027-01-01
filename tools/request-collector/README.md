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
  --base-url http://<被采集端-Tailscale-IP>:<端口> \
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

## 双机部署（经 App 内置 Tailscale）

适用于采集程序运行在**采集机（手机 B）的 Termux**，而**被采集机（手机 A）运行 Concord Surge** 并通过内置 Tailscale 提供只读导出接口的场景。`/api/v1/connections/export` 与现有 `/api/v1/*` 接口共用同一个控制器监听端口、同一套 Bearer / `X-Key` Token 鉴权以及 `READ_ONLY` 只读权限，开启内置 Tailscale 端口放行后即可直接访问。

### 1. 被采集端（运行 Concord Surge 的手机）

1. **远程控制设置**（`更多 → 远程控制 (MCP / CLI)`）：
   - 开启 **启用远程控制**，建议开启 **后台保活**；
   - **访问权限** 保持 **只读** 即可（无需切换完全控制）；
   - 开启 **请求增量导出**；
   - **监听范围** 设为 **局域网与 Tailscale (`0.0.0.0`)**；
   - 记下访问令牌（Token）与监听端口（默认 `19091`，下文以 `<端口>` 表示）。
2. **内置 Tailscale 设置**（`首页 → Tailscale`）：
   - 开启内置 Tailscale 并登录到与采集端相同的 Tailnet；
   - 在 **入站端口转发** 中开启 **自动放行 MCP 控制器端口**，确认 `<端口>` 已出现在生效入站 TCP 端口列表中；
   - 记下被采集端的 Tailscale IPv4/IPv6 地址（下文以 `<被采集端-Tailscale-IP>` 表示，IPv6 请用方括号包裹，如 `http://[<被采集端-Tailscale-IPv6>]:<端口>`）。

### 2. 采集端（运行 Termux 的另一台手机）

1. 让采集端手机加入同一个 Tailnet（可通过采集端上 Concord Surge 的内置 Tailscale，或系统 Tailscale 客户端）。
2. **VPN 分应用代理必须包含 Termux（`com.termux`）**：
   - 若采集端通过 Concord Surge 的 VPN 与内置 Tailscale 访问被采集端，请检查 `配置 → 分应用代理`：
     - **全部应用**：默认已包含 Termux；
     - **绕过所选**：确保 **不要** 勾选 Termux；
     - **仅代理所选**：必须 **勾选** Termux。
   - 若 Termux 被排除在 VPN 之外，其流量不会经过内置 Tailscale，将无法连通 `<被采集端-Tailscale-IP>`。
3. 在采集端 Termux 中准备 `600` 权限的 token 文件并启动：

```bash
mkdir -p ~/.config/concord-collector
chmod 700 ~/.config/concord-collector
printf '%s\n' '<被采集端控制器 Token>' > ~/.config/concord-collector/token
chmod 600 ~/.config/concord-collector/token

CONCORD_BASE_URL="http://<被采集端-Tailscale-IP>:<端口>" \
CONCORD_TOKEN_FILE="$HOME/.config/concord-collector/token" \
  ./tools/request-collector/termux-start.sh
```

> 退出或收到 `SIGTERM` / `SIGINT` 时，`termux-start.sh` 会将信号转发给 `collector.py`、等待其干净提交并关闭数据库，随后自动调用 `termux-wake-unlock` 释放唤醒锁并透传退出码。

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
