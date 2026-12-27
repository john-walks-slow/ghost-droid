package dev.adbgateway.ui.screens

import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import dev.adbgateway.ui.theme.DisplayTabIcon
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

    val heroContainerColor by animateColorAsState(
        targetValue = if (running) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        label = "heroContainerColor"
    )
    val heroContentColor = if (running) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val heroSecondaryColor = if (running) {
        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    val ctaCorner by animateDpAsState(
        targetValue = if (running) 16.dp else 28.dp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "ctaCornerMorph"
    )

    val heroHeadline = when {
        running && wssState == WssState.ONLINE && lanInfo.state == LanState.RUNNING -> "运行中 · 双通道"
        running && wssState == WssState.ONLINE -> "运行中 · 远程 Hub"
        running && lanInfo.state == LanState.RUNNING -> "运行中 · 局域网"
        running -> "运行中"
        else -> "未启动"
    }
    val heroSubtitle = when {
        wssState == WssState.ERROR -> wssError ?: "Hub 连接异常"
        lanInfo.state == LanState.ERROR -> lanInfo.error ?: "局域网服务异常"
        wssState == WssState.CONNECTING || lanInfo.state == LanState.STARTING -> "正在建立连接..."
        running -> "设备随时准备接收 AI 指令"
        else -> "点击下方按钮启动前台服务"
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
            // Status Hero Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = GhostShapes.HeroCard,
                color = heroContainerColor
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = heroHeadline,
                            style = MaterialTheme.typography.headlineSmall,
                            color = heroContentColor
                        )
                        Text(
                            text = heroSubtitle,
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

                    // Expressive shape-morphing primary CTA
                    Button(
                        onClick = {
                            if (running) {
                                GatewayForegroundService.stop(ctx)
                            } else if (!cfg.isConfigured()) {
                                scope.launch {
                                    snackbarHostState.showSnackbar("请先开启局域网直连或完成 6 位配对码绑定")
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

                    // Compact status AssistChips row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AssistChip(
                            onClick = {
                                if (shizukuState != ShizukuState.CONNECTED) {
                                    app.shizukuManager.requestPermission()
                                }
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = when (shizukuState) {
                                        ShizukuState.CONNECTED -> Icons.Rounded.Check
                                        ShizukuState.BINDING -> Icons.Rounded.Refresh
                                        else -> Icons.Rounded.Warning
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    when (shizukuState) {
                                        ShizukuState.CONNECTED -> "Shizuku 就绪"
                                        ShizukuState.BINDING -> "Shizuku 绑定中"
                                        ShizukuState.PERMISSION_REQUIRED -> "Shizuku 待授权"
                                        ShizukuState.NOT_RUNNING -> "Shizuku 未运行"
                                    }
                                )
                            }
                        )

                        AssistChip(
                            onClick = {
                                pairingError = null
                                showPairingDialog = true
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (wssState == WssState.ONLINE) {
                                        Icons.Rounded.Check
                                    } else {
                                        Icons.Rounded.Lock
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    when (wssState) {
                                        WssState.ONLINE -> "Hub 在线"
                                        WssState.CONNECTING -> "Hub 连接中"
                                        WssState.ERROR -> "Hub 异常"
                                        WssState.STOPPED -> "Hub 离线"
                                    }
                                )
                            }
                        )

                        AssistChip(
                            onClick = {
                                if (!cfg.lanEnabled) {
                                    app.configStore.save(cfg.copy(lanEnabled = true))
                                    scope.launch { snackbarHostState.showSnackbar("已开启局域网直连") }
                                }
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (lanInfo.state == LanState.RUNNING) {
                                        Icons.Rounded.Check
                                    } else {
                                        Icons.Rounded.Build
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    when (lanInfo.state) {
                                        LanState.RUNNING -> "LAN :${cfg.lanPort}"
                                        LanState.STARTING -> "LAN 启动中"
                                        LanState.ERROR -> "LAN 异常"
                                        LanState.STOPPED -> if (cfg.lanEnabled) "LAN 待机" else "LAN 关"
                                    }
                                )
                            }
                        )
                    }
                }
            }

            // Quick Connect section
            SettingsSectionHeader("快速连接")
            SettingsGroupCard {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Rounded.Build,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    headlineContent = { Text("局域网直连 (/mcp)") },
                    supportingContent = {
                        Text(
                            text = when {
                                lanInfo.state == LanState.RUNNING -> lanInfo.mcpUrl
                                cfg.lanEnabled -> "启动服务后监听 :${cfg.lanPort}/mcp"
                                else -> "未开启，点击右侧开启"
                            },
                            style = if (lanInfo.state == LanState.RUNNING) {
                                MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                            } else {
                                MaterialTheme.typography.bodySmall
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    trailingContent = {
                        if (lanInfo.state == LanState.RUNNING) {
                            FilledTonalButton(
                                onClick = {
                                    val snippet = app.lanMcpServer.buildClientConfigSnippet(cfg)
                                    copyToClipboard(ctx, "GhostDroid MCP Config", snippet)
                                    scope.launch { snackbarHostState.showSnackbar("已复制 MCP 配置") }
                                }
                            ) {
                                Text("复制 MCP 配置")
                            }
                        } else if (!cfg.lanEnabled) {
                            TextButton(
                                onClick = {
                                    app.configStore.save(cfg.copy(lanEnabled = true))
                                    scope.launch { snackbarHostState.showSnackbar("已开启局域网直连") }
                                }
                            ) {
                                Text("开启")
                            }
                        }
                    }
                )
                GhostGroupDivider()
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary
                        )
                    },
                    headlineContent = { Text("远程 Hub") },
                    supportingContent = {
                        Text(
                            text = if (cfg.isRemoteConfigured()) {
                                runCatching { Uri.parse(cfg.hubWsUrl).host }.getOrNull() ?: cfg.hubWsUrl
                            } else {
                                "未绑定远程 Hub"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    trailingContent = {
                        TextButton(
                            onClick = {
                                pairingError = null
                                showPairingDialog = true
                            }
                        ) {
                            Text("配对")
                        }
                    }
                )
            }

            // Capabilities & Virtual Display summary rows
            SettingsSectionHeader("功能入口")
            SettingsGroupCard {
                ListItem(
                    modifier = Modifier.clickable(onClick = onNavigateToCapabilities),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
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
                    modifier = Modifier.clickable(onClick = onNavigateToDisplay),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        DisplayTabIcon(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                    },
                    headlineContent = { Text("虚拟屏与人类接管") },
                    supportingContent = { Text("30fps 零拷贝预览与触控接管") },
                    trailingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null
                        )
                    }
                )
            }

            // Recent Activity (latest 5 clean ListItems)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SettingsSectionHeader("最近活动 (${logs.size})", modifier = Modifier.padding(0.dp))
                TextButton(onClick = onNavigateToSettingsLogs) {
                    Text("查看全部")
                }
            }
            SettingsGroupCard {
                if (logs.isEmpty()) {
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = { Text("暂无操作记录") },
                        supportingContent = { Text("启动服务后指令将实时显示在此。") }
                    )
                } else {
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

    if (showPairingDialog) {
        PairingCodeDialog(
            defaultHubHttpUrl = cfg.defaultHubHttpUrl,
            defaultDeviceName = cfg.deviceName,
            busy = pairingBusy,
            errorText = pairingError,
            onDismiss = { if (!pairingBusy) showPairingDialog = false },
            onRedeem = { hubHttpUrl, code, deviceName ->
                pairingBusy = true
                pairingError = null
                scope.launch {
                    app.pairingClient.redeemCode(hubHttpUrl, code, deviceName)
                        .onSuccess { res ->
                            app.configStore.save(
                                cfg.copy(
                                    hubWsUrl = res.wsUrl,
                                    deviceToken = res.deviceToken,
                                    deviceName = res.deviceName.ifBlank { cfg.deviceName }
                                )
                            )
                            showPairingDialog = false
                            snackbarHostState.showSnackbar("远程 Hub 绑定成功：${res.deviceName}")
                        }
                        .onFailure { err ->
                            pairingError = err.message ?: "配对失败，请检查配对码"
                        }
                    pairingBusy = false
                }
            }
        )
    }
}
