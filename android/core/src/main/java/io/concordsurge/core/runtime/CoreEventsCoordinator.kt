package io.concordsurge.core.runtime

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import io.concordsurge.core.R
import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.core.rpc.StreamHandle
import io.concordsurge.shared.model.CoreEventRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.IDN
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates Concord's `events.watch` stream inside `:core`:
 * - Subscribes with automatic `$/resync` recovery and bounded backoff.
 * - Converts `scriptNotification` events (`$notification.post`) into throttled Android system
 *   notifications on channel [SCRIPT_NOTIFICATION_CHANNEL_ID] with safe `http://` / `https://`
 *   click-through validation.
 * - Logs and buffers `dialerLoop`, `resourceUpdate`, and `scriptNotification` events for diagnostics.
 */
internal class CoreEventsCoordinator(
    private val scope: CoroutineScope,
    private val onResyncResubscribe: (JsonRpcClient, suspend (JsonRpcClient) -> Unit) -> Unit,
    private val notificationPoster: (notificationId: Int, event: ParsedCoreEvent.ScriptNotification) -> Unit,
    private val logInfo: (String) -> Unit = {},
    private val logWarn: (String) -> Unit = {},
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val perScriptLimitPerWindow: Int = DEFAULT_PER_SCRIPT_LIMIT,
    private val globalLimitPerWindow: Int = DEFAULT_GLOBAL_LIMIT,
    private val rateWindowMs: Long = DEFAULT_RATE_WINDOW_MS,
    private val maxRecentEvents: Int = MAX_RECENT_EVENTS,
    private val recoveryBackoffInitialMs: Long = DEFAULT_RECOVERY_BACKOFF_INITIAL_MS,
    private val recoveryBackoffMaxMs: Long = DEFAULT_RECOVERY_BACKOFF_MAX_MS,
    private val recoveryDelay: suspend (Long) -> Unit = { delay(it) },
) {
    sealed interface ParsedCoreEvent {
        data class ScriptNotification(
            val script: String,
            val title: String,
            val subtitle: String,
            val body: String,
            /** Validated safe `http://`/`https://` URL, or null when absent or rejected. */
            val safeOpenUrl: String?,
            val rawUrl: String?,
            val atMs: Long?,
            val connectionId: Long?,
            val exchangeId: Long?,
        ) : ParsedCoreEvent

        data class DialerLoop(
            val name: String,
        ) : ParsedCoreEvent

        data class ResourceUpdate(
            val kind: String,
            val name: String,
            val phase: String,
            val error: String?,
        ) : ParsedCoreEvent
    }

    private class StreamAttempt(val id: Long) {
        val resynced = AtomicBoolean(false)
    }

    private val streamLock = Any()
    private val eventLock = Any()
    private val nextAttemptId = AtomicLong(0L)
    private val notificationSlot = AtomicInteger(0)

    @Volatile
    private var stream: StreamHandle? = null

    @Volatile
    private var currentAttempt: StreamAttempt? = null

    private var recoveryJob: Job? = null
    private var recoveryClient: JsonRpcClient? = null
    private var recoveryAttemptCount: Int = 0

    private val recent = ArrayDeque<CoreEventRecord>(maxRecentEvents)
    private val globalTimestamps = ArrayDeque<Long>()
    private val scriptTimestamps = HashMap<String, ArrayDeque<Long>>()

    fun recentEvents(): List<CoreEventRecord> = synchronized(eventLock) { recent.toList() }

    fun resetSession() {
        val jobToCancel: Job?
        synchronized(streamLock) {
            stream = null
            currentAttempt = null
            jobToCancel = recoveryJob
            recoveryJob = null
            recoveryClient = null
            recoveryAttemptCount = 0
        }
        jobToCancel?.cancel()
    }

    suspend fun syncLocked(client: JsonRpcClient) {
        val alreadyActive = synchronized(streamLock) {
            val active = stream?.takeIf { it.isActive }
            if (stream != null && active == null) {
                stream = null
                currentAttempt = null
            }
            active != null
        }
        if (alreadyActive) return

        val attempt = StreamAttempt(nextAttemptId.incrementAndGet())
        val params = buildJsonObject {
            put("maxBatchMs", EVENTS_BATCH_MS)
        }
        val newStream = try {
            client.subscribe(
                method = "events.watch",
                params = params,
                onEvents = { events, dropped ->
                    if (dropped > 0) {
                        logWarn("events.watch dropped $dropped events")
                    }
                    handleEvents(events)
                },
                onResync = {
                    val isCurrent = synchronized(streamLock) {
                        attempt.resynced.set(true)
                        currentAttempt === attempt
                    }
                    if (!isCurrent) return@subscribe
                    logWarn("events.watch requested \$/resync; scheduling resubscribe")
                    onResyncResubscribe(client) { liveClient ->
                        val stillCurrent = synchronized(streamLock) {
                            if (currentAttempt !== attempt) {
                                false
                            } else {
                                stream?.cancel()
                                stream = null
                                currentAttempt = null
                                true
                            }
                        }
                        if (!stillCurrent) return@onResyncResubscribe
                        runCatching { syncLocked(liveClient) }
                            .onFailure {
                                logWarn("Resubscribing events.watch failed: ${it.message}")
                                scheduleRecovery(liveClient)
                            }
                    }
                },
            )
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            logWarn("Subscribing events.watch failed: ${t.message}")
            scheduleRecovery(client)
            throw t
        }

        var committed = false
        try {
            client.drainInbox()
            val toCancel = synchronized(streamLock) {
                if (attempt.resynced.get() || !newStream.isActive) {
                    null
                } else {
                    stream = newStream
                    currentAttempt = attempt
                    committed = true
                    cancelRecoveryLocked()
                }
            }
            toCancel?.cancel()
        } finally {
            if (!committed) {
                runCatching { newStream.cancel() }
            }
        }
        if (!committed) {
            logWarn("events.watch invalidated by early \$/resync before commit; scheduling recovery")
            scheduleRecovery(client)
        }
    }

    internal fun handleEvents(events: List<JsonElement>) {
        for (elem in events) {
            val obj = elem as? JsonObject ?: continue
            val parsed = parseEvent(obj) ?: continue
            handleParsedEvent(parsed)
        }
    }

    internal fun handleParsedEvent(event: ParsedCoreEvent) {
        val nowMs = clockMs()
        when (event) {
            is ParsedCoreEvent.ScriptNotification -> {
                if (!event.rawUrl.isNullOrBlank() && event.safeOpenUrl == null) {
                    logWarn("Blocked unsafe script notification open-url from '${event.script}'")
                }
                val summary = listOf(event.subtitle, event.body)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                recordEvent(
                    CoreEventRecord(
                        type = "scriptNotification",
                        title = event.title.ifBlank { event.script },
                        detail = if (summary.isNotBlank()) "[${event.script}] $summary" else "[${event.script}]",
                        timestampMs = event.atMs ?: nowMs,
                    ),
                )
                if (allowScriptNotification(event.script, nowMs)) {
                    val slot = (notificationSlot.getAndIncrement() and Int.MAX_VALUE) % NOTIFICATION_ID_SLOTS
                    val notificationId = NOTIFICATION_ID_BASE + slot
                    runCatching { notificationPoster(notificationId, event) }
                        .onFailure { logWarn("Failed to post script notification '${event.script}': ${it.message}") }
                } else {
                    logWarn("Throttled script notification from '${event.script}'")
                }
            }

            is ParsedCoreEvent.DialerLoop -> {
                logWarn("Detected dialer-proxy loop on outbound '${event.name}'")
                recordEvent(
                    CoreEventRecord(
                        type = "dialerLoop",
                        title = "拨号循环告警",
                        detail = "节点或代理链存在 dialer-proxy 循环依赖：${event.name}",
                        timestampMs = nowMs,
                    ),
                )
            }

            is ParsedCoreEvent.ResourceUpdate -> {
                val detail = buildString {
                    append("${event.kind}/${event.name}: ${event.phase}")
                    if (!event.error.isNullOrBlank()) append(" (${event.error})")
                }
                if (event.phase.equals("failed", ignoreCase = true)) {
                    logWarn("Resource update failed: $detail")
                } else {
                    logInfo("Resource update: $detail")
                }
                recordEvent(
                    CoreEventRecord(
                        type = "resourceUpdate",
                        title = "${event.kind} · ${event.name}",
                        detail = if (!event.error.isNullOrBlank()) "${event.phase}：${event.error}" else event.phase,
                        timestampMs = nowMs,
                    ),
                )
            }
        }
    }

    private fun recordEvent(record: CoreEventRecord) {
        synchronized(eventLock) {
            while (recent.size >= maxRecentEvents) {
                recent.removeFirst()
            }
            recent.addLast(record)
        }
    }

    private fun allowScriptNotification(scriptName: String, nowMs: Long): Boolean {
        val cutoff = nowMs - rateWindowMs
        synchronized(eventLock) {
            while (globalTimestamps.isNotEmpty() && globalTimestamps.first() < cutoff) {
                globalTimestamps.removeFirst()
            }
            if (globalTimestamps.size >= globalLimitPerWindow) return false

            val key = scriptName.ifBlank { "_" }
            val perScript = scriptTimestamps.getOrPut(key) { ArrayDeque() }
            while (perScript.isNotEmpty() && perScript.first() < cutoff) {
                perScript.removeFirst()
            }
            if (perScript.size >= perScriptLimitPerWindow) return false

            globalTimestamps.addLast(nowMs)
            perScript.addLast(nowMs)

            // Periodically prune stale script buckets to keep memory bounded.
            if (scriptTimestamps.size > 64) {
                val iter = scriptTimestamps.entries.iterator()
                while (iter.hasNext()) {
                    val bucket = iter.next().value
                    while (bucket.isNotEmpty() && bucket.first() < cutoff) bucket.removeFirst()
                    if (bucket.isEmpty()) iter.remove()
                }
            }
            return true
        }
    }

    private fun cancelRecoveryLocked(): Job? {
        val job = recoveryJob
        recoveryJob = null
        recoveryClient = null
        recoveryAttemptCount = 0
        return job
    }

    private fun scheduleRecovery(client: JsonRpcClient) {
        if (!client.isOpen()) return
        var oldJob: Job? = null
        synchronized(streamLock) {
            if (recoveryClient === client && recoveryJob?.isActive == true) return
            if (recoveryClient !== client) {
                oldJob = recoveryJob
                recoveryClient = client
                recoveryAttemptCount = 0
            }
            val delayMs = (recoveryBackoffInitialMs.coerceAtLeast(0L) shl recoveryAttemptCount.coerceAtMost(5))
                .coerceAtMost(recoveryBackoffMaxMs.coerceAtLeast(0L))
            recoveryAttemptCount++
            var launched: Job? = null
            launched = scope.launch {
                if (delayMs > 0L) recoveryDelay(delayMs)
                val shouldRun = synchronized(streamLock) {
                    if (recoveryClient !== client || recoveryJob !== launched) {
                        false
                    } else {
                        recoveryJob = null
                        true
                    }
                }
                if (!shouldRun || !client.isOpen()) return@launch
                onResyncResubscribe(client) { liveClient ->
                    runCatching { syncLocked(liveClient) }
                        .onFailure { logWarn("events.watch recovery failed: ${it.message}") }
                }
            }
            recoveryJob = launched
        }
        oldJob?.cancel()
    }

    companion object {
        private const val TAG = "CoreEventsCoordinator"
        const val SCRIPT_NOTIFICATION_CHANNEL_ID = "concord_script_notifications"
        const val SCRIPT_NOTIFICATION_CHANNEL_NAME = "脚本通知"
        const val NOTIFICATION_ID_BASE = 40_000
        const val NOTIFICATION_ID_SLOTS = 32
        const val MAX_RECENT_EVENTS = 64
        const val EVENTS_BATCH_MS = 250
        const val DEFAULT_PER_SCRIPT_LIMIT = 5
        const val DEFAULT_GLOBAL_LIMIT = 15
        const val DEFAULT_RATE_WINDOW_MS = 10_000L
        const val DEFAULT_RECOVERY_BACKOFF_INITIAL_MS = 1_000L
        const val DEFAULT_RECOVERY_BACKOFF_MAX_MS = 30_000L

        /**
         * Validates that [rawUrl] is strictly an `http://` or `https://` URI with a valid,
         * non-ambiguous host (`URI.host`), valid optional port, no userinfo, and no control or
         * whitespace characters, preventing scheme/authority injection (`javascript:`, `intent:`,
         * `file:`, `content:`, `tel:`, `user@host`, malformed ports, etc.).
         * Returns the canonicalized ASCII URI string when safe, or null otherwise.
         */
        fun sanitizeOpenUrl(rawUrl: String?): String? {
            val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (trimmed.any { it.code < 0x20 || it.code == 0x7F || it.isWhitespace() }) return null
            val initialUri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val scheme = initialUri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            // Reject ambiguous authorities containing userinfo (`user:pass@host`) or trailing colon (`host:`).
            if (initialUri.rawUserInfo != null) return null
            val rawAuth = initialUri.rawAuthority?.takeIf { it.isNotEmpty() } ?: return null
            if ('@' in rawAuth || rawAuth.endsWith(':')) return null

            val resolvedUri = if (initialUri.host != null) {
                initialUri
            } else {
                // Java URI (RFC 2396) leaves host null for non-ASCII IDN hosts. Only accept and
                // punycode-normalize when the host contains non-ASCII Unicode labels and any port
                // suffix is strictly valid; reject all malformed ASCII authorities.
                val colonIdx = rawAuth.lastIndexOf(':')
                val hostPart: String
                val portPart: Int?
                if (colonIdx >= 0) {
                    hostPart = rawAuth.substring(0, colonIdx)
                    val portStr = rawAuth.substring(colonIdx + 1)
                    if (portStr.isEmpty() || !portStr.all { it.isDigit() }) return null
                    val parsedPort = portStr.toIntOrNull() ?: return null
                    if (parsedPort !in 1..65535) return null
                    portPart = parsedPort
                } else {
                    hostPart = rawAuth
                    portPart = null
                }
                if (hostPart.isEmpty() || !hostPart.any { it.code > 0x7F }) return null
                val punycodeHost = normalizeHost(hostPart) ?: return null
                val rebuiltRaw = buildString(trimmed.length + 16) {
                    append(scheme).append("://").append(punycodeHost)
                    if (portPart != null) append(':').append(portPart)
                    val rawPath = initialUri.rawPath
                    if (!rawPath.isNullOrEmpty()) {
                        if (!rawPath.startsWith('/')) append('/')
                        append(rawPath)
                    }
                    initialUri.rawQuery?.let { append('?').append(it) }
                    initialUri.rawFragment?.let { append('#').append(it) }
                }
                runCatching { URI(rebuiltRaw) }.getOrNull() ?: return null
            }

            if (resolvedUri.rawUserInfo != null) return null
            val rawHost = resolvedUri.host?.takeIf { it.isNotEmpty() } ?: return null
            val port = resolvedUri.port
            if (port != -1 && port !in 1..65535) return null
            val canonicalHost = normalizeHost(rawHost) ?: return null
            return runCatching {
                val sb = StringBuilder(trimmed.length + 16)
                sb.append(scheme).append("://").append(canonicalHost)
                if (port != -1) sb.append(':').append(port)
                val rawPath = resolvedUri.rawPath
                if (!rawPath.isNullOrEmpty()) {
                    if (!rawPath.startsWith('/')) sb.append('/')
                    sb.append(rawPath)
                }
                resolvedUri.rawQuery?.let { sb.append('?').append(it) }
                resolvedUri.rawFragment?.let { sb.append('#').append(it) }
                val rebuilt = URI(sb.toString())
                if (rebuilt.host.isNullOrBlank()) return null
                rebuilt.toASCIIString()
            }.getOrNull()
        }

        private fun normalizeHost(rawHost: String): String? {
            if (rawHost.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null
            if (rawHost.startsWith('[') && rawHost.endsWith(']')) {
                val inner = rawHost.substring(1, rawHost.length - 1)
                if (inner.isEmpty() || !inner.all { it in "0123456789abcdefABCDEF:." }) return null
                return rawHost.lowercase()
            }
            val ascii = runCatching { IDN.toASCII(rawHost, IDN.USE_STD3_ASCII_RULES) }.getOrNull() ?: return null
            if (ascii.isEmpty() || ascii.startsWith('.') || ascii.endsWith('.') || ".." in ascii) return null
            return ascii.lowercase()
        }

        fun isSafeOpenUrl(rawUrl: String?): Boolean = sanitizeOpenUrl(rawUrl) != null

        fun parseEvent(obj: JsonObject): ParsedCoreEvent? {
            val type = obj["type"]?.jsonPrimitive?.contentOrNull?.trim() ?: return null
            return when (type) {
                "scriptNotification" -> {
                    val script = obj["script"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val subtitle = obj["subtitle"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val body = obj["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val rawUrl = obj["url"]?.jsonPrimitive?.contentOrNull
                        ?: obj["open-url"]?.jsonPrimitive?.contentOrNull
                        ?: obj["openUrl"]?.jsonPrimitive?.contentOrNull
                    ParsedCoreEvent.ScriptNotification(
                        script = script,
                        title = title,
                        subtitle = subtitle,
                        body = body,
                        safeOpenUrl = sanitizeOpenUrl(rawUrl),
                        rawUrl = rawUrl,
                        atMs = obj["at"]?.jsonPrimitive?.longOrNull,
                        connectionId = obj["connection"]?.jsonPrimitive?.longOrNull,
                        exchangeId = obj["exchange"]?.jsonPrimitive?.longOrNull,
                    )
                }

                "dialerLoop" -> {
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (name.isEmpty()) null else ParsedCoreEvent.DialerLoop(name = name)
                }

                "resourceUpdate" -> {
                    val kind = obj["kind"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val phase = obj["phase"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val error = obj["error"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    if (kind.isEmpty() && name.isEmpty()) null else ParsedCoreEvent.ResourceUpdate(
                        kind = kind,
                        name = name,
                        phase = phase,
                        error = error,
                    )
                }

                else -> null
            }
        }

        fun postAndroidNotification(
            context: Context,
            notificationId: Int,
            event: ParsedCoreEvent.ScriptNotification,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return
            }
            val nm = context.getSystemService<NotificationManager>() ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (nm.getNotificationChannel(SCRIPT_NOTIFICATION_CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        SCRIPT_NOTIFICATION_CHANNEL_ID,
                        SCRIPT_NOTIFICATION_CHANNEL_NAME,
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply {
                        description = "来自 Concord 网络脚本 (\$notification.post) 的系统通知"
                    }
                    nm.createNotificationChannel(channel)
                }
            }

            val contentIntent = buildClickPendingIntent(context, notificationId, event.safeOpenUrl)
            val titleText = event.title.ifBlank { event.script.ifBlank { "脚本通知" } }
            val subText = event.subtitle.ifBlank { event.script.takeIf { it.isNotBlank() && it != titleText }.orEmpty() }
            val bodyText = event.body

            val builder = NotificationCompat.Builder(context, SCRIPT_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_concord_status)
                .setContentTitle(titleText)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            if (subText.isNotBlank()) {
                builder.setSubText(subText)
            }
            if (bodyText.isNotBlank()) {
                builder.setContentText(bodyText)
                if (bodyText.length > 60 || '\n' in bodyText) {
                    builder.setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
                }
            }
            if (contentIntent != null) {
                builder.setContentIntent(contentIntent)
            }
            try {
                nm.notify(notificationId, builder.build())
            } catch (err: SecurityException) {
                Log.w(TAG, "Script notification blocked by OS permission: ${err.message}")
            }
        }

        private fun buildClickPendingIntent(
            context: Context,
            requestCode: Int,
            safeOpenUrl: String?,
        ): PendingIntent? {
            val intent = if (!safeOpenUrl.isNullOrBlank()) {
                Intent(Intent.ACTION_VIEW, Uri.parse(safeOpenUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            } ?: return null
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
