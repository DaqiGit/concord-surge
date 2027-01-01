-- Concord Surge 请求导出 SQLite 分析查询集合
-- 用法示例：
--   sqlite3 -header -column ~/.local/share/concord-collector/requests.db < queries.sql

-- ============================================================================
-- 1. 重试最多的应用与域名（近 24 小时，按 REJECT / REJECT-DROP 统计）
-- ============================================================================
SELECT
    COALESCE(NULLIF(package_name, ''), NULLIF(process, ''), 'uid:' || COALESCE(uid, -1)) AS app,
    display_host,
    destination_port AS port,
    exit_node,
    COALESCE(intercept_mode, 'none') AS intercept_mode,
    COUNT(*) AS attempts,
    COALESCE(SUM(syn_count), 0) AS total_syn_packets,
    SUM(upload) AS total_upload_bytes,
    ROUND(AVG(duration_ms), 1) AS avg_duration_ms
FROM connections
WHERE ended_at_ms >= (CAST(strftime('%s', 'now') AS INTEGER) - 86400) * 1000
  AND exit_node LIKE 'REJECT%'
GROUP BY app, display_host, destination_port, exit_node, intercept_mode
ORDER BY attempts DESC
LIMIT 30;

-- ============================================================================
-- 2. 每分钟请求与拒绝次数（近 2 小时，便于定位重试风暴时段）
-- ============================================================================
SELECT
    strftime('%Y-%m-%d %H:%M', ended_at_ms / 1000, 'unixepoch', 'localtime') AS minute_bucket,
    COUNT(*) AS total_conns,
    SUM(CASE WHEN exit_node = 'REJECT-DROP' THEN 1 ELSE 0 END) AS reject_drop_conns,
    SUM(CASE WHEN exit_node = 'REJECT' THEN 1 ELSE 0 END) AS reject_conns,
    SUM(CASE WHEN intercept_mode = 'pre_connect_drop' THEN 1 ELSE 0 END) AS pre_connect_drop_conns,
    SUM(CASE WHEN intercept_mode = 'post_handshake_hold' THEN 1 ELSE 0 END) AS post_handshake_hold_conns,
    COALESCE(SUM(syn_count), 0) AS total_syn_packets
FROM connections
WHERE ended_at_ms >= (CAST(strftime('%s', 'now') AS INTEGER) - 7200) * 1000
GROUP BY minute_bucket
ORDER BY minute_bucket DESC
LIMIT 120;

-- ============================================================================
-- 3. 拦截方式对比（post_handshake_hold vs pre_connect_drop vs reject）
--    比较尝试次数、活跃分钟内的每分钟平均重试频率、SYN 包数、上行流量与持续时间
-- ============================================================================
WITH bucketed AS (
    SELECT
        COALESCE(intercept_mode, 'none') AS intercept_mode,
        COALESCE(NULLIF(package_name, ''), NULLIF(process, ''), 'uid:' || COALESCE(uid, -1)) AS app,
        display_host,
        (ended_at_ms / 60000) AS minute_id,
        COUNT(*) AS per_min_attempts,
        COALESCE(SUM(syn_count), 0) AS per_min_syn,
        SUM(upload) AS per_min_upload,
        AVG(duration_ms) AS avg_dur
    FROM connections
    WHERE exit_node LIKE 'REJECT%'
      AND ended_at_ms > 0
    GROUP BY intercept_mode, app, display_host, minute_id
)
SELECT
    intercept_mode,
    COUNT(*) AS active_app_host_minutes,
    SUM(per_min_attempts) AS total_attempts,
    ROUND(AVG(per_min_attempts), 2) AS avg_attempts_per_active_min,
    MAX(per_min_attempts) AS peak_attempts_per_min,
    SUM(per_min_syn) AS total_syn_packets,
    ROUND(CAST(SUM(per_min_syn) AS REAL) / NULLIF(SUM(per_min_attempts), 0), 2) AS avg_syn_per_attempt,
    SUM(per_min_upload) AS total_upload_bytes,
    ROUND(AVG(avg_dur), 1) AS avg_duration_ms
FROM bucketed
GROUP BY intercept_mode
ORDER BY total_attempts DESC;

-- ============================================================================
-- 4. 采集缺口审计（核心重启、游标过旧或上游流丢弃）
-- ============================================================================
SELECT
    datetime(detected_at_ms / 1000, 'unixepoch', 'localtime') AS detected_at,
    reason,
    dropped_count,
    requested_cursor,
    next_cursor,
    prev_instance_id,
    new_instance_id
FROM export_gaps
ORDER BY id DESC
LIMIT 50;
