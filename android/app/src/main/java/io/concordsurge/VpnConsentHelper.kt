package io.concordsurge

import android.app.Activity
import android.net.VpnService
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import io.concordsurge.core.tile.VpnConsent
import io.concordsurge.shared.model.VpnConsentDenial
import io.concordsurge.shared.model.VpnConsentDenialKind
import io.concordsurge.ui.ConcordDialog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Asks Android for the VPN consent, from the activity the user is looking at. */
class VpnConsentRequest(
    val now: () -> Unit,
    /**
     * Waits until the window of a dialog that is just closing has given the focus back. Some systems
     * drop a consent dialog that is opened while another one is still on its way out.
     */
    val afterPermissionDialog: () -> Unit,
)

private const val FOCUS_TIMEOUT_MS = 1_000L

@Composable
fun rememberVpnConsentRequest(
    onGranted: () -> Unit,
    onDenied: (VpnConsentDenial) -> Unit,
    onUnavailable: (Throwable) -> Unit,
): VpnConsentRequest {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val windowInfo = LocalWindowInfo.current
    // Both outlive the activity: the answer may arrive in a new instance of it.
    var askedAt by rememberSaveable { mutableStateOf<Long?>(null) }
    var waiting by rememberSaveable { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val elapsedMs = askedAt?.let { SystemClock.elapsedRealtime() - it }
        askedAt = null
        val denial = VpnConsent.onResult(context, result.resultCode, elapsedMs)
        if (result.resultCode == Activity.RESULT_OK || denial == null) onGranted() else onDenied(denial)
    }

    fun ask() {
        runCatching {
            val consent = VpnService.prepare(context)
            VpnConsent.logRequest(context, consent)
            if (consent == null) {
                onGranted()
            } else {
                askedAt = SystemClock.elapsedRealtime()
                launcher.launch(consent)
            }
        }.onFailure {
            askedAt = null
            onUnavailable(it)
        }
    }

    val currentAsk by rememberUpdatedState(::ask)
    LaunchedEffect(waiting) {
        if (!waiting) return@LaunchedEffect
        lifecycle.withResumed { }
        withTimeoutOrNull(FOCUS_TIMEOUT_MS) { snapshotFlow { windowInfo.isWindowFocused }.first { it } }
        // The user may have left the app meanwhile, and an activity cannot be opened from behind.
        lifecycle.withResumed {
            waiting = false
            currentAsk()
        }
    }

    return VpnConsentRequest(now = { ask() }, afterPermissionDialog = { waiting = true })
}

@Composable
fun VpnConsentDenialDialog(
    denial: VpnConsentDenial,
    onRetry: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onOpenAppPermissions: () -> Unit,
    onDismiss: () -> Unit,
) {
    ConcordDialog(
        title = denial.title,
        onDismiss = onDismiss,
        confirmButton = {
            if (denial.kind == VpnConsentDenialKind.BLOCKED) {
                Column(horizontalAlignment = Alignment.End) {
                    Button(onClick = onRetry) { Text("重试授权") }
                    TextButton(onClick = onOpenVpnSettings) { Text("打开系统 VPN 设置") }
                    TextButton(onClick = onOpenAppPermissions) { Text("应用权限设置") }
                }
            } else {
                Button(onClick = onOpenVpnSettings) { Text("打开系统 VPN 设置") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    ) { Text(denial.message) }
}
