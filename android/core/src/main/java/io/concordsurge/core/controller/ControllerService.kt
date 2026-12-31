package io.concordsurge.core.controller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import io.concordsurge.core.R
import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.shared.model.ControllerConfig
import io.concordsurge.shared.model.ControllerStatus
import kotlinx.serialization.json.JsonNull
import java.io.IOException

/**
 * Dedicated foreground service in `:core` hosting the HTTP + Streamable HTTP `/mcp` controller,
 * independent of `ConcordVpnService` so callers can start, stop, and restart the VPN over MCP/CLI.
 */
class ControllerService : Service() {

    private lateinit var api: ControllerApi
    private var server: ControllerHttpServer? = null
    private var served: Pair<String, Int>? = null

    override fun onCreate() {
        super.onCreate()
        CoreRuntime.attachContext(this)
        api = ControllerApi(this)
        ControllerRuntime.service = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val config = ControllerSettings.get(this)
        try {
            enterForeground(config)
        } catch (error: IllegalStateException) {
            Log.w(TAG, "foreground refused: ${error.message}")
            ControllerRuntime.report(
                ControllerStatus(
                    running = false,
                    bindAddress = config.bindAddress,
                    port = config.port,
                    error = error.message,
                    errorCode = "background_start_refused",
                ),
            )
            shutDown()
            return START_NOT_STICKY
        }
        if (!ControllerRuntime.shouldRun(config)) {
            shutDown()
            return START_NOT_STICKY
        }
        apply(config)
        return if (config.keepAliveInBackground) START_STICKY else START_NOT_STICKY
    }

    internal fun apply(config: ControllerConfig) {
        val wanted = config.bindAddress to config.port
        if (served == wanted && server?.isAlive == true) return
        closeServer()
        val next = ControllerHttpServer(
            bindAddress = config.bindAddress,
            port = config.port,
            token = { ControllerSettings.get(this).token },
            log = { message -> Log.w(TAG, message) },
            accessMode = { ControllerSettings.get(this).accessMode },
            run = { tool, arguments -> jsonValueOf(tool.handler(api, arguments) ?: JsonNull) },
        )
        try {
            next.start()
            server = next
            served = wanted
            enterForeground(config)
            ControllerRuntime.report(
                ControllerStatus(
                    running = true,
                    bindAddress = config.bindAddress,
                    port = config.port,
                ),
            )
            Log.i(TAG, "Controller listening on ${config.bindAddress}:${config.port}")
        } catch (error: IOException) {
            next.stop()
            Log.w(TAG, "Cannot listen on ${config.bindAddress}:${config.port}: ${error.message}")
            ControllerRuntime.report(
                ControllerStatus(
                    running = false,
                    bindAddress = config.bindAddress,
                    port = config.port,
                    error = error.message,
                    errorCode = "bind_failed",
                ),
            )
        }
    }

    internal fun shutDown() {
        closeServer()
        ControllerRuntime.report(ControllerStatus())
        if (ControllerRuntime.service === this) ControllerRuntime.service = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun closeServer() {
        val closing = server ?: return
        server = null
        served = null
        closing.stop()
    }

    private fun enterForeground(config: ControllerConfig) {
        ensureNotificationChannel()
        val notification = buildNotification(config)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService<NotificationManager>() ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "远程控制 (MCP / CLI)",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "显示远程 HTTP / MCP 控制器监听状态"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(config: ControllerConfig): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 10, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_concord_status)
            .setContentTitle("Concord Surge 远程控制")
            .setContentText("正在监听 ${config.bindAddress}:${config.port}")
            .setContentIntent(launchIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        if (ControllerRuntime.service === this) ControllerRuntime.service = null
        closeServer()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private companion object {
        const val TAG = "ControllerService"
        const val CHANNEL_ID = "concord_controller_status"
        const val NOTIFICATION_ID = 1002
    }
}
