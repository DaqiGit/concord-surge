package io.concordsurge.scripting.jni

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import androidx.core.app.NotificationCompat
import io.concordsurge.scripting.host.ConcordScriptingHost
import io.concordsurge.scripting.storage.ScriptFileSandbox
import io.concordsurge.scripting.storage.ScriptStorageStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.Locale

/**
 * Handles synchronous JNI host bridge actions from QuickJS-NG:
 * `http.fetch`, `storage.*`, `fs.*`, `device.info`, `pasteboard.*`,
 * `notification.schedule`, `safari.openURL`, `widget.reloadAll`, and `concord.status`.
 */
class ScriptHostDispatcher(
    private val context: Context?,
    private val scriptId: String,
    private val storageStore: ScriptStorageStore,
    private val fileSandbox: ScriptFileSandbox,
    private val concordHost: ConcordScriptingHost,
    private val onReloadAllWidgets: () -> Unit = {},
    private val maxHttpBodyBytes: Int = 2 * 1024 * 1024,
) : ScriptingHostCallback {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override fun invoke(action: String, payloadJson: String): String {
        val payload = runCatching {
            json.parseToJsonElement(payloadJson).jsonObject
        }.getOrElse { buildJsonObject {} }

        return runCatching {
            when (action) {
                "http.fetch" -> handleHttpFetch(payload)
                "storage.get" -> {
                    val key = payload.str("key") ?: return err("Missing key")
                    val value = storageStore.get(scriptId, key)
                    ok(if (value == null) null else JsonPrimitive(value))
                }
                "storage.set" -> {
                    val key = payload.str("key") ?: return err("Missing key")
                    val value = payload.str("value") ?: ""
                    storageStore.set(scriptId, key, value)
                    ok(JsonPrimitive(true))
                }
                "storage.remove" -> {
                    val key = payload.str("key") ?: return err("Missing key")
                    ok(JsonPrimitive(storageStore.remove(scriptId, key)))
                }
                "storage.contains" -> {
                    val key = payload.str("key") ?: return err("Missing key")
                    ok(JsonPrimitive(storageStore.contains(scriptId, key)))
                }
                "storage.keys" -> {
                    ok(buildJsonArray { storageStore.keys(scriptId).forEach { add(JsonPrimitive(it)) } })
                }
                "storage.clear" -> {
                    storageStore.clear(scriptId)
                    ok(JsonPrimitive(true))
                }
                "fs.read" -> {
                    val path = payload.str("path") ?: return err("Missing path")
                    ok(JsonPrimitive(fileSandbox.readAsString(path)))
                }
                "fs.write" -> {
                    val path = payload.str("path") ?: return err("Missing path")
                    val content = payload.str("content") ?: ""
                    fileSandbox.writeAsString(path, content)
                    ok(JsonPrimitive(true))
                }
                "fs.exists" -> {
                    val path = payload.str("path") ?: return err("Missing path")
                    ok(JsonPrimitive(fileSandbox.exists(path)))
                }
                "fs.list" -> {
                    val path = payload.str("path") ?: ""
                    ok(buildJsonArray { fileSandbox.listDirectory(path).forEach { add(JsonPrimitive(it)) } })
                }
                "fs.remove" -> {
                    val path = payload.str("path") ?: return err("Missing path")
                    ok(JsonPrimitive(fileSandbox.remove(path)))
                }
                "fs.mkdir" -> {
                    val path = payload.str("path") ?: return err("Missing path")
                    ok(JsonPrimitive(fileSandbox.createDirectory(path)))
                }
                "device.info" -> ok(buildDeviceInfoJson(context))
                "pasteboard.get" -> handlePasteboardGet()
                "pasteboard.set" -> handlePasteboardSet(payload.str("text") ?: "")
                "notification.schedule" -> handleNotification(payload)
                "safari.openURL" -> handleOpenUrl(payload.str("url") ?: "")
                "widget.reloadAll" -> {
                    onReloadAllWidgets()
                    ok(JsonPrimitive(true))
                }
                "concord.status" -> {
                    val snap = concordHost.getSnapshot()
                    val el = json.parseToJsonElement(json.encodeToString(snap))
                    ok(el)
                }
                else -> err("Unsupported host action: $action")
            }
        }.getOrElse { t ->
            err(t.message ?: t::class.java.simpleName)
        }
    }

    private fun handleHttpFetch(payload: JsonObject): String {
        val urlStr = payload.str("url") ?: return err("Missing URL")
        if (!urlStr.startsWith("http://") && !urlStr.startsWith("https://")) {
            return err("Only http:// and https:// URLs are permitted")
        }
        val method = (payload.str("method") ?: "GET").uppercase(Locale.US)
        val body = payload.str("body")
        val proxySpec = payload.str("proxy") ?: "auto"
        val requestedTimeout = payload["timeoutMs"]?.jsonPrimitive?.intOrNull ?: 4500
        val remainingBudget = payload["remainingTimeoutMs"]?.jsonPrimitive?.intOrNull ?: 4500
        val effectiveTimeout = minOf(requestedTimeout, remainingBudget).coerceIn(200, 15_000)

        val headers = payload["headers"]?.jsonObject?.mapValues { (_, v) ->
            v.jsonPrimitive.contentOrNull ?: ""
        } ?: emptyMap()

        val selectedProxy = resolveProxy(proxySpec)

        return try {
            executeHttp(urlStr, method, headers, body, effectiveTimeout, selectedProxy)
        } catch (firstErr: Throwable) {
            // If proxy == "auto" failed via local Concord proxy, gracefully fall back to direct.
            if (proxySpec.equals("auto", ignoreCase = true) && selectedProxy != Proxy.NO_PROXY) {
                try {
                    executeHttp(urlStr, method, headers, body, effectiveTimeout, Proxy.NO_PROXY)
                } catch (_: Throwable) {
                    err(firstErr.message ?: "HTTP request failed")
                }
            } else {
                err(firstErr.message ?: "HTTP request failed")
            }
        }
    }

    private fun resolveProxy(proxySpec: String): Proxy {
        val trimmed = proxySpec.trim()
        if (trimmed.equals("direct", ignoreCase = true)) return Proxy.NO_PROXY
        if (trimmed.equals("auto", ignoreCase = true)) {
            val snap = concordHost.getSnapshot()
            if (snap.isRunning && !snap.httpProxyHost.isNullOrBlank() && snap.httpProxyPort > 0) {
                return Proxy(Proxy.Type.HTTP, InetSocketAddress(snap.httpProxyHost, snap.httpProxyPort))
            }
            return Proxy.NO_PROXY
        }
        if (trimmed.startsWith("http://", ignoreCase = true)) {
            val uri = runCatching { URI(trimmed) }.getOrNull()
            if (uri != null && !uri.host.isNullOrBlank() && uri.port > 0) {
                return Proxy(Proxy.Type.HTTP, InetSocketAddress(uri.host, uri.port))
            }
        }
        return Proxy.NO_PROXY
    }

    private fun executeHttp(
        urlStr: String,
        method: String,
        headers: Map<String, String>,
        body: String?,
        timeoutMs: Int,
        proxy: Proxy,
    ): String {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(urlStr)
            conn = (url.openConnection(proxy) as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ConcordSurge-Scripting/1.0")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (body != null && method in setOf("POST", "PUT", "PATCH", "DELETE")) {
                    doOutput = true
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    outputStream.use { it.write(bytes) }
                }
            }

            val code = conn.responseCode
            val statusText = conn.responseMessage ?: ""
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val bodyText = if (stream != null && method != "HEAD") {
                readBoundedUtf8(stream, maxHttpBodyBytes)
            } else {
                ""
            }

            val respHeaders = buildJsonObject {
                conn.headerFields?.forEach { (k, values) ->
                    if (k != null && !values.isNullOrEmpty()) {
                        put(k, values.joinToString(", "))
                    }
                }
            }

            return ok(
                buildJsonObject {
                    put("status", code)
                    put("statusText", statusText)
                    put("url", conn.url?.toString() ?: urlStr)
                    put("headers", respHeaders)
                    put("body", bodyText)
                },
            )
        } finally {
            conn?.disconnect()
        }
    }

    private fun readBoundedUtf8(input: java.io.InputStream, maxBytes: Int): String {
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val read = stream.read(buf)
                if (read <= 0) break
                val allowed = minOf(read, maxBytes - total)
                if (allowed > 0) {
                    out.write(buf, 0, allowed)
                    total += allowed
                }
                if (total >= maxBytes) break
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    private fun handlePasteboardGet(): String {
        val ctx = context ?: return ok(null)
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
        return ok(if (text == null) null else JsonPrimitive(text))
    }

    private fun handlePasteboardSet(text: String): String {
        val ctx = context ?: return ok(JsonPrimitive(false))
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ok(JsonPrimitive(false))
        cm.setPrimaryClip(ClipData.newPlainText("Concord Script", text))
        return ok(JsonPrimitive(true))
    }

    private fun handleNotification(payload: JsonObject): String {
        val ctx = context ?: return ok(JsonPrimitive(false))
        val title = payload.str("title").orEmpty().ifBlank { "Concord Script" }
        val subtitle = payload.str("subtitle").orEmpty()
        val body = payload.str("body").orEmpty()
        val fullBody = if (subtitle.isNotBlank() && body.isNotBlank()) "$subtitle\n$body" else (subtitle + body)

        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return ok(JsonPrimitive(false))
        val channelId = "concord_scripting_notifications"
        if (nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "Scripting Notifications", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        val notif = NotificationCompat.Builder(ctx, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(fullBody)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify((System.currentTimeMillis() and 0x7FFFFFFF).toInt(), notif) }
        return ok(JsonPrimitive(true))
    }

    private fun handleOpenUrl(url: String): String {
        if (url.isBlank()) return ok(JsonPrimitive(false))
        if (url.startsWith("concordsurge://") && concordHost.openAppUrl(url)) {
            return ok(JsonPrimitive(true))
        }
        val ctx = context ?: return ok(JsonPrimitive(false))
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
            ok(JsonPrimitive(true))
        }.getOrElse { ok(JsonPrimitive(false)) }
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    private fun ok(data: JsonElement?): String = buildJsonObject {
        put("ok", true)
        if (data != null) put("data", data)
    }.toString()

    private fun err(message: String): String = buildJsonObject {
        put("ok", false)
        put("error", message)
    }.toString()

    companion object {
        fun buildDeviceInfoJson(context: Context?): JsonObject {
            val isDark = context?.resources?.configuration?.uiMode?.let {
                (it and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            } ?: false

            var batteryLevel = -1.0
            var isCharging = false
            if (context != null) {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                if (pct in 0..100) batteryLevel = pct / 100.0
                isCharging = bm?.isCharging ?: false
            }

            var networkType = "unknown"
            if (context != null) {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                networkType = when {
                    caps == null -> "offline"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                    else -> "other"
                }
            }

            return buildJsonObject {
                put("isDarkMode", isDark)
                put("batteryLevel", batteryLevel)
                put("isCharging", isCharging)
                put("networkType", networkType)
                put("locale", Locale.getDefault().toString())
                put("systemVersion", "Android ${Build.VERSION.RELEASE ?: "14"} (API ${Build.VERSION.SDK_INT})")
                put("model", Build.MODEL ?: "Android")
            }
        }
    }
}
