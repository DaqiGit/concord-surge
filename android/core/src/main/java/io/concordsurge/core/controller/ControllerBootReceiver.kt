package io.concordsurge.core.controller

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.concordsurge.core.runtime.CoreRuntime

class ControllerBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            CoreRuntime.attachContext(context)
            ControllerRuntime.reconcile()
        }
    }
}
