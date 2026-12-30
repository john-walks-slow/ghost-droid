package dev.adbgateway.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import dev.adbgateway.ui.theme.GhostMotion
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.BuildConfig
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.SettingsGroupCard
import dev.adbgateway.ui.theme.SettingsSectionHeader
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    snackbarHostState: SnackbarHostState,
    onOpenPermissions: () -> Unit,
    onOpenCapabilities: () -> Unit,
    onOpenAppFunctions: () -> Unit,
    onReopenOnboarding: () -> Unit
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val app = AdbGatewayApp.instance
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    val cfg by app.configStore.config.collectAsState()
    val shizukuState by app.shizukuManager.state.collectAsState()
    val logs by app.auditLog.entries.collectAsState()

    var refreshTick by remember { mutableIntStateOf(0) }
    var showDeviceDialog by remember { mutableStateOf(false) }
    var expandLogs by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val missingCount = remember(refreshTick, cfg, shizukuState) {
        PermissionChecker.missingActivePermissions(ctx, cfg, shizukuState).size
    }
    val enabledCaps = cfg.capabilities.enabledCount()
    val totalCaps = CapabilityId.entries.size

    if (showDeviceDialog) {
        var nameInput by remember(cfg.deviceName) { mutableStateOf(cfg.deviceName) }
        AlertDialog(
            onDismissRequest = { showDeviceDialog = false },
            title = { Text("设备名称") },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        app.configStore.save(cfg.copy(deviceName = nameInput.trim().ifBlank { cfg.deviceName }))
                        showDeviceDialog = false
                        scope.launch { snackbarHostState.showSnackbar("已保存") }
                    }
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeviceDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "设置",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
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
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsSectionHeader("权限与能力")
            SettingsGroupCard {
                ListItem(
                    modifier = Modifier.clickable(onClick = onOpenPermissions),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("权限") },
                    supportingContent = {
                        Text(if (missingCount == 0) "已就绪" else "$missingCount 项未授权")
                    },
                    trailingContent = {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                    }
                )
                GhostGroupDivider()
                ListItem(
                    modifier = Modifier.clickable(onClick = onOpenCapabilities),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("能力") },
                    supportingContent = { Text("已开放 $enabledCaps / $totalCaps 项") },
                    trailingContent = {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                    }
                )
                GhostGroupDivider()
                ListItem(
                    modifier = Modifier.clickable(onClick = onOpenAppFunctions),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("AppFunctions") },
                    supportingContent = { Text("发现并调试第三方应用原生能力") },
                    trailingContent = {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                    }
                )
            }

            SettingsSectionHeader("设备与启动")
            SettingsGroupCard {
                ListItem(
                    modifier = Modifier.clickable { showDeviceDialog = true },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("设备名称") },
                    supportingContent = { Text(cfg.deviceName) },
                    trailingContent = {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                    }
                )
                GhostGroupDivider()
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("开机自启") },
                    trailingContent = {
                        Switch(
                            checked = cfg.autoStartOnBoot,
                            onCheckedChange = { app.configStore.save(cfg.copy(autoStartOnBoot = it)) }
                        )
                    }
                )
                GhostGroupDivider()
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("操控屏幕时显示光环") },
                    supportingContent = { Text("在主屏执行操作时显示边缘提示光环") },
                    trailingContent = {
                        Switch(
                            checked = cfg.overlayHaloEnabled,
                            onCheckedChange = { want ->
                                app.configStore.save(cfg.copy(overlayHaloEnabled = want))
                                if (want && !app.overlayManager.hasOverlayPermission()) {
                                    runCatching {
                                        ctx.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${ctx.packageName}")
                                            )
                                        )
                                    }
                                }
                            }
                        )
                    }
                )
                GhostGroupDivider()
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("操作时显示 Toast") },
                    supportingContent = { Text("执行操作时在顶部弹出简短提示") },
                    trailingContent = {
                        Switch(
                            checked = cfg.actionFeedbackEnabled,
                            onCheckedChange = { want ->
                                app.configStore.save(cfg.copy(actionFeedbackEnabled = want))
                                if (want && !app.overlayManager.hasOverlayPermission()) {
                                    runCatching {
                                        ctx.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${ctx.packageName}")
                                            )
                                        )
                                    }
                                }
                            }
                        )
                    }
                )
                GhostGroupDivider()
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("虚拟屏操作时显示画中画浮窗") },
                    supportingContent = { Text("AI 操作虚拟屏时自动弹出小窗预览，点击即可进入接管") },
                    trailingContent = {
                        Switch(
                            checked = cfg.virtualDisplayPipEnabled,
                            onCheckedChange = { want ->
                                app.configStore.save(cfg.copy(virtualDisplayPipEnabled = want))
                                if (!want) {
                                    app.virtualDisplayPipManager.dismiss(detachSurface = true)
                                } else if (!app.overlayManager.hasOverlayPermission()) {
                                    runCatching {
                                        ctx.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${ctx.packageName}")
                                            )
                                        )
                                    }
                                }
                            }
                        )
                    }
                )
            }

            SettingsSectionHeader("日志与关于")
            SettingsGroupCard {
                val logChevronRotation by animateFloatAsState(
                    targetValue = if (expandLogs) 180f else 0f,
                    animationSpec = GhostMotion.fastSpatial(),
                    label = "logChevronRotation"
                )
                ListItem(
                    modifier = Modifier.clickable { expandLogs = !expandLogs },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("运行日志") },
                    supportingContent = { Text("${logs.size} 条") },
                    trailingContent = {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = if (expandLogs) "收起" else "展开",
                            modifier = Modifier.rotate(logChevronRotation)
                        )
                    }
                )
                AnimatedVisibility(visible = expandLogs, enter = GhostMotion.expandEnter(), exit = GhostMotion.collapseExit()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (logs.isEmpty()) {
                            Text(
                                text = "暂无日志",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = { app.auditLog.clear() }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("清空日志")
                                }
                            }
                            logs.take(40).forEach { entry ->
                                Text(
                                    text = "${entry.timestamp} [${entry.tag}] ${entry.message}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = if (entry.isError) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                GhostGroupDivider()
                ListItem(
                    modifier = Modifier.clickable(onClick = onReopenOnboarding),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("欢迎引导") },
                    supportingContent = { Text("v${BuildConfig.VERSION_NAME}") },
                    trailingContent = {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                    }
                )
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
