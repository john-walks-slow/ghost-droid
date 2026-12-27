package dev.adbgateway.capabilities

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.telephony.SmsManager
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
import kotlinx.serialization.json.put

/**
 * Zero-dependency capability implementations executed via Shizuku (UID 2000) and Android system services.
 */
class CapabilitiesProvider(
    private val context: Context,
    private val shizuku: ShizukuManager
) {
    private val json = Json { ignoreUnknownKeys = true }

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
            "cmd app_function list-app-functions ${shellQuote(filter)}"
        } else {
            "cmd app_function list-app-functions"
        }
        val res = execShell(cmd)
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

    suspend fun readNotifications(limit: Int = 15): JsonObject {
        val safeLimit = limit.coerceIn(1, 50)
        val res = execShell("dumpsys notification --noredact", timeoutMs = 15_000L)
            ?: return buildJsonObject {
                put("ok", false)
                put("count", 0)
                put("notifications", buildJsonArray {})
                put("error", "Shizuku shell service is not connected.")
            }
        if (res.exitCode != 0 && res.stdout.isBlank()) {
            return buildJsonObject {
                put("ok", false)
                put("count", 0)
                put("notifications", buildJsonArray {})
                put("error", res.stderr.ifBlank { "dumpsys notification failed (exit=${res.exitCode})." })
            }
        }

        val parsed = parseNotificationRecords(res.stdout, safeLimit)
        return buildJsonObject {
            put("ok", true)
            put("count", parsed.size)
            put("notifications", buildJsonArray {
                for (n in parsed) {
                    add(buildJsonObject {
                        put("package", n.packageName)
                        put("title", n.title)
                        put("text", n.text)
                        put("postTime", n.postTime)
                    })
                }
            })
        }
    }

    private data class ParsedNotification(
        val packageName: String,
        val title: String,
        val text: String,
        val postTime: String
    )

    private fun parseNotificationRecords(dump: String, limit: Int): List<ParsedNotification> {
        val records = mutableListOf<ParsedNotification>()
        val blocks = dump.split("NotificationRecord(")
        val pkgRegex = Regex("""pkg=([a-zA-Z0-9._-]+)""")
        val postTimeRegex = Regex("""(?:when|mUpdateTimeMs|mCreationTimeMs|postTime)=(\d+)""")
        val titleRegex = Regex("""android\.title=(?:String|CharSequence|SpannableString)?\s*\(?([^\n\r)]*)\)?""")
        val textRegex = Regex("""android\.text=(?:String|CharSequence|SpannableString)?\s*\(?([^\n\r)]*)\)?""")

        for (i in 1 until blocks.size) {
            if (records.size >= limit) break
            val block = blocks[i]
            val pkg = pkgRegex.find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (pkg.isEmpty()) continue
            val rawTitle = titleRegex.find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val rawText = textRegex.find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val postTime = postTimeRegex.find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (rawTitle.isEmpty() && rawText.isEmpty()) continue
            records.add(
                ParsedNotification(
                    packageName = pkg,
                    title = rawTitle.take(MAX_NOTIF_TEXT_CHARS),
                    text = rawText.take(MAX_NOTIF_TEXT_CHARS),
                    postTime = postTime
                )
            )
        }
        return records
    }

    suspend fun handleClipboard(action: String, text: String? = null): JsonObject {
        val normalized = action.trim().lowercase()
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        return when (normalized) {
            "get" -> {
                val shellRes = execShell("cmd clipboard get", timeoutMs = 5_000L)
                if (shellRes != null && shellRes.exitCode == 0 && !shellRes.stdout.contains("Unknown command", ignoreCase = true)) {
                    buildJsonObject {
                        put("ok", true)
                        put("action", "get")
                        put("text", shellRes.stdout.trimEnd('\n'))
                        put("source", "shell")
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
                }
            }

            else -> buildJsonObject {
                put("ok", false)
                put("action", normalized)
                put("error", "Unsupported clipboard action (expected 'get' or 'set').")
            }
        }
    }

    suspend fun getLocationSnapshot(): JsonObject {
        val hasCoarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasFine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        if (hasCoarse || hasFine) {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val best: Location? = runCatching {
                val providers = lm?.getProviders(false).orEmpty()
                providers.mapNotNull { provider ->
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

        // Fallback to dumpsys location via UID 2000 shell
        val res = execShell("dumpsys location", timeoutMs = 10_000L)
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

    suspend fun capturePhoto(
        facing: String = "back",
        maxWidth: Int = 1280,
        quality: Int = 75
    ): JsonObject {
        val result = CameraCaptureHelper.captureJpegBase64(context, facing, maxWidth, quality)
        return result.fold(
            onSuccess = { cap ->
                buildJsonObject {
                    put("ok", true)
                    put("imageBase64", cap.base64Jpeg)
                    put("mimeType", "image/jpeg")
                    put("width", cap.width)
                    put("height", cap.height)
                    put("facing", cap.facing)
                    put("bytes", cap.bytes)
                }
            },
            onFailure = { err ->
                val msg = err.message ?: err.javaClass.simpleName
                val errCode = if (err is SecurityException || msg == "CAMERA_PERMISSION_DENIED") {
                    "CAMERA_PERMISSION_DENIED"
                } else {
                    "CAMERA_CAPTURE_FAILED"
                }
                buildJsonObject {
                    put("ok", false)
                    put("error", errCode)
                    put("message", msg)
                }
            }
        )
    }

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

    fun sendSms(phone: String, body: String): JsonObject {
        val cleanPhone = phone.trim()
        if (cleanPhone.isEmpty()) {
            return buildJsonObject {
                put("ok", false)
                put("error", "MISSING_PHONE")
                put("message", "Recipient phone number is required.")
            }
        }
        if (body.isBlank()) {
            return buildJsonObject {
                put("ok", false)
                put("error", "MISSING_BODY")
                put("message", "SMS message body is required.")
            }
        }
        if (context.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return buildJsonObject {
                put("ok", false)
                put("error", "PERMISSION_REQUIRED")
                put("message", "SEND_SMS permission is not granted. Enable 通讯录与短信 in GhostDroid Settings.")
            }
        }
        return runCatching {
            @Suppress("DEPRECATION")
            val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
            } else {
                SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(body)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(cleanPhone, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(cleanPhone, null, body, null, null)
            }
            buildJsonObject {
                put("ok", true)
                put("action", "sms_sent")
                put("phone", cleanPhone)
                put("parts", parts.size)
                put("body_length", body.length)
            }
        }.getOrElse { err ->
            buildJsonObject {
                put("ok", false)
                put("error", "SMS_SEND_FAILED")
                put("message", err.message ?: err.javaClass.simpleName)
            }
        }
    }

    companion object {
        const val BUILTIN_DEMO_PACKAGE = "dev.adbgateway"
        const val BUILTIN_DEMO_FUNCTION_ID = "ping_diagnostics"
        private const val MAX_RAW_OUTPUT_CHARS = 16_000
        private const val MAX_NOTIF_TEXT_CHARS = 240
        private val DUMPSYS_LOCATION_REGEX = Regex("""Location\[([a-zA-Z0-9_]+)\s+(-?\d+\.\d+),(-?\d+\.\d+)[^\]]*\]""")
        private val DUMPSYS_ACC_REGEX = Regex("""(?:hAcc|acc)=(\d+(?:\.\d+)?)""")
    }
}
