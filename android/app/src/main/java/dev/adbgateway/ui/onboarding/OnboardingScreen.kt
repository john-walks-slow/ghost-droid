package dev.adbgateway.ui.onboarding

import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.GhostMark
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

    var hasOverlayPermission by remember { mutableStateOf(app.overlayManager.hasOverlayPermission()) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPermission = app.overlayManager.hasOverlayPermission()
                app.shizukuManager.refreshState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var step by remember { mutableIntStateOf(0) }

    val progress by animateFloatAsState(
        targetValue = (step + 1) / 2f,
        label = "onboardingProgress"
    )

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
                    if (targetState > initialState) {
                        (slideInHorizontally { it / 4 } + fadeIn()) togetherWith
                            (slideOutHorizontally { -it / 4 } + fadeOut())
                    } else {
                        (slideInHorizontally { -it / 4 } + fadeIn()) togetherWith
                            (slideOutHorizontally { it / 4 } + fadeOut())
                    }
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
                            onRequestShizuku = { app.shizukuManager.requestPermission() },
                            onRefreshShizuku = { app.shizukuManager.refreshState() },
                            onOpenOverlaySettings = {
                                ctx.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${ctx.packageName}")
                                    )
                                )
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
                text = "GhostDroid 可将本机变成 AI 助手（MCP 客户端）可以连接和操控的 Android 设备。本应用不内置任何 AI — 你需要用自己的 AI 客户端（如 Cursor、Claude Code、Cherry Studio）来连接它。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    SettingsGroupCard {
        NumberedStepRow(
            number = "1",
            text = "在「设置 → 能力开关」选择要开放给 AI 的能力（虚拟屏操控、AppFunctions、传感器等）。"
        )
        GhostGroupDivider()
        NumberedStepRow(
            number = "2",
            text = "在主页选择「局域网直连（同 Wi-Fi 免服务器）」或「远程中转（通过自建中转服务 Hub 跨网连接与多设备聚合）」。"
        )
        GhostGroupDivider()
        NumberedStepRow(
            number = "3",
            text = "复制连接配置到你的 AI 客户端即可开始。"
        )
    }
}

@Composable
private fun NumberedStepRow(number: String, text: String) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = {
            Surface(
                modifier = Modifier.size(28.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = number,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        },
        headlineContent = {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    )
}

@Composable
private fun StepPermissions(
    shizukuState: ShizukuState,
    hasOverlayPermission: Boolean,
    onRequestShizuku: () -> Unit,
    onRefreshShizuku: () -> Unit,
    onOpenOverlaySettings: () -> Unit
) {
    val shizukuGranted = shizukuState == ShizukuState.CONNECTED
    val shizukuStatusText = when (shizukuState) {
        ShizukuState.CONNECTED -> "已授权"
        ShizukuState.BINDING -> "连接中"
        ShizukuState.PERMISSION_REQUIRED -> "未连接"
        ShizukuState.NOT_RUNNING -> "未安装"
    }

    Text(
        text = "准备权限",
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
    Text(
        text = "你可以现在授权，也可以先进入主页稍后再设置。",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp)
    )

    SettingsGroupCard {
        // Row 1: Shizuku (Core required)
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = {
                Icon(
                    imageVector = if (shizukuGranted) Icons.Rounded.Check else Icons.Rounded.Build,
                    contentDescription = null,
                    tint = if (shizukuGranted) {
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
                    Text("Shizuku（核心必需）")
                    Text(
                        text = shizukuStatusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (shizukuGranted) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            },
            supportingContent = {
                Text("免 Root 操控离屏虚拟屏与系统能力")
            },
            trailingContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (!shizukuGranted) {
                        FilledTonalButton(onClick = onRequestShizuku) {
                            Text("授权")
                        }
                    }
                    TextButton(onClick = onRefreshShizuku) {
                        Text("刷新")
                    }
                }
            }
        )

        GhostGroupDivider()

        // Row 2: Overlay permission (Optional)
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = {
                Icon(
                    imageVector = if (hasOverlayPermission) Icons.Rounded.Check else Icons.Rounded.Info,
                    contentDescription = null,
                    tint = if (hasOverlayPermission) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            },
            headlineContent = { Text("悬浮窗权限（可选）") },
            supportingContent = {
                Text("AI 操控主屏时在四周显示彩条光环与顶部提示，不开启也可正常使用")
            },
            trailingContent = {
                if (hasOverlayPermission) {
                    Text(
                        text = "已开启",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                } else {
                    FilledTonalButton(onClick = onOpenOverlaySettings) {
                        Text("去开启")
                    }
                }
            }
        )
    }
}
