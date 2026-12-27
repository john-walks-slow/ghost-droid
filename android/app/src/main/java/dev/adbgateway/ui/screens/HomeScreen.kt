package dev.adbgateway.ui.screens

import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.lan.LanMcpServer
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.CloudIcon
import dev.adbgateway.ui.theme.CopyIcon
import dev.adbgateway.ui.theme.GhostColors
import dev.adbgateway.ui.theme.GhostHeroCard
import dev.adbgateway.ui.theme.GhostLogoBadge
import dev.adbgateway.ui.theme.GhostSectionCard
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.GhostStatusPill
import dev.adbgateway.ui.theme.LanIcon
import dev.adbgateway.ui.theme.PairingCodeDialog
import dev.adbgateway.ui.theme.PulseDot
import dev.adbgateway.ui.theme.copyToClipboard
import dev.adbgateway.ws.WssState
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    snackbarHostState: SnackbarHostState,
    onNavigateToDisplay: () -> Unit,
    onNavigateToSettingsLogs: () -> Unit
) {
    val ctx = LocalContext.current
    val app = AdbGatewayApp.instance
    val scope = rememberCoroutineScope()

    val cfg by app.configStore.config.collectAsState()
    val shizukuState by app.shizukuManager.state.collectAsState()
    val wssState by app.wssClient.state.collectAsState()
    val wssError by app.wssClient.lastError.collectAsState()
    val lanInfo by app.lanMcpServer.status.collectAsState()
    val running by GatewayForegroundService.running.collectAsState()
    val logs by app.auditLog.entries.collectAsState()

    var showPairingDialog by remember { mutableStateOf(false) }
    var pairingBusy by remember { mutableStateOf(false) }
    var pairingError by remember { mutableStateOf<String?>(null) }

    val heroAccent = when {
        wssState == WssState.ONLINE || lanInfo.state == LanMcpServer.LanState.RUNNING -> GhostColors.Tertiary
        wssState == WssState.ERROR || lanInfo.state == LanMcpServer.LanState.ERROR -> GhostColors.Error
        running || wssState == WssState.CONNECTING -> GhostColors.Primary
        else -> GhostColors.Secondary
    }
    val heroTitle = when {
        running && wssState == WssState.ONLINE && lanInfo.state == LanMcpServer.LanState.RUNNING -> "双通道在线"
        running && wssState == WssState.ONLINE -> "远程 Hub 在线"
        running && lanInfo.state == LanMcpServer.LanState.RUNNING -> "局域网直连在线"
        wssState == WssState.CONNECTING || lanInfo.state == LanMcpServer.LanState.STARTING -> "正在建立连接..."
        running -> "服务运行中"
        else -> "服务已待机"
    }
    val heroSubtitle = when {
        wssState == WssState.ERROR -> wssError ?: "Hub 连接异常"
        lanInfo.state == LanMcpServer.LanState.ERROR -> lanInfo.error ?: "LAN 服务异常"
        running -> "设备节点随时准备接收 AI 指令"
        else -> "点击下方按钮启动 GhostDroid 前台服务"
    }

    val buttonColor by animateColorAsState(
        targetValue = if (running) GhostColors.SurfaceContainerHigh else GhostColors.Primary,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "heroBtnColor"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GhostLogoBadge(size = 40.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "GhostDroid",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = GhostColors.TextPrimary
                    )
                    Text(
                        text = "v0.4 · Phantom Slate",
                        fontSize = 11.sp,
                        color = GhostColors.TextSecondary
                    )
                }
            }
            Surface(
                shape = GhostShapes.Pill,
                color = GhostColors.SurfaceContainer,
                border = BorderStroke(1.dp, GhostColors.SurfaceStroke)
            ) {
                Text(
                    text = cfg.deviceName,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = GhostColors.Primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        // Hero Status Card
        GhostHeroCard(accentColor = heroAccent) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(heroAccent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        PulseDot(
                            color = heroAccent,
                            active = running || wssState == WssState.ONLINE || lanInfo.state == LanMcpServer.LanState.RUNNING,
                            size = 12.dp
                        )
                    }
                    Column {
                        Text(
                            text = heroTitle,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = GhostColors.TextPrimary
                        )
                        Text(
                            text = heroSubtitle,
                            fontSize = 12.sp,
                            color = if (wssState == WssState.ERROR || lanInfo.state == LanMcpServer.LanState.ERROR) {
                                GhostColors.Error
                            } else {
                                GhostColors.TextSecondary
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Primary action pill button
            Button(
                onClick = {
                    if (running) {
                        GatewayForegroundService.stop(ctx)
                    } else {
                        if (!cfg.isConfigured()) {
                            scope.launch {
                                snackbarHostState.showSnackbar("请先开启局域网直连或完成 6 位配对码绑定")
                            }
                        } else {
                            GatewayForegroundService.start(ctx)
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = GhostShapes.Pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = buttonColor,
                    contentColor = if (running) GhostColors.TextPrimary else GhostColors.OnPrimary
                ),
                border = if (running) BorderStroke(1.dp, GhostColors.Error.copy(alpha = 0.4f)) else null
            ) {
                Icon(
                    imageVector = if (running) Icons.Rounded.Close else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = if (running) GhostColors.Error else GhostColors.OnPrimary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (running) "停止服务" else "启动服务",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (running) GhostColors.Error else GhostColors.OnPrimary
                )
            }

            Spacer(Modifier.height(14.dp))

            // Live status pills row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val shizukuColor = when (shizukuState) {
                    ShizukuState.CONNECTED -> GhostColors.Tertiary
                    ShizukuState.BINDING -> GhostColors.Primary
                    ShizukuState.PERMISSION_REQUIRED -> GhostColors.Amber
                    ShizukuState.NOT_RUNNING -> GhostColors.Error
                }
                GhostStatusPill(
                    label = when (shizukuState) {
                        ShizukuState.CONNECTED -> "Shizuku"
                        ShizukuState.BINDING -> "绑定中"
                        ShizukuState.PERMISSION_REQUIRED -> "待授权"
                        ShizukuState.NOT_RUNNING -> "未运行"
                    },
                    color = shizukuColor,
                    active = shizukuState == ShizukuState.CONNECTED,
                    modifier = Modifier.weight(1f)
                )

                val wssColor = when (wssState) {
                    WssState.ONLINE -> GhostColors.Tertiary
                    WssState.CONNECTING -> GhostColors.Primary
                    WssState.ERROR -> GhostColors.Error
                    WssState.STOPPED -> GhostColors.TextMuted
                }
                GhostStatusPill(
                    label = "Hub ${wssState.name}",
                    color = wssColor,
                    active = wssState == WssState.ONLINE,
                    modifier = Modifier.weight(1f)
                )

                val lanColor = when (lanInfo.state) {
                    LanMcpServer.LanState.RUNNING -> GhostColors.Tertiary
                    LanMcpServer.LanState.STARTING -> GhostColors.Primary
                    LanMcpServer.LanState.ERROR -> GhostColors.Error
                    LanMcpServer.LanState.STOPPED -> GhostColors.TextMuted
                }
                GhostStatusPill(
                    label = "LAN ${lanInfo.state.name}",
                    color = lanColor,
                    active = lanInfo.state == LanMcpServer.LanState.RUNNING,
                    modifier = Modifier.weight(1f)
                )
            }

            if (shizukuState != ShizukuState.CONNECTED) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { app.shizukuManager.requestPermission() },
                    shape = GhostShapes.Pill,
                    border = BorderStroke(1.dp, GhostColors.Amber.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = GhostColors.Amber,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "请求授权 / 刷新 Shizuku (${shizukuState.name})",
                        color = GhostColors.Amber,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Quick Connect Card
        GhostSectionCard {
            Text(
                text = "快速连接",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = GhostColors.TextPrimary
            )

            // LAN Direct sub-panel
            Surface(
                shape = GhostShapes.Input,
                color = GhostColors.SurfaceContainerHigh.copy(alpha = 0.65f),
                border = BorderStroke(
                    1.dp,
                    if (lanInfo.state == LanMcpServer.LanState.RUNNING) GhostColors.Tertiary.copy(alpha = 0.35f) else GhostColors.SurfaceStroke
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LanIcon(
                                color = if (lanInfo.state == LanMcpServer.LanState.RUNNING) GhostColors.Tertiary else GhostColors.TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "局域网直连 (/mcp)",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = GhostColors.TextPrimary
                            )
                        }
                        if (lanInfo.state != LanMcpServer.LanState.RUNNING && !cfg.lanEnabled) {
                            TextButton(onClick = {
                                app.configStore.save(cfg.copy(lanEnabled = true))
                                scope.launch { snackbarHostState.showSnackbar("已开启局域网直连") }
                            }) {
                                Text("开启", fontSize = 12.sp, color = GhostColors.Tertiary, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    if (lanInfo.state == LanMcpServer.LanState.RUNNING) {
                        Text(
                            text = lanInfo.mcpUrl,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = GhostColors.Primary
                        )
                        if (lanInfo.mdnsUrl.isNotBlank()) {
                            Text(
                                text = lanInfo.mdnsUrl,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = GhostColors.TextSecondary
                            )
                        }
                        Button(
                            onClick = {
                                val snippet = app.lanMcpServer.buildClientConfigSnippet(cfg)
                                copyToClipboard(ctx, "GhostDroid MCP Config", snippet)
                                scope.launch { snackbarHostState.showSnackbar("已复制 MCP JSON 配置到剪贴板") }
                            },
                            shape = GhostShapes.Pill,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = GhostColors.Primary.copy(alpha = 0.16f),
                                contentColor = GhostColors.Primary
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            CopyIcon(color = GhostColors.Primary, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("复制 MCP 配置", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                    } else {
                        Text(
                            text = if (cfg.lanEnabled) "启动服务后将监听 :${cfg.lanPort}/mcp" else "开启后无需电脑中继，直接供局域网 AI 连接",
                            fontSize = 12.sp,
                            color = GhostColors.TextSecondary
                        )
                    }
                }
            }

            // Remote Hub sub-panel
            Surface(
                shape = GhostShapes.Input,
                color = GhostColors.SurfaceContainerHigh.copy(alpha = 0.65f),
                border = BorderStroke(
                    1.dp,
                    if (cfg.isRemoteConfigured()) GhostColors.Secondary.copy(alpha = 0.35f) else GhostColors.SurfaceStroke
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        CloudIcon(
                            color = if (cfg.isRemoteConfigured()) GhostColors.Secondary else GhostColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "远程 Hub 隧道",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = GhostColors.TextPrimary
                            )
                            Text(
                                text = if (cfg.isRemoteConfigured()) {
                                    runCatching { Uri.parse(cfg.hubWsUrl).host }.getOrNull() ?: cfg.hubWsUrl
                                } else {
                                    "未绑定远程 Hub"
                                },
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = GhostColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            pairingError = null
                            showPairingDialog = true
                        },
                        shape = GhostShapes.Pill,
                        border = BorderStroke(1.dp, GhostColors.Secondary.copy(alpha = 0.55f))
                    ) {
                        Text(
                            text = if (cfg.isRemoteConfigured()) "重新配对" else "输入 6 位配对码",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = GhostColors.Secondary
                        )
                    }
                }
            }
        }

        // Shortcut card to Virtual Display
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onNavigateToDisplay),
            shape = GhostShapes.SectionCard,
            color = GhostColors.SurfaceContainer,
            border = BorderStroke(1.dp, GhostColors.Primary.copy(alpha = 0.25f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "实时虚拟屏与人类接管",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = GhostColors.TextPrimary
                    )
                    Text(
                        text = "30fps 零拷贝画面预览 · 一键接管触控与导航栏",
                        fontSize = 12.sp,
                        color = GhostColors.TextSecondary
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = GhostColors.Primary
                )
            }
        }

        // Recent Activity Preview (latest 5)
        GhostSectionCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "最近活动 (${logs.size})",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = GhostColors.TextPrimary
                )
                TextButton(onClick = onNavigateToSettingsLogs) {
                    Text("查看全部", fontSize = 12.sp, color = GhostColors.Primary)
                }
            }

            if (logs.isEmpty()) {
                Text(
                    text = "暂无操作记录，启动服务后指令将实时显示在此。",
                    fontSize = 12.sp,
                    color = GhostColors.TextMuted
                )
            } else {
                logs.takeLast(5).asReversed().forEach { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = entry.timestamp,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = GhostColors.TextMuted
                        )
                        Text(
                            text = entry.tag,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            color = if (entry.isError) GhostColors.Error else GhostColors.Primary
                        )
                        Text(
                            text = entry.message,
                            fontSize = 11.sp,
                            color = if (entry.isError) GhostColors.Error else GhostColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }

    if (showPairingDialog) {
        PairingCodeDialog(
            defaultHubHttpUrl = cfg.defaultHubHttpUrl,
            defaultDeviceName = cfg.deviceName,
            busy = pairingBusy,
            errorText = pairingError,
            onDismiss = { if (!pairingBusy) showPairingDialog = false },
            onRedeem = { hubHttpUrl, code, deviceName ->
                pairingBusy = true
                pairingError = null
                scope.launch {
                    app.pairingClient.redeemCode(hubHttpUrl, code, deviceName)
                        .onSuccess { res ->
                            app.configStore.save(
                                cfg.copy(
                                    hubWsUrl = res.wsUrl,
                                    deviceToken = res.deviceToken,
                                    deviceName = res.deviceName.ifBlank { cfg.deviceName }
                                )
                            )
                            showPairingDialog = false
                            snackbarHostState.showSnackbar("远程 Hub 绑定成功：${res.deviceName}")
                        }
                        .onFailure { err ->
                            pairingError = err.message ?: "配对失败，请检查配对码"
                        }
                    pairingBusy = false
                }
            }
        )
    }
}
