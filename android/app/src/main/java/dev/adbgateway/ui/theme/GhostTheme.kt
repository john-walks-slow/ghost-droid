package dev.adbgateway.ui.theme

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object GhostShapes {
    val HeroCard = RoundedCornerShape(28.dp)
    val GroupCard = RoundedCornerShape(24.dp)
    val InnerCard = RoundedCornerShape(16.dp)
    val Pill = RoundedCornerShape(100.dp)
}

private val GhostLightColorScheme = lightColorScheme(
    primary = Color(0xFF0B57D0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD3E3FD),
    onPrimaryContainer = Color(0xFF041E49),
    secondary = Color(0xFF545F71),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD8E3F8),
    onSecondaryContainer = Color(0xFF111C2B),
    tertiary = Color(0xFF28694B),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFACF2CA),
    onTertiaryContainer = Color(0xFF002112),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    background = Color(0xFFF8F9FC),
    onBackground = Color(0xFF191C20),
    surface = Color(0xFFF8F9FC),
    onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFE1E2EC),
    onSurfaceVariant = Color(0xFF44474E),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F3F8),
    surfaceContainer = Color(0xFFECEEF4),
    surfaceContainerHigh = Color(0xFFE5E8F0),
    surfaceContainerHighest = Color(0xFFDDE1EB),
    outline = Color(0xFF74777F),
    outlineVariant = Color(0xFFC4C6D0)
)

private val GhostDarkColorScheme = darkColorScheme(
    primary = Color(0xFFA8C7FA),
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF0842A0),
    onPrimaryContainer = Color(0xFFD3E3FD),
    secondary = Color(0xFFBCC7DC),
    onSecondary = Color(0xFF263141),
    secondaryContainer = Color(0xFF3C4758),
    onSecondaryContainer = Color(0xFFD8E3F8),
    tertiary = Color(0xFF90D5AE),
    onTertiary = Color(0xFF003822),
    tertiaryContainer = Color(0xFF065234),
    onTertiaryContainer = Color(0xFFACF2CA),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
    background = Color(0xFF111318),
    onBackground = Color(0xFFE2E2E9),
    surface = Color(0xFF111318),
    onSurface = Color(0xFFE2E2E9),
    surfaceVariant = Color(0xFF44474E),
    onSurfaceVariant = Color(0xFFC4C6D0),
    surfaceContainerLowest = Color(0xFF0C0E13),
    surfaceContainerLow = Color(0xFF191C22),
    surfaceContainer = Color(0xFF1D2026),
    surfaceContainerHigh = Color(0xFF282A31),
    surfaceContainerHighest = Color(0xFF33353C),
    outline = Color(0xFF8E9099),
    outlineVariant = Color(0xFF44474E)
)

val GhostTypography = Typography(
    headlineLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 32.sp,
        lineHeight = 40.sp,
        letterSpacing = 0.sp
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 28.sp,
        lineHeight = 36.sp,
        letterSpacing = 0.sp
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        letterSpacing = 0.sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 28.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.5.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.25.sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp
    )
)

private val GhostMaterialShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = GhostShapes.InnerCard,
    large = GhostShapes.GroupCard
)

@Composable
fun GhostTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> GhostDarkColorScheme
        else -> GhostLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = GhostTypography,
        shapes = GhostMaterialShapes,
        content = content
    )
}

@Composable
fun SettingsGroupCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = GhostShapes.GroupCard,
        color = containerColor
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            content = content
        )
    }
}

@Composable
fun SettingsSectionHeader(
    title: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 6.dp)
    )
}

@Composable
fun GhostGroupDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(horizontal = 16.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant
    )
}

@Composable
fun GhostMark(
    size: Dp = 40.dp,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    glyphColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.size(size),
        shape = RoundedCornerShape(size * 0.3f),
        color = containerColor
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.size(size * 0.56f)) {
                val w = this.size.width
                val h = this.size.height
                val path = Path().apply {
                    moveTo(w * 0.5f, h * 0.08f)
                    cubicTo(w * 0.2f, h * 0.08f, w * 0.14f, h * 0.34f, w * 0.14f, h * 0.58f)
                    lineTo(w * 0.14f, h * 0.88f)
                    lineTo(w * 0.32f, h * 0.74f)
                    lineTo(w * 0.5f, h * 0.88f)
                    lineTo(w * 0.68f, h * 0.74f)
                    lineTo(w * 0.86f, h * 0.88f)
                    lineTo(w * 0.86f, h * 0.58f)
                    cubicTo(w * 0.86f, h * 0.34f, w * 0.8f, h * 0.08f, w * 0.5f, h * 0.08f)
                    close()
                }
                drawPath(path, color = glyphColor)
                drawCircle(
                    color = containerColor,
                    radius = w * 0.085f,
                    center = Offset(w * 0.38f, h * 0.44f)
                )
                drawCircle(
                    color = containerColor,
                    radius = w * 0.085f,
                    center = Offset(w * 0.62f, h * 0.44f)
                )
            }
        }
    }
}

@Composable
fun DisplayTabIcon(color: Color, modifier: Modifier = Modifier.size(24.dp)) {
    Canvas(modifier = modifier) {
        val stroke = Stroke(width = size.minDimension * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.12f, size.height * 0.18f),
            size = Size(size.width * 0.76f, size.height * 0.52f),
            cornerRadius = CornerRadius(size.width * 0.12f, size.width * 0.12f),
            style = stroke
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.34f, size.height * 0.84f),
            end = Offset(size.width * 0.66f, size.height * 0.84f),
            strokeWidth = size.minDimension * 0.085f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.5f, size.height * 0.70f),
            end = Offset(size.width * 0.5f, size.height * 0.84f),
            strokeWidth = size.minDimension * 0.085f,
            cap = StrokeCap.Round
        )
    }
}

@Composable
fun NavBackIcon(color: Color, modifier: Modifier = Modifier.size(20.dp)) {
    Canvas(modifier = modifier) {
        val path = Path().apply {
            moveTo(size.width * 0.66f, size.height * 0.2f)
            lineTo(size.width * 0.26f, size.height * 0.5f)
            lineTo(size.width * 0.66f, size.height * 0.8f)
        }
        drawPath(
            path,
            color = color,
            style = Stroke(width = size.minDimension * 0.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
fun NavHomeIcon(color: Color, modifier: Modifier = Modifier.size(18.dp)) {
    Canvas(modifier = modifier) {
        drawCircle(
            color = color,
            radius = size.minDimension * 0.36f,
            style = Stroke(width = size.minDimension * 0.1f)
        )
    }
}

@Composable
fun NavRecentsIcon(color: Color, modifier: Modifier = Modifier.size(18.dp)) {
    Canvas(modifier = modifier) {
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.18f, size.height * 0.18f),
            size = Size(size.width * 0.64f, size.height * 0.64f),
            cornerRadius = CornerRadius(size.width * 0.14f, size.width * 0.14f),
            style = Stroke(width = size.minDimension * 0.1f)
        )
    }
}

fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

fun formatPairingCode(raw: String): String {
    val clean = raw.uppercase().filter { it.isLetterOrDigit() }.take(6)
    return if (clean.length > 3) "${clean.take(3)}-${clean.drop(3)}" else clean
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingCodeDialog(
    defaultHubHttpUrl: String,
    defaultDeviceName: String,
    defaultWsUrl: String = "",
    defaultDeviceToken: String = "",
    busy: Boolean,
    errorText: String?,
    onDismiss: () -> Unit,
    onRedeem: (hubHttpUrl: String, code: String, deviceName: String) -> Unit,
    onSaveManual: (wsUrl: String, deviceToken: String, deviceName: String) -> Unit
) {
    val ctx = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = 配对码, 1 = 手动 / 链接
    var hubUrl by remember(defaultHubHttpUrl) { mutableStateOf(defaultHubHttpUrl) }
    var expandHubUrl by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var deviceName by remember(defaultDeviceName) { mutableStateOf(defaultDeviceName) }

    var manualWsUrl by remember(defaultWsUrl) { mutableStateOf(defaultWsUrl) }
    var manualToken by remember(defaultDeviceToken) { mutableStateOf(defaultDeviceToken) }
    var pasteFeedback by remember { mutableStateOf<String?>(null) }
    var pasteIsError by remember { mutableStateOf(false) }

    val hubHost = remember(hubUrl) {
        runCatching { Uri.parse(hubUrl.trim()).host }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: hubUrl.trim().ifBlank { "未设置" }
    }

    val manualValid = (manualWsUrl.trim().startsWith("ws://") || manualWsUrl.trim().startsWith("wss://")) &&
        manualToken.trim().isNotBlank()

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Text(text = "连接远程 Hub")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = selectedTab == 0,
                        onClick = { if (!busy) selectedTab = 0 },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                    ) {
                        Text("配对码")
                    }
                    SegmentedButton(
                        selected = selectedTab == 1,
                        onClick = { if (!busy) selectedTab = 1 },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                    ) {
                        Text("手动 / 链接")
                    }
                }

                if (selectedTab == 0) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = formatPairingCode(it) },
                        label = { Text("6 位配对码") },
                        placeholder = { Text("GH7-K2P") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 2.sp
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "服务器：$hubHost",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { expandHubUrl = !expandHubUrl }) {
                            Text(if (expandHubUrl) "收起" else "修改")
                        }
                    }

                    AnimatedVisibility(visible = expandHubUrl) {
                        OutlinedTextField(
                            value = hubUrl,
                            onValueChange = { hubUrl = it },
                            label = { Text("Hub HTTP 地址") },
                            placeholder = { Text("https://hub.example.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Text(
                        text = "配对码仅用于将本机绑定到 Hub（5 分钟内单次有效）；电脑端 AI 连接 Hub 时请使用 HUB_AUTH_TOKEN。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (!errorText.isNullOrBlank()) {
                        Text(
                            text = errorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                } else {
                    FilledTonalButton(
                        onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
                            if (text.isBlank()) {
                                pasteIsError = true
                                pasteFeedback = "剪贴板为空"
                            } else {
                                val parsed = runCatching { Uri.parse(text) }.getOrNull()
                                if (parsed != null && parsed.scheme == "adbgw" && parsed.host == "pair") {
                                    val hub = parsed.getQueryParameter("hub")?.trim().orEmpty()
                                    val token = parsed.getQueryParameter("token")?.trim().orEmpty()
                                    val name = parsed.getQueryParameter("name")?.trim().orEmpty()
                                    if (hub.isNotBlank()) manualWsUrl = hub
                                    if (token.isNotBlank()) manualToken = token
                                    if (name.isNotBlank()) deviceName = name
                                    if (hub.startsWith("ws://") || hub.startsWith("wss://")) {
                                        pasteIsError = false
                                        pasteFeedback = "已解析并填充配置链接"
                                    } else {
                                        pasteIsError = true
                                        pasteFeedback = "链接缺少有效的 ws:// 或 wss:// 地址"
                                    }
                                } else {
                                    pasteIsError = true
                                    pasteFeedback = "未检测到 adbgw://pair 配置链接"
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("从剪贴板粘贴配置链接")
                    }

                    if (!pasteFeedback.isNullOrBlank()) {
                        Text(
                            text = pasteFeedback.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (pasteIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                    }

                    OutlinedTextField(
                        value = manualWsUrl,
                        onValueChange = { manualWsUrl = it },
                        label = { Text("Hub WebSocket 地址 (wss://...)") },
                        placeholder = { Text("wss://hub.example.com/agent/ws") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = manualToken,
                        onValueChange = { manualToken = it },
                        label = { Text("设备接入密钥 (DEVICE_ENROLL_TOKEN)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            if (selectedTab == 0) {
                Button(
                    onClick = { onRedeem(hubUrl.trim(), code.replace("-", "").trim(), deviceName.trim()) },
                    enabled = !busy && code.replace("-", "").length == 6 && hubUrl.isNotBlank()
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("验证并绑定")
                }
            } else {
                Button(
                    onClick = { onSaveManual(manualWsUrl.trim(), manualToken.trim(), deviceName.trim()) },
                    enabled = !busy && manualValid
                ) {
                    Text("保存并绑定")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text("取消")
            }
        }
    )
}
