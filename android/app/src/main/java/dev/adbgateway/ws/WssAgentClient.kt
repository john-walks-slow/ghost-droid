package dev.adbgateway.ws

import android.os.Build
import dev.adbgateway.BuildConfig
import dev.adbgateway.config.GatewayConfig
import dev.adbgateway.config.GatewayConfigStore
import dev.adbgateway.http.EngineHttpRequest
import dev.adbgateway.http.GhostHttpEngine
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
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class WssState { STOPPED, CONNECTING, ONLINE, ERROR }

class WssAgentClient(
    private val dispatcher: DeviceRpcDispatcher,
    private val httpEngine: GhostHttpEngine,
    private val shizuku: ShizukuManager,
    private val configStore: GatewayConfigStore,
    private val auditLog: AuditLogStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val socketLock = Any()

    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .pingInterval(0, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private val _state = MutableStateFlow(WssState.STOPPED)
    val state: StateFlow<WssState> = _state.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val wanted = AtomicBoolean(false)
    @Volatile private var activeSocket: WebSocket? = null
    @Volatile private var activeEndpointKey: String? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var backoffMs: Long = 2_000L
    private val missedPongs = AtomicInteger(0)

    private fun endpointKey(cfg: GatewayConfig): String =
        "${cfg.hubWsUrl.trim()}|${cfg.deviceToken.trim()}|${cfg.deviceName.trim()}"

    fun start(cfg: GatewayConfig) {
        if (!cfg.isRemoteConfigured()) {
            _lastError.value = "未配置远程中继"
            _state.value = WssState.ERROR
            auditLog.add("WSS", "未配置 Hub 地址或密钥", isError = true)
            return
        }
        val key = endpointKey(cfg)
        synchronized(socketLock) {
            if (wanted.get() &&
                activeSocket != null &&
                activeEndpointKey == key &&
                (_state.value == WssState.ONLINE || _state.value == WssState.CONNECTING)
            ) {
                return
            }
            wanted.set(true)
            backoffMs = 2_000L
            connectLocked(cfg, key)
        }
    }

    fun stop() {
        val toClose: WebSocket?
        synchronized(socketLock) {
            wanted.set(false)
            reconnectJob?.cancel()
            reconnectJob = null
            heartbeatJob?.cancel()
            heartbeatJob = null
            toClose = activeSocket
            activeSocket = null
            activeEndpointKey = null
            _state.value = WssState.STOPPED
        }
        toClose?.close(1000, "User stopped")
    }

    fun reconnectNow() {
        val cfg = configStore.config.value
        synchronized(socketLock) {
            if (!wanted.get()) return
            if (activeSocket != null && (_state.value == WssState.ONLINE || _state.value == WssState.CONNECTING)) {
                return
            }
            backoffMs = 2_000L
            connectLocked(cfg, endpointKey(cfg))
        }
    }

    private fun connectLocked(cfg: GatewayConfig, key: String) {
        reconnectJob?.cancel()
        reconnectJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        val previous = activeSocket
        activeSocket = null
        activeEndpointKey = key
        missedPongs.set(0)
        _state.value = WssState.CONNECTING
        _lastError.value = null

        val req = Request.Builder().url(cfg.hubWsUrl.trim()).build()
        val socket = okHttpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (activeSocket !== webSocket) {
                    webSocket.close(1000, "Superseded")
                    return
                }
                backoffMs = 2_000L
                missedPongs.set(0)
                val reg = buildJsonObject {
                    put("type", "register")
                    put("deviceId", cfg.deviceName.trim())
                    put("token", cfg.deviceToken.trim())
                    put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
                    put("androidVersion", Build.VERSION.RELEASE ?: "unknown")
                    put("shizukuConnected", shizuku.state.value == ShizukuState.CONNECTED)
                    put("appVersion", BuildConfig.VERSION_NAME)
                    // Advertise unified HTTP-over-WSS engine support to Hub
                    put("httpProxy", true)
                }
                webSocket.send(reg.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (activeSocket !== webSocket) return
                scope.launch { handleInbound(webSocket, text) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (activeSocket !== webSocket) return
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                synchronized(socketLock) {
                    if (activeSocket !== webSocket) return
                    heartbeatJob?.cancel()
                    heartbeatJob = null
                    activeSocket = null
                    if (code == 4003) {
                        _state.value = WssState.ERROR
                        _lastError.value = "密钥无效"
                        auditLog.add("WSS", "Hub 拒绝连接：密钥无效", isError = true)
                        wanted.set(false)
                        return
                    }
                    scheduleReconnectLocked("Closed ($code)")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                synchronized(socketLock) {
                    if (activeSocket !== webSocket) return
                    heartbeatJob?.cancel()
                    heartbeatJob = null
                    activeSocket = null
                    scheduleReconnectLocked(t.message ?: t.javaClass.simpleName)
                }
            }
        })
        activeSocket = socket
        previous?.cancel()
    }

    private fun scheduleReconnectLocked(reason: String) {
        if (!wanted.get()) {
            _state.value = WssState.STOPPED
            return
        }
        _state.value = WssState.CONNECTING
        _lastError.value = reason
        val delayMs = backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        auditLog.add("WSS", "连接断开 ($reason)，${delayMs / 1000}s 后重连", isError = true)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            val cfg = configStore.config.value
            synchronized(socketLock) {
                if (wanted.get() && activeSocket == null) {
                    connectLocked(cfg, endpointKey(cfg))
                }
            }
        }
    }

    private fun startHeartbeat(webSocket: WebSocket) {
        synchronized(socketLock) {
            if (activeSocket !== webSocket) return
            heartbeatJob?.cancel()
            missedPongs.set(0)
            heartbeatJob = scope.launch {
                while (isActive && activeSocket === webSocket) {
                    delay(25_000L)
                    if (activeSocket !== webSocket) break
                    if (missedPongs.incrementAndGet() > 2) {
                        auditLog.add("WSS", "心跳超时（50s 未收到 pong），正在重连", isError = true)
                        webSocket.cancel()
                        break
                    }
                    val ping = buildJsonObject {
                        put("type", "ping")
                        put("shizukuConnected", shizuku.state.value == ShizukuState.CONNECTED)
                    }
                    val sent = webSocket.send(ping.toString())
                    if (!sent) {
                        webSocket.cancel()
                        break
                    }
                }
            }
        }
    }

    private suspend fun handleInbound(ws: WebSocket, raw: String) {
        if (activeSocket !== ws) return
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "registered" -> {
                if (activeSocket !== ws) return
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
            "pong" -> {
                missedPongs.set(0)
            }
            "http_req" -> {
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return
                val method = obj["method"]?.jsonPrimitive?.contentOrNull ?: "POST"
                val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: "/mcp"
                val query = obj["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val body = obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val headersObj = runCatching { obj["headers"]?.jsonObject }.getOrNull()
                val headers = buildMap<String, String> {
                    headersObj?.forEach { (k, v) ->
                        v.jsonPrimitive.contentOrNull?.let { put(k, it) }
                    }
                }
                dispatchHttpProxy(ws, id, method, path, query, headers, body)
            }
            "rpc_req" -> {
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return
                val method = obj["method"]?.jsonPrimitive?.contentOrNull ?: ""
                val params = obj["params"]?.jsonObject ?: JsonObject(emptyMap())
                val surface = RpcSurface.fromWire(obj["surface"]?.jsonPrimitive?.contentOrNull)
                dispatchRpc(ws, id, method, params, surface)
            }
        }
    }

    private suspend fun dispatchHttpProxy(
        ws: WebSocket,
        id: String,
        method: String,
        path: String,
        query: String,
        headers: Map<String, String>,
        body: String
    ) {
        try {
            val resp = httpEngine.handle(
                EngineHttpRequest(
                    method = method,
                    path = path,
                    query = query,
                    headers = headers,
                    body = body,
                    transport = "hub"
                )
            )
            val wire = buildJsonObject {
                put("type", "http_res")
                put("id", id)
                put("status", resp.status)
                put("contentType", resp.contentType)
                put("body", resp.body)
                if (resp.headers.isNotEmpty()) {
                    putJsonObject("headers") {
                        resp.headers.forEach { (k, v) -> put(k, v) }
                    }
                }
            }
            ws.send(wire.toString())
        } catch (t: Throwable) {
            auditLog.add("ERR", "HTTP proxy $method $path: ${t.message}", isError = true)
            val errBody = buildJsonObject {
                put("ok", false)
                putJsonObject("error") {
                    put("code", "INTERNAL_ERROR")
                    put("message", t.message ?: t.javaClass.simpleName)
                }
            }.toString()
            val wire = buildJsonObject {
                put("type", "http_res")
                put("id", id)
                put("status", 500)
                put("contentType", "application/json; charset=utf-8")
                put("body", errBody)
            }
            ws.send(wire.toString())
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
}
