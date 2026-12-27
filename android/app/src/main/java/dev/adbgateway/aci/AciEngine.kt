package dev.adbgateway.aci

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.util.Base64
import dev.adbgateway.adb.DeviceRegistry
import dev.adbgateway.shizuku.ShellExecResult
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class UiNode(
    val id: Int,
    val text: String = "",
    val desc: String = "",
    val resId: String = "",
    val bounds: List<Int>,
    val center: List<Int>,
    val normCenter: List<Int>,
    val flags: List<String> = emptyList()
)

@Serializable
data class ObserveResponse(
    val snapshotId: String,
    val deviceId: String,
    val displayId: Int,
    val screenSize: List<Int>,
    val screenshotSize: List<Int>,
    val foregroundPackage: String,
    val foregroundActivity: String,
    val keyboardOpen: Boolean,
    val screenHash: String,
    val unchanged: Boolean,
    val secureSurface: Boolean,
    val nodes: List<UiNode>,
    val screenshotBase64: String? = null,
    val screenshotMime: String? = null
)

@Serializable
data class ActRequest(
    val type: String, // tap, tap_id, long_press, swipe, text, type_into, keyevent, open_app, open_uri, wait_for_element, scroll_to_text
    val displayId: Int = 0,
    val snapshotId: String? = null,
    val elementId: Int? = null,
    val coordSpace: String = "device_px", // device_px | normalized_1000
    val x: Int? = null,
    val y: Int? = null,
    val x1: Int? = null,
    val y1: Int? = null,
    val x2: Int? = null,
    val y2: Int? = null,
    val durationMs: Int = 300,
    val text: String? = null,
    val clearFirst: Boolean = false,
    val submit: Boolean = false,
    val keycode: String? = null,
    val packageName: String? = null,
    val activity: String? = null,
    val uri: String? = null,
    val query: String? = null,
    val direction: String = "down",
    val maxSwipes: Int = 5,
    val timeoutMs: Long = 8_000L,
    val settleMs: Long = 400L,
    val confirmed: Boolean = false
)

@Serializable
data class ActResponse(
    val ok: Boolean,
    val screenChanged: Boolean = false,
    val screenHash: String = "",
    val foregroundPackage: String = "",
    val stuckWarning: Boolean = false,
    val takeoverRequired: Boolean = false,
    val errorCode: String? = null,
    val message: String = ""
)

private data class CachedSnapshot(
    val snapshotId: String,
    val deviceId: String,
    val displayId: Int,
    val screenW: Int,
    val screenH: Int,
    val nodesById: Map<Int, UiNode>
)

/**
 * 2026 Mobile Agent-Computer Interface (ACI):
 * - Single-call /observe with server-side Set-of-Mark (SoM) overlay & 0..1000 normalized coords
 * - Tiered ASCII/CJK (ADBKeyboard) input with automatic IME restore
 * - Semantic & compound actions (tap_id, type_into, open_app, wait_for_element, scroll_to_text)
 * - Post-action settle + stuck-loop detection + sensitive-action guardrails
 */
class AciEngine(private val registry: DeviceRegistry) {
    private val snapshots = ConcurrentHashMap<String, CachedSnapshot>()
    private val lastHashByDevice = ConcurrentHashMap<String, String>()
    private val sameHashStreak = ConcurrentHashMap<String, Int>()

    private val sensitivePackagesStandard = setOf(
        "com.eg.android.AlipayGphone",
        "com.google.android.apps.walletnfcrel",
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.onepassword.android",
        "com.x8bit.bitwarden",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller"
    )

    private val dangerousShellRegex = Regex(
        """\b(pm\s+uninstall|pm\s+clear|rm\s+-rf\s+/sdcard|rm\s+-rf\s+/data|reboot|format)\b""",
        RegexOption.IGNORE_CASE
    )

    fun checkShellGuardrail(command: String, policy: String, confirmed: Boolean): String? {
        if (policy == "off" || confirmed) return null
        if (dangerousShellRegex.containsMatchIn(command)) {
            return "Blocked dangerous shell command under '$policy' guardrail policy. Re-send with confirmed=true after user approval."
        }
        return null
    }

    suspend fun observe(
        deviceId: String,
        displayId: Int = 0,
        includeScreenshot: Boolean = true,
        annotateSom: Boolean = true,
        quality: Int = 70,
        maxWidth: Int = 720,
        format: String = "webp",
        ifNoneMatch: String? = null
    ): ObserveResponse {
        val (screenW, screenH) = getDisplaySize(deviceId, displayId)
        val (fgPkg, fgAct, kbOpen) = getForegroundAndIme(deviceId)
        val rawXml = runCatching { registry.uiTree(deviceId, displayId) }.getOrDefault("")
        val nodes = parseUiNodes(rawXml, displayId, screenW, screenH)

        val digestInput = buildString {
            append(fgPkg).append('|').append(fgAct).append('|').append(kbOpen).append('|')
            nodes.forEach { n ->
                append(n.text).append(':').append(n.desc).append(':').append(n.bounds.joinToString(",")).append(';')
            }
        }
        val screenHash = sha256Short(digestInput)
        val unchanged = !ifNoneMatch.isNullOrBlank() && ifNoneMatch == screenHash

        val snapshotId = UUID.randomUUID().toString().take(12)
        snapshots["$deviceId:$displayId"] = CachedSnapshot(
            snapshotId = snapshotId,
            deviceId = deviceId,
            displayId = displayId,
            screenW = screenW,
            screenH = screenH,
            nodesById = nodes.associateBy { it.id }
        )

        var b64: String? = null
        var mime: String? = null
        var secureSurface = false
        var outW = screenW
        var outH = screenH

        if (includeScreenshot && !unchanged) {
            val shot = registry.rawScreenshotPng(deviceId, displayId)
            secureSurface = shot.second
            val pngBytes = shot.first
            if (pngBytes.isNotEmpty()) {
                val decoded = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
                if (decoded != null) {
                    val working = decoded.copy(Bitmap.Config.ARGB_8888, true)
                    decoded.recycle()
                    if (annotateSom && nodes.isNotEmpty()) {
                        drawSetOfMark(working, nodes)
                    }
                    val scaled = if (maxWidth > 0 && working.width > maxWidth) {
                        val targetH = (working.height.toFloat() * maxWidth / working.width).toInt().coerceAtLeast(1)
                        Bitmap.createScaledBitmap(working, maxWidth, targetH, true).also { working.recycle() }
                    } else {
                        working
                    }
                    outW = scaled.width
                    outH = scaled.height
                    val (compressed, outMime) = compressBitmap(scaled, quality, format)
                    scaled.recycle()
                    b64 = Base64.encodeToString(compressed, Base64.NO_WRAP)
                    mime = outMime
                }
            }
        }

        return ObserveResponse(
            snapshotId = snapshotId,
            deviceId = deviceId,
            displayId = displayId,
            screenSize = listOf(screenW, screenH),
            screenshotSize = listOf(outW, outH),
            foregroundPackage = fgPkg,
            foregroundActivity = fgAct,
            keyboardOpen = kbOpen,
            screenHash = screenHash,
            unchanged = unchanged,
            secureSurface = secureSurface,
            nodes = nodes,
            screenshotBase64 = b64,
            screenshotMime = mime
        )
    }

    suspend fun act(deviceId: String, req: ActRequest, policy: String): ActResponse {
        val displayId = req.displayId
        val devKey = "$deviceId:$displayId"
        val (fgBefore, _, _) = getForegroundAndIme(deviceId)

        if (policy != "off" && !req.confirmed && fgBefore in sensitivePackagesStandard) {
            return ActResponse(
                ok = false,
                foregroundPackage = fgBefore,
                takeoverRequired = true,
                errorCode = "CONFIRMATION_REQUIRED",
                message = "Foreground app '$fgBefore' is protected under '$policy' guardrail policy. Pass confirmed=true after user confirmation."
            )
        }

        val (screenW, screenH) = getDisplaySize(deviceId, displayId)
        val prevHash = lastHashByDevice[devKey] ?: ""

        fun resolveCoord(v: Int, maxDim: Int): Int =
            if (req.coordSpace == "normalized_1000") (v.coerceIn(0, 1000) * maxDim) / 1000 else v

        fun resolveNode(): Pair<UiNode?, ActResponse?> {
            val cached = snapshots[devKey]
                ?: return null to ActResponse(ok = false, errorCode = "STALE_SNAPSHOT", message = "No active snapshot; call /observe first")
            if (req.snapshotId != null && req.snapshotId != cached.snapshotId) {
                return null to ActResponse(ok = false, errorCode = "STALE_SNAPSHOT", message = "Snapshot ${req.snapshotId} is stale (current: ${cached.snapshotId})")
            }
            val node = req.elementId?.let { cached.nodesById[it] }
                ?: return null to ActResponse(ok = false, errorCode = "ELEMENT_NOT_FOUND", message = "Element ${req.elementId} not found in snapshot")
            return node to null
        }

        val dFlag = if (displayId > 0) "-d $displayId " else ""

        when (req.type) {
            "tap" -> {
                val tx = resolveCoord(req.x ?: error("Missing x"), screenW)
                val ty = resolveCoord(req.y ?: error("Missing y"), screenH)
                registry.shell(deviceId, "input ${dFlag}tap $tx $ty")
            }
            "tap_id" -> {
                val (node, err) = resolveNode()
                if (err != null) return err
                registry.shell(deviceId, "input ${dFlag}tap ${node!!.center[0]} ${node.center[1]}")
            }
            "long_press" -> {
                val (tx, ty) = if (req.elementId != null) {
                    val (node, err) = resolveNode()
                    if (err != null) return err
                    node!!.center[0] to node.center[1]
                } else {
                    resolveCoord(req.x ?: error("Missing x"), screenW) to resolveCoord(req.y ?: error("Missing y"), screenH)
                }
                val dur = req.durationMs.coerceIn(400, 5000)
                registry.shell(deviceId, "input ${dFlag}swipe $tx $ty $tx $ty $dur")
            }
            "swipe" -> {
                val sx1 = resolveCoord(req.x1 ?: error("Missing x1"), screenW)
                val sy1 = resolveCoord(req.y1 ?: error("Missing y1"), screenH)
                val sx2 = resolveCoord(req.x2 ?: error("Missing x2"), screenW)
                val sy2 = resolveCoord(req.y2 ?: error("Missing y2"), screenH)
                registry.shell(deviceId, "input ${dFlag}swipe $sx1 $sy1 $sx2 $sy2 ${req.durationMs}")
            }
            "keyevent" -> {
                val kc = req.keycode ?: error("Missing keycode")
                registry.shell(deviceId, "input ${dFlag}keyevent $kc")
            }
            "text" -> {
                val err = inputTextTiered(deviceId, displayId, req.text ?: "")
                if (err != null) return err
            }
            "type_into" -> {
                if (req.elementId != null) {
                    val (node, err) = resolveNode()
                    if (err != null) return err
                    registry.shell(deviceId, "input ${dFlag}tap ${node!!.center[0]} ${node.center[1]}")
                    delay(200)
                } else if (req.x != null && req.y != null) {
                    val tx = resolveCoord(req.x, screenW)
                    val ty = resolveCoord(req.y, screenH)
                    registry.shell(deviceId, "input ${dFlag}tap $tx $ty")
                    delay(200)
                }
                if (req.clearFirst) {
                    registry.shell(deviceId, "input ${dFlag}keycombination 113 29 || input ${dFlag}keyevent 123")
                    registry.shell(deviceId, "input ${dFlag}keyevent 67")
                    delay(120)
                }
                val err = inputTextTiered(deviceId, displayId, req.text ?: "")
                if (err != null) return err
                if (req.submit) {
                    delay(150)
                    registry.shell(deviceId, "input ${dFlag}keyevent 66")
                }
            }
            "open_app" -> {
                val pkg = req.packageName ?: error("Missing packageName")
                val act = req.activity
                val dispArg = if (displayId > 0) "--display $displayId " else ""
                val cmd = if (!act.isNullOrBlank()) {
                    "am start ${dispArg}-n $pkg/$act"
                } else {
                    "am start ${dispArg}-n \$(cmd package resolve-activity --brief $pkg | tail -n 1)"
                }
                val res = registry.shell(deviceId, cmd)
                if (res.exitCode != 0) {
                    return ActResponse(ok = false, errorCode = "LAUNCH_FAILED", message = res.stderr.ifBlank { res.stdout })
                }
            }
            "open_uri" -> {
                val uri = req.uri ?: error("Missing uri")
                val dispArg = if (displayId > 0) "--display $displayId " else ""
                val safeUri = uri.replace("'", "'\\''")
                registry.shell(deviceId, "am start ${dispArg}-a android.intent.action.VIEW -d '$safeUri'")
            }
            "wait_for_element" -> {
                val q = req.query?.lowercase() ?: error("Missing query")
                val deadline = System.currentTimeMillis() + req.timeoutMs.coerceIn(500L, 30_000L)
                while (System.currentTimeMillis() < deadline) {
                    val obs = observe(deviceId, displayId, includeScreenshot = false)
                    val found = obs.nodes.any {
                        it.text.lowercase().contains(q) || it.desc.lowercase().contains(q) || it.resId.lowercase().contains(q)
                    }
                    if (found) {
                        return ActResponse(ok = true, screenChanged = true, screenHash = obs.screenHash, foregroundPackage = obs.foregroundPackage, message = "Found '$q'")
                    }
                    delay(500)
                }
                return ActResponse(ok = false, errorCode = "WAIT_TIMEOUT", message = "Element matching '$q' not found within ${req.timeoutMs}ms")
            }
            "scroll_to_text" -> {
                val q = req.query?.lowercase() ?: error("Missing query")
                val maxSwipes = req.maxSwipes.coerceIn(1, 12)
                repeat(maxSwipes + 1) { attempt ->
                    val obs = observe(deviceId, displayId, includeScreenshot = false)
                    val found = obs.nodes.any {
                        it.text.lowercase().contains(q) || it.desc.lowercase().contains(q)
                    }
                    if (found) {
                        return ActResponse(ok = true, screenChanged = attempt > 0, screenHash = obs.screenHash, foregroundPackage = obs.foregroundPackage, message = "Found '$q' after $attempt swipes")
                    }
                    if (attempt < maxSwipes) {
                        val (x1, y1, x2, y2) = when (req.direction.lowercase()) {
                            "up" -> listOf(screenW / 2, (screenH * 0.3).toInt(), screenW / 2, (screenH * 0.75).toInt())
                            "left" -> listOf((screenW * 0.8).toInt(), screenH / 2, (screenW * 0.2).toInt(), screenH / 2)
                            "right" -> listOf((screenW * 0.2).toInt(), screenH / 2, (screenW * 0.8).toInt(), screenH / 2)
                            else -> listOf(screenW / 2, (screenH * 0.75).toInt(), screenW / 2, (screenH * 0.25).toInt())
                        }
                        registry.shell(deviceId, "input ${dFlag}swipe $x1 $y1 $x2 $y2 320")
                        delay(450)
                    }
                }
                return ActResponse(ok = false, errorCode = "NOT_FOUND_AFTER_SCROLL", message = "'$q' not found after $maxSwipes swipes")
            }
            else -> return ActResponse(ok = false, errorCode = "UNSUPPORTED_ACTION", message = "Unsupported action type: ${req.type}")
        }

        // Invalidate snapshot after state-changing action & wait for UI settle
        snapshots.remove(devKey)
        if (req.settleMs > 0) delay(req.settleMs.coerceAtMost(3_000L))

        val afterObs = runCatching { observe(deviceId, displayId, includeScreenshot = false) }.getOrNull()
        val newHash = afterObs?.screenHash ?: ""
        val changed = prevHash.isNotEmpty() && newHash.isNotEmpty() && newHash != prevHash
        val streak = if (newHash.isNotEmpty() && newHash == prevHash) (sameHashStreak[devKey] ?: 0) + 1 else 0
        sameHashStreak[devKey] = streak
        if (newHash.isNotEmpty()) lastHashByDevice[devKey] = newHash

        return ActResponse(
            ok = true,
            screenChanged = changed,
            screenHash = newHash,
            foregroundPackage = afterObs?.foregroundPackage ?: fgBefore,
            stuckWarning = streak >= 3,
            message = if (streak >= 3) "Screen unchanged for $streak consecutive actions" else "ok"
        )
    }

    /**
     * Tiered text input:
     * 1. Pure printable ASCII -> shell-escaped `input text`
     * 2. Unicode / CJK / Emoji -> ADBKeyboard (`ADB_INPUT_B64`) with automatic IME save/restore
     */
    private suspend fun inputTextTiered(deviceId: String, displayId: Int, text: String): ActResponse? {
        if (text.isEmpty()) return null
        val dFlag = if (displayId > 0) "-d $displayId " else ""
        val isAscii = text.all { it.code in 32..126 }
        if (isAscii) {
            val escaped = text.replace(" ", "%s").replace("'", "'\\''")
            val res = registry.shell(deviceId, "input ${dFlag}text '$escaped'")
            return if (res.exitCode == 0) null else ActResponse(ok = false, errorCode = "INPUT_FAILED", message = res.stderr)
        }

        // Unicode / CJK path via ADBKeyboard
        val imeList = registry.shell(deviceId, "ime list -s").stdout
        val adbIme = "com.android.adbkeyboard/.AdbIME"
        if (!imeList.contains(adbIme)) {
            return ActResponse(
                ok = false,
                errorCode = "CJK_IME_REQUIRED",
                message = "Non-ASCII/Chinese text requires ADBKeyboard ($adbIme). Install ADBKeyboard.apk and run `ime enable $adbIme`."
            )
        }
        val prevIme = registry.shell(deviceId, "settings get secure default_input_method").stdout.trim()
        val b64 = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        try {
            registry.shell(deviceId, "ime enable $adbIme && ime set $adbIme")
            delay(180)
            registry.shell(deviceId, "am broadcast -a ADB_INPUT_B64 --es msg '$b64'")
            delay(150)
        } finally {
            if (prevIme.isNotBlank() && prevIme != "null" && prevIme != adbIme) {
                registry.shell(deviceId, "ime set '$prevIme'")
            }
        }
        return null
    }

    private suspend fun getDisplaySize(deviceId: String, displayId: Int): Pair<Int, Int> {
        if (displayId > 0) {
            val vds = registry.listVirtualDisplays(deviceId)
            vds.firstOrNull { it.displayId == displayId }?.let { return it.width to it.height }
        }
        val out = registry.shell(deviceId, "wm size").stdout
        val m = Regex("""(\d+)x(\d+)""").findAll(out).lastOrNull()
        return if (m != null) {
            m.groupValues[1].toInt() to m.groupValues[2].toInt()
        } else {
            1080 to 2400
        }
    }

    private suspend fun getForegroundAndIme(deviceId: String): Triple<String, String, Boolean> {
        val out = registry.shell(
            deviceId,
            "dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | head -n 1; dumpsys input_method | grep -m 1 'mInputShown'"
        ).stdout
        val pkgAct = Regex("([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.$]+)").find(out)
        val pkg = pkgAct?.groupValues?.getOrNull(1) ?: ""
        val act = pkgAct?.groupValues?.getOrNull(2) ?: ""
        val kbOpen = out.contains("mInputShown=true")
        return Triple(pkg, act, kbOpen)
    }

    private fun parseUiNodes(xml: String, targetDisplayId: Int, screenW: Int, screenH: Int): List<UiNode> {
        if (xml.isBlank()) return emptyList()
        val result = mutableListOf<UiNode>()
        val boundsRe = Regex("""\[(\d+),(\d+)\]\[(\d+),(\d+)\]""")
        runCatching {
            val factory = XmlPullParserFactory.newInstance()
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml.trim()))
            var event = parser.eventType
            var insideWrongDisplay = false
            var idx = 0

            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    if (parser.name == "display") {
                        val dId = parser.getAttributeValue(null, "id")?.toIntOrNull()
                        insideWrongDisplay = (dId != null && dId != targetDisplayId)
                    } else if (parser.name == "node" && !insideWrongDisplay) {
                        val text = parser.getAttributeValue(null, "text")?.trim().orEmpty()
                        val desc = parser.getAttributeValue(null, "content-desc")?.trim().orEmpty()
                        val resIdFull = parser.getAttributeValue(null, "resource-id")?.trim().orEmpty()
                        val cls = parser.getAttributeValue(null, "class").orEmpty()
                        val clickable = parser.getAttributeValue(null, "clickable") == "true"
                        val scrollable = parser.getAttributeValue(null, "scrollable") == "true"
                        val editable = cls.contains("EditText")
                        val enabled = parser.getAttributeValue(null, "enabled") != "false"
                        if (text.isNotEmpty() || desc.isNotEmpty() || clickable || scrollable || editable) {
                            val bStr = parser.getAttributeValue(null, "bounds").orEmpty()
                            val m = boundsRe.find(bStr)
                            if (m != null) {
                                val x1 = m.groupValues[1].toInt()
                                val y1 = m.groupValues[2].toInt()
                                val x2 = m.groupValues[3].toInt()
                                val y2 = m.groupValues[4].toInt()
                                if (x2 > x1 && y2 > y1) {
                                    val cx = (x1 + x2) / 2
                                    val cy = (y1 + y2) / 2
                                    val nx = ((cx * 1000L) / screenW.coerceAtLeast(1)).toInt().coerceIn(0, 1000)
                                    val ny = ((cy * 1000L) / screenH.coerceAtLeast(1)).toInt().coerceIn(0, 1000)
                                    val flags = buildList {
                                        if (clickable) add("click")
                                        if (scrollable) add("scroll")
                                        if (editable) add("edit")
                                        if (!enabled) add("disabled")
                                    }
                                    result.add(
                                        UiNode(
                                            id = idx++,
                                            text = text,
                                            desc = desc,
                                            resId = resIdFull.substringAfterLast('/'),
                                            bounds = listOf(x1, y1, x2, y2),
                                            center = listOf(cx, cy),
                                            normCenter = listOf(nx, ny),
                                            flags = flags
                                        )
                                    )
                                }
                            }
                        }
                    }
                } else if (event == XmlPullParser.END_TAG && parser.name == "display") {
                    insideWrongDisplay = false
                }
                event = parser.next()
            }
        }
        return result
    }

    private fun drawSetOfMark(bitmap: Bitmap, nodes: List<UiNode>) {
        val canvas = Canvas(bitmap)
        val boxPaint = Paint().apply {
            color = Color.argb(220, 239, 68, 68)
            style = Paint.Style.STROKE
            strokeWidth = 3f
            isAntiAlias = true
        }
        val bgPaint = Paint().apply {
            color = Color.argb(230, 220, 38, 38)
            style = Paint.Style.FILL
        }
        val textPaint = Paint().apply {
            color = Color.WHITE
            textSize = 26f
            isAntiAlias = true
            isFakeBoldText = true
        }
        val textBounds = Rect()
        nodes.take(120).forEach { n ->
            val x1 = n.bounds[0].toFloat()
            val y1 = n.bounds[1].toFloat()
            val x2 = n.bounds[2].toFloat()
            val y2 = n.bounds[3].toFloat()
            canvas.drawRect(x1, y1, x2, y2, boxPaint)
            val label = n.id.toString()
            textPaint.getTextBounds(label, 0, label.length, textBounds)
            val pad = 6f
            val lw = textBounds.width() + pad * 2
            val lh = textBounds.height() + pad * 2
            val top = (y1 - lh).coerceAtLeast(0f)
            canvas.drawRect(x1, top, x1 + lw, top + lh, bgPaint)
            canvas.drawText(label, x1 + pad, top + lh - pad, textPaint)
        }
    }

    private fun compressBitmap(bmp: Bitmap, quality: Int, format: String): Pair<ByteArray, String> {
        val out = ByteArrayOutputStream()
        val (compressFmt, mime) = when (format.lowercase()) {
            "jpeg", "jpg" -> Bitmap.CompressFormat.JPEG to "image/jpeg"
            "png" -> Bitmap.CompressFormat.PNG to "image/png"
            else -> {
                val webpFmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                webpFmt to "image/webp"
            }
        }
        bmp.compress(compressFmt, quality.coerceIn(10, 100), out)
        return out.toByteArray() to mime
    }

    private fun sha256Short(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.take(8).joinToString("") { "%02x".format(it) }
    }
}
