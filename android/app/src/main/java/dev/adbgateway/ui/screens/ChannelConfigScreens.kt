package dev.adbgateway.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.config.ClientSnippetBuilder
import dev.adbgateway.config.GatewayConfig
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.ui.theme.GhostVectors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanConfigScreen(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit
) {
    val app = AdbGatewayApp.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by app.configStore.config.collectAsState()
    val running by GatewayForegroundService.running.collectAsState()

    var portInput by remember(cfg.lanPort) { mutableStateOf(cfg.lanPort.toString()) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("局域网") },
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
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { portInput = it.filter(Char::isDigit).take(5) },
                            label = { Text("端口") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                val parsed = portInput.toIntOrNull()
                                if (parsed == null || parsed !in 1024..65535) {
                                    scope.launch { snackbarHostState.showSnackbar("端口需在 1024 到 65535 之间") }
                                } else {
                                    val updated = cfg.copy(lanPort = parsed)
                                    app.configStore.save(updated)
                                    scope.launch { snackbarHostState.showSnackbar("已保存") }
                                }
                            }
                        ) {
                            Text("保存")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "访问密钥",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = cfg.lanToken.take(8) + "••••••••",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            TextButton(
                                onClick = {
                                    dev.adbgateway.ui.theme.copyToClipboard(ctx, "GhostDroid LAN Token", cfg.lanToken)
                                    scope.launch { snackbarHostState.showSnackbar("已复制密钥") }
                                }
                            ) {
                                Text("复制")
                            }
                            TextButton(
                                onClick = {
                                    app.configStore.regenerateLanToken()
                                    scope.launch { snackbarHostState.showSnackbar("已重新生成密钥") }
                                }
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("重置")
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteConfigScreen(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit
) {
    val app = AdbGatewayApp.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by app.configStore.config.collectAsState()
    val running by GatewayForegroundService.running.collectAsState()

    var hubWsUrl by remember(cfg.hubWsUrl) { mutableStateOf(cfg.hubWsUrl) }
    var deviceToken by remember(cfg.deviceToken) { mutableStateOf(cfg.deviceToken) }
    var deviceName by remember(cfg.deviceName) { mutableStateOf(cfg.deviceName) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("远程中继") },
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
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = hubWsUrl,
                        onValueChange = { hubWsUrl = it },
                        label = { Text("Hub 地址") },
                        placeholder = { Text("https://your-hub.workers.dev") },
                        supportingText = { Text("支持直接粘贴 https:// 或 wss:// 地址") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val isLegacyDeviceToken = deviceToken.trim().startsWith(GatewayConfig.LEGACY_DEVICE_TOKEN_PREFIX)
                    OutlinedTextField(
                        value = deviceToken,
                        onValueChange = { deviceToken = it },
                        label = { Text("访问密钥 (HUB_AUTH_TOKEN)") },
                        placeholder = { Text("填写部署 Hub 时设置的密钥") },
                        supportingText = if (isLegacyDeviceToken) {
                            { Text("检测到旧版设备密钥 (gd_dev_*)，请替换为 HUB_AUTH_TOKEN 以用于 MCP / API 接入") }
                        } else null,
                        isError = isLegacyDeviceToken,
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it },
                        label = { Text("设备名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val normalizedUrl = ClientSnippetBuilder.normalizeHubWsUrl(hubWsUrl)
                                val trimmedToken = deviceToken.trim()
                                val trimmedName = deviceName.trim().ifBlank { cfg.deviceName }
                                if (normalizedUrl == null || trimmedToken.isBlank()) {
                                    scope.launch { snackbarHostState.showSnackbar("请填写有效的 Hub 地址与访问密钥") }
                                    return@Button
                                }
                                val updated = cfg.copy(
                                    hubWsUrl = normalizedUrl,
                                    deviceToken = trimmedToken,
                                    hubAuthToken = trimmedToken,
                                    deviceName = trimmedName
                                ).withChannel(GatewayConfig.CHANNEL_REMOTE)
                                app.configStore.save(updated)
                                if (running) {
                                    app.wssClient.start(updated)
                                }
                                scope.launch { snackbarHostState.showSnackbar("已保存") }
                                onBack()
                            }
                        ) {
                            Text("保存")
                        }
                        FilledTonalButton(
                            onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val text = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                                app.configStore.importFromPairingText(text).onSuccess { imported ->
                                    val updated = imported.withChannel(GatewayConfig.CHANNEL_REMOTE)
                                    app.configStore.save(updated)
                                    if (running) app.wssClient.start(updated)
                                    scope.launch { snackbarHostState.showSnackbar("已导入") }
                                    onBack()
                                }.onFailure { err ->
                                    scope.launch { snackbarHostState.showSnackbar(err.message ?: "剪贴板无有效配置") }
                                }
                            }
                        ) {
                            Text("粘贴导入")
                        }
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        runCatching {
                            ctx.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(ClientSnippetBuilder.DOCS_HUB_DEPLOY_URL))
                            )
                        }.onFailure {
                            scope.launch { snackbarHostState.showSnackbar("无法打开浏览器") }
                        }
                    },
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text("中继部署指南") },
                    supportingContent = { Text("查看官网文档，了解如何搭建与配对远程中继") },
                    trailingContent = {
                        Icon(
                            imageVector = GhostVectors.ArrowOutward,
                            contentDescription = "打开文档",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                )
            }

            if (cfg.isRemoteConfigured()) {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val updated = cfg.copy(hubWsUrl = "", deviceToken = "", hubAuthToken = "")
                        app.configStore.save(updated)
                        if (running && updated.isRemoteMode()) {
                            GatewayForegroundService.stop(ctx)
                        }
                        hubWsUrl = ""
                        deviceToken = ""
                        scope.launch { snackbarHostState.showSnackbar("已清除") }
                    }
                ) {
                    Text("清除配置")
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
