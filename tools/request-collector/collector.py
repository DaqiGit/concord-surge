#!/usr/bin/env python3
"""Concord Surge incremental request export collector (Python 3 stdlib only).

Polls GET /api/v1/connections/export on a schedule, paginates while hasMore is true,
deduplicates by (instance_id, seq) in SQLite WAL mode, commits data/gaps/cursor
atomically, handles exponential backoff on unreachable device, enforces a single-
instance file lock, and exits cleanly on SIGTERM/SIGINT.
"""

from __future__ import annotations

import argparse
import errno
import fcntl
import http.client
import json
import logging
import os
import signal
import sqlite3
import stat
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable, Optional

LOG = logging.getLogger("concord-collector")

DEFAULT_BASE_URL = "http://127.0.0.1:19091"
DEFAULT_DB_PATH = "./requests.db"
DEFAULT_INTERVAL_SEC = 30.0
DEFAULT_PAGE_LIMIT = 500
DEFAULT_RETENTION_DAYS = 30
DEFAULT_HTTP_TIMEOUT_SEC = 15.0
DEFAULT_INITIAL_BACKOFF_SEC = 5.0
DEFAULT_MAX_BACKOFF_SEC = 300.0
DEFAULT_PRUNE_INTERVAL_SEC = 3600.0

SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS connections (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    instance_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    conn_id TEXT NOT NULL,
    start_ms INTEGER NOT NULL,
    ended_at_ms INTEGER NOT NULL,
    duration_ms INTEGER,
    network TEXT NOT NULL,
    protocol TEXT NOT NULL,
    inbound_type TEXT NOT NULL,
    source_ip TEXT,
    source_port INTEGER,
    destination_ip TEXT,
    destination_port INTEGER,
    host TEXT,
    sniff_host TEXT,
    display_host TEXT NOT NULL,
    dns_mode TEXT,
    process TEXT,
    uid INTEGER,
    package_name TEXT,
    rule TEXT,
    rule_payload TEXT,
    rule_index INTEGER,
    exit_node TEXT,
    chains_json TEXT,
    upload INTEGER NOT NULL DEFAULT 0,
    download INTEGER NOT NULL DEFAULT 0,
    mitm INTEGER NOT NULL DEFAULT 0,
    failure_kind TEXT,
    failure_message TEXT,
    end_reason TEXT,
    end_message TEXT,
    intercept_mode TEXT,
    syn_count INTEGER,
    collected_at_ms INTEGER NOT NULL,
    UNIQUE(instance_id, seq)
);

CREATE INDEX IF NOT EXISTS idx_connections_ended_at
    ON connections(ended_at_ms);

CREATE INDEX IF NOT EXISTS idx_connections_start_ms
    ON connections(start_ms);

CREATE INDEX IF NOT EXISTS idx_connections_app_host
    ON connections(package_name, process, display_host);

CREATE INDEX IF NOT EXISTS idx_connections_intercept
    ON connections(intercept_mode, exit_node, ended_at_ms);

CREATE TABLE IF NOT EXISTS collector_state (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    instance_id TEXT,
    last_cursor INTEGER NOT NULL DEFAULT 0,
    updated_at_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS export_gaps (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    detected_at_ms INTEGER NOT NULL,
    prev_instance_id TEXT,
    new_instance_id TEXT NOT NULL,
    requested_cursor INTEGER NOT NULL,
    next_cursor INTEGER NOT NULL,
    reason TEXT NOT NULL,
    dropped_count INTEGER NOT NULL DEFAULT 0,
    oldest_seq INTEGER,
    latest_seq INTEGER
);

CREATE INDEX IF NOT EXISTS idx_export_gaps_detected
    ON export_gaps(detected_at_ms);
"""


class CollectorError(Exception):
    """Base error for collector operations."""


class TokenFileError(CollectorError):
    """Token file is missing, unreadable, empty, or has unsafe permissions."""


class LockHeldError(CollectorError):
    """Another collector instance already holds the single-instance lock."""


class TransientFetchError(CollectorError):
    """Retryable error when polling Concord Surge controller."""

    def __init__(self, message: str, status_code: Optional[int] = None, error_code: Optional[str] = None) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.error_code = error_code


_RECOVERABLE_SQLITE_PRIMARY_CODES = frozenset({5, 6})  # SQLITE_BUSY, SQLITE_LOCKED
_RECOVERABLE_SQLITE_MESSAGES = (
    "database is locked",
    "database table is locked",
    "database schema is locked",
    "database is busy",
    "table is locked",
)


def is_recoverable_sqlite_error(exc: sqlite3.OperationalError) -> bool:
    """Return True only for transient SQLite busy/lock contention errors."""
    err_code = getattr(exc, "sqlite_errorcode", None)
    if isinstance(err_code, int) and (err_code & 0xFF) in _RECOVERABLE_SQLITE_PRIMARY_CODES:
        return True
    msg = str(exc).lower()
    return any(token in msg for token in _RECOVERABLE_SQLITE_MESSAGES)


@dataclass
class CollectorConfig:
    base_url: str
    token_file: Path
    db_path: Path
    lock_file: Path
    interval_sec: float = DEFAULT_INTERVAL_SEC
    limit: int = DEFAULT_PAGE_LIMIT
    retention_days: int = DEFAULT_RETENTION_DAYS
    http_timeout_sec: float = DEFAULT_HTTP_TIMEOUT_SEC
    initial_backoff_sec: float = DEFAULT_INITIAL_BACKOFF_SEC
    max_backoff_sec: float = DEFAULT_MAX_BACKOFF_SEC
    prune_interval_sec: float = DEFAULT_PRUNE_INTERVAL_SEC
    once: bool = False


@dataclass
class PollResult:
    pages_fetched: int
    rows_inserted: int
    rows_seen: int
    gaps_recorded: int
    instance_id: Optional[str]
    cursor: int


def now_ms() -> int:
    return int(time.time() * 1000)


def read_token_file(path: Path) -> str:
    """Read controller bearer token from a mode-600 (no group/other perms) file."""
    try:
        st = os.stat(path)
    except OSError as exc:
        raise TokenFileError(f"无法读取 token 文件 {path}: {exc}") from exc

    if not stat.S_ISREG(st.st_mode):
        raise TokenFileError(f"token 路径不是普通文件: {path}")

    if os.name == "posix":
        mode = stat.S_IMODE(st.st_mode)
        if mode & 0o077:
            raise TokenFileError(
                f"token 文件权限过于宽松 ({oct(mode)}): {path}，请执行 chmod 600 \"{path}\""
            )

    try:
        token = path.read_text(encoding="utf-8").strip()
    except OSError as exc:
        raise TokenFileError(f"读取 token 文件失败 {path}: {exc}") from exc

    if not token:
        raise TokenFileError(f"token 文件为空: {path}")
    if "\n" in token or "\r" in token:
        raise TokenFileError(f"token 文件包含多行内容，请只保留单行 token: {path}")
    return token


class InstanceLock:
    """Single-instance exclusive advisory lock backed by fcntl.flock."""

    def __init__(self, path: Path) -> None:
        self.path = path
        self._fd: Optional[int] = None

    def acquire(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        fd = os.open(str(self.path), os.O_CREAT | os.O_RDWR, 0o600)
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as exc:
            os.close(fd)
            if exc.errno in (errno.EACCES, errno.EAGAIN):
                raise LockHeldError(f"已有采集实例在运行（锁文件：{self.path}）") from exc
            raise LockHeldError(f"无法获取实例锁 {self.path}: {exc}") from exc
        os.ftruncate(fd, 0)
        os.write(fd, f"{os.getpid()}\n".encode("ascii"))
        self._fd = fd

    def release(self) -> None:
        if self._fd is None:
            return
        fd = self._fd
        self._fd = None
        try:
            fcntl.flock(fd, fcntl.LOCK_UN)
        except OSError:
            pass
        try:
            os.close(fd)
        except OSError:
            pass

    def __enter__(self) -> "InstanceLock":
        self.acquire()
        return self

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        self.release()


class RequestStore:
    """SQLite WAL storage with atomic data + gap + cursor commits."""

    def __init__(self, db_path: Path) -> None:
        self.db_path = db_path
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        # isolation_level=None puts sqlite3 in manual transaction mode so
        # BEGIN IMMEDIATE / COMMIT / ROLLBACK are explicit and unambiguous.
        self.conn = sqlite3.connect(str(self.db_path), isolation_level=None, timeout=10.0)
        self.conn.execute("PRAGMA journal_mode = WAL;")
        self.conn.execute("PRAGMA synchronous = NORMAL;")
        self.conn.execute("PRAGMA busy_timeout = 5000;")
        self.conn.execute("PRAGMA foreign_keys = ON;")
        self._init_schema()

    def _init_schema(self) -> None:
        self.conn.executescript(SCHEMA_SQL)

    def close(self) -> None:
        self.conn.close()

    def get_cursor_state(self) -> tuple[Optional[str], int]:
        row = self.conn.execute(
            "SELECT instance_id, last_cursor FROM collector_state WHERE id = 1"
        ).fetchone()
        if row is None:
            return None, 0
        return row[0], int(row[1])

    def commit_page(
        self,
        *,
        prev_instance_id: Optional[str],
        instance_id: str,
        requested_cursor: int,
        next_cursor: int,
        items: list[dict[str, Any]],
        gap: bool,
        gap_reason: Optional[str],
        dropped_count: int,
        oldest_seq: Optional[int],
        latest_seq: int,
        collected_at_ms: int,
    ) -> int:
        """Atomically persist exported rows, optional gap record, and cursor state."""
        inserted = 0
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            for item in items:
                if not isinstance(item, dict):
                    raise TypeError(f"connection entry must be a dict, got {type(item).__name__}")
                failure = item.get("failure") if isinstance(item.get("failure"), dict) else None
                chains = item.get("chains")
                chains_json = json.dumps(chains, ensure_ascii=False) if chains is not None else "[]"
                cur = self.conn.execute(
                    """
                    INSERT OR IGNORE INTO connections (
                        instance_id, seq, conn_id, start_ms, ended_at_ms, duration_ms,
                        network, protocol, inbound_type,
                        source_ip, source_port, destination_ip, destination_port,
                        host, sniff_host, display_host, dns_mode,
                        process, uid, package_name,
                        rule, rule_payload, rule_index, exit_node, chains_json,
                        upload, download, mitm,
                        failure_kind, failure_message, end_reason, end_message,
                        intercept_mode, syn_count, collected_at_ms
                    ) VALUES (
                        ?, ?, ?, ?, ?, ?,
                        ?, ?, ?,
                        ?, ?, ?, ?,
                        ?, ?, ?, ?,
                        ?, ?, ?,
                        ?, ?, ?, ?, ?,
                        ?, ?, ?,
                        ?, ?, ?, ?,
                        ?, ?, ?
                    )
                    """,
                    (
                        instance_id,
                        int(item["seq"]),
                        str(item.get("id", "")),
                        int(item.get("startMs") or 0),
                        int(item.get("endedAtMs") or 0),
                        item.get("durationMs"),
                        str(item.get("network") or ""),
                        str(item.get("protocol") or ""),
                        str(item.get("inboundType") or ""),
                        item.get("sourceIp"),
                        item.get("sourcePort"),
                        item.get("destinationIp"),
                        item.get("destinationPort"),
                        item.get("host"),
                        item.get("sniffHost"),
                        str(item.get("displayHost") or item.get("host") or item.get("destinationIp") or "unknown"),
                        item.get("dnsMode"),
                        item.get("process"),
                        item.get("uid"),
                        item.get("packageName"),
                        str(item.get("rule") or ""),
                        str(item.get("rulePayload") or ""),
                        item.get("ruleIndex"),
                        str(item.get("exitNode") or ""),
                        chains_json,
                        int(item.get("upload") or 0),
                        int(item.get("download") or 0),
                        1 if item.get("mitm") else 0,
                        failure.get("kind") if failure else None,
                        failure.get("message") if failure else None,
                        item.get("endReason"),
                        item.get("endMessage"),
                        item.get("interceptMode"),
                        item.get("synCount"),
                        collected_at_ms,
                    ),
                )
                if cur.rowcount == 1:
                    inserted += 1

            if gap:
                self.conn.execute(
                    """
                    INSERT INTO export_gaps (
                        detected_at_ms, prev_instance_id, new_instance_id,
                        requested_cursor, next_cursor, reason, dropped_count,
                        oldest_seq, latest_seq
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        collected_at_ms,
                        prev_instance_id,
                        instance_id,
                        int(requested_cursor),
                        int(next_cursor),
                        str(gap_reason or "unknown"),
                        int(dropped_count),
                        oldest_seq,
                        int(latest_seq),
                    ),
                )

            self.conn.execute(
                """
                INSERT INTO collector_state (id, instance_id, last_cursor, updated_at_ms)
                VALUES (1, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    instance_id = excluded.instance_id,
                    last_cursor = excluded.last_cursor,
                    updated_at_ms = excluded.updated_at_ms
                """,
                (instance_id, int(next_cursor), collected_at_ms),
            )
            self.conn.execute("COMMIT")
        except Exception:
            if self.conn.in_transaction:
                try:
                    self.conn.execute("ROLLBACK")
                except sqlite3.Error:
                    pass
            raise
        return inserted

    def prune_older_than(self, cutoff_ms: int) -> tuple[int, int]:
        """Delete connections and gaps older than cutoff_ms."""
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            cur_conn = self.conn.execute(
                """
                DELETE FROM connections
                WHERE CASE WHEN ended_at_ms > 0 THEN ended_at_ms ELSE collected_at_ms END < ?
                """,
                (cutoff_ms,),
            )
            cur_gaps = self.conn.execute(
                "DELETE FROM export_gaps WHERE detected_at_ms < ?",
                (cutoff_ms,),
            )
            self.conn.execute("COMMIT")
            return cur_conn.rowcount, cur_gaps.rowcount
        except Exception:
            if self.conn.in_transaction:
                try:
                    self.conn.execute("ROLLBACK")
                except sqlite3.Error:
                    pass
            raise


class ExportClient:
    """HTTP client for GET /api/v1/connections/export using stdlib urllib."""

    def __init__(self, base_url: str, token: str, timeout_sec: float) -> None:
        self.base_url = base_url.rstrip("/")
        self._token = token
        self.timeout_sec = timeout_sec
        # Bypass system HTTP proxies so loopback/LAN/Tailscale controller traffic goes direct.
        self._opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def fetch_page(
        self,
        *,
        cursor: int,
        limit: int,
        instance_id: Optional[str] = None,
    ) -> dict[str, Any]:
        params: dict[str, str] = {
            "cursor": str(max(0, int(cursor))),
            "limit": str(max(1, min(1000, int(limit)))),
        }
        if instance_id:
            params["instance_id"] = instance_id
        url = f"{self.base_url}/api/v1/connections/export?{urllib.parse.urlencode(params)}"
        req = urllib.request.Request(
            url,
            method="GET",
            headers={
                "Authorization": f"Bearer {self._token}",
                "Accept": "application/json",
                "User-Agent": "concord-request-collector/1.0",
            },
        )
        try:
            with self._opener.open(req, timeout=self.timeout_sec) as resp:
                raw = resp.read().decode("utf-8", errors="replace")
        except urllib.error.HTTPError as exc:
            body_text = ""
            try:
                body_bytes = exc.read(65536)
                if isinstance(body_bytes, (bytes, bytearray)):
                    body_text = body_bytes.decode("utf-8", errors="replace")
            except http.client.IncompleteRead as inc:
                if isinstance(inc.partial, (bytes, bytearray)):
                    body_text = inc.partial.decode("utf-8", errors="replace")
            except (http.client.HTTPException, OSError, TimeoutError, ValueError, AttributeError):
                pass
            finally:
                try:
                    exc.close()
                except Exception:
                    pass
            err_code: Optional[str] = None
            err_msg = f"HTTP {exc.code}"
            try:
                parsed = json.loads(body_text)
                err_obj = parsed.get("error") if isinstance(parsed, dict) else None
                if isinstance(err_obj, dict):
                    err_code = err_obj.get("code")
                    if err_obj.get("message"):
                        err_msg = f"HTTP {exc.code} ({err_code or 'error'}): {err_obj['message']}"
            except (json.JSONDecodeError, ValueError, TypeError):
                pass
            raise TransientFetchError(err_msg, status_code=exc.code, error_code=err_code) from exc
        except http.client.HTTPException as exc:
            raise TransientFetchError(f"控制器 HTTP 响应异常 {self.base_url}: {exc}") from exc
        except (urllib.error.URLError, TimeoutError, OSError) as exc:
            raise TransientFetchError(f"无法连接控制器 {self.base_url}: {exc}") from exc

        try:
            payload = json.loads(raw)
        except json.JSONDecodeError as exc:
            raise TransientFetchError(f"响应不是有效 JSON: {exc}") from exc

        if not isinstance(payload, dict) or not payload.get("ok"):
            err_obj = payload.get("error") if isinstance(payload, dict) else None
            err_code = err_obj.get("code") if isinstance(err_obj, dict) else None
            err_msg = err_obj.get("message") if isinstance(err_obj, dict) else "unexpected response"
            raise TransientFetchError(f"接口返回错误 ({err_code or 'unknown'}): {err_msg}", error_code=err_code)

        data = payload.get("data")
        if not isinstance(data, dict) or "instanceId" not in data or "nextCursor" not in data:
            raise TransientFetchError("接口响应缺少 instanceId 或 nextCursor 字段")
        return data


class RequestCollector:
    """Main polling loop coordinator."""

    def __init__(
        self,
        config: CollectorConfig,
        store: RequestStore,
        client: ExportClient,
        *,
        clock_ms: Callable[[], int] = now_ms,
        monotonic: Callable[[], float] = time.monotonic,
    ) -> None:
        self.config = config
        self.store = store
        self.client = client
        self.clock_ms = clock_ms
        self.monotonic = monotonic
        self.stop_event = threading.Event()
        self.consecutive_failures = 0
        self._last_prune_mono = -1e9

    def request_stop(self) -> None:
        self.stop_event.set()

    def compute_backoff_sec(self, failures: int) -> float:
        if failures <= 0:
            return self.config.interval_sec
        base = max(0.05, self.config.initial_backoff_sec)
        cap = max(base, self.config.max_backoff_sec)
        exp = min(failures - 1, 20)
        return min(cap, base * (2 ** exp))

    def poll_cycle(self) -> PollResult:
        prev_instance_id, cursor = self.store.get_cursor_state()
        pages_fetched = 0
        rows_inserted = 0
        rows_seen = 0
        gaps_recorded = 0
        current_instance_id = prev_instance_id
        seen_cursors: set[int] = {cursor} if prev_instance_id is not None else set()

        while not self.stop_event.is_set():
            data = self.client.fetch_page(
                cursor=cursor,
                limit=self.config.limit,
                instance_id=prev_instance_id,
            )
            pages_fetched += 1
            raw_instance_id = data["instanceId"]
            if not isinstance(raw_instance_id, str) or not raw_instance_id:
                raise ValueError("接口响应 instanceId 必须为非空字符串")
            resp_instance_id = raw_instance_id
            raw_next_cursor = data["nextCursor"]
            if isinstance(raw_next_cursor, bool):
                raise TypeError("接口响应 nextCursor 不能为布尔值")
            next_cursor = int(raw_next_cursor)
            has_more = bool(data.get("hasMore", False))
            gap = bool(data.get("gap", False))
            gap_reason = data.get("gapReason")
            dropped_count = int(data.get("droppedCount") or 0)
            oldest_seq = data.get("oldestSeq")
            latest_seq = int(data.get("latestSeq") or 0)
            if "connections" not in data:
                raise ValueError("接口响应缺少 connections 字段")
            items = data["connections"]
            if not isinstance(items, list):
                raise TypeError("接口响应 connections 必须为列表")
            if next_cursor < 0:
                raise ValueError(f"接口响应 nextCursor 非法: {next_cursor}")

            # Defensive check: if server changed instanceId without setting gap, record it anyway.
            instance_changed = prev_instance_id is not None and resp_instance_id != prev_instance_id
            if instance_changed and not gap:
                gap = True
                gap_reason = gap_reason or "instance_changed"
            if instance_changed:
                seen_cursors.clear()

            # Validate pagination semantics against ObservabilityStore.exportClosedConnections:
            # - Without a gap, an empty page must never advance the cursor.
            if len(items) == 0 and not gap and next_cursor != cursor:
                raise ValueError(
                    f"无 gap 的空页不得推进游标: cursor={cursor} nextCursor={next_cursor}"
                )
            # - A non-empty page's last item seq must equal nextCursor.
            if len(items) > 0:
                last_item = items[-1]
                if not isinstance(last_item, dict) or "seq" not in last_item:
                    raise ValueError("接口响应非空页末条记录缺少 seq 字段")
                raw_last_seq = last_item["seq"]
                if isinstance(raw_last_seq, bool):
                    raise TypeError("接口响应记录 seq 不能为布尔值")
                last_seq = int(raw_last_seq)
                if last_seq != next_cursor:
                    raise ValueError(
                        f"非空页末条 seq ({last_seq}) 与 nextCursor ({next_cursor}) 不一致"
                    )

            # Without gap or instance change, cursor must never regress, and hasMore=true requires
            # strictly advancing cursor (otherwise stop this cycle and trigger backoff).
            if not gap and not instance_changed:
                if next_cursor < cursor:
                    raise ValueError(
                        f"无 gap 且实例未变更时游标回退: cursor={cursor} nextCursor={next_cursor}"
                    )
                if has_more and next_cursor <= cursor:
                    LOG.warning(
                        "服务端声明 hasMore=true 但游标未严格推进 (cursor=%d nextCursor=%d)，结束本轮并退避",
                        cursor,
                        next_cursor,
                    )
                    raise TransientFetchError(
                        f"服务端声明 hasMore=true 但游标未严格推进 (cursor={cursor}, nextCursor={next_cursor})"
                    )

            # Even with gap=True and non-empty items, repeating a nextCursor already seen for the
            # same instance in this cycle with hasMore=True would loop forever and spam gap rows.
            if has_more and not instance_changed and next_cursor in seen_cursors:
                LOG.warning(
                    "同实例下 hasMore=true 且 nextCursor=%d 已在本轮出现过，停止翻页并退避（不重复提交 gap）",
                    next_cursor,
                )
                raise TransientFetchError(
                    f"同实例翻页游标原地循环 (cursor={cursor}, nextCursor={next_cursor})"
                )

            inserted = self.store.commit_page(
                prev_instance_id=prev_instance_id,
                instance_id=resp_instance_id,
                requested_cursor=cursor,
                next_cursor=next_cursor,
                items=items,
                gap=gap,
                gap_reason=gap_reason,
                dropped_count=dropped_count,
                oldest_seq=int(oldest_seq) if oldest_seq is not None else None,
                latest_seq=latest_seq,
                collected_at_ms=self.clock_ms(),
            )
            rows_seen += len(items)
            rows_inserted += inserted
            if gap:
                gaps_recorded += 1
                LOG.warning(
                    "检测到导出缺口 reason=%s dropped=%d prev_instance=%s new_instance=%s cursor=%d->%d",
                    gap_reason,
                    dropped_count,
                    prev_instance_id,
                    resp_instance_id,
                    cursor,
                    next_cursor,
                )

            seen_cursors.add(next_cursor)
            prev_instance_id = resp_instance_id
            current_instance_id = resp_instance_id
            cursor = next_cursor

            if not has_more:
                break

        self._maybe_prune()
        return PollResult(
            pages_fetched=pages_fetched,
            rows_inserted=rows_inserted,
            rows_seen=rows_seen,
            gaps_recorded=gaps_recorded,
            instance_id=current_instance_id,
            cursor=cursor,
        )

    def _maybe_prune(self) -> None:
        if self.config.retention_days <= 0:
            return
        now_mono = self.monotonic()
        if now_mono - self._last_prune_mono < self.config.prune_interval_sec:
            return
        cutoff_ms = self.clock_ms() - int(self.config.retention_days * 86_400_000)
        deleted_conns, deleted_gaps = self.store.prune_older_than(cutoff_ms)
        self._last_prune_mono = now_mono
        if deleted_conns or deleted_gaps:
            LOG.info(
                "已清理超过 %d 天的历史数据: connections=%d gaps=%d",
                self.config.retention_days,
                deleted_conns,
                deleted_gaps,
            )

    def run_forever(self) -> None:
        LOG.info(
            "采集程序启动 url=%s db=%s interval=%.1fs limit=%d retention=%dd",
            self.config.base_url,
            self.config.db_path,
            self.config.interval_sec,
            self.config.limit,
            self.config.retention_days,
        )
        while not self.stop_event.is_set():
            try:
                res = self.poll_cycle()
                if self.consecutive_failures > 0:
                    LOG.info("连接恢复，已续传 cursor=%d instance=%s", res.cursor, res.instance_id)
                self.consecutive_failures = 0
                if res.rows_inserted > 0 or res.gaps_recorded > 0:
                    LOG.info(
                        "拉取完成 pages=%d inserted=%d seen=%d gaps=%d cursor=%d",
                        res.pages_fetched,
                        res.rows_inserted,
                        res.rows_seen,
                        res.gaps_recorded,
                        res.cursor,
                    )
                if self.config.once:
                    break
                sleep_sec = self.config.interval_sec
            except TransientFetchError as exc:
                self.consecutive_failures += 1
                sleep_sec = self.compute_backoff_sec(self.consecutive_failures)
                LOG.warning(
                    "拉取失败 (第 %d 次)，%.1f 秒后重试: %s",
                    self.consecutive_failures,
                    sleep_sec,
                    exc,
                )
                if self.config.once:
                    raise
            except (KeyError, ValueError, TypeError) as exc:
                self.consecutive_failures += 1
                sleep_sec = self.compute_backoff_sec(self.consecutive_failures)
                LOG.warning(
                    "响应数据格式异常 (第 %d 次)，%.1f 秒后重试: %s: %s",
                    self.consecutive_failures,
                    sleep_sec,
                    type(exc).__name__,
                    exc,
                )
                if self.config.once:
                    raise TransientFetchError(
                        f"响应数据格式异常 ({type(exc).__name__}): {exc}"
                    ) from exc
            except sqlite3.OperationalError as exc:
                if not is_recoverable_sqlite_error(exc):
                    LOG.error("SQLite 遇到不可恢复错误，即将退出: %s", exc)
                    raise
                self.consecutive_failures += 1
                sleep_sec = self.compute_backoff_sec(self.consecutive_failures)
                LOG.warning(
                    "SQLite 暂时不可用 (第 %d 次)，%.1f 秒后重试: %s",
                    self.consecutive_failures,
                    sleep_sec,
                    exc,
                )
                if self.config.once:
                    raise TransientFetchError(f"SQLite 暂时不可用: {exc}") from exc
            self.stop_event.wait(timeout=sleep_sec)
        LOG.info("采集程序已干净退出")


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Concord Surge 只读请求增量导出采集程序（SQLite WAL）",
    )
    parser.add_argument(
        "--base-url",
        default=os.environ.get("CONCORD_BASE_URL", DEFAULT_BASE_URL),
        help="控制器地址（如 http://127.0.0.1:19091、局域网或 Tailscale 地址）",
    )
    parser.add_argument(
        "--token-file",
        default=os.environ.get("CONCORD_TOKEN_FILE"),
        required=not bool(os.environ.get("CONCORD_TOKEN_FILE")),
        help="存放控制器 token 的文件路径（权限必须为 600，禁止通过命令行传入 token）",
    )
    parser.add_argument(
        "--db",
        default=os.environ.get("CONCORD_DB_PATH", DEFAULT_DB_PATH),
        help="SQLite 数据库文件路径（默认 ./requests.db）",
    )
    parser.add_argument(
        "--lock-file",
        default=os.environ.get("CONCORD_LOCK_FILE"),
        help="单实例锁文件路径（默认 <db>.lock）",
    )
    parser.add_argument(
        "--interval",
        type=float,
        default=float(os.environ.get("CONCORD_POLL_INTERVAL", DEFAULT_INTERVAL_SEC)),
        help="轮询间隔秒数（默认 30）",
    )
    parser.add_argument(
        "--limit",
        type=int,
        default=int(os.environ.get("CONCORD_PAGE_LIMIT", DEFAULT_PAGE_LIMIT)),
        help="单页拉取条数 1..1000（默认 500）",
    )
    parser.add_argument(
        "--retention-days",
        type=int,
        default=int(os.environ.get("CONCORD_RETENTION_DAYS", DEFAULT_RETENTION_DAYS)),
        help="数据保留天数，0 表示不自动清理（默认 30）",
    )
    parser.add_argument(
        "--timeout",
        type=float,
        default=float(os.environ.get("CONCORD_HTTP_TIMEOUT", DEFAULT_HTTP_TIMEOUT_SEC)),
        help="单次 HTTP 请求超时秒数（默认 15）",
    )
    parser.add_argument(
        "--initial-backoff",
        type=float,
        default=float(os.environ.get("CONCORD_INITIAL_BACKOFF", DEFAULT_INITIAL_BACKOFF_SEC)),
        help="失败首次退避秒数（默认 5）",
    )
    parser.add_argument(
        "--max-backoff",
        type=float,
        default=float(os.environ.get("CONCORD_MAX_BACKOFF", DEFAULT_MAX_BACKOFF_SEC)),
        help="指数退避上限秒数（默认 300）",
    )
    parser.add_argument(
        "--once",
        action="store_true",
        help="执行一轮拉取（含翻页）后退出",
    )
    parser.add_argument(
        "--log-level",
        default=os.environ.get("CONCORD_LOG_LEVEL", "INFO"),
        choices=["DEBUG", "INFO", "WARNING", "ERROR"],
        help="日志级别（默认 INFO）",
    )
    return parser.parse_args(argv)


def build_config(args: argparse.Namespace) -> CollectorConfig:
    db_path = Path(args.db).expanduser().resolve()
    lock_file = Path(args.lock_file).expanduser().resolve() if args.lock_file else Path(f"{db_path}.lock")
    return CollectorConfig(
        base_url=args.base_url.strip().rstrip("/"),
        token_file=Path(args.token_file).expanduser().resolve(),
        db_path=db_path,
        lock_file=lock_file,
        interval_sec=max(0.1, float(args.interval)),
        limit=max(1, min(1000, int(args.limit))),
        retention_days=max(0, int(args.retention_days)),
        http_timeout_sec=max(1.0, float(args.timeout)),
        initial_backoff_sec=max(0.1, float(args.initial_backoff)),
        max_backoff_sec=max(0.5, float(args.max_backoff)),
        once=bool(args.once),
    )


def main(argv: Optional[list[str]] = None) -> int:
    args = parse_args(sys.argv[1:] if argv is None else argv)
    logging.basicConfig(
        level=getattr(logging, args.log_level),
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )
    config = build_config(args)

    try:
        token = read_token_file(config.token_file)
    except TokenFileError as exc:
        LOG.error("%s", exc)
        return 2

    lock = InstanceLock(config.lock_file)
    try:
        lock.acquire()
    except LockHeldError as exc:
        LOG.error("%s", exc)
        return 2

    store: Optional[RequestStore] = None
    try:
        store = RequestStore(config.db_path)
        client = ExportClient(config.base_url, token, config.http_timeout_sec)
        collector = RequestCollector(config, store, client)

        def _handle_signal(signum: int, _frame: Any) -> None:
            LOG.info("收到信号 %s，准备干净退出...", signum)
            collector.request_stop()

        signal.signal(signal.SIGTERM, _handle_signal)
        signal.signal(signal.SIGINT, _handle_signal)

        collector.run_forever()
        return 0
    except TransientFetchError as exc:
        LOG.error("单次拉取失败: %s", exc)
        return 1
    finally:
        if store is not None:
            store.close()
        lock.release()


if __name__ == "__main__":
    raise SystemExit(main())
