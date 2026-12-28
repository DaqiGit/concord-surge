package io.concordsurge.core.tile

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import io.concordsurge.core.service.ConcordVpnService

/** Invisible host for the system's VPN consent dialog, opened from the Quick Settings tile. */
class VpnPermissionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val consent = VpnService.prepare(this)
        if (consent == null) {
            startVpnAndFinish()
            return
        }
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(consent, REQUEST_CONSENT)
        }.onFailure {
            Toast.makeText(this, "系统没有提供 VPN 授权界面", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST_CONSENT && resultCode == RESULT_OK) startVpnAndFinish() else finish()
    }

    private fun startVpnAndFinish() {
        ConcordVpnService.startService(this)
        finish()
    }

    private companion object {
        const val REQUEST_CONSENT = 1
    }
}
