package dev.adbgateway.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.adbgateway.config.CapabilityId

/**
 * Clean, uniform-stroke (2.dp, rounded caps & joins) minimalist Material vector icons
 * drawn in a 24.dp Compose Canvas for each [CapabilityId].
 */
@Composable
fun CapabilityIcon(
    capability: CapabilityId,
    enabled: Boolean,
    modifier: Modifier = Modifier.size(24.dp),
    tint: Color? = null
) {
    val iconColor = tint ?: when {
        enabled -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Canvas(modifier = modifier) {
        val stroke = Stroke(
            width = 2.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )
        when (capability) {
            CapabilityId.SCREEN_CONTROL -> drawScreenControl(iconColor, stroke)
            CapabilityId.SHELL -> drawShell(iconColor, stroke)
            CapabilityId.APP_FUNCTIONS -> drawAppFunctions(iconColor, stroke)
            CapabilityId.NOTIFICATIONS -> drawNotifications(iconColor, stroke)
            CapabilityId.CLIPBOARD -> drawClipboard(iconColor, stroke)
            CapabilityId.FILES -> drawFiles(iconColor, stroke)
            CapabilityId.CALENDAR -> drawCalendarAlarm(iconColor, stroke)
            CapabilityId.ALARM -> drawAlarmClock(iconColor, stroke)
            CapabilityId.LOCATION -> drawLocation(iconColor, stroke)
            CapabilityId.SENSORS -> drawSensors(iconColor, stroke)
            CapabilityId.CAMERA -> drawCamera(iconColor, stroke)
            CapabilityId.AUDIO -> drawAudioMic(iconColor, stroke)
            CapabilityId.CONTACTS -> drawContacts(iconColor, stroke)
            CapabilityId.SMS -> drawContactsSms(iconColor, stroke)
            CapabilityId.CALLS -> drawPhoneCall(iconColor, stroke)
        }
    }
}

private fun DrawScope.drawScreenControl(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    // Smartphone outline
    drawRoundRect(
        color = color,
        topLeft = Offset(w * 0.23f, h * 0.1f),
        size = Size(w * 0.54f, h * 0.8f),
        cornerRadius = CornerRadius(w * 0.1f, w * 0.1f),
        style = stroke
    )
    // Touch indicator ring on screen
    drawCircle(
        color = color,
        radius = w * 0.11f,
        center = Offset(w * 0.5f, h * 0.43f),
        style = stroke
    )
    // Subtle center touch dot
    drawCircle(
        color = color,
        radius = stroke.width * 0.55f,
        center = Offset(w * 0.5f, h * 0.43f)
    )
    // Home bar
    drawLine(
        color = color,
        start = Offset(w * 0.4f, h * 0.77f),
        end = Offset(w * 0.6f, h * 0.77f),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
}

private fun DrawScope.drawShell(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    // Terminal frame
    drawRoundRect(
        color = color,
        topLeft = Offset(w * 0.1f, h * 0.18f),
        size = Size(w * 0.8f, h * 0.64f),
        cornerRadius = CornerRadius(w * 0.1f, w * 0.1f),
        style = stroke
    )
    // '>' chevron
    val chevron = Path().apply {
        moveTo(w * 0.28f, h * 0.39f)
        lineTo(w * 0.44f, h * 0.5f)
        lineTo(w * 0.28f, h * 0.61f)
    }
    drawPath(chevron, color = color, style = stroke)
    // '_' cursor
    drawLine(
        color = color,
        start = Offset(w * 0.53f, h * 0.61f),
        end = Offset(w * 0.72f, h * 0.61f),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
}

private fun DrawScope.drawAppFunctions(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    // 4-point spark
    val spark = Path().apply {
        moveTo(w * 0.5f, h * 0.14f)
        quadraticTo(w * 0.54f, h * 0.46f, w * 0.86f, h * 0.5f)
        quadraticTo(w * 0.54f, h * 0.54f, w * 0.5f, h * 0.86f)
        quadraticTo(w * 0.46f, h * 0.54f, w * 0.14f, h * 0.5f)
        quadraticTo(w * 0.46f, h * 0.46f, w * 0.5f, h * 0.14f)
        close()
    }
    drawPath(spark, color = color, style = stroke)
    // Accent node dot (top-right)
    drawCircle(
        color = color,
        radius = stroke.width * 0.65f,
        center = Offset(w * 0.82f, h * 0.22f)
    )
}

private fun DrawScope.drawNotifications(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    // Bell outline
    val bell = Path().apply {
        moveTo(w * 0.2f, h * 0.68f)
        lineTo(w * 0.27f, h * 0.58f)
        lineTo(w * 0.27f, h * 0.42f)
        cubicTo(w * 0.27f, h * 0.25f, w * 0.37f, h * 0.16f, w * 0.5f, h * 0.16f)
        cubicTo(w * 0.63f, h * 0.16f, w * 0.73f, h * 0.25f, w * 0.73f, h * 0.42f)
        lineTo(w * 0.73f, h * 0.58f)
        lineTo(w * 0.8f, h * 0.68f)
        close()
    }
    drawPath(bell, color = color, style = stroke)
    // Top stem
    drawLine(
        color = color,
        start = Offset(w * 0.5f, h * 0.1f),
        end = Offset(w * 0.5f, h * 0.16f),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    // Clapper arc
    val clapper = Path().apply {
        moveTo(w * 0.4f, h * 0.79f)
        quadraticTo(w * 0.5f, h * 0.9f, w * 0.6f, h * 0.79f)
    }
    drawPath(clapper, color = color, style = stroke)
}

private fun DrawScope.drawFiles(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    val folder = Path().apply {
        moveTo(w * 0.14f, h * 0.28f)
        quadraticTo(w * 0.14f, h * 0.2f, w * 0.22f, h * 0.2f)
        lineTo(w * 0.42f, h * 0.2f)
        lineTo(w * 0.5f, h * 0.3f)
        lineTo(w * 0.78f, h * 0.3f)
        quadraticTo(w * 0.86f, h * 0.3f, w * 0.86f, h * 0.38f)
        lineTo(w * 0.86f, h * 0.72f)
        quadraticTo(w * 0.86f, h * 0.8f, w * 0.78f, h * 0.8f)
        lineTo(w * 0.22f, h * 0.8f)
        quadraticTo(w * 0.14f, h * 0.8f, w * 0.14f, h * 0.72f)
        close()
    }
    drawPath(folder, color = color, style = stroke)
}

private fun DrawScope.drawLocation(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    val pin = Path().apply {
        moveTo(w * 0.5f, h * 0.88f)
        cubicTo(w * 0.28f, h * 0.66f, w * 0.2f, h * 0.52f, w * 0.2f, h * 0.4f)
        cubicTo(w * 0.2f, h * 0.22f, w * 0.33f, h * 0.12f, w * 0.5f, h * 0.12f)
        cubicTo(w * 0.67f, h * 0.12f, w * 0.8f, h * 0.22f, w * 0.8f, h * 0.4f)
        cubicTo(w * 0.8f, h * 0.52f, w * 0.72f, h * 0.66f, w * 0.5f, h * 0.88f)
        close()
    }
    drawPath(pin, color = color, style = stroke)
    drawCircle(
        color = color,
        radius = w * 0.11f,
        center = Offset(w * 0.5f, h * 0.4f),
        style = stroke
    )
}

private fun DrawScope.drawCamera(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    // Camera body with top bump
    val body = Path().apply {
        moveTo(w * 0.2f, h * 0.3f)
        lineTo(w * 0.31f, h * 0.3f)
        lineTo(w * 0.37f, h * 0.2f)
        lineTo(w * 0.63f, h * 0.2f)
        lineTo(w * 0.69f, h * 0.3f)
        lineTo(w * 0.8f, h * 0.3f)
        quadraticTo(w * 0.88f, h * 0.3f, w * 0.88f, h * 0.38f)
        lineTo(w * 0.88f, h * 0.72f)
        quadraticTo(w * 0.88f, h * 0.8f, w * 0.8f, h * 0.8f)
        lineTo(w * 0.2f, h * 0.8f)
        quadraticTo(w * 0.12f, h * 0.8f, w * 0.12f, h * 0.72f)
        lineTo(w * 0.12f, h * 0.38f)
        quadraticTo(w * 0.12f, h * 0.3f, w * 0.2f, h * 0.3f)
        close()
    }
    drawPath(body, color = color, style = stroke)
    // Lens circle
    drawCircle(
        color = color,
        radius = w * 0.15f,
        center = Offset(w * 0.5f, h * 0.55f),
        style = stroke
    )
}

private fun DrawScope.drawContactsSms(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    // Chat bubble outline
    val bubble = Path().apply {
        moveTo(w * 0.2f, h * 0.18f)
        lineTo(w * 0.8f, h * 0.18f)
        quadraticTo(w * 0.88f, h * 0.18f, w * 0.88f, h * 0.26f)
        lineTo(w * 0.88f, h * 0.62f)
        quadraticTo(w * 0.88f, h * 0.7f, w * 0.8f, h * 0.7f)
        lineTo(w * 0.42f, h * 0.7f)
        lineTo(w * 0.2f, h * 0.84f)
        lineTo(w * 0.2f, h * 0.7f)
        quadraticTo(w * 0.12f, h * 0.7f, w * 0.12f, h * 0.62f)
        lineTo(w * 0.12f, h * 0.26f)
        quadraticTo(w * 0.12f, h * 0.18f, w * 0.2f, h * 0.18f)
        close()
    }
    drawPath(bubble, color = color, style = stroke)
    // Two clean message lines
    drawLine(
        color = color,
        start = Offset(w * 0.31f, h * 0.38f),
        end = Offset(w * 0.69f, h * 0.38f),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(w * 0.31f, h * 0.52f),
        end = Offset(w * 0.56f, h * 0.52f),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
}



private fun DrawScope.drawAudioMic(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    drawRoundRect(
        color = color,
        topLeft = Offset(w * 0.36f, h * 0.14f),
        size = Size(w * 0.28f, h * 0.44f),
        cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
        style = stroke
    )
    drawArc(
        color = color,
        startAngle = 0f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(w * 0.22f, h * 0.30f),
        size = Size(w * 0.56f, h * 0.40f),
        style = stroke
    )
    drawLine(color = color, start = Offset(w * 0.50f, h * 0.70f), end = Offset(w * 0.50f, h * 0.86f), strokeWidth = stroke.width, cap = StrokeCap.Round)
    drawLine(color = color, start = Offset(w * 0.34f, h * 0.86f), end = Offset(w * 0.66f, h * 0.86f), strokeWidth = stroke.width, cap = StrokeCap.Round)
}

private fun DrawScope.drawCalendarAlarm(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    drawRoundRect(
        color = color,
        topLeft = Offset(w * 0.15f, h * 0.22f),
        size = Size(w * 0.70f, h * 0.64f),
        cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
        style = stroke
    )
    drawLine(color = color, start = Offset(w * 0.32f, h * 0.13f), end = Offset(w * 0.32f, h * 0.28f), strokeWidth = stroke.width, cap = StrokeCap.Round)
    drawLine(color = color, start = Offset(w * 0.68f, h * 0.13f), end = Offset(w * 0.68f, h * 0.28f), strokeWidth = stroke.width, cap = StrokeCap.Round)
    drawLine(color = color, start = Offset(w * 0.15f, h * 0.42f), end = Offset(w * 0.85f, h * 0.42f), strokeWidth = stroke.width)
    drawCircle(color = color, radius = w * 0.055f, center = Offset(w * 0.50f, h * 0.64f))
}

object GhostVectors {
    val Wifi: ImageVector by lazy {
        ImageVector.Builder("Wifi", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(5f, 12.55f)
                curveTo(8.8f, 9.2f, 15.2f, 9.2f, 19f, 12.55f)
                moveTo(1.42f, 9f)
                curveTo(7.2f, 3.8f, 16.8f, 3.8f, 22.58f, 9f)
                moveTo(8.53f, 16.11f)
                curveTo(10.5f, 14.4f, 13.5f, 14.4f, 15.47f, 16.11f)
                moveTo(12f, 20f)
                lineTo(12.01f, 20f)
            }
        }.build()
    }

    val Cloud: ImageVector by lazy {
        ImageVector.Builder("Cloud", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(17.5f, 19f)
                horizontalLineTo(9f)
                curveTo(5.13f, 19f, 2f, 15.87f, 2f, 12f)
                curveTo(2f, 8.4f, 4.72f, 5.44f, 8.21f, 5.05f)
                curveTo(9.87f, 3.77f, 12.14f, 3.63f, 13.97f, 4.75f)
                curveTo(15.53f, 5.7f, 16.5f, 7.28f, 16.71f, 9.05f)
                horizontalLineTo(17.5f)
                curveTo(20f, 9.05f, 22f, 11.05f, 22f, 13.55f)
                curveTo(22f, 16.56f, 19.99f, 19f, 17.5f, 19f)
                close()
            }
        }.build()
    }

    val Copy: ImageVector by lazy {
        ImageVector.Builder("Copy", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(9f, 9f)
                horizontalLineTo(20f)
                verticalLineTo(20f)
                horizontalLineTo(9f)
                close()
                moveTo(5f, 15f)
                horizontalLineTo(4f)
                verticalLineTo(4f)
                horizontalLineTo(15f)
                verticalLineTo(5f)
            }
        }.build()
    }

    val Api: ImageVector by lazy {
        ImageVector.Builder("Api", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(8f, 7f); lineTo(3f, 12f); lineTo(8f, 17f)
                moveTo(16f, 7f); lineTo(21f, 12f); lineTo(16f, 17f)
                moveTo(13.5f, 5f); lineTo(10.5f, 19f)
            }
        }.build()
    }

    val Extension: ImageVector by lazy {
        ImageVector.Builder("Extension", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 4f); horizontalLineTo(10f); verticalLineTo(10f); horizontalLineTo(4f); close()
                moveTo(14f, 4f); horizontalLineTo(20f); verticalLineTo(10f); horizontalLineTo(14f); close()
                moveTo(4f, 14f); horizontalLineTo(10f); verticalLineTo(20f); horizontalLineTo(4f); close()
                moveTo(14f, 14f); horizontalLineTo(20f); verticalLineTo(20f); horizontalLineTo(14f); close()
            }
        }.build()
    }

    val Link: ImageVector by lazy {
        ImageVector.Builder("Link", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(10f, 13f)
                curveTo(10.4f, 13.6f, 11.1f, 14f, 12f, 14f)
                curveTo(13.7f, 14f, 15f, 12.7f, 15f, 11f)
                verticalLineTo(7f)
                curveTo(15f, 5.3f, 13.7f, 4f, 12f, 4f)
                curveTo(10.3f, 4f, 9f, 5.3f, 9f, 7f)
                moveTo(14f, 11f)
                curveTo(13.6f, 10.4f, 12.9f, 10f, 12f, 10f)
                curveTo(10.3f, 10f, 9f, 11.3f, 9f, 13f)
                verticalLineTo(17f)
                curveTo(9f, 18.7f, 10.3f, 20f, 12f, 20f)
                curveTo(13.7f, 20f, 15f, 18.7f, 15f, 17f)
            }
        }.build()
    }

    val Tune: ImageVector by lazy {
        ImageVector.Builder("Tune", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 6f); horizontalLineTo(11f)
                moveTo(15f, 6f); horizontalLineTo(20f)
                moveTo(13f, 4f); verticalLineTo(8f)
                moveTo(4f, 12f); horizontalLineTo(7f)
                moveTo(11f, 12f); horizontalLineTo(20f)
                moveTo(9f, 10f); verticalLineTo(14f)
                moveTo(4f, 18f); horizontalLineTo(14f)
                moveTo(18f, 18f); horizontalLineTo(20f)
                moveTo(16f, 16f); verticalLineTo(20f)
            }
        }.build()
    }

    val Pause: ImageVector by lazy {
        ImageVector.Builder("Pause", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(7f, 5f); horizontalLineTo(10.5f); verticalLineTo(19f); horizontalLineTo(7f); close()
                moveTo(13.5f, 5f); horizontalLineTo(17f); verticalLineTo(19f); horizontalLineTo(13.5f); close()
            }
        }.build()
    }

    val Terminal: ImageVector by lazy {
        ImageVector.Builder("Terminal", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 5f); horizontalLineTo(20f); verticalLineTo(19f); horizontalLineTo(4f); close()
                moveTo(8f, 9f); lineTo(11f, 12f); lineTo(8f, 15f)
                moveTo(13f, 15f); horizontalLineTo(16.5f)
            }
        }.build()
    }

    val Shield: ImageVector by lazy {
        ImageVector.Builder("Shield", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 3f)
                lineTo(19f, 6f)
                verticalLineTo(11.5f)
                curveTo(19f, 16f, 16f, 19.6f, 12f, 21f)
                curveTo(8f, 19.6f, 5f, 16f, 5f, 11.5f)
                verticalLineTo(6f)
                close()
            }
        }.build()
    }

    val Download: ImageVector by lazy {
        ImageVector.Builder("Download", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 4f); verticalLineTo(15f)
                moveTo(7.5f, 10.5f); lineTo(12f, 15f); lineTo(16.5f, 10.5f)
                moveTo(5f, 19f); horizontalLineTo(19f)
            }
        }.build()
    }

    val OpenInNew: ImageVector by lazy {
        ImageVector.Builder("OpenInNew", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(14f, 4f); horizontalLineTo(20f); verticalLineTo(10f)
                moveTo(10f, 14f); lineTo(20f, 4f)
                moveTo(19f, 14f); verticalLineTo(19f); horizontalLineTo(5f); verticalLineTo(5f); horizontalLineTo(10f)
            }
        }.build()
    }

    val ArrowOutward: ImageVector by lazy {
        ImageVector.Builder("ArrowOutward", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(7f, 17f); lineTo(17f, 7f)
                moveTo(9f, 7f); horizontalLineTo(17f); verticalLineTo(15f)
            }
        }.build()
    }

    val McpPlug: ImageVector by lazy {
        ImageVector.Builder("McpPlug", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 22f); verticalLineTo(17f)
                moveTo(9f, 8f); verticalLineTo(3f)
                moveTo(15f, 8f); verticalLineTo(3f)
                moveTo(7f, 8f); horizontalLineTo(17f)
                verticalLineTo(12f)
                curveTo(17f, 14.76f, 14.76f, 17f, 12f, 17f)
                curveTo(9.24f, 17f, 7f, 14.76f, 7f, 12f)
                close()
            }
        }.build()
    }
}

private fun DrawScope.drawClipboard(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    drawRoundRect(
        color = color,
        topLeft = Offset(w * 0.2f, h * 0.18f),
        size = Size(w * 0.6f, h * 0.7f),
        cornerRadius = CornerRadius(w * 0.1f, w * 0.1f),
        style = stroke
    )
    drawRoundRect(
        color = color,
        topLeft = Offset(w * 0.35f, h * 0.1f),
        size = Size(w * 0.3f, h * 0.14f),
        cornerRadius = CornerRadius(w * 0.05f, w * 0.05f),
        style = stroke
    )
    drawLine(color, Offset(w * 0.33f, h * 0.48f), Offset(w * 0.67f, h * 0.48f), stroke.width, StrokeCap.Round)
    drawLine(color, Offset(w * 0.33f, h * 0.64f), Offset(w * 0.56f, h * 0.64f), stroke.width, StrokeCap.Round)
}

private fun DrawScope.drawAlarmClock(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    drawCircle(color = color, radius = w * 0.33f, center = Offset(w * 0.5f, h * 0.54f), style = stroke)
    drawLine(color, Offset(w * 0.5f, h * 0.54f), Offset(w * 0.5f, h * 0.37f), stroke.width, StrokeCap.Round)
    drawLine(color, Offset(w * 0.5f, h * 0.54f), Offset(w * 0.63f, h * 0.6f), stroke.width, StrokeCap.Round)
    drawLine(color, Offset(w * 0.2f, h * 0.22f), Offset(w * 0.32f, h * 0.14f), stroke.width, StrokeCap.Round)
    drawLine(color, Offset(w * 0.8f, h * 0.22f), Offset(w * 0.68f, h * 0.14f), stroke.width, StrokeCap.Round)
}

private fun DrawScope.drawSensors(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    val path = Path().apply {
        moveTo(w * 0.12f, h * 0.54f)
        lineTo(w * 0.28f, h * 0.54f)
        lineTo(w * 0.38f, h * 0.24f)
        lineTo(w * 0.54f, h * 0.76f)
        lineTo(w * 0.66f, h * 0.42f)
        lineTo(w * 0.74f, h * 0.54f)
        lineTo(w * 0.88f, h * 0.54f)
    }
    drawPath(path = path, color = color, style = stroke)
}

private fun DrawScope.drawContacts(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    drawCircle(color = color, radius = w * 0.16f, center = Offset(w * 0.5f, h * 0.33f), style = stroke)
    val arcPath = Path().apply {
        moveTo(w * 0.2f, h * 0.82f)
        cubicTo(w * 0.2f, h * 0.58f, w * 0.8f, h * 0.58f, w * 0.8f, h * 0.82f)
    }
    drawPath(path = arcPath, color = color, style = stroke)
}

private fun DrawScope.drawPhoneCall(color: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    val path = Path().apply {
        moveTo(w * 0.24f, h * 0.2f)
        lineTo(w * 0.37f, h * 0.2f)
        lineTo(w * 0.42f, h * 0.36f)
        lineTo(w * 0.34f, h * 0.44f)
        cubicTo(w * 0.4f, h * 0.56f, w * 0.44f, h * 0.6f, w * 0.56f, h * 0.66f)
        lineTo(w * 0.64f, h * 0.58f)
        lineTo(w * 0.8f, h * 0.63f)
        lineTo(w * 0.8f, h * 0.76f)
        cubicTo(w * 0.8f, h * 0.82f, w * 0.72f, h * 0.84f, w * 0.66f, h * 0.82f)
        cubicTo(w * 0.38f, h * 0.74f, w * 0.26f, h * 0.62f, w * 0.18f, h * 0.34f)
        cubicTo(w * 0.16f, h * 0.28f, w * 0.18f, h * 0.2f, w * 0.24f, h * 0.2f)
        close()
    }
    drawPath(path = path, color = color, style = stroke)
}
