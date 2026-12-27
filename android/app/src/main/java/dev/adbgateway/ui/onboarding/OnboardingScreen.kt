package dev.adbgateway.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.CloudIcon
import dev.adbgateway.ui.theme.GhostColors
import dev.adbgateway.ui.theme.GhostHeroCard
import dev.adbgateway.ui.theme.GhostLogoBadge
import dev.adbgateway.ui.theme.GhostSectionCard
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.GhostStatusPill
import dev.adbgateway.ui.theme.LanIcon
import dev.adbgateway.ui.theme.formatPairingCode
import dev.adbgateway.ui.theme.ghostTextFieldColors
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

    Scaffold(
        containerColor = GhostColors.SurfaceBase,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = GhostColors.SurfaceBase),
                navigationIcon = {
                    if (step > 0) {
                        IconButton(onClick = { step -= 1 }) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowBack,
                                contentDescription = "上一步",
                                tint = GhostColors.TextPrimary
                            )
                        }
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GhostLogoBadge(size = 28.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "GhostDroid 初始化",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = GhostColors.TextPrimary
                        )
                    }
                },
                actions = {
                    TextButton(onClick = {
                        app.configStore.save(cfg.copy(onboardingCompleted = true))
                        onCompleted()
                    }) {
                        Text("跳过", color = GhostColors.TextSecondary, fontSize = 13.sp)
                    }
                }
            )
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .padding(horizontal = 20.dp)
        ) {
            // Expressive animated step pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf("Shizuku", "连接方式", "启动").forEachIndexed { idx, label ->
                    val active = idx == step
                    val done = idx < step
                    val barColor by animateColorAsState(
                        targetValue = when {
                            done -> GhostColors.Tertiary
                            active -> GhostColors.Primary
                            else -> GhostColors.SurfaceContainerHigh
                        },
                        label = "stepColor"
                    )
                    val barHeight by animateDpAsState(
                        targetValue = if (active) 6.dp else 4.dp,
                        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                        label = "stepHeight"
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(barHeight)
                                .clip(GhostShapes.Pill)
                                .background(barColor)
                        )
                        Text(
                            text = "${idx + 1}. $label",
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) GhostColors.TextPrimary else GhostColors.TextMuted
                        )
                    }
                }
            }

            AnimatedContent(
                targetState = step,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    if (targetState > initialState) {
                        (slideInHorizontally { it / 3 } + fadeIn()) togetherWith
                            (slideOutHorizontally { -it / 3 } + fadeOut())
                    } else {
                        (slideInHorizontally { -it / 3 } + fadeIn()) togetherWith
                            (slideOutHorizontally { it / 3 } + fadeOut())
                    }
                },
                label = "onboardingStep"
            ) { currentStep ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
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

            // Bottom primary action pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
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
                            .height(54.dp),
                        shape = GhostShapes.Pill,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = GhostColors.Primary,
                            contentColor = GhostColors.OnPrimary
                        )
                    ) {
                        Text(
                            text = if (step == 0 && shizukuState != ShizukuState.CONNECTED) "稍后授权，继续" else "下一步",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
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
                            .height(54.dp),
                        shape = GhostShapes.Pill,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = GhostColors.Primary,
                            contentColor = GhostColors.OnPrimary
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "启动 GhostDroid",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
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
    val accent = when (state) {
        ShizukuState.CONNECTED -> GhostColors.Tertiary
        ShizukuState.BINDING -> GhostColors.Primary
        ShizukuState.PERMISSION_REQUIRED -> GhostColors.Amber
        ShizukuState.NOT_RUNNING -> GhostColors.Error
    }
    val statusText = when (state) {
        ShizukuState.CONNECTED -> "Shizuku 已就绪 (UID 2000)"
        ShizukuState.BINDING -> "正在绑定 UserService..."
        ShizukuState.PERMISSION_REQUIRED -> "等待授权 Shizuku 访问权限"
        ShizukuState.NOT_RUNNING -> "未检测到 Shizuku 服务运行"
    }

    GhostHeroCard(accentColor = accent) {
        GhostStatusPill(
            label = statusText,
            color = accent,
            active = isReady || state == ShizukuState.BINDING
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = "授予 Shizuku 权限",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = GhostColors.TextPrimary
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "GhostDroid 通过 Shizuku 以 Shell (UID 2000) 身份运行，无需 Root 即可创建虚拟屏、注入触控和提供零拷贝 30fps 预览。",
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = GhostColors.TextSecondary
        )
        Spacer(Modifier.height(18.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onRequest,
                enabled = !isReady,
                shape = GhostShapes.Pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isReady) GhostColors.Tertiary.copy(alpha = 0.2f) else GhostColors.Primary,
                    contentColor = if (isReady) GhostColors.Tertiary else GhostColors.OnPrimary
                ),
                modifier = Modifier.weight(1f)
            ) {
                if (isReady) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("已授权", fontWeight = FontWeight.Bold)
                } else {
                    Text("请求授权", fontWeight = FontWeight.Bold)
                }
            }
            OutlinedButton(
                onClick = onRefresh,
                shape = GhostShapes.Pill,
                border = BorderStroke(1.dp, GhostColors.SurfaceStroke)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "刷新", modifier = Modifier.size(18.dp), tint = GhostColors.TextPrimary)
                Spacer(Modifier.width(4.dp))
                Text("刷新状态", color = GhostColors.TextPrimary)
            }
        }
    }

    GhostSectionCard {
        Text("快速提示", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = GhostColors.Primary)
        Text(
            text = "1. 打开系统 Shizuku App 并通过无线调试启动服务。\n2. 返回 GhostDroid 点击「请求授权」并允许永久授权。\n3. 授权完成后将自动解锁虚拟屏与 AI 控制能力。",
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = GhostColors.TextSecondary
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
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = GhostColors.TextPrimary
        )
        Text(
            text = "可随时在设置中同时开启局域网直连与远程 Hub，互不冲突。",
            fontSize = 13.sp,
            color = GhostColors.TextSecondary
        )

        // Option A: LAN Direct
        ModeSelectableCard(
            selected = selectedMode == "lan",
            accent = GhostColors.Tertiary,
            title = "局域网直连（零电脑依赖）",
            subtitle = "在手机本机启动 HTTP /mcp 服务，同一 Wi-Fi 下的 AI 客户端可直接连接。",
            badge = if (lanEnabled) "已启用" else "推荐",
            icon = { LanIcon(color = if (selectedMode == "lan") GhostColors.Tertiary else GhostColors.TextSecondary) },
            onClick = { onSelectMode("lan") }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (lanEnabled) "已就绪，启动后将暴露 :8765/mcp" else "点击一键开启本机 /mcp 服务",
                    fontSize = 12.sp,
                    color = if (lanEnabled) GhostColors.Tertiary else GhostColors.TextSecondary
                )
                if (!lanEnabled) {
                    Button(
                        onClick = onEnableLan,
                        shape = GhostShapes.Pill,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = GhostColors.Tertiary,
                            contentColor = Color(0xFF032319)
                        )
                    ) {
                        Text("开启", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
        }

        // Option B: Remote Hub Pairing
        ModeSelectableCard(
            selected = selectedMode == "remote",
            accent = GhostColors.Secondary,
            title = "远程云端 / 自托管配对",
            subtitle = "通过反向 WSS 加密隧道连接自托管 Hub，跨网络随时控制设备。",
            badge = if (isRemoteConfigured) "已配对" else "远程",
            icon = { CloudIcon(color = if (selectedMode == "remote") GhostColors.Secondary else GhostColors.TextSecondary) },
            onClick = { onSelectMode("remote") }
        ) {
            if (isRemoteConfigured) {
                Text(
                    text = "当前已绑定：$remoteHost",
                    fontSize = 12.sp,
                    color = GhostColors.Tertiary,
                    fontFamily = FontFamily.Monospace
                )
            }
            OutlinedTextField(
                value = pairingCode,
                onValueChange = onPairingCodeChange,
                label = { Text("6 位配对码") },
                placeholder = { Text("GH7-K2P") },
                singleLine = true,
                shape = GhostShapes.Input,
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    letterSpacing = 3.sp,
                    color = GhostColors.Primary
                ),
                colors = ghostTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = hubHttpUrl,
                onValueChange = onHubHttpUrlChange,
                label = { Text("Hub HTTP 地址") },
                placeholder = { Text("https://hub.example.com") },
                singleLine = true,
                shape = GhostShapes.Input,
                colors = ghostTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            if (!pairingError.isNullOrBlank()) {
                Text(pairingError, fontSize = 12.sp, color = GhostColors.Error)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onRedeem,
                    enabled = !pairingBusy && pairingCode.replace("-", "").length == 6 && hubHttpUrl.isNotBlank(),
                    shape = GhostShapes.Pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GhostColors.Secondary,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    if (pairingBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("兑换配对码", fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = onToggleLegacy) {
                    Text(
                        text = if (showLegacyInput) "收起 URI" else "旧版 URI",
                        fontSize = 12.sp,
                        color = GhostColors.TextSecondary
                    )
                }
            }
            if (showLegacyInput) {
                OutlinedTextField(
                    value = legacyUriText,
                    onValueChange = onLegacyUriChange,
                    label = { Text("粘贴 adbgw://pair?...") },
                    singleLine = true,
                    shape = GhostShapes.Input,
                    colors = ghostTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = onImportLegacy,
                    enabled = legacyUriText.isNotBlank(),
                    shape = GhostShapes.Pill,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("导入配对 URI", color = GhostColors.Primary)
                }
            }
        }
    }
}

@Composable
private fun ModeSelectableCard(
    selected: Boolean,
    accent: Color,
    title: String,
    subtitle: String,
    badge: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    expandedContent: @Composable () -> Unit
) {
    val borderColor by animateColorAsState(
        targetValue = if (selected) accent else GhostColors.SurfaceStroke,
        label = "modeBorder"
    )
    val bgColor by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.08f) else GhostColors.SurfaceContainer,
        label = "modeBg"
    )
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = GhostShapes.SectionCard,
        color = bgColor,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(if (selected) accent.copy(alpha = 0.18f) else GhostColors.SurfaceContainerHigh),
                        contentAlignment = Alignment.Center
                    ) {
                        icon()
                    }
                    Column {
                        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = GhostColors.TextPrimary)
                        Text(subtitle, fontSize = 12.sp, color = GhostColors.TextSecondary, lineHeight = 16.sp)
                    }
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(GhostShapes.Pill)
                        .background(if (selected) accent.copy(alpha = 0.2f) else GhostColors.SurfaceContainerHigh)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = badge,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) accent else GhostColors.TextSecondary
                    )
                }
            }
            if (selected) {
                expandedContent()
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
    GhostHeroCard(accentColor = GhostColors.Primary) {
        Text(
            text = "确认设备名并启动",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = GhostColors.TextPrimary
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "这是 AI 客户端在工具列表中看到的设备标识。",
            fontSize = 13.sp,
            color = GhostColors.TextSecondary
        )
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = deviceName,
            onValueChange = onDeviceNameChange,
            label = { Text("设备标识名称") },
            singleLine = true,
            shape = GhostShapes.Input,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
            colors = ghostTextFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(onClick = onResetDeviceName) {
                Text("重置为系统设备名", fontSize = 12.sp, color = GhostColors.Primary)
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GhostStatusPill(
                label = if (shizukuOk) "Shizuku 就绪" else "Shizuku 待授权",
                color = if (shizukuOk) GhostColors.Tertiary else GhostColors.Amber,
                active = shizukuOk
            )
            GhostStatusPill(
                label = if (lanEnabled) "LAN 已开" else "LAN 关",
                color = if (lanEnabled) GhostColors.Tertiary else GhostColors.TextMuted,
                active = lanEnabled
            )
            if (remoteConfigured) {
                GhostStatusPill(
                    label = "Hub 已配对",
                    color = GhostColors.Secondary,
                    active = true
                )
            }
        }
    }

    GhostSectionCard {
        Text(
            text = "准备就绪",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = GhostColors.TextPrimary
        )
        Text(
            text = "点击下方「启动 GhostDroid」将开启前台常驻服务并进入总览控制台。你随时可以在「虚拟屏」页签实时预览与接管 AI 操作。",
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = GhostColors.TextSecondary
        )
    }
}
