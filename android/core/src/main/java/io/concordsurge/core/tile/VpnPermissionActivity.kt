package io.concordsurge.core.tile

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import io.concordsurge.core.service.ConcordVpnService
import io.concordsurge.shared.model.VPN_CONSENT_DENIED_MESSAGE
import io.concordsurge.shared.model.VPN_CONSENT_DENIED_TITLE

/** Invisible host for the system's VPN consent dialog, opened from the Quick Settings tile. */
class VpnPermissionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        runCatching {
            val consent = VpnService.prepare(this)
            if (consent == null) {
                startVpnAndFinish()
            } else {
                @Suppress("DEPRECATION")
                startActivityForResult(consent, REQUEST_CONSENT)
            }
        }.onFailure {
            Toast.makeText(this, "系统没有提供 VPN 授权界面", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST_CONSENT && resultCode == RESULT_OK) startVpnAndFinish() else explainDenial()
    }

    /** Android also answers "cancelled", without showing anything, while another VPN is always on. */
    private fun explainDenial() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(VPN_CONSENT_DENIED_TITLE)
            .setMessage(VPN_CONSENT_DENIED_MESSAGE)
            .setPositiveButton("打开系统 VPN 设置") { _, _ ->
                runCatching { startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }.onFailure {
                    Toast.makeText(this, "无法打开系统 VPN 设置，请在系统设置中搜索「VPN」", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("取消", null)
            .setOnDismissListener { finish() }
            .show()
    }

    private fun startVpnAndFinish() {
        runCatching { ConcordVpnService.startService(this) }
            .onFailure { Toast.makeText(this, "启动 VPN 失败：${it.message}", Toast.LENGTH_LONG).show() }
        finish()
    }

    private companion object {
        const val REQUEST_CONSENT = 1
    }
}
