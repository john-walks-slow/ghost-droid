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
import dev.adbgateway.shizuku.ShellExecResult
import dev.adbgateway.shizuku.ShizukuManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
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

    suspend fun listAppFunctions(packageFilter: String? = null): JsonObject {
        val filter = packageFilter?.trim()?.takeIf { it.isNotEmpty() }
        if (Build.VERSION.SDK_INT < 36) {
            return buildJsonObject {
                put("ok", false)
                put("available", false)
                put("raw", "")
                put("package_filter", filter)
                put("exit_note", "AppFunctions requires Android 16 (API 36+); current device is API ${Build.VERSION.SDK_INT}.")
            }
        }
        val cmd = if (filter != null) {
            "cmd app_function list-app-functions ${shellQuote(filter)}"
        } else {
            "cmd app_function list-app-functions"
        }
        val res = execShell(cmd)
        if (res == null) {
            return buildJsonObject {
                put("ok", false)
                put("available", false)
                put("raw", "")
                put("package_filter", filter)
                put("exit_note", "Shizuku shell service is not connected.")
            }
        }
        val combinedErr = res.stderr.trim()
        val serviceMissing = combinedErr.contains("Can't find service", ignoreCase = true) ||
            combinedErr.contains("Unknown command", ignoreCase = true)
        return buildJsonObject {
            put("ok", res.exitCode == 0 && !serviceMissing)
            put("available", !serviceMissing)
            put("raw", res.stdout.take(MAX_RAW_OUTPUT_CHARS))
            put("package_filter", filter)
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
        val cleanParams = paramsJson?.trim()?.takeIf { it.isNotEmpty() }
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

    companion object {
        private const val MAX_RAW_OUTPUT_CHARS = 16_000
        private const val MAX_NOTIF_TEXT_CHARS = 240
        private val DUMPSYS_LOCATION_REGEX = Regex("""Location\[([a-zA-Z0-9_]+)\s+(-?\d+\.\d+),(-?\d+\.\d+)[^\]]*\]""")
        private val DUMPSYS_ACC_REGEX = Regex("""(?:hAcc|acc)=(\d+(?:\.\d+)?)""")
    }
}
