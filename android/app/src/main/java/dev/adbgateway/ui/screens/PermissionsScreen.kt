package dev.adbgateway.ui.screens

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
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.config.GatewayConfig
import dev.adbgateway.config.PermissionId
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.SettingsGroupCard
import dev.adbgateway.ui.theme.SettingsSectionHeader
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

    fun isOverlayGranted(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isRuntimeGranted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun isGranted(context: Context, id: PermissionId, shizukuState: ShizukuState): Boolean = when (id) {
        PermissionId.SHIZUKU -> shizukuState == ShizukuState.CONNECTED
        PermissionId.OVERLAY -> isOverlayGranted(context)
        PermissionId.BATTERY_OPTIMIZATION -> isBatteryOptimizationIgnored(context)
        PermissionId.NOTIFICATION_ACCESS -> isNotificationAccessGranted(context)
        else -> id.androidPermissions.all { isRuntimeGranted(context, it) }
    }

    fun activeRequiredPermissions(cfg: GatewayConfig): Set<PermissionId> {
        val required = linkedSetOf<PermissionId>()
        // Base permissions always participate in readiness guidance
        PermissionId.entries.filter { it.isBase }.forEach { required.add(it) }

        val checkMcp = cfg.mcpServerEnabled || !cfg.apiServerEnabled
        val checkApi = cfg.apiServerEnabled
        CapabilityId.entries.forEach { cap ->
            if (!cap.isAvailableOnDevice()) return@forEach
            val enabled = (checkMcp && cfg.capabilities.isEnabled(cap)) ||
                (checkApi && cfg.apiCapabilities.isEnabled(cap))
            if (enabled) {
                required.addAll(cap.requiredPermissions)
            }
        }
        return required
    }

    fun missingForCapability(
        context: Context,
        cap: CapabilityId,
        shizukuState: ShizukuState
    ): List<PermissionId> = cap.requiredPermissions.filter { !isGranted(context, it, shizukuState) }

    fun needsShizukuWarning(cfg: GatewayConfig, shizukuState: ShizukuState): Boolean =
        PermissionId.SHIZUKU in activeRequiredPermissions(cfg) &&
            (shizukuState == ShizukuState.NOT_RUNNING || shizukuState == ShizukuState.PERMISSION_REQUIRED)

    fun missingActiveOtherPermissions(
        context: Context,
        cfg: GatewayConfig,
        shizukuState: ShizukuState
    ): List<PermissionId> = activeRequiredPermissions(cfg)
        .filter { it != PermissionId.SHIZUKU && !isGranted(context, it, shizukuState) }

    fun missingActivePermissions(
        context: Context,
        cfg: GatewayConfig,
        shizukuState: ShizukuState
    ): List<PermissionId> = activeRequiredPermissions(cfg)
        .filter { perm ->
            if (perm == PermissionId.SHIZUKU) {
                shizukuState == ShizukuState.NOT_RUNNING || shizukuState == ShizukuState.PERMISSION_REQUIRED
            } else {
                !isGranted(context, perm, shizukuState)
            }
        }

    fun openPermissionGrant(
        context: Context,
        permission: PermissionId,
        shizukuState: ShizukuState,
        onRequestShizuku: () -> Unit,
        onRequestRuntime: (Array<String>) -> Unit
    ) {
        when (permission) {
            PermissionId.SHIZUKU -> {
                if (shizukuState == ShizukuState.NOT_RUNNING) {
                    openShizukuApp(context)
                } else {
                    onRequestShizuku()
                }
            }
            PermissionId.OVERLAY -> {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }
            }
            PermissionId.BATTERY_OPTIMIZATION -> {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }
            }
            PermissionId.NOTIFICATION_ACCESS -> {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
            }
            else -> {
                if (permission.androidPermissions.isNotEmpty()) {
                    onRequestRuntime(permission.androidPermissions.toTypedArray())
                }
            }
        }
    }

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
    val cfg by app.configStore.config.collectAsState()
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

    val requiredSet = remember(cfg) { PermissionChecker.activeRequiredPermissions(cfg) }
    val requiredPerms = remember(requiredSet) { PermissionId.entries.filter { it in requiredSet } }
    val unusedPerms = remember(requiredSet) { PermissionId.entries.filter { it !in requiredSet } }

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
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (requiredPerms.isNotEmpty()) {
                SettingsSectionHeader("需要的权限")
                SettingsGroupCard {
                    requiredPerms.forEachIndexed { idx, perm ->
                        val granted = remember(refreshTick, shizukuState, perm) {
                            PermissionChecker.isGranted(ctx, perm, shizukuState)
                        }
                        val statusText = when (perm) {
                            PermissionId.SHIZUKU -> when (shizukuState) {
                                ShizukuState.CONNECTED -> "已授权"
                                ShizukuState.PERMISSION_REQUIRED -> "未授权"
                                ShizukuState.NOT_RUNNING -> "未运行"
                                ShizukuState.BINDING -> "检测中"
                            }
                            PermissionId.BATTERY_OPTIMIZATION -> if (granted) "已允许" else "未设置"
                            else -> if (granted) "已授权" else "未授权"
                        }
                        val showWarn = !granted && !(perm == PermissionId.SHIZUKU && shizukuState == ShizukuState.BINDING)
                        PermissionRow(
                            title = perm.label,
                            status = statusText,
                            granted = granted,
                            warning = showWarn,
                            onClick = {
                                if (granted) {
                                    scope.launch { snackbarHostState.showSnackbar("${perm.label}已就绪") }
                                } else {
                                    PermissionChecker.openPermissionGrant(
                                        context = ctx,
                                        permission = perm,
                                        shizukuState = shizukuState,
                                        onRequestShizuku = { app.shizukuManager.requestPermission() },
                                        onRequestRuntime = { runtimePermLauncher.launch(it) }
                                    )
                                }
                            }
                        )
                        if (idx < requiredPerms.lastIndex) GhostGroupDivider()
                    }
                }
            }

            if (unusedPerms.isNotEmpty()) {
                SettingsSectionHeader("未使用的权限")
                SettingsGroupCard {
                    unusedPerms.forEachIndexed { idx, perm ->
                        val granted = remember(refreshTick, shizukuState, perm) {
                            PermissionChecker.isGranted(ctx, perm, shizukuState)
                        }
                        val statusText = when (perm) {
                            PermissionId.SHIZUKU -> when (shizukuState) {
                                ShizukuState.CONNECTED -> "已授权"
                                ShizukuState.PERMISSION_REQUIRED -> "未授权"
                                ShizukuState.NOT_RUNNING -> "未运行"
                                ShizukuState.BINDING -> "检测中"
                            }
                            PermissionId.BATTERY_OPTIMIZATION -> if (granted) "已允许" else "未设置"
                            else -> if (granted) "已授权" else "未授权"
                        }
                        PermissionRow(
                            title = perm.label,
                            status = statusText,
                            granted = granted,
                            warning = false,
                            onClick = {
                                if (granted) {
                                    scope.launch { snackbarHostState.showSnackbar("${perm.label}已授权") }
                                } else {
                                    PermissionChecker.openPermissionGrant(
                                        context = ctx,
                                        permission = perm,
                                        shizukuState = shizukuState,
                                        onRequestShizuku = { app.shizukuManager.requestPermission() },
                                        onRequestRuntime = { runtimePermLauncher.launch(it) }
                                    )
                                }
                            }
                        )
                        if (idx < unusedPerms.lastIndex) GhostGroupDivider()
                    }
                }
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
                    tint = if (warning) ghostWarningColor() else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    )
}
