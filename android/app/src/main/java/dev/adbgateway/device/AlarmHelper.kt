package dev.adbgateway.device

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import org.json.JSONObject
import java.time.Instant

/**
 * Alarm and timer helper using AlarmClock intents and AlarmManager.nextAlarmClock.
 */
class AlarmHelper(private val context: Context) {

    fun setAlarm(
        hour: Int,
        minute: Int,
        message: String? = null,
        days: List<Int>? = null,
        skipUi: Boolean = true
    ): JSONObject {
        if (hour !in 0..23) {
            return JSONObject().apply {
                put("ok", false)
                put("action", "set_alarm")
                put("error", "hour must be in 0..23 (got $hour).")
            }
        }
        if (minute !in 0..59) {
            return JSONObject().apply {
                put("ok", false)
                put("action", "set_alarm")
                put("error", "minute must be in 0..59 (got $minute).")
            }
        }

        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
            if (!message.isNullOrBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, message.trim())
            }
            if (!days.isNullOrEmpty()) {
                putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return runCatching {
            context.startActivity(intent)
            JSONObject().apply {
                put("ok", true)
                put("action", "set_alarm")
                put("hour", hour)
                put("minute", minute)
                if (!message.isNullOrBlank()) put("message", message.trim())
                put("skip_ui", skipUi)
            }
        }.getOrElse { err ->
            JSONObject().apply {
                put("ok", false)
                put("action", "set_alarm")
                put("error", err.message ?: err.javaClass.simpleName)
            }
        }
    }

    fun setTimer(
        seconds: Int,
        message: String? = null,
        skipUi: Boolean = true
    ): JSONObject {
        if (seconds !in 1..86400) {
            return JSONObject().apply {
                put("ok", false)
                put("action", "set_timer")
                put("error", "seconds must be in 1..86400 (got $seconds).")
            }
        }

        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
            if (!message.isNullOrBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, message.trim())
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return runCatching {
            context.startActivity(intent)
            JSONObject().apply {
                put("ok", true)
                put("action", "set_timer")
                put("seconds", seconds)
                if (!message.isNullOrBlank()) put("message", message.trim())
                put("skip_ui", skipUi)
            }
        }.getOrElse { err ->
            JSONObject().apply {
                put("ok", false)
                put("action", "set_timer")
                put("error", err.message ?: err.javaClass.simpleName)
            }
        }
    }

    fun nextAlarm(): JSONObject {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return JSONObject().apply {
                put("ok", false)
                put("action", "next_alarm")
                put("error", "AlarmManager service is unavailable.")
            }

        val info = alarmManager.nextAlarmClock
        return JSONObject().apply {
            put("ok", true)
            put("action", "next_alarm")
            if (info != null) {
                val triggerMs = info.triggerTime
                put("has_alarm", true)
                put("trigger_time_ms", triggerMs)
                put("trigger_time_iso", Instant.ofEpochMilli(triggerMs).toString())
            } else {
                put("has_alarm", false)
                put("trigger_time_ms", JSONObject.NULL)
                put("trigger_time_iso", JSONObject.NULL)
            }
        }
    }

    fun showAlarms(): JSONObject {
        val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            JSONObject().apply {
                put("ok", true)
                put("action", "show_alarms")
            }
        }.getOrElse { err ->
            JSONObject().apply {
                put("ok", false)
                put("action", "show_alarms")
                put("error", err.message ?: err.javaClass.simpleName)
            }
        }
    }
}
