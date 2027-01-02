package io.concordsurge.core.runtime

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.SubscriptionAutoUpdateConfig
import io.concordsurge.shared.model.SubscriptionAutoUpdateMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Battery-friendly `WorkManager` scheduler for background subscription updates.
 *
 * IMPORTANT (Android multi-process contract):
 * [syncSchedule] and [cancel] MUST only be invoked from the main app process where WorkManager's
 * App Startup initializer runs, and they await `Operation.result.get()` on [Dispatchers.IO] so
 * async WorkManager database/enqueue failures are never silently dropped.
 *
 * Pure policy helpers ([resolveIntervalHours], [effectiveIntervalHoursForProfile],
 * [isProfileDueForUpdate]) are safe to call from any process (including `:core`).
 */
object SubscriptionScheduleManager {
    const val WORK_NAME = "concord_subscription_auto_update"
    const val DEFAULT_FALLBACK_INTERVAL_HOURS = 24
    const val MIN_INTERVAL_HOURS = 1
    const val MAX_INTERVAL_HOURS = 168

    /**
     * Resolves the effective periodic interval (in hours) for [WorkManager], or `null` when
     * background scheduling should be cancelled.
     */
    fun resolveIntervalHours(
        config: SubscriptionAutoUpdateConfig,
        profiles: List<ProfileItem>,
    ): Int? {
        if (!config.enabled || config.mode == SubscriptionAutoUpdateMode.OFF) return null
        val remoteProfiles = profiles.filter { !it.sourceUrl.isNullOrBlank() }
        if (remoteProfiles.isEmpty()) return null

        val rawHours = when (config.mode) {
            SubscriptionAutoUpdateMode.OFF -> return null
            SubscriptionAutoUpdateMode.EVERY_6H -> 6
            SubscriptionAutoUpdateMode.EVERY_12H -> 12
            SubscriptionAutoUpdateMode.EVERY_24H -> 24
            SubscriptionAutoUpdateMode.FOLLOW_HEADER -> {
                val activeHeader = remoteProfiles.firstOrNull { it.active }?.updateIntervalHours
                    ?.takeIf { it > 0 }
                val minHeader = remoteProfiles.mapNotNull { it.updateIntervalHours?.takeIf { h -> h > 0 } }
                    .minOrNull()
                activeHeader ?: minHeader ?: DEFAULT_FALLBACK_INTERVAL_HOURS
            }
        }
        return rawHours.coerceIn(MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS)
    }

    /**
     * Resolves the per-profile update interval in hours for deciding whether an individual
     * remote subscription is due for refresh during a background run.
     */
    fun effectiveIntervalHoursForProfile(
        profile: ProfileItem,
        config: SubscriptionAutoUpdateConfig,
    ): Int? {
        if (!config.enabled || config.mode == SubscriptionAutoUpdateMode.OFF) return null
        if (profile.sourceUrl.isNullOrBlank()) return null
        val raw = when (config.mode) {
            SubscriptionAutoUpdateMode.OFF -> return null
            SubscriptionAutoUpdateMode.FOLLOW_HEADER ->
                profile.updateIntervalHours?.takeIf { it > 0 } ?: DEFAULT_FALLBACK_INTERVAL_HOURS
            else -> config.mode.hours ?: DEFAULT_FALLBACK_INTERVAL_HOURS
        }
        return raw.coerceIn(MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS)
    }

    /**
     * Returns whether [profile] is due for an automatic update at [nowMs], allowing a small
     * 15-minute tolerance window so WorkManager's jitter never skips a scheduled cycle.
     */
    fun isProfileDueForUpdate(
        profile: ProfileItem,
        config: SubscriptionAutoUpdateConfig,
        nowMs: Long,
    ): Boolean {
        val hours = effectiveIntervalHoursForProfile(profile, config) ?: return false
        if (profile.updatedAtMs <= 0L) return true
        val intervalMs = TimeUnit.HOURS.toMillis(hours.toLong())
        val graceMs = minOf(TimeUnit.MINUTES.toMillis(15L), intervalMs / 8L)
        return (nowMs - profile.updatedAtMs) >= (intervalMs - graceMs)
    }

    /**
     * Synchronizes the unique periodic WorkManager job from the main app process and awaits
     * the WorkManager [androidx.work.Operation] result on [Dispatchers.IO].
     * Returns [Result.failure] if WorkManager is unavailable or fails asynchronously.
     */
    suspend fun syncSchedule(
        context: Context,
        config: SubscriptionAutoUpdateConfig,
        profiles: List<ProfileItem>,
    ): Result<Int?> = withContext(Dispatchers.IO) {
        runCatching {
            val wm = WorkManager.getInstance(context.applicationContext)
            val intervalHours = resolveIntervalHours(config, profiles)
            if (intervalHours == null) {
                wm.cancelUniqueWork(WORK_NAME).result.get()
                return@runCatching null
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<SubscriptionAutoUpdateWorker>(
                intervalHours.toLong(),
                TimeUnit.HOURS,
            )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            ).result.get()
            intervalHours
        }
    }

    suspend fun cancel(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(WORK_NAME)
                .result
                .get()
            Unit
        }
    }
}
