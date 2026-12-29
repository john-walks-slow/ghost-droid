package dev.adbgateway.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.config.ClientSnippetBuilder
import dev.adbgateway.config.McpClientKind
import dev.adbgateway.ui.theme.GhostVectors
import dev.adbgateway.ui.theme.copyToClipboard
import dev.adbgateway.ui.theme.ghostOnWarningColor
import dev.adbgateway.ui.theme.ghostOnWarningContainer
import dev.adbgateway.ui.theme.ghostWarningColor
import dev.adbgateway.ui.theme.ghostWarningContainer
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(
    snackbarHostState: SnackbarHostState,
    initialTab: Int = 0,
    onBack: () -> Unit
) {
    val app = AdbGatewayApp.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by app.configStore.config.collectAsState()
    val lanStatus by app.lanMcpServer.status.collectAsState()

    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    var selectedClient by remember { mutableStateOf(McpClientKind.UNIVERSAL_JSON) }
    var multiDeviceRoot by remember { mutableStateOf(false) }

    val isRemote = cfg.isRemoteMode()
    val remoteToken = cfg.effectiveRemoteToken().ifBlank { "<HUB_AUTH_TOKEN>" }
    val serverName = cfg.deviceName.ifBlank { "ghostdroid" }
    val mcpUrl = if (isRemote) {
        ClientSnippetBuilder.deriveRemoteMcpUrl(
            hubWsUrl = cfg.hubWsUrl,
            deviceName = serverName,
            multiDeviceRoot = multiDeviceRoot
        )
    } else {
        lanStatus.mcpUrl.ifBlank { "http://<手机IP>:${cfg.lanPort}/mcp" }
    }
    val mcpToken = if (isRemote) remoteToken else cfg.lanToken
    val mcpSnippet = ClientSnippetBuilder.buildSnippet(
        client = selectedClient,
        serverName = if (isRemote) {
            if (multiDeviceRoot) "ghostdroid-hub" else "$serverName-remote"
        } else {
            serverName
        },
        mcpUrl = mcpUrl,
        bearerToken = mcpToken
    )

    val apiBaseUrl = if (isRemote) {
        ClientSnippetBuilder.deriveRemoteApiUrl(cfg.hubWsUrl, serverName)
    } else {
        val host = lanStatus.ipAddress.ifBlank { "<手机IP>" }
        val port = if (lanStatus.port > 0) lanStatus.port else cfg.lanPort
        "http://$host:$port/api/v1"
    }
    val apiToken = if (isRemote) remoteToken else cfg.lanToken
    val restSnippet = ClientSnippetBuilder.buildRestQuickstart(apiBaseUrl, apiToken)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("接入") },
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
        ) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("MCP") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("REST API / Skill") }
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (selectedTab == 0) {
                    if (!cfg.mcpServerEnabled) {
                        DisabledInterfaceBanner(
                            title = "MCP 已关闭",
                            subtitle = "开启后 AI 客户端才能连接",
                            buttonLabel = "开启 MCP",
                            onEnable = {
                                app.configStore.setMcpServerEnabled(true)
                                scope.launch { snackbarHostState.showSnackbar("已开启 MCP") }
                            }
                        )
                    }

                    if (isRemote) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = !multiDeviceRoot,
                                onClick = { multiDeviceRoot = false },
                                label = { Text("本机直连") }
                            )
                            FilterChip(
                                selected = multiDeviceRoot,
                                onClick = { multiDeviceRoot = true },
                                label = { Text("多设备总入口") }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val availableClients = if (isRemote) {
                            McpClientKind.entries
                        } else {
                            McpClientKind.entries.filter { it != McpClientKind.WEB_OAUTH }
                        }
                        availableClients.forEach { client ->
                            FilterChip(
                                selected = selectedClient == client,
                                onClick = { selectedClient = client },
                                label = { Text(client.label) }
                            )
                        }
                    }

                    Text(
                        text = selectedClient.hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    ConnectCodeCard(code = mcpSnippet)

                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            copyToClipboard(ctx, "GhostDroid MCP", mcpSnippet)
                            scope.launch { snackbarHostState.showSnackbar("已复制配置") }
                        }
                    ) {
                        Icon(GhostVectors.Copy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("复制配置")
                    }
                } else {
                    if (!cfg.apiServerEnabled) {
                        DisabledInterfaceBanner(
                            title = "REST API 已关闭",
                            subtitle = "开启后 Skill 与 HTTP 客户端才能调用",
                            buttonLabel = "开启 REST API",
                            onEnable = {
                                app.configStore.setApiServerEnabled(true)
                                scope.launch { snackbarHostState.showSnackbar("已开启 REST API") }
                            }
                        )
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    modifier = Modifier.size(36.dp),
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = GhostVectors.Download,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Column {
                                    Text(
                                        text = "GhostDroid Skill",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "下载后解压至客户端 skills 目录",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            ConnectCodeCard(code = ClientSnippetBuilder.SKILL_DOWNLOAD_URL)

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        copyToClipboard(ctx, "GhostDroid Skill URL", ClientSnippetBuilder.SKILL_DOWNLOAD_URL)
                                        scope.launch { snackbarHostState.showSnackbar("已复制下载地址") }
                                    }
                                ) {
                                    Icon(GhostVectors.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("复制地址")
                                }
                                FilledTonalButton(
                                    onClick = {
                                        runCatching {
                                            ctx.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse(ClientSnippetBuilder.SKILL_DOWNLOAD_URL))
                                            )
                                        }.onFailure {
                                            scope.launch { snackbarHostState.showSnackbar("无法打开浏览器") }
                                        }
                                    }
                                ) {
                                    Icon(GhostVectors.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("下载")
                                }
                            }
                        }
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "环境变量",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            ConnectCodeCard(code = restSnippet)
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    copyToClipboard(ctx, "GhostDroid REST API", restSnippet)
                                    scope.launch { snackbarHostState.showSnackbar("已复制命令") }
                                }
                            ) {
                                Icon(GhostVectors.Copy, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("复制命令")
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun DisabledInterfaceBanner(
    title: String,
    subtitle: String,
    buttonLabel: String,
    onEnable: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = ghostWarningContainer()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    modifier = Modifier.size(38.dp),
                    shape = CircleShape,
                    color = ghostWarningColor().copy(alpha = 0.14f)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = ghostWarningColor(),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = ghostOnWarningContainer()
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = ghostOnWarningContainer().copy(alpha = 0.8f)
                    )
                }
            }
            Button(
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ghostWarningColor(),
                    contentColor = ghostOnWarningColor()
                ),
                onClick = onEnable
            ) {
                Text(buttonLabel)
            }
        }
    }
}

@Composable
private fun ConnectCodeCard(code: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest
    ) {
        Text(
            text = code,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(12.dp)
        )
    }
}
