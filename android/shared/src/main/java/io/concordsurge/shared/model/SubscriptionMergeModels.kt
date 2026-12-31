package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

/** Sentinel `OperationResult.data` when a legacy subscription without a remote base needs diff confirmation. */
const val SUBSCRIPTION_NEEDS_CONFIRMATION = "subscription_needs_confirmation"

@Serializable
enum class RulePlacement {
    TOP,
    BOTTOM,
    BEFORE_ANCHOR,
    AFTER_ANCHOR,
}

/**
 * A user-authored custom rule temporarily shelved because its target outbound vanished from a
 * remote subscription update. Automatically restored when the target returns in a future update.
 */
@Serializable
data class ShelvedSubscriptionRule(
    val rule: String,
    val target: String,
    val placement: RulePlacement = RulePlacement.TOP,
    val anchorRule: String? = null,
    val shelvedAtMs: Long = 0L,
)

/**
 * On-demand diff preview shown once when upgrading an older subscription profile that has no
 * stored remote baseline yet and differs from the newly downloaded remote YAML.
 */
@Serializable
data class PendingSubscriptionUpdatePreview(
    val profileId: String = "",
    val profileName: String = "",
    val addedLines: Int = 0,
    val removedLines: Int = 0,
    val hunks: List<DiffHunk> = emptyList(),
    val truncated: Boolean = false,
    val fallbackUsed: Boolean = false,
    val error: String? = null,
)
