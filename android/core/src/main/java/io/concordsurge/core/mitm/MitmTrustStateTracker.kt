package io.concordsurge.core.mitm

import io.concordsurge.shared.model.MitmTrustStatus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Caches the latest [MitmTrustStatus] and tracks the `trustedCa` fingerprint last pushed to
 * Concord so non-MITM tabs avoid redundant leaf-certificate issuance, `AndroidCAStore` scans,
 * and no-op `config.patch` calls without weakening MITM trust enforcement.
 */
internal class MitmTrustStateTracker {
    private val syncMutex = Mutex()

    @Volatile
    var cachedStatus: MitmTrustStatus? = null
        private set

    @Volatile
    var trustedCa: String = ""
        private set

    @Volatile
    var lastPatchedTrustedCa: String? = null
        private set

    fun resetSession() {
        lastPatchedTrustedCa = null
    }

    fun invalidateCache() {
        cachedStatus = null
    }

    fun recordAppliedTrust(trust: MitmTrustStatus, appliedToCore: Boolean) {
        val ca = if (trust.trusted) trust.fingerprint.orEmpty() else ""
        cachedStatus = trust
        trustedCa = ca
        if (appliedToCore) {
            lastPatchedTrustedCa = ca
        }
    }

    suspend fun sync(
        forceRefresh: Boolean,
        probe: suspend () -> MitmTrustStatus,
        canPatch: () -> Boolean = { true },
        patchTrustedCa: suspend (String) -> Unit,
    ): MitmTrustStatus {
        if (!forceRefresh) {
            cachedStatus?.let { return it }
        }
        return syncMutex.withLock {
            if (!forceRefresh) {
                cachedStatus?.let { return@withLock it }
            }
            val fresh = probe()
            val nextCa = if (fresh.trusted) fresh.fingerprint.orEmpty() else ""
            cachedStatus = fresh
            trustedCa = nextCa

            val prevPatched = lastPatchedTrustedCa
            val changed = prevPatched == null || prevPatched != nextCa
            if (changed && canPatch()) {
                patchTrustedCa(nextCa)
                lastPatchedTrustedCa = nextCa
            }
            fresh
        }
    }
}
