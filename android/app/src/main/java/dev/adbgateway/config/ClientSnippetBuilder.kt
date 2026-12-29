package dev.adbgateway.config

import android.net.Uri
import java.net.URLEncoder

enum class McpClientKind(val label: String, val hint: String) {
    WEB_OAUTH("Claude / ChatGPT 网页", "在网页端添加 Custom Connector，填入此地址后输入 HUB_AUTH_TOKEN 完成 OAuth 授权"),
    UNIVERSAL_JSON("Cursor / 通用", "写入 MCP 客户端配置文件"),
    CLAUDE_CODE("Claude Code", "在终端运行此命令"),
    CODEX("Codex CLI", "添加到 ~/.codex/config.toml"),
    GEMINI_CLI("Gemini CLI", "添加到 ~/.gemini/settings.json")
}

object ClientSnippetBuilder {
    const val DOCS_BASE_URL = "https://github.com/john-walks-slow/ghost-droid"
    const val DOCS_HUB_DEPLOY_URL = "https://github.com/john-walks-slow/ghost-droid#readme"
    const val DOCS_LAN_URL = "https://github.com/john-walks-slow/ghost-droid#readme"
    const val SKILL_DOWNLOAD_URL =
        "https://github.com/john-walks-slow/ghost-droid/releases/latest/download/ghostdroid-api-skill.zip"

    /**
     * Accepts any user-entered Hub URL (`https://my-hub.workers.dev`, `my-hub.workers.dev`,
     * `http://192.168.1.5:8765`, or `wss://my-hub.workers.dev/agent/ws`) and normalizes it
     * to a WebSocket endpoint (`wss://<host>/agent/ws` or `ws://<host>:<port>/agent/ws`).
     */
    fun normalizeHubWsUrl(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return null
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val uri = runCatching { Uri.parse(withScheme) }.getOrNull() ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val wsScheme = when (uri.scheme?.lowercase()) {
            "http", "ws" -> "ws"
            "https", "wss" -> "wss"
            else -> return null
        }
        val portPart = uri.port.takeIf { it > 0 && it != 80 && it != 443 }?.let { ":$it" }.orEmpty()
        return "$wsScheme://$host$portPart/agent/ws"
    }

    fun deriveRemoteHost(hubWsUrl: String): String {
        val trimmed = hubWsUrl.trim()
        if (trimmed.isBlank()) return ""
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
        return uri?.host?.takeIf { it.isNotBlank() }.orEmpty()
    }

    private fun deriveRemoteOrigin(hubWsUrl: String): String? {
        val trimmed = hubWsUrl.trim()
        if (trimmed.isBlank()) return null
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
        val scheme = when (uri.scheme?.lowercase()) {
            "ws" -> "http"
            else -> "https"
        }
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val portPart = uri.port.takeIf { it > 0 && it != 80 && it != 443 }?.let { ":$it" }.orEmpty()
        return "$scheme://$host$portPart"
    }

    /**
     * Derives the Remote MCP endpoint URL.
     * - When [deviceName] is provided and [multiDeviceRoot] is false, returns `/d/<device>/mcp`
     *   (direct transparent passthrough to this phone's engine, zero ambiguity with multiple devices).
     * - When [multiDeviceRoot] is true (or [deviceName] is blank), returns `/mcp`
     *   (Hub multi-device root exposing `list_devices` + `device_id` routing across all paired phones).
     */
    fun deriveRemoteMcpUrl(
        hubWsUrl: String,
        deviceName: String = "",
        multiDeviceRoot: Boolean = false
    ): String {
        val origin = deriveRemoteOrigin(hubWsUrl) ?: return "https://<YOUR_HUB>/mcp"
        val cleanName = deviceName.trim()
        return if (!multiDeviceRoot && cleanName.isNotEmpty()) {
            val encoded = URLEncoder.encode(cleanName, "UTF-8").replace("+", "%20")
            "$origin/d/$encoded/mcp"
        } else {
            "$origin/mcp"
        }
    }

    fun deriveRemoteApiUrl(hubWsUrl: String, deviceName: String = ""): String {
        val origin = deriveRemoteOrigin(hubWsUrl) ?: return "https://<YOUR_HUB>/api/v1"
        val cleanName = deviceName.trim()
        return if (cleanName.isNotEmpty()) {
            val encoded = URLEncoder.encode(cleanName, "UTF-8").replace("+", "%20")
            "$origin/api/v1/devices/$encoded"
        } else {
            "$origin/api/v1"
        }
    }

    private fun shellSingleQuote(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"

    fun buildRestQuickstart(baseUrl: String, token: String): String = buildString {
        appendLine("export GHOSTDROID_URL=${shellSingleQuote(baseUrl)}")
        appendLine("export GHOSTDROID_TOKEN=${shellSingleQuote(token)}")
        appendLine()
        appendLine("curl -H \"Authorization: Bearer \$GHOSTDROID_TOKEN\" \\")
        appendLine("  \"\$GHOSTDROID_URL/tools\"")
    }

    fun buildSnippet(
        client: McpClientKind,
        serverName: String,
        mcpUrl: String,
        bearerToken: String
    ): String {
        val safeName = serverName.trim().ifBlank { "ghostdroid" }
            .lowercase()
            .replace(Regex("[^a-z0-9_-]"), "-")
        return when (client) {
            McpClientKind.WEB_OAUTH -> mcpUrl

            McpClientKind.UNIVERSAL_JSON -> """
                {
                  "mcpServers": {
                    "$safeName": {
                      "type": "http",
                      "url": "$mcpUrl",
                      "headers": {
                        "Authorization": "Bearer $bearerToken"
                      }
                    }
                  }
                }
            """.trimIndent()

            McpClientKind.CLAUDE_CODE ->
                "claude mcp add --transport http $safeName ${shellSingleQuote(mcpUrl)} --header ${shellSingleQuote("Authorization: Bearer $bearerToken")}"

            McpClientKind.CODEX -> """
                [mcp_servers.$safeName]
                url = "$mcpUrl"
                http_headers = { "Authorization" = "Bearer $bearerToken" }
            """.trimIndent()

            McpClientKind.GEMINI_CLI -> """
                {
                  "mcpServers": {
                    "$safeName": {
                      "httpUrl": "$mcpUrl",
                      "headers": {
                        "Authorization": "Bearer $bearerToken"
                      }
                    }
                  }
                }
            """.trimIndent()
        }
    }
}
