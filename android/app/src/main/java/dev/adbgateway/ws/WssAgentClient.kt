package dev.adbgateway.ws

import android.os.Build
import dev.adbgateway.BuildConfig
import dev.adbgateway.config.GatewayConfig
import dev.adbgateway.config.GatewayConfigStore
import dev.adbgateway.log.AuditLogStore
import dev.adbgateway.rpc.DeviceRpcDispatcher
import dev.adbgateway.rpc.RpcSurface
import dev.adbgateway.shizuku.ShizukuManager
import dev.adbgateway.shizuku.ShizukuState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

enum class WssState { STOPPED, CONNECTING, ONLINE, ERROR }

class WssAgentClient(
    private val dispatcher: DeviceRpcDispatcher,
    private val shizuku: ShizukuManager,
    private val configStore: GatewayConfigStore,
    private val auditLog: AuditLogStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    // Disable OkHttp RFC 6455 protocol pingInterval (which kills sockets on 15s VPN micro-stalls).
    // Instead use Cloudflare-native application-level {"type":"ping"} heartbeats + generous pong watchdog.
    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(0, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val _state = MutableStateFlow(WssState.STOPPED)
    val state: StateFlow<WssState> = _state.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val wanted = AtomicBoolean(false)
    private val lastInboundAtMs = AtomicLong(0L)
    @Volatile private var activeSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var backoffMs: Long = 2_000L

    fun start(cfg: GatewayConfig) {
        if (!cfg.isRemoteConfigured()) {
            _lastError.value = "未配置远程中继"
            _state.value = WssState.ERROR
            auditLog.add("WSS", "未配置 Hub 地址或密钥", isError = true)
            return
        }
        wanted.set(true)
        backoffMs = 2_000L
        connectNow(cfg)
    }

    fun stop() {
        wanted.set(false)
        reconnectJob?.cancel()
        heartbeatJob?.cancel()
        activeSocket?.close(1000, "User stopped")
        activeSocket = null
        _state.value = WssState.STOPPED
    }

    fun reconnectNow() {
        if (!wanted.get()) return
        // Avoid killing a healthy or in-flight connection when VPN/Clash triggers Android NetworkCallback.onAvailable
        if (_state.value == WssState.ONLINE || _state.value == WssState.CONNECTING) return
        backoffMs = 2_000L
        connectNow(configStore.config.value)
    }

    private fun connectNow(cfg: GatewayConfig) {
        reconnectJob?.cancel()
        heartbeatJob?.cancel()
        activeSocket?.cancel()
        activeSocket = null
        _state.value = WssState.CONNECTING
        _lastError.value = null

        val req = Request.Builder().url(cfg.hubWsUrl.trim()).build()
        activeSocket = okHttpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoffMs = 2_000L
                lastInboundAtMs.set(System.currentTimeMillis())
                val reg = buildJsonObject {
                    put("type", "register")
                    put("deviceId", cfg.deviceName.trim())
                    put("token", cfg.deviceToken.trim())
                    put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
                    put("androidVersion", Build.VERSION.RELEASE ?: "unknown")
                    put("shizukuConnected", shizuku.state.value == ShizukuState.CONNECTED)
                    put("appVersion", BuildConfig.VERSION_NAME)
                }
                webSocket.send(reg.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                lastInboundAtMs.set(System.currentTimeMillis())
                scope.launch { handleInbound(webSocket, text) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                heartbeatJob?.cancel()
                if (activeSocket === webSocket) activeSocket = null
                if (code == 4003) {
                    _state.value = WssState.ERROR
                    _lastError.value = "密钥无效"
                    auditLog.add("WSS", "Hub 拒绝连接：密钥无效", isError = true)
                    wanted.set(false)
                    return
                }
                scheduleReconnect("Closed ($code)")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                heartbeatJob?.cancel()
                if (activeSocket === webSocket) activeSocket = null
                scheduleReconnect(t.message ?: t.javaClass.simpleName)
            }
        })
    }

    private fun scheduleReconnect(reason: String) {
        if (!wanted.get()) {
            _state.value = WssState.STOPPED
            return
        }
        _state.value = WssState.CONNECTING
        _lastError.value = reason
        val jitterMs = Random.nextLong(250L, 1_500L)
        val delayMs = backoffMs + jitterMs
        backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        auditLog.add("WSS", "连接断开 ($reason)，${delayMs / 1000}s 后重连", isError = true)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            if (wanted.get()) connectNow(configStore.config.value)
        }
    }

    private fun startHeartbeat(webSocket: WebSocket) {
        heartbeatJob?.cancel()
        lastInboundAtMs.set(System.currentTimeMillis())
        heartbeatJob = scope.launch {
            while (isActive && activeSocket === webSocket) {
                delay(HEARTBEAT_INTERVAL_MS)
                if (activeSocket !== webSocket) break
                val silentMs = System.currentTimeMillis() - lastInboundAtMs.get()
                if (silentMs > STALE_TIMEOUT_MS) {
                    auditLog.add("WSS", "心跳超时 (${silentMs / 1000}s)，触发重连", isError = true)
                    webSocket.cancel()
                    break
                }
                val ping = buildJsonObject {
                    put("type", "ping")
                    put("shizukuConnected", shizuku.state.value == ShizukuState.CONNECTED)
                }
                if (!webSocket.send(ping.toString())) {
                    webSocket.cancel()
                    break
                }
            }
        }
    }

    private suspend fun handleInbound(ws: WebSocket, raw: String) {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "registered" -> {
                _state.value = WssState.ONLINE
                _lastError.value = null
                val devId = obj["deviceId"]?.jsonPrimitive?.contentOrNull ?: configStore.config.value.deviceName
                auditLog.add("WSS", "已上线 Hub · $devId")
                startHeartbeat(ws)
            }
            "error" -> {
                val msg = obj["message"]?.jsonPrimitive?.contentOrNull ?: "Hub error"
                _lastError.value = msg
                auditLog.add("WSS", msg, isError = true)
            }
            "pong" -> Unit
            "rpc_req" -> {
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return
                val method = obj["method"]?.jsonPrimitive?.contentOrNull ?: ""
                val params = obj["params"]?.jsonObject ?: JsonObject(emptyMap())
                val surface = RpcSurface.fromWire(obj["surface"]?.jsonPrimitive?.contentOrNull)
                dispatchRpc(ws, id, method, params, surface)
            }
        }
    }

    private suspend fun dispatchRpc(
        ws: WebSocket,
        id: String,
        method: String,
        params: JsonObject,
        surface: RpcSurface
    ) {
        try {
            val result = dispatcher.dispatch(method, params, surface)
            val resultObj = runCatching { result.jsonObject }.getOrNull()
            val isLogicalError = resultObj?.get("ok")?.jsonPrimitive?.contentOrNull == "false"
            val resp = if (isLogicalError && resultObj != null) {
                val errCode = resultObj["error"]?.jsonPrimitive?.contentOrNull ?: "RPC_ERROR"
                val errMsg = resultObj["message"]?.jsonPrimitive?.contentOrNull ?: errCode
                buildJsonObject {
                    put("type", "rpc_res")
                    put("id", id)
                    put("ok", false)
                    put("error", errCode)
                    put("message", errMsg)
                    resultObj["capability"]?.let { put("capability", it) }
                    put("result", result)
                }
            } else {
                buildJsonObject {
                    put("type", "rpc_res")
                    put("id", id)
                    put("ok", true)
                    put("result", result)
                }
            }
            ws.send(resp.toString())
        } catch (t: Throwable) {
            auditLog.add("ERR", "$method (${surface.wireName}): ${t.message}", isError = true)
            val errCode = when (t.javaClass.simpleName) {
                "CapabilityDisabledException" -> "CAPABILITY_DISABLED"
                "ApiDisabledException" -> "API_DISABLED"
                else -> if (t.message?.contains("Unknown RPC method", ignoreCase = true) == true) {
                    "UNKNOWN_TOOL"
                } else {
                    "INTERNAL_ERROR"
                }
            }
            val errResp = buildJsonObject {
                put("type", "rpc_res")
                put("id", id)
                put("ok", false)
                put("error", errCode)
                put("message", t.message ?: t.javaClass.simpleName)
            }
            ws.send(errResp.toString())
        }
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 25_000L
        private const val STALE_TIMEOUT_MS = 65_000L
    }
}
