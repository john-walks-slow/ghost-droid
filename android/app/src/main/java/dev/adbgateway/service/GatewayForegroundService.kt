package dev.adbgateway.service

import android.Manifest
import android.content.pm.PackageManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.R
import dev.adbgateway.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class GatewayForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopGateway()
            stopSelf()
            return START_NOT_STICKY
        }
        val notif = buildNotification("Starting GhostDroid...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
        startGateway()
        return START_STICKY
    }

    private fun startGateway() {
        val app = AdbGatewayApp.instance
        val cfg = app.configStore.config.value
        _running.value = true
        activeServiceRef = WeakReference(this)

        scope.launch(Dispatchers.IO) {
            app.shizukuManager.refreshState()
            if (cfg.remoteEnabled && cfg.isRemoteConfigured()) {
                app.wssClient.start(cfg)
            } else {
                app.wssClient.stop()
            }
            if (cfg.shouldRunLanSocket()) {
                app.lanMcpServer.start(cfg)
            } else {
                app.lanMcpServer.stop()
            }
        }
        registerNetworkCallback()

        scope.launch {
            app.configStore.config.collect { c ->
                if (!c.remoteEnabled) {
                    app.wssClient.stop()
                }
            }
        }

        scope.launch {
            combine(
                app.shizukuManager.state,
                app.wssClient.state,
                app.lanMcpServer.status,
                app.configStore.config
            ) { shizuku, wss, lan, c ->
                "${c.deviceName} · Shizuku: ${shizuku.name} · Hub: ${wss.name} · LAN: ${lan.state.name}"
            }.collect { summary ->
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIFICATION_ID, buildNotification(summary))
            }
        }
    }

    private fun stopGateway() {
        val app = AdbGatewayApp.instance
        unregisterNetworkCallback()
        runCatching { app.wssClient.stop() }
        runCatching { app.lanMcpServer.stop() }
        runCatching { app.overlayManager.hideAll() }
        activeServiceRef = null
        _running.value = false
        app.auditLog.add("SYS", "Gateway stopped")
    }

    private fun registerNetworkCallback() {
        unregisterNetworkCallback()
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        connectivityManager = cm
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val app = AdbGatewayApp.instance
                if (app.configStore.config.value.remoteEnabled) {
                    app.wssClient.reconnectNow()
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    private fun unregisterNetworkCallback() {
        networkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "GhostDroid Service",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, GatewayForegroundService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_gateway)
            .setContentTitle("GhostDroid v0.4.0")
            .setContentText(statusText)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .build()
    }

    override fun onDestroy() {
        stopGateway()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    internal fun promoteForegroundTypes(types: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, buildNotification("GhostDroid active"), types)
        }
    }

    companion object {
        @Volatile internal var activeServiceRef: WeakReference<GatewayForegroundService>? = null
        private const val CHANNEL_ID = "adb_gateway_fg"
        private const val NOTIFICATION_ID = 4201
        const val ACTION_STOP = "dev.adbgateway.ACTION_STOP"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(context: Context) {
            context.startForegroundService(Intent(context, GatewayForegroundService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, GatewayForegroundService::class.java).setAction(ACTION_STOP))
        }
    }
}


/**
 * Android 14/15/16-safe dynamic foreground service type lease for temporary camera/mic operations.
 * Steady state stays connectedDevice; elevates to camera/microphone only when granted & active.
 */
object MediaFgsLease {
    private val nextId = AtomicLong(1L)
    private val leases = ConcurrentHashMap<Long, Pair<Boolean, Boolean>>()
    private val cameraCount = AtomicInteger(0)
    private val micCount = AtomicInteger(0)

    fun acquire(context: Context, camera: Boolean = false, mic: Boolean = false): Long {
        val id = nextId.getAndIncrement()
        leases[id] = Pair(camera, mic)
        if (camera) cameraCount.incrementAndGet()
        if (mic) micCount.incrementAndGet()
        refresh(context)
        return id
    }

    fun release(context: Context, leaseId: Long) {
        val entry = leases.remove(leaseId) ?: return
        if (entry.first) cameraCount.decrementAndGet().coerceAtLeast(0)
        if (entry.second) micCount.decrementAndGet().coerceAtLeast(0)
        refresh(context)
    }

    suspend fun <T> withLease(
        context: Context,
        camera: Boolean = false,
        mic: Boolean = false,
        block: suspend () -> T
    ): T {
        val id = acquire(context, camera = camera, mic = mic)
        return try {
            block()
        } finally {
            release(context, id)
        }
    }

    private fun refresh(context: Context) {
        val svc = GatewayForegroundService.activeServiceRef?.get() ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (cameraCount.get() > 0 &&
            context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        ) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        if (micCount.get() > 0 &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        runCatching {
            svc.promoteForegroundTypes(types)
        }
    }
}
