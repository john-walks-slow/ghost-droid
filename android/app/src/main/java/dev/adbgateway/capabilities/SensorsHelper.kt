package dev.adbgateway.capabilities

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Live hardware sensors and instant battery snapshot helper.
 * Registers parallel one-shot [SensorEventListener]s on a dedicated [HandlerThread]
 * and guarantees unregistration and thread teardown in `finally`.
 */
class SensorsHelper(private val context: Context) {
    private val appContext: Context = context.applicationContext ?: context

    data class SensorSpec(
        val canonical: String,
        val sensorType: Int,
        val unit: String,
        val isVector3: Boolean = false
    )

    fun listSensors(): JsonObject {
        val sm = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            ?: return buildJsonObject {
                put("ok", false)
                put("action", "list")
                put("error", "SensorManager unavailable.")
            }

        val all = sm.getSensorList(Sensor.TYPE_ALL).orEmpty()
        return buildJsonObject {
            put("ok", true)
            put("action", "list")
            put("count", all.size)
            put("battery_supported", true)
            put("sensors", buildJsonArray {
                for (s in all) {
                    val canonical = TYPE_TO_CANONICAL[s.type]
                    add(buildJsonObject {
                        if (canonical != null) put("canonical_type", canonical)
                        put("name", s.name)
                        put("vendor", s.vendor)
                        put("type", s.type)
                        put("string_type", s.stringType ?: "")
                        put("max_range", s.maximumRange.toDouble())
                        put("resolution", s.resolution.toDouble())
                        put("power_ma", s.power.toDouble())
                    })
                }
            })
        }
    }

    suspend fun readSensors(
        types: List<String>? = null,
        timeoutMs: Long = 1500L
    ): JsonObject = withContext(Dispatchers.IO) {
        val safeTimeoutMs = timeoutMs.coerceIn(200L, 5000L)
        val requested = if (types.isNullOrEmpty()) {
            DEFAULT_SENSOR_TYPES
        } else {
            types.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        }

        val readings = ConcurrentHashMap<String, JsonObject>()
        val unavailable = mutableListOf<String>()

        if (requested.contains("battery")) {
            val battery = readBatterySnapshot()
            if (battery != null) {
                readings["battery"] = battery
            } else {
                unavailable.add("battery")
            }
        }

        val hwRequested = requested.filter { it != "battery" }
        if (hwRequested.isNotEmpty()) {
            val sm = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            if (sm == null) {
                unavailable.addAll(hwRequested)
            } else {
                val activeTargets = mutableListOf<Pair<SensorSpec, Sensor>>()
                for (name in hwRequested) {
                    val spec = SPECS_BY_NAME[name]
                    if (spec == null) {
                        unavailable.add(name)
                        continue
                    }
                    val sensor = sm.getDefaultSensor(spec.sensorType)
                    if (sensor == null) {
                        unavailable.add(name)
                        continue
                    }
                    activeTargets.add(spec to sensor)
                }

                if (activeTargets.isNotEmpty()) {
                    val handlerThread = HandlerThread("ghostdroid-sensors").apply { start() }
                    val handler = Handler(handlerThread.looper)
                    val remaining = AtomicInteger(activeTargets.size)
                    val allDone = CompletableDeferred<Unit>()
                    val listeners = mutableListOf<Pair<SensorEventListener, Sensor>>()

                    try {
                        for ((spec, sensor) in activeTargets) {
                            val received = java.util.concurrent.atomic.AtomicBoolean(false)
                            val listener = object : SensorEventListener {
                                override fun onSensorChanged(event: SensorEvent?) {
                                    if (event == null || !received.compareAndSet(false, true)) return
                                    readings[spec.canonical] = formatEvent(spec, event)
                                    runCatching { sm.unregisterListener(this, sensor) }
                                    if (remaining.decrementAndGet() <= 0) {
                                        allDone.complete(Unit)
                                    }
                                }

                                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                            }
                            val registered = runCatching {
                                sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI, handler)
                            }.getOrDefault(false)
                            if (registered) {
                                listeners.add(listener to sensor)
                            } else {
                                unavailable.add(spec.canonical)
                                if (remaining.decrementAndGet() <= 0) {
                                    allDone.complete(Unit)
                                }
                            }
                        }

                        if (listeners.isNotEmpty()) {
                            withTimeoutOrNull(safeTimeoutMs) {
                                allDone.await()
                            }
                        }
                    } finally {
                        for ((listener, sensor) in listeners) {
                            runCatching { sm.unregisterListener(listener, sensor) }
                        }
                        runCatching { handlerThread.quitSafely() }
                    }

                    for ((spec, _) in activeTargets) {
                        if (!readings.containsKey(spec.canonical) && !unavailable.contains(spec.canonical)) {
                            unavailable.add(spec.canonical)
                        }
                    }
                }
            }
        }

        buildJsonObject {
            put("ok", true)
            put("action", "read")
            put("timestamp_ms", System.currentTimeMillis())
            put("readings", buildJsonObject {
                for ((key, value) in readings.toSortedMap()) {
                    put(key, value)
                }
            })
            put("unavailable", buildJsonArray {
                for (name in unavailable.distinct()) add(name)
            })
        }
    }

    private fun formatEvent(spec: SensorSpec, event: SensorEvent): JsonObject = buildJsonObject {
        put("unit", spec.unit)
        put("timestamp_ns", event.timestamp)
        put("accuracy", event.accuracy)
        val vals = event.values
        when {
            spec.isVector3 && vals.size >= 3 -> {
                put("x", vals[0].toDouble())
                put("y", vals[1].toDouble())
                put("z", vals[2].toDouble())
            }
            spec.canonical == "rotation_vector" -> {
                put("values", buildJsonArray {
                    for (v in vals) add(v.toDouble())
                })
            }
            vals.isNotEmpty() -> {
                put("value", vals[0].toDouble())
                if (vals.size > 1) {
                    put("values", buildJsonArray {
                        for (v in vals) add(v.toDouble())
                    })
                }
            }
        }
    }

    private fun readBatterySnapshot(): JsonObject? {
        val intent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return null

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val levelPct = if (level >= 0 && scale > 0) (level * 100.0) / scale.toDouble() else null
        val statusInt = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val pluggedInt = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
        val healthInt = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
        val present = intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)

        return buildJsonObject {
            if (levelPct != null) put("level_pct", levelPct)
            put("status", batteryStatusName(statusInt))
            put("plugged", batteryPluggedName(pluggedInt))
            if (tempTenths != Int.MIN_VALUE) put("temperature_c", tempTenths / 10.0)
            if (voltageMv >= 0) put("voltage_mv", voltageMv)
            put("health", batteryHealthName(healthInt))
            put("present", present)
        }
    }

    private fun batteryStatusName(status: Int): String = when (status) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
        BatteryManager.BATTERY_STATUS_DISCHARGING -> "discharging"
        BatteryManager.BATTERY_STATUS_FULL -> "full"
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "not_charging"
        else -> "unknown"
    }

    private fun batteryPluggedName(plugged: Int): String = when (plugged) {
        BatteryManager.BATTERY_PLUGGED_AC -> "ac"
        BatteryManager.BATTERY_PLUGGED_USB -> "usb"
        BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
        0 -> "unplugged"
        else -> "other"
    }

    private fun batteryHealthName(health: Int): String = when (health) {
        BatteryManager.BATTERY_HEALTH_GOOD -> "good"
        BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
        BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over_voltage"
        BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "failure"
        BatteryManager.BATTERY_HEALTH_COLD -> "cold"
        else -> "unknown"
    }

    companion object {
        val SENSOR_SPECS: List<SensorSpec> = listOf(
            SensorSpec("light", Sensor.TYPE_LIGHT, "lux"),
            SensorSpec("accelerometer", Sensor.TYPE_ACCELEROMETER, "m/s^2", isVector3 = true),
            SensorSpec("gyroscope", Sensor.TYPE_GYROSCOPE, "rad/s", isVector3 = true),
            SensorSpec("pressure", Sensor.TYPE_PRESSURE, "hPa"),
            SensorSpec("proximity", Sensor.TYPE_PROXIMITY, "cm"),
            SensorSpec("magnetic", Sensor.TYPE_MAGNETIC_FIELD, "uT", isVector3 = true),
            SensorSpec("step_counter", Sensor.TYPE_STEP_COUNTER, "steps"),
            SensorSpec("ambient_temperature", Sensor.TYPE_AMBIENT_TEMPERATURE, "C"),
            SensorSpec("relative_humidity", Sensor.TYPE_RELATIVE_HUMIDITY, "%"),
            SensorSpec("gravity", Sensor.TYPE_GRAVITY, "m/s^2", isVector3 = true),
            SensorSpec("linear_acceleration", Sensor.TYPE_LINEAR_ACCELERATION, "m/s^2", isVector3 = true),
            SensorSpec("rotation_vector", Sensor.TYPE_ROTATION_VECTOR, "unitless")
        )

        private val SPECS_BY_NAME: Map<String, SensorSpec> = SENSOR_SPECS.associateBy { it.canonical }
        private val TYPE_TO_CANONICAL: Map<Int, String> = SENSOR_SPECS.associate { it.sensorType to it.canonical }

        private val DEFAULT_SENSOR_TYPES: List<String> = listOf(
            "light",
            "accelerometer",
            "gyroscope",
            "pressure",
            "proximity",
            "magnetic",
            "step_counter",
            "ambient_temperature",
            "relative_humidity",
            "battery"
        )
    }
}
