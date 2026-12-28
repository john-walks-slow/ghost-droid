package dev.adbgateway.capabilities

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Full-loop SMS capability helper: direct send, inbox/sent query, and blocking OTP wait.
 */
class SmsHelper(private val context: Context) {

    fun send(phone: String, body: String): JsonObject {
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
        if (!hasPermission(Manifest.permission.SEND_SMS)) {
            return permissionError("SEND_SMS")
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
                put("action", "send")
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

    fun list(
        limit: Int = 10,
        sender: String? = null,
        query: String? = null,
        box: String = "inbox"
    ): JsonObject {
        if (!hasPermission(Manifest.permission.READ_SMS)) {
            return permissionError("READ_SMS")
        }
        val safeLimit = limit.coerceIn(1, 50)
        val normalizedBox = box.trim().lowercase().ifEmpty { "inbox" }
        val uri = when (normalizedBox) {
            "inbox" -> Telephony.Sms.Inbox.CONTENT_URI
            "sent" -> Telephony.Sms.Sent.CONTENT_URI
            "all" -> Telephony.Sms.CONTENT_URI
            else -> return buildJsonObject {
                put("ok", false)
                put("error", "INVALID_BOX")
                put("message", "Unsupported box '$box' (expected 'inbox', 'sent', or 'all').")
            }
        }

        val result = queryMessages(
            uri = uri,
            limit = safeLimit,
            senderFilter = sender?.trim()?.takeIf { it.isNotEmpty() },
            queryFilter = query?.trim()?.takeIf { it.isNotEmpty() },
            sinceMs = null
        )
        return result.fold(
            onSuccess = { messages ->
                buildJsonObject {
                    put("ok", true)
                    put("box", normalizedBox)
                    put("count", messages.size)
                    put("messages", buildJsonArray {
                        for (msg in messages) add(msg)
                    })
                }
            },
            onFailure = { err ->
                buildJsonObject {
                    put("ok", false)
                    put("error", "SMS_QUERY_FAILED")
                    put("count", 0)
                    put("messages", buildJsonArray {})
                    put("message", err.message ?: err.javaClass.simpleName)
                }
            }
        )
    }

    suspend fun waitForSms(
        timeoutSec: Int = 60,
        sender: String? = null,
        query: String? = null,
        sinceMs: Long? = null
    ): JsonObject {
        if (!hasPermission(Manifest.permission.READ_SMS)) {
            return permissionError("READ_SMS")
        }
        val safeTimeoutSec = timeoutSec.coerceIn(5, 120)
        val cutoff = sinceMs ?: (System.currentTimeMillis() - 5_000L)
        val deadlineMs = System.currentTimeMillis() + safeTimeoutSec * 1_000L
        val senderFilter = sender?.trim()?.takeIf { it.isNotEmpty() }
        val queryFilter = query?.trim()?.takeIf { it.isNotEmpty() }

        while (true) {
            val pollResult = queryMessages(
                uri = Telephony.Sms.Inbox.CONTENT_URI,
                limit = 1,
                senderFilter = senderFilter,
                queryFilter = queryFilter,
                sinceMs = cutoff
            )
            pollResult.onFailure { err ->
                return buildJsonObject {
                    put("ok", false)
                    put("error", "SMS_QUERY_FAILED")
                    put("message", err.message ?: err.javaClass.simpleName)
                }
            }
            val matched = pollResult.getOrNull()?.firstOrNull()
            if (matched != null) {
                val otp = (matched["otp"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content
                    ?.takeIf { it.isNotEmpty() }
                return buildJsonObject {
                    put("ok", true)
                    put("matched", true)
                    put("message", matched)
                    if (otp != null) {
                        put("otp", otp)
                    }
                }
            }
            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (remainingMs <= 0L) {
                return buildJsonObject {
                    put("ok", true)
                    put("matched", false)
                    put("timeout_sec", safeTimeoutSec)
                    put("message", "No matching SMS received within timeout.")
                }
            }
            delay(minOf(POLL_INTERVAL_MS, remainingMs))
        }
    }

    private fun queryMessages(
        uri: Uri,
        limit: Int,
        senderFilter: String?,
        queryFilter: String?,
        sinceMs: Long?
    ): Result<List<JsonObject>> = runCatching {
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.READ,
            Telephony.Sms.TYPE
        )
        val selection = if (sinceMs != null) "${Telephony.Sms.DATE} >= ?" else null
        val selectionArgs = if (sinceMs != null) arrayOf(sinceMs.toString()) else null
        val items = mutableListOf<JsonObject>()

        context.contentResolver.query(
            uri,
            projection,
            selection,
            selectionArgs,
            "${Telephony.Sms.DATE} DESC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(Telephony.Sms._ID)
            val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
            val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
            val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
            val readIdx = cursor.getColumnIndex(Telephony.Sms.READ)
            val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)

            while (cursor.moveToNext() && items.size < limit) {
                val address = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else ""
                val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                if (senderFilter != null && !address.contains(senderFilter, ignoreCase = true)) {
                    continue
                }
                if (queryFilter != null && !body.contains(queryFilter, ignoreCase = true)) {
                    continue
                }
                val id = if (idIdx >= 0) cursor.getLong(idIdx) else 0L
                val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                val read = if (readIdx >= 0) cursor.getInt(readIdx) == 1 else false
                val type = if (typeIdx >= 0) cursor.getInt(typeIdx) else 0
                val otp = extractOtp(body)

                items.add(buildJsonObject {
                    put("id", id)
                    put("address", address)
                    put("body", body)
                    put("date_ms", dateMs)
                    put("read", read)
                    put("type", type)
                    if (otp != null) {
                        put("otp", otp)
                    }
                })
            }
        }
        items
    }

    private fun hasPermission(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun permissionError(permission: String): JsonObject = buildJsonObject {
        put("ok", false)
        put("error", "PERMISSION_REQUIRED")
        put("permission", permission)
        put("message", "$permission permission is not granted. Enable 通讯录与短信 in GhostDroid Settings.")
    }

    companion object {
        private const val POLL_INTERVAL_MS = 1_000L

        private val OTP_KEYWORD_BEFORE_REGEX = Regex(
            pattern = """(?:验证码|校验码|动态码|确认码|安全码|短信码|口令|(?<![a-zA-Z])(?:verification\s+code|security\s+code|one[- ]time\s+(?:password|code|pin)|passcode|otp|pin|code)(?![a-zA-Z]))[^\d\n]{0,20}(?<![\d/.\-+$¥￥])(\d{4,8})(?![\d/\-元块]|\.\d|(?:\s*(?:元|块|USD|CNY|RMB|SGD|EUR|GBP)))""",
            option = RegexOption.IGNORE_CASE
        )

        private val OTP_KEYWORD_AFTER_REGEX = Regex(
            pattern = """(?<![\d/.\-+$¥￥])(\d{4,8})(?![\d/\-元块]|\.\d|(?:\s*(?:元|块|USD|CNY|RMB|SGD|EUR|GBP)))[^\d\n]{0,20}(?:是您的|为您的|是|为|is\s+your)\s*(?:[\u4e00-\u9fa5a-zA-Z]{0,8}?)?(?:验证码|校验码|动态码|确认码|安全码|verification\s+code|security\s+code|passcode|otp|pin|code)""",
            option = RegexOption.IGNORE_CASE
        )

        private val STANDALONE_CODE_KEYWORD_REGEX = Regex(
            pattern = """(?:验证码|校验码|动态码|确认码|安全码|otp|passcode|verification|verify|pin|code)""",
            option = RegexOption.IGNORE_CASE
        )

        private val DATE_LIKE_REGEX = Regex("""^(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])$""")

        fun extractOtp(body: String): String? {
            if (body.isBlank()) return null

            OTP_KEYWORD_BEFORE_REGEX.findAll(body).forEach { match ->
                val candidate = match.groupValues[1]
                if (isPlausibleOtp(candidate, body, match.range)) return candidate
            }

            OTP_KEYWORD_AFTER_REGEX.findAll(body).forEach { match ->
                val candidate = match.groupValues[1]
                if (isPlausibleOtp(candidate, body, match.range)) return candidate
            }

            return null
        }

        private fun isPlausibleOtp(candidate: String, body: String, matchRange: IntRange): Boolean {
            if (candidate.length !in 4..8) return false
            if (candidate.length == 8 && DATE_LIKE_REGEX.matches(candidate)) return false
            if (!STANDALONE_CODE_KEYWORD_REGEX.containsMatchIn(body)) return false

            val startIdx = body.indexOf(candidate, matchRange.first)
            if (startIdx >= 0) {
                val before = if (startIdx > 0) body[startIdx - 1] else ' '
                val afterIdx = startIdx + candidate.length
                val after = if (afterIdx < body.length) body[afterIdx] else ' '
                if (before.isDigit() || after.isDigit()) return false
                if (before == '$' || before == '¥' || before == '￥') return false
                if (after == '-' || after == '/') return false
                if (before == '-' && startIdx >= 2 && body[startIdx - 2].isDigit()) return false
            }
            return true
        }
    }
}
