package io.concordsurge.core.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.core.service.ConcordVpnService
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.VpnRunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/**
 * Quick Settings switch for the VPN. It lives in `:core`, next to the state it shows: neither
 * opening the panel nor toggling has to start the UI process.
 */
class ConcordTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listening: Job? = null

    override fun onCreate() {
        super.onCreate()
        CoreRuntime.attachContext(this)
    }

    override fun onStartListening() {
        listening?.cancel()
        listening = scope.launch {
            CoreRuntime.status
                .distinctUntilChangedBy { listOf(it.state, it.profileName, it.lastError) }
                .collect(::render)
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        when (CoreRuntime.status.value.state) {
            VpnRunState.RUNNING, VpnRunState.STARTING -> ConcordVpnService.requestStop()
            VpnRunState.STOPPING -> Unit
            // Asking for consent needs the user, so the device has to be unlocked for it.
            VpnRunState.STOPPED, VpnRunState.ERROR -> if (VpnService.prepare(this) == null) {
                runCatching { ConcordVpnService.startService(this) }
                    .onFailure {
                        Log.e(TAG, "Could not start the VPN service", it)
                        CoreRuntime.reportStartFailure(it.message ?: "启动 VPN 失败")
                    }
            } else {
                unlockAndRun(::openPermissionActivity)
            }
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openPermissionActivity() {
        val intent = Intent(this, VpnPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun render(status: CoreStatus) {
        val tile = qsTile ?: return
        val subtitle = when (status.state) {
            VpnRunState.RUNNING -> status.profileName
            VpnRunState.STARTING -> "正在启动"
            VpnRunState.STOPPING -> "正在停止"
            VpnRunState.ERROR -> "启动失败"
            VpnRunState.STOPPED -> status.profileName
        }
        tile.state = when (status.state) {
            VpnRunState.RUNNING, VpnRunState.STARTING -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = "Concord Surge"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = subtitle
        tile.contentDescription = "Concord Surge，$subtitle"
        tile.updateTile()
    }

    companion object {
        private const val TAG = "ConcordTile"
    }
}
