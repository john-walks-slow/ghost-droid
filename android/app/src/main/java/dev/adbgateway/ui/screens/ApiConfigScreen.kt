package dev.adbgateway.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.lan.LanState
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.ui.theme.CapabilityIcon
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.GhostVectors
import dev.adbgateway.ui.theme.SettingsGroupCard
import dev.adbgateway.ui.theme.SettingsSectionHeader
import dev.adbgateway.ws.WssState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApiConfigScreen(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit
) {
    val app = AdbGatewayApp.instance
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val cfg by app.configStore.config.collectAsState()
    val lanStatus by app.lanMcpServer.status.collectAsState()
    val wssState by app.wssClient.state.collectAsState()
    val running by GatewayForegroundService.running.collectAsState()

    var permissionRefreshTick by remember { mutableIntStateOf(0) }
    var notifAccessGranted by remember { mutableStateOf(isNotificationListenerEnabled(ctx)) }
    var pendingCapabilityPermission by remember { mutableStateOf<CapabilityId?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notifAccessGranted = isNotificationListenerEnabled(ctx)
                permissionRefreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val cap = pendingCapabilityPermission
        pendingCapabilityPermission = null
        permissionRefreshTick++
        if (cap != null) {
            val allGranted = results.values.all { it }
            if (allGranted) {
                app.configStore.setApiCapability(cap, true)
                scope.launch { snackbarHostState.showSnackbar("已开启 REST API「${cap.displayName}」") }
            } else {
                scope.launch { snackbarHostState.showSnackbar("未授予所需权限，请稍后重试") }
            }
        }
    }

    val lanBaseUrl = remember(lanStatus.ipAddress, lanStatus.port, cfg.lanPort) {
        val host = lanStatus.ipAddress.ifBlank { "<phone-ip>" }
        val port = if (lanStatus.port > 0) lanStatus.port else cfg.lanPort
        "http://$host:$port/api/v1"
    }
    val hubBaseUrl = remember(cfg.hubWsUrl) {
        deriveHubApiBaseUrl(cfg.hubWsUrl)
    }

    val isRemote = cfg.isRemoteMode()
    val effectiveApiUrl = remember(isRemote, lanBaseUrl, cfg.hubWsUrl, cfg.deviceName) {
        if (isRemote) {
            dev.adbgateway.config.ClientSnippetBuilder.deriveRemoteApiUrl(cfg.hubWsUrl, cfg.deviceName)
        } else {
            lanBaseUrl
        }
    }
    val effectiveApiToken = remember(isRemote, cfg.hubAuthToken, cfg.deviceToken, cfg.lanToken) {
        if (isRemote) cfg.effectiveRemoteToken().ifBlank { "<HUB_AUTH_TOKEN>" }
        else cfg.lanToken.ifBlank { "<LAN_TOKEN>" }
    }
    val quickstartSnippet = remember(effectiveApiUrl, effectiveApiToken) {
        dev.adbgateway.config.ClientSnippetBuilder.buildRestQuickstart(effectiveApiUrl, effectiveApiToken)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text("REST API 服务") },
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
            // Status Card (surfaceContainerLow, 20dp radius)
            val isActive = cfg.apiServerEnabled && if (isRemote) wssState == WssState.ONLINE else lanStatus.state == LanState.RUNNING
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isActive) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (isActive) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                Text(
                                    text = when {
                                        !cfg.apiServerEnabled -> "已停止"
                                        isRemote && wssState == WssState.ONLINE -> "运行中 · 远程"
                                        isRemote && wssState == WssState.CONNECTING -> "连接中 · 远程"
                                        isRemote -> "待连接 · 远程"
                                        lanStatus.state == LanState.RUNNING -> "运行中 · 局域网"
                                        lanStatus.state == LanState.STARTING -> "启动中"
                                        lanStatus.state == LanState.ERROR -> "异常"
                                        else -> "待启动"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isActive) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                        Text(
                            text = "已开放 ${cfg.apiCapabilities.enabledCount()} / ${CapabilityId.entries.size} 项能力",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    EndpointRow(label = "局域网 REST", value = lanBaseUrl)
                    if (hubBaseUrl.isNotBlank()) {
                        val hubHint = if (wssState == WssState.ONLINE) "（Hub 在线）" else "（Hub 未在线）"
                        EndpointRow(label = "远程 Hub REST $hubHint", value = hubBaseUrl)
                    }
                    if (cfg.apiServerEnabled && lanStatus.state == LanState.ERROR && !lanStatus.error.isNullOrBlank()) {
                        Text(
                            text = "启动错误：${lanStatus.error}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Main Toggle Row
            SettingsGroupCard {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = {
                        Text(
                            text = "启用 REST API 服务",
                            fontWeight = FontWeight.Medium
                        )
                    },
                    supportingContent = {
                        Text("通过 /api/v1/tools 暴露受 Bearer Token 保护的 HTTP 接口")
                    },
                    trailingContent = {
                        Switch(
                            checked = cfg.apiServerEnabled,
                            onCheckedChange = { enabled ->
                                val updated = app.configStore.setApiServerEnabled(enabled)
                                if (enabled) {
                                    if (!running) {
                                        GatewayForegroundService.start(ctx)
                                    } else if (updated.isLanMode() && lanStatus.state != LanState.RUNNING && lanStatus.state != LanState.STARTING) {
                                        app.lanMcpServer.start(updated)
                                    }
                                } else {
                                    if (!updated.shouldRunLanSocket()) {
                                        app.lanMcpServer.stop()
                                    }
                                    if (!updated.lanEnabled && !updated.remoteEnabled && !updated.apiServerEnabled) {
                                        GatewayForegroundService.stop(ctx)
                                    }
                                }
                            }
                        )
                    }
                )
            }

            // Independent Capability Matrix Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "REST API 能力开关",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            app.configStore.setAllApiCapabilities(true)
                            scope.launch { snackbarHostState.showSnackbar("已开启全部 REST API 能力") }
                        }
                    ) {
                        Text("全开")
                    }
                    TextButton(
                        onClick = {
                            app.configStore.setAllApiCapabilities(false)
                            scope.launch { snackbarHostState.showSnackbar("已关闭全部 REST API 能力") }
                        }
                    ) {
                        Text("全关")
                    }
                }
            }

            SettingsGroupCard {
                val capabilities = CapabilityId.entries
                capabilities.forEachIndexed { index, cap ->
                    val available = cap.isAvailableOnDevice()
                    val checked = available && cfg.apiCapabilities.isEnabled(cap)
                    val missingPerms = remember(cap, permissionRefreshTick) {
                        cap.androidPermissions.filter { perm ->
                            ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED
                        }
                    }
                    val needsNotifAccess = cap.requiresNotificationAccess && !notifAccessGranted

                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            CapabilityIcon(
                                capability = cap,
                                enabled = checked,
                                tint = when {
                                    !available -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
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
                                    color = if (available) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                if (!available) {
                                    Text(
                                        text = "需 Android 16+",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        },
                        supportingContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = cap.subtitle,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (available && missingPerms.isNotEmpty()) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainer
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "缺少 ${missingPerms.size} 项运行时权限",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            TextButton(
                                                onClick = {
                                                    pendingCapabilityPermission = cap
                                                    permissionLauncher.launch(missingPerms.toTypedArray())
                                                }
                                            ) {
                                                Text("授权", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                }
                                if (available && needsNotifAccess) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainer
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "需开启通知使用权",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            TextButton(
                                                onClick = { openNotificationListenerSettings(ctx, scope, snackbarHostState) }
                                            ) {
                                                Text("去开启", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        trailingContent = {
                            Switch(
                                checked = checked,
                                enabled = available,
                                onCheckedChange = { wantEnabled ->
                                    if (!available) return@Switch
                                    app.configStore.setApiCapability(cap, wantEnabled)
                                }
                            )
                        }
                    )
                    if (index < capabilities.lastIndex) {
                        GhostGroupDivider()
                    }
                }
            }

            // Copyable Quickstart Card
            SettingsSectionHeader("快速调用示例")
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        Text(
                            text = quickstartSnippet,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(12.dp)
                        )
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("GhostDroid REST API", quickstartSnippet))
                            scope.launch { snackbarHostState.showSnackbar("已复制 REST API 调用示例") }
                        }
                    ) {
                        Icon(GhostVectors.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("一键复制命令")
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun EndpointRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun deriveHubApiBaseUrl(hubWsUrl: String): String {
    val trimmed = hubWsUrl.trim()
    if (!trimmed.startsWith("ws://") && !trimmed.startsWith("wss://")) return ""
    val httpScheme = if (trimmed.startsWith("wss://")) "https://" else "http://"
    val withoutScheme = trimmed.removePrefix("wss://").removePrefix("ws://")
    val hostAndPort = withoutScheme.substringBefore('/')
    if (hostAndPort.isBlank()) return ""
    return "$httpScheme$hostAndPort/api/v1"
}

private fun isNotificationListenerEnabled(context: Context): Boolean {
    val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        ?: return false
    return flat.contains(context.packageName)
}

private fun openNotificationListenerSettings(
    ctx: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    snackbarHostState: SnackbarHostState
) {
    runCatching {
        ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }.onFailure {
        scope.launch { snackbarHostState.showSnackbar("无法打开通知使用权设置") }
    }
}
