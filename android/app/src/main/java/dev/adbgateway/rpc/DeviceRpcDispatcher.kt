package dev.adbgateway.rpc

import android.content.Context
import android.os.Build
import android.util.Base64
import dev.adbgateway.BuildConfig
import dev.adbgateway.aci.AciEngine
import dev.adbgateway.aci.ActRequest
import dev.adbgateway.adb.DeviceRegistry
import dev.adbgateway.capabilities.CapabilitiesProvider
import dev.adbgateway.capabilities.FileTransferHelper
import dev.adbgateway.config.GatewayConfigStore
import dev.adbgateway.log.AuditLogStore
import dev.adbgateway.overlay.AiControlOverlayManager
import dev.adbgateway.shizuku.ShizukuManager
import dev.adbgateway.shizuku.ShizukuState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Shared RPC dispatcher executed by both Reverse WSS (Hub) and on-device LAN Direct (/mcp).
 * Implements capability-gated GhostDroid ACI, system, and bridge tools plus legacy Hub v0.3 aliases.
 */
class DeviceRpcDispatcher(
    private val registry: DeviceRegistry,
    private val shizuku: ShizukuManager,
    private val configStore: GatewayConfigStore,
    private val auditLog: AuditLogStore,
    private val context: Context,
    private val capabilitiesProvider: CapabilitiesProvider = CapabilitiesProvider(context.applicationContext ?: context, shizuku),
    private val overlayManager: AiControlOverlayManager = AiControlOverlayManager(context.applicationContext ?: context, configStore)
) {
    private val aci = AciEngine(registry)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val mutatingTools = setOf("act", "type", "key", "launch")

    @Suppress("DEPRECATION")
    suspend fun dispatch(method: String, params: JsonObject): JsonElement {
        val cfg = configStore.config.value
        val requiredCap = cfg.capabilities.capabilityForTool(method)
        if (requiredCap != null && !cfg.capabilities.isEnabled(requiredCap)) {
            auditLog.add("CAP", "Blocked '$method': capability ${requiredCap.name} disabled", isError = true)
            return buildJsonObject {
                put("ok", false)
                put("error", "CAPABILITY_DISABLED")
                put("capability", requiredCap.name)
                put("message", "Capability '${requiredCap.displayName}' is currently disabled in GhostDroid settings.")
            }
        }

        if (method in mutatingTools && shizuku.humanTakeover.value) {
            auditLog.add("TAKEOVER", "Blocked '$method': human takeover active")
            return buildJsonObject {
                put("ok", false)
                put("error", "HUMAN_TAKEOVER_ACTIVE")
                put("message", "User is currently controlling the virtual display. Retry after takeover ends.")
            }
        }

        val policy = "off"

        return when (method) {
            "observe" -> {
                val displayId = registry.resolveDisplayId(
                    params["display"]?.jsonPrimitive?.contentOrNull,
                    params["displayId"]?.jsonPrimitive?.intOrNull
                )
                auditLog.add("ACI", "observe d=$displayId")
                if (displayId == 0) {
                    overlayManager.notifyAiAction(displayId = 0, summary = "观察屏幕", showFeedback = false)
                }
                val res = aci.observe(
                    deviceId = "local",
                    displayId = displayId,
                    includeScreenshot = params["includeScreenshot"]?.jsonPrimitive?.booleanOrNull ?: true,
                    annotateSom = params["annotateSom"]?.jsonPrimitive?.booleanOrNull ?: true,
                    quality = params["quality"]?.jsonPrimitive?.intOrNull ?: 70,
                    maxWidth = params["maxWidth"]?.jsonPrimitive?.intOrNull ?: 720,
                    format = params["format"]?.jsonPrimitive?.contentOrNull ?: "webp",
                    ifNoneMatch = params["ifNoneMatch"]?.jsonPrimitive?.contentOrNull
                )
                json.encodeToJsonElement(res)
            }

            "act" -> {
                val displayId = registry.resolveDisplayId(
                    params["display"]?.jsonPrimitive?.contentOrNull,
                    params["displayId"]?.jsonPrimitive?.intOrNull
                )
                val typeValue = params["type"]?.jsonPrimitive?.contentOrNull
                    ?: params["action"]?.jsonPrimitive?.contentOrNull
                    ?: error("Missing act type")
                val normalized = buildJsonObject {
                    params.forEach { (k, v) -> put(k, v) }
                    put("type", typeValue)
                    put("displayId", displayId)
                }
                val req = json.decodeFromJsonElement(ActRequest.serializer(), normalized)
                    .copy(displayId = displayId)
                auditLog.add("ACI", "act ${req.type} d=$displayId")
                overlayManager.notifyAiAction(displayId = displayId, summary = "执行 ${req.type}")
                val res = aci.act("local", req, policy)
                json.encodeToJsonElement(res)
            }

            "type" -> {
                val displayId = registry.resolveDisplayId(
                    params["display"]?.jsonPrimitive?.contentOrNull,
                    params["displayId"]?.jsonPrimitive?.intOrNull
                )
                val text = params["text"]?.jsonPrimitive?.contentOrNull ?: ""
                val elementId = params["elementId"]?.jsonPrimitive?.intOrNull
                val x = params["x"]?.jsonPrimitive?.intOrNull
                val y = params["y"]?.jsonPrimitive?.intOrNull
                val hasTarget = elementId != null || (x != null && y != null)
                val req = ActRequest(
                    type = if (hasTarget) "type_into" else "text",
                    displayId = displayId,
                    snapshotId = params["snapshotId"]?.jsonPrimitive?.contentOrNull,
                    elementId = elementId,
                    coordSpace = params["coordSpace"]?.jsonPrimitive?.contentOrNull ?: "device_px",
                    x = x,
                    y = y,
                    text = text,
                    clearFirst = params["clearFirst"]?.jsonPrimitive?.booleanOrNull ?: false,
                    submit = params["submit"]?.jsonPrimitive?.booleanOrNull ?: false,
                    settleMs = params["settleMs"]?.jsonPrimitive?.longOrNull ?: 400L,
                    confirmed = params["confirmed"]?.jsonPrimitive?.booleanOrNull ?: false
                )
                auditLog.add("ACI", "type d=$displayId (${text.length} chars)")
                overlayManager.notifyAiAction(displayId = displayId, summary = "输入文本 (${text.length}字)")
                val res = aci.act("local", req, policy)
                json.encodeToJsonElement(res)
            }

            "key" -> {
                val displayId = registry.resolveDisplayId(
                    params["display"]?.jsonPrimitive?.contentOrNull,
                    params["displayId"]?.jsonPrimitive?.intOrNull
                )
                val keycode = params["keycode"]?.jsonPrimitive?.contentOrNull
                    ?: params["key"]?.jsonPrimitive?.contentOrNull
                    ?: error("Missing keycode")
                val req = ActRequest(
                    type = "keyevent",
                    displayId = displayId,
                    keycode = keycode,
                    settleMs = params["settleMs"]?.jsonPrimitive?.longOrNull ?: 300L,
                    confirmed = params["confirmed"]?.jsonPrimitive?.booleanOrNull ?: false
                )
                auditLog.add("ACI", "key $keycode d=$displayId")
                overlayManager.notifyAiAction(displayId = displayId, summary = "按键 $keycode")
                val res = aci.act("local", req, policy)
                json.encodeToJsonElement(res)
            }

            "launch" -> {
                val displayId = registry.resolveDisplayId(
                    params["display"]?.jsonPrimitive?.contentOrNull,
                    params["displayId"]?.jsonPrimitive?.intOrNull
                )
                val uri = params["uri"]?.jsonPrimitive?.contentOrNull
                val pkg = params["packageName"]?.jsonPrimitive?.contentOrNull
                    ?: params["package"]?.jsonPrimitive?.contentOrNull
                val activity = params["activity"]?.jsonPrimitive?.contentOrNull
                val req = if (!uri.isNullOrBlank()) {
                    ActRequest(
                        type = "open_uri",
                        displayId = displayId,
                        uri = uri,
                        settleMs = params["settleMs"]?.jsonPrimitive?.longOrNull ?: 500L,
                        confirmed = params["confirmed"]?.jsonPrimitive?.booleanOrNull ?: false
                    )
                } else {
                    ActRequest(
                        type = "open_app",
                        displayId = displayId,
                        packageName = pkg ?: error("Missing packageName or uri"),
                        activity = activity,
                        settleMs = params["settleMs"]?.jsonPrimitive?.longOrNull ?: 600L,
                        confirmed = params["confirmed"]?.jsonPrimitive?.booleanOrNull ?: false
                    )
                }
                auditLog.add("ACI", "launch ${uri ?: pkg} d=$displayId")
                overlayManager.notifyAiAction(displayId = displayId, summary = "启动 ${uri ?: pkg}")
                val res = aci.act("local", req, policy)
                json.encodeToJsonElement(res)
            }

            "shell" -> {
                val cmd = params["command"]?.jsonPrimitive?.contentOrNull ?: error("Missing command")
                val timeoutMs = params["timeoutMs"]?.jsonPrimitive?.longOrNull ?: 30_000L
                val confirmed = params["confirmed"]?.jsonPrimitive?.booleanOrNull ?: false
                val guardrailMsg = aci.checkShellGuardrail(cmd, policy, confirmed)
                if (guardrailMsg != null) {
                    auditLog.add("GUARD", "Blocked shell: ${cmd.take(60)}", isError = true)
                    return buildJsonObject {
                        put("ok", false)
                        put("error", "CONFIRMATION_REQUIRED")
                        put("message", guardrailMsg)
                    }
                }
                auditLog.add("SH", cmd.take(80))
                val res = registry.shell("local", cmd, timeoutMs)
                json.encodeToJsonElement(res)
            }

            "display", "virtual_display" -> handleDisplay(params)

            "file_transfer" -> handleFileTransfer(params)

            "device_info" -> handleDeviceInfo()

            "app_functions_list" -> {
                val pkg = params["packageFilter"]?.jsonPrimitive?.contentOrNull
                    ?: params["package"]?.jsonPrimitive?.contentOrNull
                auditLog.add("APPFN", "list ${pkg ?: "*"}")
                capabilitiesProvider.listAppFunctions(pkg)
            }

            "app_functions_call" -> {
                val pkg = params["packageName"]?.jsonPrimitive?.contentOrNull
                    ?: params["package"]?.jsonPrimitive?.contentOrNull
                    ?: error("Missing packageName")
                val fnId = params["functionId"]?.jsonPrimitive?.contentOrNull
                    ?: params["function"]?.jsonPrimitive?.contentOrNull
                    ?: error("Missing functionId")
                val paramsJson = params["paramsJson"]?.jsonPrimitive?.contentOrNull
                    ?: params["parameters"]?.toString()
                auditLog.add("APPFN", "call $pkg#$fnId")
                capabilitiesProvider.callAppFunction(pkg, fnId, paramsJson)
            }

            "notifications_read" -> {
                val limit = params["limit"]?.jsonPrimitive?.intOrNull ?: 15
                auditLog.add("NOTIF", "read limit=$limit")
                capabilitiesProvider.readNotifications(limit)
            }

            "clipboard" -> {
                val action = params["action"]?.jsonPrimitive?.contentOrNull ?: "get"
                val text = params["text"]?.jsonPrimitive?.contentOrNull
                auditLog.add("CLIP", "action=$action")
                capabilitiesProvider.handleClipboard(action, text)
            }

            "location_get" -> {
                auditLog.add("LOC", "get snapshot")
                capabilitiesProvider.getLocationSnapshot()
            }

            "sensors_read" -> {
                val sensorType = params["sensorType"]?.jsonPrimitive?.contentOrNull
                    ?: params["type"]?.jsonPrimitive?.contentOrNull
                auditLog.add("SENSOR", "read ${sensorType ?: "all"}")
                capabilitiesProvider.readSensorsSnapshot(sensorType)
            }

            "camera_capture" -> {
                val facing = params["facing"]?.jsonPrimitive?.contentOrNull ?: "back"
                val maxWidth = params["maxWidth"]?.jsonPrimitive?.intOrNull ?: 1280
                val quality = params["quality"]?.jsonPrimitive?.intOrNull ?: 75
                auditLog.add("CAM", "capture facing=$facing maxW=$maxWidth q=$quality")
                capabilitiesProvider.capturePhoto(facing = facing, maxWidth = maxWidth, quality = quality)
            }

            "contacts_search" -> {
                val query = params["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val limit = params["limit"]?.jsonPrimitive?.intOrNull ?: 15
                auditLog.add("CONTACT", "search '${query.take(24)}' limit=$limit")
                capabilitiesProvider.searchContacts(query = query, limit = limit)
            }

            "sms" -> {
                val action = params["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
                    ?: error("Missing action (expected 'list', 'wait', or 'send')")
                when (action) {
                    "send" -> {
                        val phone = params["phone"]?.jsonPrimitive?.contentOrNull ?: error("Missing phone")
                        val body = params["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        auditLog.add("SMS", "send to=${phone.take(16)} (${body.length} chars)")
                        capabilitiesProvider.smsSend(phone = phone, body = body)
                    }
                    "list" -> {
                        val limit = params["limit"]?.jsonPrimitive?.intOrNull ?: 10
                        val sender = params["sender"]?.jsonPrimitive?.contentOrNull
                        val query = params["query"]?.jsonPrimitive?.contentOrNull
                        val box = params["box"]?.jsonPrimitive?.contentOrNull ?: "inbox"
                        auditLog.add("SMS", "list box=$box limit=$limit")
                        capabilitiesProvider.smsList(limit = limit, sender = sender, query = query, box = box)
                    }
                    "wait" -> {
                        val timeoutSec = params["timeout_sec"]?.jsonPrimitive?.intOrNull ?: 60
                        val sender = params["sender"]?.jsonPrimitive?.contentOrNull
                        val query = params["query"]?.jsonPrimitive?.contentOrNull
                        val sinceMs = params["since_ms"]?.jsonPrimitive?.longOrNull
                        auditLog.add("SMS", "wait timeout=${timeoutSec}s sender=${sender ?: "*"}")
                        capabilitiesProvider.smsWait(timeoutSec = timeoutSec, sender = sender, query = query, sinceMs = sinceMs)
                    }
                    else -> buildJsonObject {
                        put("ok", false)
                        put("error", "INVALID_ACTION")
                        put("message", "Unsupported sms action '$action' (expected 'list', 'wait', or 'send').")
                    }
                }
            }

            // Legacy v0.3 aliases for existing Hub compatibility
            "screenshot" -> handleScreenshot(params)
            "keepalive_tune" -> {
                val res = registry.tunePhantomProcessKiller()
                auditLog.add("SYS", "keepalive_tune exit=${res.exitCode}")
                json.encodeToJsonElement(res)
            }

            else -> error("Unknown RPC method: $method")
        }
    }

    private suspend fun handleDisplay(params: JsonObject): JsonElement {
        return when (params["action"]?.jsonPrimitive?.contentOrNull ?: "list") {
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
            else -> error("Unsupported display action")
        }
    }

    private suspend fun handleFileTransfer(params: JsonObject): JsonElement {
        val action = params["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            ?: error("Missing action (expected: download | upload | list | stat | delete)")
        val path = params["path"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: error("Missing path")
        val cfg = configStore.config.value
        val allowedRoots = cfg.allowedFileRoots

        val headers: Map<String, String> = runCatching {
            params["headers"]?.jsonObject?.entries?.mapNotNull { (k, v) ->
                val valStr = v.jsonPrimitive.contentOrNull
                if (k.isNotBlank() && valStr != null) k to valStr else null
            }?.toMap().orEmpty()
        }.getOrDefault(emptyMap())

        return withContext(Dispatchers.IO) {
            when (action) {
                "download" -> {
                    val url = params["url"]?.jsonPrimitive?.contentOrNull?.trim()
                        ?: error("Missing url for download action")
                    val res = FileTransferHelper.downloadFromUrl(
                        url = url,
                        destPath = path,
                        headers = headers,
                        allowedRoots = allowedRoots
                    )
                    val ok = res["ok"]?.jsonPrimitive?.booleanOrNull == true
                    val bytes = res["bytes"]?.jsonPrimitive?.longOrNull ?: 0L
                    auditLog.add("FILE", "download $path (${bytes}B) ok=$ok", isError = !ok)
                    res
                }
                "upload" -> {
                    val url = params["url"]?.jsonPrimitive?.contentOrNull?.trim()
                        ?: error("Missing url for upload action")
                    val method = params["method"]?.jsonPrimitive?.contentOrNull?.trim() ?: "PUT"
                    val res = FileTransferHelper.uploadToUrl(
                        srcPath = path,
                        url = url,
                        method = method,
                        headers = headers,
                        allowedRoots = allowedRoots
                    )
                    val ok = res["ok"]?.jsonPrimitive?.booleanOrNull == true
                    val bytes = res["bytes"]?.jsonPrimitive?.longOrNull ?: 0L
                    auditLog.add("FILE", "upload $path (${bytes}B) $method ok=$ok", isError = !ok)
                    res
                }
                "list" -> {
                    val limit = params["limit"]?.jsonPrimitive?.intOrNull ?: 100
                    val res = FileTransferHelper.listDir(
                        path = path,
                        allowedRoots = allowedRoots,
                        limit = limit
                    )
                    auditLog.add("FILE", "list $path")
                    res
                }
                "stat" -> {
                    val res = FileTransferHelper.statFile(
                        path = path,
                        allowedRoots = allowedRoots
                    )
                    auditLog.add("FILE", "stat $path")
                    res
                }
                "delete" -> {
                    val res = FileTransferHelper.deleteFile(
                        path = path,
                        allowedRoots = allowedRoots
                    )
                    val ok = res["ok"]?.jsonPrimitive?.booleanOrNull == true
                    auditLog.add("FILE", "delete $path ok=$ok", isError = !ok)
                    res
                }
                else -> buildJsonObject {
                    put("ok", false)
                    put("error", "INVALID_ACTION")
                    put("message", "Unsupported file_transfer action '$action' (expected: download | upload | list | stat | delete).")
                }
            }
        }
    }

    private suspend fun handleScreenshot(params: JsonObject): JsonElement {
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
        return buildJsonObject {
            put("displayId", displayId)
            put("mimeType", mime)
            put("secureSurface", secure)
            put("dataBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
    }

    private suspend fun handleDeviceInfo(): JsonElement {
        val cfg = configStore.config.value
        val displays = registry.listVirtualDisplays("local")
        return buildJsonObject {
            put("deviceName", cfg.deviceName)
            put("manufacturer", Build.MANUFACTURER ?: "unknown")
            put("model", Build.MODEL ?: "unknown")
            put("androidVersion", Build.VERSION.RELEASE ?: "unknown")
            put("sdkInt", Build.VERSION.SDK_INT)
            put("appVersion", BuildConfig.VERSION_NAME)
            put("shizukuConnected", shizuku.state.value == ShizukuState.CONNECTED)
            put("humanTakeover", shizuku.humanTakeover.value)
            put("activeVirtualDisplayId", registry.activeVirtualDisplayId.value)
            put("virtualDisplays", json.encodeToJsonElement(displays))
        }
    }

    fun listMcpToolDefinitions(): JsonArray {
        val caps = configStore.config.value.capabilities
        fun isToolExposed(toolName: String): Boolean {
            val cap = caps.capabilityForTool(toolName) ?: return true
            return caps.isEnabled(cap) && cap.isAvailableOnDevice()
        }

        val allTools = listOf(
            toolDef("observe", "Capture UI tree and optional annotated Set-of-Mark screenshot of the target display.") {
                putJsonObject("display") { put("type", "string"); put("description", "main or virtual (default: virtual)") }
                putJsonObject("displayId") { put("type", "integer") }
                putJsonObject("includeScreenshot") { put("type", "boolean") }
                putJsonObject("annotateSom") { put("type", "boolean") }
                putJsonObject("quality") { put("type", "integer") }
                putJsonObject("maxWidth") { put("type", "integer") }
                putJsonObject("format") { put("type", "string") }
                putJsonObject("ifNoneMatch") { put("type", "string") }
            },
            toolDef("act", "Perform a UI action (tap, tap_id, long_press, swipe, text, type_into, keyevent, open_app, open_uri, wait_for_element, scroll_to_text).") {
                putJsonObject("type") { put("type", "string"); put("description", "Action type") }
                putJsonObject("display") { put("type", "string") }
                putJsonObject("displayId") { put("type", "integer") }
                putJsonObject("snapshotId") { put("type", "string") }
                putJsonObject("elementId") { put("type", "integer") }
                putJsonObject("x") { put("type", "integer") }
                putJsonObject("y") { put("type", "integer") }
                putJsonObject("x1") { put("type", "integer") }
                putJsonObject("y1") { put("type", "integer") }
                putJsonObject("x2") { put("type", "integer") }
                putJsonObject("y2") { put("type", "integer") }
                putJsonObject("text") { put("type", "string") }
                putJsonObject("keycode") { put("type", "string") }
                putJsonObject("packageName") { put("type", "string") }
                putJsonObject("uri") { put("type", "string") }
                putJsonObject("confirmed") { put("type", "boolean") }
            },
            toolDef("type", "Type text (ASCII or Unicode/CJK via ADBKeyboard) into the focused or targeted element.") {
                putJsonObject("text") { put("type", "string") }
                putJsonObject("display") { put("type", "string") }
                putJsonObject("displayId") { put("type", "integer") }
                putJsonObject("elementId") { put("type", "integer") }
                putJsonObject("x") { put("type", "integer") }
                putJsonObject("y") { put("type", "integer") }
                putJsonObject("clearFirst") { put("type", "boolean") }
                putJsonObject("submit") { put("type", "boolean") }
            },
            toolDef("key", "Send an Android keyevent to the target display.") {
                putJsonObject("keycode") { put("type", "string") }
                putJsonObject("display") { put("type", "string") }
                putJsonObject("displayId") { put("type", "integer") }
            },
            toolDef("launch", "Launch an Android app by packageName or open a URI/deep link on the target display.") {
                putJsonObject("packageName") { put("type", "string") }
                putJsonObject("activity") { put("type", "string") }
                putJsonObject("uri") { put("type", "string") }
                putJsonObject("display") { put("type", "string") }
                putJsonObject("displayId") { put("type", "integer") }
            },
            toolDef("shell", "Execute a shell command via Shizuku (UID 2000).") {
                putJsonObject("command") { put("type", "string") }
                putJsonObject("timeoutMs") { put("type", "integer") }
                putJsonObject("confirmed") { put("type", "boolean") }
            },
            toolDef("display", "Manage off-screen virtual displays (create, list, destroy).") {
                putJsonObject("action") { put("type", "string"); put("description", "create | list | destroy") }
                putJsonObject("displayId") { put("type", "integer") }
                putJsonObject("name") { put("type", "string") }
                putJsonObject("width") { put("type", "integer") }
                putJsonObject("height") { put("type", "integer") }
                putJsonObject("densityDpi") { put("type", "integer") }
            },
            toolDef(
                "file_transfer",
                "Zero-Base64 streaming HTTP file plane & filesystem ops (download, upload, list, stat, delete). Never pass file bytes through MCP JSON; stream directly via HTTP URLs (Hub /blob) or LAN PUT/GET /files.",
                required = listOf("action", "path")
            ) {
                putJsonObject("action") {
                    put("type", "string")
                    put("description", "download | upload | list | stat | delete")
                    putJsonArray("enum") {
                        add("download"); add("upload"); add("list"); add("stat"); add("delete")
                    }
                }
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "Device file or directory path (must be under allowed file roots or /data/local/tmp)")
                }
                putJsonObject("url") {
                    put("type", "string")
                    put("description", "HTTP/HTTPS URL to download from (action=download) or upload to (action=upload)")
                }
                putJsonObject("method") {
                    put("type", "string")
                    put("description", "HTTP method for upload: PUT | POST (default: PUT)")
                    putJsonArray("enum") { add("PUT"); add("POST") }
                }
                putJsonObject("headers") {
                    put("type", "object")
                    put("description", "Optional HTTP headers map (string key/value pairs) for download/upload")
                }
                putJsonObject("limit") {
                    put("type", "integer")
                    put("description", "Max entries to return for list action (default: 100, max: 500)")
                }
            },
            toolDef("device_info", "Get Android device metadata, Shizuku status, human takeover state, and virtual displays.") {},
            toolDef("app_functions_list", "List discoverable Android 16+ AppFunctions across installed apps.") {
                putJsonObject("packageFilter") { put("type", "string"); put("description", "Optional package name filter") }
            },
            toolDef("app_functions_call", "Execute an Android 16+ AppFunction exposed by a third-party app.") {
                putJsonObject("packageName") { put("type", "string") }
                putJsonObject("functionId") { put("type", "string") }
                putJsonObject("paramsJson") { put("type", "string"); put("description", "Optional JSON parameters string") }
            },
            toolDef("notifications_read", "Read recent notification summaries via dumpsys notification.") {
                putJsonObject("limit") { put("type", "integer"); put("description", "Max notifications to return (default: 15, max: 50)") }
            },
            toolDef("clipboard", "Read or write the device clipboard (get or set).") {
                putJsonObject("action") { put("type", "string"); put("description", "get | set") }
                putJsonObject("text") { put("type", "string"); put("description", "Text to write when action is set") }
            },
            toolDef("location_get", "Get a one-shot last-known location snapshot.") {},
            toolDef("sensors_read", "List available hardware sensors and metadata on the device.") {
                putJsonObject("sensorType") { put("type", "string"); put("description", "Optional filter by sensor name, string type, or numeric type") }
            },
            toolDef("camera_capture", "Capture a single compressed JPEG photo on demand using Camera2.") {
                putJsonObject("facing") { put("type", "string"); put("description", "back | front (default: back)") }
                putJsonObject("maxWidth") { put("type", "integer"); put("description", "Max output width in px (default: 1280)") }
                putJsonObject("quality") { put("type", "integer"); put("description", "JPEG quality 25-95 (default: 75)") }
            },
            toolDef("contacts_search", "Search device contacts (read-only) by name or phone number.") {
                putJsonObject("query") { put("type", "string"); put("description", "Name or phone substring to search") }
                putJsonObject("limit") { put("type", "integer"); put("description", "Max contacts to return (default: 15, max: 50)") }
            },
            buildJsonObject {
                put("name", "sms")
                put("description", "Full-loop SMS tool: list inbox/sent messages, block until a matching incoming SMS/OTP arrives (with automatic code extraction), or send an SMS.")
                putJsonObject("inputSchema") {
                    put("type", "object")
                    putJsonArray("required") { add("action") }
                    putJsonObject("properties") {
                        putJsonObject("action") { put("type", "string"); put("description", "list | wait | send") }
                        putJsonObject("phone") { put("type", "string"); put("description", "Recipient phone number (for send)") }
                        putJsonObject("body") { put("type", "string"); put("description", "SMS message text (for send)") }
                        putJsonObject("limit") { put("type", "integer"); put("description", "Max messages to return (default: 10, max: 50, for list)") }
                        putJsonObject("box") { put("type", "string"); put("description", "inbox | sent | all (default: inbox, for list)") }
                        putJsonObject("sender") { put("type", "string"); put("description", "Optional sender substring filter (for list/wait)") }
                        putJsonObject("query") { put("type", "string"); put("description", "Optional body substring filter (for list/wait)") }
                        putJsonObject("timeout_sec") { put("type", "integer"); put("description", "Wait timeout in seconds (default: 60, range: 5-120, for wait)") }
                        putJsonObject("since_ms") { put("type", "integer"); put("description", "Optional epoch ms lower bound for incoming SMS (for wait)") }
                    }
                }
            }
        )

        return buildJsonArray {
            for (tool in allTools) {
                val name = tool["name"]?.jsonPrimitive?.contentOrNull ?: continue
                if (isToolExposed(name)) {
                    add(tool)
                }
            }
        }
    }

    private fun toolDef(
        name: String,
        description: String,
        required: List<String> = emptyList(),
        propsBuilder: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties", propsBuilder)
            if (required.isNotEmpty()) {
                putJsonArray("required") {
                    for (r in required) add(r)
                }
            }
        }
    }
}
