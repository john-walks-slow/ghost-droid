package dev.adbgateway.ws

import android.os.Build
import android.util.Base64
import dev.adbgateway.BuildConfig
import dev.adbgateway.aci.AciEngine
import dev.adbgateway.aci.ActRequest
import dev.adbgateway.adb.DeviceRegistry
import dev.adbgateway.config.GatewayConfig
import dev.adbgateway.config.GatewayConfigStore
import dev.adbgateway.log.AuditLogStore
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class WssState { STOPPED, CONNECTING, ONLINE, ERROR }

class WssAgentClient(
    private val registry: DeviceRegistry,
    private val shizuku: ShizukuManager,
    private val configStore: GatewayConfigStore,
    private val auditLog: AuditLogStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val aci = AciEngine(registry)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val client = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val _state = MutableStateFlow(WssState.STOPPED)
    val state: StateFlow<WssState> = _state.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val wanted = AtomicBoolean(false)
    @Volatile private var activeSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var backoffMs: Long = 1_000L

    fun start(cfg: GatewayConfig) {
        if (!cfg.isConfigured()) {
            _lastError.value = "请先粘贴配对码或填写 Hub WSS 地址与 Token"
            _state.value = WssState.ERROR
            auditLog.add("WSS", "未配置 Hub 地址或 Token，无法连接", isError = true)
            return
        }
        wanted.set(true)
        backoffMs = 1_000L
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
        backoffMs = 1_000L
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
        activeSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoffMs = 1_000L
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
                    _lastError.value = "Token 鉴权失败 (4003)"
                    auditLog.add("WSS", "Hub 拒绝连接：Token 无效", isError = true)
                    wanted.set(false)
                    return
                }
                scheduleReconnect("Closed ($code): $reason")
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
        val delayMs = backoffMs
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
        heartbeatJob = scope.launch {
            while (isActive && activeSocket === webSocket) {
                delay(15_000L)
                val ping = buildJsonObject {
                    put("type", "ping")
                    put("shizukuConnected", shizuku.state.value == ShizukuState.CONNECTED)
                }
                webSocket.send(ping.toString())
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
                auditLog.add("WSS", "已上线 Hub · 设备名: $devId")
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
                dispatchRpc(ws, id, method, params)
            }
        }
    }

    private suspend fun dispatchRpc(ws: WebSocket, id: String, method: String, params: JsonObject) {
        try {
            val result: JsonElement = when (method) {
                "observe" -> {
                    val displayId = registry.resolveDisplayId(
                        params["display"]?.jsonPrimitive?.contentOrNull,
                        params["displayId"]?.jsonPrimitive?.intOrNull
                    )
                    auditLog.add("ACI", "observe d=$displayId")
                    val res = aci.observe(
                        deviceId = "local",
                        displayId = displayId,
                        includeScreenshot = params["includeScreenshot"]?.jsonPrimitive?.booleanOrNull ?: true,
                        annotateSom = params["annotateSom"]?.jsonPrimitive?.booleanOrNull ?: true,
                        quality = params["quality"]?.jsonPrimitive?.intOrNull ?: 70,
                        maxWidth = params["maxWidth"]?.jsonPrimitive?.intOrNull ?: 720,
                        ifNoneMatch = params["ifNoneMatch"]?.jsonPrimitive?.contentOrNull
                    )
                    json.encodeToJsonElement(res)
                }
                "act" -> {
                    val displayId = registry.resolveDisplayId(
                        params["display"]?.jsonPrimitive?.contentOrNull,
                        params["displayId"]?.jsonPrimitive?.intOrNull
                    )
                    val baseReq = json.decodeFromJsonElement(ActRequest.serializer(), params)
                    val req = baseReq.copy(displayId = displayId)
                    auditLog.add("ACI", "act ${req.type} d=$displayId")
                    val policy = configStore.config.value.guardrailPolicy
                    val res = aci.act("local", req, policy)
                    json.encodeToJsonElement(res)
                }
                "virtual_display" -> {
                    when (params["action"]?.jsonPrimitive?.contentOrNull) {
                        "create" -> {
                            val info = registry.createVirtualDisplay(
                                deviceId = "local",
                                name = params["name"]?.jsonPrimitive?.contentOrNull ?: "ai-agent-vd",
                                width = params["width"]?.jsonPrimitive?.intOrNull ?: 1080,
                                height = params["height"]?.jsonPrimitive?.intOrNull ?: 2400,
                                densityDpi = params["densityDpi"]?.jsonPrimitive?.intOrNull ?: 420,
                                systemDecorations = params["systemDecorations"]?.jsonPrimitive?.booleanOrNull ?: false,
                                destroyContentOnClose = true
                            )
                            auditLog.add("VD", "create #${info.displayId}")
                            json.encodeToJsonElement(info)
                        }
                        "list" -> {
                            val list = registry.listVirtualDisplays("local")
                            buildJsonObject { put("displays", json.encodeToJsonElement(list)) }
                        }
                        "destroy" -> {
                            val dId = params["displayId"]?.jsonPrimitive?.intOrNull ?: error("Missing displayId")
                            val ok = registry.destroyVirtualDisplay("local", dId)
                            auditLog.add("VD", "destroy #$dId -> $ok")
                            buildJsonObject { put("ok", ok); put("displayId", dId) }
                        }
                        else -> error("Unsupported virtual_display action")
                    }
                }
                "screenshot" -> {
                    val displayId = registry.resolveDisplayId(
                        params["display"]?.jsonPrimitive?.contentOrNull,
                        params["displayId"]?.jsonPrimitive?.intOrNull
                    )
                    val region = params["region"]?.jsonPrimitive?.contentOrNull
                        ?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.size == 4 }
                    val (bytes, mime, secure) = registry.screenshot(
                        deviceId = "local",
                        displayId = displayId,
                        quality = params["quality"]?.jsonPrimitive?.intOrNull ?: 75,
                        maxWidth = params["maxWidth"]?.jsonPrimitive?.intOrNull ?: 1080,
                        format = params["format"]?.jsonPrimitive?.contentOrNull ?: "webp",
                        region = region
                    )
                    auditLog.add("CAP", "screenshot d=$displayId (${bytes.size / 1024}KB)")
                    buildJsonObject {
                        put("displayId", displayId)
                        put("mimeType", mime)
                        put("secureSurface", secure)
                        put("dataBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    }
                }
                "shell" -> {
                    val cmd = params["command"]?.jsonPrimitive?.contentOrNull ?: error("Missing command")
                    val timeoutMs = params["timeoutMs"]?.jsonPrimitive?.longOrNull ?: 30_000L
                    auditLog.add("SH", cmd.take(80))
                    val res = registry.shell("local", cmd, timeoutMs)
                    json.encodeToJsonElement(res)
                }
                "push_file" -> {
                    val remotePath = params["remotePath"]?.jsonPrimitive?.contentOrNull ?: error("Missing remotePath")
                    val b64 = params["dataBase64"]?.jsonPrimitive?.contentOrNull ?: error("Missing dataBase64")
                    val install = params["install"]?.jsonPrimitive?.booleanOrNull ?: false
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    auditLog.add("FILE", "push $remotePath (${bytes.size}B)")
                    val res = registry.pushFile("local", remotePath, bytes, install)
                    json.encodeToJsonElement(res)
                }
                "pull_file" -> {
                    val remotePath = params["remotePath"]?.jsonPrimitive?.contentOrNull ?: error("Missing remotePath")
                    val bytes = registry.pullFile("local", remotePath)
                    auditLog.add("FILE", "pull $remotePath (${bytes.size}B)")
                    buildJsonObject {
                        put("remotePath", remotePath)
                        put("size", bytes.size)
                        put("dataBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    }
                }
                "keepalive_tune" -> {
                    val res = registry.tunePhantomProcessKiller()
                    auditLog.add("SYS", "keepalive_tune exit=${res.exitCode}")
                    json.encodeToJsonElement(res)
                }
                else -> error("Unknown RPC method: $method")
            }

            val resp = buildJsonObject {
                put("type", "rpc_res")
                put("id", id)
                put("ok", true)
                put("result", result)
            }
            ws.send(resp.toString())
        } catch (t: Throwable) {
            auditLog.add("ERR", "$method: ${t.message}", isError = true)
            val errResp = buildJsonObject {
                put("type", "rpc_res")
                put("id", id)
                put("ok", false)
                put("error", t.message ?: t.javaClass.simpleName)
            }
            ws.send(errResp.toString())
        }
    }
}
