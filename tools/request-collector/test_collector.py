#!/usr/bin/env python3
"""Unit tests for Concord Surge request collector using a local fake HTTP server."""

from __future__ import annotations

import http.client
import json
import os
import signal
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Optional
from urllib.parse import parse_qs, urlparse

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))

import collector  # noqa: E402


class FakeControllerState:
    """In-memory fake Concord Surge controller export buffer for testing."""

    def __init__(self, token: str, capacity: int = 100, instance_id: str = "inst-1") -> None:
        self.lock = threading.Lock()
        self.token = token
        self.capacity = capacity
        self.instance_id = instance_id
        self.enabled = True
        self.fail_next = 0
        self.seq = 0
        self.evicted_through = 0
        self.buffer: list[dict[str, Any]] = []
        self.request_log: list[dict[str, Any]] = []

    def push_event(
        self,
        *,
        host: str = "ads.example.com",
        process: str = "com.example.app",
        exit_node: str = "REJECT-DROP",
        intercept_mode: Optional[str] = "post_handshake_hold",
        syn_count: Optional[int] = None,
        start_ms: Optional[int] = None,
        ended_at_ms: Optional[int] = None,
        upload: int = 0,
        download: int = 0,
    ) -> int:
        with self.lock:
            self.seq += 1
            seq = self.seq
            actual_start = collector.now_ms() - 1000 if start_ms is None else start_ms
            actual_end = actual_start + 500 if ended_at_ms is None else ended_at_ms
            rec = {
                "seq": seq,
                "id": str(seq),
                "start": "2027-01-01T11:30:00Z",
                "startMs": actual_start,
                "endedAt": "2027-01-01T11:30:01Z",
                "endedAtMs": actual_end,
                "durationMs": max(0, actual_end - actual_start),
                "network": "tcp",
                "protocol": "HTTPS",
                "inboundType": "tun",
                "sourceIp": "172.19.0.1",
                "sourcePort": 40000 + (seq % 10000),
                "destinationIp": "1.2.3.4",
                "destinationPort": 443,
                "host": host,
                "sniffHost": None,
                "displayHost": host,
                "dnsMode": "fake-ip",
                "process": process,
                "uid": 10100,
                "packageName": process,
                "rule": "DOMAIN-SUFFIX",
                "rulePayload": host,
                "ruleIndex": 1,
                "chains": [exit_node],
                "exitNode": exit_node,
                "upload": upload,
                "download": download,
                "mitm": False,
                "failure": None,
                "endReason": "finished",
                "endMessage": None,
                "interceptMode": intercept_mode,
                "synCount": syn_count,
            }
            self.buffer.append(rec)
            while len(self.buffer) > self.capacity:
                evicted = self.buffer.pop(0)
                self.evicted_through = max(self.evicted_through, evicted["seq"])
            return seq

    def restart(self, new_instance_id: str) -> None:
        with self.lock:
            self.instance_id = new_instance_id
            self.seq = 0
            self.evicted_through = 0
            self.buffer.clear()

    def handle_export(self, cursor: int, limit: int, expected_instance_id: Optional[str]) -> tuple[int, dict[str, Any]]:
        with self.lock:
            self.request_log.append(
                {
                    "cursor": cursor,
                    "limit": limit,
                    "instance_id": expected_instance_id,
                    "time": time.monotonic(),
                }
            )
            if self.fail_next > 0:
                self.fail_next -= 1
                return 503, {"ok": False, "error": {"code": "unavailable", "message": "temporary failure"}}
            if not self.enabled:
                return 403, {"ok": False, "error": {"code": "export_disabled", "message": "export disabled"}}

            gap = False
            gap_reason = None
            dropped_count = 0
            effective_cursor = cursor

            if expected_instance_id and expected_instance_id != self.instance_id:
                gap = True
                gap_reason = "instance_changed"
                effective_cursor = 0
                dropped_count = self.evicted_through
            elif cursor > self.seq:
                gap = True
                gap_reason = "cursor_ahead"
                effective_cursor = 0
                dropped_count = self.evicted_through
            elif cursor < self.evicted_through:
                gap = True
                gap_reason = "cursor_expired"
                dropped_count = self.evicted_through - cursor
                effective_cursor = self.evicted_through

            eligible = [item for item in self.buffer if item["seq"] > effective_cursor]
            page = eligible[:limit]
            has_more = len(eligible) > limit
            next_cursor = page[-1]["seq"] if page else (self.seq if gap else effective_cursor)
            return 200, {
                "ok": True,
                "data": {
                    "instanceId": self.instance_id,
                    "cursor": cursor,
                    "nextCursor": next_cursor,
                    "hasMore": has_more,
                    "gap": gap,
                    "gapReason": gap_reason,
                    "droppedCount": dropped_count,
                    "oldestSeq": self.buffer[0]["seq"] if self.buffer else None,
                    "latestSeq": self.seq,
                    "bufferedCount": len(self.buffer),
                    "bufferCapacity": self.capacity,
                    "connections": page,
                },
            }


def start_fake_server(state: FakeControllerState) -> tuple[ThreadingHTTPServer, threading.Thread, str]:
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            auth = self.headers.get("Authorization", "")
            if auth != f"Bearer {state.token}":
                self._send_json(401, {"ok": False, "error": {"code": "unauthorized", "message": "bad token"}})
                return
            parsed = urlparse(self.path)
            if parsed.path != "/api/v1/connections/export":
                self._send_json(404, {"ok": False, "error": {"code": "not_found", "message": "no such endpoint"}})
                return
            qs = parse_qs(parsed.query)
            cursor = int(qs.get("cursor", ["0"])[0])
            limit = int(qs.get("limit", ["200"])[0])
            inst = qs.get("instance_id", qs.get("instanceId", [None]))[0]
            status, payload = state.handle_export(cursor, limit, inst)
            self._send_json(status, payload)

        def _send_json(self, status: int, payload: dict[str, Any]) -> None:
            body = json.dumps(payload).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            return

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    host, port = server.server_address
    return server, thread, f"http://{host}:{port}"


class CollectorTestCase(unittest.TestCase):
    def setUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory()
        self.root = Path(self.tmpdir.name)
        self.token = "test-secret-token-0123456789abcdef"
        self.token_file = self.root / "token"
        self.token_file.write_text(self.token + "\n", encoding="utf-8")
        os.chmod(self.token_file, 0o600)
        self.db_path = self.root / "requests.db"
        self.lock_path = self.root / "requests.db.lock"

    def tearDown(self) -> None:
        self.tmpdir.cleanup()

    def _make_collector(
        self,
        base_url: str,
        *,
        limit: int = 2,
        retention_days: int = 30,
        interval_sec: float = 0.05,
        initial_backoff_sec: float = 0.05,
        max_backoff_sec: float = 0.2,
    ) -> tuple[collector.RequestStore, collector.RequestCollector]:
        cfg = collector.CollectorConfig(
            base_url=base_url,
            token_file=self.token_file,
            db_path=self.db_path,
            lock_file=self.lock_path,
            interval_sec=interval_sec,
            limit=limit,
            retention_days=retention_days,
            http_timeout_sec=5.0,
            initial_backoff_sec=initial_backoff_sec,
            max_backoff_sec=max_backoff_sec,
            prune_interval_sec=0.0,
        )
        store = collector.RequestStore(self.db_path)
        client = collector.ExportClient(base_url, self.token, cfg.http_timeout_sec)
        return store, collector.RequestCollector(cfg, store, client)

    def test_token_file_permissions_enforced(self) -> None:
        os.chmod(self.token_file, 0o644)
        with self.assertRaises(collector.TokenFileError):
            collector.read_token_file(self.token_file)

        os.chmod(self.token_file, 0o600)
        self.assertEqual(collector.read_token_file(self.token_file), self.token)

    def test_single_instance_lock_blocks_second_holder(self) -> None:
        lock1 = collector.InstanceLock(self.lock_path)
        lock2 = collector.InstanceLock(self.lock_path)
        lock1.acquire()
        try:
            with self.assertRaises(collector.LockHeldError):
                lock2.acquire()
        finally:
            lock1.release()
        lock2.acquire()
        lock2.release()

    def test_pagination_resume_dedup_and_wal_mode(self) -> None:
        state = FakeControllerState(self.token, capacity=50, instance_id="inst-A")
        for i in range(5):
            state.push_event(
                host=f"h{i}.example.com",
                intercept_mode="pre_connect_drop" if i % 2 == 0 else "post_handshake_hold",
                syn_count=3 if i % 2 == 0 else None,
            )
        server, _, url = start_fake_server(state)
        store, coll = self._make_collector(url, limit=2)
        try:
            # Verify SQLite WAL mode is enabled.
            mode = store.conn.execute("PRAGMA journal_mode;").fetchone()[0]
            self.assertEqual(mode.lower(), "wal")

            # First cycle drains all 5 items across 3 pages (2 + 2 + 1).
            res1 = coll.poll_cycle()
            self.assertEqual(res1.pages_fetched, 3)
            self.assertEqual(res1.rows_inserted, 5)
            self.assertEqual(res1.cursor, 5)
            self.assertEqual(res1.instance_id, "inst-A")
            self.assertEqual(store.get_cursor_state(), ("inst-A", 5))

            # Push 2 more and resume from cursor=5 without re-fetching 1..5.
            state.push_event(host="h5.example.com")
            state.push_event(host="h6.example.com")
            res2 = coll.poll_cycle()
            self.assertEqual(res2.pages_fetched, 1)
            self.assertEqual(res2.rows_inserted, 2)
            self.assertEqual(res2.cursor, 7)

            # Force cursor rewind to verify UNIQUE(instance_id, seq) deduplication.
            store.conn.execute("UPDATE collector_state SET last_cursor = 3 WHERE id = 1")
            res3 = coll.poll_cycle()
            self.assertEqual(res3.rows_seen, 4)
            self.assertEqual(res3.rows_inserted, 0)
            self.assertEqual(res3.cursor, 7)

            total = store.conn.execute("SELECT COUNT(*) FROM connections").fetchone()[0]
            self.assertEqual(total, 7)
            syn_val = store.conn.execute(
                "SELECT syn_count, intercept_mode FROM connections WHERE seq = 1"
            ).fetchone()
            self.assertEqual(syn_val, (3, "pre_connect_drop"))
        finally:
            store.close()
            server.shutdown()
            server.server_close()

    def test_gap_eviction_and_core_restart_recorded_in_gaps_table(self) -> None:
        state = FakeControllerState(self.token, capacity=3, instance_id="inst-A")
        state.push_event(host="a1.test")
        state.push_event(host="a2.test")
        server, _, url = start_fake_server(state)
        store, coll = self._make_collector(url, limit=10)
        try:
            r1 = coll.poll_cycle()
            self.assertEqual(r1.rows_inserted, 2)
            self.assertEqual(r1.gaps_recorded, 0)

            # Overflow buffer (capacity=3): push seq 3..7 -> buffer keeps [5, 6, 7], evicting 3, 4.
            for i in range(3, 8):
                state.push_event(host=f"a{i}.test")
            r2 = coll.poll_cycle()
            self.assertEqual(r2.rows_inserted, 3)
            self.assertEqual(r2.gaps_recorded, 1)
            self.assertEqual(r2.cursor, 7)

            # Core restarts with new instance_id and seq starting at 1.
            state.restart("inst-B")
            state.push_event(host="b1.test")
            state.push_event(host="b2.test")
            r3 = coll.poll_cycle()
            self.assertEqual(r3.instance_id, "inst-B")
            self.assertEqual(r3.cursor, 2)
            self.assertEqual(r3.rows_inserted, 2)
            self.assertEqual(r3.gaps_recorded, 1)

            gaps = store.conn.execute(
                "SELECT prev_instance_id, new_instance_id, reason, dropped_count FROM export_gaps ORDER BY id"
            ).fetchall()
            self.assertEqual(
                gaps,
                [
                    ("inst-A", "inst-A", "cursor_expired", 2),
                    ("inst-A", "inst-B", "instance_changed", 0),
                ],
            )
            # Both instances' rows coexist cleanly without seq collision.
            by_inst = store.conn.execute(
                "SELECT instance_id, COUNT(*) FROM connections GROUP BY instance_id ORDER BY instance_id"
            ).fetchall()
            self.assertEqual(by_inst, [("inst-A", 5), ("inst-B", 2)])
        finally:
            store.close()
            server.shutdown()
            server.server_close()

    def test_backoff_cap_recovery_and_retention_pruning(self) -> None:
        state = FakeControllerState(self.token, capacity=20, instance_id="inst-A")
        state.fail_next = 3
        old_ms = 1_600_000_000_000
        fresh_ms = 1_700_000_000_000
        state.push_event(host="old.test", start_ms=old_ms, ended_at_ms=old_ms + 100)
        state.push_event(host="fresh.test", start_ms=fresh_ms, ended_at_ms=fresh_ms + 100)

        server, _, url = start_fake_server(state)
        cfg = collector.CollectorConfig(
            base_url=url,
            token_file=self.token_file,
            db_path=self.db_path,
            lock_file=self.lock_path,
            interval_sec=0.05,
            limit=10,
            retention_days=30,
            http_timeout_sec=5.0,
            initial_backoff_sec=0.05,
            max_backoff_sec=0.15,
            prune_interval_sec=0.0,
        )
        stop_holder: list[collector.RequestCollector] = []
        ready = threading.Event()
        worker_errors: list[BaseException] = []

        def _run() -> None:
            store = collector.RequestStore(self.db_path)
            try:
                client = collector.ExportClient(url, self.token, cfg.http_timeout_sec)
                coll = collector.RequestCollector(cfg, store, client, clock_ms=lambda: fresh_ms + 1000)
                stop_holder.append(coll)
                ready.set()
                coll.run_forever()
            except BaseException as exc:  # pragma: no cover
                worker_errors.append(exc)
                ready.set()
            finally:
                store.close()

        # Verify exponential backoff calculation & cap directly.
        probe_store = collector.RequestStore(self.root / "probe.db")
        try:
            probe_coll = collector.RequestCollector(cfg, probe_store, collector.ExportClient(url, self.token, 5.0))
            self.assertAlmostEqual(probe_coll.compute_backoff_sec(1), 0.05)
            self.assertAlmostEqual(probe_coll.compute_backoff_sec(2), 0.10)
            self.assertAlmostEqual(probe_coll.compute_backoff_sec(3), 0.15)
            self.assertAlmostEqual(probe_coll.compute_backoff_sec(10), 0.15)
        finally:
            probe_store.close()

        t = threading.Thread(target=_run, daemon=True)
        t.start()
        ready.wait(timeout=3.0)
        try:
            deadline = time.monotonic() + 5.0
            while time.monotonic() < deadline:
                if self.db_path.exists():
                    con = sqlite3.connect(str(self.db_path))
                    try:
                        row = con.execute("SELECT instance_id, last_cursor FROM collector_state WHERE id = 1").fetchone()
                        if row == ("inst-A", 2):
                            break
                    except sqlite3.OperationalError:
                        pass
                    finally:
                        con.close()
                time.sleep(0.03)
            if stop_holder:
                stop_holder[0].request_stop()
            t.join(timeout=3.0)
            self.assertEqual(worker_errors, [])
            self.assertFalse(t.is_alive())
            con = sqlite3.connect(str(self.db_path))
            try:
                row = con.execute("SELECT instance_id, last_cursor FROM collector_state WHERE id = 1").fetchone()
                self.assertEqual(row, ("inst-A", 2))
                # Retention pruned old.test (>30 days old) and kept fresh.test.
                hosts = [r[0] for r in con.execute("SELECT host FROM connections").fetchall()]
                self.assertEqual(hosts, ["fresh.test"])
            finally:
                con.close()
        finally:
            server.shutdown()
            server.server_close()

    def test_queries_sql_executes_against_populated_db(self) -> None:
        store = collector.RequestStore(self.db_path)
        try:
            now = collector.now_ms()
            store.commit_page(
                prev_instance_id=None,
                instance_id="inst-sql",
                requested_cursor=0,
                next_cursor=2,
                items=[
                    {
                        "seq": 1,
                        "id": "1",
                        "startMs": now - 5_000,
                        "endedAtMs": now - 4_000,
                        "durationMs": 1000,
                        "network": "tcp",
                        "protocol": "HTTPS",
                        "inboundType": "tun",
                        "destinationPort": 443,
                        "displayHost": "ads.example.com",
                        "packageName": "com.example.app",
                        "exitNode": "REJECT-DROP",
                        "interceptMode": "pre_connect_drop",
                        "synCount": 3,
                        "upload": 0,
                        "download": 0,
                    },
                    {
                        "seq": 2,
                        "id": "2",
                        "startMs": now - 3_000,
                        "endedAtMs": now - 2_000,
                        "durationMs": 1000,
                        "network": "tcp",
                        "protocol": "HTTPS",
                        "inboundType": "tun",
                        "destinationPort": 443,
                        "displayHost": "ads.example.com",
                        "packageName": "com.example.app",
                        "exitNode": "REJECT-DROP",
                        "interceptMode": "post_handshake_hold",
                        "synCount": None,
                        "upload": 517,
                        "download": 0,
                    },
                ],
                gap=True,
                gap_reason="cursor_expired",
                dropped_count=4,
                oldest_seq=1,
                latest_seq=2,
                collected_at_ms=now,
            )
            sql = (SCRIPT_DIR / "queries.sql").read_text(encoding="utf-8")
            statements = [s.strip() for s in sql.split(";") if s.strip() and not all(line.strip().startswith("--") for line in s.strip().splitlines())]
            self.assertEqual(len(statements), 4)
            for stmt in statements:
                rows = store.conn.execute(stmt).fetchall()
                self.assertGreaterEqual(len(rows), 1)
        finally:
            store.close()

    def test_sigterm_clean_exit_and_no_token_in_logs(self) -> None:
        state = FakeControllerState(self.token, capacity=20, instance_id="inst-sig")
        state.push_event(host="sigterm.test")
        server, _, url = start_fake_server(state)
        try:
            proc = subprocess.Popen(
                [
                    sys.executable,
                    str(SCRIPT_DIR / "collector.py"),
                    "--base-url",
                    url,
                    "--token-file",
                    str(self.token_file),
                    "--db",
                    str(self.db_path),
                    "--lock-file",
                    str(self.lock_path),
                    "--interval",
                    "30",
                    "--retention-days",
                    "0",
                ],
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
            )
            try:
                deadline = time.monotonic() + 5.0
                while time.monotonic() < deadline:
                    if self.db_path.exists():
                        con = sqlite3.connect(str(self.db_path))
                        try:
                            row = con.execute("SELECT COUNT(*) FROM connections").fetchone()
                            if row and row[0] >= 1:
                                break
                        except sqlite3.OperationalError:
                            pass
                        finally:
                            con.close()
                    time.sleep(0.05)

                proc.send_signal(signal.SIGTERM)
                stdout, stderr = proc.communicate(timeout=5.0)
                self.assertEqual(proc.returncode, 0, f"stderr={stderr}")
                self.assertNotIn(self.token, stdout)
                self.assertNotIn(self.token, stderr)
            finally:
                if proc.poll() is None:
                    proc.kill()
                    proc.wait(timeout=3.0)

            # After clean exit, lock must be released and data persisted.
            lock = collector.InstanceLock(self.lock_path)
            lock.acquire()
            lock.release()
            con = sqlite3.connect(str(self.db_path))
            try:
                hosts = [r[0] for r in con.execute("SELECT host FROM connections").fetchall()]
                self.assertEqual(hosts, ["sigterm.test"])
            finally:
                con.close()
        finally:
            server.shutdown()
            server.server_close()

    def _start_scripted_raw_http_server(
        self, responses: list[bytes]
    ) -> tuple[socket.socket, threading.Thread, str]:
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind(("127.0.0.1", 0))
        srv.listen(8)
        srv.settimeout(5.0)
        port = srv.getsockname()[1]
        idx = 0

        def _serve() -> None:
            nonlocal idx
            while idx < len(responses):
                try:
                    conn, _ = srv.accept()
                except OSError:
                    break
                try:
                    conn.settimeout(2.0)
                    # Drain HTTP request headers.
                    buf = b""
                    while b"\r\n\r\n" not in buf:
                        chunk = conn.recv(4096)
                        if not chunk:
                            break
                        buf += chunk
                    payload = responses[idx]
                    idx += 1
                    conn.sendall(payload)
                finally:
                    try:
                        conn.close()
                    except OSError:
                        pass

        thread = threading.Thread(target=_serve, daemon=True)
        thread.start()
        return srv, thread, f"http://127.0.0.1:{port}"

    def test_incomplete_read_on_200_and_http_error_becomes_transient_and_recovers(self) -> None:
        now = collector.now_ms()
        valid_body = json.dumps(
            {
                "ok": True,
                "data": {
                    "instanceId": "inst-trunc",
                    "cursor": 0,
                    "nextCursor": 2,
                    "hasMore": False,
                    "gap": False,
                    "gapReason": None,
                    "droppedCount": 0,
                    "oldestSeq": 1,
                    "latestSeq": 2,
                    "connections": [
                        {"seq": 1, "id": "1", "startMs": now - 2000, "endedAtMs": now - 1500, "displayHost": "a.test"},
                        {"seq": 2, "id": "2", "startMs": now - 1000, "endedAtMs": now - 500, "displayHost": "b.test"},
                    ],
                },
            }
        ).encode("utf-8")
        truncated_200 = (
            b"HTTP/1.1 200 OK\r\n"
            b"Content-Type: application/json\r\n"
            b"Content-Length: 500\r\n"
            b"Connection: close\r\n\r\n"
            b'{"ok":true,"data":'
        )
        truncated_503 = (
            b"HTTP/1.1 503 Service Unavailable\r\n"
            b"Content-Type: application/json\r\n"
            b"Content-Length: 500\r\n"
            b"Connection: close\r\n\r\n"
            b'{"ok":false,"error":'
        )
        valid_200 = (
            b"HTTP/1.1 200 OK\r\n"
            b"Content-Type: application/json\r\n"
            + f"Content-Length: {len(valid_body)}\r\n".encode("ascii")
            + b"Connection: close\r\n\r\n"
            + valid_body
        )

        srv, thread, url = self._start_scripted_raw_http_server(
            [truncated_200, truncated_503, truncated_200, truncated_503, valid_200]
        )
        store, coll = self._make_collector(url, interval_sec=0.02, initial_backoff_sec=0.02, max_backoff_sec=0.05)
        try:
            # Direct fetch_page checks: both truncated 200 (IncompleteRead) and truncated 503 (HTTPError)
            # must be normalized into TransientFetchError.
            with self.assertRaises(collector.TransientFetchError):
                coll.client.fetch_page(cursor=0, limit=10)
            with self.assertRaises(collector.TransientFetchError) as ctx_503:
                coll.client.fetch_page(cursor=0, limit=10)
            self.assertEqual(ctx_503.exception.status_code, 503)

            # run_forever should survive truncated 200 + truncated 503 and persist the valid 3rd response.
            orig_commit = store.commit_page

            def _commit_and_stop(**kwargs: Any) -> int:
                inserted = orig_commit(**kwargs)
                coll.request_stop()
                return inserted

            store.commit_page = _commit_and_stop  # type: ignore[method-assign]
            coll.run_forever()

            self.assertEqual(store.get_cursor_state(), ("inst-trunc", 2))
            hosts = [r[0] for r in store.conn.execute("SELECT display_host FROM connections ORDER BY seq").fetchall()]
            self.assertEqual(hosts, ["a.test", "b.test"])
        finally:
            store.close()
            srv.close()
            thread.join(timeout=2.0)

    def test_recoverable_sqlite_locked_retries_without_advancing_cursor_or_losing_data(self) -> None:
        state = FakeControllerState(self.token, capacity=20, instance_id="inst-lock")
        state.push_event(host="lock1.test")
        state.push_event(host="lock2.test")
        server, _, url = start_fake_server(state)
        store, coll = self._make_collector(url, limit=10, interval_sec=0.02, initial_backoff_sec=0.02, max_backoff_sec=0.05)
        try:
            orig_commit = store.commit_page
            attempts = 0

            def _flaky_commit(**kwargs: Any) -> int:
                nonlocal attempts
                attempts += 1
                if attempts <= 2:
                    raise sqlite3.OperationalError("database is locked")
                inserted = orig_commit(**kwargs)
                coll.request_stop()
                return inserted

            store.commit_page = _flaky_commit  # type: ignore[method-assign]
            with self.assertLogs(collector.LOG, level="WARNING") as logs:
                coll.run_forever()

            self.assertEqual(attempts, 3)
            self.assertEqual(store.get_cursor_state(), ("inst-lock", 2))
            hosts = [r[0] for r in store.conn.execute("SELECT host FROM connections ORDER BY seq").fetchall()]
            self.assertEqual(hosts, ["lock1.test", "lock2.test"])
            self.assertTrue(any("database is locked" in m for m in logs.output))
        finally:
            store.close()
            server.shutdown()
            server.server_close()

    def test_malformed_response_errors_retry_without_advancing_cursor_or_losing_data(self) -> None:
        now = collector.now_ms()
        store, coll = self._make_collector(
            "http://127.0.0.1:1",
            limit=10,
            interval_sec=0.02,
            initial_backoff_sec=0.02,
            max_backoff_sec=0.05,
        )
        try:
            pages: list[dict[str, Any]] = [
                # 1. KeyError on 2nd item ("seq" missing) -> 1st item must roll back, cursor stays 0.
                {
                    "instanceId": "inst-bad",
                    "nextCursor": 2,
                    "hasMore": False,
                    "connections": [
                        {"seq": 1, "id": "1", "startMs": now - 2000, "endedAtMs": now - 1500, "displayHost": "partial.test"},
                        {"id": "2", "displayHost": "missing-seq.test"},
                    ],
                },
                # 2. ValueError on nextCursor.
                {
                    "instanceId": "inst-bad",
                    "nextCursor": "not-an-int",
                    "hasMore": False,
                    "connections": [],
                },
                # 3. TypeError on non-dict entry inside connections.
                {
                    "instanceId": "inst-bad",
                    "nextCursor": 2,
                    "hasMore": False,
                    "connections": ["not-a-dict"],
                },
                # 4. Valid page that must receive cursor=0 and commit both items.
                {
                    "instanceId": "inst-bad",
                    "nextCursor": 2,
                    "hasMore": False,
                    "connections": [
                        {"seq": 1, "id": "1", "startMs": now - 2000, "endedAtMs": now - 1500, "displayHost": "ok1.test"},
                        {"seq": 2, "id": "2", "startMs": now - 1000, "endedAtMs": now - 500, "displayHost": "ok2.test"},
                    ],
                },
            ]
            seen_cursors: list[int] = []

            def _fake_fetch_page(*, cursor: int, limit: int, instance_id: Optional[str] = None) -> dict[str, Any]:
                seen_cursors.append(cursor)
                page = pages.pop(0)
                if not pages:
                    orig_commit = store.commit_page

                    def _commit_and_stop(**kwargs: Any) -> int:
                        inserted = orig_commit(**kwargs)
                        coll.request_stop()
                        return inserted

                    store.commit_page = _commit_and_stop  # type: ignore[method-assign]
                return page

            coll.client.fetch_page = _fake_fetch_page  # type: ignore[method-assign]
            with self.assertLogs(collector.LOG, level="WARNING") as logs:
                coll.run_forever()

            # Cursor never advanced across the 3 malformed pages.
            self.assertEqual(seen_cursors, [0, 0, 0, 0])
            self.assertEqual(store.get_cursor_state(), ("inst-bad", 2))
            hosts = [r[0] for r in store.conn.execute("SELECT display_host FROM connections ORDER BY seq").fetchall()]
            self.assertEqual(hosts, ["ok1.test", "ok2.test"])
            self.assertGreaterEqual(len(logs.output), 3)
        finally:
            store.close()

    def test_unrecoverable_sqlite_errors_propagate_and_exit(self) -> None:
        for fatal_exc in (
            sqlite3.DatabaseError("database disk image is malformed"),
            sqlite3.OperationalError("disk I/O error"),
            sqlite3.OperationalError("database or disk is full"),
        ):
            with self.subTest(error=str(fatal_exc)):
                store, coll = self._make_collector(
                    "http://127.0.0.1:1",
                    interval_sec=0.02,
                    initial_backoff_sec=0.02,
                    max_backoff_sec=0.05,
                )
                try:
                    def _raise_fatal(*, cursor: int, limit: int, instance_id: Optional[str] = None) -> dict[str, Any]:
                        raise fatal_exc

                    coll.client.fetch_page = _raise_fatal  # type: ignore[method-assign]
                    with self.assertRaises(type(fatal_exc)):
                        coll.run_forever()
                finally:
                    store.close()

    def test_missing_null_nonlist_connections_and_invalid_pagination_do_not_advance_cursor(self) -> None:
        now = collector.now_ms()
        bad_pages: list[tuple[str, dict[str, Any]]] = [
            (
                "missing_connections",
                {"instanceId": "inst-p", "nextCursor": 5, "hasMore": False, "gap": False},
            ),
            (
                "null_connections",
                {"instanceId": "inst-p", "nextCursor": 5, "hasMore": False, "gap": False, "connections": None},
            ),
            (
                "nonlist_connections",
                {"instanceId": "inst-p", "nextCursor": 5, "hasMore": False, "gap": False, "connections": {"seq": 1}},
            ),
            (
                "empty_no_gap_advances_cursor",
                {"instanceId": "inst-p", "nextCursor": 5, "hasMore": False, "gap": False, "connections": []},
            ),
            (
                "nonempty_last_seq_mismatch_next_cursor",
                {
                    "instanceId": "inst-p",
                    "nextCursor": 9,
                    "hasMore": False,
                    "gap": False,
                    "connections": [
                        {"seq": 1, "id": "1", "startMs": now - 1000, "endedAtMs": now - 500, "displayHost": "a.test"},
                    ],
                },
            ),
        ]
        for label, bad_page in bad_pages:
            with self.subTest(case=label):
                db_path = self.root / f"{label}.db"
                store = collector.RequestStore(db_path)
                cfg = collector.CollectorConfig(
                    base_url="http://127.0.0.1:1",
                    token_file=self.token_file,
                    db_path=db_path,
                    lock_file=self.root / f"{label}.lock",
                    interval_sec=0.02,
                    limit=10,
                    retention_days=0,
                    http_timeout_sec=5.0,
                    initial_backoff_sec=0.02,
                    max_backoff_sec=0.05,
                )
                coll = collector.RequestCollector(cfg, store, collector.ExportClient("http://127.0.0.1:1", self.token, 5.0))
                try:
                    pages = [
                        bad_page,
                        {
                            "instanceId": "inst-p",
                            "nextCursor": 1,
                            "hasMore": False,
                            "gap": False,
                            "connections": [
                                {"seq": 1, "id": "1", "startMs": now - 1000, "endedAtMs": now - 500, "displayHost": "ok.test"},
                            ],
                        },
                    ]
                    seen_cursors: list[int] = []

                    def _fake_fetch(*, cursor: int, limit: int, instance_id: Optional[str] = None) -> dict[str, Any]:
                        seen_cursors.append(cursor)
                        page = pages.pop(0)
                        if not pages:
                            orig_commit = store.commit_page

                            def _commit_and_stop(**kwargs: Any) -> int:
                                inserted = orig_commit(**kwargs)
                                coll.request_stop()
                                return inserted

                            store.commit_page = _commit_and_stop  # type: ignore[method-assign]
                        return page

                    coll.client.fetch_page = _fake_fetch  # type: ignore[method-assign]
                    coll.run_forever()
                    self.assertEqual(seen_cursors, [0, 0], f"{label} advanced cursor unexpectedly")
                    self.assertEqual(store.get_cursor_state(), ("inst-p", 1))
                    count = store.conn.execute("SELECT COUNT(*) FROM connections").fetchone()[0]
                    self.assertEqual(count, 1)
                finally:
                    store.close()

    def test_has_more_without_strict_cursor_progress_stops_cycle_and_backs_off(self) -> None:
        now = collector.now_ms()
        store, coll = self._make_collector(
            "http://127.0.0.1:1",
            limit=10,
            interval_sec=0.02,
            initial_backoff_sec=0.03,
            max_backoff_sec=0.10,
        )
        try:
            # Seed cursor to seq=2 on inst-spin.
            store.commit_page(
                prev_instance_id=None,
                instance_id="inst-spin",
                requested_cursor=0,
                next_cursor=2,
                items=[
                    {"seq": 1, "id": "1", "startMs": now - 2000, "endedAtMs": now - 1500, "displayHost": "seed1.test"},
                    {"seq": 2, "id": "2", "startMs": now - 1000, "endedAtMs": now - 500, "displayHost": "seed2.test"},
                ],
                gap=False,
                gap_reason=None,
                dropped_count=0,
                oldest_seq=1,
                latest_seq=2,
                collected_at_ms=now,
            )

            fetch_calls = 0

            def _spinning_fetch(*, cursor: int, limit: int, instance_id: Optional[str] = None) -> dict[str, Any]:
                nonlocal fetch_calls
                fetch_calls += 1
                if fetch_calls > 3:
                    raise AssertionError("poll_cycle spun without breaking on non-advancing hasMore=true")
                return {
                    "instanceId": "inst-spin",
                    "nextCursor": 2,
                    "hasMore": True,
                    "gap": False,
                    "connections": [
                        {"seq": 2, "id": "2", "startMs": now - 1000, "endedAtMs": now - 500, "displayHost": "dup2.test"},
                    ],
                }

            coll.client.fetch_page = _spinning_fetch  # type: ignore[method-assign]
            with self.assertRaises(collector.TransientFetchError):
                coll.poll_cycle()
            self.assertEqual(fetch_calls, 1)

            # Verify run_forever applies backoff (consecutive_failures increments) instead of busy spinning.
            fetch_calls = 0
            observed_waits: list[float] = []
            orig_wait = coll.stop_event.wait

            def _record_wait(timeout: Optional[float] = None) -> bool:
                if timeout is not None:
                    observed_waits.append(timeout)
                if len(observed_waits) >= 2:
                    coll.request_stop()
                    return True
                return orig_wait(timeout=0.0)

            coll.stop_event.wait = _record_wait  # type: ignore[method-assign]
            coll.run_forever()
            self.assertEqual(fetch_calls, 2)
            self.assertEqual(len(observed_waits), 2)
            self.assertGreater(observed_waits[1], observed_waits[0])
        finally:
            store.close()

    def test_gap_nonempty_loop_stops_without_duplicate_gap_while_cursor_ahead_still_works(self) -> None:
        now = collector.now_ms()
        # Part 1: server repeatedly returns gap=True + hasMore=True + same nextCursor + non-empty items.
        store, coll = self._make_collector(
            "http://127.0.0.1:1",
            limit=10,
            interval_sec=0.02,
            initial_backoff_sec=0.03,
            max_backoff_sec=0.10,
        )
        try:
            fetch_calls = 0

            def _looping_gap_fetch(*, cursor: int, limit: int, instance_id: Optional[str] = None) -> dict[str, Any]:
                nonlocal fetch_calls
                fetch_calls += 1
                if fetch_calls > 4:
                    raise AssertionError("poll_cycle spun on repeated gap=True non-empty page")
                return {
                    "instanceId": "inst-gap-loop",
                    "nextCursor": 10,
                    "hasMore": True,
                    "gap": True,
                    "gapReason": "cursor_expired",
                    "droppedCount": 3,
                    "oldestSeq": 10,
                    "latestSeq": 10,
                    "connections": [
                        {"seq": 10, "id": "10", "startMs": now - 1000, "endedAtMs": now - 500, "displayHost": "loop.test"},
                    ],
                }

            coll.client.fetch_page = _looping_gap_fetch  # type: ignore[method-assign]
            with self.assertRaises(collector.TransientFetchError):
                coll.poll_cycle()
            self.assertEqual(fetch_calls, 2)
            gap_count = store.conn.execute("SELECT COUNT(*) FROM export_gaps").fetchone()[0]
            self.assertEqual(gap_count, 1, "Must not commit duplicate gap record when loop is detected")
        finally:
            store.close()

        # Part 2: legal cursor_ahead rollback (local cursor=500 -> server resets to 100 -> advances to 200) works!
        ahead_db = self.root / "cursor_ahead.db"
        ahead_store = collector.RequestStore(ahead_db)
        ahead_cfg = collector.CollectorConfig(
            base_url="http://127.0.0.1:1",
            token_file=self.token_file,
            db_path=ahead_db,
            lock_file=self.root / "cursor_ahead.lock",
            interval_sec=0.02,
            limit=10,
            retention_days=0,
            http_timeout_sec=5.0,
            initial_backoff_sec=0.02,
            max_backoff_sec=0.05,
        )
        ahead_coll = collector.RequestCollector(
            ahead_cfg,
            ahead_store,
            collector.ExportClient("http://127.0.0.1:1", self.token, 5.0),
        )
        try:
            ahead_store.commit_page(
                prev_instance_id=None,
                instance_id="inst-ahead",
                requested_cursor=0,
                next_cursor=500,
                items=[],
                gap=True,
                gap_reason="seed",
                dropped_count=0,
                oldest_seq=500,
                latest_seq=500,
                collected_at_ms=now,
            )
            ahead_pages = [
                {
                    "instanceId": "inst-ahead",
                    "nextCursor": 100,
                    "hasMore": True,
                    "gap": True,
                    "gapReason": "cursor_ahead",
                    "droppedCount": 0,
                    "oldestSeq": 100,
                    "latestSeq": 200,
                    "connections": [
                        {"seq": 100, "id": "100", "startMs": now - 2000, "endedAtMs": now - 1500, "displayHost": "a100.test"},
                    ],
                },
                {
                    "instanceId": "inst-ahead",
                    "nextCursor": 200,
                    "hasMore": False,
                    "gap": False,
                    "gapReason": None,
                    "droppedCount": 0,
                    "oldestSeq": 100,
                    "latestSeq": 200,
                    "connections": [
                        {"seq": 200, "id": "200", "startMs": now - 1000, "endedAtMs": now - 500, "displayHost": "a200.test"},
                    ],
                },
            ]

            def _ahead_fetch(*, cursor: int, limit: int, instance_id: Optional[str] = None) -> dict[str, Any]:
                return ahead_pages.pop(0)

            ahead_coll.client.fetch_page = _ahead_fetch  # type: ignore[method-assign]
            res = ahead_coll.poll_cycle()
            self.assertEqual(res.pages_fetched, 2)
            self.assertEqual(res.cursor, 200)
            self.assertEqual(res.rows_inserted, 2)
            self.assertEqual(res.gaps_recorded, 1)
        finally:
            ahead_store.close()


class TermuxStartScriptTestCase(unittest.TestCase):
    """Tests termux-start.sh wake-lock release, signal forwarding, and exit code passthrough."""

    def setUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory()
        self.root = Path(self.tmpdir.name)
        self.fake_bin = self.root / "bin"
        self.fake_bin.mkdir()
        self.events_file = self.root / "events.log"
        self.ready_file = self.root / "python.ready"
        self.token_file = self.root / "token"
        self.token_file.write_text("dummy-token\n", encoding="utf-8")
        os.chmod(self.token_file, 0o600)

        self._write_executable(
            self.fake_bin / "termux-wake-lock",
            f'#!/bin/sh\necho lock >> "{self.events_file}"\n',
        )
        self._write_executable(
            self.fake_bin / "termux-wake-unlock",
            f'#!/bin/sh\necho unlock >> "{self.events_file}"\n',
        )

    def tearDown(self) -> None:
        self.tmpdir.cleanup()

    @staticmethod
    def _write_executable(path: Path, content: str) -> None:
        path.write_text(content, encoding="utf-8")
        os.chmod(path, 0o755)

    def _base_env(self) -> dict[str, str]:
        env = os.environ.copy()
        env["PATH"] = f"{self.fake_bin}:{env.get('PATH', '/usr/bin:/bin')}"
        env["CONCORD_TOKEN_FILE"] = str(self.token_file)
        env["CONCORD_DATA_DIR"] = str(self.root / "data")
        env["CONCORD_CONFIG_DIR"] = str(self.root / "config")
        env["CONCORD_BASE_URL"] = "http://127.0.0.1:19091"
        env["CONCORD_TERMUX_WAKE_LOCK"] = "1"
        return env

    def _read_events(self) -> list[str]:
        if not self.events_file.exists():
            return []
        return [
            line.strip()
            for line in self.events_file.read_text(encoding="utf-8").splitlines()
            if line.strip()
        ]

    def test_normal_exit_releases_wake_lock_and_passes_exit_code(self) -> None:
        # 1. Normal exit with code 0.
        self._write_executable(
            self.fake_bin / "python3",
            f'#!/bin/sh\necho py_start >> "{self.events_file}"\necho py_exit_0 >> "{self.events_file}"\nexit 0\n',
        )
        res_ok = subprocess.run(
            ["bash", str(SCRIPT_DIR / "termux-start.sh")],
            env=self._base_env(),
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
        self.assertEqual(res_ok.returncode, 0, res_ok.stderr)
        self.assertEqual(self._read_events(), ["lock", "py_start", "py_exit_0", "unlock"])

        # 2. Non-zero exit code is preserved and wake-lock is still released.
        self.events_file.unlink()
        self._write_executable(
            self.fake_bin / "python3",
            f'#!/bin/sh\necho py_fail_7 >> "{self.events_file}"\nexit 7\n',
        )
        res_err = subprocess.run(
            ["bash", str(SCRIPT_DIR / "termux-start.sh")],
            env=self._base_env(),
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
        self.assertEqual(res_err.returncode, 7, res_err.stderr)
        self.assertEqual(self._read_events(), ["lock", "py_fail_7", "unlock"])

    def _assert_signal_forwarded(self, sig: signal.Signals, sig_label: str, child_exit_code: int) -> None:
        if self.events_file.exists():
            self.events_file.unlink()
        if self.ready_file.exists():
            self.ready_file.unlink()

        self._write_executable(
            self.fake_bin / "python3",
            (
                f"#!{sys.executable}\n"
                "import pathlib, signal, sys, time\n"
                f"events = pathlib.Path({str(self.events_file)!r})\n"
                f"ready = pathlib.Path({str(self.ready_file)!r})\n"
                "stopped = False\n"
                "def on_sig(signum, _frame):\n"
                "    global stopped\n"
                "    with events.open('a', encoding='utf-8') as f:\n"
                f"        f.write('py_got_{sig_label}\\n')\n"
                "    stopped = True\n"
                f"signal.signal(signal.{sig.name}, on_sig)\n"
                "with events.open('a', encoding='utf-8') as f:\n"
                "    f.write('py_ready\\n')\n"
                "ready.write_text('ok', encoding='utf-8')\n"
                "deadline = time.monotonic() + 10.0\n"
                "while not stopped and time.monotonic() < deadline:\n"
                "    time.sleep(0.02)\n"
                "if not stopped:\n"
                "    sys.exit(99)\n"
                "time.sleep(0.15)\n"
                "with events.open('a', encoding='utf-8') as f:\n"
                "    f.write('py_clean_exit\\n')\n"
                f"sys.exit({child_exit_code})\n"
            ),
        )

        proc = subprocess.Popen(
            ["bash", str(SCRIPT_DIR / "termux-start.sh")],
            env=self._base_env(),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        )
        try:
            deadline = time.monotonic() + 5.0
            while time.monotonic() < deadline and not self.ready_file.exists():
                time.sleep(0.02)
            self.assertTrue(self.ready_file.exists(), "fake python3 never became ready")

            proc.send_signal(sig)
            stdout, stderr = proc.communicate(timeout=5.0)
            self.assertEqual(proc.returncode, child_exit_code, f"stdout={stdout} stderr={stderr}")
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait(timeout=3.0)

        self.assertEqual(
            self._read_events(),
            ["lock", "py_ready", f"py_got_{sig_label}", "py_clean_exit", "unlock"],
        )

    def test_sigterm_and_sigint_forwarded_wait_for_clean_exit_and_release_wake_lock(self) -> None:
        self._assert_signal_forwarded(signal.SIGTERM, "sigterm", 0)
        self._assert_signal_forwarded(signal.SIGINT, "sigint", 0)


if __name__ == "__main__":
    unittest.main()
