package dev.adbgateway.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.SettingsGroupCard
import dev.adbgateway.ui.theme.ghostRunningGreen
import dev.adbgateway.ui.theme.ghostWarningColor
import kotlinx.coroutines.launch

object PermissionChecker {
    data class PermItem(
        val key: String,
        val label: String,
        val granted: Boolean
    )

    fun isNotificationAccessGranted(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            ?: return false
        return flat.contains(context.packageName)
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isRuntimeGranted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun optionalPermissionSummary(context: Context): List<PermItem> = listOf(
        PermItem("notif", "通知使用权", isNotificationAccessGranted(context)),
        PermItem("sms", "短信", isRuntimeGranted(context, Manifest.permission.READ_SMS)),
        PermItem("camera", "相机", isRuntimeGranted(context, Manifest.permission.CAMERA)),
        PermItem("audio", "麦克风", isRuntimeGranted(context, Manifest.permission.RECORD_AUDIO)),
        PermItem("calendar", "日历", isRuntimeGranted(context, Manifest.permission.READ_CALENDAR)),
        PermItem("battery", "忽略电池优化", isBatteryOptimizationIgnored(context))
    )

    fun missingOptionalPermissions(context: Context): List<PermItem> =
        optionalPermissionSummary(context).filter { !it.granted }

    fun openShizukuApp(context: Context): Boolean {
        val pm = context.packageManager
        val launch = pm.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            return true
        }
        return runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            true
        }.getOrDefault(false)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsScreen(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit
) {
    val app = AdbGatewayApp.instance
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val shizukuState by app.shizukuManager.state.collectAsState()

    var refreshTick by remember { mutableIntStateOf(0) }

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

    val runtimePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshTick++
    }

    val notifGranted = remember(refreshTick) { PermissionChecker.isNotificationAccessGranted(ctx) }
    val smsGranted = remember(refreshTick) { PermissionChecker.isRuntimeGranted(ctx, Manifest.permission.READ_SMS) }
    val cameraGranted = remember(refreshTick) { PermissionChecker.isRuntimeGranted(ctx, Manifest.permission.CAMERA) }
    val audioGranted = remember(refreshTick) { PermissionChecker.isRuntimeGranted(ctx, Manifest.permission.RECORD_AUDIO) }
    val calendarGranted = remember(refreshTick) { PermissionChecker.isRuntimeGranted(ctx, Manifest.permission.READ_CALENDAR) }
    val batteryIgnored = remember(refreshTick) { PermissionChecker.isBatteryOptimizationIgnored(ctx) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("权限") },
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
            SettingsGroupCard {
                PermissionRow(
                    title = "Shizuku",
                    status = when (shizukuState) {
                        ShizukuState.CONNECTED -> "已授权"
                        ShizukuState.PERMISSION_REQUIRED -> "未授权"
                        ShizukuState.NOT_RUNNING -> "未运行"
                        ShizukuState.BINDING -> "连接中"
                    },
                    granted = shizukuState == ShizukuState.CONNECTED,
                    warning = shizukuState != ShizukuState.CONNECTED,
                    onClick = {
                        when (shizukuState) {
                            ShizukuState.NOT_RUNNING -> {
                                PermissionChecker.openShizukuApp(ctx)
                            }
                            ShizukuState.PERMISSION_REQUIRED -> {
                                app.shizukuManager.requestPermission()
                            }
                            else -> {
                                app.shizukuManager.refreshState()
                                scope.launch { snackbarHostState.showSnackbar("Shizuku 已就绪") }
                            }
                        }
                    }
                )
                GhostGroupDivider()
                PermissionRow(
                    title = "通知使用权",
                    status = if (notifGranted) "已授权" else "未授权",
                    granted = notifGranted,
                    onClick = {
                        runCatching {
                            ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }.onFailure {
                            scope.launch { snackbarHostState.showSnackbar("无法打开系统设置") }
                        }
                    }
                )
                GhostGroupDivider()
                PermissionRow(
                    title = "短信",
                    status = if (smsGranted) "已授权" else "未授权",
                    granted = smsGranted,
                    onClick = {
                        runtimePermLauncher.launch(
                            arrayOf(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS)
                        )
                    }
                )
                GhostGroupDivider()
                PermissionRow(
                    title = "相机",
                    status = if (cameraGranted) "已授权" else "未授权",
                    granted = cameraGranted,
                    onClick = { runtimePermLauncher.launch(arrayOf(Manifest.permission.CAMERA)) }
                )
                GhostGroupDivider()
                PermissionRow(
                    title = "麦克风",
                    status = if (audioGranted) "已授权" else "未授权",
                    granted = audioGranted,
                    onClick = { runtimePermLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
                )
                GhostGroupDivider()
                PermissionRow(
                    title = "日历",
                    status = if (calendarGranted) "已授权" else "未授权",
                    granted = calendarGranted,
                    onClick = {
                        runtimePermLauncher.launch(
                            arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
                        )
                    }
                )
                GhostGroupDivider()
                PermissionRow(
                    title = "忽略电池优化",
                    status = if (batteryIgnored) "已允许" else "未设置",
                    granted = batteryIgnored,
                    onClick = {
                        if (!batteryIgnored) {
                            runCatching {
                                ctx.startActivity(
                                    Intent(
                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        Uri.parse("package:${ctx.packageName}")
                                    )
                                )
                            }
                        } else {
                            scope.launch { snackbarHostState.showSnackbar("已允许后台运行") }
                        }
                    }
                )
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    status: String,
    granted: Boolean,
    warning: Boolean = false,
    onClick: () -> Unit
) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        headlineContent = { Text(title) },
        supportingContent = {
            Text(
                text = status,
                color = when {
                    granted -> ghostRunningGreen()
                    warning -> ghostWarningColor()
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        },
        trailingContent = {
            if (granted) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = ghostRunningGreen(),
                    modifier = Modifier.size(20.dp)
                )
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    )
}
