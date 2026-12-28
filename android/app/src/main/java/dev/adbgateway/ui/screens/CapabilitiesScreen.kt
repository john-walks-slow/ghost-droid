package dev.adbgateway.ui.screens

import android.content.pm.PackageManager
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.ui.theme.CapabilityIcon
import dev.adbgateway.ui.theme.GhostGroupDivider
import dev.adbgateway.ui.theme.SettingsGroupCard
import kotlinx.coroutines.launch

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
    val scope = rememberCoroutineScope()
    val cfg by app.configStore.config.collectAsState()

    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    var pendingPermCap by remember { mutableStateOf<Pair<CapabilityId, Boolean>?>(null) }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val pending = pendingPermCap
        pendingPermCap = null
        if (pending != null) {
            val (cap, isApi) = pending
            val granted = results.values.all { it }
            if (granted) {
                if (isApi) app.configStore.setApiCapability(cap, true)
                else app.configStore.setCapability(cap, true)
            } else {
                scope.launch { snackbarHostState.showSnackbar("未授予所需权限") }
            }
        }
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

                        ListItem(
                            modifier = if (cap == CapabilityId.APP_FUNCTIONS && !isApiTab) {
                                Modifier.clickable(onClick = onOpenAppFunctions)
                            } else {
                                Modifier
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = {
                                CapabilityIcon(
                                    capability = cap,
                                    enabled = checked,
                                    tint = when {
                                        !available -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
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
                                Text(
                                    text = if (!cap.isAvailableOnDevice()) "需要 Android 16" else cap.subtitle,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            trailingContent = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (cap == CapabilityId.APP_FUNCTIONS && !isApiTab) {
                                        TextButton(onClick = onOpenAppFunctions) {
                                            Text("调试")
                                        }
                                    }
                                    Switch(
                                        checked = checked,
                                        enabled = available,
                                        onCheckedChange = { wantOn ->
                                            if (!available) return@Switch
                                            val missing = cap.androidPermissions.filter { perm ->
                                                ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED
                                            }
                                            if (wantOn && missing.isNotEmpty()) {
                                                pendingPermCap = cap to isApiTab
                                                permLauncher.launch(missing.toTypedArray())
                                            } else if (isApiTab) {
                                                app.configStore.setApiCapability(cap, wantOn)
                                            } else {
                                                app.configStore.setCapability(cap, wantOn)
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
