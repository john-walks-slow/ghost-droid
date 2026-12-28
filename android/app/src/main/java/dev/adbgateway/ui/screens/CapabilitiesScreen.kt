package dev.adbgateway.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.config.PermissionId
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.CapabilityIcon
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.SettingsGroupCard
import dev.adbgateway.ui.theme.ghostWarningColor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CapabilitiesScreen(
    snackbarHostState: SnackbarHostState,
    initialTab: Int = 0,
    onOpenAppFunctions: () -> Unit,
    onBack: () -> Unit
) {
    val app = AdbGatewayApp.instance
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cfg by app.configStore.config.collectAsState()
    val shizukuState by app.shizukuManager.state.collectAsState()

    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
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

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshTick++
    }

    val isApiTab = selectedTab == 1
    val enabledCount = if (isApiTab) cfg.apiCapabilities.enabledCount() else cfg.capabilities.enabledCount()
    val totalCount = CapabilityId.entries.size

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("能力")
                        Text(
                            text = "已开放 $enabledCount / $totalCount 项",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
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
        ) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("MCP") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("REST API") }
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val capabilities = CapabilityId.entries

                SettingsGroupCard {
                    capabilities.forEachIndexed { index, cap ->
                        val available = cap.isAvailableOnDevice() && cap.tools.isNotEmpty()
                        val checked = available && if (isApiTab) {
                            cfg.apiCapabilities.isEnabled(cap)
                        } else {
                            cfg.capabilities.isEnabled(cap)
                        }
                        val missingPerms = remember(refreshTick, shizukuState, cap) {
                            PermissionChecker.missingForCapability(ctx, cap, shizukuState)
                        }
                        val isCheckingShizuku = shizukuState == ShizukuState.BINDING &&
                            missingPerms.size == 1 &&
                            missingPerms.first() == PermissionId.SHIZUKU
                        val showMissingWarning = checked && missingPerms.isNotEmpty() && !isCheckingShizuku

                        val missingText = if (showMissingWarning) {
                            val first = missingPerms.first()
                            when {
                                first == PermissionId.SHIZUKU && shizukuState == ShizukuState.NOT_RUNNING -> "Shizuku 未运行，点击授权"
                                first == PermissionId.SHIZUKU && shizukuState == ShizukuState.PERMISSION_REQUIRED -> "Shizuku 未授权，点击授权"
                                else -> "缺少 ${missingPerms.joinToString("、") { it.label }}，点击授权"
                            }
                        } else {
                            null
                        }

                        val rowClick: (() -> Unit)? = when {
                            showMissingWarning -> {
                                {
                                    PermissionChecker.openPermissionGrant(
                                        context = ctx,
                                        permission = missingPerms.first(),
                                        shizukuState = shizukuState,
                                        onRequestShizuku = { app.shizukuManager.requestPermission() },
                                        onRequestRuntime = { permLauncher.launch(it) }
                                    )
                                }
                            }
                            cap == CapabilityId.APP_FUNCTIONS -> onOpenAppFunctions
                            else -> null
                        }

                        ListItem(
                            modifier = if (rowClick != null) Modifier.clickable(onClick = rowClick) else Modifier,
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = {
                                CapabilityIcon(
                                    capability = cap,
                                    enabled = checked,
                                    tint = when {
                                        !available -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                        showMissingWarning -> ghostWarningColor()
                                        checked -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            },
                            headlineContent = {
                                Text(
                                    text = cap.displayName,
                                    color = if (available) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            },
                            supportingContent = {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = if (!cap.isAvailableOnDevice()) "需要 Android 16" else cap.subtitle,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (missingText != null) {
                                        Text(
                                            text = missingText,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = ghostWarningColor()
                                        )
                                    }
                                }
                            },
                            trailingContent = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (cap == CapabilityId.APP_FUNCTIONS) {
                                        TextButton(onClick = onOpenAppFunctions) {
                                            Text("调试")
                                        }
                                    }
                                    Switch(
                                        checked = checked,
                                        enabled = available,
                                        onCheckedChange = { wantOn ->
                                            if (!available) return@Switch
                                            // Always honor the toggle; missing permissions highlight in amber
                                            if (isApiTab) {
                                                app.configStore.setApiCapability(cap, wantOn)
                                            } else {
                                                app.configStore.setCapability(cap, wantOn)
                                            }
                                            if (wantOn && missingPerms.isNotEmpty()) {
                                                PermissionChecker.openPermissionGrant(
                                                    context = ctx,
                                                    permission = missingPerms.first(),
                                                    shizukuState = shizukuState,
                                                    onRequestShizuku = { app.shizukuManager.requestPermission() },
                                                    onRequestRuntime = { permLauncher.launch(it) }
                                                )
                                            }
                                        }
                                    )
                                }
                            }
                        )
                        if (index < capabilities.lastIndex) {
                            GhostGroupDivider()
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
            }
        }
    }
}
