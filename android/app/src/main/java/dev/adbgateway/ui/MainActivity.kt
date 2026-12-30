package dev.adbgateway.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.ui.onboarding.OnboardingScreen
import dev.adbgateway.ui.screens.AppFunctionsScreen
import dev.adbgateway.ui.screens.CapabilitiesScreen
import dev.adbgateway.ui.screens.ConnectScreen
import dev.adbgateway.ui.screens.DisplayScreen
import dev.adbgateway.ui.screens.HomeScreen
import dev.adbgateway.ui.screens.LanConfigScreen
import dev.adbgateway.ui.screens.PermissionsScreen
import dev.adbgateway.ui.screens.RemoteConfigScreen
import dev.adbgateway.ui.screens.SettingsScreen
import dev.adbgateway.ui.theme.DisplayTabIcon
import dev.adbgateway.ui.theme.GhostMotion
import dev.adbgateway.ui.theme.GhostTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private enum class ActiveSubPage {
    NONE,
    CONNECT,
    LAN_CONFIG,
    REMOTE_CONFIG,
    PERMISSIONS,
    CAPABILITIES,
    APP_FUNCTIONS
}

data class DisplayNavRequest(
    val displayId: Int,
    val autoTakeover: Boolean,
    val nonce: Long = System.nanoTime()
)

class MainActivity : ComponentActivity() {
    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        handlePairingDeepLink(intent)
        handleDisplayNavIntent(intent)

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
        handleDisplayNavIntent(intent)
    }

    private fun handleDisplayNavIntent(intent: Intent?) {
        val openTab = intent?.getIntExtra(EXTRA_OPEN_TAB, -1) ?: -1
        if (openTab == 1) {
            val dId = intent?.getIntExtra(EXTRA_VIRTUAL_DISPLAY_ID, -1) ?: -1
            val autoTakeover = intent?.getBooleanExtra(EXTRA_AUTO_TAKEOVER, false) ?: false
            if (autoTakeover) {
                AdbGatewayApp.instance.shizukuManager.setHumanTakeover(true)
            }
            _pendingDisplayNav.value = DisplayNavRequest(displayId = dId, autoTakeover = autoTakeover)
        }
    }

    companion object {
        const val EXTRA_OPEN_TAB = "extra_open_tab"
        const val EXTRA_VIRTUAL_DISPLAY_ID = "extra_virtual_display_id"
        const val EXTRA_AUTO_TAKEOVER = "extra_auto_takeover"

        private val _pendingDisplayNav = MutableStateFlow<DisplayNavRequest?>(null)
        val pendingDisplayNav: StateFlow<DisplayNavRequest?> = _pendingDisplayNav.asStateFlow()

        fun consumePendingDisplayNav() {
            _pendingDisplayNav.value = null
        }
    }

    private fun handlePairingDeepLink(intent: Intent?) {
        intent?.dataString?.takeIf { it.startsWith("adbgw://pair") }?.let { uri ->
            AdbGatewayApp.instance.configStore.importFromPairingText(uri).onSuccess {
                Toast.makeText(this, "已导入配置", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(this, err.message ?: "链接无效", Toast.LENGTH_SHORT).show()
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
    var activeSubPage by remember { mutableStateOf(ActiveSubPage.NONE) }
    var connectInitialTab by remember { mutableIntStateOf(0) }
    var capabilitiesInitialTab by remember { mutableIntStateOf(0) }
    var requestedDisplayId by remember { mutableStateOf<Int?>(null) }
    var displayFullscreen by remember { mutableStateOf(false) }
    val pendingNav by MainActivity.pendingDisplayNav.collectAsState()

    LaunchedEffect(pendingNav) {
        val nav = pendingNav ?: return@LaunchedEffect
        activeSubPage = ActiveSubPage.NONE
        selectedTab = 1
        if (nav.displayId > 0) {
            requestedDisplayId = nav.displayId
        }
        MainActivity.consumePendingDisplayNav()
    }

    val showOnboarding = forceOnboarding || !cfg.onboardingCompleted

    // Depth scrim over the entire receding Tab Shell (including NavigationBar) during subpage transitions
    val baseLayerScrimAlpha by animateFloatAsState(
        targetValue = if (activeSubPage != ActiveSubPage.NONE) 0.16f else 0f,
        animationSpec = tween(
            durationMillis = if (activeSubPage != ActiveSubPage.NONE) 380 else 340,
            easing = if (activeSubPage != ActiveSubPage.NONE) {
                GhostMotion.EmphasizedDecelerate
            } else {
                GhostMotion.Emphasized
            }
        ),
        label = "baseLayerScrim"
    )

    BackHandler(enabled = !showOnboarding && activeSubPage != ActiveSubPage.NONE) {
        activeSubPage = ActiveSubPage.NONE
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        AnimatedContent(
            targetState = showOnboarding,
            transitionSpec = { GhostMotion.fadeThrough() },
            label = "rootSwitch"
        ) { onboarding ->
            if (onboarding) {
                OnboardingScreen(
                    snackbarHostState = snackbarHostState,
                    onCompleted = {
                        forceOnboarding = false
                        selectedTab = 0
                    }
                )
            } else {
                // NavigationBar lives INSIDE ActiveSubPage.NONE so full-screen subpages always slide
                // strictly ABOVE the bottom bar, while the entire Tab Shell recedes with uniform scrim.
                AnimatedContent(
                    targetState = activeSubPage,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface),
                    transitionSpec = {
                        val pushing = targetState != ActiveSubPage.NONE
                        if (pushing) GhostMotion.forwardPush() else GhostMotion.backwardPop()
                    },
                    label = "subpageTransition"
                ) { page ->
                    when (page) {
                        ActiveSubPage.CONNECT -> ConnectScreen(
                            snackbarHostState = snackbarHostState,
                            initialTab = connectInitialTab,
                            onBack = { activeSubPage = ActiveSubPage.NONE }
                        )

                        ActiveSubPage.LAN_CONFIG -> LanConfigScreen(
                            snackbarHostState = snackbarHostState,
                            onBack = { activeSubPage = ActiveSubPage.NONE }
                        )

                        ActiveSubPage.REMOTE_CONFIG -> RemoteConfigScreen(
                            snackbarHostState = snackbarHostState,
                            onBack = { activeSubPage = ActiveSubPage.NONE }
                        )

                        ActiveSubPage.PERMISSIONS -> PermissionsScreen(
                            snackbarHostState = snackbarHostState,
                            onBack = { activeSubPage = ActiveSubPage.NONE }
                        )

                        ActiveSubPage.CAPABILITIES -> CapabilitiesScreen(
                            snackbarHostState = snackbarHostState,
                            initialTab = capabilitiesInitialTab,
                            onOpenAppFunctions = { activeSubPage = ActiveSubPage.APP_FUNCTIONS },
                            onBack = { activeSubPage = ActiveSubPage.NONE }
                        )

                        ActiveSubPage.APP_FUNCTIONS -> AppFunctionsScreen(
                            snackbarHostState = snackbarHostState,
                            onBack = { activeSubPage = ActiveSubPage.NONE }
                        )

                        ActiveSubPage.NONE -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .drawWithContent {
                                        drawContent()
                                        if (baseLayerScrimAlpha > 0.001f) {
                                            drawRect(Color.Black.copy(alpha = baseLayerScrimAlpha))
                                        }
                                    }
                            ) {
                                Scaffold(
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                                    bottomBar = {
                                        if (!(selectedTab == 1 && displayFullscreen)) {
                                        NavigationBar {
                                            NavigationBarItem(
                                                selected = selectedTab == 0,
                                                onClick = { selectedTab = 0 },
                                                icon = { Icon(Icons.Rounded.Home, contentDescription = "主页") },
                                                label = { Text("主页") }
                                            )

                                            NavigationBarItem(
                                                selected = selectedTab == 1,
                                                onClick = { selectedTab = 1 },
                                                icon = { DisplayTabIcon(color = LocalContentColor.current) },
                                                label = { Text("虚拟屏") }
                                            )

                                            NavigationBarItem(
                                                selected = selectedTab == 2,
                                                onClick = { selectedTab = 2 },
                                                icon = { Icon(Icons.Rounded.Settings, contentDescription = "设置") },
                                                label = { Text("设置") }
                                            )
                                        }
                                        }
                                    }
                                ) { pad ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(pad)
                                    ) {
                                        AnimatedContent(
                                            targetState = selectedTab,
                                            transitionSpec = { GhostMotion.fadeThrough() },
                                            label = "tabSwitch"
                                        ) { tab ->
                                            when (tab) {
                                                0 -> HomeScreen(
                                                    snackbarHostState = snackbarHostState,
                                                    onOpenConnect = { initial ->
                                                        connectInitialTab = initial
                                                        activeSubPage = ActiveSubPage.CONNECT
                                                    },
                                                    onOpenLanConfig = { activeSubPage = ActiveSubPage.LAN_CONFIG },
                                                    onOpenRemoteConfig = { activeSubPage = ActiveSubPage.REMOTE_CONFIG },
                                                    onOpenPermissions = { activeSubPage = ActiveSubPage.PERMISSIONS },
                                                    onOpenCapabilities = { initial ->
                                                        capabilitiesInitialTab = initial
                                                        activeSubPage = ActiveSubPage.CAPABILITIES
                                                    }
                                                )

                                                1 -> DisplayScreen(
                                                    snackbarHostState = snackbarHostState,
                                                    requestedDisplayId = requestedDisplayId,
                                                    onConsumeRequestedDisplay = { requestedDisplayId = null },
                                                    onFullscreenChanged = { displayFullscreen = it }
                                                )

                                                else -> SettingsScreen(
                                                    snackbarHostState = snackbarHostState,
                                                    onOpenPermissions = { activeSubPage = ActiveSubPage.PERMISSIONS },
                                                    onOpenCapabilities = {
                                                        capabilitiesInitialTab = 0
                                                        activeSubPage = ActiveSubPage.CAPABILITIES
                                                    },
                                                    onOpenAppFunctions = { activeSubPage = ActiveSubPage.APP_FUNCTIONS },
                                                    onReopenOnboarding = { forceOnboarding = true }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
