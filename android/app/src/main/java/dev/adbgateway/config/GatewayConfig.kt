package dev.adbgateway.config

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom

@Serializable
data class GatewayConfig(
    val hubWsUrl: String = "",
    val deviceName: String = "",
    val deviceToken: String = "",
    val hubAuthToken: String = "",
    val autoStartOnBoot: Boolean = false,
    @Deprecated("Replaced by capabilities matrix in v0.4.1; kept for legacy JSON deserialization")
    val guardrailPolicy: String = "off",
    val capabilities: CapabilityToggles = CapabilityToggles(),
    val mcpServerEnabled: Boolean = true,
    val apiServerEnabled: Boolean = false,
    val apiCapabilities: CapabilityToggles = CapabilityToggles.allEnabled(),
    val activeChannel: String = CHANNEL_LAN, // "lan" | "remote"
    val lanEnabled: Boolean = true,
    val remoteEnabled: Boolean = false,
    val lanPort: Int = 8765,
    val lanToken: String = "",
    val onboardingCompleted: Boolean = false,
    val defaultHubHttpUrl: String = "https://adb-gw.elsewhere.dpdns.org",
    val overlayHaloEnabled: Boolean = true,
    val actionFeedbackEnabled: Boolean = true,
    val virtualDisplayPipEnabled: Boolean = true,
    val allowedFileRoots: List<String> = listOf("/sdcard/Download", "/sdcard/Pictures", "/sdcard/Documents")
) {
    fun isLanMode(): Boolean = activeChannel != CHANNEL_REMOTE

    fun isRemoteMode(): Boolean = activeChannel == CHANNEL_REMOTE

    fun effectiveRemoteToken(): String {
        val explicit = hubAuthToken.trim()
        if (explicit.isNotBlank() && !explicit.startsWith(LEGACY_DEVICE_TOKEN_PREFIX)) return explicit
        val fallback = deviceToken.trim()
        // Never emit a legacy per-device WS enroll token (gd_dev_*) as a Hub MCP/REST client token;
        // Hub /mcp and /api/v1 only accept HUB_AUTH_TOKEN or an OAuth 2.1 access token.
        return if (fallback.startsWith(LEGACY_DEVICE_TOKEN_PREFIX)) "" else fallback
    }

    fun isRemoteConfigured(): Boolean =
        (hubWsUrl.startsWith("ws://") || hubWsUrl.startsWith("wss://")) &&
            deviceName.isNotBlank() &&
            deviceToken.isNotBlank()

    fun shouldRunLanSocket(): Boolean = isLanMode()

    fun isConfigured(): Boolean = isLanMode() || isRemoteConfigured()

    fun withChannel(channel: String): GatewayConfig {
        val normalized = if (channel == CHANNEL_REMOTE) CHANNEL_REMOTE else CHANNEL_LAN
        return copy(
            activeChannel = normalized,
            lanEnabled = normalized == CHANNEL_LAN,
            remoteEnabled = normalized == CHANNEL_REMOTE
        )
    }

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

    companion object {
        const val CHANNEL_LAN = "lan"
        const val CHANNEL_REMOTE = "remote"
        const val LEGACY_DEVICE_TOKEN_PREFIX = "gd_dev_"
    }
}

class GatewayConfigStore(context: Context) {
    private val appContext = context.applicationContext ?: context
    private val prefs = appContext.getSharedPreferences("adb_gateway_v3_cfg", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val secureRandom = SecureRandom()

    private val _config = MutableStateFlow(load())
    val config: StateFlow<GatewayConfig> = _config.asStateFlow()

    private fun generateLanToken(): String {
        val bytes = ByteArray(12)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun load(): GatewayConfig {
        val raw = prefs.getString("config_json", null)
        val parsed = if (raw != null) {
            runCatching { json.decodeFromString<GatewayConfig>(raw) }.getOrElse { GatewayConfig() }
        } else {
            GatewayConfig()
        }
        var updated = parsed
        if (updated.deviceName.isBlank()) {
            updated = updated.copy(deviceName = DeviceNameResolver.resolveDefaultName(appContext))
        }
        if (updated.lanToken.isBlank()) {
            updated = updated.copy(lanToken = generateLanToken())
        }
        // Migrate legacy dual-toggle configs cleanly to single-choice activeChannel
        if (raw != null && !raw.contains("\"activeChannel\"")) {
            val migrated = if (updated.remoteEnabled && !updated.lanEnabled) {
                GatewayConfig.CHANNEL_REMOTE
            } else {
                GatewayConfig.CHANNEL_LAN
            }
            updated = updated.withChannel(migrated)
        }
        if (raw == null || updated != parsed) {
            prefs.edit().putString("config_json", json.encodeToString(updated)).apply()
        }
        return updated
    }

    fun save(updated: GatewayConfig) {
        prefs.edit().putString("config_json", json.encodeToString(updated)).apply()
        _config.value = updated
    }

    fun setActiveChannel(channel: String): GatewayConfig {
        val updated = _config.value.withChannel(channel)
        save(updated)
        return updated
    }

    fun setCapability(id: CapabilityId, enabled: Boolean): GatewayConfig {
        val current = _config.value
        val updated = current.copy(capabilities = current.capabilities.withEnabled(id, enabled))
        save(updated)
        return updated
    }

    fun setApiCapability(id: CapabilityId, enabled: Boolean): GatewayConfig {
        val current = _config.value
        val updated = current.copy(apiCapabilities = current.apiCapabilities.withEnabled(id, enabled))
        save(updated)
        return updated
    }

    fun setAllApiCapabilities(enabled: Boolean): GatewayConfig {
        val current = _config.value
        val updated = current.copy(
            apiCapabilities = if (enabled) CapabilityToggles.allEnabled() else CapabilityToggles.allDisabled()
        )
        save(updated)
        return updated
    }

    fun setMcpServerEnabled(enabled: Boolean): GatewayConfig {
        val current = _config.value
        val updated = current.copy(mcpServerEnabled = enabled)
        save(updated)
        return updated
    }

    fun setApiServerEnabled(enabled: Boolean): GatewayConfig {
        val current = _config.value
        val updated = current.copy(apiServerEnabled = enabled)
        save(updated)
        return updated
    }

    fun regenerateLanToken(): GatewayConfig {
        val updated = _config.value.copy(lanToken = generateLanToken())
        save(updated)
        return updated
    }

    fun resetDefaultDeviceName(): GatewayConfig {
        val updated = _config.value.copy(deviceName = DeviceNameResolver.resolveDefaultName(appContext))
        save(updated)
        return updated
    }

    fun importFromPairingText(rawText: String): Result<GatewayConfig> {
        val trimmed = rawText.trim()
        if (trimmed.startsWith("{")) {
            return runCatching {
                val parsed = json.decodeFromString<GatewayConfig>(trimmed)
                val normalized = parsed.copy(
                    deviceName = parsed.deviceName.ifBlank { DeviceNameResolver.resolveDefaultName(appContext) },
                    lanToken = parsed.lanToken.ifBlank { generateLanToken() }
                )
                save(normalized)
                normalized
            }
        }
        return runCatching {
            val uri = Uri.parse(trimmed)
            require(uri.scheme == "adbgw" && uri.host == "pair") {
                "无效配对链接"
            }
            val hub = uri.getQueryParameter("hub")?.trim().orEmpty()
            val token = uri.getQueryParameter("token")?.trim().orEmpty()
            val name = uri.getQueryParameter("name")?.trim().orEmpty().ifBlank { _config.value.deviceName }
            require(hub.startsWith("ws://") || hub.startsWith("wss://")) { "缺少有效的 Hub 地址" }
            require(token.isNotBlank()) { "缺少密钥" }
            val updated = _config.value.copy(hubWsUrl = hub, deviceToken = token, deviceName = name)
            save(updated)
            updated
        }
    }
}
