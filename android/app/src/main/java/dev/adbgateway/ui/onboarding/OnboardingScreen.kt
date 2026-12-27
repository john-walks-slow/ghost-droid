package dev.adbgateway.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.GhostMark
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.SettingsGroupCard
import dev.adbgateway.ui.theme.formatPairingCode
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(
    snackbarHostState: SnackbarHostState,
    onCompleted: () -> Unit
) {
    val ctx = LocalContext.current
    val app = AdbGatewayApp.instance
    val scope = rememberCoroutineScope()

    val cfg by app.configStore.config.collectAsState()
    val shizukuState by app.shizukuManager.state.collectAsState()

    var step by remember { mutableIntStateOf(0) }
    var selectedMode by remember { mutableStateOf(if (cfg.isRemoteConfigured()) "remote" else "lan") }
    var hubHttpUrl by remember(cfg.defaultHubHttpUrl) { mutableStateOf(cfg.defaultHubHttpUrl) }
    var pairingCode by remember { mutableStateOf("") }
    var legacyUriText by remember { mutableStateOf("") }
    var showLegacyInput by remember { mutableStateOf(false) }
    var pairingBusy by remember { mutableStateOf(false) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var deviceName by remember(cfg.deviceName) { mutableStateOf(cfg.deviceName) }

    val progress by animateFloatAsState(
        targetValue = (step + 1) / 3f,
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
                        Text(text = "GhostDroid 设置向导")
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
                    if (step < 2) {
                        Button(
                            onClick = {
                                if (step == 1 && selectedMode == "lan" && !cfg.lanEnabled) {
                                    app.configStore.save(cfg.copy(lanEnabled = true))
                                }
                                step += 1
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                        ) {
                            Text(
                                text = if (step == 0 && shizukuState != ShizukuState.CONNECTED) {
                                    "稍后授权，继续"
                                } else {
                                    "下一步"
                                }
                            )
                        }
                    } else {
                        Button(
                            onClick = {
                                val updated = cfg.copy(
                                    deviceName = deviceName.trim().ifBlank { cfg.deviceName },
                                    lanEnabled = if (selectedMode == "lan") true else cfg.lanEnabled,
                                    onboardingCompleted = true
                                )
                                app.configStore.save(updated)
                                if (updated.isConfigured()) {
                                    GatewayForegroundService.start(ctx)
                                }
                                onCompleted()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("启动 GhostDroid")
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
                text = when (step) {
                    0 -> "步骤 1 / 3 · 授权 Shizuku"
                    1 -> "步骤 2 / 3 · 选择连接方式"
                    else -> "步骤 3 / 3 · 设备命名与启动"
                },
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
                    when (currentStep) {
                        0 -> StepShizuku(
                            state = shizukuState,
                            onRequest = { app.shizukuManager.requestPermission() },
                            onRefresh = { app.shizukuManager.refreshState() }
                        )

                        1 -> StepConnection(
                            selectedMode = selectedMode,
                            onSelectMode = {
                                selectedMode = it
                                pairingError = null
                            },
                            lanEnabled = cfg.lanEnabled,
                            isRemoteConfigured = cfg.isRemoteConfigured(),
                            remoteHost = cfg.hubWsUrl,
                            hubHttpUrl = hubHttpUrl,
                            onHubHttpUrlChange = { hubHttpUrl = it },
                            pairingCode = pairingCode,
                            onPairingCodeChange = { pairingCode = formatPairingCode(it) },
                            pairingBusy = pairingBusy,
                            pairingError = pairingError,
                            showLegacyInput = showLegacyInput,
                            onToggleLegacy = { showLegacyInput = !showLegacyInput },
                            legacyUriText = legacyUriText,
                            onLegacyUriChange = { legacyUriText = it },
                            onEnableLan = {
                                app.configStore.save(cfg.copy(lanEnabled = true))
                                scope.launch { snackbarHostState.showSnackbar("已开启局域网直连 MCP 服务") }
                            },
                            onRedeem = {
                                val cleanCode = pairingCode.replace("-", "").trim()
                                if (cleanCode.length != 6 || hubHttpUrl.isBlank()) {
                                    pairingError = "请输入完整的 6 位配对码与 Hub 地址"
                                    return@StepConnection
                                }
                                pairingBusy = true
                                pairingError = null
                                scope.launch {
                                    app.pairingClient.redeemCode(hubHttpUrl.trim(), cleanCode, deviceName.trim())
                                        .onSuccess { res ->
                                            app.configStore.save(
                                                cfg.copy(
                                                    hubWsUrl = res.wsUrl,
                                                    deviceToken = res.deviceToken,
                                                    deviceName = res.deviceName.ifBlank { deviceName.trim() }
                                                )
                                            )
                                            deviceName = res.deviceName.ifBlank { deviceName }
                                            pairingCode = ""
                                            snackbarHostState.showSnackbar("配对成功：${res.deviceName}")
                                        }
                                        .onFailure { err ->
                                            pairingError = err.message ?: "配对失败，请检查配对码与网络"
                                        }
                                    pairingBusy = false
                                }
                            },
                            onImportLegacy = {
                                app.configStore.importFromPairingText(legacyUriText.trim())
                                    .onSuccess { imported ->
                                        deviceName = imported.deviceName
                                        legacyUriText = ""
                                        showLegacyInput = false
                                        scope.launch {
                                            snackbarHostState.showSnackbar("已导入配置：${imported.deviceName}")
                                        }
                                    }
                                    .onFailure { err ->
                                        pairingError = err.message ?: "无法解析配对 URI"
                                    }
                            }
                        )

                        else -> StepConfirmStart(
                            deviceName = deviceName,
                            onDeviceNameChange = { deviceName = it },
                            onResetDeviceName = {
                                app.configStore.resetDefaultDeviceName()
                                deviceName = app.configStore.config.value.deviceName
                            },
                            shizukuOk = shizukuState == ShizukuState.CONNECTED,
                            lanEnabled = cfg.lanEnabled || selectedMode == "lan",
                            remoteConfigured = cfg.isRemoteConfigured()
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun StepShizuku(
    state: ShizukuState,
    onRequest: () -> Unit,
    onRefresh: () -> Unit
) {
    val isReady = state == ShizukuState.CONNECTED
    val statusText = when (state) {
        ShizukuState.CONNECTED -> "Shizuku 已就绪 (UID 2000)"
        ShizukuState.BINDING -> "正在绑定 UserService..."
        ShizukuState.PERMISSION_REQUIRED -> "等待授权 Shizuku 访问权限"
        ShizukuState.NOT_RUNNING -> "未检测到 Shizuku 服务运行"
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = GhostShapes.HeroCard,
        color = if (isReady) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AssistChip(
                onClick = onRefresh,
                leadingIcon = {
                    Icon(
                        imageVector = if (isReady) Icons.Rounded.Check else Icons.Rounded.Build,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = { Text(statusText) }
            )
            Text(
                text = "授予 Shizuku 权限",
                style = MaterialTheme.typography.headlineSmall
            )
            Text(
                text = "GhostDroid 通过 Shizuku 以 Shell (UID 2000) 身份运行，无需 Root 即可创建虚拟屏、注入触控和提供零拷贝预览。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onRequest,
                    enabled = !isReady,
                    modifier = Modifier.weight(1f)
                ) {
                    if (isReady) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("已授权")
                    } else {
                        Text("请求授权")
                    }
                }
                FilledTonalButton(onClick = onRefresh) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("刷新")
                }
            }
        }
    }

    SettingsGroupCard {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            headlineContent = { Text("授权步骤") },
            supportingContent = {
                Text(
                    "1. 打开 Shizuku App 并通过无线调试启动服务。\n" +
                        "2. 返回 GhostDroid 点击「请求授权」并允许永久授权。\n" +
                        "3. 授权完成后即可解锁虚拟屏与 AI 控制能力。"
                )
            }
        )
    }
}

@Composable
private fun StepConnection(
    selectedMode: String,
    onSelectMode: (String) -> Unit,
    lanEnabled: Boolean,
    isRemoteConfigured: Boolean,
    remoteHost: String,
    hubHttpUrl: String,
    onHubHttpUrlChange: (String) -> Unit,
    pairingCode: String,
    onPairingCodeChange: (String) -> Unit,
    pairingBusy: Boolean,
    pairingError: String?,
    showLegacyInput: Boolean,
    onToggleLegacy: () -> Unit,
    legacyUriText: String,
    onLegacyUriChange: (String) -> Unit,
    onEnableLan: () -> Unit,
    onRedeem: () -> Unit,
    onImportLegacy: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = "选择连接方式",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Text(
            text = "可随时在设置中同时开启局域网直连与远程 Hub，互不冲突。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        // Option A: LAN Direct
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onSelectMode("lan") },
            shape = GhostShapes.GroupCard,
            color = if (selectedMode == "lan") {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(imageVector = Icons.Rounded.Build, contentDescription = null)
                    },
                    headlineContent = { Text("局域网直连（推荐）") },
                    supportingContent = {
                        Text("在本机启动 HTTP /mcp 服务，同一 Wi-Fi 下的 AI 客户端可直接连接。")
                    },
                    trailingContent = {
                        if (lanEnabled) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "已启用",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                )
                if (selectedMode == "lan") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (lanEnabled) "已就绪，启动后将暴露 :8765/mcp" else "开启后无需电脑中继",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        if (!lanEnabled) {
                            FilledTonalButton(onClick = onEnableLan) {
                                Text("开启")
                            }
                        }
                    }
                }
            }
        }

        // Option B: Remote Hub Pairing
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onSelectMode("remote") },
            shape = GhostShapes.GroupCard,
            color = if (selectedMode == "remote") {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(imageVector = Icons.Rounded.Lock, contentDescription = null)
                    },
                    headlineContent = { Text("远程 Hub 配对") },
                    supportingContent = {
                        Text("通过反向 WSS 加密隧道连接自托管 Hub，跨网络访问设备。")
                    },
                    trailingContent = {
                        if (isRemoteConfigured) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "已配对",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                )
                if (selectedMode == "remote") {
                    if (isRemoteConfigured) {
                        Text(
                            text = "当前已绑定：$remoteHost",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                    OutlinedTextField(
                        value = pairingCode,
                        onValueChange = onPairingCodeChange,
                        label = { Text("6 位配对码") },
                        placeholder = { Text("GH7-K2P") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 2.sp
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = hubHttpUrl,
                        onValueChange = onHubHttpUrlChange,
                        label = { Text("Hub HTTP 地址") },
                        placeholder = { Text("https://hub.example.com") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!pairingError.isNullOrBlank()) {
                        Text(
                            text = pairingError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onRedeem,
                            enabled = !pairingBusy && pairingCode.replace("-", "").length == 6 && hubHttpUrl.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (pairingBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Text("兑换配对码")
                        }
                        TextButton(onClick = onToggleLegacy) {
                            Text(if (showLegacyInput) "收起 URI" else "旧版 URI")
                        }
                    }
                    if (showLegacyInput) {
                        OutlinedTextField(
                            value = legacyUriText,
                            onValueChange = onLegacyUriChange,
                            label = { Text("粘贴 adbgw://pair?...") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        FilledTonalButton(
                            onClick = onImportLegacy,
                            enabled = legacyUriText.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("导入配对 URI")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepConfirmStart(
    deviceName: String,
    onDeviceNameChange: (String) -> Unit,
    onResetDeviceName: () -> Unit,
    shizukuOk: Boolean,
    lanEnabled: Boolean,
    remoteConfigured: Boolean
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = GhostShapes.HeroCard,
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "确认设备名并启动",
                style = MaterialTheme.typography.headlineSmall
            )
            Text(
                text = "这是 AI 客户端在工具列表中看到的设备标识。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = deviceName,
                onValueChange = onDeviceNameChange,
                label = { Text("设备标识名称") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onResetDeviceName) {
                    Text("重置为系统设备名")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AssistChip(
                    onClick = {},
                    label = { Text(if (shizukuOk) "Shizuku 就绪" else "Shizuku 待授权") }
                )
                AssistChip(
                    onClick = {},
                    label = { Text(if (lanEnabled) "LAN 已开" else "LAN 关") }
                )
                if (remoteConfigured) {
                    AssistChip(
                        onClick = {},
                        label = { Text("Hub 已配对") }
                    )
                }
            }
        }
    }

    SettingsGroupCard {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text("准备就绪") },
            supportingContent = {
                Text("点击下方「启动 GhostDroid」将开启前台服务并进入总览页面。随时可在「虚拟屏」页签预览或接管操作。")
            }
        )
        GhostGroupDivider()
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text("按需开启更多能力") },
            supportingContent = {
                Text("启动后可在「设置 · 能力开关」中单独控制 Shell、文件、定位等权限。")
            }
        )
    }
}
