package dev.adbgateway.config

import android.net.Uri

enum class McpClientKind(val label: String, val hint: String) {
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

    fun deriveRemoteHost(hubWsUrl: String): String {
        val trimmed = hubWsUrl.trim()
        if (trimmed.isBlank()) return ""
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
        return uri?.host?.takeIf { it.isNotBlank() }.orEmpty()
    }

    fun deriveRemoteMcpUrl(hubWsUrl: String): String {
        val trimmed = hubWsUrl.trim()
        if (trimmed.isBlank()) return "https://<YOUR_HUB>/mcp"
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
        val scheme = when (uri?.scheme?.lowercase()) {
            "ws" -> "http"
            else -> "https"
        }
        val host = uri?.host?.takeIf { it.isNotBlank() } ?: return "https://<YOUR_HUB>/mcp"
        val portPart = uri.port.takeIf { it > 0 && it != 80 && it != 443 }?.let { ":$it" }.orEmpty()
        return "$scheme://$host$portPart/mcp"
    }

    fun deriveRemoteApiUrl(hubWsUrl: String): String {
        val trimmed = hubWsUrl.trim()
        if (trimmed.isBlank()) return "https://<YOUR_HUB>/api/v1"
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
        val scheme = when (uri?.scheme?.lowercase()) {
            "ws" -> "http"
            else -> "https"
        }
        val host = uri?.host?.takeIf { it.isNotBlank() } ?: return "https://<YOUR_HUB>/api/v1"
        val portPart = uri.port.takeIf { it > 0 && it != 80 && it != 443 }?.let { ":$it" }.orEmpty()
        return "$scheme://$host$portPart/api/v1"
    }

    fun buildRestQuickstart(baseUrl: String, token: String): String = buildString {
        appendLine("export GHOSTDROID_URL=\"$baseUrl\"")
        appendLine("export GHOSTDROID_TOKEN=\"$token\"")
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
                "claude mcp add --transport http $safeName $mcpUrl --header \"Authorization: Bearer $bearerToken\""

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
