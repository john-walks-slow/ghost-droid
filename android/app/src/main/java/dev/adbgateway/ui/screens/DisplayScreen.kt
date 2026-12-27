package dev.adbgateway.ui.screens

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.adbgateway.AdbGatewayApp
import dev.adbgateway.shizuku.ShizukuManager
import dev.adbgateway.shizuku.VirtualDisplayInfo
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.ui.theme.DisplayTabIcon
import dev.adbgateway.ui.theme.GhostColors
import dev.adbgateway.ui.theme.GhostSectionCard
import dev.adbgateway.ui.theme.GhostShapes
import dev.adbgateway.ui.theme.GhostStatusPill
import dev.adbgateway.ui.theme.NavBackIcon
import dev.adbgateway.ui.theme.NavHomeIcon
import dev.adbgateway.ui.theme.NavRecentsIcon
import kotlinx.coroutines.launch

@SuppressLint("ClickableViewAccessibility")
@Composable
fun DisplayScreen(snackbarHostState: SnackbarHostState) {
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

    val activeDisplay = displays.firstOrNull { it.displayId == selectedDisplayId } ?: displays.firstOrNull()

    val frameBorderColor by animateColorAsState(
        targetValue = if (humanTakeover && activeDisplay != null) GhostColors.Amber else GhostColors.SurfaceStroke,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "frameBorder"
    )
    val frameBorderWidth by animateDpAsState(
        targetValue = if (humanTakeover && activeDisplay != null) 2.5.dp else 1.dp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "frameBorderWidth"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header + actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "虚拟屏控制台",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = GhostColors.TextPrimary
                )
                Text(
                    text = if (activeDisplay != null) {
                        "#${activeDisplay.displayId} · ${activeDisplay.width}×${activeDisplay.height} @ ${activeDisplay.densityDpi}dpi"
                    } else {
                        "30fps 零拷贝 Surface 预览"
                    },
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = GhostColors.TextSecondary
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = { refreshDisplays() }) {
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = GhostColors.Primary
                        )
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = GhostColors.TextPrimary)
                    }
                }
                Button(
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
                    shape = GhostShapes.Pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GhostColors.Primary,
                        contentColor = GhostColors.OnPrimary
                    )
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("创建虚拟屏", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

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
                        shape = GhostShapes.Pill,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = GhostColors.Primary.copy(alpha = 0.2f),
                            selectedLabelColor = GhostColors.Primary,
                            containerColor = GhostColors.SurfaceContainer,
                            labelColor = GhostColors.TextSecondary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = GhostColors.SurfaceStroke,
                            selectedBorderColor = GhostColors.Primary.copy(alpha = 0.6f)
                        ),
                        label = {
                            Text(
                                text = "${vd.name.ifBlank { "VD" }} #${vd.displayId}",
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    )
                }
                if (activeDisplay != null) {
                    OutlinedButton(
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
                        },
                        shape = GhostShapes.Pill,
                        border = BorderStroke(1.dp, GhostColors.Error.copy(alpha = 0.45f))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "销毁",
                            tint = GhostColors.Error,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("销毁", fontSize = 12.sp, color = GhostColors.Error)
                    }
                }
            }
        }

        // Main preview area
        if (shizukuState != ShizukuState.CONNECTED) {
            GhostSectionCard {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DisplayTabIcon(color = GhostColors.TextMuted, modifier = Modifier.size(40.dp))
                        Text("需先授权 Shizuku", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = GhostColors.TextPrimary)
                        Text(
                            text = "连接 Shizuku 后即可创建后台虚拟屏并开启实时触控预览。",
                            fontSize = 12.sp,
                            color = GhostColors.TextSecondary
                        )
                        Button(
                            onClick = { app.shizukuManager.requestPermission() },
                            shape = GhostShapes.Pill,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = GhostColors.Primary,
                                contentColor = GhostColors.OnPrimary
                            )
                        ) {
                            Text("请求授权", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else if (activeDisplay == null) {
            GhostSectionCard {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DisplayTabIcon(color = GhostColors.Primary.copy(alpha = 0.7f), modifier = Modifier.size(42.dp))
                        Text("当前没有活跃的虚拟屏", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = GhostColors.TextPrimary)
                        Text(
                            text = "点击右上角「创建虚拟屏」开启隔离的 AI 操作空间。",
                            fontSize = 12.sp,
                            color = GhostColors.TextSecondary
                        )
                    }
                }
            }
        } else {
            // Atomic Human Takeover toggle bar
            Surface(
                shape = GhostShapes.Pill,
                color = if (humanTakeover) GhostColors.Amber.copy(alpha = 0.14f) else GhostColors.SurfaceContainer,
                border = BorderStroke(
                    1.dp,
                    if (humanTakeover) GhostColors.Amber.copy(alpha = 0.6f) else GhostColors.SurfaceStroke
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    GhostStatusPill(
                        label = if (humanTakeover) "人类接管中 · AI 已暂停" else "AI 控制模式 · 只读预览",
                        color = if (humanTakeover) GhostColors.Amber else GhostColors.Tertiary,
                        active = true
                    )
                    Button(
                        onClick = { app.shizukuManager.setHumanTakeover(!humanTakeover) },
                        shape = GhostShapes.Pill,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (humanTakeover) GhostColors.Tertiary else GhostColors.Amber,
                            contentColor = Color(0xFF0A0F17)
                        )
                    ) {
                        Text(
                            text = if (humanTakeover) "归还给 AI" else "接管操作",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Aspect-ratio preserved SurfaceView preview container
            val ratio = (activeDisplay.width.toFloat() / activeDisplay.height.coerceAtLeast(1).toFloat())
                .coerceIn(0.4f, 2.2f)

            val latestDisplay by rememberUpdatedState(activeDisplay)
            val latestTakeover by rememberUpdatedState(humanTakeover)

            DisposableEffect(activeDisplay.displayId) {
                onDispose {
                    app.shizukuManager.detachPreviewSurface(activeDisplay.displayId)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .aspectRatio(ratio)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black)
                        .border(frameBorderWidth, frameBorderColor, RoundedCornerShape(20.dp))
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { context ->
                            SurfaceView(context).apply {
                                var currentDownTime = 0L
                                holder.addCallback(object : SurfaceHolder.Callback {
                                    override fun surfaceCreated(holder: SurfaceHolder) {
                                        val vd = latestDisplay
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

                    // Subtle overlay tag when takeover is active
                    if (humanTakeover) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 10.dp)
                                .clip(GhostShapes.Pill)
                                .background(GhostColors.Amber.copy(alpha = 0.9f))
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "触控直通已开启",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF0A0F17)
                            )
                        }
                    }
                }
            }

            // Bottom virtual navigation bar (Back / Home / Recents)
            Surface(
                shape = GhostShapes.Pill,
                color = GhostColors.SurfaceContainer,
                border = BorderStroke(1.dp, GhostColors.SurfaceStroke),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { app.shizukuManager.injectKeyEvent(activeDisplay.displayId, 4) }) {
                        NavBackIcon(color = GhostColors.TextPrimary)
                    }
                    IconButton(onClick = { app.shizukuManager.injectKeyEvent(activeDisplay.displayId, 3) }) {
                        NavHomeIcon(color = GhostColors.TextPrimary)
                    }
                    IconButton(onClick = { app.shizukuManager.injectKeyEvent(activeDisplay.displayId, 187) }) {
                        NavRecentsIcon(color = GhostColors.TextPrimary)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}
