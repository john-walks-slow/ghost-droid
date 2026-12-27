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
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.PairingCodeDialog
import dev.adbgateway.ui.theme.SettingsGroupCard
import dev.adbgateway.ui.theme.SettingsSectionHeader
import dev.adbgateway.ui.theme.copyToClipboard
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    snackbarHostState: SnackbarHostState,
    autoExpandLogs: Boolean = false,
    onLogsExpandedConsumed: () -> Unit = {},
    onOpenAppFunctions: () -> Unit = {},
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
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPermission = app.overlayManager.hasOverlayPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var deviceName by remember(cfg.deviceName) { mutableStateOf(cfg.deviceName) }
    var lanPortText by remember(cfg.lanPort) { mutableStateOf(cfg.lanPort.toString()) }
    var revealLanToken by remember { mutableStateOf(false) }

    var showPairingDialog by remember { mutableStateOf(false) }
    var pairingBusy by remember { mutableStateOf(false) }
    var pairingError by remember { mutableStateOf<String?>(null) }

    var expandAdvancedRemote by remember { mutableStateOf(false) }
    var hubWsUrl by remember(cfg.hubWsUrl) { mutableStateOf(cfg.hubWsUrl) }
    var deviceToken by remember(cfg.deviceToken) { mutableStateOf(cfg.deviceToken) }

    var expandLogs by remember { mutableStateOf(false) }
    var pendingCapabilityPermission by remember { mutableStateOf<CapabilityId?>(null) }

    val capabilityPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val cap = pendingCapabilityPermission
        pendingCapabilityPermission = null
        if (cap != null) {
            if (granted) {
                app.configStore.setCapability(cap, true)
                scope.launch { snackbarHostState.showSnackbar("已开启「${cap.displayName}」") }
            } else {
                app.configStore.setCapability(cap, false)
                scope.launch { snackbarHostState.showSnackbar("未授予权限，无法开启「${cap.displayName}」") }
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
            // Section 1: 能力开关 (Capabilities)
            SettingsSectionHeader("能力开关")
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
                            Icon(
                                imageVector = if (cap.isHighRisk) Icons.Rounded.Warning else Icons.Rounded.Build,
                                contentDescription = null,
                                tint = when {
                                    !switchEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                    cap.isHighRisk -> MaterialTheme.colorScheme.error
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
                                        val perm = cap.androidPermission
                                        if (wantEnabled && perm != null &&
                                            ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED
                                        ) {
                                            pendingCapabilityPermission = cap
                                            capabilityPermissionLauncher.launch(perm)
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
                    headlineContent = { Text("操作提示（顶部胶囊 / Toast）") },
                    supportingContent = { Text("执行 AI 操作时简要提示当前动作") },
                    trailingContent = {
                        Switch(
                            checked = cfg.actionFeedbackEnabled,
                            onCheckedChange = { wantEnabled ->
                                app.configStore.save(cfg.copy(actionFeedbackEnabled = wantEnabled))
                            }
                        )
                    }
                )
                GhostGroupDivider()
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("预览主屏反馈") },
                    supportingContent = { Text("立即触发一次光环与提示胶囊预览") },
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

                    Text(
                        text = "安全护栏策略",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf("off", "standard", "strict").forEach { mode ->
                            FilterChip(
                                selected = cfg.guardrailPolicy == mode,
                                onClick = { app.configStore.save(cfg.copy(guardrailPolicy = mode)) },
                                label = { Text(mode) },
                                modifier = Modifier.weight(1f)
                            )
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

            // Section 4: 远程配对
            SettingsSectionHeader("远程配对")
            SettingsGroupCard {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(imageVector = Icons.Rounded.Lock, contentDescription = null)
                    },
                    headlineContent = { Text("远程 Hub") },
                    supportingContent = {
                        Text(
                            text = if (cfg.isRemoteConfigured()) "已绑定：${cfg.hubWsUrl}" else "尚未绑定远程 Hub",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    trailingContent = {
                        FilledTonalButton(
                            onClick = {
                                pairingError = null
                                showPairingDialog = true
                            }
                        ) {
                            Text("配对码")
                        }
                    }
                )
                GhostGroupDivider()
                ListItem(
                    modifier = Modifier.clickable { expandAdvancedRemote = !expandAdvancedRemote },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("手动配置 WS URL / Token") },
                    supportingContent = { Text(if (expandAdvancedRemote) "点击收起" else "高级选项") },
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
                        OutlinedTextField(
                            value = hubWsUrl,
                            onValueChange = { hubWsUrl = it },
                            label = { Text("Hub WSS 地址") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = deviceToken,
                            onValueChange = { deviceToken = it },
                            label = { Text("Device Token") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    app.configStore.save(
                                        cfg.copy(
                                            hubWsUrl = hubWsUrl.trim(),
                                            deviceToken = deviceToken.trim()
                                        )
                                    )
                                    scope.launch { snackbarHostState.showSnackbar("已保存远程 Hub 配置") }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("保存")
                            }
                            FilledTonalButton(
                                onClick = {
                                    copyToClipboard(ctx, "adbgw", cfg.toPairingUri())
                                    scope.launch { snackbarHostState.showSnackbar("已复制配对 URI") }
                                }
                            ) {
                                Text("复制 URI")
                            }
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

    if (showPairingDialog) {
        PairingCodeDialog(
            defaultHubHttpUrl = cfg.defaultHubHttpUrl,
            defaultDeviceName = cfg.deviceName,
            defaultWsUrl = cfg.hubWsUrl,
            defaultDeviceToken = cfg.deviceToken,
            busy = pairingBusy,
            errorText = pairingError,
            onDismiss = { if (!pairingBusy) showPairingDialog = false },
            onRedeem = { hubHttpUrl, code, newDeviceName ->
                pairingBusy = true
                pairingError = null
                scope.launch {
                    app.pairingClient.redeemCode(hubHttpUrl, code, newDeviceName)
                        .onSuccess { res ->
                            app.configStore.save(
                                cfg.copy(
                                    hubWsUrl = res.wsUrl,
                                    deviceToken = res.deviceToken,
                                    deviceName = res.deviceName.ifBlank { cfg.deviceName }
                                )
                            )
                            showPairingDialog = false
                            snackbarHostState.showSnackbar("配对成功：${res.deviceName}")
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
                showPairingDialog = false
                scope.launch {
                    snackbarHostState.showSnackbar("已保存远程 Hub 配置")
                }
            }
        )
    }
}
