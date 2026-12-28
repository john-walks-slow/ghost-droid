package dev.adbgateway.capabilities

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.provider.ContactsContract
import dev.adbgateway.device.AlarmHelper
import dev.adbgateway.device.CalendarHelper
import dev.adbgateway.device.CallsHelper
import dev.adbgateway.device.NotificationsHelper
import dev.adbgateway.shizuku.ShellExecResult
import dev.adbgateway.shizuku.ShizukuManager
import dev.adbgateway.shizuku.ShizukuState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.json.JSONObject

/**
 * Shared capability provider executed by both MCP and REST API surfaces via Shizuku (UID 2000)
 * and native Android system services.
 */
class CapabilitiesProvider(
    private val context: Context,
    private val shizuku: ShizukuManager
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val smsHelper by lazy { SmsHelper(context) }
    private val sensorsHelper by lazy { SensorsHelper(context) }
    private val notificationsHelper by lazy {
        NotificationsHelper(context) { cmd -> execShell(cmd, timeoutMs = 15_000L)?.stdout }
    }
    private val callsHelper by lazy { CallsHelper(context) }
    private val calendarHelper by lazy { CalendarHelper(context) }
    private val alarmHelper by lazy { AlarmHelper(context) }

    private fun orgJsonToKotlinx(obj: JSONObject): JsonObject =
        json.parseToJsonElement(obj.toString()).jsonObject

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"

    private suspend fun execShell(command: String, timeoutMs: Long = 15_000L): ShellExecResult? =
        withContext(Dispatchers.IO) {
            val svc = shizuku.shellService ?: return@withContext null
            runCatching {
                val raw = svc.exec(command, timeoutMs)
                json.decodeFromString<ShellExecResult>(raw)
            }.getOrNull()
        }

    private fun builtinDemoEntry(): JsonObject = buildJsonObject {
        put("package_name", BUILTIN_DEMO_PACKAGE)
        put("function_id", BUILTIN_DEMO_FUNCTION_ID)
        put("description", "GhostDroid built-in self-test returning device model, Android SDK, Shizuku status, and echoed params.")
        put("schema_summary", "{ \"echo\"?: string, \"note\"?: string }")
        put("is_builtin_demo", true)
    }

    private fun parseAppFunctions(raw: String, includeBuiltin: Boolean): JsonArray {
        val entries = mutableListOf<JsonObject>()
        if (includeBuiltin) {
            entries.add(builtinDemoEntry())
        }
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            val parsedJson = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
            if (parsedJson != null) {
                for ((pkgName, pkgEntriesEl) in parsedJson) {
                    val arr = runCatching { pkgEntriesEl.jsonArray }.getOrNull() ?: continue
                    for (entryEl in arr) {
                        val wrapperObj = runCatching { entryEl.jsonObject }.getOrNull() ?: continue
                        for ((metaKey, metaValEl) in wrapperObj) {
                            val metaObj = runCatching { metaValEl.jsonObject }.getOrNull()
                            val fnId = metaObj?.get("id")?.let { runCatching { it.jsonArray.firstOrNull()?.jsonPrimitive?.contentOrNull }.getOrNull() }
                                ?: metaObj?.get("schemaName")?.let { runCatching { it.jsonArray.firstOrNull()?.jsonPrimitive?.contentOrNull }.getOrNull() }
                                ?: metaKey
                            val category = metaObj?.get("schemaCategory")?.let { runCatching { it.jsonArray.firstOrNull()?.jsonPrimitive?.contentOrNull }.getOrNull() }.orEmpty()
                            val svcName = metaObj?.get("serviceName")?.let { runCatching { it.jsonArray.firstOrNull()?.jsonPrimitive?.contentOrNull }.getOrNull() }.orEmpty()
                            val desc = listOf(category, svcName).filter { it.isNotBlank() }.joinToString(" · ")
                            val paramsSummary = metaObj?.get("parameters")?.toString()?.take(240).orEmpty()
                            entries.add(buildJsonObject {
                                put("package_name", pkgName)
                                put("function_id", fnId)
                                put("description", desc)
                                put("schema_summary", paramsSummary)
                                put("is_builtin_demo", false)
                            })
                        }
                    }
                }
                return buildJsonArray {
                    for (item in entries) add(item)
                }
            } else {
                // Handle truncated JSON from large Android 16/17 AppFunctions dumps cleanly
                val unescaped = trimmed.replace("\\/", "/").replace("\\\\#", "#").replace("\\#", "#")
                val appFnPathRe = Regex("""apps-db/app_functions/([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.$#]+)""")
                val seen = HashSet<String>()
                for (m in appFnPathRe.findAll(unescaped)) {
                    val pkgName = m.groupValues[1].trim()
                    val fnId = m.groupValues[2].trim()
                    val key = "$pkgName#$fnId"
                    if (pkgName.isNotEmpty() && fnId.isNotEmpty() && seen.add(key)) {
                        entries.add(buildJsonObject {
                            put("package_name", pkgName)
                            put("function_id", fnId)
                            put("description", "")
                            put("schema_summary", "")
                            put("is_builtin_demo", false)
                        })
                    }
                }
                // Never fall through JSON into legacy line parser
                return buildJsonArray {
                    for (item in entries) add(item)
                }
            }
        }
        if (trimmed.isNotEmpty()) {
            var currentPkg: String? = null
            var currentFn: String? = null
            var currentDesc: String? = null
            var currentSchema: String? = null

            fun flushCurrent() {
                val p = currentPkg?.trim().orEmpty()
                val f = currentFn?.trim().orEmpty()
                if (p.isNotEmpty() && f.isNotEmpty()) {
                    entries.add(buildJsonObject {
                        put("package_name", p)
                        put("function_id", f)
                        put("description", currentDesc?.trim().orEmpty())
                        put("schema_summary", currentSchema?.trim().orEmpty())
                        put("is_builtin_demo", false)
                    })
                }
                currentFn = null
                currentDesc = null
                currentSchema = null
            }

            for (rawLine in trimmed.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                when {
                    line.startsWith("Package:", ignoreCase = true) || line.startsWith("package=", ignoreCase = true) -> {
                        flushCurrent()
                        currentPkg = line.substringAfter(':').substringAfter('=').trim()
                    }
                    line.contains("#") && !line.contains(" ") -> {
                        flushCurrent()
                        val parts = line.split("#", limit = 2)
                        currentPkg = parts[0].trim()
                        currentFn = parts[1].trim()
                    }
                    line.startsWith("functionId", ignoreCase = true) || line.startsWith("Function:", ignoreCase = true) -> {
                        if (currentFn != null) flushCurrent()
                        currentFn = line.substringAfter(':').substringAfter('=').trim()
                    }
                    line.startsWith("description", ignoreCase = true) -> {
                        currentDesc = line.substringAfter(':').substringAfter('=').trim()
                    }
                    line.startsWith("schema", ignoreCase = true) || line.startsWith("parameters", ignoreCase = true) -> {
                        currentSchema = line.substringAfter(':').substringAfter('=').trim()
                    }
                    currentPkg != null && currentFn == null && line.contains("/") -> {
                        val parts = line.split("/", limit = 2)
                        currentPkg = parts[0].trim()
                        currentFn = parts[1].trim()
                    }
                }
            }
            flushCurrent()
        }
        return buildJsonArray {
            for (item in entries) add(item)
        }
    }

    suspend fun listAppFunctions(packageFilter: String? = null): JsonObject {
        val filter = packageFilter?.trim()?.takeIf { it.isNotEmpty() }
        val includeBuiltin = filter == null || BUILTIN_DEMO_PACKAGE.contains(filter, ignoreCase = true)
        if (Build.VERSION.SDK_INT < 36) {
            val funcs = buildJsonArray {
                if (includeBuiltin) add(builtinDemoEntry())
            }
            return buildJsonObject {
                put("ok", true)
                put("available", false)
                put("raw", "")
                put("package_filter", filter)
                put("functions", funcs)
                put("count", funcs.size)
                put("exit_note", "AppFunctions requires Android 16 (API 36+); current device is API ${Build.VERSION.SDK_INT}. Built-in diagnostic demo entry included.")
            }
        }
        val cmd = if (filter != null) {
            "cmd app_function list-app-functions --user 0 --package ${shellQuote(filter)}"
        } else {
            "cmd app_function list-app-functions --user 0"
        }
        val res = execShell(cmd, timeoutMs = 5_000L)
        if (res == null) {
            val funcs = buildJsonArray {
                if (includeBuiltin) add(builtinDemoEntry())
            }
            return buildJsonObject {
                put("ok", true)
                put("available", false)
                put("raw", "")
                put("package_filter", filter)
                put("functions", funcs)
                put("count", funcs.size)
                put("exit_note", "Shizuku shell service is not connected. Built-in diagnostic demo entry included.")
            }
        }
        val combinedErr = res.stderr.trim()
        val serviceMissing = combinedErr.contains("Can't find service", ignoreCase = true) ||
            combinedErr.contains("Unknown command", ignoreCase = true)
        val rawOut = res.stdout.take(MAX_RAW_OUTPUT_CHARS)
        val funcs = parseAppFunctions(rawOut, includeBuiltin)
        return buildJsonObject {
            put("ok", (res.exitCode == 0 && !serviceMissing) || includeBuiltin)
            put("available", !serviceMissing)
            put("raw", rawOut)
            put("package_filter", filter)
            put("functions", funcs)
            put("count", funcs.size)
            put(
                "exit_note",
                when {
                    serviceMissing -> combinedErr.ifBlank { "app_function system service is unavailable on this build." }
                    res.exitCode != 0 -> combinedErr.ifBlank { "Command exited with code ${res.exitCode}." }
                    else -> "ok"
                }
            )
        }
    }

    suspend fun callAppFunction(
        packageName: String,
        functionId: String,
        paramsJson: String? = null
    ): JsonObject {
        val pkg = packageName.trim()
        val fn = functionId.trim()
        if (pkg.isEmpty() || fn.isEmpty()) {
            return buildJsonObject {
                put("ok", false)
                put("stdout", "")
                put("stderr", "Both packageName and functionId are required.")
            }
        }
        val cleanParams = paramsJson?.trim()?.takeIf { it.isNotEmpty() }
        if (pkg == BUILTIN_DEMO_PACKAGE && fn == BUILTIN_DEMO_FUNCTION_ID) {
            val payload = buildJsonObject {
                put("status", "ok")
                put("function", "$BUILTIN_DEMO_PACKAGE/$BUILTIN_DEMO_FUNCTION_ID")
                put("model", Build.MODEL ?: "unknown")
                put("manufacturer", Build.MANUFACTURER ?: "unknown")
                put("androidRelease", Build.VERSION.RELEASE ?: "unknown")
                put("sdkInt", Build.VERSION.SDK_INT)
                put("shizukuConnected", shizuku.state.value == ShizukuState.CONNECTED)
                put("paramsEcho", cleanParams ?: "")
            }
            return buildJsonObject {
                put("ok", true)
                put("is_builtin_demo", true)
                put("stdout", payload.toString())
                put("stderr", "")
                put("model", Build.MODEL ?: "unknown")
                put("sdkInt", Build.VERSION.SDK_INT)
                put("shizukuConnected", shizuku.state.value == ShizukuState.CONNECTED)
                put("paramsEcho", cleanParams ?: "")
            }
        }
        if (Build.VERSION.SDK_INT < 36) {
            return buildJsonObject {
                put("ok", false)
                put("stdout", "")
                put("stderr", "AppFunctions requires Android 16 (API 36+); current device is API ${Build.VERSION.SDK_INT}.")
            }
        }
        val sb = StringBuilder()
        sb.append("cmd app_function execute-app-function")
        sb.append(" --package ").append(shellQuote(pkg))
        sb.append(" --function ").append(shellQuote(fn))
        if (cleanParams != null) {
            sb.append(" --parameters ").append(shellQuote(cleanParams))
        }
        val res = execShell(sb.toString())
            ?: return buildJsonObject {
                put("ok", false)
                put("stdout", "")
                put("stderr", "Shizuku shell service is not connected.")
            }
        return buildJsonObject {
            put("ok", res.exitCode == 0)
            put("stdout", res.stdout.take(MAX_RAW_OUTPUT_CHARS))
            put("stderr", res.stderr.take(MAX_RAW_OUTPUT_CHARS))
        }
    }

    // ─── Notifications (v0.7.0 unified ACI + legacy alias) ───────────────

    suspend fun notificationsList(
        packageFilter: String? = null,
        limit: Int = 30,
        includeOngoing: Boolean = false
    ): JsonObject = orgJsonToKotlinx(
        notificationsHelper.list(packageFilter = packageFilter, limit = limit, includeOngoing = includeOngoing)
    )

    suspend fun notificationsWait(
        packageFilter: String? = null,
        contains: String? = null,
        timeoutSec: Int = 30
    ): JsonObject = orgJsonToKotlinx(
        notificationsHelper.wait(packageFilter = packageFilter, contains = contains, timeoutSec = timeoutSec)
    )

    fun notificationsReply(key: String, text: String): JsonObject =
        orgJsonToKotlinx(notificationsHelper.reply(key = key, text = text))

    fun notificationsDismiss(key: String): JsonObject =
        orgJsonToKotlinx(notificationsHelper.dismiss(key = key))

    fun notificationsPost(
        title: String,
        text: String,
        channelId: String = NotificationsHelper.DEFAULT_CHANNEL_ID,
        id: Int? = null
    ): JsonObject = orgJsonToKotlinx(
        notificationsHelper.post(title = title, text = text, channelId = channelId, id = id)
    )

    suspend fun readNotifications(limit: Int = 15): JsonObject =
        notificationsList(packageFilter = null, limit = limit, includeOngoing = false)

    // ─── Clipboard ───────────────────────────────────────────────────────

    suspend fun handleClipboard(action: String, text: String? = null): JsonObject {
        val normalized = action.trim().lowercase()
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        return when (normalized) {
            "get" -> {
                val shizukuText = withContext(Dispatchers.IO) {
                    runCatching { shizuku.shellService?.getClipboardText() }.getOrNull()
                }
                if (shizukuText != null) {
                    buildJsonObject {
                        put("ok", true)
                        put("action", "get")
                        put("text", shizukuText)
                        put("source", "shizuku_clipboard")
                    }
                } else {
                    val clipText = withContext(Dispatchers.Main) {
                        runCatching {
                            cm?.primaryClip?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        }.getOrDefault("")
                    }
                    buildJsonObject {
                        put("ok", true)
                        put("action", "get")
                        put("text", clipText)
                        put("source", "clipboard_manager")
                    }
                }
            }

            "set" -> {
                val value = text ?: return buildJsonObject {
                    put("ok", false)
                    put("action", "set")
                    put("error", "Missing 'text' parameter for clipboard set.")
                }
                val shizukuSet = withContext(Dispatchers.IO) {
                    runCatching { shizuku.shellService?.setClipboardText(value) == true }.getOrDefault(false)
                }
                if (shizukuSet) {
                    buildJsonObject {
                        put("ok", true)
                        put("action", "set")
                        put("text", value)
                        put("source", "shizuku_clipboard")
                    }
                } else {
                    val success = withContext(Dispatchers.Main) {
                        runCatching {
                            cm?.setPrimaryClip(ClipData.newPlainText("GhostDroid", value))
                            cm != null
                        }.getOrDefault(false)
                    }
                    buildJsonObject {
                        put("ok", success)
                        put("action", "set")
                        put("text", value)
                        put("source", "clipboard_manager")
                    }
                }
            }

            else -> buildJsonObject {
                put("ok", false)
                put("action", normalized)
                put("error", "Unsupported clipboard action (expected 'get' or 'set').")
            }
        }
    }

    // ─── Location & Live Sensors ─────────────────────────────────────────

    suspend fun getLocationSnapshot(): JsonObject {
        val hasCoarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasFine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        if (hasCoarse || hasFine) {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val best: Location? = runCatching {
                val ordered = LinkedHashSet<String>().apply {
                    add("fused")
                    add(LocationManager.NETWORK_PROVIDER)
                    add(LocationManager.GPS_PROVIDER)
                    add(LocationManager.PASSIVE_PROVIDER)
                    addAll(lm?.getProviders(false).orEmpty())
                }
                ordered.mapNotNull { provider ->
                    runCatching { lm?.getLastKnownLocation(provider) }.getOrNull()
                }.maxByOrNull { it.time }
            }.getOrNull()

            if (best != null) {
                return buildJsonObject {
                    put("ok", true)
                    put("source", "location_manager")
                    put("latitude", best.latitude)
                    put("longitude", best.longitude)
                    put("accuracy_m", best.accuracy.toDouble())
                    put("provider", best.provider ?: "unknown")
                }
            }
        }

        val res = execShell("dumpsys location | grep -F -m 5 'last location=Location['", timeoutMs = 4_000L)
        if (res != null && res.exitCode == 0) {
            val locMatch = DUMPSYS_LOCATION_REGEX.find(res.stdout)
            if (locMatch != null) {
                val provider = locMatch.groupValues[1]
                val lat = locMatch.groupValues[2].toDoubleOrNull()
                val lon = locMatch.groupValues[3].toDoubleOrNull()
                val acc = DUMPSYS_ACC_REGEX.find(locMatch.value)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                if (lat != null && lon != null) {
                    return buildJsonObject {
                        put("ok", true)
                        put("source", "dumpsys_location")
                        put("latitude", lat)
                        put("longitude", lon)
                        if (acc != null) put("accuracy_m", acc)
                        put("provider", provider)
                    }
                }
            }
        }

        return buildJsonObject {
            put("ok", false)
            put("error", if (!hasCoarse && !hasFine) "LOCATION_PERMISSION_DENIED" else "LOCATION_UNAVAILABLE")
            put(
                "message",
                if (!hasCoarse && !hasFine) {
                    "Grant ACCESS_COARSE_LOCATION permission in GhostDroid settings or ensure Shizuku shell is connected."
                } else {
                    "No last-known location is available on the device."
                }
            )
        }
    }

    fun sensorsList(): JsonObject = sensorsHelper.listSensors()

    suspend fun sensorsRead(types: List<String>? = null, timeoutMs: Long = 1500L): JsonObject =
        sensorsHelper.readSensors(types = types, timeoutMs = timeoutMs)

    fun readSensorsSnapshot(sensorType: String? = null): JsonObject {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            ?: return buildJsonObject {
                put("ok", false)
                put("count", 0)
                put("sensors", buildJsonArray {})
                put("error", "SensorManager unavailable.")
            }

        val filter = sensorType?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()
        val allSensors = sm.getSensorList(Sensor.TYPE_ALL).orEmpty()
        val filtered = if (filter == null) {
            allSensors
        } else {
            val filterInt = filter.toIntOrNull()
            allSensors.filter { s ->
                (filterInt != null && s.type == filterInt) ||
                    s.name.lowercase().contains(filter) ||
                    (s.stringType?.lowercase()?.contains(filter) == true)
            }
        }

        return buildJsonObject {
            put("ok", true)
            put("count", filtered.size)
            put("sensors", buildJsonArray {
                for (s in filtered) {
                    add(buildJsonObject {
                        put("name", s.name)
                        put("type", s.type)
                        put("string_type", s.stringType ?: "")
                        put("vendor", s.vendor)
                        put("power_ma", s.power.toDouble())
                        put("max_range", s.maximumRange.toDouble())
                    })
                }
            })
        }
    }

    // ─── Camera (photo + video) & Audio Recorder ─────────────────────────

    suspend fun cameraPhoto(
        facing: String = "back",
        maxWidth: Int = 1280,
        quality: Int = 80,
        flash: String = "off",
        savePath: String? = null
    ): JsonObject = CameraCaptureHelper.capturePhoto(
        context = context,
        facing = facing,
        maxWidth = maxWidth,
        quality = quality,
        flash = flash,
        savePath = savePath
    )

    suspend fun cameraVideo(
        facing: String = "back",
        durationSec: Int = 5,
        quality: String = "720p",
        withAudio: Boolean = true,
        savePath: String? = null
    ): JsonObject = CameraCaptureHelper.captureVideo(
        context = context,
        facing = facing,
        durationSec = durationSec,
        quality = quality,
        withAudio = withAudio,
        savePath = savePath
    )

    suspend fun capturePhoto(
        facing: String = "back",
        maxWidth: Int = 1280,
        quality: Int = 75
    ): JsonObject = cameraPhoto(facing = facing, maxWidth = maxWidth, quality = quality)

    suspend fun audioRecord(
        durationSec: Int? = null,
        savePath: String? = null,
        sampleRate: Int = 44100,
        bitRate: Int = 128000
    ): JsonObject = AudioRecorderHelper.record(
        context = context,
        durationSec = durationSec,
        savePath = savePath,
        sampleRate = sampleRate,
        bitRate = bitRate
    )

    suspend fun audioStop(): JsonObject = AudioRecorderHelper.stop()

    fun audioStatus(): JsonObject = AudioRecorderHelper.status()

    // ─── Contacts, SMS & Calls ───────────────────────────────────────────

    fun searchContacts(query: String, limit: Int = 15): JsonObject {
        val hasPerm = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) {
            return buildJsonObject {
                put("ok", false)
                put("error", "CONTACTS_PERMISSION_DENIED")
                put("count", 0)
                put("contacts", buildJsonArray {})
                put("message", "Grant READ_CONTACTS permission in GhostDroid settings to search contacts.")
            }
        }
        val safeLimit = limit.coerceIn(1, 50)
        val cleanQuery = query.trim()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL
        )
        val selection = if (cleanQuery.isNotEmpty()) {
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
        } else {
            null
        }
        val selectionArgs = if (cleanQuery.isNotEmpty()) {
            arrayOf("%$cleanQuery%", "%$cleanQuery%")
        } else {
            null
        }

        val items = mutableListOf<JsonObject>()
        val seen = HashSet<String>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val phoneIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val typeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
                val labelIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
                while (cursor.moveToNext() && items.size < safeLimit) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                    val phone = if (phoneIdx >= 0) cursor.getString(phoneIdx).orEmpty().trim() else ""
                    if (phone.isEmpty()) continue
                    val dedupKey = "$name|${phone.filter { it.isDigit() || it == '+' }}"
                    if (!seen.add(dedupKey)) continue
                    val typeInt = if (typeIdx >= 0) cursor.getInt(typeIdx) else ContactsContract.CommonDataKinds.Phone.TYPE_OTHER
                    val customLabel = if (labelIdx >= 0) cursor.getString(labelIdx) else null
                    val label = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                        context.resources,
                        typeInt,
                        customLabel
                    )?.toString().orEmpty()
                    items.add(buildJsonObject {
                        put("name", name)
                        put("phone", phone)
                        put("label", label)
                    })
                }
            }
        }.onFailure { err ->
            return buildJsonObject {
                put("ok", false)
                put("error", "CONTACTS_QUERY_FAILED")
                put("count", 0)
                put("contacts", buildJsonArray {})
                put("message", err.message ?: err.javaClass.simpleName)
            }
        }

        return buildJsonObject {
            put("ok", true)
            put("count", items.size)
            put("contacts", buildJsonArray {
                for (item in items) add(item)
            })
        }
    }

    fun smsSend(phone: String, body: String): JsonObject =
        smsHelper.send(phone = phone, body = body)

    fun smsList(
        limit: Int = 10,
        sender: String? = null,
        query: String? = null,
        box: String = "inbox"
    ): JsonObject = smsHelper.list(limit = limit, sender = sender, query = query, box = box)

    suspend fun smsWait(
        timeoutSec: Int = 60,
        sender: String? = null,
        query: String? = null,
        sinceMs: Long? = null
    ): JsonObject = smsHelper.waitForSms(
        timeoutSec = timeoutSec,
        sender = sender,
        query = query,
        sinceMs = sinceMs
    )

    fun callsList(limit: Int = 20, type: String? = null, query: String? = null): JsonObject =
        orgJsonToKotlinx(callsHelper.listCalls(limit = limit, type = type, query = query))

    fun callsDial(number: String, placeCall: Boolean = false): JsonObject =
        orgJsonToKotlinx(callsHelper.dial(number = number, placeCall = placeCall))

    // ─── Calendar & Alarm ────────────────────────────────────────────────

    fun calendarListCalendars(): JsonObject =
        orgJsonToKotlinx(calendarHelper.listCalendars())

    fun calendarListEvents(
        startMs: Long? = null,
        endMs: Long? = null,
        daysAhead: Int = 7,
        calendarId: Long? = null,
        query: String? = null,
        limit: Int = 50
    ): JsonObject = orgJsonToKotlinx(
        calendarHelper.listEvents(
            startMs = startMs,
            endMs = endMs,
            daysAhead = daysAhead,
            calendarId = calendarId,
            query = query,
            limit = limit
        )
    )

    fun calendarCreateEvent(
        title: String,
        startMs: Long,
        endMs: Long? = null,
        description: String? = null,
        location: String? = null,
        calendarId: Long? = null,
        allDay: Boolean = false,
        timezone: String? = null
    ): JsonObject = orgJsonToKotlinx(
        calendarHelper.createEvent(
            title = title,
            startMs = startMs,
            endMs = endMs,
            description = description,
            location = location,
            calendarId = calendarId,
            allDay = allDay,
            timezone = timezone
        )
    )

    fun calendarDeleteEvent(eventId: Long): JsonObject =
        orgJsonToKotlinx(calendarHelper.deleteEvent(eventId = eventId))

    fun alarmSetAlarm(
        hour: Int,
        minute: Int,
        message: String? = null,
        days: List<Int>? = null,
        skipUi: Boolean = true
    ): JsonObject = orgJsonToKotlinx(
        alarmHelper.setAlarm(hour = hour, minute = minute, message = message, days = days, skipUi = skipUi)
    )

    fun alarmSetTimer(
        seconds: Int,
        message: String? = null,
        skipUi: Boolean = true
    ): JsonObject = orgJsonToKotlinx(
        alarmHelper.setTimer(seconds = seconds, message = message, skipUi = skipUi)
    )

    fun alarmNextAlarm(): JsonObject =
        orgJsonToKotlinx(alarmHelper.nextAlarm())

    fun alarmShowAlarms(): JsonObject =
        orgJsonToKotlinx(alarmHelper.showAlarms())

    companion object {
        const val BUILTIN_DEMO_PACKAGE = "dev.adbgateway"
        const val BUILTIN_DEMO_FUNCTION_ID = "ping_diagnostics"
        private const val MAX_RAW_OUTPUT_CHARS = 16_000
        private val DUMPSYS_LOCATION_REGEX = Regex("""Location\[([a-zA-Z0-9_]+)\s+(-?\d+\.\d+),(-?\d+\.\d+)[^\]]*\]""")
        private val DUMPSYS_ACC_REGEX = Regex("""(?:hAcc|acc)=(\d+(?:\.\d+)?)""")
    }
}
