package dev.adbgateway.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.ui.theme.CopyIcon
import dev.adbgateway.ui.theme.GhostColors
import dev.adbgateway.ui.theme.GhostSectionCard
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.PairingCodeDialog
import dev.adbgateway.ui.theme.copyToClipboard
import dev.adbgateway.ui.theme.ghostTextFieldColors
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    snackbarHostState: SnackbarHostState,
    autoExpandLogs: Boolean = false,
    onLogsExpandedConsumed: () -> Unit = {},
    onReopenOnboarding: () -> Unit
) {
    val ctx = LocalContext.current
    val app = AdbGatewayApp.instance
    val scope = rememberCoroutineScope()

    val cfg by app.configStore.config.collectAsState()
    val logs by app.auditLog.entries.collectAsState()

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

    LaunchedEffect(autoExpandLogs) {
        if (autoExpandLogs) {
            expandLogs = true
            onLogsExpandedConsumed()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 4.dp)) {
            Text(
                text = "设置",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = GhostColors.TextPrimary
            )
            Text(
                text = "设备身份、连接通道与安全护栏",
                fontSize = 12.sp,
                color = GhostColors.TextSecondary
            )
        }

        // Group 1: Device Identity & Guardrails
        GhostSectionCard {
            Text("设备身份与护栏", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = GhostColors.TextPrimary)

            OutlinedTextField(
                value = deviceName,
                onValueChange = { deviceName = it },
                label = { Text("设备标识名称") },
                singleLine = true,
                shape = GhostShapes.Input,
                colors = ghostTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        app.configStore.save(cfg.copy(deviceName = deviceName.trim().ifBlank { cfg.deviceName }))
                        scope.launch { snackbarHostState.showSnackbar("已保存设备名称") }
                    },
                    shape = GhostShapes.Pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GhostColors.Primary,
                        contentColor = GhostColors.OnPrimary
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("保存名称", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = {
                        app.configStore.resetDefaultDeviceName()
                        deviceName = app.configStore.config.value.deviceName
                        scope.launch { snackbarHostState.showSnackbar("已重置为系统设备名") }
                    },
                    shape = GhostShapes.Pill,
                    border = BorderStroke(1.dp, GhostColors.SurfaceStroke)
                ) {
                    Text("重置为系统设备名", fontSize = 12.sp, color = GhostColors.TextPrimary)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("安全护栏策略", fontSize = 12.sp, color = GhostColors.TextSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("off" to "off", "standard" to "standard", "strict" to "strict").forEach { (mode, label) ->
                        val selected = cfg.guardrailPolicy == mode
                        FilterChip(
                            selected = selected,
                            onClick = { app.configStore.save(cfg.copy(guardrailPolicy = mode)) },
                            shape = GhostShapes.Pill,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = GhostColors.Primary.copy(alpha = 0.2f),
                                selectedLabelColor = GhostColors.Primary,
                                containerColor = GhostColors.SurfaceContainerHigh,
                                labelColor = GhostColors.TextSecondary
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = GhostColors.SurfaceStroke,
                                selectedBorderColor = GhostColors.Primary.copy(alpha = 0.6f)
                            ),
                            label = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("开机自启", fontSize = 14.sp, color = GhostColors.TextPrimary)
                    Text("系统重启后自动拉起前台服务", fontSize = 11.sp, color = GhostColors.TextSecondary)
                }
                Switch(
                    checked = cfg.autoStartOnBoot,
                    onCheckedChange = { app.configStore.save(cfg.copy(autoStartOnBoot = it)) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = GhostColors.OnPrimary,
                        checkedTrackColor = GhostColors.Primary
                    )
                )
            }

            OutlinedButton(
                onClick = {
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
                shape = GhostShapes.Pill,
                border = BorderStroke(1.dp, GhostColors.SurfaceStroke),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("忽略电池优化（后台保活）", fontSize = 12.sp, color = GhostColors.TextPrimary)
            }
        }

        // Group 2: LAN Direct MCP Server
        GhostSectionCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("局域网直连 (/mcp)", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = GhostColors.TextPrimary)
                    Text("零电脑依赖，本机暴露 Streamable HTTP MCP", fontSize = 11.sp, color = GhostColors.TextSecondary)
                }
                Switch(
                    checked = cfg.lanEnabled,
                    onCheckedChange = { app.configStore.save(cfg.copy(lanEnabled = it)) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF032319),
                        checkedTrackColor = GhostColors.Tertiary
                    )
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = lanPortText,
                    onValueChange = { lanPortText = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("端口") },
                    singleLine = true,
                    shape = GhostShapes.Input,
                    colors = ghostTextFieldColors(),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val parsed = lanPortText.toIntOrNull()?.takeIf { it in 1024..65535 }
                        if (parsed == null) {
                            scope.launch { snackbarHostState.showSnackbar("端口需在 1024–65535 之间") }
                        } else {
                            app.configStore.save(cfg.copy(lanPort = parsed))
                            scope.launch { snackbarHostState.showSnackbar("已保存端口：$parsed") }
                        }
                    },
                    shape = GhostShapes.Pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GhostColors.SurfaceContainerHigh,
                        contentColor = GhostColors.TextPrimary
                    )
                ) {
                    Text("应用端口", fontSize = 12.sp)
                }
            }

            // Masked LAN Token box
            Surface(
                shape = GhostShapes.Input,
                color = GhostColors.SurfaceContainerHigh.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, GhostColors.SurfaceStroke),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("LAN Bearer Token", fontSize = 11.sp, color = GhostColors.TextMuted)
                        Text(
                            text = if (revealLanToken) {
                                cfg.lanToken.ifBlank { "未生成" }
                            } else {
                                if (cfg.lanToken.length > 8) "${cfg.lanToken.take(4)}••••••••${cfg.lanToken.takeLast(4)}" else "••••••••"
                            },
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = GhostColors.Primary
                        )
                    }
                    TextButton(onClick = { revealLanToken = !revealLanToken }) {
                        Text(if (revealLanToken) "隐藏" else "显示", fontSize = 12.sp, color = GhostColors.TextSecondary)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val snippet = app.lanMcpServer.buildClientConfigSnippet(cfg)
                        copyToClipboard(ctx, "GhostDroid MCP JSON", snippet)
                        scope.launch { snackbarHostState.showSnackbar("已复制 MCP JSON 配置") }
                    },
                    shape = GhostShapes.Pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GhostColors.Primary.copy(alpha = 0.16f),
                        contentColor = GhostColors.Primary
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    CopyIcon(color = GhostColors.Primary, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("复制 MCP JSON", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = {
                        app.configStore.regenerateLanToken()
                        scope.launch { snackbarHostState.showSnackbar("已轮换 LAN Token") }
                    },
                    shape = GhostShapes.Pill,
                    border = BorderStroke(1.dp, GhostColors.Amber.copy(alpha = 0.45f))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = GhostColors.Amber,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("轮换 Token", fontSize = 12.sp, color = GhostColors.Amber)
                }
            }
        }

        // Group 3: Remote Hub Pairing
        GhostSectionCard {
            Text("远程 Hub 配对", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = GhostColors.TextPrimary)
            Text(
                text = if (cfg.isRemoteConfigured()) "已绑定：${cfg.hubWsUrl}" else "尚未绑定远程 Hub",
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = if (cfg.isRemoteConfigured()) GhostColors.Tertiary else GhostColors.TextSecondary
            )
            Button(
                onClick = {
                    pairingError = null
                    showPairingDialog = true
                },
                shape = GhostShapes.Pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = GhostColors.Secondary,
                    contentColor = Color.White
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("6 位配对码快速绑定", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }

            // Collapsible advanced manual config
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(GhostShapes.Input)
                    .clickable { expandAdvancedRemote = !expandAdvancedRemote }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("高级：手动配置 Hub WS URL / Token", fontSize = 12.sp, color = GhostColors.TextSecondary)
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = GhostColors.TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(visible = expandAdvancedRemote) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = hubWsUrl,
                        onValueChange = { hubWsUrl = it },
                        label = { Text("Hub WSS 地址") },
                        singleLine = true,
                        shape = GhostShapes.Input,
                        colors = ghostTextFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = deviceToken,
                        onValueChange = { deviceToken = it },
                        label = { Text("Device Token") },
                        singleLine = true,
                        shape = GhostShapes.Input,
                        visualTransformation = PasswordVisualTransformation(),
                        colors = ghostTextFieldColors(),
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
                            shape = GhostShapes.Pill,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = GhostColors.Primary,
                                contentColor = GhostColors.OnPrimary
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("保存", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = {
                                copyToClipboard(ctx, "adbgw", cfg.toPairingUri())
                                scope.launch { snackbarHostState.showSnackbar("已复制配对 URI") }
                            },
                            shape = GhostShapes.Pill,
                            border = BorderStroke(1.dp, GhostColors.SurfaceStroke)
                        ) {
                            Text("复制 URI", fontSize = 12.sp, color = GhostColors.TextPrimary)
                        }
                    }
                }
            }
        }

        // Group 4: Audit Log & Onboarding
        GhostSectionCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expandLogs = !expandLogs },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "审计日志 (${logs.size})",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = GhostColors.TextPrimary
                    )
                    Text(
                        text = if (expandLogs) "点击收起完整指令记录" else "点击展开查看完整日志",
                        fontSize = 11.sp,
                        color = GhostColors.TextSecondary
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (logs.isNotEmpty()) {
                        TextButton(onClick = { app.auditLog.clear() }) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "清空",
                                tint = GhostColors.Error,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("清空", fontSize = 12.sp, color = GhostColors.Error)
                        }
                    }
                }
            }

            AnimatedVisibility(visible = expandLogs) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(GhostShapes.Input)
                        .background(GhostColors.SurfaceBase)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (logs.isEmpty()) {
                        Text("暂无日志", fontSize = 12.sp, color = GhostColors.TextMuted)
                    } else {
                        logs.asReversed().forEach { entry ->
                            Text(
                                text = "[${entry.timestamp}] ${entry.tag}: ${entry.message}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = if (entry.isError) GhostColors.Error else GhostColors.TextSecondary
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(GhostColors.SurfaceStroke)
            )

            OutlinedButton(
                onClick = {
                    app.configStore.save(cfg.copy(onboardingCompleted = false))
                    onReopenOnboarding()
                },
                shape = GhostShapes.Pill,
                border = BorderStroke(1.dp, GhostColors.Primary.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("重新打开新手引导", fontSize = 13.sp, color = GhostColors.Primary, fontWeight = FontWeight.SemiBold)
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
            }
        )
    }
}
