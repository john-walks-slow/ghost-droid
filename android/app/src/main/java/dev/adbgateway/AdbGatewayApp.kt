package dev.adbgateway

import android.app.Application
import dev.adbgateway.adb.DeviceRegistry
import dev.adbgateway.capabilities.CapabilitiesProvider
import dev.adbgateway.config.GatewayConfigStore
import dev.adbgateway.http.GhostHttpEngine
import dev.adbgateway.lan.LanMcpServer
import dev.adbgateway.log.AuditLogStore
import dev.adbgateway.overlay.AiControlOverlayManager
import dev.adbgateway.overlay.VirtualDisplayPipManager
import dev.adbgateway.rpc.DeviceRpcDispatcher
import dev.adbgateway.shizuku.ShizukuManager
import dev.adbgateway.ws.PairingClient
import dev.adbgateway.ws.WssAgentClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AdbGatewayApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val configStore: GatewayConfigStore by lazy { GatewayConfigStore(this) }
    val auditLog: AuditLogStore by lazy { AuditLogStore() }
    val shizukuManager: ShizukuManager by lazy { ShizukuManager(this) }
    val deviceRegistry: DeviceRegistry by lazy { DeviceRegistry(shizukuManager) }
    val capabilitiesProvider: CapabilitiesProvider by lazy { CapabilitiesProvider(this, shizukuManager) }
    val virtualDisplayPipManager: VirtualDisplayPipManager by lazy {
        VirtualDisplayPipManager(this, configStore, shizukuManager)
    }
    val overlayManager: AiControlOverlayManager by lazy {
        AiControlOverlayManager(this, configStore) { displayId ->
            virtualDisplayPipManager.notifyVirtualDisplayActivity(displayId)
        }
    }
    val rpcDispatcher: DeviceRpcDispatcher by lazy {
        DeviceRpcDispatcher(
            registry = deviceRegistry,
            shizuku = shizukuManager,
            configStore = configStore,
            auditLog = auditLog,
            context = this,
            capabilitiesProvider = capabilitiesProvider,
            overlayManager = overlayManager
        )
    }
    val httpEngine: GhostHttpEngine by lazy {
        GhostHttpEngine(
            configProvider = { configStore.config.value },
            dispatcher = rpcDispatcher,
            appVersion = BuildConfig.VERSION_NAME,
            auditLog = auditLog
        )
    }
    val wssClient: WssAgentClient by lazy {
        WssAgentClient(rpcDispatcher, httpEngine, shizukuManager, configStore, auditLog)
    }
    val lanMcpServer: LanMcpServer by lazy {
        LanMcpServer(this, configStore, httpEngine, auditLog)
    }
    val pairingClient: PairingClient by lazy { PairingClient(wssClient.okHttpClient) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Keep cold-start main thread completely free of OkHttp/TLS/Binder IPC work
        appScope.launch {
            shizukuManager.init()
        }
    }

    companion object {
        lateinit var instance: AdbGatewayApp
            private set
    }
}
