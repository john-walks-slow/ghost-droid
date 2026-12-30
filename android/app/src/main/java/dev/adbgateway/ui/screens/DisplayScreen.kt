package dev.adbgateway.ui.screens

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.shizuku.VirtualDisplayInfo
import dev.adbgateway.ui.theme.DisplayTabIcon
import dev.adbgateway.ui.theme.GhostMotion
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.NavBackIcon
import dev.adbgateway.ui.theme.NavHomeIcon
import dev.adbgateway.ui.theme.NavRecentsIcon
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("ClickableViewAccessibility")
@Composable
fun DisplayScreen(
    snackbarHostState: SnackbarHostState,
    requestedDisplayId: Int? = null,
    onConsumeRequestedDisplay: () -> Unit = {}
) {
    val app = AdbGatewayApp.instance
    val scope = rememberCoroutineScope()

    val shizukuState by app.shizukuManager.state.collectAsState()
    val humanTakeover by app.shizukuManager.humanTakeover.collectAsState()

    var displays by remember { mutableStateOf<List<VirtualDisplayInfo>>(emptyList()) }
    var selectedDisplayId by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(false) }

    fun refreshDisplays() {
        if (shizukuState != ShizukuState.CONNECTED) {
            displays = emptyList()
            selectedDisplayId = null
            return
        }
        scope.launch {
            loading = true
            val list = runCatching { app.shizukuManager.listVirtualDisplaysParsed() }.getOrDefault(emptyList())
            displays = list
            if (selectedDisplayId == null || list.none { it.displayId == selectedDisplayId }) {
                selectedDisplayId = list.firstOrNull()?.displayId
            }
            loading = false
        }
    }

    LaunchedEffect(shizukuState) {
        refreshDisplays()
    }

    LaunchedEffect(requestedDisplayId) {
        val reqId = requestedDisplayId ?: return@LaunchedEffect
        selectedDisplayId = reqId
        refreshDisplays()
        onConsumeRequestedDisplay()
    }

    val activeDisplay = displays.firstOrNull { it.displayId == selectedDisplayId } ?: displays.firstOrNull()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("虚拟屏")
                        if (activeDisplay != null) {
                            Text(
                                text = "#${activeDisplay.displayId} · ${activeDisplay.width}×${activeDisplay.height} @ ${activeDisplay.densityDpi}dpi",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { refreshDisplays() }) {
                        if (loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "刷新")
                        }
                    }
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                loading = true
                                app.shizukuManager.ensureDefaultVirtualDisplay()
                                    .onSuccess { created ->
                                        snackbarHostState.showSnackbar("已创建/就绪虚拟屏 #${created.displayId}")
                                        refreshDisplays()
                                        selectedDisplayId = created.displayId
                                    }
                                    .onFailure { err ->
                                        snackbarHostState.showSnackbar("创建失败: ${err.message}")
                                        loading = false
                                    }
                            }
                        },
                        enabled = shizukuState == ShizukuState.CONNECTED && !loading,
                        modifier = Modifier.padding(end = 12.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("创建")
                    }
                }
            )
        },
        bottomBar = {
            if (activeDisplay != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        FilledTonalButton(
                            onClick = { app.shizukuManager.setHumanTakeover(!humanTakeover) }
                        ) {
                            Text(if (humanTakeover) "归还给 AI" else "接管操作")
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            IconButton(
                                onClick = { app.shizukuManager.injectKeyEvent(activeDisplay.displayId, 4) }
                            ) {
                                NavBackIcon(color = MaterialTheme.colorScheme.onSurface)
                            }
                            IconButton(
                                onClick = { app.shizukuManager.injectKeyEvent(activeDisplay.displayId, 3) }
                            ) {
                                NavHomeIcon(color = MaterialTheme.colorScheme.onSurface)
                            }
                            IconButton(
                                onClick = { app.shizukuManager.injectKeyEvent(activeDisplay.displayId, 187) }
                            ) {
                                NavRecentsIcon(color = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Virtual Display selector chips
            if (displays.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    displays.forEach { vd ->
                        val isSelected = vd.displayId == activeDisplay?.displayId
                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedDisplayId = vd.displayId },
                            label = {
                                Text(
                                    text = "${vd.name.ifBlank { "VD" }} #${vd.displayId}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace)
                                )
                            }
                        )
                    }
                    if (activeDisplay != null) {
                        TextButton(
                            onClick = {
                                val idToDestroy = activeDisplay.displayId
                                scope.launch {
                                    app.shizukuManager.setHumanTakeover(false)
                                    app.shizukuManager.detachPreviewSurface(idToDestroy)
                                    val ok = app.shizukuManager.destroyVirtualDisplay(idToDestroy)
                                    snackbarHostState.showSnackbar(
                                        if (ok) "已销毁虚拟屏 #$idToDestroy" else "销毁虚拟屏失败"
                                    )
                                    refreshDisplays()
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "销毁",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("销毁", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            if (shizukuState != ShizukuState.CONNECTED) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = GhostShapes.GroupCard,
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp, horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        DisplayTabIcon(
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = "需先授权 Shizuku",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "连接 Shizuku 后即可创建虚拟屏并开启实时预览。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = { app.shizukuManager.requestPermission() }) {
                            Text("请求授权")
                        }
                    }
                }
            } else if (activeDisplay == null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = GhostShapes.GroupCard,
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp, horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        DisplayTabIcon(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = "当前没有活跃的虚拟屏",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "点击右上角「创建」开启隔离的 AI 操作空间。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                // Subtle takeover banner (tonal tertiaryContainer, zero glowing border)
                AnimatedVisibility(visible = humanTakeover, enter = GhostMotion.expandEnter(), exit = GhostMotion.collapseExit()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = GhostShapes.InnerCard,
                        color = MaterialTheme.colorScheme.tertiaryContainer
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "已开启人类接管 · AI 操作已暂停",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Text(
                                text = "触控直通",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }

                // Aspect-ratio preserved SurfaceView preview inside clean 24.dp tonal container
                val ratio = (activeDisplay.width.toFloat() / activeDisplay.height.coerceAtLeast(1).toFloat())
                    .coerceIn(0.4f, 2.2f)

                val latestDisplay by rememberUpdatedState(activeDisplay)
                val latestTakeover by rememberUpdatedState(humanTakeover)

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner, activeDisplay.displayId) {
                    val vdId = activeDisplay.displayId
                    if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        app.virtualDisplayPipManager.setFullscreenPreviewDisplayId(vdId)
                    }
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_RESUME -> {
                                app.virtualDisplayPipManager.setFullscreenPreviewDisplayId(vdId)
                            }
                            Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                                app.virtualDisplayPipManager.setFullscreenPreviewDisplayId(null)
                            }
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                        app.virtualDisplayPipManager.setFullscreenPreviewDisplayId(null)
                        app.shizukuManager.detachPreviewSurface(vdId)
                    }
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val containerRatio = if (maxHeight > 0.dp) maxWidth / maxHeight else ratio
                        val previewModifier = if (containerRatio > ratio) {
                            Modifier
                                .fillMaxHeight()
                                .aspectRatio(ratio, matchHeightConstraintsFirst = true)
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(ratio, matchHeightConstraintsFirst = false)
                        }
                        Box(
                            modifier = previewModifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.Black)
                        ) {
                            key(activeDisplay.displayId, activeDisplay.width, activeDisplay.height) {
                                AndroidView(
                                    modifier = Modifier.fillMaxSize(),
                                    update = { surfaceView ->
                                        surfaceView.holder.setFixedSize(
                                            activeDisplay.width.coerceAtLeast(1),
                                            activeDisplay.height.coerceAtLeast(1)
                                        )
                                    },
                                    factory = { context ->
                                        SurfaceView(context).apply {
                                            var currentDownTime = 0L
                                            holder.setFixedSize(
                                                activeDisplay.width.coerceAtLeast(1),
                                                activeDisplay.height.coerceAtLeast(1)
                                            )
                                            holder.addCallback(object : SurfaceHolder.Callback {
                                                override fun surfaceCreated(holder: SurfaceHolder) {
                                                    val vd = latestDisplay
                                                    holder.setFixedSize(
                                                        vd.width.coerceAtLeast(1),
                                                        vd.height.coerceAtLeast(1)
                                                    )
                                                    app.shizukuManager.attachPreviewSurface(
                                                        vd.displayId,
                                                        holder.surface,
                                                        vd.width,
                                                        vd.height
                                                    )
                                                }

                                                override fun surfaceChanged(
                                                    holder: SurfaceHolder,
                                                    format: Int,
                                                    width: Int,
                                                    height: Int
                                                ) {
                                                    val vd = latestDisplay
                                                    app.shizukuManager.attachPreviewSurface(
                                                        vd.displayId,
                                                        holder.surface,
                                                        vd.width,
                                                        vd.height
                                                    )
                                                }

                                                override fun surfaceDestroyed(holder: SurfaceHolder) {
                                                    app.shizukuManager.detachPreviewSurface(latestDisplay.displayId)
                                                }
                                            })
                                        setOnTouchListener { view, event ->
                                            if (!latestTakeover) return@setOnTouchListener false
                                            val vd = latestDisplay
                                            val vw = view.width.coerceAtLeast(1).toFloat()
                                            val vh = view.height.coerceAtLeast(1).toFloat()
                                            val dx = (event.x / vw).coerceIn(0f, 1f) * vd.width
                                            val dy = (event.y / vh).coerceIn(0f, 1f) * vd.height
                                            when (event.actionMasked) {
                                                MotionEvent.ACTION_DOWN -> {
                                                    currentDownTime = event.eventTime
                                                    app.shizukuManager.injectTouchEvent(
                                                        vd.displayId,
                                                        MotionEvent.ACTION_DOWN,
                                                        dx,
                                                        dy,
                                                        currentDownTime,
                                                        event.eventTime
                                                    )
                                                    true
                                                }

                                                MotionEvent.ACTION_MOVE -> {
                                                    app.shizukuManager.injectTouchEvent(
                                                        vd.displayId,
                                                        MotionEvent.ACTION_MOVE,
                                                        dx,
                                                        dy,
                                                        currentDownTime,
                                                        event.eventTime
                                                    )
                                                    true
                                                }

                                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                                    app.shizukuManager.injectTouchEvent(
                                                        vd.displayId,
                                                        event.actionMasked,
                                                        dx,
                                                        dy,
                                                        currentDownTime,
                                                        event.eventTime
                                                    )
                                                    true
                                                }

                                                else -> false
                                            }
                                        }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
