package dev.adbgateway.device

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone

/**
 * Calendar query, creation, and deletion helper using Android CalendarContract.
 */
class CalendarHelper(private val context: Context) {

    fun listCalendars(): JSONObject {
        if (!hasPermission(Manifest.permission.READ_CALENDAR)) {
            return permissionError("list_calendars", Manifest.permission.READ_CALENDAR)
        }

        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.OWNER_ACCOUNT,
            CalendarContract.Calendars.VISIBLE,
            CalendarContract.Calendars.IS_PRIMARY
        )

        return runCatching {
            val calendars = JSONArray()
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                null,
                null,
                "${CalendarContract.Calendars._ID} ASC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CalendarContract.Calendars._ID)
                val nameIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
                val acctNameIdx = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
                val acctTypeIdx = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_TYPE)
                val ownerIdx = cursor.getColumnIndex(CalendarContract.Calendars.OWNER_ACCOUNT)
                val visibleIdx = cursor.getColumnIndex(CalendarContract.Calendars.VISIBLE)
                val primaryIdx = cursor.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)

                while (cursor.moveToNext()) {
                    calendars.put(
                        JSONObject().apply {
                            put("id", if (idIdx >= 0) cursor.getLong(idIdx) else -1L)
                            put("display_name", if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else "")
                            put("account_name", if (acctNameIdx >= 0) cursor.getString(acctNameIdx).orEmpty() else "")
                            put("account_type", if (acctTypeIdx >= 0) cursor.getString(acctTypeIdx).orEmpty() else "")
                            put("owner_account", if (ownerIdx >= 0) cursor.getString(ownerIdx).orEmpty() else "")
                            put("visible", if (visibleIdx >= 0) cursor.getInt(visibleIdx) == 1 else false)
                            put("is_primary", if (primaryIdx >= 0) cursor.getInt(primaryIdx) == 1 else false)
                        }
                    )
                }
            }

            JSONObject().apply {
                put("ok", true)
                put("action", "list_calendars")
                put("count", calendars.length())
                put("calendars", calendars)
            }
        }.getOrElse { err ->
            JSONObject().apply {
                put("ok", false)
                put("action", "list_calendars")
                put("error", err.message ?: err.javaClass.simpleName)
            }
        }
    }

    fun listEvents(
        startMs: Long? = null,
        endMs: Long? = null,
        daysAhead: Int = 7,
        calendarId: Long? = null,
        query: String? = null,
        limit: Int = 50
    ): JSONObject {
        if (!hasPermission(Manifest.permission.READ_CALENDAR)) {
            return permissionError("list_events", Manifest.permission.READ_CALENDAR)
        }

        val now = System.currentTimeMillis()
        val effectiveStart = startMs ?: now
        val effectiveDays = daysAhead.coerceIn(1, 365)
        val effectiveEnd = endMs ?: (effectiveStart + effectiveDays * DAY_MS)
        val safeLimit = limit.coerceIn(1, 200)
        val queryFilter = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uriBuilder, effectiveStart)
        ContentUris.appendId(uriBuilder, effectiveEnd)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY
        )

        val selection = if (calendarId != null) {
            "${CalendarContract.Instances.CALENDAR_ID} = ?"
        } else {
            null
        }
        val selectionArgs = if (calendarId != null) {
            arrayOf(calendarId.toString())
        } else {
            null
        }

        return runCatching {
            val events = JSONArray()
            context.contentResolver.query(
                uriBuilder.build(),
                projection,
                selection,
                selectionArgs,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                val eventIdIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                val calIdIdx = cursor.getColumnIndex(CalendarContract.Instances.CALENDAR_ID)
                val titleIdx = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                val descIdx = cursor.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
                val locIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                val beginIdx = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                val endIdx = cursor.getColumnIndex(CalendarContract.Instances.END)
                val allDayIdx = cursor.getColumnIndex(CalendarContract.Instances.ALL_DAY)

                while (cursor.moveToNext() && events.length() < safeLimit) {
                    val title = if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty() else ""
                    val desc = if (descIdx >= 0) cursor.getString(descIdx).orEmpty() else ""
                    val loc = if (locIdx >= 0) cursor.getString(locIdx).orEmpty() else ""

                    if (queryFilter != null &&
                        !title.lowercase().contains(queryFilter) &&
                        !desc.lowercase().contains(queryFilter) &&
                        !loc.lowercase().contains(queryFilter)
                    ) {
                        continue
                    }

                    events.put(
                        JSONObject().apply {
                            put("event_id", if (eventIdIdx >= 0) cursor.getLong(eventIdIdx) else -1L)
                            put("calendar_id", if (calIdIdx >= 0) cursor.getLong(calIdIdx) else -1L)
                            put("title", title)
                            put("description", desc)
                            put("location", loc)
                            put("begin_ms", if (beginIdx >= 0) cursor.getLong(beginIdx) else 0L)
                            put("end_ms", if (endIdx >= 0) cursor.getLong(endIdx) else 0L)
                            put("all_day", if (allDayIdx >= 0) cursor.getInt(allDayIdx) == 1 else false)
                        }
                    )
                }
            }

            JSONObject().apply {
                put("ok", true)
                put("action", "list_events")
                put("start_ms", effectiveStart)
                put("end_ms", effectiveEnd)
                put("count", events.length())
                put("events", events)
            }
        }.getOrElse { err ->
            JSONObject().apply {
                put("ok", false)
                put("action", "list_events")
                put("error", err.message ?: err.javaClass.simpleName)
            }
        }
    }

    fun createEvent(
        title: String,
        startMs: Long,
        endMs: Long? = null,
        description: String? = null,
        location: String? = null,
        calendarId: Long? = null,
        allDay: Boolean = false,
        timezone: String? = null
    ): JSONObject {
        if (!hasPermission(Manifest.permission.WRITE_CALENDAR)) {
            return permissionError("create_event", Manifest.permission.WRITE_CALENDAR)
        }
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            return JSONObject().apply {
                put("ok", false)
                put("action", "create_event")
                put("error", "Event title must not be blank.")
            }
        }

        val targetCalId = calendarId ?: run {
            if (!hasPermission(Manifest.permission.READ_CALENDAR)) {
                return permissionError("create_event", Manifest.permission.READ_CALENDAR)
            }
            findDefaultCalendarId() ?: return JSONObject().apply {
                put("ok", false)
                put("action", "create_event")
                put("error", "No calendar found on device to create event.")
            }
        }

        val effectiveEnd = endMs ?: (startMs + HOUR_MS)
        val effectiveTz = timezone?.trim()?.takeIf { it.isNotEmpty() } ?: TimeZone.getDefault().id

        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, targetCalId)
            put(CalendarContract.Events.TITLE, cleanTitle)
            put(CalendarContract.Events.DTSTART, startMs)
            put(CalendarContract.Events.DTEND, effectiveEnd)
            put(CalendarContract.Events.EVENT_TIMEZONE, effectiveTz)
            put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
            if (description != null) {
                put(CalendarContract.Events.DESCRIPTION, description)
            }
            if (location != null) {
                put(CalendarContract.Events.EVENT_LOCATION, location)
            }
        }

        return runCatching {
            val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                ?: return JSONObject().apply {
                    put("ok", false)
                    put("action", "create_event")
                    put("error", "Calendar provider returned null URI.")
                }
            val eventId = ContentUris.parseId(uri)
            JSONObject().apply {
                put("ok", true)
                put("action", "create_event")
                put("event_id", eventId)
                put("calendar_id", targetCalId)
                put("title", cleanTitle)
                put("start_ms", startMs)
                put("end_ms", effectiveEnd)
            }
        }.getOrElse { err ->
            JSONObject().apply {
                put("ok", false)
                put("action", "create_event")
                put("error", err.message ?: err.javaClass.simpleName)
            }
        }
    }

    fun deleteEvent(eventId: Long): JSONObject {
        if (!hasPermission(Manifest.permission.WRITE_CALENDAR)) {
            return permissionError("delete_event", Manifest.permission.WRITE_CALENDAR)
        }
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        return runCatching {
            val deleted = context.contentResolver.delete(uri, null, null)
            JSONObject().apply {
                put("ok", deleted > 0)
                put("action", "delete_event")
                put("event_id", eventId)
                put("deleted_rows", deleted)
                if (deleted == 0) {
                    put("error", "No event found with id=$eventId.")
                }
            }
        }.getOrElse { err ->
            JSONObject().apply {
                put("ok", false)
                put("action", "delete_event")
                put("event_id", eventId)
                put("error", err.message ?: err.javaClass.simpleName)
            }
        }
    }

    private fun findDefaultCalendarId(): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.VISIBLE
        )
        var firstVisibleId: Long? = null
        var firstAnyId: Long? = null

        runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                null,
                null,
                "${CalendarContract.Calendars._ID} ASC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CalendarContract.Calendars._ID)
                val primaryIdx = cursor.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)
                val visibleIdx = cursor.getColumnIndex(CalendarContract.Calendars.VISIBLE)

                while (cursor.moveToNext()) {
                    if (idIdx < 0) continue
                    val id = cursor.getLong(idIdx)
                    if (firstAnyId == null) firstAnyId = id
                    val visible = visibleIdx >= 0 && cursor.getInt(visibleIdx) == 1
                    val primary = primaryIdx >= 0 && cursor.getInt(primaryIdx) == 1
                    if (primary) return id
                    if (visible && firstVisibleId == null) firstVisibleId = id
                }
            }
        }
        return firstVisibleId ?: firstAnyId
    }

    private fun hasPermission(permission: String): Boolean {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun permissionError(action: String, permission: String): JSONObject {
        return JSONObject().apply {
            put("ok", false)
            put("action", action)
            put("error", "$permission permission is required.")
            put("permission", permission)
        }
    }

    companion object {
        private const val HOUR_MS = 3_600_000L
        private const val DAY_MS = 86_400_000L
    }
}
