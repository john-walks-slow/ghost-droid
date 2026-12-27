package dev.adbgateway.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.ui.onboarding.OnboardingScreen
import dev.adbgateway.ui.screens.DisplayScreen
import dev.adbgateway.ui.screens.HomeScreen
import dev.adbgateway.ui.screens.SettingsScreen
import dev.adbgateway.ui.theme.DisplayTabIcon
import dev.adbgateway.ui.theme.GhostColors
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.GhostTheme

class MainActivity : ComponentActivity() {
    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.parseColor("#0B0F17")),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.parseColor("#0B0F17"))
        )
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        handlePairingDeepLink(intent)

        setContent {
            GhostTheme {
                GhostDroidRoot()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairingDeepLink(intent)
    }

    private fun handlePairingDeepLink(intent: Intent?) {
        intent?.dataString?.takeIf { it.startsWith("adbgw://pair") }?.let { uri ->
            AdbGatewayApp.instance.configStore.importFromPairingText(uri).onSuccess {
                Toast.makeText(this, "已导入配对配置: ${it.deviceName}", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(this, err.message ?: "配对链接无效", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
private fun GhostDroidRoot() {
    val app = AdbGatewayApp.instance
    val cfg by app.configStore.config.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    var selectedTab by remember { mutableIntStateOf(0) }
    var forceOnboarding by remember { mutableStateOf(false) }
    var autoExpandLogs by remember { mutableStateOf(false) }

    val showOnboarding = forceOnboarding || !cfg.onboardingCompleted

    Crossfade(
        targetState = showOnboarding,
        animationSpec = tween(260),
        label = "rootSwitch"
    ) { onboarding ->
        if (onboarding) {
            Scaffold(
                containerColor = GhostColors.SurfaceBase,
                snackbarHost = {
                    SnackbarHost(snackbarHostState) { data ->
                        Snackbar(
                            snackbarData = data,
                            containerColor = GhostColors.SurfaceContainerHigh,
                            contentColor = GhostColors.TextPrimary,
                            shape = GhostShapes.Pill
                        )
                    }
                }
            ) { pad ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(GhostColors.SurfaceBase)
                        .padding(pad)
                ) {
                    OnboardingScreen(
                        snackbarHostState = snackbarHostState,
                        onCompleted = {
                            forceOnboarding = false
                            selectedTab = 0
                        }
                    )
                }
            }
        } else {
            Scaffold(
                containerColor = GhostColors.SurfaceBase,
                snackbarHost = {
                    SnackbarHost(snackbarHostState) { data ->
                        Snackbar(
                            snackbarData = data,
                            containerColor = GhostColors.SurfaceContainerHigh,
                            contentColor = GhostColors.TextPrimary,
                            shape = GhostShapes.Pill
                        )
                    }
                },
                bottomBar = {
                    NavigationBar(
                        containerColor = GhostColors.SurfaceContainer,
                        tonalElevation = 0.dp
                    ) {
                        val navColors = NavigationBarItemDefaults.colors(
                            selectedIconColor = GhostColors.Primary,
                            selectedTextColor = GhostColors.Primary,
                            unselectedIconColor = GhostColors.TextSecondary,
                            unselectedTextColor = GhostColors.TextSecondary,
                            indicatorColor = GhostColors.Primary.copy(alpha = 0.16f)
                        )

                        NavigationBarItem(
                            selected = selectedTab == 0,
                            onClick = { selectedTab = 0 },
                            icon = { Icon(Icons.Rounded.Home, contentDescription = "总览") },
                            label = {
                                Text(
                                    text = "总览",
                                    fontSize = 11.sp,
                                    fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            colors = navColors
                        )

                        NavigationBarItem(
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                            icon = {
                                DisplayTabIcon(
                                    color = if (selectedTab == 1) GhostColors.Primary else GhostColors.TextSecondary
                                )
                            },
                            label = {
                                Text(
                                    text = "虚拟屏",
                                    fontSize = 11.sp,
                                    fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            colors = navColors
                        )

                        NavigationBarItem(
                            selected = selectedTab == 2,
                            onClick = { selectedTab = 2 },
                            icon = { Icon(Icons.Rounded.Settings, contentDescription = "设置") },
                            label = {
                                Text(
                                    text = "设置",
                                    fontSize = 11.sp,
                                    fontWeight = if (selectedTab == 2) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            colors = navColors
                        )
                    }
                }
            ) { pad ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(GhostColors.SurfaceBase)
                        .padding(pad)
                ) {
                    Crossfade(
                        targetState = selectedTab,
                        animationSpec = tween(200),
                        label = "tabSwitch"
                    ) { tab ->
                        when (tab) {
                            0 -> HomeScreen(
                                snackbarHostState = snackbarHostState,
                                onNavigateToDisplay = { selectedTab = 1 },
                                onNavigateToSettingsLogs = {
                                    autoExpandLogs = true
                                    selectedTab = 2
                                }
                            )

                            1 -> DisplayScreen(snackbarHostState = snackbarHostState)

                            else -> SettingsScreen(
                                snackbarHostState = snackbarHostState,
                                autoExpandLogs = autoExpandLogs,
                                onLogsExpandedConsumed = { autoExpandLogs = false },
                                onReopenOnboarding = { forceOnboarding = true }
                            )
                        }
                    }
                }
            }
        }
    }
}
