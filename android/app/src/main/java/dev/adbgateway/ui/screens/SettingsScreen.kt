package dev.adbgateway.ui.screens

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import android.content.ClipboardManager
import android.content.Context
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.config.ClientSnippetBuilder
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.ui.theme.CapabilityIcon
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
fun SettingsScreen(
    snackbarHostState: SnackbarHostState,
    autoExpandLogs: Boolean = false,
    onLogsExpandedConsumed: () -> Unit = {},
    onOpenAppFunctions: () -> Unit = {},
    onOpenApiConfig: () -> Unit = {},
    onReopenOnboarding: () -> Unit
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val app = AdbGatewayApp.instance
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val cfg by app.configStore.config.collectAsState()
    val logs by app.auditLog.entries.collectAsState()

    var hasOverlayPermission by remember { mutableStateOf(app.overlayManager.hasOverlayPermission()) }
    var notifAccessGranted by remember {
        mutableStateOf(
            Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
                ?.contains(ctx.packageName) == true
        )
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPermission = app.overlayManager.hasOverlayPermission()
                notifAccessGranted = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
                    ?.contains(ctx.packageName) == true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var deviceName by remember(cfg.deviceName) { mutableStateOf(cfg.deviceName) }
    var lanPortText by remember(cfg.lanPort) { mutableStateOf(cfg.lanPort.toString()) }
    var revealLanToken by remember { mutableStateOf(false) }

    val wssState by app.wssClient.state.collectAsState()
    val running by GatewayForegroundService.running.collectAsState()

    var expandAdvancedRemote by remember { mutableStateOf(false) }
    var hubWsUrl by remember(cfg.hubWsUrl) { mutableStateOf(cfg.hubWsUrl) }
    var deviceToken by remember(cfg.deviceToken) { mutableStateOf(cfg.deviceToken) }
    var pasteFeedback by remember { mutableStateOf<String?>(null) }
    var pasteIsError by remember { mutableStateOf(false) }

    var expandLogs by remember { mutableStateOf(false) }
    var pendingCapabilityPermission by remember { mutableStateOf<CapabilityId?>(null) }

    val capabilityPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val cap = pendingCapabilityPermission
        pendingCapabilityPermission = null
        if (cap != null) {
            val allGranted = results.values.all { it }
            if (allGranted) {
                app.configStore.setCapability(cap, true)
                scope.launch { snackbarHostState.showSnackbar("已开启「${cap.displayName}」") }
            } else {
                app.configStore.setCapability(cap, false)
                scope.launch { snackbarHostState.showSnackbar("未授予所需权限，无法开启「${cap.displayName}」") }
            }
        }
    }

    LaunchedEffect(autoExpandLogs) {
        if (autoExpandLogs) {
            expandLogs = true
            onLogsExpandedConsumed()
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            LargeTopAppBar(
                title = { Text("设置") },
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
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Section 0: REST API 服务入口
            SettingsSectionHeader("REST API 服务")
            SettingsGroupCard {
                ListItem(
                    modifier = Modifier.clickable(onClick = onOpenApiConfig),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("REST API 服务配置") },
                    supportingContent = {
                        Text(
                            if (cfg.apiServerEnabled) {
                                "已开启 · 独立管理 ${cfg.apiCapabilities.enabledCount()} / ${CapabilityId.entries.size} 项能力"
                            } else {
                                "已关闭 · 点击配置独立开关与调用示例"
                            }
                        )
                    },
                    trailingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null
                        )
                    }
                )
            }

            // Section 1: MCP 能力开关 (Capabilities)
            SettingsSectionHeader("MCP 能力开关")
            SettingsGroupCard {
                val capabilities = CapabilityId.entries
                capabilities.forEachIndexed { index, cap ->
                    val available = cap.isAvailableOnDevice()
                    val isPlaceholder = cap.tools.isEmpty()
                    val switchEnabled = available && !isPlaceholder
                    val checked = switchEnabled && cfg.capabilities.isEnabled(cap)

                    ListItem(
                        modifier = if (cap == CapabilityId.APP_FUNCTIONS) {
                            Modifier.clickable(onClick = onOpenAppFunctions)
                        } else {
                            Modifier
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            CapabilityIcon(
                                capability = cap,
                                enabled = checked,
                                tint = when {
                                    !switchEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                    checked -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        },
                        headlineContent = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = cap.displayName,
                                    color = if (switchEnabled) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                when {
                                    !available -> {
                                        Text(
                                            text = "需 Android 16+",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    isPlaceholder -> {
                                        Text(
                                            text = "即将开放",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }

                                    cap.isHighRisk -> {
                                        Text(
                                            text = "高风险",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        },
                        supportingContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = cap.subtitle,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (cap == CapabilityId.FILES && checked) {
                                    Text(
                                        text = "允许目录：${cfg.allowedFileRoots.joinToString(", ")}",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (cap == CapabilityId.NOTIFICATIONS_CLIPBOARD && !notifAccessGranted) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "未开启通知使用权",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        TextButton(
                                            onClick = {
                                                runCatching {
                                                    ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                                }.onFailure {
                                                    scope.launch { snackbarHostState.showSnackbar("无法打开通知使用权设置") }
                                                }
                                            }
                                        ) {
                                            Text("去开启", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        },
                        trailingContent = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (cap == CapabilityId.APP_FUNCTIONS) {
                                    TextButton(onClick = onOpenAppFunctions) {
                                        Text("测试")
                                    }
                                }
                                Switch(
                                    checked = checked,
                                    enabled = switchEnabled,
                                    onCheckedChange = { wantEnabled ->
                                        if (!switchEnabled) return@Switch
                                        val missingPerms = cap.androidPermissions.filter { perm ->
                                            ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED
                                        }
                                        if (wantEnabled && missingPerms.isNotEmpty()) {
                                            pendingCapabilityPermission = cap
                                            capabilityPermissionLauncher.launch(missingPerms.toTypedArray())
                                        } else {
                                            app.configStore.setCapability(cap, wantEnabled)
                                        }
                                    }
                                )
                            }
                        }
                    )
                    if (index < capabilities.lastIndex) {
                        GhostGroupDivider()
                    }
                }
            }

            // Section 1.5: 主屏操控反馈 (Optional)
            SettingsSectionHeader("主屏操控反馈")
            SettingsGroupCard {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("主屏彩条光环") },
                    supportingContent = { Text("AI 操控主屏时在边缘显示可选的柔和提示") },
                    trailingContent = {
                        Switch(
                            checked = cfg.overlayHaloEnabled,
                            onCheckedChange = { wantEnabled ->
                                app.configStore.save(cfg.copy(overlayHaloEnabled = wantEnabled))
                                hasOverlayPermission = app.overlayManager.hasOverlayPermission()
                            }
                        )
                    }
                )
                AnimatedVisibility(visible = cfg.overlayHaloEnabled && !hasOverlayPermission) {
                    ListItem(
                        modifier = Modifier.clickable {
                            ctx.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${ctx.packageName}")
                                )
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        headlineContent = {
                            Text(
                                text = "前往开启悬浮窗权限",
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        },
                        supportingContent = {
                            Text(
                                text = "仅用于显示可选的主屏光环提示，不开启也不影响操控。",
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                            )
                        },
                        trailingContent = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    )
                }
                GhostGroupDivider()
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("预览主屏光晕") },
                    supportingContent = { Text("立即触发一次主屏边缘柔和光晕预览") },
                    trailingContent = {
                        TextButton(
                            onClick = {
                                app.overlayManager.notifyAiAction(0, "测试主屏提示")
                                scope.launch { snackbarHostState.showSnackbar("已触发主屏反馈预览") }
                            }
                        ) {
                            Text("预览效果")
                        }
                    }
                )
            }

            // Section 2: 设备与启动
            SettingsSectionHeader("设备与启动")
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it },
                        label = { Text("设备标识名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                app.configStore.save(
                                    cfg.copy(deviceName = deviceName.trim().ifBlank { cfg.deviceName })
                                )
                                scope.launch { snackbarHostState.showSnackbar("已保存设备名称") }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("保存名称")
                        }
                        FilledTonalButton(
                            onClick = {
                                app.configStore.resetDefaultDeviceName()
                                deviceName = app.configStore.config.value.deviceName
                                scope.launch { snackbarHostState.showSnackbar("已重置为系统设备名") }
                            }
                        ) {
                            Text("重置为系统设备名")
                        }
                    }


                }
                GhostGroupDivider()
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("开机自启") },
                    supportingContent = { Text("系统重启后自动拉起前台服务") },
                    trailingContent = {
                        Switch(
                            checked = cfg.autoStartOnBoot,
                            onCheckedChange = { app.configStore.save(cfg.copy(autoStartOnBoot = it)) }
                        )
                    }
                )
                GhostGroupDivider()
                ListItem(
                    modifier = Modifier.clickable {
                        val pm = ctx.getSystemService(PowerManager::class.java)
                        if (pm != null && !pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
                            ctx.startActivity(
                                Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:${ctx.packageName}")
                                )
                            )
                        } else {
                            scope.launch { snackbarHostState.showSnackbar("当前已忽略电池优化") }
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("忽略电池优化") },
                    supportingContent = { Text("减少系统后台回收，提升常驻稳定性") },
                    trailingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null
                        )
                    }
                )
            }

            // Section 3: 局域网直连
            SettingsSectionHeader("局域网直连")
            SettingsGroupCard {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("启用局域网直连 (/mcp)") },
                    supportingContent = { Text("本机暴露 Streamable HTTP MCP，零电脑依赖") },
                    trailingContent = {
                        Switch(
                            checked = cfg.lanEnabled,
                            onCheckedChange = { app.configStore.save(cfg.copy(lanEnabled = it)) }
                        )
                    }
                )
                GhostGroupDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = lanPortText,
                        onValueChange = { lanPortText = it.filter { ch -> ch.isDigit() }.take(5) },
                        label = { Text("端口") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            val parsed = lanPortText.toIntOrNull()?.takeIf { it in 1024..65535 }
                            if (parsed == null) {
                                scope.launch { snackbarHostState.showSnackbar("端口需在 1024–65535 之间") }
                            } else {
                                app.configStore.save(cfg.copy(lanPort = parsed))
                                scope.launch { snackbarHostState.showSnackbar("已保存端口：$parsed") }
                            }
                        }
                    ) {
                        Text("应用")
                    }
                }
                GhostGroupDivider()
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("LAN Bearer Token") },
                    supportingContent = {
                        Text(
                            text = if (revealLanToken) {
                                cfg.lanToken.ifBlank { "未生成" }
                            } else {
                                if (cfg.lanToken.length > 8) {
                                    "${cfg.lanToken.take(4)}••••••••${cfg.lanToken.takeLast(4)}"
                                } else {
                                    "••••••••"
                                }
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    },
                    trailingContent = {
                        TextButton(onClick = { revealLanToken = !revealLanToken }) {
                            Text(if (revealLanToken) "隐藏" else "显示")
                        }
                    }
                )
                GhostGroupDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            val snippet = app.lanMcpServer.buildClientConfigSnippet(cfg)
                            copyToClipboard(ctx, "GhostDroid MCP JSON", snippet)
                            scope.launch { snackbarHostState.showSnackbar("已复制 MCP JSON 配置") }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("复制 MCP JSON")
                    }
                    TextButton(
                        onClick = {
                            app.configStore.regenerateLanToken()
                            scope.launch { snackbarHostState.showSnackbar("已轮换 LAN Token") }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("轮换 Token")
                    }
                }
            }

            // Section 4: 远程中转（Hub）
            SettingsSectionHeader("远程中转（Hub）")
            SettingsGroupCard {
                val remoteConfigured = cfg.isRemoteConfigured()
                val remoteStatusColor = when {
                    !remoteConfigured -> MaterialTheme.colorScheme.onSurfaceVariant
                    !cfg.remoteEnabled -> MaterialTheme.colorScheme.onSurfaceVariant
                    wssState == WssState.ONLINE -> ghostSuccessColor()
                    wssState == WssState.CONNECTING -> ghostWarningColor()
                    wssState == WssState.ERROR -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val remoteStatusText = when {
                    !remoteConfigured -> "未配置 · 通过自建中转服务跨网连接"
                    !cfg.remoteEnabled -> "已关闭 · ${cfg.hubWsUrl}"
                    wssState == WssState.ONLINE -> "已连接 · ${cfg.hubWsUrl}"
                    wssState == WssState.CONNECTING -> "连接中 · ${cfg.hubWsUrl}"
                    wssState == WssState.ERROR -> "连接异常 · ${cfg.hubWsUrl}"
                    else -> "已配置 · ${cfg.hubWsUrl}"
                }

                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = remoteStatusColor
                        )
                    },
                    headlineContent = { Text("启用远程中转") },
                    supportingContent = {
                        Text(
                            text = remoteStatusText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = if (remoteConfigured) FontFamily.Monospace else FontFamily.Default
                            ),
                            color = remoteStatusColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    trailingContent = {
                        Switch(
                            checked = cfg.remoteEnabled && remoteConfigured,
                            onCheckedChange = { wantEnabled ->
                                if (wantEnabled && !remoteConfigured) {
                                    expandAdvancedRemote = true
                                    scope.launch {
                                        snackbarHostState.showSnackbar("请先填写中转服务地址与设备接入密钥")
                                    }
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
                            }
                        )
                    }
                )
                GhostGroupDivider()
                ListItem(
                    modifier = Modifier.clickable { expandAdvancedRemote = !expandAdvancedRemote },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("配置中转服务地址与密钥") },
                    supportingContent = {
                        Text(if (expandAdvancedRemote) "点击收起" else "支持粘贴 adbgw://pair 配置链接或手动填写")
                    },
                    trailingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null
                        )
                    }
                )
                AnimatedVisibility(visible = expandAdvancedRemote) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "通过你部署在 Cloudflare 或 VPS 上的中转服务（Hub）转发，实现跨网控制与多设备聚合。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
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
                                        if (hub.isNotBlank()) hubWsUrl = hub
                                        if (token.isNotBlank()) deviceToken = token
                                        if (name.isNotBlank()) deviceName = name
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
                            value = hubWsUrl,
                            onValueChange = { hubWsUrl = it },
                            label = { Text("中转服务地址 (wss://...)") },
                            placeholder = { Text("wss://hub.example.com/agent/ws") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = deviceToken,
                            onValueChange = { deviceToken = it },
                            label = { Text("设备接入密钥 (DEVICE_ENROLL_TOKEN)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.fillMaxWidth()
                        )
                        val manualValid =
                            (hubWsUrl.trim().startsWith("ws://") || hubWsUrl.trim().startsWith("wss://")) &&
                                deviceToken.trim().isNotBlank()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    val updated = cfg.copy(
                                        hubWsUrl = hubWsUrl.trim(),
                                        deviceToken = deviceToken.trim(),
                                        remoteEnabled = true
                                    )
                                    app.configStore.save(updated)
                                    if (running) {
                                        app.wssClient.start(updated)
                                    } else {
                                        GatewayForegroundService.start(ctx)
                                    }
                                    scope.launch { snackbarHostState.showSnackbar("已保存并开启远程中转") }
                                },
                                enabled = manualValid,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("保存并开启")
                            }
                            if (remoteConfigured) {
                                FilledTonalButton(
                                    onClick = {
                                        copyToClipboard(ctx, "adbgw", cfg.toPairingUri())
                                        scope.launch { snackbarHostState.showSnackbar("已复制配置链接") }
                                    }
                                ) {
                                    Text("复制链接")
                                }
                            }
                        }
                        TextButton(
                            onClick = {
                                runCatching {
                                    ctx.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(ClientSnippetBuilder.DOCS_HUB_DEPLOY_URL))
                                    )
                                }.onFailure {
                                    scope.launch { snackbarHostState.showSnackbar("无法打开浏览器") }
                                }
                            }
                        ) {
                            Text("如何部署中转服务 ↗")
                        }
                    }
                }
            }

            // Section 5: 日志与引导
            SettingsSectionHeader("日志与引导")
            SettingsGroupCard {
                ListItem(
                    modifier = Modifier.clickable { expandLogs = !expandLogs },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(imageVector = Icons.Rounded.Info, contentDescription = null)
                    },
                    headlineContent = { Text("审计日志 (${logs.size})") },
                    supportingContent = { Text(if (expandLogs) "点击收起完整记录" else "点击展开查看完整日志") },
                    trailingContent = {
                        if (logs.isNotEmpty()) {
                            TextButton(onClick = { app.auditLog.clear() }) {
                                Icon(
                                    imageVector = Icons.Rounded.Delete,
                                    contentDescription = "清空",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("清空", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                )
                AnimatedVisibility(visible = expandLogs) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        shape = GhostShapes.InnerCard,
                        color = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (logs.isEmpty()) {
                                Text(
                                    text = "暂无日志",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                logs.asReversed().forEach { entry ->
                                    Text(
                                        text = "[${entry.timestamp}] ${entry.tag}: ${entry.message}",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = if (entry.isError) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                GhostGroupDivider()
                ListItem(
                    modifier = Modifier.clickable {
                        app.configStore.save(cfg.copy(onboardingCompleted = false))
                        onReopenOnboarding()
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("重新查看使用引导") },
                    trailingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null
                        )
                    }
                )
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
