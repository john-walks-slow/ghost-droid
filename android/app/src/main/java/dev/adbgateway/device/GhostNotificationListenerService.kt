package dev.adbgateway.device

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real-time notification listener for GhostDroid v0.7.0.
 * Maintains active notifications, a bounded recent history ring buffer,
 * an event flow for zero-polling wait(), and inline reply action handles.
 */
class GhostNotificationListenerService : NotificationListenerService() {

    data class NotificationRecord(
        val key: String,
        val packageName: String,
        val appLabel: String,
        val title: String,
        val text: String,
        val subText: String,
        val bigText: String,
        val postTime: Long,
        val isOngoing: Boolean,
        val canReply: Boolean,
        val category: String?
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("key", key)
            put("package_name", packageName)
            put("app_label", appLabel)
            put("title", title)
            put("text", text)
            put("sub_text", subText)
            put("big_text", bigText)
            put("post_time", postTime)
            put("is_ongoing", isOngoing)
            put("can_reply", canReply)
            if (category != null) {
                put("category", category)
            } else {
                put("category", JSONObject.NULL)
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected.set(true)
        instance = WeakReference(this)
        refreshActiveSnapshot()
    }

    override fun onListenerDisconnected() {
        isConnected.set(false)
        instance = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val record = extractRecord(sbn, extractReply = true)
        activeMap[record.key] = record
        appendToRecent(record)
        eventsFlow.tryEmit(record)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val key = sbn.key
        activeMap.remove(key)
        replyActions.remove(key)
    }

    private fun refreshActiveSnapshot() {
        runCatching {
            val current = activeNotifications ?: return
            activeMap.clear()
            replyActions.clear()
            for (sbn in current) {
                if (sbn == null) continue
                val record = extractRecord(sbn, extractReply = true)
                activeMap[record.key] = record
            }
        }
    }

    private fun extractRecord(
        sbn: StatusBarNotification,
        extractReply: Boolean
    ): NotificationRecord {
        val notification = sbn.notification
        val extras = notification?.extras ?: Bundle.EMPTY
        val pkg = sbn.packageName.orEmpty()
        val appLabel = resolveAppLabel(pkg)

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()

        val replyPair = if (extractReply) findInlineReplyAction(notification) else null
        if (extractReply) {
            if (replyPair != null) {
                replyActions[sbn.key] = replyPair
            } else {
                replyActions.remove(sbn.key)
            }
        }

        val ongoing = sbn.isOngoing ||
            ((notification?.flags ?: 0) and Notification.FLAG_ONGOING_EVENT) != 0

        return NotificationRecord(
            key = sbn.key,
            packageName = pkg,
            appLabel = appLabel,
            title = title,
            text = text,
            subText = subText,
            bigText = bigText,
            postTime = sbn.postTime,
            isOngoing = ongoing,
            canReply = replyPair != null,
            category = notification?.category
        )
    }

    private fun findInlineReplyAction(notification: Notification?): Pair<PendingIntent, RemoteInput>? {
        val actions = notification?.actions ?: return null
        for (action in actions) {
            val pendingIntent = action.actionIntent ?: continue
            val inputs = action.remoteInputs ?: continue
            val textInput = inputs.firstOrNull { it.allowFreeFormInput } ?: inputs.firstOrNull()
            if (textInput != null) {
                return pendingIntent to textInput
            }
        }
        return null
    }

    private fun resolveAppLabel(packageName: String): String {
        if (packageName.isEmpty()) return ""
        return runCatching {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        }.getOrDefault(packageName)
    }

    companion object {
        private const val RECENT_CAPACITY = 100

        val activeMap: ConcurrentHashMap<String, NotificationRecord> = ConcurrentHashMap()

        private val recentLock = Any()
        private val recentRing: ArrayDeque<NotificationRecord> = ArrayDeque(RECENT_CAPACITY)

        val eventsFlow: MutableSharedFlow<NotificationRecord> =
            MutableSharedFlow(extraBufferCapacity = 64)

        val isConnected: AtomicBoolean = AtomicBoolean(false)

        @Volatile
        var instance: WeakReference<GhostNotificationListenerService>? = null
            private set

        private val replyActions: ConcurrentHashMap<String, Pair<PendingIntent, RemoteInput>> =
            ConcurrentHashMap()

        private fun appendToRecent(record: NotificationRecord) {
            synchronized(recentLock) {
                while (recentRing.size >= RECENT_CAPACITY) {
                    recentRing.removeFirst()
                }
                recentRing.addLast(record)
            }
        }

        fun isListenerAccessEnabled(context: Context): Boolean {
            val enabled = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                )
            }.getOrNull().orEmpty()
            return enabled.contains(context.packageName)
        }

        fun openListenerSettings(context: Context) {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }

        fun getActiveNotificationsList(
            pkgFilter: String? = null,
            limit: Int = 50
        ): List<NotificationRecord> {
            val safeLimit = limit.coerceIn(1, 200)
            val filter = pkgFilter?.trim()?.takeIf { it.isNotEmpty() }

            // Refresh from live service handle when available so removals aren't stale.
            instance?.get()?.refreshActiveSnapshot()

            return activeMap.values
                .asSequence()
                .filter { rec ->
                    filter == null ||
                        rec.packageName.equals(filter, ignoreCase = true) ||
                        rec.packageName.contains(filter, ignoreCase = true)
                }
                .sortedByDescending { it.postTime }
                .take(safeLimit)
                .toList()
        }

        fun getRecentNotifications(
            pkgFilter: String? = null,
            limit: Int = 50
        ): List<NotificationRecord> {
            val safeLimit = limit.coerceIn(1, RECENT_CAPACITY)
            val filter = pkgFilter?.trim()?.takeIf { it.isNotEmpty() }
            val snapshot = synchronized(recentLock) { recentRing.toList() }
            return snapshot
                .asReversed()
                .asSequence()
                .filter { rec ->
                    filter == null ||
                        rec.packageName.equals(filter, ignoreCase = true) ||
                        rec.packageName.contains(filter, ignoreCase = true)
                }
                .take(safeLimit)
                .toList()
        }

        fun replyToNotification(
            context: Context,
            key: String,
            message: String
        ): JSONObject {
            val cleanKey = key.trim()
            if (cleanKey.isEmpty()) {
                return JSONObject().apply {
                    put("ok", false)
                    put("error", "Notification key is required.")
                }
            }
            if (message.isEmpty()) {
                return JSONObject().apply {
                    put("ok", false)
                    put("error", "Reply message text is required.")
                }
            }
            if (!isConnected.get()) {
                return JSONObject().apply {
                    put("ok", false)
                    put(
                        "error",
                        "Notification Listener is not connected. Enable Notification Access for GhostDroid."
                    )
                    put("needs_notification_access", true)
                }
            }

            val handle = replyActions[cleanKey] ?: return JSONObject().apply {
                put("ok", false)
                put("error", "No inline reply action found for notification key: $cleanKey")
                put("key", cleanKey)
            }

            val (pendingIntent, remoteInput) = handle
            return runCatching {
                val replyIntent = Intent()
                val resultsBundle = Bundle().apply {
                    putCharSequence(remoteInput.resultKey, message)
                }
                RemoteInput.addResultsToIntent(arrayOf(remoteInput), replyIntent, resultsBundle)
                pendingIntent.send(context, 0, replyIntent)
                JSONObject().apply {
                    put("ok", true)
                    put("action", "reply")
                    put("key", cleanKey)
                    put("message_length", message.length)
                }
            }.getOrElse { err ->
                JSONObject().apply {
                    put("ok", false)
                    put("error", err.message ?: err.javaClass.simpleName)
                    put("key", cleanKey)
                }
            }
        }

        fun dismissNotification(key: String): JSONObject {
            val cleanKey = key.trim()
            if (cleanKey.isEmpty()) {
                return JSONObject().apply {
                    put("ok", false)
                    put("error", "Notification key is required.")
                }
            }
            val service = instance?.get()
            if (!isConnected.get() || service == null) {
                return JSONObject().apply {
                    put("ok", false)
                    put(
                        "error",
                        "Notification Listener is not connected. Enable Notification Access for GhostDroid."
                    )
                    put("needs_notification_access", true)
                }
            }
            return runCatching {
                service.cancelNotification(cleanKey)
                activeMap.remove(cleanKey)
                replyActions.remove(cleanKey)
                JSONObject().apply {
                    put("ok", true)
                    put("action", "dismiss")
                    put("key", cleanKey)
                }
            }.getOrElse { err ->
                JSONObject().apply {
                    put("ok", false)
                    put("error", err.message ?: err.javaClass.simpleName)
                    put("key", cleanKey)
                }
            }
        }
    }
}
