package dev.adbgateway.ui.theme

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object GhostColors {
    val SurfaceBase = Color(0xFF0B0F17)
    val SurfaceContainer = Color(0xFF131A26)
    val SurfaceContainerHigh = Color(0xFF1B2436)
    val SurfaceStroke = Color(0xFF25324A)

    val Primary = Color(0xFF38BDF8)
    val OnPrimary = Color(0xFF04131D)
    val Secondary = Color(0xFF818CF8)
    val Tertiary = Color(0xFF34D399)
    val Amber = Color(0xFFFBBF24)
    val Error = Color(0xFFF87171)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
}

object GhostShapes {
    val HeroCard = RoundedCornerShape(24.dp)
    val SectionCard = RoundedCornerShape(20.dp)
    val Pill = RoundedCornerShape(100.dp)
    val Input = RoundedCornerShape(16.dp)
}

private val GhostDarkColorScheme = darkColorScheme(
    primary = GhostColors.Primary,
    onPrimary = GhostColors.OnPrimary,
    primaryContainer = Color(0xFF0C354D),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = GhostColors.Secondary,
    onSecondary = Color(0xFF0D1130),
    secondaryContainer = Color(0xFF232954),
    onSecondaryContainer = Color(0xFFE0E7FF),
    tertiary = GhostColors.Tertiary,
    onTertiary = Color(0xFF032319),
    background = GhostColors.SurfaceBase,
    onBackground = GhostColors.TextPrimary,
    surface = GhostColors.SurfaceBase,
    onSurface = GhostColors.TextPrimary,
    surfaceVariant = GhostColors.SurfaceContainerHigh,
    onSurfaceVariant = GhostColors.TextSecondary,
    surfaceContainerLowest = Color(0xFF070A10),
    surfaceContainerLow = Color(0xFF0F1520),
    surfaceContainer = GhostColors.SurfaceContainer,
    surfaceContainerHigh = GhostColors.SurfaceContainerHigh,
    surfaceContainerHighest = Color(0xFF222D42),
    outline = GhostColors.SurfaceStroke,
    outlineVariant = Color(0xFF1C2639),
    error = GhostColors.Error,
    onError = Color(0xFF2D0606)
)

private val GhostTypography = Typography(
    headlineLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.5).sp,
        color = GhostColors.TextPrimary
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.3).sp,
        color = GhostColors.TextPrimary
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        color = GhostColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        color = GhostColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = GhostColors.TextSecondary
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = GhostColors.TextSecondary
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

private val GhostMaterialShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = GhostShapes.SectionCard,
    large = GhostShapes.HeroCard
)

@Composable
fun GhostTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = GhostDarkColorScheme,
        typography = GhostTypography,
        shapes = GhostMaterialShapes,
        content = content
    )
}

@Composable
fun PulseDot(
    color: Color,
    active: Boolean,
    size: Dp = 8.dp,
    modifier: Modifier = Modifier
) {
    val dotColor by animateColorAsState(
        targetValue = color,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "pulseDotColor"
    )
    if (active) {
        val infinite = rememberInfiniteTransition(label = "pulseDot")
        val ringScale by infinite.animateFloat(
            initialValue = 1f,
            targetValue = 2.1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1400, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "ringScale"
        )
        val ringAlpha by infinite.animateFloat(
            initialValue = 0.55f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(1400, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "ringAlpha"
        )
        Box(modifier = modifier.size(size * 1.8f), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(size)
                    .scale(ringScale)
                    .alpha(ringAlpha)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Box(
                modifier = Modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
    } else {
        Box(modifier = modifier.size(size * 1.8f), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
    }
}

@Composable
fun GhostStatusPill(
    label: String,
    color: Color,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    val bgColor by animateColorAsState(
        targetValue = color.copy(alpha = if (active) 0.14f else 0.08f),
        label = "pillBg"
    )
    val borderColor by animateColorAsState(
        targetValue = color.copy(alpha = if (active) 0.42f else 0.22f),
        label = "pillBorder"
    )
    Row(
        modifier = modifier
            .clip(GhostShapes.Pill)
            .background(bgColor)
            .border(1.dp, borderColor, GhostShapes.Pill)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PulseDot(color = color, active = active, size = 6.dp)
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun GhostHeroCard(
    accentColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val animatedAccent by animateColorAsState(
        targetValue = accentColor,
        animationSpec = tween(420),
        label = "heroAccent"
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = GhostShapes.HeroCard,
        color = GhostColors.SurfaceContainer,
        border = BorderStroke(1.dp, animatedAccent.copy(alpha = 0.35f)),
        tonalElevation = 4.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            animatedAccent.copy(alpha = 0.12f),
                            GhostColors.SurfaceContainer
                        )
                    )
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                content = content
            )
        }
    }
}

@Composable
fun GhostSectionCard(
    modifier: Modifier = Modifier,
    borderColor: Color = GhostColors.SurfaceStroke,
    containerColor: Color = GhostColors.SurfaceContainer,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = GhostShapes.SectionCard,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
fun ghostTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = GhostColors.Primary,
    unfocusedBorderColor = GhostColors.SurfaceStroke,
    focusedContainerColor = GhostColors.SurfaceContainerHigh.copy(alpha = 0.6f),
    unfocusedContainerColor = GhostColors.SurfaceContainerHigh.copy(alpha = 0.35f),
    focusedTextColor = GhostColors.TextPrimary,
    unfocusedTextColor = GhostColors.TextPrimary,
    focusedLabelColor = GhostColors.Primary,
    unfocusedLabelColor = GhostColors.TextSecondary,
    cursorColor = GhostColors.Primary
)

@Composable
fun GhostLogoBadge(size: Dp = 44.dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(GhostColors.Primary, GhostColors.Secondary)
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size * 0.58f)) {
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
            drawPath(path, color = Color(0xFF04131D))
            drawCircle(
                color = GhostColors.Primary,
                radius = w * 0.085f,
                center = Offset(w * 0.38f, h * 0.44f)
            )
            drawCircle(
                color = GhostColors.Primary,
                radius = w * 0.085f,
                center = Offset(w * 0.62f, h * 0.44f)
            )
        }
    }
}

@Composable
fun DisplayTabIcon(color: Color, modifier: Modifier = Modifier.size(22.dp)) {
    Canvas(modifier = modifier) {
        val stroke = Stroke(width = size.minDimension * 0.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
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
            strokeWidth = size.minDimension * 0.1f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.5f, size.height * 0.70f),
            end = Offset(size.width * 0.5f, size.height * 0.84f),
            strokeWidth = size.minDimension * 0.1f,
            cap = StrokeCap.Round
        )
    }
}

@Composable
fun CopyIcon(color: Color, modifier: Modifier = Modifier.size(16.dp)) {
    Canvas(modifier = modifier) {
        val stroke = Stroke(width = size.minDimension * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.32f, size.height * 0.28f),
            size = Size(size.width * 0.54f, size.height * 0.58f),
            cornerRadius = CornerRadius(size.width * 0.1f, size.width * 0.1f),
            style = stroke
        )
        val backPath = Path().apply {
            moveTo(size.width * 0.64f, size.height * 0.24f)
            lineTo(size.width * 0.64f, size.height * 0.16f)
            lineTo(size.width * 0.16f, size.height * 0.16f)
            lineTo(size.width * 0.16f, size.height * 0.70f)
            lineTo(size.width * 0.28f, size.height * 0.70f)
        }
        drawPath(backPath, color = color, style = stroke)
    }
}

@Composable
fun LanIcon(color: Color, modifier: Modifier = Modifier.size(20.dp)) {
    Canvas(modifier = modifier) {
        val sw = size.minDimension * 0.1f
        val center = Offset(size.width * 0.5f, size.height * 0.74f)
        drawCircle(color = color, radius = size.minDimension * 0.1f, center = center)
        drawArc(
            color = color,
            startAngle = -140f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = Offset(size.width * 0.26f, size.height * 0.42f),
            size = Size(size.width * 0.48f, size.height * 0.48f),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
        drawArc(
            color = color,
            startAngle = -145f,
            sweepAngle = 110f,
            useCenter = false,
            topLeft = Offset(size.width * 0.08f, size.height * 0.20f),
            size = Size(size.width * 0.84f, size.height * 0.84f),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
    }
}

@Composable
fun CloudIcon(color: Color, modifier: Modifier = Modifier.size(20.dp)) {
    Canvas(modifier = modifier) {
        val sw = size.minDimension * 0.1f
        val path = Path().apply {
            moveTo(size.width * 0.25f, size.height * 0.74f)
            lineTo(size.width * 0.76f, size.height * 0.74f)
            cubicTo(
                size.width * 0.90f, size.height * 0.74f,
                size.width * 0.92f, size.height * 0.48f,
                size.width * 0.75f, size.height * 0.46f
            )
            cubicTo(
                size.width * 0.74f, size.height * 0.24f,
                size.width * 0.44f, size.height * 0.18f,
                size.width * 0.36f, size.height * 0.38f
            )
            cubicTo(
                size.width * 0.14f, size.height * 0.38f,
                size.width * 0.10f, size.height * 0.74f,
                size.width * 0.25f, size.height * 0.74f
            )
            close()
        }
        drawPath(path, color = color, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun NavBackIcon(color: Color, modifier: Modifier = Modifier.size(20.dp)) {
    Canvas(modifier = modifier) {
        val path = Path().apply {
            moveTo(size.width * 0.68f, size.height * 0.2f)
            lineTo(size.width * 0.26f, size.height * 0.5f)
            lineTo(size.width * 0.68f, size.height * 0.8f)
        }
        drawPath(
            path,
            color = color,
            style = Stroke(width = size.minDimension * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
fun NavHomeIcon(color: Color, modifier: Modifier = Modifier.size(18.dp)) {
    Canvas(modifier = modifier) {
        drawCircle(
            color = color,
            radius = size.minDimension * 0.36f,
            style = Stroke(width = size.minDimension * 0.12f)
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
            style = Stroke(width = size.minDimension * 0.12f)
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

@Composable
fun PairingCodeDialog(
    defaultHubHttpUrl: String,
    defaultDeviceName: String,
    busy: Boolean,
    errorText: String?,
    onDismiss: () -> Unit,
    onRedeem: (hubHttpUrl: String, code: String, deviceName: String) -> Unit
) {
    var hubUrl by remember(defaultHubHttpUrl) { mutableStateOf(defaultHubHttpUrl) }
    var code by remember { mutableStateOf("") }
    var deviceName by remember(defaultDeviceName) { mutableStateOf(defaultDeviceName) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = GhostColors.SurfaceContainer,
        shape = GhostShapes.HeroCard,
        title = {
            Text(
                text = "6 位配对码绑定",
                fontWeight = FontWeight.Bold,
                color = GhostColors.TextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "在 Hub 管理面板生成配对码（如 GH7-K2P），输入即可自动完成远程 WSS 绑定。",
                    fontSize = 13.sp,
                    color = GhostColors.TextSecondary
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = formatPairingCode(it) },
                    label = { Text("配对码") },
                    placeholder = { Text("GH7-K2P") },
                    singleLine = true,
                    shape = GhostShapes.Input,
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        letterSpacing = 3.sp,
                        color = GhostColors.Primary
                    ),
                    colors = ghostTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = hubUrl,
                    onValueChange = { hubUrl = it },
                    label = { Text("Hub HTTP 地址") },
                    placeholder = { Text("https://hub.example.com") },
                    singleLine = true,
                    shape = GhostShapes.Input,
                    colors = ghostTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = deviceName,
                    onValueChange = { deviceName = it },
                    label = { Text("设备别名") },
                    singleLine = true,
                    shape = GhostShapes.Input,
                    colors = ghostTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText,
                        fontSize = 12.sp,
                        color = GhostColors.Error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onRedeem(hubUrl.trim(), code.replace("-", "").trim(), deviceName.trim()) },
                enabled = !busy && code.replace("-", "").length == 6 && hubUrl.isNotBlank(),
                shape = GhostShapes.Pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = GhostColors.Primary,
                    contentColor = GhostColors.OnPrimary
                )
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = GhostColors.OnPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text("验证并绑定", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text("取消", color = GhostColors.TextSecondary)
            }
        }
    )
}
