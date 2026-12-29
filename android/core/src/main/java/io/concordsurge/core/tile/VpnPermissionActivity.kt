package io.concordsurge.core.tile

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import io.concordsurge.core.service.ConcordVpnService
import io.concordsurge.shared.model.AlwaysOnVpn
import io.concordsurge.shared.model.VpnConsentDenial
import io.concordsurge.shared.model.VpnConsentDenialKind
import io.concordsurge.shared.model.diagnoseVpnConsentDenial

/** The parts of asking for the VPN consent that the app and the tile share. */
object VpnConsent {

    private const val TAG = "VpnConsent"
    private const val ALWAYS_ON_APP = "always_on_vpn_app"
    private const val ALWAYS_ON_LOCKDOWN = "always_on_vpn_lockdown"

    fun logRequest(context: Context, consent: Intent?) {
        Log.i(
            TAG,
            "request from=${context.javaClass.simpleName} component=${consent?.component?.flattenToShortString()} " +
                "flags=0x${Integer.toHexString(consent?.flags ?: 0)} alreadyGranted=${consent == null} " +
                "alwaysOn=${readAlwaysOn(context)}",
        )
    }

    /** Null when the user agreed. */
    fun onResult(context: Context, resultCode: Int, elapsedMs: Long?): VpnConsentDenial? {
        val alwaysOn = readAlwaysOn(context)
        val denial = if (resultCode == Activity.RESULT_OK) {
            null
        } else {
            diagnoseVpnConsentDenial(alwaysOn, context.packageName, elapsedMs) { labelOf(context, it) }
        }
        Log.i(TAG, "result code=$resultCode elapsedMs=$elapsedMs alwaysOn=$alwaysOn denial=${denial?.kind}")
        return denial
    }

    /** Xiaomi keeps "open windows from the background" on a page of its own. */
    fun openAppPermissions(context: Context): Boolean = listOf(
        Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", context.packageName),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
    ).any { runCatching { context.startActivity(it) }.isSuccess }

    private fun readAlwaysOn(context: Context): AlwaysOnVpn {
        val app = readSecure(context, ALWAYS_ON_APP)
        val lockdown = readSecure(context, ALWAYS_ON_LOCKDOWN)
        return AlwaysOnVpn(
            packageName = app.getOrNull(),
            lockdown = lockdown.getOrNull() == "1",
            readable = app.isSuccess,
        )
    }

    /** Android 12 and later throw a SecurityException for settings that are not public. */
    private fun readSecure(context: Context, name: String): Result<String?> =
        runCatching { Settings.Secure.getString(context.contentResolver, name) }

    private fun labelOf(context: Context, packageName: String): String? = runCatching {
        val packages = context.packageManager
        packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
    }.getOrNull()
}

/**
 * Invisible host for the system's VPN consent dialog, opened from the Quick Settings tile.
 *
 * It runs in `:core` like the tile. That makes no difference to the consent, which Android gives to
 * the package, but the request has to come from an activity in front: see [onResume].
 */
class VpnPermissionActivity : Activity() {

    private var asked = false
    private var askedAt = 0L
    private var denial: VpnConsentDenial? = null
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) return
        asked = savedInstanceState.getBoolean(STATE_ASKED)
        askedAt = savedInstanceState.getLong(STATE_ASKED_AT)
        savedInstanceState.getString(STATE_DENIAL_KIND)?.let { kind ->
            explain(
                VpnConsentDenial(
                    kind = VpnConsentDenialKind.valueOf(kind),
                    title = savedInstanceState.getString(STATE_DENIAL_TITLE).orEmpty(),
                    message = savedInstanceState.getString(STATE_DENIAL_MESSAGE).orEmpty(),
                ),
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_ASKED, asked)
        outState.putLong(STATE_ASKED_AT, askedAt)
        denial?.let {
            outState.putString(STATE_DENIAL_KIND, it.kind.name)
            outState.putString(STATE_DENIAL_TITLE, it.title)
            outState.putString(STATE_DENIAL_MESSAGE, it.message)
        }
    }

    /** Not from onCreate: until it is resumed, the system may still count the app as in the background. */
    override fun onResume() {
        super.onResume()
        if (!asked) {
            asked = true
            window.decorView.post(::ask)
        }
    }

    override fun onDestroy() {
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun ask() {
        runCatching {
            val consent = VpnService.prepare(this)
            VpnConsent.logRequest(this, consent)
            if (consent == null) {
                startVpnAndFinish()
            } else {
                askedAt = SystemClock.elapsedRealtime()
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
        if (requestCode != REQUEST_CONSENT) return
        val answer = VpnConsent.onResult(this, resultCode, SystemClock.elapsedRealtime() - askedAt)
        when {
            answer == null -> startVpnAndFinish()
            answer.kind == VpnConsentDenialKind.CANCELLED -> {
                Toast.makeText(this, answer.message, Toast.LENGTH_SHORT).show()
                finish()
            }
            else -> explain(answer)
        }
    }

    private fun explain(answer: VpnConsentDenial) {
        denial = answer
        val builder = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(answer.title)
            .setMessage(answer.message)
            .setOnDismissListener { finish() }
        if (answer.kind == VpnConsentDenialKind.BLOCKED) {
            builder
                .setPositiveButton("重试授权") { _, _ -> retry() }
                .setNegativeButton("打开系统 VPN 设置") { _, _ -> openVpnSettings() }
                .setNeutralButton("应用权限设置") { _, _ ->
                    if (!VpnConsent.openAppPermissions(this)) {
                        Toast.makeText(this, "无法打开应用权限设置", Toast.LENGTH_LONG).show()
                    }
                }
        } else {
            builder
                .setPositiveButton("打开系统 VPN 设置") { _, _ -> openVpnSettings() }
                .setNegativeButton("取消", null)
        }
        dialog = builder.show()
    }

    private fun retry() {
        denial = null
        // Closing the dialog would otherwise finish the activity the next request needs.
        dialog?.setOnDismissListener(null)
        dialog = null
        window.decorView.post(::ask)
    }

    private fun openVpnSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }.onFailure {
            Toast.makeText(this, "无法打开系统 VPN 设置，请在系统设置中搜索「VPN」", Toast.LENGTH_LONG).show()
        }
    }

    private fun startVpnAndFinish() {
        runCatching { ConcordVpnService.startService(this) }
            .onFailure { Toast.makeText(this, "启动 VPN 失败：${it.message}", Toast.LENGTH_LONG).show() }
        finish()
    }

    private companion object {
        const val REQUEST_CONSENT = 1
        const val STATE_ASKED = "asked"
        const val STATE_ASKED_AT = "askedAt"
        const val STATE_DENIAL_KIND = "denialKind"
        const val STATE_DENIAL_TITLE = "denialTitle"
        const val STATE_DENIAL_MESSAGE = "denialMessage"
    }
}
