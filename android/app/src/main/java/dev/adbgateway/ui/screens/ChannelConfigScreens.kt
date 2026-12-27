package dev.adbgateway.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.config.ClientSnippetBuilder
import dev.adbgateway.config.McpClientKind
import dev.adbgateway.lan.LanState
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.ui.theme.GhostVectors
import dev.adbgateway.ui.theme.SettingsSectionHeader
import dev.adbgateway.ws.WssState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanConfigScreen(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit
) {
    val app = AdbGatewayApp.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by app.configStore.config.collectAsState()
    val lanStatus by app.lanMcpServer.status.collectAsState()

    var selectedClient by remember { mutableStateOf(McpClientKind.UNIVERSAL_JSON) }
    var portInput by remember(cfg.lanPort) { mutableStateOf(cfg.lanPort.toString()) }

    val lanUrl = lanStatus.mcpUrl.ifBlank { "http://<手机局域网IP>:${cfg.lanPort}/mcp" }
    val snippet = ClientSnippetBuilder.buildSnippet(
        client = selectedClient,
        serverName = cfg.deviceName.ifBlank { "ghostdroid" },
        mcpUrl = lanUrl,
        bearerToken = cfg.lanToken
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text("局域网直连配置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val isRunning = lanStatus.state == LanState.RUNNING
            StatusBanner(
                positive = isRunning,
                text = when (lanStatus.state) {
                    LanState.RUNNING -> "正在监听 $lanUrl（同一 Wi-Fi 下低延迟直连）"
                    LanState.STARTING -> "正在启动局域网监听…"
                    LanState.ERROR -> "启动异常：${lanStatus.error ?: "请检查 Wi-Fi 与端口"}"
                    LanState.STOPPED -> "局域网直连已暂停，可在首页重新开启"
                }
            )

            SettingsSectionHeader("选择你的 AI 客户端")
            ClientSelectorRow(
                selected = selectedClient,
                onSelect = { selectedClient = it }
            )
            Text(
                text = selectedClient.hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            CodePreviewBox(code = snippet)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    modifier = Modifier.weight(1f),
                    onClick = {
                        copyToClipboard(ctx, "GhostDroid LAN MCP", snippet)
                        scope.launch { snackbarHostState.showSnackbar("已复制 ${selectedClient.label} 配置") }
                    }
                ) {
                    Icon(GhostVectors.Copy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("复制配置")
                }
                FilledTonalButton(
                    onClick = { openExternalUrl(ctx, ClientSnippetBuilder.DOCS_LAN_URL, scope, snackbarHostState) }
                ) {
                    Text("查看文档")
                }
            }

            SettingsSectionHeader("连接参数")
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { portInput = it.filter(Char::isDigit).take(5) },
                            label = { Text("监听端口") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            onClick = {
                                val parsed = portInput.toIntOrNull()
                                if (parsed == null || parsed !in 1024..65535) {
                                    scope.launch { snackbarHostState.showSnackbar("端口需在 1024–65535 之间") }
                                } else {
                                    val updated = cfg.copy(lanPort = parsed)
                                    app.configStore.save(updated)
                                    if (updated.lanEnabled) {
                                        app.lanMcpServer.stop()
                                        app.lanMcpServer.start(updated)
                                    }
                                    scope.launch { snackbarHostState.showSnackbar("已更新端口为 $parsed") }
                                }
                            }
                        ) {
                            Text("保存")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "本地接入密钥 (Bearer Token)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = cfg.lanToken.take(8) + "••••••••",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(
                            onClick = {
                                val updated = app.configStore.regenerateLanToken()
                                if (updated.lanEnabled) {
                                    app.lanMcpServer.stop()
                                    app.lanMcpServer.start(updated)
                                }
                                scope.launch { snackbarHostState.showSnackbar("已轮换局域网密钥") }
                            }
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("轮换密钥")
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteConfigScreen(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit
) {
    val app = AdbGatewayApp.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by app.configStore.config.collectAsState()
    val wssState by app.wssClient.state.collectAsState()
    val wssError by app.wssClient.lastError.collectAsState()

    var hubWsUrl by remember(cfg.hubWsUrl) { mutableStateOf(cfg.hubWsUrl) }
    var deviceToken by remember(cfg.deviceToken) { mutableStateOf(cfg.deviceToken) }
    var deviceName by remember(cfg.deviceName) { mutableStateOf(cfg.deviceName) }
    var selectedClient by remember { mutableStateOf(McpClientKind.UNIVERSAL_JSON) }
    var hubExplainerExpanded by remember { mutableStateOf(false) }

    val remoteMcpUrl = ClientSnippetBuilder.deriveRemoteMcpUrl(hubWsUrl.ifBlank { cfg.hubWsUrl })
    val snippet = ClientSnippetBuilder.buildSnippet(
        client = selectedClient,
        serverName = "${deviceName.ifBlank { "ghostdroid" }}-remote",
        mcpUrl = remoteMcpUrl,
        bearerToken = "<你的 Hub MCP_API_KEY>"
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text("远程中转配置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val isConnected = wssState == WssState.ONLINE
            StatusBanner(
                positive = isConnected,
                text = when {
                    !cfg.isRemoteConfigured() -> "尚未配置中转服务，请填写下方地址与接入密钥"
                    wssState == WssState.ONLINE -> "已连接到中转服务 · 设备标识 ${cfg.deviceName}"
                    wssState == WssState.CONNECTING -> "正在连接中转服务…"
                    wssState == WssState.ERROR -> "连接异常：${wssError ?: "请检查地址与密钥"}"
                    else -> "远程中转已暂停"
                }
            )

            SettingsSectionHeader("中转服务参数")
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = hubWsUrl,
                        onValueChange = { hubWsUrl = it },
                        label = { Text("中转服务 WSS 地址") },
                        placeholder = { Text("wss://your-hub.example.com/agent/ws") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = deviceToken,
                        onValueChange = { deviceToken = it },
                        label = { Text("设备接入密钥 (Device Token)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it },
                        label = { Text("设备标识 (Device Slug)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val trimmedUrl = hubWsUrl.trim()
                                val trimmedToken = deviceToken.trim()
                                val trimmedName = deviceName.trim().ifBlank { cfg.deviceName }
                                if (!(trimmedUrl.startsWith("ws://") || trimmedUrl.startsWith("wss://")) || trimmedToken.isBlank()) {
                                    scope.launch { snackbarHostState.showSnackbar("请填写有效的 wss:// 地址与接入密钥") }
                                    return@Button
                                }
                                val updated = cfg.copy(
                                    hubWsUrl = trimmedUrl,
                                    deviceToken = trimmedToken,
                                    deviceName = trimmedName,
                                    remoteEnabled = true
                                )
                                app.configStore.save(updated)
                                GatewayForegroundService.start(ctx)
                                app.wssClient.start(updated)
                                scope.launch { snackbarHostState.showSnackbar("已保存并连接远程中转") }
                            }
                        ) {
                            Text("保存并连接")
                        }
                        FilledTonalButton(
                            onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val text = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                                app.configStore.importFromPairingText(text).onSuccess { imported ->
                                    val updated = imported.copy(remoteEnabled = true)
                                    app.configStore.save(updated)
                                    GatewayForegroundService.start(ctx)
                                    app.wssClient.start(updated)
                                    scope.launch { snackbarHostState.showSnackbar("已导入并连接：${updated.deviceName}") }
                                }.onFailure { err ->
                                    scope.launch { snackbarHostState.showSnackbar(err.message ?: "剪贴板中无有效配对链接") }
                                }
                            }
                        ) {
                            Text("粘贴导入")
                        }
                    }
                }
            }

            // Plain-Chinese collapsible Hub explainer
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize()
                    .clickable { hubExplainerExpanded = !hubExplainerExpanded },
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "什么是中转服务 (Hub)？",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Icon(
                            imageVector = if (hubExplainerExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (hubExplainerExpanded) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "当手机与电脑不在同一个 Wi-Fi 时，可通过你部署在公网（如 Cloudflare Workers）的轻量中转服务转发 MCP 请求。手机主动发起加密 WSS 连接，无需公网 IP 或端口映射；AI 客户端直接连接中转服务的 /mcp 地址即可跨网控制手机。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            SettingsSectionHeader("AI 客户端接入配置")
            ClientSelectorRow(
                selected = selectedClient,
                onSelect = { selectedClient = it }
            )
            Text(
                text = selectedClient.hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            CodePreviewBox(code = snippet)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    modifier = Modifier.weight(1f),
                    onClick = {
                        copyToClipboard(ctx, "GhostDroid Remote MCP", snippet)
                        scope.launch { snackbarHostState.showSnackbar("已复制 ${selectedClient.label} 配置模板") }
                    }
                ) {
                    Icon(GhostVectors.Copy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("复制配置")
                }
                FilledTonalButton(
                    onClick = { openExternalUrl(ctx, ClientSnippetBuilder.DOCS_HUB_DEPLOY_URL, scope, snackbarHostState) }
                ) {
                    Text("部署文档")
                }
            }

            if (cfg.isRemoteConfigured()) {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val updated = cfg.copy(hubWsUrl = "", deviceToken = "", remoteEnabled = false)
                        app.configStore.save(updated)
                        app.wssClient.stop()
                        if (!updated.lanEnabled) {
                            GatewayForegroundService.stop(ctx)
                        }
                        scope.launch { snackbarHostState.showSnackbar("已清除远程中转配置") }
                    }
                ) {
                    Text("清除远程配置")
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun StatusBanner(positive: Boolean, text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = if (positive) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (positive) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (positive) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

@Composable
private fun ClientSelectorRow(
    selected: McpClientKind,
    onSelect: (McpClientKind) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        McpClientKind.entries.forEach { client ->
            FilterChip(
                selected = selected == client,
                onClick = { onSelect(client) },
                label = { Text(client.label) }
            )
        }
    }
}

@Composable
private fun CodePreviewBox(code: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest
    ) {
        Text(
            text = code,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(14.dp)
        )
    }
}

private fun copyToClipboard(ctx: Context, label: String, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun openExternalUrl(
    ctx: Context,
    url: String,
    scope: kotlinx.coroutines.CoroutineScope,
    snackbarHostState: SnackbarHostState
) {
    runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.onFailure {
        scope.launch { snackbarHostState.showSnackbar("无法打开浏览器：$url") }
    }
}
