package io.concordsurge.core.controller

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import io.concordsurge.core.R
import io.concordsurge.shared.model.EXTRA_PROFILE_HISTORY_ID

internal data class ChangeNotificationPayload(
    val profileId: String,
    val title: String,
    val text: String,
    val coalescedCount: Int,
)

/**
 * Pure-JVM coalescer that folds rapid persistent remote profile edits within [windowMs] (default
 * 30s) into a single notification payload. Never includes URLs, tokens, passwords, or YAML bodies.
 */
internal class ControllerChangeCoalescer(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
) {
    private val lock = Any()
    private var lastEventMs: Long = 0L
    private var count: Int = 0

    fun record(
        profileId: String,
        profileName: String,
        actionLabel: String,
        nowMs: Long = System.currentTimeMillis(),
    ): ChangeNotificationPayload = synchronized(lock) {
        val inWindow = count > 0 && nowMs >= lastEventMs && (nowMs - lastEventMs) <= windowMs
        count = if (inWindow) count + 1 else 1
        lastEventMs = nowMs

        val safeName = sanitizeProfileName(profileName)
        val safeAction = actionLabel.trim().ifEmpty { "修改配置" }.take(24)
        val title = "远程控制已修改配置"
        val text = if (count == 1) {
            "已对「$safeName」执行$safeAction，点按查看历史版本"
        } else {
            "远程控制进行了 $count 次配置修改（最近：$safeAction · $safeName）"
        }
        ChangeNotificationPayload(
            profileId = profileId.trim(),
            title = title,
            text = text,
            coalescedCount = count,
        )
    }

    private fun sanitizeProfileName(raw: String): String {
        val singleLine = raw.replace('\r', ' ').replace('\n', ' ').trim()
        // Never allow URLs or secret-looking query strings into system notifications.
        if (singleLine.isEmpty() || "://" in singleLine) return "当前配置"
        return singleLine.take(40)
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 30_000L
    }
}

/**
 * Posts low-intrusion Android notifications when the remote controller makes a persistent profile
 * change, deep-linking directly to the profile's version history screen (`EXTRA_PROFILE_HISTORY_ID`).
 */
internal class ControllerChangeNotifier(
    context: Context,
    private val coalescer: ControllerChangeCoalescer = ControllerChangeCoalescer(),
) {
    private val appContext = context.applicationContext

    fun notifyPersistentProfileChange(
        profileId: String,
        profileName: String,
        actionLabel: String,
    ) {
        val payload = coalescer.record(
            profileId = profileId,
            profileName = profileName,
            actionLabel = actionLabel,
        )
        runCatching { postNotification(payload) }
    }

    private fun postNotification(payload: ChangeNotificationPayload) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val compatManager = NotificationManagerCompat.from(appContext)
        if (!compatManager.areNotificationsEnabled()) return

        val manager = appContext.getSystemService<NotificationManager>() ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "远程配置变更",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "远程控制 (MCP / CLI) 永久修改配置时发送汇总提醒"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)

        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (payload.profileId.isNotEmpty()) {
                putExtra(EXTRA_PROFILE_HISTORY_ID, payload.profileId)
            }
        }
        val pendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                appContext,
                REQUEST_CODE,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_concord_status)
            .setContentTitle(payload.title)
            .setContentText(payload.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(payload.text))
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .build()

        manager.notify(NOTIFICATION_ID, notification)
    }

    companion object {
        const val CHANNEL_ID = "controller_changes"
        private const val NOTIFICATION_ID = 1003
        private const val REQUEST_CODE = 11
    }
}
