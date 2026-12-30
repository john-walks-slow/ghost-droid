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
data class UiDiff(
    val foregroundChanged: Boolean = false,
    val addedCount: Int = 0,
    val removedCount: Int = 0,
    val added: List<UiNode> = emptyList()
)

@Serializable
data class BatchStepResult(
    val index: Int,
    val type: String,
    val ok: Boolean,
    val errorCode: String? = null,
    val message: String = ""
)

@Serializable
data class ActRequest(
    val type: String, // tap, tap_id, long_press, swipe, text, type_into, keyevent, open_app, open_uri, wait_for_element, scroll_to_text, sleep, batch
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
    val settleMs: Long = 350L,
    val confirmed: Boolean = false,
    // Best-practice action-with-observation: none | tree | full | auto
    val returnObservation: String = "auto",
    val annotateSom: Boolean = true,
    val quality: Int = 70,
    val maxWidth: Int = 720,
    val format: String = "webp",
    // Action chunking (when type == "batch")
    val steps: List<ActRequest>? = null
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
    val message: String = "",
    // Attached post-action observation (populated per returnObservation mode)
    val snapshotId: String? = null,
    val screenSize: List<Int>? = null,
    val foregroundActivity: String? = null,
    val keyboardOpen: Boolean? = null,
    val secureSurface: Boolean? = null,
    val uiDiff: UiDiff? = null,
    val nodes: List<UiNode>? = null,
    val screenshotBase64: String? = null,
    val screenshotMime: String? = null,
    val stepResults: List<BatchStepResult>? = null
)

private data class CachedSnapshot(
    val snapshotId: String,
    val deviceId: String,
    val displayId: Int,
    val screenW: Int,
    val screenH: Int,
    val foregroundPackage: String = "",
    val nodesById: Map<Int, UiNode>
)

private class RawXmlNode(
    val text: String,
    val desc: String,
    val resId: String,
    val clickable: Boolean,
    val scrollable: Boolean,
    val editable: Boolean,
    val enabled: Boolean,
    val x1: Int,
    val y1: Int,
    val x2: Int,
    val y2: Int,
    val children: MutableList<RawXmlNode> = mutableListOf()
)

/**
 * 2026 Mobile Agent-Computer Interface (ACI):
 * - Single-call /observe with server-side Set-of-Mark (SoM) overlay & 0..1000 normalized coords
 * - Per-display foreground resolution & semantic clickable-container node merging
 * - Fast Binder touch/key injection + tiered ASCII/CJK (UID 2000 clipboard paste + ADBKeyboard fallback)
 * - Post-action settle + stuck-loop detection + honest text verification
 */
class AciEngine(private val registry: DeviceRegistry) {
    private val snapshots = ConcurrentHashMap<String, CachedSnapshot>()
    private val lastHashByDevice = ConcurrentHashMap<String, String>()
    private val sameHashStreak = ConcurrentHashMap<String, Int>()

    @Volatile
    private var cachedMainSize: Pair<Int, Int>? = null
    @Volatile
    private var cachedMainSizeAtMs: Long = 0L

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
        val (fgPkg, fgAct, kbOpen) = getForegroundAndIme(deviceId, displayId)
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
            foregroundPackage = fgPkg,
            nodesById = nodes.associateBy { it.id }
        )

        var b64: String? = null
        var mime: String? = null
        var secureSurface = false
        var outW = screenW
        var outH = screenH

        if (includeScreenshot && !unchanged) {
            val shot = runCatching { registry.rawScreenshotPng(deviceId, displayId) }.getOrNull()
            if (shot != null) {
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
        val fgBefore = if (policy != "off" && !req.confirmed) {
            val (fg, _, _) = getForegroundAndIme(deviceId, displayId)
            if (fg in sensitivePackagesStandard) {
                return ActResponse(
                    ok = false,
                    foregroundPackage = fg,
                    takeoverRequired = true,
                    errorCode = "CONFIRMATION_REQUIRED",
                    message = "Foreground app '$fg' is protected under '$policy' guardrail policy. Pass confirmed=true after user confirmation."
                )
            }
            fg
        } else {
            ""
        }

        // Action chunking: execute deterministic steps in one round-trip, observing only once at the end
        if (req.type == "batch") {
            val stepList = req.steps.orEmpty()
            if (stepList.isEmpty()) {
                return ActResponse(ok = false, errorCode = "EMPTY_BATCH", message = "batch requires non-empty steps array")
            }
            if (stepList.size > 12) {
                return ActResponse(ok = false, errorCode = "BATCH_TOO_LARGE", message = "batch supports at most 12 steps")
            }
            val results = mutableListOf<BatchStepResult>()
            for ((idx, rawStep) in stepList.withIndex()) {
                val isLast = idx == stepList.lastIndex
                val stepReq = rawStep.copy(
                    displayId = if (rawStep.displayId != 0) rawStep.displayId else displayId,
                    confirmed = rawStep.confirmed || req.confirmed,
                    returnObservation = if (isLast) req.returnObservation else "none",
                    settleMs = if (isLast) req.settleMs else rawStep.settleMs.coerceAtMost(250L)
                )
                val res = act(deviceId, stepReq, policy)
                results.add(
                    BatchStepResult(
                        index = idx,
                        type = stepReq.type,
                        ok = res.ok,
                        errorCode = res.errorCode,
                        message = res.message
                    )
                )
                if (!res.ok) {
                    return res.copy(
                        message = "Batch stopped at step $idx (${stepReq.type}): ${res.message}",
                        stepResults = results
                    )
                }
                if (isLast) {
                    return res.copy(
                        message = "Completed ${results.size} batched steps",
                        stepResults = results
                    )
                }
            }
        }

        val (screenW, screenH) = getDisplaySize(deviceId, displayId)
        val prevHash = lastHashByDevice[devKey] ?: ""
        val prevSnapshot = snapshots[devKey]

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

        suspend fun fastTap(tx: Int, ty: Int) {
            if (!registry.injectTap(displayId, tx.toFloat(), ty.toFloat())) {
                registry.shell(deviceId, "input ${dFlag}tap $tx $ty")
            }
        }

        suspend fun fastKey(keycodeStr: String) {
            val numericCode = resolveKeyCodeInt(keycodeStr)
            if (numericCode != null && registry.injectKey(displayId, numericCode)) {
                return
            }
            registry.shell(deviceId, "input ${dFlag}keyevent $keycodeStr")
        }

        var typedNonAscii = false

        when (req.type) {
            "tap" -> {
                val tx = resolveCoord(req.x ?: error("Missing x"), screenW)
                val ty = resolveCoord(req.y ?: error("Missing y"), screenH)
                fastTap(tx, ty)
            }
            "tap_id" -> {
                val (node, err) = resolveNode()
                if (err != null) return err
                fastTap(node!!.center[0], node.center[1])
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
                fastKey(kc)
            }
            "text" -> {
                val txt = req.text ?: ""
                typedNonAscii = txt.any { it.code !in 32..126 }
                val err = inputTextTiered(deviceId, displayId, txt)
                if (err != null) return err
            }
            "type_into" -> {
                if (req.elementId != null) {
                    val (node, err) = resolveNode()
                    if (err != null) return err
                    fastTap(node!!.center[0], node.center[1])
                    delay(180)
                } else if (req.x != null && req.y != null) {
                    val tx = resolveCoord(req.x, screenW)
                    val ty = resolveCoord(req.y, screenH)
                    fastTap(tx, ty)
                    delay(180)
                }
                if (req.clearFirst) {
                    registry.shell(deviceId, "input ${dFlag}keycombination 113 29 || input ${dFlag}keyevent 123")
                    fastKey("67")
                    delay(100)
                }
                val txt = req.text ?: ""
                typedNonAscii = txt.any { it.code !in 32..126 }
                val err = inputTextTiered(deviceId, displayId, txt)
                if (err != null) return err
                if (req.submit) {
                    delay(120)
                    fastKey("66")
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
                    delay(400)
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
                        registry.shell(deviceId, "input ${dFlag}swipe $x1 $y1 $x2 $y2 300")
                        delay(350)
                    }
                }
                return ActResponse(ok = false, errorCode = "NOT_FOUND_AFTER_SCROLL", message = "'$q' not found after $maxSwipes swipes")
            }
            "sleep" -> {
                delay(req.durationMs.toLong().coerceIn(50L, 5_000L))
            }
            else -> return ActResponse(ok = false, errorCode = "UNSUPPORTED_ACTION", message = "Unsupported action type: ${req.type}")
        }

        // Invalidate snapshot after state-changing action & wait for UI settle
        snapshots.remove(devKey)
        if (req.settleMs > 0) delay(req.settleMs.coerceAtMost(3_000L))

        var afterObs = runCatching { observe(deviceId, displayId, includeScreenshot = false) }.getOrNull()

        // Honest CJK / text verification + ADBKeyboard fallback if clipboard paste did not land
        if ((req.type == "text" || req.type == "type_into") && !req.text.isNullOrBlank()) {
            val snippet = req.text.trim().take(12)
            fun textVisible(obs: ObserveResponse?): Boolean {
                if (obs == null) return false
                return obs.nodes.any {
                    it.text.contains(snippet, ignoreCase = true) || it.desc.contains(snippet, ignoreCase = true)
                }
            }
            var verified = textVisible(afterObs)
            if (!verified && typedNonAscii) {
                val fallbackApplied = tryAdbKeyboardInput(deviceId, req.text)
                if (fallbackApplied) {
                    delay(250)
                    afterObs = runCatching { observe(deviceId, displayId, includeScreenshot = false) }.getOrNull()
                    verified = textVisible(afterObs)
                }
            }
            val hashAfter = afterObs?.screenHash ?: ""
            val changedNow = prevHash.isNotEmpty() && hashAfter.isNotEmpty() && hashAfter != prevHash
            if (!verified && !changedNow) {
                if (hashAfter.isNotEmpty()) lastHashByDevice[devKey] = hashAfter
                return ActResponse(
                    ok = false,
                    screenChanged = false,
                    screenHash = hashAfter,
                    foregroundPackage = afterObs?.foregroundPackage ?: fgBefore,
                    errorCode = "TEXT_NOT_VERIFIED",
                    message = "Text input did not appear in the UI tree and screen did not change. Ensure an EditText is focused first."
                )
            }
        }

        val newHash = afterObs?.screenHash ?: ""
        val changed = prevHash.isNotEmpty() && newHash.isNotEmpty() && newHash != prevHash
        val streak = if (newHash.isNotEmpty() && newHash == prevHash) (sameHashStreak[devKey] ?: 0) + 1 else 0
        sameHashStreak[devKey] = streak
        if (newHash.isNotEmpty()) lastHashByDevice[devKey] = newHash

        val obsMode = req.returnObservation.lowercase().trim()
        val stuck = streak >= 3
        val baseMsg = if (stuck) "Screen unchanged for $streak consecutive actions; inspect or change strategy." else "ok"
        if (obsMode == "none" || afterObs == null) {
            return ActResponse(
                ok = true,
                screenChanged = changed,
                screenHash = newHash,
                foregroundPackage = afterObs?.foregroundPackage ?: fgBefore,
                stuckWarning = stuck,
                message = baseMsg
            )
        }

        val uiDiff = prevSnapshot?.let { prev ->
            fun nodeSig(n: UiNode): String = "${n.text}|${n.desc}|${n.resId}|${n.center.getOrNull(0) ?: 0},${n.center.getOrNull(1) ?: 0}"
            val prevSigs = prev.nodesById.values.mapTo(mutableSetOf()) { nodeSig(it) }
            val currSigs = afterObs!!.nodes.mapTo(mutableSetOf()) { nodeSig(it) }
            val addedNodes = afterObs!!.nodes.filter { nodeSig(it) !in prevSigs }
            val removedCount = prevSigs.count { it !in currSigs }
            UiDiff(
                foregroundChanged = prev.foregroundPackage.isNotBlank() && prev.foregroundPackage != afterObs!!.foregroundPackage,
                addedCount = addedNodes.size,
                removedCount = removedCount,
                added = addedNodes.take(20)
            )
        }

        val needShot = when (obsMode) {
            "full" -> true
            "auto" -> stuck || afterObs!!.nodes.size <= 3
            else -> false
        }

        var shotB64: String? = null
        var shotMime: String? = null
        var shotSecure: Boolean? = null
        if (needShot) {
            val shotObs = runCatching {
                observe(
                    deviceId = deviceId,
                    displayId = displayId,
                    includeScreenshot = true,
                    annotateSom = req.annotateSom,
                    quality = req.quality,
                    maxWidth = req.maxWidth,
                    format = req.format
                )
            }.getOrNull()
            if (shotObs != null) {
                afterObs = shotObs
                shotB64 = shotObs.screenshotBase64
                shotMime = shotObs.screenshotMime
                shotSecure = shotObs.secureSurface
            }
        }

        return ActResponse(
            ok = true,
            screenChanged = changed,
            screenHash = newHash,
            foregroundPackage = afterObs!!.foregroundPackage.ifBlank { fgBefore },
            stuckWarning = stuck,
            message = baseMsg,
            snapshotId = afterObs!!.snapshotId,
            screenSize = afterObs!!.screenSize,
            foregroundActivity = afterObs!!.foregroundActivity,
            keyboardOpen = afterObs!!.keyboardOpen,
            secureSurface = shotSecure ?: afterObs!!.secureSurface,
            uiDiff = uiDiff,
            nodes = afterObs!!.nodes,
            screenshotBase64 = shotB64,
            screenshotMime = shotMime
        )
    }

    /**
     * Tiered text input:
     * 1. Pure printable ASCII -> shell-escaped `input text`
     * 2. Unicode / CJK / Emoji -> UID 2000 clipboard + KEYCODE_PASTE (279) with clipboard restore;
     *    if unavailable, falls back to explicit-package ADBKeyboard broadcast.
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

        // Primary Unicode/CJK path: UID 2000 clipboard + KEYCODE_PASTE (works on Display 0 & Virtual Displays without IME switch)
        val prevClip = registry.getClipboardText()
        val setOk = registry.setClipboardText(text)
        if (setOk) {
            delay(40)
            val pasted = registry.injectKey(displayId, 279) ||
                (registry.shell(deviceId, "input ${dFlag}keyevent 279").exitCode == 0)
            delay(140)
            if (prevClip != null) {
                registry.setClipboardText(prevClip)
            }
            if (pasted) return null
        }

        // Fallback: ADBKeyboard explicit broadcast
        if (tryAdbKeyboardInput(deviceId, text)) return null

        return ActResponse(
            ok = false,
            errorCode = "CJK_INPUT_FAILED",
            message = "Non-ASCII/CJK input failed via both Shizuku clipboard paste and ADBKeyboard."
        )
    }

    private suspend fun tryAdbKeyboardInput(deviceId: String, text: String): Boolean {
        val imeList = registry.shell(deviceId, "ime list -s").stdout
        val adbIme = "com.android.adbkeyboard/.AdbIME"
        if (!imeList.contains(adbIme)) return false

        val prevIme = registry.shell(deviceId, "settings get secure default_input_method").stdout.trim()
        val b64 = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return try {
            registry.shell(deviceId, "ime enable $adbIme && ime set $adbIme")
            delay(350)
            // Explicit package + FLAG_RECEIVER_INCLUDE_BACKGROUND (0x01000000) for Android 14+ compatibility
            val res = registry.shell(
                deviceId,
                "am broadcast -a ADB_INPUT_B64 -p com.android.adbkeyboard -f 0x01000000 --es msg '$b64'"
            )
            delay(180)
            res.exitCode == 0
        } finally {
            if (prevIme.isNotBlank() && prevIme != "null" && prevIme != adbIme) {
                registry.shell(deviceId, "ime set '$prevIme'")
            }
        }
    }

    private fun resolveKeyCodeInt(keycode: String): Int? {
        val trimmed = keycode.trim()
        trimmed.toIntOrNull()?.let { return it }
        return when (trimmed.uppercase().removePrefix("KEYCODE_")) {
            "HOME" -> 3
            "BACK" -> 4
            "DPAD_UP" -> 19
            "DPAD_DOWN" -> 20
            "DPAD_LEFT" -> 21
            "DPAD_RIGHT" -> 22
            "DPAD_CENTER" -> 23
            "VOLUME_UP" -> 24
            "VOLUME_DOWN" -> 25
            "POWER" -> 26
            "TAB" -> 61
            "SPACE" -> 62
            "ENTER" -> 66
            "DEL", "BACKSPACE" -> 67
            "MENU" -> 82
            "SEARCH" -> 84
            "ESCAPE", "ESC" -> 111
            "MOVE_END" -> 123
            "APP_SWITCH", "RECENTS" -> 187
            "PASTE" -> 279
            else -> null
        }
    }

    private suspend fun getDisplaySize(deviceId: String, displayId: Int): Pair<Int, Int> {
        if (displayId > 0) {
            val vds = registry.listVirtualDisplays(deviceId)
            vds.firstOrNull { it.displayId == displayId }?.let { return it.width to it.height }
        }
        val now = System.currentTimeMillis()
        cachedMainSize?.let { cached ->
            if (now - cachedMainSizeAtMs < 60_000L) return cached
        }
        val out = registry.shell(deviceId, "wm size").stdout
        val m = Regex("""(\d+)x(\d+)""").findAll(out).lastOrNull()
        val size = if (m != null) {
            m.groupValues[1].toInt() to m.groupValues[2].toInt()
        } else {
            1080 to 2400
        }
        cachedMainSize = size
        cachedMainSizeAtMs = now
        return size
    }

    private suspend fun getForegroundAndIme(deviceId: String, displayId: Int): Triple<String, String, Boolean> {
        val out = registry.shell(
            deviceId,
            "dumpsys activity activities | grep -E 'Display #|topResumedActivity|mResumedActivity'; dumpsys input_method | grep -m 1 'mInputShown'"
        ).stdout
        val displayHeaderRe = Regex("""Display #(\d+)""")
        val pkgActRe = Regex("""([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.$]+)""")

        var currentDisplay = -1
        var pkg = ""
        var act = ""
        for (line in out.lineSequence()) {
            val dispMatch = displayHeaderRe.find(line)
            if (dispMatch != null) {
                currentDisplay = dispMatch.groupValues[1].toIntOrNull() ?: -1
                continue
            }
            if (currentDisplay == displayId && (line.contains("topResumedActivity") || line.contains("mResumedActivity"))) {
                val m = pkgActRe.find(line)
                if (m != null) {
                    pkg = m.groupValues[1]
                    act = m.groupValues[2]
                    break
                }
            }
        }
        val kbOpen = out.contains("mInputShown=true")
        return Triple(pkg, act, kbOpen)
    }

    private fun parseUiNodes(xml: String, targetDisplayId: Int, screenW: Int, screenH: Int): List<UiNode> {
        if (xml.isBlank()) return emptyList()
        val boundsRe = Regex("""\[(\d+),(\d+)\]\[(\d+),(\d+)\]""")
        val roots = mutableListOf<RawXmlNode>()

        runCatching {
            val factory = XmlPullParserFactory.newInstance()
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml.trim()))
            var event = parser.eventType
            var insideWrongDisplay = false
            val stack = ArrayDeque<RawXmlNode?>()

            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    if (parser.name == "display") {
                        val dId = parser.getAttributeValue(null, "id")?.toIntOrNull()
                        insideWrongDisplay = (dId != null && dId != targetDisplayId)
                    } else if (parser.name == "node") {
                        if (insideWrongDisplay) {
                            stack.addLast(null)
                        } else {
                            val text = parser.getAttributeValue(null, "text")?.trim().orEmpty()
                            val desc = parser.getAttributeValue(null, "content-desc")?.trim().orEmpty()
                            val resIdFull = parser.getAttributeValue(null, "resource-id")?.trim().orEmpty()
                            val cls = parser.getAttributeValue(null, "class").orEmpty()
                            val clickable = parser.getAttributeValue(null, "clickable") == "true"
                            val scrollable = parser.getAttributeValue(null, "scrollable") == "true"
                            val editable = cls.contains("EditText")
                            val enabled = parser.getAttributeValue(null, "enabled") != "false"
                            val bStr = parser.getAttributeValue(null, "bounds").orEmpty()
                            val m = boundsRe.find(bStr)
                            val node = if (m != null) {
                                RawXmlNode(
                                    text = text,
                                    desc = desc,
                                    resId = resIdFull.substringAfterLast('/'),
                                    clickable = clickable,
                                    scrollable = scrollable,
                                    editable = editable,
                                    enabled = enabled,
                                    x1 = m.groupValues[1].toInt(),
                                    y1 = m.groupValues[2].toInt(),
                                    x2 = m.groupValues[3].toInt(),
                                    y2 = m.groupValues[4].toInt()
                                )
                            } else {
                                null
                            }
                            if (node != null) {
                                val parent = stack.lastOrNull { it != null }
                                if (parent != null) {
                                    parent.children.add(node)
                                } else {
                                    roots.add(node)
                                }
                            }
                            stack.addLast(node)
                        }
                    }
                } else if (event == XmlPullParser.END_TAG) {
                    if (parser.name == "display") {
                        insideWrongDisplay = false
                    } else if (parser.name == "node" && stack.isNotEmpty()) {
                        stack.removeLast()
                    }
                }
                event = parser.next()
            }
        }

        val result = mutableListOf<UiNode>()
        var idx = 0

        fun collectStaticLabels(node: RawXmlNode, out: LinkedHashSet<String>, absorbed: MutableSet<RawXmlNode>) {
            for (child in node.children) {
                if (child.clickable || child.editable || child.scrollable) continue
                val label = child.text.ifBlank { child.desc }
                if (label.isNotBlank()) {
                    out.add(label)
                    absorbed.add(child)
                }
                collectStaticLabels(child, out, absorbed)
            }
        }

        val absorbedNodes = HashSet<RawXmlNode>()

        fun emitNode(node: RawXmlNode) {
            if (node in absorbedNodes) {
                for (c in node.children) emitNode(c)
                return
            }
            var effectiveText = node.text
            val effectiveDesc = node.desc
            if ((node.clickable || node.editable) && effectiveText.isEmpty() && effectiveDesc.isEmpty()) {
                val labels = LinkedHashSet<String>()
                collectStaticLabels(node, labels, absorbedNodes)
                if (labels.isNotEmpty()) {
                    effectiveText = labels.joinToString(" · ").take(120)
                }
            }

            val interesting = effectiveText.isNotEmpty() || effectiveDesc.isNotEmpty() ||
                node.clickable || node.scrollable || node.editable
            if (interesting && node.x2 > node.x1 && node.y2 > node.y1) {
                val cx = (node.x1 + node.x2) / 2
                val cy = (node.y1 + node.y2) / 2
                val nx = ((cx * 1000L) / screenW.coerceAtLeast(1)).toInt().coerceIn(0, 1000)
                val ny = ((cy * 1000L) / screenH.coerceAtLeast(1)).toInt().coerceIn(0, 1000)
                val flags = buildList {
                    if (node.clickable) add("click")
                    if (node.scrollable) add("scroll")
                    if (node.editable) add("edit")
                    if (!node.enabled) add("disabled")
                }
                result.add(
                    UiNode(
                        id = idx++,
                        text = effectiveText,
                        desc = effectiveDesc,
                        resId = node.resId,
                        bounds = listOf(node.x1, node.y1, node.x2, node.y2),
                        center = listOf(cx, cy),
                        normCenter = listOf(nx, ny),
                        flags = flags
                    )
                )
            }
            for (c in node.children) emitNode(c)
        }

        for (r in roots) emitNode(r)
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
