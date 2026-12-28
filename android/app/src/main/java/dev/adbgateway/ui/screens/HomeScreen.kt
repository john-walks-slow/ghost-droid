package dev.adbgateway.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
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
import dev.adbgateway.config.PermissionId
import dev.adbgateway.lan.LanState
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.GhostMotion
import dev.adbgateway.ui.theme.GhostVectors
import dev.adbgateway.ui.theme.SettingsSectionHeader
import dev.adbgateway.ui.theme.ghostOnRunningContainer
import dev.adbgateway.ui.theme.ghostOnRunningGreen
import dev.adbgateway.ui.theme.ghostOnWarningColor
import dev.adbgateway.ui.theme.ghostOnWarningContainer
import dev.adbgateway.ui.theme.ghostRunningContainer
import dev.adbgateway.ui.theme.ghostRunningGreen
import dev.adbgateway.ui.theme.ghostWarningColor
import dev.adbgateway.ui.theme.ghostWarningContainer
import dev.adbgateway.ws.WssState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class RuntimeBadgeState { HIDDEN, CHECKING, WARNING, RECONNECTING, RUNNING }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    snackbarHostState: SnackbarHostState,
    onOpenConnect: (Int) -> Unit,
    onOpenLanConfig: () -> Unit,
    onOpenRemoteConfig: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenCapabilities: (Int) -> Unit
) {
    val app = AdbGatewayApp.instance
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    fun showNotice(msg: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }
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
                scope.launch(Dispatchers.IO) { app.shizukuManager.refreshState() }
                permRefreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val shizukuChecking = shizukuState == ShizukuState.BINDING
    val shizukuNeedsAction = remember(cfg, shizukuState) {
        PermissionChecker.needsShizukuWarning(cfg, shizukuState)
    }
    var missingOptionalPerms by remember { mutableStateOf<List<PermissionId>>(emptyList()) }
    LaunchedEffect(permRefreshTick, cfg, shizukuState) {
        missingOptionalPerms = withContext(Dispatchers.IO) {
            PermissionChecker.missingActiveOtherPermissions(ctx, cfg, shizukuState)
        }
    }

    val isRemote = cfg.isRemoteMode()
    val channelConfigured = !isRemote || cfg.isRemoteConfigured()
    val transportHealthy = running && if (isRemote) wssState == WssState.ONLINE else lanStatus.state == LanState.RUNNING
    val transportReconnecting = running && if (isRemote) wssState == WssState.CONNECTING else lanStatus.state == LanState.STARTING
    val transportError = running && if (isRemote) wssState == WssState.ERROR else lanStatus.state == LanState.ERROR

    // Top-right badge represents PURE runtime/connection state (no overlap with permission cards)
    val badgeState = when {
        shizukuChecking -> RuntimeBadgeState.CHECKING
        transportError -> RuntimeBadgeState.WARNING
        transportReconnecting -> RuntimeBadgeState.RECONNECTING
        transportHealthy || running -> RuntimeBadgeState.RUNNING
        else -> RuntimeBadgeState.HIDDEN
    }

    val totalCaps = CapabilityId.entries.size
    val mcpEnabledCaps = cfg.capabilities.enabledCount()
    val apiEnabledCaps = cfg.apiCapabilities.enabledCount()

    val fabContainerColor by animateColorAsState(
        targetValue = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer,
        animationSpec = GhostMotion.defaultEffects(),
        label = "fabContainer"
    )
    val fabContentColor by animateColorAsState(
        targetValue = if (running) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer,
        animationSpec = GhostMotion.defaultEffects(),
        label = "fabContent"
    )

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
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
                    AnimatedVisibility(
                        visible = badgeState != RuntimeBadgeState.HIDDEN,
                        enter = scaleIn(
                            initialScale = 0.8f,
                            animationSpec = GhostMotion.fastSpatial()
                        ) + fadeIn(animationSpec = GhostMotion.fastEffects()),
                        exit = scaleOut(
                            targetScale = 0.8f,
                            animationSpec = GhostMotion.fastSpatial()
                        ) + fadeOut(animationSpec = GhostMotion.fastEffects())
                    ) {
                        val (bg, fg) = when (badgeState) {
                            RuntimeBadgeState.RUNNING -> ghostRunningGreen() to ghostOnRunningGreen()
                            RuntimeBadgeState.CHECKING -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.primary
                            RuntimeBadgeState.RECONNECTING -> ghostWarningContainer() to ghostWarningColor()
                            RuntimeBadgeState.WARNING -> ghostWarningContainer() to ghostWarningColor()
                            RuntimeBadgeState.HIDDEN -> MaterialTheme.colorScheme.surface to MaterialTheme.colorScheme.onSurface
                        }
                        val animBg by animateColorAsState(bg, GhostMotion.defaultEffects(), label = "badgeBg")
                        val animFg by animateColorAsState(fg, GhostMotion.defaultEffects(), label = "badgeFg")

                        Surface(
                            modifier = Modifier
                                .padding(end = 16.dp)
                                .size(36.dp),
                            shape = CircleShape,
                            color = animBg,
                            onClick = {
                                when (badgeState) {
                                    RuntimeBadgeState.CHECKING -> {
                                        showNotice("正在检测 Shizuku")
                                    }
                                    RuntimeBadgeState.WARNING -> {
                                        if (transportError) {
                                            if (isRemote) onOpenRemoteConfig() else onOpenLanConfig()
                                        } else {
                                            onOpenPermissions()
                                        }
                                    }
                                    RuntimeBadgeState.RECONNECTING -> {
                                        showNotice("正在重连")
                                    }
                                    RuntimeBadgeState.RUNNING -> {
                                        showNotice("运行中")
                                    }
                                    RuntimeBadgeState.HIDDEN -> Unit
                                }
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                AnimatedContent(
                                    targetState = badgeState,
                                    transitionSpec = { GhostMotion.iconSwap() },
                                    label = "badgeIcon"
                                ) { target ->
                                    when (target) {
                                        RuntimeBadgeState.CHECKING,
                                        RuntimeBadgeState.RECONNECTING -> {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.2.dp,
                                                color = animFg
                                            )
                                        }
                                        RuntimeBadgeState.RUNNING -> {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = animFg,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                        else -> {
                                            Icon(
                                                imageVector = Icons.Rounded.Warning,
                                                contentDescription = null,
                                                tint = animFg,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                    }
                                }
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

                        if (isRemote && !cfg.isRemoteConfigured()) {
                            showNotice("请先配置远程中继")
                            return@ExtendedFloatingActionButton
                        }
                        GatewayForegroundService.start(ctx)
                    }
                },
                containerColor = fabContainerColor,
                contentColor = fabContentColor,
                icon = {
                    AnimatedContent(
                        targetState = running,
                        transitionSpec = { GhostMotion.iconSwap() },
                        label = "fabIcon"
                    ) { isRunning ->
                        Icon(
                            imageVector = if (isRunning) GhostVectors.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = null
                        )
                    }
                },
                text = {
                    AnimatedContent(
                        targetState = running,
                        transitionSpec = { GhostMotion.labelSwap() },
                        label = "fabText"
                    ) { isRunning ->
                        if (isRunning) {
                            UptimeLabel(startedAtMs = startedAtMs)
                        } else {
                            Text(
                                text = "启动",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                        }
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
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. Shizuku Warning Card (hidden while BINDING / checking)
            AnimatedVisibility(
                visible = shizukuNeedsAction,
                enter = GhostMotion.expandEnter(),
                exit = GhostMotion.collapseExit()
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

            // 2. Remaining missing permissions card
            AnimatedVisibility(
                visible = missingOptionalPerms.isNotEmpty(),
                enter = GhostMotion.expandEnter(),
                exit = GhostMotion.collapseExit()
            ) {
                val first = missingOptionalPerms.firstOrNull()?.label.orEmpty()
                val title = if (missingOptionalPerms.size <= 1) {
                    "${first}未授权"
                } else {
                    "${first}等 ${missingOptionalPerms.size} 项未授权"
                }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenPermissions),
                    shape = RoundedCornerShape(22.dp),
                    color = ghostWarningContainer()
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
                            color = ghostWarningColor().copy(alpha = 0.14f)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = GhostVectors.Shield,
                                    contentDescription = null,
                                    tint = ghostWarningColor(),
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            color = ghostOnWarningContainer(),
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = ghostWarningColor()
                        )
                    }
                }
            }

            // 3. Connection Mode Section
            SettingsSectionHeader("连接方式")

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

            // Connection Status & Config Hero Card (status + config only!)
            val channelTitle = if (isRemote) "远程中继" else "局域网"
            val channelStatus = if (isRemote) {
                when {
                    !cfg.isRemoteConfigured() -> "未配置"
                    running && wssState == WssState.ONLINE ->
                        "在线 · ${ClientSnippetBuilder.deriveRemoteHost(cfg.hubWsUrl)}"
                    running && wssState == WssState.CONNECTING -> "重连中"
                    running && wssState == WssState.ERROR -> "连接异常"
                    else -> ClientSnippetBuilder.deriveRemoteHost(cfg.hubWsUrl).ifBlank { cfg.hubWsUrl }
                }
            } else {
                val ip = lanStatus.ipAddress
                when {
                    running && lanStatus.state == LanState.RUNNING && ip.isNotBlank() -> "监听中 · $ip:${cfg.lanPort}"
                    ip.isNotBlank() -> "$ip:${cfg.lanPort}"
                    else -> "端口 ${cfg.lanPort}"
                }
            }

            val heroIconBg by animateColorAsState(
                targetValue = when {
                    transportHealthy -> ghostRunningContainer()
                    channelConfigured -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                },
                animationSpec = GhostMotion.defaultEffects(),
                label = "heroIconBg"
            )
            val heroIconFg by animateColorAsState(
                targetValue = when {
                    transportHealthy -> ghostOnRunningContainer()
                    channelConfigured -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                animationSpec = GhostMotion.defaultEffects(),
                label = "heroIconFg"
            )

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(animationSpec = GhostMotion.defaultSpatial()),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainer
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        modifier = Modifier.size(42.dp),
                        shape = CircleShape,
                        color = heroIconBg
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isRemote) GhostVectors.Cloud else GhostVectors.Wifi,
                                contentDescription = null,
                                tint = heroIconFg,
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
                            text = channelStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (channelConfigured) {
                        FilledTonalButton(
                            onClick = { if (isRemote) onOpenRemoteConfig() else onOpenLanConfig() },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = GhostVectors.Tune,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("配置")
                        }
                    } else {
                        Button(
                            onClick = onOpenRemoteConfig,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = GhostVectors.Tune,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("配置")
                        }
                    }
                }
            }

            // 4. Service Interfaces Bento Section (Variant A: Compact 2-column cards with state-morphing Connect button)
            SettingsSectionHeader("服务接口")

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                InterfaceBentoCard(
                    modifier = Modifier.weight(1f),
                    icon = GhostVectors.McpPlug,
                    title = "MCP",
                    enabled = cfg.mcpServerEnabled,
                    serviceRunning = running,
                    capabilityCountText = "能力 $mcpEnabledCaps/$totalCaps",
                    onToggle = { enabled ->
                        app.configStore.setMcpServerEnabled(enabled)
                    },
                    onOpenCapabilities = { onOpenCapabilities(0) },
                    onOpenConnect = {
                        if (!channelConfigured) {
                            showNotice("请先配置远程中继")
                        } else {
                            onOpenConnect(0)
                        }
                    }
                )

                InterfaceBentoCard(
                    modifier = Modifier.weight(1f),
                    icon = GhostVectors.Api,
                    title = "REST API",
                    enabled = cfg.apiServerEnabled,
                    serviceRunning = running,
                    capabilityCountText = "能力 $apiEnabledCaps/$totalCaps",
                    onToggle = { enabled ->
                        app.configStore.setApiServerEnabled(enabled)
                    },
                    onOpenCapabilities = { onOpenCapabilities(1) },
                    onOpenConnect = {
                        if (!channelConfigured) {
                            showNotice("请先配置远程中继")
                        } else {
                            onOpenConnect(1)
                        }
                    }
                )
            }


        }
    }
}

@Composable
private fun InterfaceBentoCard(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    title: String,
    enabled: Boolean,
    serviceRunning: Boolean,
    capabilityCountText: String,
    onToggle: (Boolean) -> Unit,
    onOpenCapabilities: () -> Unit,
    onOpenConnect: () -> Unit
) {
    val iconBg by animateColorAsState(
        targetValue = if (enabled) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = GhostMotion.defaultEffects(),
        label = "bentoIconBg"
    )
    val iconFg by animateColorAsState(
        targetValue = if (enabled) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = GhostMotion.defaultEffects(),
        label = "bentoIconFg"
    )

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier.size(36.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = iconBg
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = iconFg,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle
                )
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenCapabilities)
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = capabilityCountText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp)
                )
            }

            AnimatedVisibility(
                visible = serviceRunning,
                enter = GhostMotion.expandEnter(),
                exit = GhostMotion.collapseExit()
            ) {
                FilledTonalButton(
                    onClick = onOpenConnect,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (enabled) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (enabled) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text("接入")
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = GhostVectors.ArrowOutward,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun UptimeLabel(startedAtMs: Long) {
    var elapsedSec by remember(startedAtMs) {
        mutableLongStateOf(
            if (startedAtMs > 0L) ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L) else 0L
        )
    }
    LaunchedEffect(startedAtMs) {
        if (startedAtMs <= 0L) {
            elapsedSec = 0L
        } else {
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L)
                delay(1000L)
            }
        }
    }
    Text(
        text = formatUptime(elapsedSec),
        style = MaterialTheme.typography.labelLarge.copy(
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum"
        )
    )
}

private fun formatUptime(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return "%02d:%02d:%02d".format(h, m, s)
}
