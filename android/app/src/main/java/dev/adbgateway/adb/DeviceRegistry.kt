package dev.adbgateway.adb

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import dev.adbgateway.shizuku.CaptureResult
import dev.adbgateway.shizuku.ShellExecResult
import dev.adbgateway.shizuku.ShizukuManager
import dev.adbgateway.shizuku.ShizukuState
import dev.adbgateway.shizuku.VirtualDisplayInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream

@Serializable
data class DeviceInfo(
    val id: String,
    val type: String,
    val status: String,
    val model: String
)

class DeviceRegistry(
    private val shizuku: ShizukuManager
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val opLock = Mutex()
    private val vdLock = Mutex()

    private val _activeVirtualDisplayId = MutableStateFlow<Int?>(null)
    val activeVirtualDisplayId: StateFlow<Int?> = _activeVirtualDisplayId.asStateFlow()

    fun listDevices(): List<DeviceInfo> {
        val localStatus = if (shizuku.state.value == ShizukuState.CONNECTED) "online" else "offline"
        return listOf(
            DeviceInfo(
                id = "local",
                type = "shizuku",
                status = localStatus,
                model = "${Build.MANUFACTURER} ${Build.MODEL}"
            )
        )
    }

    /**
     * Resolve display target:
     * - explicitDisplayId takes precedence if provided
     * - display == "main" -> 0
     * - display == "virtual" (default) -> lazily creates & caches a reusable off-screen virtual display
     */
    suspend fun resolveDisplayId(display: String?, explicitDisplayId: Int?): Int {
        if (explicitDisplayId != null) return explicitDisplayId
        if (display.equals("main", ignoreCase = true)) return 0
        return vdLock.withLock {
            val existing = listVirtualDisplays("local")
            val cached = _activeVirtualDisplayId.value
            if (cached != null && existing.any { it.displayId == cached }) {
                return@withLock cached
            }
            if (existing.isNotEmpty()) {
                val id = existing.first().displayId
                _activeVirtualDisplayId.value = id
                return@withLock id
            }
            val created = createVirtualDisplay(
                deviceId = "local",
                name = "ai-agent-vd",
                width = 1080,
                height = 2400,
                densityDpi = 420,
                systemDecorations = false,
                destroyContentOnClose = true
            )
            _activeVirtualDisplayId.value = created.displayId
            created.displayId
        }
    }

    suspend fun shell(deviceId: String, command: String, timeoutMs: Long = 30_000L): ShellExecResult =
        opLock.withLock {
            withContext(Dispatchers.IO) {
                val svc = shizuku.shellService ?: error("Shizuku is not connected")
                val raw = svc.exec(command, timeoutMs)
                json.decodeFromString<ShellExecResult>(raw)
            }
        }

    suspend fun rawScreenshotPng(deviceId: String, displayId: Int = 0): Pair<ByteArray, Boolean> =
        opLock.withLock {
            withContext(Dispatchers.IO) {
                val svc = shizuku.shellService ?: error("Shizuku is not connected")
                if (displayId > 0) {
                    val tmpPath = "/data/local/tmp/adb_gw_vd_${displayId}.png"
                    val capJson = svc.captureVirtualDisplayToFile(displayId, tmpPath)
                    val cap = json.decodeFromString<CaptureResult>(capJson)
                    check(cap.ok) { cap.error.ifBlank { "Virtual display capture failed" } }
                    val bytes = svc.readFile(cap.path)
                    bytes to cap.secureSurface
                } else {
                    svc.screencapPng() to false
                }
            }
        }

    suspend fun screenshot(
        deviceId: String,
        displayId: Int = 0,
        quality: Int = 75,
        maxWidth: Int = 1080,
        format: String = "webp",
        region: List<Int>? = null
    ): Triple<ByteArray, String, Boolean> = withContext(Dispatchers.IO) {
        val (pngBytes, secureSurface) = rawScreenshotPng(deviceId, displayId)
        check(pngBytes.isNotEmpty()) { "Empty screenshot returned" }
        if (format == "png" && maxWidth <= 0 && region == null) {
            return@withContext Triple(pngBytes, "image/png", secureSurface)
        }
        val decoded = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
            ?: return@withContext Triple(pngBytes, "image/png", secureSurface)

        val cropped = if (region != null && region.size == 4) {
            val rx0 = region[0].coerceIn(0, decoded.width - 1)
            val ry0 = region[1].coerceIn(0, decoded.height - 1)
            val rx1 = region[2].coerceIn(rx0 + 1, decoded.width)
            val ry1 = region[3].coerceIn(ry0 + 1, decoded.height)
            Bitmap.createBitmap(decoded, rx0, ry0, rx1 - rx0, ry1 - ry0).also { decoded.recycle() }
        } else {
            decoded
        }

        val scaled = if (maxWidth > 0 && cropped.width > maxWidth) {
            val targetH = (cropped.height.toFloat() * maxWidth / cropped.width).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(cropped, maxWidth, targetH, true).also { cropped.recycle() }
        } else {
            cropped
        }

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
        scaled.compress(compressFmt, quality.coerceIn(10, 100), out)
        scaled.recycle()
        Triple(out.toByteArray(), mime, secureSurface)
    }

    suspend fun uiTree(deviceId: String, displayId: Int = 0): String =
        opLock.withLock {
            withContext(Dispatchers.IO) {
                val svc = shizuku.shellService ?: error("Shizuku is not connected")
                svc.dumpUiTree(displayId)
            }
        }

    suspend fun createVirtualDisplay(
        deviceId: String,
        name: String,
        width: Int,
        height: Int,
        densityDpi: Int,
        systemDecorations: Boolean,
        destroyContentOnClose: Boolean
    ): VirtualDisplayInfo = withContext(Dispatchers.IO) {
        val svc = shizuku.shellService ?: error("Shizuku is not connected")
        val raw = svc.createVirtualDisplay(name, width, height, densityDpi, systemDecorations, destroyContentOnClose)
        if (raw.contains("\"error\"")) error(raw)
        val info = json.decodeFromString<VirtualDisplayInfo>(raw)
        _activeVirtualDisplayId.value = info.displayId
        info
    }

    suspend fun listVirtualDisplays(deviceId: String): List<VirtualDisplayInfo> = withContext(Dispatchers.IO) {
        val svc = shizuku.shellService ?: return@withContext emptyList()
        val list = runCatching { json.decodeFromString<List<VirtualDisplayInfo>>(svc.listVirtualDisplays()) }.getOrDefault(emptyList())
        if (_activeVirtualDisplayId.value != null && list.none { it.displayId == _activeVirtualDisplayId.value }) {
            _activeVirtualDisplayId.value = list.firstOrNull()?.displayId
        }
        list
    }

    suspend fun destroyVirtualDisplay(deviceId: String, displayId: Int): Boolean = withContext(Dispatchers.IO) {
        val svc = shizuku.shellService ?: error("Shizuku is not connected")
        val ok = svc.destroyVirtualDisplay(displayId)
        if (ok && _activeVirtualDisplayId.value == displayId) {
            _activeVirtualDisplayId.value = null
        }
        ok
    }

    suspend fun tunePhantomProcessKiller(): ShellExecResult = shell(
        "local",
        "device_config set_sync_disabled_for_tests persistent && " +
            "device_config put activity_manager max_phantom_processes 2147483647 && " +
            "settings put global settings_enable_monitor_phantom_procs false"
    )

    suspend fun pushFile(deviceId: String, remotePath: String, data: ByteArray, install: Boolean): ShellExecResult =
        opLock.withLock {
            withContext(Dispatchers.IO) {
                val svc = shizuku.shellService ?: error("Shizuku is not connected")
                check(svc.writeFile(remotePath, data)) { "Failed to write $remotePath" }
                if (install) {
                    json.decodeFromString<ShellExecResult>(svc.exec("pm install -r '$remotePath'", 90_000L))
                } else {
                    ShellExecResult(0, "Written ${data.size} bytes to $remotePath", "")
                }
            }
        }

    suspend fun getClipboardText(): String? = withContext(Dispatchers.IO) {
        runCatching { shizuku.shellService?.getClipboardText() }.getOrNull()
    }

    suspend fun setClipboardText(text: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { shizuku.shellService?.setClipboardText(text) == true }.getOrDefault(false)
    }

    suspend fun injectTap(displayId: Int, x: Float, y: Float): Boolean = withContext(Dispatchers.IO) {
        val svc = shizuku.shellService ?: return@withContext false
        runCatching {
            val downTime = SystemClock.uptimeMillis()
            val downOk = svc.injectTouchEvent(displayId, MotionEvent.ACTION_DOWN, x, y, downTime, downTime)
            if (!downOk) return@runCatching false
            Thread.sleep(25L)
            svc.injectTouchEvent(displayId, MotionEvent.ACTION_UP, x, y, downTime, SystemClock.uptimeMillis())
        }.getOrDefault(false)
    }

    suspend fun injectKey(displayId: Int, keyCode: Int): Boolean = withContext(Dispatchers.IO) {
        val svc = shizuku.shellService ?: return@withContext false
        runCatching { svc.injectKeyEvent(displayId, keyCode) }.getOrDefault(false)
    }

    suspend fun pullFile(deviceId: String, remotePath: String): ByteArray =
        opLock.withLock {
            withContext(Dispatchers.IO) {
                val svc = shizuku.shellService ?: error("Shizuku is not connected")
                svc.readFile(remotePath)
            }
        }
}
