package dev.adbgateway.device

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * Notification capability helper combining live NotificationListenerService access
 * with optional dumpsys fallback and local notification posting.
 */
class NotificationsHelper(
    private val context: Context,
    private val shellRunner: (suspend (String) -> String?)? = null
) {

    suspend fun list(
        packageFilter: String? = null,
        limit: Int = 30,
        includeOngoing: Boolean = false
    ): JSONObject {
        val safeLimit = limit.coerceIn(1, 100)
        val filter = packageFilter?.trim()?.takeIf { it.isNotEmpty() }

        if (GhostNotificationListenerService.isConnected.get()) {
            val rawList = GhostNotificationListenerService.getActiveNotificationsList(
                pkgFilter = filter,
                limit = if (includeOngoing) safeLimit else (safeLimit * 2).coerceAtMost(200)
            )
            val filtered = rawList
                .asSequence()
                .filter { includeOngoing || !it.isOngoing }
                .take(safeLimit)
                .toList()

            val arr = JSONArray()
            for (rec in filtered) {
                arr.put(rec.toJson())
            }
            return JSONObject().apply {
                put("ok", true)
                put("action", "list")
                put("source", "listener")
                put("count", arr.length())
                put("notifications", arr)
            }
        }

        val runner = shellRunner
        if (runner != null) {
            val dump = runCatching { runner("dumpsys notification --noredact") }.getOrNull()
            if (!dump.isNullOrBlank()) {
                val parsed = parseDumpsysNotifications(dump, filter, safeLimit, includeOngoing)
                return JSONObject().apply {
                    put("ok", true)
                    put("action", "list")
                    put("source", "dumpsys_fallback")
                    put("count", parsed.length())
                    put("notifications", parsed)
                    put(
                        "hint",
                        "Enable Notification Access for GhostDroid in Settings for real-time wait, reply, and dismiss support."
                    )
                }
            }
        }

        return JSONObject().apply {
            put("ok", false)
            put("action", "list")
            put("source", "unavailable")
            put("needs_notification_access", true)
            put(
                "error",
                "Notification Listener is not enabled/connected and no dumpsys shell fallback is available."
            )
            put(
                "hint",
                "Enable Notification Access for GhostDroid in Android Settings to read live notifications and use wait/reply/dismiss."
            )
        }
    }

    suspend fun wait(
        packageFilter: String? = null,
        contains: String? = null,
        timeoutSec: Int = 30
    ): JSONObject {
        val clampedTimeout = timeoutSec.coerceIn(1, 120)
        if (!GhostNotificationListenerService.isConnected.get()) {
            return JSONObject().apply {
                put("ok", false)
                put("action", "wait")
                put(
                    "error",
                    "Notification Listener not enabled/connected. Enable Notification Access for GhostDroid in Settings."
                )
                put("needs_notification_access", true)
            }
        }

        val pkgFilter = packageFilter?.trim()?.takeIf { it.isNotEmpty() }
        val textFilter = contains?.trim()?.takeIf { it.isNotEmpty() }

        val matched = withTimeoutOrNull(clampedTimeout * 1000L) {
            GhostNotificationListenerService.eventsFlow.firstOrNull { rec ->
                val pkgOk = pkgFilter == null ||
                    rec.packageName.equals(pkgFilter, ignoreCase = true) ||
                    rec.packageName.contains(pkgFilter, ignoreCase = true)
                val textOk = textFilter == null ||
                    rec.title.contains(textFilter, ignoreCase = true) ||
                    rec.text.contains(textFilter, ignoreCase = true) ||
                    rec.bigText.contains(textFilter, ignoreCase = true)
                pkgOk && textOk
            }
        }

        return if (matched != null) {
            JSONObject().apply {
                put("ok", true)
                put("action", "wait")
                put("matched", true)
                put("notification", matched.toJson())
            }
        } else {
            JSONObject().apply {
                put("ok", true)
                put("action", "wait")
                put("matched", false)
                put("timeout_sec", clampedTimeout)
            }
        }
    }

    fun reply(key: String, text: String): JSONObject {
        return GhostNotificationListenerService.replyToNotification(context, key, text)
    }

    fun dismiss(key: String): JSONObject {
        return GhostNotificationListenerService.dismissNotification(key)
    }

    fun post(
        title: String,
        text: String,
        channelId: String = DEFAULT_CHANNEL_ID,
        id: Int? = null
    ): JSONObject {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return JSONObject().apply {
                put("ok", false)
                put("action", "post")
                put("error", "POST_NOTIFICATIONS permission is required on Android 13+.")
                put("permission", "android.permission.POST_NOTIFICATIONS")
            }
        }

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return JSONObject().apply {
                put("ok", false)
                put("action", "post")
                put("error", "NotificationManager service is unavailable.")
            }

        val safeChannelId = channelId.trim().ifEmpty { DEFAULT_CHANNEL_ID }
        val channel = NotificationChannel(
            safeChannelId,
            "GhostDroid Agent Alerts",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        manager.createNotificationChannel(channel)

        val notifId = id ?: nextNotificationId.getAndIncrement()
        val smallIcon = context.applicationInfo.icon.takeIf { it != 0 }
            ?: android.R.drawable.ic_dialog_info

        val notification = Notification.Builder(context, safeChannelId)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()

        return runCatching {
            manager.notify(notifId, notification)
            JSONObject().apply {
                put("ok", true)
                put("action", "post")
                put("notification_id", notifId)
                put("title", title)
                put("text", text)
            }
        }.getOrElse { err ->
            JSONObject().apply {
                put("ok", false)
                put("action", "post")
                put("error", err.message ?: err.javaClass.simpleName)
            }
        }
    }

    private fun parseDumpsysNotifications(
        dump: String,
        pkgFilter: String?,
        limit: Int,
        includeOngoing: Boolean
    ): JSONArray {
        val result = JSONArray()
        val recordHeader = Regex("""NotificationRecord\(.*?pkg=([^\s]+).*?key=([^\s]+)""")
        val titleRegex = Regex("""android\.title=(?:String|CharSequence)?\s*\(([^)]*)\)""")
        val titlePlainRegex = Regex("""android\.title=([^\n]+)""")
        val textRegex = Regex("""android\.text=(?:String|CharSequence)?\s*\(([^)]*)\)""")
        val textPlainRegex = Regex("""android\.text=([^\n]+)""")

        val lines = dump.lineSequence().toList()
        var currentPkg: String? = null
        var currentKey: String? = null
        var currentTitle = ""
        var currentText = ""
        var currentOngoing = false

        fun flush() {
            val pkg = currentPkg ?: return
            if (result.length() >= limit) return
            if (!includeOngoing && currentOngoing) return
            val pkgOk = pkgFilter == null ||
                pkg.equals(pkgFilter, ignoreCase = true) ||
                pkg.contains(pkgFilter, ignoreCase = true)
            if (!pkgOk) return
            if (currentTitle.isEmpty() && currentText.isEmpty()) return

            result.put(
                JSONObject().apply {
                    put("key", currentKey.orEmpty())
                    put("package_name", pkg)
                    put("app_label", pkg)
                    put("title", currentTitle)
                    put("text", currentText)
                    put("is_ongoing", currentOngoing)
                    put("can_reply", false)
                }
            )
        }

        for (raw in lines) {
            val line = raw.trim()
            val headerMatch = recordHeader.find(line)
            if (headerMatch != null) {
                flush()
                if (result.length() >= limit) break
                currentPkg = headerMatch.groupValues[1]
                currentKey = headerMatch.groupValues[2]
                currentTitle = ""
                currentText = ""
                currentOngoing = false
                continue
            }
            if (currentPkg == null) continue

            if (line.contains("FLAG_ONGOING_EVENT") || line.startsWith("isOngoing=true")) {
                currentOngoing = true
            }
            if (currentTitle.isEmpty() && line.contains("android.title=")) {
                currentTitle = (titleRegex.find(line)?.groupValues?.getOrNull(1)
                    ?: titlePlainRegex.find(line)?.groupValues?.getOrNull(1)).orEmpty().trim()
            }
            if (currentText.isEmpty() && line.contains("android.text=")) {
                currentText = (textRegex.find(line)?.groupValues?.getOrNull(1)
                    ?: textPlainRegex.find(line)?.groupValues?.getOrNull(1)).orEmpty().trim()
            }
        }
        flush()
        return result
    }

    companion object {
        const val DEFAULT_CHANNEL_ID = "ghostdroid_agent_alerts"
        private val nextNotificationId = AtomicInteger(9000)
    }
}
