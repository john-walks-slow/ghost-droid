package dev.adbgateway.config

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class GatewayConfig(
    val hubWsUrl: String = "",
    val deviceName: String = "phone",
    val deviceToken: String = "",
    val autoStartOnBoot: Boolean = false,
    val guardrailPolicy: String = "off" // off | standard | strict
) {
    fun isConfigured(): Boolean =
        (hubWsUrl.startsWith("ws://") || hubWsUrl.startsWith("wss://")) &&
            deviceName.isNotBlank() &&
            deviceToken.isNotBlank()

    fun toPairingUri(): String =
        Uri.Builder()
            .scheme("adbgw")
            .authority("pair")
            .appendQueryParameter("v", "1")
            .appendQueryParameter("hub", hubWsUrl.trim())
            .appendQueryParameter("token", deviceToken.trim())
            .appendQueryParameter("name", deviceName.trim())
            .build()
            .toString()
}

class GatewayConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("adb_gateway_v3_cfg", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    private val _config = MutableStateFlow(load())
    val config: StateFlow<GatewayConfig> = _config.asStateFlow()

    private fun load(): GatewayConfig {
        val raw = prefs.getString("config_json", null)
        return if (raw != null) {
            runCatching { json.decodeFromString<GatewayConfig>(raw) }.getOrElse { GatewayConfig() }
        } else {
            val initial = GatewayConfig()
            prefs.edit().putString("config_json", json.encodeToString(initial)).apply()
            initial
        }
    }

    fun save(updated: GatewayConfig) {
        prefs.edit().putString("config_json", json.encodeToString(updated)).apply()
        _config.value = updated
    }

    fun importFromPairingText(rawText: String): Result<GatewayConfig> {
        val trimmed = rawText.trim()
        if (trimmed.startsWith("{")) {
            return runCatching {
                val parsed = json.decodeFromString<GatewayConfig>(trimmed)
                save(parsed)
                parsed
            }
        }
        return runCatching {
            val uri = Uri.parse(trimmed)
            require(uri.scheme == "adbgw" && uri.host == "pair") {
                "无效配对码：请粘贴 adbgw://pair?v=1&hub=...&token=...&name=..."
            }
            val hub = uri.getQueryParameter("hub")?.trim().orEmpty()
            val token = uri.getQueryParameter("token")?.trim().orEmpty()
            val name = uri.getQueryParameter("name")?.trim().orEmpty().ifBlank { _config.value.deviceName }
            require(hub.startsWith("ws://") || hub.startsWith("wss://")) { "配对码缺少有效的 ws:// 或 wss:// Hub 地址" }
            require(token.isNotBlank()) { "配对码缺少 token" }
            val updated = _config.value.copy(hubWsUrl = hub, deviceToken = token, deviceName = name)
            save(updated)
            updated
        }
    }
}
