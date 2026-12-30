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
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.config.GatewayConfigStore
import dev.adbgateway.config.PermissionId
import dev.adbgateway.device.NotificationsHelper
import dev.adbgateway.log.AuditLogStore
import dev.adbgateway.overlay.AiControlOverlayManager
import dev.adbgateway.shizuku.ShizukuManager
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.screens.PermissionChecker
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Shared RPC dispatcher executed by both Reverse WSS (Hub) and on-device LAN Direct (/mcp & /api/v1).
 * Supports independent capability gating across MCP and REST API surfaces with 100% shared execution core.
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
    suspend fun dispatch(
        method: String,
        params: JsonObject,
        surface: RpcSurface = RpcSurface.MCP
    ): JsonElement {
        val cfg = configStore.config.value

        // Standalone MCP surface kill switch
        if (surface == RpcSurface.MCP && !cfg.mcpServerEnabled) {
            auditLog.add("MCP", "Blocked '$method': MCP server disabled", isError = true)
            return buildJsonObject {
                put("ok", false)
                put("error", "MCP_DISABLED")
                put("message", "MCP server is currently disabled in GhostDroid settings.")
            }
        }

        // Standalone REST API surface kill switch
        if (surface == RpcSurface.REST_API && !cfg.apiServerEnabled) {
            auditLog.add("API", "Blocked '$method': REST API server disabled", isError = true)
            return buildJsonObject {
                put("ok", false)
                put("error", "API_DISABLED")
                put("message", "REST API server is currently disabled in GhostDroid settings.")
            }
        }

        // Meta-method used by Hub REST API (`GET /api/v1/devices/:device/tools`)
        if (method == "tools_list") {
            return buildJsonObject {
                put("ok", true)
                put("surface", surface.wireName)
                put("tools", listMcpToolDefinitions(surface))
            }
        }

        val activeCaps = if (surface == RpcSurface.REST_API) cfg.apiCapabilities else cfg.capabilities
        val requiredCap = activeCaps.capabilityForTool(method)
        if (requiredCap != null && !activeCaps.isEnabled(requiredCap)) {
            val tag = if (surface == RpcSurface.REST_API) "API" else "CAP"
            val surfaceName = if (surface == RpcSurface.REST_API) "REST API" else "MCP"
            auditLog.add(tag, "Blocked '$method': ${requiredCap.name} disabled on $surfaceName", isError = true)
            return buildJsonObject {
                put("ok", false)
                put("error", "CAPABILITY_DISABLED")
                put("surface", surface.wireName)
                put("capability", requiredCap.name)
                put("message", "Capability '${requiredCap.displayName}' is disabled for $surfaceName in GhostDroid settings.")
            }
        }

        if (requiredCap != null && requiredCap.requiredPermissions.isNotEmpty()) {
            val missingPerm = requiredCap.requiredPermissions.firstOrNull { perm ->
                !PermissionChecker.isGranted(context, perm, shizuku.state.value)
            }
            if (missingPerm != null) {
                val tag = if (surface == RpcSurface.REST_API) "API" else "PERM"
                val detail = when (missingPerm) {
                    PermissionId.SHIZUKU -> "Shizuku is not connected on device. Please start and authorize Shizuku in GhostDroid."
                    PermissionId.NOTIFICATION_ACCESS -> "Notification access is not granted for GhostDroid."
                    else -> "Android permission '${missingPerm.label}' is not granted for GhostDroid."
                }
                auditLog.add(tag, "Blocked '$method': missing ${missingPerm.name}", isError = true)
                return buildJsonObject {
                    put("ok", false)
                    put("error", "PERMISSION_MISSING")
                    put("permission", missingPerm.name)
                    put("capability", requiredCap.name)
                    put("message", detail)
                }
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

        if (method !in setOf("observe", "act", "type", "key", "launch")) {
            overlayManager.notifyAiAction(
                displayId = -1,
                summary = requiredCap?.displayName ?: method,
                showFeedback = true,
                capability = requiredCap
            )
        }

        return when (method) {
            "observe" -> {
                val displayId = registry.resolveDisplayId(
                    params["display"]?.jsonPrimitive?.contentOrNull,
                    params["displayId"]?.jsonPrimitive?.intOrNull
                )
                auditLog.add("ACI", "observe d=$displayId")
                if (displayId == 0) {
                    overlayManager.notifyAiAction(displayId = 0, summary = "观察屏幕", showFeedback = false, capability = CapabilityId.SCREEN_CONTROL)
                } else if (displayId > 0) {
                    overlayManager.notifyAiAction(displayId = displayId, summary = "观察虚拟屏", showFeedback = false, capability = CapabilityId.SCREEN_CONTROL)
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
                overlayManager.notifyAiAction(displayId = displayId, summary = "执行 ${req.type}", capability = CapabilityId.SCREEN_CONTROL)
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
                    confirmed = params["confirmed"]?.jsonPrimitive?.booleanOrNull ?: false,
                    returnObservation = params["returnObservation"]?.jsonPrimitive?.contentOrNull ?: "auto"
                )
                auditLog.add("ACI", "type d=$displayId (${text.length} chars)")
                overlayManager.notifyAiAction(displayId = displayId, summary = "输入文本 (${text.length}字)", capability = CapabilityId.SCREEN_CONTROL)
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
                    confirmed = params["confirmed"]?.jsonPrimitive?.booleanOrNull ?: false,
                    returnObservation = params["returnObservation"]?.jsonPrimitive?.contentOrNull ?: "auto"
                )
                auditLog.add("ACI", "key $keycode d=$displayId")
                overlayManager.notifyAiAction(displayId = displayId, summary = "按键 $keycode", capability = CapabilityId.SCREEN_CONTROL)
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
                        confirmed = params["confirmed"]?.jsonPrimitive?.booleanOrNull ?: false,
                        returnObservation = params["returnObservation"]?.jsonPrimitive?.contentOrNull ?: "auto"
                    )
                } else {
                    ActRequest(
                        type = "open_app",
                        displayId = displayId,
                        packageName = pkg ?: error("Missing packageName or uri"),
                        activity = activity,
                        settleMs = params["settleMs"]?.jsonPrimitive?.longOrNull ?: 600L,
                        confirmed = params["confirmed"]?.jsonPrimitive?.booleanOrNull ?: false,
                        returnObservation = params["returnObservation"]?.jsonPrimitive?.contentOrNull ?: "auto"
                    )
                }
                auditLog.add("ACI", "launch ${uri ?: pkg} d=$displayId")
                overlayManager.notifyAiAction(displayId = displayId, summary = "启动 ${uri ?: pkg}", capability = CapabilityId.SCREEN_CONTROL)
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
                val rawParamsEl = params["paramsJson"] ?: params["params"] ?: params["parameters"]
                val paramsJson = when (rawParamsEl) {
                    null -> null
                    is kotlinx.serialization.json.JsonPrimitive -> rawParamsEl.contentOrNull
                    else -> rawParamsEl.toString()
                }
                auditLog.add("APPFN", "call $pkg#$fnId")
                capabilitiesProvider.callAppFunction(pkg, fnId, paramsJson)
            }

            // ─── v0.7.0 Unified Notifications ACI (+ legacy notifications_read) ───
            "notifications" -> handleNotifications(params)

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

            // ─── v0.7.0 Live Sensors ACI (+ legacy sensors_read) ───
            "sensors" -> handleSensors(params)

            "sensors_read" -> {
                val sensorType = params["sensorType"]?.jsonPrimitive?.contentOrNull
                    ?: params["type"]?.jsonPrimitive?.contentOrNull
                auditLog.add("SENSOR", "read ${sensorType ?: "all"}")
                if (sensorType.isNullOrBlank()) {
                    capabilitiesProvider.sensorsRead(types = null)
                } else {
                    capabilitiesProvider.sensorsRead(types = listOf(sensorType))
                }
            }

            // ─── v0.7.0 Camera Photo & Video ACI (+ legacy camera_capture) ───
            "camera" -> handleCamera(params)

            "camera_capture" -> {
                val facing = params["facing"]?.jsonPrimitive?.contentOrNull ?: "back"
                val maxWidth = params["maxWidth"]?.jsonPrimitive?.intOrNull
                    ?: params["max_width"]?.jsonPrimitive?.intOrNull ?: 1280
                val quality = params["quality"]?.jsonPrimitive?.intOrNull ?: 80
                val flash = params["flash"]?.jsonPrimitive?.contentOrNull ?: "off"
                val savePath = params["save_path"]?.jsonPrimitive?.contentOrNull
                    ?: params["savePath"]?.jsonPrimitive?.contentOrNull
                auditLog.add("CAM", "photo facing=$facing save=${savePath != null}")
                capabilitiesProvider.cameraPhoto(
                    facing = facing,
                    maxWidth = maxWidth,
                    quality = quality,
                    flash = flash,
                    savePath = savePath
                )
            }

            // ─── v0.7.0 Audio Recorder ACI ───
            "audio" -> handleAudio(params)

            "contacts_search" -> {
                val query = params["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val limit = params["limit"]?.jsonPrimitive?.intOrNull ?: 15
                auditLog.add("CONTACT", "search '${query.take(24)}' limit=$limit")
                capabilitiesProvider.searchContacts(query = query, limit = limit)
            }

            "sms" -> handleSms(params)

            // ─── v0.7.0 Calls, Calendar & Alarm ACI ───
            "calls" -> handleCalls(params)

            "calendar" -> handleCalendar(params)

            "alarm" -> handleAlarm(params)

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

    private suspend fun handleNotifications(params: JsonObject): JsonElement {
        val action = params["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "list"
        return when (action) {
            "list" -> {
                val pkg = params["package"]?.jsonPrimitive?.contentOrNull
                    ?: params["package_filter"]?.jsonPrimitive?.contentOrNull
                val limit = params["limit"]?.jsonPrimitive?.intOrNull ?: 30
                val includeOngoing = params["include_ongoing"]?.jsonPrimitive?.booleanOrNull ?: false
                auditLog.add("NOTIF", "list pkg=${pkg ?: "*"} limit=$limit")
                capabilitiesProvider.notificationsList(pkg, limit, includeOngoing)
            }
            "wait" -> {
                val pkg = params["package"]?.jsonPrimitive?.contentOrNull
                    ?: params["package_filter"]?.jsonPrimitive?.contentOrNull
                val contains = params["contains"]?.jsonPrimitive?.contentOrNull
                    ?: params["query"]?.jsonPrimitive?.contentOrNull
                val timeoutSec = params["timeout_sec"]?.jsonPrimitive?.intOrNull ?: 30
                auditLog.add("NOTIF", "wait timeout=${timeoutSec}s pkg=${pkg ?: "*"}")
                capabilitiesProvider.notificationsWait(pkg, contains, timeoutSec)
            }
            "reply" -> {
                val key = params["key"]?.jsonPrimitive?.contentOrNull ?: error("Missing notification key")
                val text = params["text"]?.jsonPrimitive?.contentOrNull ?: error("Missing reply text")
                auditLog.add("NOTIF", "reply key=${key.take(24)}")
                capabilitiesProvider.notificationsReply(key, text)
            }
            "dismiss" -> {
                val key = params["key"]?.jsonPrimitive?.contentOrNull ?: error("Missing notification key")
                auditLog.add("NOTIF", "dismiss key=${key.take(24)}")
                capabilitiesProvider.notificationsDismiss(key)
            }
            "post" -> {
                val title = params["title"]?.jsonPrimitive?.contentOrNull ?: error("Missing title")
                val text = params["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val channelId = params["channel_id"]?.jsonPrimitive?.contentOrNull
                    ?: NotificationsHelper.DEFAULT_CHANNEL_ID
                val id = params["id"]?.jsonPrimitive?.intOrNull
                auditLog.add("NOTIF", "post '${title.take(32)}'")
                capabilitiesProvider.notificationsPost(title, text, channelId, id)
            }
            else -> buildJsonObject {
                put("ok", false)
                put("error", "INVALID_ACTION")
                put("message", "Unsupported notifications action '$action' (expected: list | wait | reply | dismiss | post).")
            }
        }
    }

    private suspend fun handleSensors(params: JsonObject): JsonElement {
        val action = params["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "read"
        return when (action) {
            "list" -> {
                auditLog.add("SENSOR", "list")
                capabilitiesProvider.sensorsList()
            }
            "read" -> {
                val typesList = runCatching {
                    params["types"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim() }?.filter { it.isNotEmpty() }
                }.getOrNull() ?: params["type"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { listOf(it) }
                val timeoutMs = params["timeout_ms"]?.jsonPrimitive?.longOrNull ?: 1500L
                auditLog.add("SENSOR", "read types=${typesList?.joinToString(",") ?: "default"}")
                capabilitiesProvider.sensorsRead(types = typesList, timeoutMs = timeoutMs)
            }
            else -> buildJsonObject {
                put("ok", false)
                put("error", "INVALID_ACTION")
                put("message", "Unsupported sensors action '$action' (expected: read | list).")
            }
        }
    }

    private suspend fun handleCamera(params: JsonObject): JsonElement {
        val action = params["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "photo"
        val facing = params["facing"]?.jsonPrimitive?.contentOrNull ?: "back"
        val savePath = params["save_path"]?.jsonPrimitive?.contentOrNull
            ?: params["savePath"]?.jsonPrimitive?.contentOrNull
        return when (action) {
            "photo" -> {
                val maxWidth = params["max_width"]?.jsonPrimitive?.intOrNull
                    ?: params["maxWidth"]?.jsonPrimitive?.intOrNull ?: 1280
                val quality = params["quality"]?.jsonPrimitive?.intOrNull ?: 80
                val flash = params["flash"]?.jsonPrimitive?.contentOrNull ?: "off"
                auditLog.add("CAM", "photo facing=$facing save=${savePath != null}")
                capabilitiesProvider.cameraPhoto(
                    facing = facing,
                    maxWidth = maxWidth,
                    quality = quality,
                    flash = flash,
                    savePath = savePath
                )
            }
            "video" -> {
                val durationSec = params["duration_sec"]?.jsonPrimitive?.intOrNull
                    ?: params["durationSec"]?.jsonPrimitive?.intOrNull ?: 5
                val quality = params["quality"]?.jsonPrimitive?.contentOrNull ?: "720p"
                val withAudio = params["with_audio"]?.jsonPrimitive?.booleanOrNull
                    ?: params["withAudio"]?.jsonPrimitive?.booleanOrNull ?: true
                auditLog.add("CAM", "video facing=$facing ${durationSec}s q=$quality audio=$withAudio")
                capabilitiesProvider.cameraVideo(
                    facing = facing,
                    durationSec = durationSec,
                    quality = quality,
                    withAudio = withAudio,
                    savePath = savePath
                )
            }
            else -> buildJsonObject {
                put("ok", false)
                put("error", "INVALID_ACTION")
                put("message", "Unsupported camera action '$action' (expected: photo | video).")
            }
        }
    }

    private suspend fun handleAudio(params: JsonObject): JsonElement {
        val action = params["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "status"
        return when (action) {
            "record" -> {
                val durationSec = params["duration_sec"]?.jsonPrimitive?.intOrNull
                    ?: params["durationSec"]?.jsonPrimitive?.intOrNull
                val savePath = params["save_path"]?.jsonPrimitive?.contentOrNull
                    ?: params["savePath"]?.jsonPrimitive?.contentOrNull
                val sampleRate = params["sample_rate"]?.jsonPrimitive?.intOrNull ?: 44100
                val bitRate = params["bit_rate"]?.jsonPrimitive?.intOrNull ?: 128000
                auditLog.add("AUDIO", "record duration=${durationSec?.toString() ?: "bg"}s")
                capabilitiesProvider.audioRecord(
                    durationSec = durationSec,
                    savePath = savePath,
                    sampleRate = sampleRate,
                    bitRate = bitRate
                )
            }
            "stop" -> {
                auditLog.add("AUDIO", "stop")
                capabilitiesProvider.audioStop()
            }
            "status" -> {
                capabilitiesProvider.audioStatus()
            }
            else -> buildJsonObject {
                put("ok", false)
                put("error", "INVALID_ACTION")
                put("message", "Unsupported audio action '$action' (expected: record | stop | status).")
            }
        }
    }

    private suspend fun handleSms(params: JsonObject): JsonElement {
        val action = params["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            ?: error("Missing action (expected 'list', 'wait', or 'send')")
        return when (action) {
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

    private fun handleCalls(params: JsonObject): JsonElement {
        val action = params["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "list"
        return when (action) {
            "list" -> {
                val limit = params["limit"]?.jsonPrimitive?.intOrNull ?: 20
                val type = params["type"]?.jsonPrimitive?.contentOrNull
                val query = params["query"]?.jsonPrimitive?.contentOrNull
                auditLog.add("CALL", "list limit=$limit type=${type ?: "*"}")
                capabilitiesProvider.callsList(limit = limit, type = type, query = query)
            }
            "dial" -> {
                val number = params["number"]?.jsonPrimitive?.contentOrNull
                    ?: params["phone"]?.jsonPrimitive?.contentOrNull
                    ?: error("Missing number")
                val placeCall = params["place_call"]?.jsonPrimitive?.booleanOrNull
                    ?: params["placeCall"]?.jsonPrimitive?.booleanOrNull ?: false
                auditLog.add("CALL", "dial ${number.take(16)} placeCall=$placeCall")
                capabilitiesProvider.callsDial(number = number, placeCall = placeCall)
            }
            else -> buildJsonObject {
                put("ok", false)
                put("error", "INVALID_ACTION")
                put("message", "Unsupported calls action '$action' (expected: list | dial).")
            }
        }
    }

    private fun handleCalendar(params: JsonObject): JsonElement {
        val action = params["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "list_events"
        return when (action) {
            "list_calendars" -> {
                auditLog.add("CAL", "list_calendars")
                capabilitiesProvider.calendarListCalendars()
            }
            "list_events" -> {
                val startMs = params["start_ms"]?.jsonPrimitive?.longOrNull
                val endMs = params["end_ms"]?.jsonPrimitive?.longOrNull
                val daysAhead = params["days_ahead"]?.jsonPrimitive?.intOrNull ?: 7
                val calendarId = params["calendar_id"]?.jsonPrimitive?.longOrNull
                val query = params["query"]?.jsonPrimitive?.contentOrNull
                val limit = params["limit"]?.jsonPrimitive?.intOrNull ?: 50
                auditLog.add("CAL", "list_events days=$daysAhead limit=$limit")
                capabilitiesProvider.calendarListEvents(startMs, endMs, daysAhead, calendarId, query, limit)
            }
            "create_event" -> {
                val title = params["title"]?.jsonPrimitive?.contentOrNull ?: error("Missing title")
                val startMs = params["start_ms"]?.jsonPrimitive?.longOrNull ?: error("Missing start_ms")
                val endMs = params["end_ms"]?.jsonPrimitive?.longOrNull
                val description = params["description"]?.jsonPrimitive?.contentOrNull
                val location = params["location"]?.jsonPrimitive?.contentOrNull
                val calendarId = params["calendar_id"]?.jsonPrimitive?.longOrNull
                val allDay = params["all_day"]?.jsonPrimitive?.booleanOrNull ?: false
                val timezone = params["timezone"]?.jsonPrimitive?.contentOrNull
                auditLog.add("CAL", "create_event '${title.take(32)}'")
                capabilitiesProvider.calendarCreateEvent(title, startMs, endMs, description, location, calendarId, allDay, timezone)
            }
            "delete_event" -> {
                val eventId = params["event_id"]?.jsonPrimitive?.longOrNull ?: error("Missing event_id")
                auditLog.add("CAL", "delete_event id=$eventId")
                capabilitiesProvider.calendarDeleteEvent(eventId)
            }
            else -> buildJsonObject {
                put("ok", false)
                put("error", "INVALID_ACTION")
                put("message", "Unsupported calendar action '$action' (expected: list_calendars | list_events | create_event | delete_event).")
            }
        }
    }

    private fun handleAlarm(params: JsonObject): JsonElement {
        val action = params["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "next_alarm"
        return when (action) {
            "set_alarm" -> {
                val hour = params["hour"]?.jsonPrimitive?.intOrNull ?: error("Missing hour (0-23)")
                val minute = params["minute"]?.jsonPrimitive?.intOrNull ?: error("Missing minute (0-59)")
                val message = params["message"]?.jsonPrimitive?.contentOrNull
                val days = runCatching {
                    params["days"]?.jsonArray?.mapNotNull { it.jsonPrimitive.intOrNull }
                }.getOrNull()
                val skipUi = params["skip_ui"]?.jsonPrimitive?.booleanOrNull ?: true
                auditLog.add("ALARM", "set_alarm %02d:%02d".format(hour, minute))
                capabilitiesProvider.alarmSetAlarm(hour, minute, message, days, skipUi)
            }
            "set_timer" -> {
                val seconds = params["seconds"]?.jsonPrimitive?.intOrNull ?: error("Missing seconds")
                val message = params["message"]?.jsonPrimitive?.contentOrNull
                val skipUi = params["skip_ui"]?.jsonPrimitive?.booleanOrNull ?: true
                auditLog.add("ALARM", "set_timer ${seconds}s")
                capabilitiesProvider.alarmSetTimer(seconds, message, skipUi)
            }
            "next_alarm" -> {
                capabilitiesProvider.alarmNextAlarm()
            }
            "show_alarms" -> {
                auditLog.add("ALARM", "show_alarms")
                capabilitiesProvider.alarmShowAlarms()
            }
            else -> buildJsonObject {
                put("ok", false)
                put("error", "INVALID_ACTION")
                put("message", "Unsupported alarm action '$action' (expected: set_alarm | set_timer | next_alarm | show_alarms).")
            }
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
                runCatching { dev.adbgateway.AdbGatewayApp.instance.virtualDisplayPipManager.dismissIfShowing(dId) }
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
            put("apiServerEnabled", cfg.apiServerEnabled)
            put("activeVirtualDisplayId", registry.activeVirtualDisplayId.value)
            put("virtualDisplays", json.encodeToJsonElement(displays))
        }
    }

    fun listMcpToolDefinitions(surface: RpcSurface = RpcSurface.MCP): JsonArray {
        val cfg = configStore.config.value
        val caps = if (surface == RpcSurface.REST_API) cfg.apiCapabilities else cfg.capabilities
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
            toolDef("act", "Perform a UI action or batched sequence (tap, tap_id, long_press, swipe, text, type_into, keyevent, open_app, open_uri, wait_for_element, scroll_to_text, sleep, batch). Returns post-action snapshotId, uiDiff, nodes, and optional/auto screenshot.") {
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
                putJsonObject("returnObservation") { put("type", "string"); put("description", "auto (default: tree+diff, auto screenshot if sparse/stuck) | tree | full | none") }
                putJsonObject("settleMs") { put("type", "integer") }
                putJsonObject("steps") { put("type", "array"); put("description", "For type='batch': up to 12 sequential action objects") }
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
                "Zero-Base64 streaming HTTP file plane & filesystem ops (download, upload, list, stat, delete).",
                required = listOf("action", "path")
            ) {
                putJsonObject("action") {
                    put("type", "string")
                    put("description", "download | upload | list | stat | delete")
                    putJsonArray("enum") { add("download"); add("upload"); add("list"); add("stat"); add("delete") }
                }
                putJsonObject("path") { put("type", "string"); put("description", "Device file or directory path") }
                putJsonObject("url") { put("type", "string"); put("description", "HTTP/HTTPS URL for download/upload") }
                putJsonObject("method") { put("type", "string"); put("description", "PUT | POST (default: PUT)") }
                putJsonObject("headers") { put("type", "object"); put("description", "Optional HTTP headers map") }
                putJsonObject("limit") { put("type", "integer"); put("description", "Max entries for list (default: 100)") }
            },
            toolDef("device_info", "Get Android device metadata, Shizuku status, REST API status, and virtual displays.") {},
            toolDef("app_functions_list", "List discoverable Android 16+ AppFunctions across installed apps.") {
                putJsonObject("packageFilter") { put("type", "string") }
            },
            toolDef("app_functions_call", "Execute an Android 16+ AppFunction exposed by a third-party app.") {
                putJsonObject("packageName") { put("type", "string") }
                putJsonObject("functionId") { put("type", "string") }
                putJsonObject("paramsJson") { put("type", "string") }
            },
            toolDef(
                "notifications",
                "Full notification ACI: list active notifications, wait for incoming notifications (event-driven), quick-reply via RemoteInput, dismiss, or post a local notification.",
                required = listOf("action")
            ) {
                putJsonObject("action") {
                    put("type", "string")
                    put("description", "list | wait | reply | dismiss | post")
                    putJsonArray("enum") { add("list"); add("wait"); add("reply"); add("dismiss"); add("post") }
                }
                putJsonObject("package") { put("type", "string"); put("description", "Optional package filter (list/wait)") }
                putJsonObject("contains") { put("type", "string"); put("description", "Case-insensitive text match (wait)") }
                putJsonObject("timeout_sec") { put("type", "integer"); put("description", "Wait timeout 1-120s (default: 30)") }
                putJsonObject("limit") { put("type", "integer"); put("description", "Max notifications (default: 30)") }
                putJsonObject("include_ongoing") { put("type", "boolean") }
                putJsonObject("key") { put("type", "string"); put("description", "Notification key (reply/dismiss)") }
                putJsonObject("title") { put("type", "string"); put("description", "Notification title (post)") }
                putJsonObject("text") { put("type", "string"); put("description", "Reply message or notification body (reply/post)") }
            },
            toolDef("clipboard", "Read or write the device clipboard (get or set).") {
                putJsonObject("action") { put("type", "string"); put("description", "get | set") }
                putJsonObject("text") { put("type", "string") }
            },
            toolDef("location_get", "Get a one-shot last-known location snapshot.") {},
            toolDef(
                "sensors",
                "Read live hardware sensor values (light, accelerometer, gyroscope, pressure, proximity, magnetic, step_counter, ambient_temperature, relative_humidity, battery) or list available sensors.",
                required = listOf("action")
            ) {
                putJsonObject("action") {
                    put("type", "string")
                    put("description", "read | list")
                    putJsonArray("enum") { add("read"); add("list") }
                }
                putJsonObject("types") {
                    put("type", "array")
                    put("description", "Optional list of sensor types to read (defaults to common available sensors + battery)")
                    putJsonObject("items") { put("type", "string") }
                }
                putJsonObject("timeout_ms") { put("type", "integer"); put("description", "Sampling timeout 200-5000ms (default: 1500)") }
            },
            toolDef(
                "camera",
                "Capture a photo (inline JPEG preview or zero-Base64 save_path to disk) or record an MP4 video to disk.",
                required = listOf("action")
            ) {
                putJsonObject("action") {
                    put("type", "string")
                    put("description", "photo | video")
                    putJsonArray("enum") { add("photo"); add("video") }
                }
                putJsonObject("facing") { put("type", "string"); put("description", "back | front (default: back)") }
                putJsonObject("save_path") { put("type", "string"); put("description", "Optional file path on device (zero-Base64; default auto-generated for video)") }
                putJsonObject("max_width") { put("type", "integer"); put("description", "Max preview width px for photo (default: 1280)") }
                putJsonObject("quality") { put("type", "string"); put("description", "Photo JPEG quality (25-95) or video preset (480p|720p|1080p)") }
                putJsonObject("flash") { put("type", "string"); put("description", "off | auto | on | torch (photo)") }
                putJsonObject("duration_sec") { put("type", "integer"); put("description", "Video duration 1-60s (default: 5)") }
                putJsonObject("with_audio") { put("type", "boolean"); put("description", "Include microphone audio in video (default: true)") }
            },
            toolDef(
                "audio",
                "Record M4A AAC audio to disk (fixed-duration 1-300s or background start/stop with 300s safety cap).",
                required = listOf("action")
            ) {
                putJsonObject("action") {
                    put("type", "string")
                    put("description", "record | stop | status")
                    putJsonArray("enum") { add("record"); add("stop"); add("status") }
                }
                putJsonObject("duration_sec") { put("type", "integer"); put("description", "Fixed duration 1-300s; omit to start background recording until stop") }
                putJsonObject("save_path") { put("type", "string"); put("description", "Optional output .m4a file path on device") }
                putJsonObject("sample_rate") { put("type", "integer"); put("description", "Default 44100") }
                putJsonObject("bit_rate") { put("type", "integer"); put("description", "Default 128000") }
            },
            toolDef("contacts_search", "Search device contacts (read-only) by name or phone number.") {
                putJsonObject("query") { put("type", "string") }
                putJsonObject("limit") { put("type", "integer") }
            },
            toolDef(
                "sms",
                "Full-loop SMS tool: list inbox/sent messages, block until a matching incoming SMS/OTP arrives (with automatic code extraction), or send an SMS.",
                required = listOf("action")
            ) {
                putJsonObject("action") {
                    put("type", "string")
                    put("description", "list | wait | send")
                    putJsonArray("enum") { add("list"); add("wait"); add("send") }
                }
                putJsonObject("phone") { put("type", "string") }
                putJsonObject("body") { put("type", "string") }
                putJsonObject("limit") { put("type", "integer") }
                putJsonObject("box") { put("type", "string"); put("description", "inbox | sent | all") }
                putJsonObject("sender") { put("type", "string") }
                putJsonObject("query") { put("type", "string") }
                putJsonObject("timeout_sec") { put("type", "integer") }
                putJsonObject("since_ms") { put("type", "integer") }
            },
            toolDef(
                "calls",
                "Read recent call logs or open dialer / place a phone call.",
                required = listOf("action")
            ) {
                putJsonObject("action") {
                    put("type", "string")
                    put("description", "list | dial")
                    putJsonArray("enum") { add("list"); add("dial") }
                }
                putJsonObject("limit") { put("type", "integer") }
                putJsonObject("type") { put("type", "string"); put("description", "incoming | outgoing | missed | rejected | voicemail | blocked") }
                putJsonObject("query") { put("type", "string") }
                putJsonObject("number") { put("type", "string"); put("description", "Phone number (for dial)") }
                putJsonObject("place_call") { put("type", "boolean"); put("description", "false opens dialer; true places call directly (requires CALL_PHONE)") }
            },
            toolDef(
                "calendar",
                "Read local calendars, list recurring-expanded events, create events, or delete events.",
                required = listOf("action")
            ) {
                putJsonObject("action") {
                    put("type", "string")
                    put("description", "list_calendars | list_events | create_event | delete_event")
                    putJsonArray("enum") { add("list_calendars"); add("list_events"); add("create_event"); add("delete_event") }
                }
                putJsonObject("start_ms") { put("type", "integer") }
                putJsonObject("end_ms") { put("type", "integer") }
                putJsonObject("days_ahead") { put("type", "integer"); put("description", "Default 7") }
                putJsonObject("calendar_id") { put("type", "integer") }
                putJsonObject("query") { put("type", "string") }
                putJsonObject("limit") { put("type", "integer") }
                putJsonObject("title") { put("type", "string") }
                putJsonObject("description") { put("type", "string") }
                putJsonObject("location") { put("type", "string") }
                putJsonObject("all_day") { put("type", "boolean") }
                putJsonObject("timezone") { put("type", "string") }
                putJsonObject("event_id") { put("type", "integer") }
            },
            toolDef(
                "alarm",
                "Set alarms or countdown timers via AlarmClock intents, inspect next scheduled alarm, or open alarms UI.",
                required = listOf("action")
            ) {
                putJsonObject("action") {
                    put("type", "string")
                    put("description", "set_alarm | set_timer | next_alarm | show_alarms")
                    putJsonArray("enum") { add("set_alarm"); add("set_timer"); add("next_alarm"); add("show_alarms") }
                }
                putJsonObject("hour") { put("type", "integer"); put("description", "0-23 (set_alarm)") }
                putJsonObject("minute") { put("type", "integer"); put("description", "0-59 (set_alarm)") }
                putJsonObject("seconds") { put("type", "integer"); put("description", "1-86400 (set_timer)") }
                putJsonObject("message") { put("type", "string") }
                putJsonObject("days") {
                    put("type", "array")
                    put("description", "Optional Calendar.SUNDAY(1)..SATURDAY(7) repeat days")
                    putJsonObject("items") { put("type", "integer") }
                }
                putJsonObject("skip_ui") { put("type", "boolean"); put("description", "Default true") }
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
