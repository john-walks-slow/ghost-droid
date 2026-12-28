package dev.adbgateway.ui.onboarding

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.screens.PermissionChecker
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.GhostMark
import dev.adbgateway.ui.theme.GhostMotion
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.SettingsGroupCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(
    snackbarHostState: SnackbarHostState,
    onCompleted: () -> Unit
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val app = AdbGatewayApp.instance

    val cfg by app.configStore.config.collectAsState()
    val shizukuState by app.shizukuManager.state.collectAsState()

    var refreshTick by remember { mutableIntStateOf(0) }

    val calendarPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshTick++
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                app.shizukuManager.refreshState()
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasOverlayPermission = remember(refreshTick) { app.overlayManager.hasOverlayPermission() }
    val hasNotifAccess = remember(refreshTick) { PermissionChecker.isNotificationAccessGranted(ctx) }
    val hasCalendarPerm = remember(refreshTick) {
        PermissionChecker.isRuntimeGranted(ctx, Manifest.permission.READ_CALENDAR) &&
            PermissionChecker.isRuntimeGranted(ctx, Manifest.permission.WRITE_CALENDAR)
    }
    val hasBatteryIgnored = remember(refreshTick) { PermissionChecker.isBatteryOptimizationIgnored(ctx) }

    var step by remember { mutableIntStateOf(0) }

    val progress by animateFloatAsState(
        targetValue = (step + 1) / 2f,
        animationSpec = GhostMotion.defaultSpatial(),
        label = "onboardingProgress"
    )
    val sharedAxisDistancePx = with(LocalDensity.current) { 30.dp.roundToPx() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (step > 0) {
                        IconButton(onClick = { step -= 1 }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "上一步"
                            )
                        }
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GhostMark(size = 28.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(text = "GhostDroid")
                    }
                },
                actions = {
                    TextButton(onClick = {
                        app.configStore.save(cfg.copy(onboardingCompleted = true))
                        onCompleted()
                    }) {
                        Text("跳过")
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp)
                ) {
                    if (step == 0) {
                        Button(
                            onClick = { step = 1 },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                        ) {
                            Text("下一步")
                        }
                    } else {
                        Button(
                            onClick = {
                                app.configStore.save(cfg.copy(onboardingCompleted = true))
                                onCompleted()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                        ) {
                            Text("开始使用")
                        }
                    }
                }
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
        ) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
            )
            Text(
                text = if (step == 0) "步骤 1 / 2 · 了解 GhostDroid" else "步骤 2 / 2 · 准备权限",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )

            AnimatedContent(
                targetState = step,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                transitionSpec = {
                    GhostMotion.sharedAxisX(
                        forward = targetState > initialState,
                        slideDistancePx = sharedAxisDistancePx
                    )
                },
                label = "onboardingStep"
            ) { currentStep ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (currentStep == 0) {
                        StepWelcome()
                    } else {
                        StepPermissions(
                            shizukuState = shizukuState,
                            hasOverlayPermission = hasOverlayPermission,
                            hasNotifAccess = hasNotifAccess,
                            hasCalendarPerm = hasCalendarPerm,
                            hasBatteryIgnored = hasBatteryIgnored,
                            onActionShizuku = {
                                when (shizukuState) {
                                    ShizukuState.NOT_RUNNING -> PermissionChecker.openShizukuApp(ctx)
                                    ShizukuState.PERMISSION_REQUIRED -> app.shizukuManager.requestPermission()
                                    else -> app.shizukuManager.refreshState()
                                }
                            },
                            onOpenOverlaySettings = {
                                runCatching {
                                    ctx.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${ctx.packageName}")
                                        )
                                    )
                                }
                            },
                            onOpenNotifSettings = {
                                runCatching {
                                    ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                }
                            },
                            onRequestCalendar = {
                                calendarPermLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.READ_CALENDAR,
                                        Manifest.permission.WRITE_CALENDAR
                                    )
                                )
                            },
                            onRequestBattery = {
                                runCatching {
                                    ctx.startActivity(
                                        Intent(
                                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                            Uri.parse("package:${ctx.packageName}")
                                        )
                                    )
                                }
                            }
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun StepWelcome() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = GhostShapes.HeroCard,
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            GhostMark(size = 48.dp)
            Text(
                text = "欢迎使用 GhostDroid",
                style = MaterialTheme.typography.headlineSmall
            )
            Text(
                text = "GhostDroid 让你的 AI 客户端通过 MCP 或 REST API 安全地连接并操控这台 Android 设备。本应用不内置 AI 模型，需搭配 Cursor、Claude Code 等客户端使用。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StepPermissions(
    shizukuState: ShizukuState,
    hasOverlayPermission: Boolean,
    hasNotifAccess: Boolean,
    hasCalendarPerm: Boolean,
    hasBatteryIgnored: Boolean,
    onActionShizuku: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenNotifSettings: () -> Unit,
    onRequestCalendar: () -> Unit,
    onRequestBattery: () -> Unit
) {
    val shizukuGranted = shizukuState == ShizukuState.CONNECTED
    val shizukuStatusText = when (shizukuState) {
        ShizukuState.CONNECTED -> "已授权"
        ShizukuState.BINDING -> "连接中"
        ShizukuState.PERMISSION_REQUIRED -> "未授权"
        ShizukuState.NOT_RUNNING -> "未运行"
    }

    Text(
        text = "准备默认权限",
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
    Text(
        text = "默认开启屏幕操控、Shell、AppFunctions、通知、剪贴板、文件传输、日历与闹钟能力，建议先完成以下授权。",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp)
    )

    SettingsGroupCard {
        OnboardingPermRow(
            title = "Shizuku",
            status = shizukuStatusText,
            description = "屏幕操控、Shell、剪贴板与文件传输必需",
            granted = shizukuGranted,
            actionLabel = if (shizukuState == ShizukuState.NOT_RUNNING) "打开" else "授权",
            isCore = true,
            onAction = onActionShizuku
        )
        GhostGroupDivider()
        OnboardingPermRow(
            title = "悬浮窗",
            status = if (hasOverlayPermission) "已授权" else "未授权",
            description = "操控屏幕时显示边缘光环与操作提示",
            granted = hasOverlayPermission,
            actionLabel = "前往",
            onAction = onOpenOverlaySettings
        )
        GhostGroupDivider()
        OnboardingPermRow(
            title = "通知使用权",
            status = if (hasNotifAccess) "已授权" else "未授权",
            description = "用于读取、回复与清除系统通知",
            granted = hasNotifAccess,
            actionLabel = "前往",
            onAction = onOpenNotifSettings
        )
        GhostGroupDivider()
        OnboardingPermRow(
            title = "日历",
            status = if (hasCalendarPerm) "已授权" else "未授权",
            description = "用于读取与创建本地日程",
            granted = hasCalendarPerm,
            actionLabel = "授权",
            onAction = onRequestCalendar
        )
        GhostGroupDivider()
        OnboardingPermRow(
            title = "忽略电池优化",
            status = if (hasBatteryIgnored) "已允许" else "未设置",
            description = "避免系统在后台中断连接服务",
            granted = hasBatteryIgnored,
            actionLabel = "设置",
            onAction = onRequestBattery
        )
    }
}

@Composable
private fun OnboardingPermRow(
    title: String,
    status: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    isCore: Boolean = false,
    onAction: () -> Unit
) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = {
            Icon(
                imageVector = when {
                    granted -> Icons.Rounded.Check
                    isCore -> Icons.Rounded.Build
                    else -> Icons.Rounded.Info
                },
                contentDescription = null,
                tint = if (granted) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        },
        headlineContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(title)
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (granted) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        },
        supportingContent = { Text(description) },
        trailingContent = {
            if (!granted) {
                FilledTonalButton(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        }
    )
}
