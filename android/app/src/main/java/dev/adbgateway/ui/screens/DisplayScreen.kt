package dev.adbgateway.ui.screens

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
    onConsumeRequestedDisplay: () -> Unit = {},
    onFullscreenChanged: (Boolean) -> Unit = {}
) {
    val app = AdbGatewayApp.instance
    val scope = rememberCoroutineScope()

    val shizukuState by app.shizukuManager.state.collectAsState()
    val humanTakeover by app.shizukuManager.humanTakeover.collectAsState()

    var displays by remember { mutableStateOf<List<VirtualDisplayInfo>>(emptyList()) }
    var selectedDisplayId by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(false) }
    var dropdownExpanded by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }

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

    LaunchedEffect(activeDisplay?.displayId) {
        if (activeDisplay == null) {
            isFullscreen = false
        }
    }

    LaunchedEffect(isFullscreen) {
        onFullscreenChanged(isFullscreen)
    }

    DisposableEffect(Unit) {
        onDispose {
            onFullscreenChanged(false)
        }
    }

    BackHandler(enabled = isFullscreen) {
        isFullscreen = false
    }

    // Lifecycle-aware PiP re-appearance whenever leaving DisplayScreen (e.g. pressing Home)
    if (activeDisplay != null) {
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
    }

    fun createNewDisplay() {
        scope.launch {
            loading = true
            snackbarHostState.currentSnackbarData?.dismiss()
            val progressJob = launch { snackbarHostState.showSnackbar("正在创建虚拟屏…") }
            val result = app.shizukuManager.ensureDefaultVirtualDisplay()
            progressJob.cancel()
            snackbarHostState.currentSnackbarData?.dismiss()
            result
                .onSuccess { created ->
                    val list = runCatching { app.shizukuManager.listVirtualDisplaysParsed() }.getOrDefault(emptyList())
                    displays = list
                    selectedDisplayId = created.displayId
                    loading = false
                    snackbarHostState.showSnackbar("虚拟屏 #${created.displayId} 已就绪")
                }
                .onFailure { err ->
                    loading = false
                    snackbarHostState.showSnackbar("创建失败: ${err.message}")
                }
        }
    }

    fun destroyActiveDisplay(idToDestroy: Int) {
        scope.launch {
            loading = true
            isFullscreen = false
            snackbarHostState.currentSnackbarData?.dismiss()
            val progressJob = launch { snackbarHostState.showSnackbar("正在销毁虚拟屏 #$idToDestroy…") }
            app.shizukuManager.setHumanTakeover(false)
            app.shizukuManager.detachPreviewSurface(idToDestroy)
            app.virtualDisplayPipManager.dismissIfShowing(idToDestroy)
            val ok = app.shizukuManager.destroyVirtualDisplay(idToDestroy)
            val list = runCatching { app.shizukuManager.listVirtualDisplaysParsed() }.getOrDefault(emptyList())
            displays = list
            if (selectedDisplayId == null || list.none { it.displayId == selectedDisplayId }) {
                selectedDisplayId = list.firstOrNull()?.displayId
            }
            loading = false
            progressJob.cancel()
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                if (ok) "已销毁虚拟屏 #$idToDestroy" else "销毁虚拟屏失败"
            )
        }
    }

    if (isFullscreen && activeDisplay != null) {
        // Immersive fullscreen viewer with translucent M3 floating overlay controls
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            VirtualDisplayViewport(
                activeDisplay = activeDisplay,
                humanTakeover = humanTakeover,
                cornerRadiusDp = 0,
                modifier = Modifier.fillMaxSize()
            )

            // Top overlay bar: left takeover/status pill, right exit-fullscreen button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (humanTakeover) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f)
                    } else {
                        Color(0xB3141923)
                    },
                    onClick = { app.shizukuManager.setHumanTakeover(!humanTakeover) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "#${activeDisplay.displayId} · ${if (humanTakeover) "接管中（点此归还 AI）" else "查看中（点此接管）"}",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (humanTakeover) MaterialTheme.colorScheme.onPrimaryContainer else Color.White
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = Color(0xB3141923),
                    onClick = { isFullscreen = false }
                ) {
                    Box(
                        modifier = Modifier.size(38.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        FullscreenToggleIcon(exit = true, color = Color.White)
                    }
                }
            }

            // Bottom floating nav pill (Back / Home / Recents)
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp),
                shape = CircleShape,
                color = Color(0xB3141923)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(onClick = { app.shizukuManager.injectKeyEvent(activeDisplay.displayId, 4) }) {
                        NavBackIcon(color = Color.White)
                    }
                    IconButton(onClick = { app.shizukuManager.injectKeyEvent(activeDisplay.displayId, 3) }) {
                        NavHomeIcon(color = Color.White)
                    }
                    IconButton(onClick = { app.shizukuManager.injectKeyEvent(activeDisplay.displayId, 187) }) {
                        NavRecentsIcon(color = Color.White)
                    }
                }
            }
        }
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    if (activeDisplay != null) {
                        Box {
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { dropdownExpanded = true }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "${activeDisplay.name.ifBlank { "VD" }} #${activeDisplay.displayId}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.ArrowDropDown,
                                        contentDescription = "切换或管理虚拟屏",
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Text(
                                    text = "${activeDisplay.width}×${activeDisplay.height} @ ${activeDisplay.densityDpi}dpi",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            DropdownMenu(
                                expanded = dropdownExpanded,
                                onDismissRequest = { dropdownExpanded = false }
                            ) {
                                displays.forEach { vd ->
                                    val selected = vd.displayId == activeDisplay.displayId
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    text = "${vd.name.ifBlank { "VD" }} #${vd.displayId}",
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                                Text(
                                                    text = "${vd.width}×${vd.height} @ ${vd.densityDpi}dpi",
                                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        },
                                        leadingIcon = {
                                            if (selected) {
                                                Icon(Icons.Rounded.Check, contentDescription = null)
                                            } else {
                                                DisplayTabIcon(
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        },
                                        onClick = {
                                            selectedDisplayId = vd.displayId
                                            dropdownExpanded = false
                                        }
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("创建虚拟屏") },
                                    leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                                    onClick = {
                                        dropdownExpanded = false
                                        createNewDisplay()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "销毁 #${activeDisplay.displayId}",
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    onClick = {
                                        dropdownExpanded = false
                                        destroyActiveDisplay(activeDisplay.displayId)
                                    }
                                )
                            }
                        }
                    } else {
                        Text("虚拟屏")
                    }
                },
                actions = {
                    IconButton(onClick = { refreshDisplays() }) {
                        if (loading) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "刷新")
                        }
                    }
                    if (activeDisplay != null) {
                        IconButton(onClick = { isFullscreen = true }) {
                            FullscreenToggleIcon(exit = false, color = MaterialTheme.colorScheme.onSurface)
                        }
                    } else {
                        FilledTonalButton(
                            onClick = { createNewDisplay() },
                            enabled = shizukuState == ShizukuState.CONNECTED && !loading,
                            modifier = Modifier.padding(end = 12.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("创建")
                        }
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
                            onClick = {
                                app.shizukuManager.setHumanTakeover(!humanTakeover)
                            }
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
                        Text(text = "需先授权 Shizuku", style = MaterialTheme.typography.titleMedium)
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
                        Text(text = "当前没有活跃的虚拟屏", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "点击右上角「创建」开启隔离的 AI 操作空间。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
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

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    VirtualDisplayViewport(
                        activeDisplay = activeDisplay,
                        humanTakeover = humanTakeover,
                        cornerRadiusDp = 16,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(10.dp)
                    )
                }
            }
        }
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun VirtualDisplayViewport(
    activeDisplay: VirtualDisplayInfo,
    humanTakeover: Boolean,
    cornerRadiusDp: Int,
    modifier: Modifier = Modifier
) {
    val app = AdbGatewayApp.instance
    val ratio = (activeDisplay.width.toFloat() / activeDisplay.height.coerceAtLeast(1).toFloat())
        .coerceIn(0.4f, 2.2f)
    val latestDisplay by rememberUpdatedState(activeDisplay)
    val latestTakeover by rememberUpdatedState(humanTakeover)

    BoxWithConstraints(
        modifier = modifier,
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
                .clip(RoundedCornerShape(cornerRadiusDp.dp))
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

@Composable
private fun FullscreenToggleIcon(
    exit: Boolean,
    color: Color,
    modifier: Modifier = Modifier.size(20.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.095f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = w * 0.16f
        val arm = w * 0.24f
        val path = Path().apply {
            if (!exit) {
                // Outward corners (expand / maximize)
                moveTo(p, p + arm); lineTo(p, p); lineTo(p + arm, p)
                moveTo(w - p - arm, p); lineTo(w - p, p); lineTo(w - p, p + arm)
                moveTo(p, h - p - arm); lineTo(p, h - p); lineTo(p + arm, h - p)
                moveTo(w - p - arm, h - p); lineTo(w - p, h - p); lineTo(w - p, h - p - arm)
            } else {
                // Inward corners (collapse / exit fullscreen)
                val i = w * 0.36f
                moveTo(p, i); lineTo(i, i); lineTo(i, p)
                moveTo(w - p, i); lineTo(w - i, i); lineTo(w - i, p)
                moveTo(p, h - i); lineTo(i, h - i); lineTo(i, h - p)
                moveTo(w - p, h - i); lineTo(w - i, h - i); lineTo(w - i, h - p)
            }
        }
        drawPath(path = path, color = color, style = stroke)
    }
}
