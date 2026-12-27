package dev.adbgateway

import android.app.Application
import dev.adbgateway.adb.DeviceRegistry
import dev.adbgateway.config.GatewayConfigStore
import dev.adbgateway.log.AuditLogStore
import dev.adbgateway.shizuku.ShizukuManager
import dev.adbgateway.ws.WssAgentClient

class AdbGatewayApp : Application() {
    lateinit var configStore: GatewayConfigStore
        private set
    lateinit var auditLog: AuditLogStore
        private set
    lateinit var shizukuManager: ShizukuManager
        private set
    lateinit var deviceRegistry: DeviceRegistry
        private set
    lateinit var wssClient: WssAgentClient
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        configStore = GatewayConfigStore(this)
        auditLog = AuditLogStore()
        shizukuManager = ShizukuManager(this)
        deviceRegistry = DeviceRegistry(shizukuManager)
        wssClient = WssAgentClient(deviceRegistry, shizukuManager, configStore, auditLog)
        shizukuManager.init()
    }

    companion object {
        lateinit var instance: AdbGatewayApp
            private set
    }
}
