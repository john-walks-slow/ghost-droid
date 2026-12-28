package dev.adbgateway.device

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import org.json.JSONArray
import org.json.JSONObject

/**
 * Call log query and phone dial/call helper for GhostDroid v0.7.0.
 */
class CallsHelper(private val context: Context) {

    fun listCalls(
        limit: Int = 20,
        type: String? = null,
        query: String? = null
    ): JSONObject {
        if (!hasPermission(Manifest.permission.READ_CALL_LOG)) {
            return JSONObject().apply {
                put("ok", false)
                put("action", "list")
                put("error", "READ_CALL_LOG permission is required.")
                put("permission", Manifest.permission.READ_CALL_LOG)
            }
        }

        val safeLimit = limit.coerceIn(1, 100)
        val typeFilter = type?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val queryFilter = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val projection = arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )

        return runCatching {
            val calls = JSONArray()
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                val numberIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
                val durationIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)

                while (cursor.moveToNext() && calls.length() < safeLimit) {
                    val number = if (numberIdx >= 0) cursor.getString(numberIdx).orEmpty() else ""
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val rawType = if (typeIdx >= 0) cursor.getInt(typeIdx) else 0
                    val typeName = mapCallType(rawType)
                    val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    val durationSec = if (durationIdx >= 0) cursor.getLong(durationIdx) else 0L

                    if (typeFilter != null && typeName != typeFilter) continue
                    if (queryFilter != null &&
                        !number.lowercase().contains(queryFilter) &&
                        !name.lowercase().contains(queryFilter)
                    ) {
                        continue
                    }

                    calls.put(
                        JSONObject().apply {
                            put("number", number)
                            put("name", name)
                            put("type", typeName)
                            put("date_ms", dateMs)
                            put("duration_sec", durationSec)
                        }
                    )
                }
            }

            JSONObject().apply {
                put("ok", true)
                put("action", "list")
                put("count", calls.length())
                put("calls", calls)
            }
        }.getOrElse { err ->
            JSONObject().apply {
                put("ok", false)
                put("action", "list")
                put("count", 0)
                put("calls", JSONArray())
                put("error", err.message ?: err.javaClass.simpleName)
            }
        }
    }

    fun dial(number: String, placeCall: Boolean = false): JSONObject {
        val cleanNumber = number.trim()
        if (cleanNumber.isEmpty()) {
            return JSONObject().apply {
                put("ok", false)
                put("action", "dial")
                put("error", "Phone number must not be blank.")
            }
        }

        if (placeCall && !hasPermission(Manifest.permission.CALL_PHONE)) {
            return JSONObject().apply {
                put("ok", false)
                put("action", "dial")
                put("error", "CALL_PHONE permission is required to place a call directly.")
                put("permission", Manifest.permission.CALL_PHONE)
            }
        }

        val encoded = Uri.encode(cleanNumber, "+")
        val action = if (placeCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return runCatching {
            context.startActivity(intent)
            JSONObject().apply {
                put("ok", true)
                put("action", "dial")
                put("number", cleanNumber)
                put("mode", if (placeCall) "call" else "dialer")
            }
        }.getOrElse { err ->
            JSONObject().apply {
                put("ok", false)
                put("action", "dial")
                put("error", err.message ?: err.javaClass.simpleName)
            }
        }
    }

    private fun mapCallType(rawType: Int): String = when (rawType) {
        CallLog.Calls.INCOMING_TYPE -> "incoming"
        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
        CallLog.Calls.MISSED_TYPE -> "missed"
        CallLog.Calls.REJECTED_TYPE -> "rejected"
        CallLog.Calls.VOICEMAIL_TYPE -> "voicemail"
        CallLog.Calls.BLOCKED_TYPE -> "blocked"
        else -> "unknown"
    }

    private fun hasPermission(permission: String): Boolean {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }
}
