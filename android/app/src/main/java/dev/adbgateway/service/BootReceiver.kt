package dev.adbgateway.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.adbgateway.AdbGatewayApp

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            if (AdbGatewayApp.instance.configStore.config.value.autoStartOnBoot) {
                GatewayForegroundService.start(context)
            }
        }
    }
}
