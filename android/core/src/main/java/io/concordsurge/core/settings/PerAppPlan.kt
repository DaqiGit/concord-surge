package io.concordsurge.core.settings

import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode

/**
 * What to tell `VpnService.Builder`. Android accepts either allowed or disallowed applications on
 * one builder, never both, so excluding ourselves is done differently in each case.
 */
sealed interface PerAppPlan {
    /** Everything but these packages goes through the VPN. Always contains our own package. */
    data class Disallow(val packages: List<String>) : PerAppPlan

    /** Only these packages go through the VPN. Never contains our own package. */
    data class Allow(val packages: List<String>) : PerAppPlan

    /**
     * "Only the selected apps" with nothing usable selected. A builder without any allowed package
     * would capture every app, the opposite of what was asked for, so the start must be refused.
     */
    data object NothingSelected : PerAppPlan

    companion object {
        fun resolve(
            config: PerAppConfig,
            ownPackage: String,
            isInstalled: (String) -> Boolean,
        ): PerAppPlan {
            val selected = config.packages.filter { it != ownPackage && isInstalled(it) }.distinct()
            return when (config.mode) {
                PerAppMode.ALL -> Disallow(listOf(ownPackage))
                PerAppMode.BYPASS_SELECTED -> Disallow(listOf(ownPackage) + selected)
                PerAppMode.ONLY_SELECTED -> if (selected.isEmpty()) NothingSelected else Allow(selected)
            }
        }
    }
}
