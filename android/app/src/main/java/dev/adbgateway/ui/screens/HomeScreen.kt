package dev.adbgateway.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.config.ClientSnippetBuilder
import dev.adbgateway.config.McpClientKind
import dev.adbgateway.lan.LanState
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.SettingsGroupCard
import dev.adbgateway.ui.theme.SettingsSectionHeader
import dev.adbgateway.ui.theme.copyToClipboard
import dev.adbgateway.ui.theme.ghostSuccessColor
import dev.adbgateway.ui.theme.ghostWarningColor
import dev.adbgateway.ws.WssState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    snackbarHostState: SnackbarHostState,
    onNavigateToDisplay: () -> Unit,
    onNavigateToCapabilities: () -> Unit,
    onNavigateToAppFunctions: () -> Unit,
    onNavigateToSettingsLogs: () -> Unit
) {
    val ctx = LocalContext.current
    val app = AdbGatewayApp.instance
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val cfg by app.configStore.config.collectAsState()
    val shizukuState by app.shizukuManager.state.collectAsState()
    val wssState by app.wssClient.state.collectAsState()
    val wssError by app.wssClient.lastError.collectAsState()
    val lanInfo by app.lanMcpServer.status.collectAsState()
    val running by GatewayForegroundService.running.collectAsState()
    val logs by app.auditLog.entries.collectAsState()

    var showLanSheet by remember { mutableStateOf(false) }
    var showRemoteSheet by remember { mutableStateOf(false) }
    var remoteSheetEditing by remember { mutableStateOf(false) }
    var selectedLanClient by remember { mutableStateOf(McpClientKind.UNIVERSAL_JSON) }
    var selectedRemoteClient by remember { mutableStateOf(McpClientKind.UNIVERSAL_JSON) }

    val shizukuReady = shizukuState == ShizukuState.CONNECTED
    val remoteConfigured = cfg.isRemoteConfigured()
    val remoteActive = cfg.remoteEnabled && remoteConfigured

    val successColor = ghostSuccessColor()
    val warningColor = ghostWarningColor()

    val heroContainerColor by animateColorAsState(
        targetValue = when {
            !shizukuReady -> MaterialTheme.colorScheme.secondaryContainer
            running -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        label = "heroContainerColor"
    )
    val heroContentColor = when {
        !shizukuReady -> MaterialTheme.colorScheme.onSecondaryContainer
        running -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val heroSecondaryColor = heroContentColor.copy(alpha = 0.78f)

    val ctaCorner by animateDpAsState(
        targetValue = if (running) 16.dp else 28.dp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "ctaCornerMorph"
    )

    val lanAddressLabel = remember(lanInfo.mcpUrl, cfg.lanEnabled, lanInfo.state, cfg.lanPort) {
        if (cfg.lanEnabled && lanInfo.state == LanState.RUNNING && lanInfo.mcpUrl.isNotBlank()) {
            runCatching {
                val u = Uri.parse(lanInfo.mcpUrl)
                val host = u.host.orEmpty()
                val port = if (u.port > 0) u.port else cfg.lanPort
                if (host.isNotBlank()) "$host:$port" else lanInfo.mcpUrl
            }.getOrDefault(lanInfo.mcpUrl)
        } else {
            "同 Wi-Fi 直连"
        }
    }

    val remoteHost = remember(cfg.hubWsUrl) {
        runCatching { Uri.parse(cfg.hubWsUrl).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: cfg.hubWsUrl
    }

    val lanStatusIcon: ImageVector?
    val lanStatusText: String
    val lanStatusColor: Color
    when {
        !cfg.lanEnabled -> {
            lanStatusIcon = null
            lanStatusText = "已关闭"
            lanStatusColor = MaterialTheme.colorScheme.onSurfaceVariant
        }
        lanInfo.state == LanState.RUNNING -> {
            lanStatusIcon = Icons.Rounded.Check
            lanStatusText = "运行中"
            lanStatusColor = successColor
        }
        lanInfo.state == LanState.STARTING -> {
            lanStatusIcon = Icons.Rounded.Refresh
            lanStatusText = "启动中"
            lanStatusColor = warningColor
        }
        lanInfo.state == LanState.ERROR -> {
            lanStatusIcon = Icons.Rounded.Warning
            lanStatusText = "异常"
            lanStatusColor = MaterialTheme.colorScheme.error
        }
        else -> {
            lanStatusIcon = Icons.Rounded.Refresh
            lanStatusText = "启动中"
            lanStatusColor = warningColor
        }
    }

    val remoteStatusIcon: ImageVector?
    val remoteStatusText: String
    val remoteStatusColor: Color
    when {
        !remoteConfigured -> {
            remoteStatusIcon = null
            remoteStatusText = "未配置"
            remoteStatusColor = MaterialTheme.colorScheme.onSurfaceVariant
        }
        !cfg.remoteEnabled -> {
            remoteStatusIcon = null
            remoteStatusText = "已关闭"
            remoteStatusColor = MaterialTheme.colorScheme.onSurfaceVariant
        }
        wssState == WssState.ONLINE -> {
            remoteStatusIcon = Icons.Rounded.Check
            remoteStatusText = "已连接"
            remoteStatusColor = successColor
        }
        wssState == WssState.CONNECTING -> {
            remoteStatusIcon = Icons.Rounded.Refresh
            remoteStatusText = if (!wssError.isNullOrBlank()) "重连中" else "连接中"
            remoteStatusColor = warningColor
        }
        wssState == WssState.ERROR -> {
            remoteStatusIcon = Icons.Rounded.Warning
            remoteStatusText = "连接异常"
            remoteStatusColor = MaterialTheme.colorScheme.error
        }
        else -> {
            remoteStatusIcon = null
            remoteStatusText = "已关闭"
            remoteStatusColor = MaterialTheme.colorScheme.onSurfaceVariant
        }
    }

    fun openDocsUrl(url: String) {
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            scope.launch { snackbarHostState.showSnackbar("无法打开浏览器：$url") }
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(text = "GhostDroid")
                        Text(
                            text = cfg.deviceName,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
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
            // Block 1: Status Hero Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = GhostShapes.HeroCard,
                color = heroContainerColor
            ) {
                if (!shizukuReady) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (shizukuState == ShizukuState.BINDING) {
                                    Icons.Rounded.Refresh
                                } else {
                                    Icons.Rounded.Warning
                                },
                                contentDescription = null,
                                tint = heroContentColor
                            )
                            Text(
                                text = "需要 Shizuku 授权",
                                style = MaterialTheme.typography.headlineSmall,
                                color = heroContentColor
                            )
                        }
                        Text(
                            text = when (shizukuState) {
                                ShizukuState.BINDING -> "正在连接 Shizuku 服务，请稍候…"
                                ShizukuState.PERMISSION_REQUIRED -> "授权后即可启用屏幕操控、虚拟屏与系统桥接。"
                                else -> "请先启动 Shizuku 并授权 GhostDroid。"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = heroSecondaryColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { app.shizukuManager.requestPermission() },
                                enabled = shizukuState != ShizukuState.BINDING,
                                shape = GhostShapes.Pill,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("请求授权")
                            }
                            FilledTonalButton(
                                onClick = { app.shizukuManager.refreshState() },
                                shape = GhostShapes.Pill
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("刷新")
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = if (running) "运行中" else "已停止",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = heroContentColor
                                )
                                Text(
                                    text = when {
                                        remoteActive && wssState == WssState.ERROR -> wssError ?: "远程中转连接异常"
                                        cfg.lanEnabled && lanInfo.state == LanState.ERROR -> lanInfo.error ?: "局域网服务异常"
                                        running -> "前台服务已就绪，正在等待 AI 指令"
                                        else -> "开启下方通道或点击按钮启动服务"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if ((remoteActive && wssState == WssState.ERROR) ||
                                        (cfg.lanEnabled && lanInfo.state == LanState.ERROR)
                                    ) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        heroSecondaryColor
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Surface(
                                shape = GhostShapes.Pill,
                                color = if (running) {
                                    MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.72f)
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "Shizuku",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (running) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        }
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = if (running) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        },
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }

                        // Expressive shape-morphing primary CTA
                        Button(
                            onClick = {
                                if (running) {
                                    GatewayForegroundService.stop(ctx)
                                } else if (!cfg.isConfigured()) {
                                    scope.launch {
                                        snackbarHostState.showSnackbar("请先开启局域网直连或配置远程中转")
                                    }
                                } else {
                                    GatewayForegroundService.start(ctx)
                                }
                            },
                            shape = RoundedCornerShape(ctaCorner),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (running) {
                                    MaterialTheme.colorScheme.surfaceContainerLowest
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                contentColor = if (running) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onPrimary
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                        ) {
                            Icon(
                                imageVector = if (running) Icons.Rounded.Close else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (running) "停止服务" else "启动服务",
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }

            // Block 2: 连接通道 (2-Column Side-by-Side Equal-Height Cards)
            SettingsSectionHeader("连接通道")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Left Card: 局域网直连
                ChannelSummaryCard(
                    title = "局域网直连",
                    checked = cfg.lanEnabled,
                    onCheckedChange = { wantEnabled ->
                        val updated = cfg.copy(lanEnabled = wantEnabled)
                        app.configStore.save(updated)
                        if (wantEnabled) {
                            if (running) {
                                app.lanMcpServer.start(updated)
                            } else {
                                GatewayForegroundService.start(ctx)
                            }
                            scope.launch {
                                snackbarHostState.showSnackbar("已开启局域网直连")
                            }
                        } else {
                            app.lanMcpServer.stop()
                            scope.launch {
                                snackbarHostState.showSnackbar("已关闭局域网直连")
                            }
                        }
                    },
                    statusIcon = lanStatusIcon,
                    statusText = lanStatusText,
                    statusColor = lanStatusColor,
                    addressText = lanAddressLabel,
                    addressMonospace = cfg.lanEnabled && lanInfo.state == LanState.RUNNING && lanInfo.mcpUrl.isNotBlank(),
                    onClick = { showLanSheet = true },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )

                // Right Card: 远程中转
                ChannelSummaryCard(
                    title = "远程中转",
                    checked = remoteActive,
                    onCheckedChange = { wantEnabled ->
                        if (wantEnabled && !remoteConfigured) {
                            remoteSheetEditing = true
                            showRemoteSheet = true
                        } else if (wantEnabled) {
                            val updated = cfg.copy(remoteEnabled = true)
                            app.configStore.save(updated)
                            if (running) {
                                app.wssClient.start(updated)
                            } else {
                                GatewayForegroundService.start(ctx)
                            }
                            scope.launch {
                                snackbarHostState.showSnackbar("已开启远程中转")
                            }
                        } else {
                            app.configStore.save(cfg.copy(remoteEnabled = false))
                            app.wssClient.stop()
                            scope.launch {
                                snackbarHostState.showSnackbar("已关闭远程中转")
                            }
                        }
                    },
                    statusIcon = remoteStatusIcon,
                    statusText = remoteStatusText,
                    statusColor = remoteStatusColor,
                    addressText = if (remoteConfigured) remoteHost else "跨网与多设备",
                    addressMonospace = remoteConfigured,
                    onClick = {
                        remoteSheetEditing = !remoteConfigured
                        showRemoteSheet = true
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }

            // Block 3: 能力概览与最近动态
            SettingsSectionHeader("能力概览")
            SettingsGroupCard {
                ListItem(
                    modifier = Modifier.clickable(onClick = onNavigateToCapabilities),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("能力开关") },
                    supportingContent = { Text("已开启 ${cfg.capabilities.enabledCount()} 项能力") },
                    trailingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null
                        )
                    }
                )
                GhostGroupDivider()
                ListItem(
                    modifier = Modifier.clickable(onClick = onNavigateToAppFunctions),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("AppFunctions 浏览器") },
                    supportingContent = { Text("查看并实测设备应用函数") },
                    trailingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null
                        )
                    }
                )
            }

            if (logs.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SettingsSectionHeader("最近动态", modifier = Modifier.padding(0.dp))
                    TextButton(onClick = onNavigateToSettingsLogs) {
                        Text("查看全部")
                    }
                }
                SettingsGroupCard {
                    val latest = logs.takeLast(5).asReversed()
                    latest.forEachIndexed { idx, entry ->
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = {
                                Text(
                                    text = entry.tag,
                                    color = if (entry.isError) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = entry.message,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            trailingContent = {
                                Text(
                                    text = entry.timestamp,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        )
                        if (idx < latest.lastIndex) {
                            GhostGroupDivider()
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }

    // Symmetric Sheet 1: 局域网直连
    if (showLanSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val lanMcpUrl = lanInfo.mcpUrl.ifBlank { "http://<device-ip>:${cfg.lanPort}/mcp" }
        val lanSnippet = remember(selectedLanClient, lanMcpUrl, cfg.lanToken) {
            ClientSnippetBuilder.buildSnippet(
                client = selectedLanClient,
                serverName = "ghostdroid",
                mcpUrl = lanMcpUrl,
                bearerToken = cfg.lanToken
            )
        }

        ModalBottomSheet(
            onDismissRequest = { showLanSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "局域网直连",
                    style = MaterialTheme.typography.titleLarge
                )

                if (!cfg.lanEnabled) {
                    Text(
                        text = "手机和电脑在同一 Wi-Fi 下直接连接，电脑端无需安装任何服务端。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            val updated = cfg.copy(lanEnabled = true)
                            app.configStore.save(updated)
                            if (running) {
                                app.lanMcpServer.start(updated)
                            } else {
                                GatewayForegroundService.start(ctx)
                            }
                            scope.launch { snackbarHostState.showSnackbar("已开启局域网直连") }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("开启局域网直连")
                    }
                } else {
                    // Live URL row with quick copy
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = GhostShapes.InnerCard,
                        color = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "MCP 地址",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = lanMcpUrl,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(
                                onClick = {
                                    copyToClipboard(ctx, "GhostDroid LAN URL", lanMcpUrl)
                                    scope.launch { snackbarHostState.showSnackbar("已复制地址") }
                                }
                            ) {
                                Text("复制")
                            }
                        }
                    }

                    // 4-client FilterChip horizontal row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        McpClientKind.entries.forEach { client ->
                            FilterChip(
                                selected = selectedLanClient == client,
                                onClick = { selectedLanClient = client },
                                label = { Text(client.label, maxLines = 1) }
                            )
                        }
                    }

                    Text(
                        text = selectedLanClient.hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = GhostShapes.InnerCard,
                        color = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        Text(
                            text = lanSnippet,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(14.dp)
                        )
                    }

                    FilledTonalButton(
                        onClick = {
                            copyToClipboard(ctx, "GhostDroid ${selectedLanClient.label}", lanSnippet)
                            scope.launch { snackbarHostState.showSnackbar("已复制 ${selectedLanClient.label} 配置") }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("复制配置")
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { openDocsUrl(ClientSnippetBuilder.DOCS_LAN_URL) }) {
                            Text("查看接入文档 ↗")
                        }
                        TextButton(
                            onClick = {
                                app.configStore.regenerateLanToken()
                                scope.launch { snackbarHostState.showSnackbar("已轮换局域网密钥") }
                            }
                        ) {
                            Text("轮换密钥")
                        }
                    }
                }
            }
        }
    }

    // Symmetric Sheet 2: 远程中转
    if (showRemoteSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var editWsUrl by remember(cfg.hubWsUrl, remoteSheetEditing) { mutableStateOf(cfg.hubWsUrl) }
        var editToken by remember(cfg.deviceToken, remoteSheetEditing) { mutableStateOf(cfg.deviceToken) }
        var editDeviceName by remember(cfg.deviceName, remoteSheetEditing) { mutableStateOf(cfg.deviceName) }
        var pasteFeedback by remember(remoteSheetEditing) { mutableStateOf<String?>(null) }
        var pasteIsError by remember(remoteSheetEditing) { mutableStateOf(false) }

        val showSetupForm = !remoteConfigured || remoteSheetEditing
        val formValid =
            (editWsUrl.trim().startsWith("ws://") || editWsUrl.trim().startsWith("wss://")) &&
                editToken.trim().isNotBlank()

        ModalBottomSheet(
            onDismissRequest = {
                showRemoteSheet = false
                remoteSheetEditing = false
            },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "远程中转",
                    style = MaterialTheme.typography.titleLarge
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "通过你部署在 Cloudflare 或 VPS 上的中转服务（Hub）转发：手机出站连上中转，电脑端 AI 再连中转即可跨网控制，也支持多台设备共用一个入口。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = { openDocsUrl(ClientSnippetBuilder.DOCS_HUB_DEPLOY_URL) },
                        modifier = Modifier.align(Alignment.Start)
                    ) {
                        Text("如何部署中转服务 ↗")
                    }
                }

                if (showSetupForm) {
                    FilledTonalButton(
                        onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
                            if (text.isBlank()) {
                                pasteIsError = true
                                pasteFeedback = "剪贴板为空"
                            } else {
                                val parsed = runCatching { Uri.parse(text) }.getOrNull()
                                if (parsed != null && parsed.scheme == "adbgw" && parsed.host == "pair") {
                                    val hub = parsed.getQueryParameter("hub")?.trim().orEmpty()
                                    val token = parsed.getQueryParameter("token")?.trim().orEmpty()
                                    val name = parsed.getQueryParameter("name")?.trim().orEmpty()
                                    if (hub.isNotBlank()) editWsUrl = hub
                                    if (token.isNotBlank()) editToken = token
                                    if (name.isNotBlank()) editDeviceName = name
                                    if (hub.startsWith("ws://") || hub.startsWith("wss://")) {
                                        pasteIsError = false
                                        pasteFeedback = "已解析并填充配置链接"
                                    } else {
                                        pasteIsError = true
                                        pasteFeedback = "链接缺少有效的 ws:// 或 wss:// 地址"
                                    }
                                } else {
                                    pasteIsError = true
                                    pasteFeedback = "未检测到 adbgw://pair 配置链接"
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("从剪贴板粘贴配置链接")
                    }

                    if (!pasteFeedback.isNullOrBlank()) {
                        Text(
                            text = pasteFeedback.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (pasteIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                    }

                    OutlinedTextField(
                        value = editWsUrl,
                        onValueChange = { editWsUrl = it },
                        label = { Text("中转服务地址 (wss://...)") },
                        placeholder = { Text("wss://hub.example.com/agent/ws") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = editToken,
                        onValueChange = { editToken = it },
                        label = { Text("设备接入密钥 (DEVICE_ENROLL_TOKEN)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val updated = cfg.copy(
                                    hubWsUrl = editWsUrl.trim(),
                                    deviceToken = editToken.trim(),
                                    deviceName = editDeviceName.trim().ifBlank { cfg.deviceName },
                                    remoteEnabled = true
                                )
                                app.configStore.save(updated)
                                if (running) {
                                    app.wssClient.start(updated)
                                } else {
                                    GatewayForegroundService.start(ctx)
                                }
                                remoteSheetEditing = false
                                scope.launch {
                                    snackbarHostState.showSnackbar("已保存并开启远程中转")
                                }
                            },
                            enabled = formValid,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("保存并开启")
                        }
                        if (remoteConfigured) {
                            TextButton(onClick = { remoteSheetEditing = false }) {
                                Text("取消")
                            }
                        }
                    }
                } else {
                    // Section 1: 本机 → 中转服务
                    Text(
                        text = "本机 → 中转服务",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = GhostShapes.InnerCard,
                        color = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "连接状态",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (remoteStatusIcon != null) {
                                        Icon(
                                            imageVector = remoteStatusIcon,
                                            contentDescription = null,
                                            tint = remoteStatusColor,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Text(
                                        text = remoteStatusText,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = remoteStatusColor
                                    )
                                }
                            }
                            if (wssState == WssState.ERROR && !wssError.isNullOrBlank()) {
                                Text(
                                    text = wssError.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "中转地址",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = remoteHost,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "设备标识",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = cfg.deviceName,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { remoteSheetEditing = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("编辑配置")
                        }
                        TextButton(
                            onClick = {
                                showRemoteSheet = false
                                remoteSheetEditing = false
                                app.wssClient.stop()
                                app.configStore.save(
                                    cfg.copy(hubWsUrl = "", deviceToken = "", remoteEnabled = false)
                                )
                                scope.launch {
                                    snackbarHostState.showSnackbar("已清除远程中转配置")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "清除配置",
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    GhostGroupDivider(modifier = Modifier.padding(horizontal = 0.dp))

                    // Section 2: AI 客户端 → 中转服务
                    Text(
                        text = "AI 客户端 → 中转服务",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    val derivedMcpUrl = remember(cfg.hubWsUrl) {
                        ClientSnippetBuilder.deriveRemoteMcpUrl(cfg.hubWsUrl)
                    }
                    val remoteSnippet = remember(selectedRemoteClient, derivedMcpUrl) {
                        ClientSnippetBuilder.buildSnippet(
                            client = selectedRemoteClient,
                            serverName = "ghostdroid",
                            mcpUrl = derivedMcpUrl,
                            bearerToken = "<你的 HUB_AUTH_TOKEN>"
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        McpClientKind.entries.forEach { client ->
                            FilterChip(
                                selected = selectedRemoteClient == client,
                                onClick = { selectedRemoteClient = client },
                                label = { Text(client.label, maxLines = 1) }
                            )
                        }
                    }

                    Text(
                        text = selectedRemoteClient.hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = GhostShapes.InnerCard,
                        color = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        Text(
                            text = remoteSnippet,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(14.dp)
                        )
                    }

                    FilledTonalButton(
                        onClick = {
                            copyToClipboard(ctx, "GhostDroid Remote ${selectedRemoteClient.label}", remoteSnippet)
                            scope.launch { snackbarHostState.showSnackbar("已复制配置模板") }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("复制配置模板")
                    }

                    Text(
                        text = "粘贴后请将占位符替换为部署中转服务时设置的 HUB_AUTH_TOKEN",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    TextButton(onClick = { openDocsUrl(ClientSnippetBuilder.DOCS_BASE_URL) }) {
                        Text("查看接入文档 ↗")
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelSummaryCard(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    statusIcon: ImageVector?,
    statusText: String,
    statusColor: Color,
    addressText: String,
    addressMonospace: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Row 1: Title + Switch
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = checked,
                        onCheckedChange = onCheckedChange
                    )
                }

                // Row 2: Semantic status icon + text
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (statusIcon != null) {
                        Icon(
                            imageVector = statusIcon,
                            contentDescription = null,
                            tint = statusColor,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Row 3: 1-line address / description
                Text(
                    text = addressText,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = if (addressMonospace) FontFamily.Monospace else FontFamily.Default
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Footer
            Text(
                text = "配置与接入 →",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 12.dp)
            )
        }
    }
}
