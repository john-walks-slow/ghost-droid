package dev.adbgateway

import android.app.Application
import dev.adbgateway.adb.DeviceRegistry
import dev.adbgateway.capabilities.CapabilitiesProvider
import dev.adbgateway.config.GatewayConfigStore
import dev.adbgateway.lan.LanMcpServer
import dev.adbgateway.log.AuditLogStore
import dev.adbgateway.overlay.AiControlOverlayManager
import dev.adbgateway.rpc.DeviceRpcDispatcher
import dev.adbgateway.shizuku.ShizukuManager
import dev.adbgateway.ws.PairingClient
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
    lateinit var capabilitiesProvider: CapabilitiesProvider
        private set
    lateinit var overlayManager: AiControlOverlayManager
        private set
    lateinit var rpcDispatcher: DeviceRpcDispatcher
        private set
    lateinit var wssClient: WssAgentClient
        private set
    lateinit var lanMcpServer: LanMcpServer
        private set
    lateinit var pairingClient: PairingClient
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        configStore = GatewayConfigStore(this)
        auditLog = AuditLogStore()
        shizukuManager = ShizukuManager(this)
        deviceRegistry = DeviceRegistry(shizukuManager)
        capabilitiesProvider = CapabilitiesProvider(this, shizukuManager)
        overlayManager = AiControlOverlayManager(this, configStore)
        rpcDispatcher = DeviceRpcDispatcher(
            registry = deviceRegistry,
            shizuku = shizukuManager,
            configStore = configStore,
            auditLog = auditLog,
            context = this,
            capabilitiesProvider = capabilitiesProvider,
            overlayManager = overlayManager
        )
        wssClient = WssAgentClient(rpcDispatcher, shizukuManager, configStore, auditLog)
        lanMcpServer = LanMcpServer(this, rpcDispatcher, auditLog)
        pairingClient = PairingClient(wssClient.okHttpClient)
        shizukuManager.init()
    }

    companion object {
        lateinit var instance: AdbGatewayApp
            private set
    }
}
