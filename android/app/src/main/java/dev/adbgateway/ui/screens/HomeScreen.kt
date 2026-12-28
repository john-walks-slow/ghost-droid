package dev.adbgateway.ui.screens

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.config.ClientSnippetBuilder
import dev.adbgateway.config.GatewayConfig
import dev.adbgateway.lan.LanState
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.GhostVectors
import dev.adbgateway.ui.theme.ghostOnRunningContainer
import dev.adbgateway.ui.theme.ghostOnRunningGreen
import dev.adbgateway.ui.theme.ghostOnWarningColor
import dev.adbgateway.ui.theme.ghostOnWarningContainer
import dev.adbgateway.ui.theme.ghostRunningContainer
import dev.adbgateway.ui.theme.ghostRunningGreen
import dev.adbgateway.ui.theme.ghostWarningColor
import dev.adbgateway.ui.theme.ghostWarningContainer
import dev.adbgateway.ws.WssState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class RuntimeBadgeState {
    HIDDEN,
    RUNNING,
    RECONNECTING,
    WARNING
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    snackbarHostState: SnackbarHostState,
    onOpenConnect: () -> Unit,
    onOpenLanConfig: () -> Unit,
    onOpenRemoteConfig: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenCapabilities: () -> Unit
) {
    val app = AdbGatewayApp.instance
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    val cfg by app.configStore.config.collectAsState()
    val shizukuState by app.shizukuManager.state.collectAsState()
    val wssState by app.wssClient.state.collectAsState()
    val lanStatus by app.lanMcpServer.status.collectAsState()
    val running by GatewayForegroundService.running.collectAsState()
    val startedAtMs by GatewayForegroundService.startedAtMs.collectAsState()

    var permRefreshTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                app.shizukuManager.refreshState()
                permRefreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var elapsedSec by remember { mutableLongStateOf(0L) }
    LaunchedEffect(running, startedAtMs) {
        if (!running || startedAtMs <= 0L) {
            elapsedSec = 0L
        } else {
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L)
                delay(1000L)
            }
        }
    }

    val shizukuReady = shizukuState == ShizukuState.CONNECTED
    val missingOptionalPerms = remember(permRefreshTick) {
        PermissionChecker.missingOptionalPermissions(ctx)
    }
    val allPermsReady = shizukuReady && missingOptionalPerms.isEmpty()

    val isRemote = cfg.isRemoteMode()
    val channelConfigured = !isRemote || cfg.isRemoteConfigured()
    val transportHealthy = running && if (isRemote) wssState == WssState.ONLINE else lanStatus.state == LanState.RUNNING
    val transportReconnecting = running && if (isRemote) wssState == WssState.CONNECTING else lanStatus.state == LanState.STARTING
    val transportError = running && if (isRemote) wssState == WssState.ERROR else lanStatus.state == LanState.ERROR

    // Top-right badge represents global runtime status; hidden when all permissions are granted and stopped.
    val badgeState = when {
        !shizukuReady || transportError -> RuntimeBadgeState.WARNING
        transportReconnecting -> RuntimeBadgeState.RECONNECTING
        transportHealthy -> RuntimeBadgeState.RUNNING
        running -> RuntimeBadgeState.RUNNING
        !allPermsReady -> RuntimeBadgeState.WARNING
        else -> RuntimeBadgeState.HIDDEN
    }

    val totalCaps = CapabilityId.entries.size
    val enabledCaps = cfg.capabilities.enabledCount()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "GhostDroid",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                actions = {
                    if (badgeState != RuntimeBadgeState.HIDDEN) {
                        val (bg, fg, icon) = when (badgeState) {
                            RuntimeBadgeState.RUNNING -> Triple(
                                ghostRunningGreen(),
                                ghostOnRunningGreen(),
                                Icons.Rounded.Check
                            )
                            RuntimeBadgeState.RECONNECTING -> Triple(
                                ghostWarningContainer(),
                                ghostWarningColor(),
                                Icons.Rounded.Refresh
                            )
                            RuntimeBadgeState.WARNING -> Triple(
                                ghostWarningContainer(),
                                ghostWarningColor(),
                                Icons.Rounded.Warning
                            )
                            RuntimeBadgeState.HIDDEN -> Triple(
                                MaterialTheme.colorScheme.surface,
                                MaterialTheme.colorScheme.onSurface,
                                Icons.Rounded.Check
                            )
                        }
                        Surface(
                            modifier = Modifier
                                .padding(end = 16.dp)
                                .size(36.dp),
                            shape = CircleShape,
                            color = bg,
                            onClick = {
                                when (badgeState) {
                                    RuntimeBadgeState.WARNING -> {
                                        if (transportError) {
                                            if (isRemote) onOpenRemoteConfig() else onOpenLanConfig()
                                        } else {
                                            onOpenPermissions()
                                        }
                                    }
                                    RuntimeBadgeState.RECONNECTING -> {
                                        scope.launch { snackbarHostState.showSnackbar("正在重连") }
                                    }
                                    RuntimeBadgeState.RUNNING -> {
                                        scope.launch { snackbarHostState.showSnackbar("运行中") }
                                    }
                                    RuntimeBadgeState.HIDDEN -> Unit
                                }
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = fg,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                },
                scrollBehavior = scrollBehavior
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    if (running) {
                        GatewayForegroundService.stop(ctx)
                    } else {
                        if (!shizukuReady) {
                            scope.launch { snackbarHostState.showSnackbar("请先启动并授权 Shizuku") }
                            return@ExtendedFloatingActionButton
                        }
                        if (isRemote && !cfg.isRemoteConfigured()) {
                            onOpenRemoteConfig()
                            return@ExtendedFloatingActionButton
                        }
                        GatewayForegroundService.start(ctx)
                    }
                },
                containerColor = if (running) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.primaryContainer
                },
                contentColor = if (running) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onPrimaryContainer
                },
                icon = {
                    Icon(
                        imageVector = if (running) GhostVectors.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null
                    )
                },
                text = {
                    Text(
                        text = if (running) formatUptime(elapsedSec) else "启动",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            )
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Shizuku Warning Card (unified warm amber warning tone for both NOT_RUNNING & PERMISSION_REQUIRED)
            if (!shizukuReady) {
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
                                modifier = Modifier.size(40.dp),
                                shape = CircleShape,
                                color = ghostWarningColor().copy(alpha = 0.14f)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = GhostVectors.Terminal,
                                        contentDescription = null,
                                        tint = ghostWarningColor(),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = when (shizukuState) {
                                        ShizukuState.NOT_RUNNING -> "Shizuku 未运行"
                                        ShizukuState.PERMISSION_REQUIRED -> "Shizuku 未授权"
                                        ShizukuState.BINDING -> "正在连接 Shizuku"
                                        ShizukuState.CONNECTED -> "Shizuku 已授权"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ghostOnWarningContainer()
                                )
                                Text(
                                    text = when (shizukuState) {
                                        ShizukuState.NOT_RUNNING -> "请先在 Shizuku 中启动服务"
                                        ShizukuState.PERMISSION_REQUIRED -> "授予执行权限后即可使用"
                                        else -> "请稍候"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ghostOnWarningContainer().copy(alpha = 0.78f)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (shizukuState == ShizukuState.PERMISSION_REQUIRED) {
                                Button(
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ghostWarningColor(),
                                        contentColor = ghostOnWarningColor()
                                    ),
                                    onClick = { app.shizukuManager.requestPermission() }
                                ) {
                                    Text("授权")
                                }
                            } else {
                                Button(
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ghostWarningColor(),
                                        contentColor = ghostOnWarningColor()
                                    ),
                                    onClick = { PermissionChecker.openShizukuApp(ctx) }
                                ) {
                                    Icon(
                                        imageVector = GhostVectors.OpenInNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("打开 Shizuku")
                                }
                                FilledTonalIconButton(
                                    onClick = { app.shizukuManager.refreshState() },
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = ghostWarningColor().copy(alpha = 0.14f),
                                        contentColor = ghostOnWarningContainer()
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "刷新",
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Remaining missing permissions (single concise M3 card)
            if (missingOptionalPerms.isNotEmpty()) {
                val first = missingOptionalPerms.first().label
                val title = if (missingOptionalPerms.size == 1) {
                    "${first}未授权"
                } else {
                    "${first}等 ${missingOptionalPerms.size} 项未授权"
                }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenPermissions),
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            modifier = Modifier.size(38.dp),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = GhostVectors.Shield,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 3. Single-Choice Channel Selector (LAN / Remote)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !isRemote,
                    onClick = {
                        if (isRemote) {
                            app.configStore.setActiveChannel(GatewayConfig.CHANNEL_LAN)
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    icon = {
                        SegmentedButtonDefaults.Icon(
                            active = !isRemote,
                            inactiveContent = {
                                Icon(
                                    imageVector = GhostVectors.Wifi,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                    }
                ) {
                    Text("局域网")
                }

                SegmentedButton(
                    selected = isRemote,
                    onClick = {
                        if (!isRemote) {
                            val updated = app.configStore.setActiveChannel(GatewayConfig.CHANNEL_REMOTE)
                            if (running && !updated.isRemoteConfigured()) {
                                GatewayForegroundService.stop(ctx)
                            }
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    icon = {
                        SegmentedButtonDefaults.Icon(
                            active = isRemote,
                            inactiveContent = {
                                Icon(
                                    imageVector = GhostVectors.Cloud,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                    }
                ) {
                    Text("远程中继")
                }
            }

            // 4. Active Channel Bento Hero Card (no switch toggle; Connect + Config icon or Config only)
            val channelTitle = if (isRemote) "远程中继" else "局域网"
            val channelAddress = if (isRemote) {
                when {
                    !cfg.isRemoteConfigured() -> "未配置"
                    running && wssState == WssState.CONNECTING -> "重连中"
                    running && wssState == WssState.ERROR -> "连接异常"
                    else -> ClientSnippetBuilder.deriveRemoteHost(cfg.hubWsUrl).ifBlank { cfg.hubWsUrl }
                }
            } else {
                val ip = lanStatus.ipAddress.ifBlank { "等待 Wi-Fi" }
                if (lanStatus.ipAddress.isNotBlank()) "$ip:${cfg.lanPort}" else ip
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainer
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            modifier = Modifier.size(42.dp),
                            shape = CircleShape,
                            color = when {
                                transportHealthy -> ghostRunningContainer()
                                channelConfigured -> MaterialTheme.colorScheme.primaryContainer
                                else -> MaterialTheme.colorScheme.surfaceContainerHigh
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isRemote) GhostVectors.Cloud else GhostVectors.Wifi,
                                    contentDescription = null,
                                    tint = when {
                                        transportHealthy -> ghostOnRunningContainer()
                                        channelConfigured -> MaterialTheme.colorScheme.onPrimaryContainer
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = channelTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = channelAddress,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (channelConfigured) {
                            FilledTonalButton(
                                modifier = Modifier.weight(1f),
                                onClick = onOpenConnect
                            ) {
                                Icon(
                                    imageVector = GhostVectors.Link,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("接入")
                            }
                            FilledTonalIconButton(
                                onClick = { if (isRemote) onOpenRemoteConfig() else onOpenLanConfig() },
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            ) {
                                Icon(
                                    imageVector = GhostVectors.Tune,
                                    contentDescription = "配置",
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        } else {
                            Button(
                                modifier = Modifier.weight(1f),
                                onClick = onOpenRemoteConfig
                            ) {
                                Icon(
                                    imageVector = GhostVectors.Tune,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("配置")
                            }
                        }
                    }
                }
            }

            // 5. Two-Column Bento Grid: REST API (with Switch) + Capabilities (navigates to Settings subpage)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Left Bento: REST API
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(126.dp),
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                modifier = Modifier.size(36.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = if (cfg.apiServerEnabled) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = GhostVectors.Api,
                                        contentDescription = null,
                                        tint = if (cfg.apiServerEnabled) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Switch(
                                checked = cfg.apiServerEnabled,
                                onCheckedChange = { enabled ->
                                    app.configStore.setApiServerEnabled(enabled)
                                }
                            )
                        }
                        Column {
                            Text(
                                text = "REST API",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (cfg.apiServerEnabled) "已开启" else "已关闭",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Right Bento: Capabilities -> navigates to Capabilities subpage
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(126.dp),
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    onClick = onOpenCapabilities
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                modifier = Modifier.size(36.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = GhostVectors.Extension,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "能力",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "$enabledCaps / $totalCaps",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatUptime(totalSeconds: Long): String {
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return "%02d:%02d:%02d".format(h, m, s)
}
