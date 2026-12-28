package dev.adbgateway.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.config.ClientSnippetBuilder
import dev.adbgateway.config.McpClientKind
import dev.adbgateway.lan.LanState
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.CapabilityIcon
import dev.adbgateway.ui.theme.GhostVectors
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.SettingsGroupCard
import dev.adbgateway.ui.theme.SettingsSectionHeader
import dev.adbgateway.ws.WssState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    snackbarHostState: SnackbarHostState,
    onNavigateToDisplay: () -> Unit,
    onNavigateToCapabilities: () -> Unit,
    onNavigateToAppFunctions: () -> Unit,
    onOpenLanConfig: () -> Unit,
    onOpenRemoteConfig: () -> Unit,
    onOpenApiConfig: () -> Unit = {}
) {
    val app = AdbGatewayApp.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    val cfg by app.configStore.config.collectAsState()
    val shizukuState by app.shizukuManager.state.collectAsState()
    val wssState by app.wssClient.state.collectAsState()
    val lanStatus by app.lanMcpServer.status.collectAsState()
    val running by GatewayForegroundService.running.collectAsState()

    val anyChannelOn = cfg.lanEnabled || cfg.remoteEnabled || cfg.apiServerEnabled
    val shizukuReady = shizukuState == ShizukuState.CONNECTED
    val enabledCapsCount = cfg.capabilities.enabledCount()
    val apiEnabledCapsCount = cfg.apiCapabilities.enabledCount()
    val totalCapsCount = CapabilityId.entries.size

    val headerSubtitle = when {
        anyChannelOn && shizukuReady -> "服务运行中 · Shizuku 已授权"
        anyChannelOn -> "服务运行中 · 等待 Shizuku 授权"
        shizukuReady -> "待机中 · 开启任一通道即自动运行"
        else -> "待机中 · 请先授权 Shizuku"
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "GhostDroid",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (anyChannelOn && shizukuReady) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Text(
                                text = headerSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (anyChannelOn && shizukuReady) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                },
                scrollBehavior = scrollBehavior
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
            // Shizuku status banner when not connected
            if (!shizukuReady) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when (shizukuState) {
                                    ShizukuState.NOT_RUNNING -> "Shizuku 未运行"
                                    ShizukuState.PERMISSION_REQUIRED -> "需要授权 Shizuku"
                                    ShizukuState.BINDING -> "正在连接 Shizuku…"
                                    ShizukuState.CONNECTED -> "Shizuku 已授权"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = "屏幕操控与 Shell 能力依赖 Shizuku 服务",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                            )
                        }
                        if (shizukuState == ShizukuState.PERMISSION_REQUIRED) {
                            FilledTonalButton(onClick = { app.shizukuManager.requestPermission() }) {
                                Text("授权")
                            }
                        } else {
                            TextButton(onClick = { app.shizukuManager.refreshState() }) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("刷新")
                            }
                        }
                    }
                }
            }

            SettingsSectionHeader("接入通道")

            // Channel 1: LAN Direct (Independent full-width card, quiet when OFF, expands when ON)
            val lanLiveUrl = lanStatus.mcpUrl.ifBlank { "http://<局域网IP>:${cfg.lanPort}/mcp" }
            val lanSubtitle = when {
                !cfg.lanEnabled -> "同 Wi-Fi 下低延迟直连，无需中转服务器"
                lanStatus.state == LanState.RUNNING -> lanLiveUrl
                lanStatus.state == LanState.STARTING -> "正在启动局域网监听…"
                lanStatus.state == LanState.ERROR -> lanStatus.error ?: "启动失败，请检查 Wi-Fi"
                else -> "正在准备监听端口 ${cfg.lanPort}…"
            }
            IndependentChannelCard(
                icon = GhostVectors.Wifi,
                title = "局域网直连",
                subtitle = lanSubtitle,
                enabled = cfg.lanEnabled,
                connected = cfg.lanEnabled && lanStatus.state == LanState.RUNNING,
                guideLabel = "接入指引",
                onToggle = { wantOn ->
                    val updated = cfg.copy(lanEnabled = wantOn)
                    app.configStore.save(updated)
                    if (wantOn) {
                        if (!running) {
                            GatewayForegroundService.start(ctx)
                        } else {
                            app.lanMcpServer.start(updated)
                        }
                    } else {
                        if (!updated.shouldRunLanSocket()) {
                            app.lanMcpServer.stop()
                        }
                        if (!updated.remoteEnabled && !updated.apiServerEnabled) {
                            GatewayForegroundService.stop(ctx)
                        }
                    }
                },
                onCopyQuickConfig = {
                    val snippet = ClientSnippetBuilder.buildSnippet(
                        client = McpClientKind.UNIVERSAL_JSON,
                        serverName = cfg.deviceName.ifBlank { "ghostdroid" },
                        mcpUrl = lanLiveUrl,
                        bearerToken = cfg.lanToken
                    )
                    copyQuick(ctx, "GhostDroid LAN MCP", snippet)
                    scope.launch { snackbarHostState.showSnackbar("已复制局域网 MCP 配置") }
                },
                onOpenGuide = onOpenLanConfig
            )

            // Channel 2: Remote Hub (Independent full-width card, quiet when OFF, expands when ON)
            val remoteConfigured = cfg.isRemoteConfigured()
            val remoteSubtitle = when {
                !cfg.remoteEnabled -> "通过中转服务 (Hub) 跨网络访问手机"
                !remoteConfigured -> "尚未填写中转服务地址与密钥"
                wssState == WssState.ONLINE -> "已连至 Hub · ${cfg.deviceName}"
                wssState == WssState.CONNECTING -> "正在连接中转服务…"
                wssState == WssState.ERROR -> "连接失败，点击右侧检查配置"
                else -> "等待连接中转服务…"
            }
            IndependentChannelCard(
                icon = GhostVectors.Cloud,
                title = "远程中转",
                subtitle = remoteSubtitle,
                enabled = cfg.remoteEnabled,
                connected = cfg.remoteEnabled && remoteConfigured && wssState == WssState.ONLINE,
                guideLabel = "配置与指引",
                onToggle = { wantOn ->
                    val updated = cfg.copy(remoteEnabled = wantOn)
                    app.configStore.save(updated)
                    if (wantOn) {
                        if (updated.isRemoteConfigured()) {
                            if (!running) {
                                GatewayForegroundService.start(ctx)
                            } else {
                                app.wssClient.start(updated)
                            }
                        } else {
                            onOpenRemoteConfig()
                        }
                    } else {
                        app.wssClient.stop()
                        if (!updated.lanEnabled && !updated.apiServerEnabled) {
                            GatewayForegroundService.stop(ctx)
                        }
                    }
                },
                onCopyQuickConfig = {
                    if (!remoteConfigured) {
                        onOpenRemoteConfig()
                    } else {
                        val snippet = ClientSnippetBuilder.buildSnippet(
                            client = McpClientKind.UNIVERSAL_JSON,
                            serverName = "${cfg.deviceName.ifBlank { "ghostdroid" }}-remote",
                            mcpUrl = ClientSnippetBuilder.deriveRemoteMcpUrl(cfg.hubWsUrl),
                            bearerToken = "<你的 Hub MCP_API_KEY>"
                        )
                        copyQuick(ctx, "GhostDroid Remote MCP", snippet)
                        scope.launch { snackbarHostState.showSnackbar("已复制远程中转配置模板") }
                    }
                },
                onOpenGuide = onOpenRemoteConfig
            )

            SettingsSectionHeader("能力与控制")
            SettingsGroupCard {
                ListItem(
                    modifier = Modifier.clickable(onClick = onOpenApiConfig),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            imageVector = GhostVectors.Cloud,
                            contentDescription = null,
                            tint = if (cfg.apiServerEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    },
                    headlineContent = { Text("REST API 服务") },
                    supportingContent = {
                        Text(
                            if (cfg.apiServerEnabled) {
                                "已开启 · $apiEnabledCapsCount / $totalCapsCount 项能力"
                            } else {
                                "已关闭"
                            }
                        )
                    },
                    trailingContent = {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                    }
                )
                GhostGroupDivider()
                ListItem(
                    modifier = Modifier.clickable(onClick = onNavigateToCapabilities),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    headlineContent = { Text("能力权限矩阵") },
                    supportingContent = { Text("已开放 $enabledCapsCount / $totalCapsCount 项工具能力") },
                    trailingContent = {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                    }
                )
                GhostGroupDivider()
                ListItem(
                    modifier = Modifier.clickable(onClick = onNavigateToDisplay),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        CapabilityIcon(
                            capability = CapabilityId.SCREEN_CONTROL,
                            enabled = false,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    headlineContent = { Text("虚拟屏实时预览") },
                    supportingContent = { Text("查看离屏画面或随时一键接管") },
                    trailingContent = {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                    }
                )
                GhostGroupDivider()
                ListItem(
                    modifier = Modifier.clickable(onClick = onNavigateToAppFunctions),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        CapabilityIcon(
                            capability = CapabilityId.APP_FUNCTIONS,
                            enabled = false,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    headlineContent = { Text("AppFunctions 调试") },
                    supportingContent = { Text("浏览并在线测试应用暴露的语义函数") },
                    trailingContent = {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                    }
                )
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun IndependentChannelCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    connected: Boolean,
    guideLabel: String,
    onToggle: (Boolean) -> Unit,
    onCopyQuickConfig: () -> Unit,
    onOpenGuide: () -> Unit
) {
    val containerColor by animateColorAsState(
        targetValue = if (enabled) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        label = "channelCardBg"
    )
    val iconContainerColor by animateColorAsState(
        targetValue = if (enabled) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "channelIconBg"
    )
    val iconTint by animateColorAsState(
        targetValue = if (enabled) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "channelIconTint"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(),
        shape = RoundedCornerShape(22.dp),
        color = containerColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = iconContainerColor
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = iconTint,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (connected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (connected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle
                )
            }

            if (enabled) {
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = onCopyQuickConfig
                    ) {
                        Icon(
                            imageVector = GhostVectors.Copy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("复制配置")
                    }
                    FilledTonalButton(onClick = onOpenGuide) {
                        Text(guideLabel)
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun copyQuick(ctx: Context, label: String, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
