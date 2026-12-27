package dev.adbgateway.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.service.GatewayForegroundService
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ws.WssState
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Support deep-link adbgw://pair?... if opened from browser/QR scanner
        intent?.dataString?.takeIf { it.startsWith("adbgw://pair") }?.let { uri ->
            AdbGatewayApp.instance.configStore.importFromPairingText(uri).onSuccess {
                Toast.makeText(this, "已导入配对配置: ${it.deviceName}", Toast.LENGTH_SHORT).show()
            }
        }
        setContent {
            MaterialTheme {
                GatewayScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GatewayScreen() {
    val ctx = LocalContext.current
    val app = AdbGatewayApp.instance
    val scope = rememberCoroutineScope()

    val cfg by app.configStore.config.collectAsState()
    val shizukuState by app.shizukuManager.state.collectAsState()
    val wssState by app.wssClient.state.collectAsState()
    val wssError by app.wssClient.lastError.collectAsState()
    val running by GatewayForegroundService.running.collectAsState()
    val activeVd by app.deviceRegistry.activeVirtualDisplayId.collectAsState()
    val logs by app.auditLog.entries.collectAsState()

    var hubUrl by remember(cfg.hubWsUrl) { mutableStateOf(cfg.hubWsUrl) }
    var deviceName by remember(cfg.deviceName) { mutableStateOf(cfg.deviceName) }
    var deviceToken by remember(cfg.deviceToken) { mutableStateOf(cfg.deviceToken) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("ADB Gateway", fontWeight = FontWeight.SemiBold)
                        Text("v0.3.2 · Shizuku + Reverse WSS", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            )
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Primary Toggle + Status
            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text(if (running) "网关运行中" else "网关已停止", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text(
                                text = when (wssState) {
                                    WssState.ONLINE -> "已上线 Hub · ${cfg.deviceName}"
                                    WssState.CONNECTING -> "正在连接 Hub..."
                                    WssState.ERROR -> wssError ?: "连接错误"
                                    WssState.STOPPED -> "点击右侧开关接入中枢"
                                },
                                fontSize = 12.sp,
                                color = if (wssState == WssState.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = running,
                            onCheckedChange = { enable ->
                                val updated = cfg.copy(
                                    hubWsUrl = hubUrl.trim(),
                                    deviceName = deviceName.trim().ifBlank { "phone" },
                                    deviceToken = deviceToken.trim()
                                )
                                app.configStore.save(updated)
                                if (enable) {
                                    if (!updated.isConfigured()) {
                                        Toast.makeText(ctx, "请先粘贴配对码或填写 Hub 地址与 Token", Toast.LENGTH_SHORT).show()
                                    } else {
                                        GatewayForegroundService.start(ctx)
                                    }
                                } else {
                                    GatewayForegroundService.stop(ctx)
                                }
                            }
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatusDot("Shizuku", shizukuState == ShizukuState.CONNECTED)
                        StatusDot("Hub WSS", wssState == WssState.ONLINE)
                        StatusDot(if (activeVd != null) "虚拟屏 #$activeVd" else "虚拟屏待机", activeVd != null)
                    }
                    if (shizukuState != ShizukuState.CONNECTED) {
                        OutlinedButton(onClick = { app.shizukuManager.requestPermission() }, modifier = Modifier.fillMaxWidth()) {
                            Text("授权 / 刷新 Shizuku (${shizukuState.name})")
                        }
                    }
                }
            }

            // 2. One-Tap Pairing & Hub Config
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Hub 连接配置", fontWeight = FontWeight.SemiBold)
                        OutlinedButton(onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                            app.configStore.importFromPairingText(clip).onSuccess {
                                Toast.makeText(ctx, "配对导入成功: ${it.deviceName}", Toast.LENGTH_SHORT).show()
                            }.onFailure {
                                Toast.makeText(ctx, it.message ?: "剪贴板中没有有效配对码", Toast.LENGTH_SHORT).show()
                            }
                        }) {
                            Text("粘贴配对码")
                        }
                    }
                    OutlinedTextField(
                        value = hubUrl,
                        onValueChange = { hubUrl = it },
                        label = { Text("Hub WSS 地址 (wss://.../agent/ws)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it },
                        label = { Text("设备别名 (如 phone / tablet)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = deviceToken,
                        onValueChange = { deviceToken = it },
                        label = { Text("Device Token") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val updated = cfg.copy(
                                    hubWsUrl = hubUrl.trim(),
                                    deviceName = deviceName.trim().ifBlank { "phone" },
                                    deviceToken = deviceToken.trim()
                                )
                                app.configStore.save(updated)
                                Toast.makeText(ctx, "已保存配置", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("保存") }
                        OutlinedButton(
                            onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("adbgw", cfg.toPairingUri()))
                                Toast.makeText(ctx, "已复制配对 URI", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("复制 URI") }
                    }
                }
            }

            // 3. Guardrail + Keep-Alive
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("护栏与 24/7 后台保活", fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("off" to "关闭(功能优先)", "standard" to "标准", "strict" to "严格").forEach { (mode, label) ->
                            FilterChip(
                                selected = cfg.guardrailPolicy == mode,
                                onClick = { app.configStore.save(cfg.copy(guardrailPolicy = mode)) },
                                label = { Text(label) }
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    runCatching { app.deviceRegistry.tunePhantomProcessKiller() }
                                        .onSuccess { Toast.makeText(ctx, "已解除幽灵进程限制", Toast.LENGTH_SHORT).show() }
                                        .onFailure { Toast.makeText(ctx, "需先连接 Shizuku: ${it.message}", Toast.LENGTH_SHORT).show() }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("解除幽灵进程") }
                        OutlinedButton(
                            onClick = {
                                val pm = ctx.getSystemService(PowerManager::class.java)
                                if (pm != null && !pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
                                    ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                                } else {
                                    Toast.makeText(ctx, "已忽略电池优化", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("忽略电池优化") }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("开机自动连接 Hub", fontSize = 14.sp)
                        Switch(
                            checked = cfg.autoStartOnBoot,
                            onCheckedChange = { app.configStore.save(cfg.copy(autoStartOnBoot = it)) }
                        )
                    }
                }
            }

            // 4. Live Audit Log
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("实时指令日志 (${logs.size})", fontWeight = FontWeight.SemiBold)
                    if (logs.isEmpty()) {
                        Text("暂无日志", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        logs.take(15).forEach { entry ->
                            Text(
                                text = "[${entry.timestamp}] ${entry.tag}: ${entry.message}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = if (entry.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun StatusDot(label: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (ok) Color(0xFF2E7D32) else Color(0xFF9E9E9E))
        )
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 12.sp)
    }
}
