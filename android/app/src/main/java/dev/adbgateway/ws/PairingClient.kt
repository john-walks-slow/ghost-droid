package dev.adbgateway.ws

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class RedeemedConfig(
    val wsUrl: String,
    val deviceToken: String,
    val deviceName: String,
    val hubUrl: String
)

class PairingClient(private val okHttpClient: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun redeemCode(
        hubHttpUrl: String,
        code: String,
        deviceName: String
    ): Result<RedeemedConfig> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = hubHttpUrl.trim().trimEnd('/')
            require(baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) {
                "Invalid Hub HTTP URL: must start with http:// or https://"
            }
            val cleanCode = code.trim()
            require(cleanCode.isNotEmpty()) { "Pairing code must not be empty" }
            val cleanName = deviceName.trim()

            val payload = buildJsonObject {
                put("code", cleanCode)
                put("device_name", cleanName)
            }.toString()

            val request = Request.Builder()
                .url("$baseUrl/pair/redeem")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                val obj = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
                if (!response.isSuccessful) {
                    val serverErr = obj?.get("error")?.jsonPrimitive?.contentOrNull
                    error(serverErr?.ifBlank { null } ?: "Pairing failed with HTTP ${response.code}")
                }
                requireNotNull(obj) { "Invalid JSON response from Hub" }
                val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
                if (!ok) {
                    val serverErr = obj["error"]?.jsonPrimitive?.contentOrNull ?: "Pairing rejected by Hub"
                    error(serverErr)
                }
                val wsUrl = obj["ws_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val deviceToken = obj["device_token"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val outDeviceName = obj["device_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    .ifBlank { cleanName }
                val outHubUrl = obj["hub_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    .ifBlank { baseUrl }
                require(wsUrl.isNotBlank()) { "Hub response missing ws_url" }
                require(deviceToken.isNotBlank()) { "Hub response missing device_token" }
                RedeemedConfig(
                    wsUrl = wsUrl,
                    deviceToken = deviceToken,
                    deviceName = outDeviceName,
                    hubUrl = outHubUrl
                )
            }
        }
    }
}
