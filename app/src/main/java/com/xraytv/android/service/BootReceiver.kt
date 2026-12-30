package com.xraytv.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.xraytv.android.data.AppStore

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == "android.intent.action.QUICKBOOT_POWERON") {
            val settings = AppStore.loadSettings(context)
            if (settings.autoConnectOnBoot && VpnService.prepare(context) == null) {
                AppStore.appendLog(context, "BOOT", "Auto-connecting VPN on boot")
                XrayVpnService.start(context)
            }
        }
    }
}
