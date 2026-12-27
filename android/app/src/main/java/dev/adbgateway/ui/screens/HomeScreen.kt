package dev.adbgateway.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.lan.LanState
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.PairingCodeDialog
import dev.adbgateway.ui.theme.SettingsGroupCard
import dev.adbgateway.ui.theme.SettingsSectionHeader
import dev.adbgateway.ui.theme.copyToClipboard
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

    var showPairingDialog by remember { mutableStateOf(false) }
    var pairingBusy by remember { mutableStateOf(false) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var showRemoteMenu by remember { mutableStateOf(false) }
    var showRemoteSheet by remember { mutableStateOf(false) }

    val shizukuReady = shizukuState == ShizukuState.CONNECTED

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

    val remoteHost = remember(cfg.hubWsUrl) {
        runCatching { Uri.parse(cfg.hubWsUrl).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: cfg.hubWsUrl
    }
    val remoteStatusLabel = when (wssState) {
        WssState.ONLINE -> "在线"
        WssState.CONNECTING -> "重连中"
        WssState.ERROR -> "异常"
        WssState.STOPPED -> "未启动"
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
                                        wssState == WssState.ERROR -> wssError ?: "Hub 连接异常"
                                        lanInfo.state == LanState.ERROR -> lanInfo.error ?: "局域网服务异常"
                                        running -> "前台服务已就绪，正在等待 AI 指令"
                                        else -> "开启下方通道或点击按钮启动服务"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (wssState == WssState.ERROR || lanInfo.state == LanState.ERROR) {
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
                                        snackbarHostState.showSnackbar("请先开启局域网直连或完成远程 Hub 配对")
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

            // Block 2: 连接通道 (通道即开关)
            SettingsSectionHeader("连接通道")
            SettingsGroupCard {
                // Row 1: Remote Hub
                ListItem(
                    modifier = if (cfg.isRemoteConfigured()) {
                        Modifier.clickable { showRemoteSheet = true }
                    } else {
                        Modifier
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = if (cfg.isRemoteConfigured() && wssState == WssState.ONLINE) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    },
                    headlineContent = { Text("远程连接") },
                    supportingContent = {
                        if (!cfg.isRemoteConfigured()) {
                            Text("未配对 · 跨网远程控制")
                        } else {
                            Text(
                                text = "$remoteHost · $remoteStatusLabel · 点击查看接入信息",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    trailingContent = {
                        if (!cfg.isRemoteConfigured()) {
                            FilledTonalButton(
                                onClick = {
                                    pairingError = null
                                    showPairingDialog = true
                                }
                            ) {
                                Text("去配对")
                            }
                        } else {
                            Box {
                                IconButton(onClick = { showRemoteMenu = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreVert,
                                        contentDescription = "远程连接选项"
                                    )
                                }
                                DropdownMenu(
                                    expanded = showRemoteMenu,
                                    onDismissRequest = { showRemoteMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("电脑端接入信息") },
                                        onClick = {
                                            showRemoteMenu = false
                                            showRemoteSheet = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("重新配对") },
                                        onClick = {
                                            showRemoteMenu = false
                                            pairingError = null
                                            showPairingDialog = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "断开并清除配置",
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        onClick = {
                                            showRemoteMenu = false
                                            app.wssClient.stop()
                                            app.configStore.save(
                                                cfg.copy(hubWsUrl = "", deviceToken = "")
                                            )
                                            scope.launch {
                                                snackbarHostState.showSnackbar("已断开并清除远程 Hub 配置")
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                )

                GhostGroupDivider()

                // Row 2: LAN Direct MCP (real Switch + inline AnimatedVisibility expansion)
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Rounded.Build,
                            contentDescription = null,
                            tint = if (cfg.lanEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    },
                    headlineContent = { Text("局域网直连") },
                    supportingContent = {
                        Text(
                            text = when {
                                !cfg.lanEnabled -> "同一 Wi-Fi 下零配置直连"
                                lanInfo.state == LanState.RUNNING -> "已监听 :${cfg.lanPort}/mcp"
                                lanInfo.state == LanState.STARTING -> "正在启动局域网 MCP 服务…"
                                lanInfo.state == LanState.ERROR -> lanInfo.error ?: "启动失败"
                                else -> "等待前台服务启动"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    trailingContent = {
                        Switch(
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
                            }
                        )
                    }
                )

                AnimatedVisibility(visible = cfg.lanEnabled) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        shape = GhostShapes.InnerCard,
                        color = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "在同 Wi-Fi 的 AI 客户端里粘贴以下配置即可，电脑端无需运行任何程序。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = lanInfo.mcpUrl.ifBlank { "http://<device-ip>:${cfg.lanPort}/mcp" },
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        val snippet = app.lanMcpServer.buildClientConfigSnippet(cfg)
                                        copyToClipboard(ctx, "GhostDroid MCP JSON", snippet)
                                        scope.launch { snackbarHostState.showSnackbar("已复制 MCP JSON") }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("复制 MCP JSON", maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = {
                                        val cmd = app.lanMcpServer.buildClaudeCodeCommand(cfg)
                                        copyToClipboard(ctx, "Claude Code 命令", cmd)
                                        scope.launch { snackbarHostState.showSnackbar("已复制 Claude Code 命令") }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Claude Code 命令", maxLines = 1)
                                }
                            }
                        }
                    }
                }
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

    if (showRemoteSheet && cfg.isRemoteConfigured()) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val derivedMcpUrl = remember(cfg.hubWsUrl) {
            deriveHubMcpUrl(cfg.hubWsUrl)
        }
        val mcpTemplateJson = remember(derivedMcpUrl) {
            """
            {
              "mcpServers": {
                "ghostdroid": {
                  "url": "$derivedMcpUrl",
                  "headers": {
                    "Authorization": "Bearer <你的 HUB_AUTH_TOKEN>"
                  }
                }
              }
            }
            """.trimIndent()
        }

        ModalBottomSheet(
            onDismissRequest = { showRemoteSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "电脑端接入信息",
                    style = MaterialTheme.typography.titleLarge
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
                                text = "本机状态",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = remoteStatusLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (wssState == WssState.ONLINE) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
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
                        GhostGroupDivider(modifier = Modifier.padding(horizontal = 0.dp))
                        Text(
                            text = "MCP HTTP 地址",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = derivedMcpUrl,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                FilledTonalButton(
                    onClick = {
                        copyToClipboard(ctx, "GhostDroid Hub MCP Config", mcpTemplateJson)
                        scope.launch { snackbarHostState.showSnackbar("已复制 MCP 配置模板") }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("复制 MCP 配置模板")
                }

                Text(
                    text = "手机只保存设备凭证，不包含 HUB_AUTH_TOKEN；粘贴后请将占位符替换为部署 Hub 时设置的 HUB_AUTH_TOKEN。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            showRemoteSheet = false
                            pairingError = null
                            showPairingDialog = true
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("重新配对")
                    }
                    TextButton(
                        onClick = {
                            showRemoteSheet = false
                            app.wssClient.stop()
                            app.configStore.save(
                                cfg.copy(hubWsUrl = "", deviceToken = "")
                            )
                            scope.launch {
                                snackbarHostState.showSnackbar("已断开并清除远程 Hub 配置")
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "断开并清除配置",
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }

    if (showPairingDialog) {
        PairingCodeDialog(
            defaultHubHttpUrl = cfg.defaultHubHttpUrl,
            defaultDeviceName = cfg.deviceName,
            defaultWsUrl = cfg.hubWsUrl,
            defaultDeviceToken = cfg.deviceToken,
            busy = pairingBusy,
            errorText = pairingError,
            onDismiss = { if (!pairingBusy) showPairingDialog = false },
            onRedeem = { hubHttpUrl, code, deviceName ->
                pairingBusy = true
                pairingError = null
                scope.launch {
                    app.pairingClient.redeemCode(hubHttpUrl, code, deviceName)
                        .onSuccess { res ->
                            val updated = cfg.copy(
                                hubWsUrl = res.wsUrl,
                                deviceToken = res.deviceToken,
                                deviceName = res.deviceName.ifBlank { cfg.deviceName }
                            )
                            app.configStore.save(updated)
                            if (running) {
                                app.wssClient.start(updated)
                            }
                            showPairingDialog = false
                            snackbarHostState.showSnackbar("远程 Hub 绑定成功：${res.deviceName}")
                        }
                        .onFailure { err ->
                            pairingError = err.message ?: "配对失败，请检查配对码"
                        }
                    pairingBusy = false
                }
            },
            onSaveManual = { wsUrl, token, newDeviceName ->
                val updated = cfg.copy(
                    hubWsUrl = wsUrl.trim(),
                    deviceToken = token.trim(),
                    deviceName = newDeviceName.trim().ifBlank { cfg.deviceName }
                )
                app.configStore.save(updated)
                if (running) {
                    app.wssClient.start(updated)
                }
                showPairingDialog = false
                scope.launch {
                    snackbarHostState.showSnackbar("已保存远程 Hub 配置")
                }
            }
        )
    }
}

private fun deriveHubMcpUrl(wsUrl: String): String {
    val trimmed = wsUrl.trim()
    val httpBase = when {
        trimmed.startsWith("wss://") -> "https://" + trimmed.removePrefix("wss://")
        trimmed.startsWith("ws://") -> "http://" + trimmed.removePrefix("ws://")
        else -> trimmed
    }
    return runCatching {
        val parsed = Uri.parse(httpBase)
        val scheme = parsed.scheme ?: "https"
        val authority = parsed.authority.orEmpty()
        if (authority.isNotBlank()) "$scheme://$authority/mcp" else httpBase
    }.getOrElse {
        httpBase.replace(Regex("/agent/ws/?$"), "/mcp")
    }
}
