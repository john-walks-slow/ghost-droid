package dev.adbgateway.shizuku

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import kotlinx.serialization.Serializable
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class VirtualDisplayInfo(
    val displayId: Int,
    val name: String,
    val width: Int,
    val height: Int,
    val densityDpi: Int,
    val trusted: Boolean = false,
    val imePolicyApplied: String = "default",
    val flagRung: Int = -1,
    val warnings: List<String> = emptyList()
)

@Serializable
data class CaptureResult(
    val ok: Boolean,
    val path: String = "",
    val secureSurface: Boolean = false,
    val error: String = ""
)

private class ActiveVirtualDisplay(
    val info: VirtualDisplayInfo,
    val virtualDisplay: VirtualDisplay,
    val imageReader: ImageReader,
    val prevImePolicy: Int?,
    @Volatile var isPreviewAttached: Boolean = false,
    @Volatile var lastPngBytes: ByteArray? = null,
    @Volatile var lastSecureSurface: Boolean = false
)

/**
 * Creates off-screen virtual displays inside Shizuku UID 2000 process using DisplayManager
 * + ImageReader for zero-exec frame capture without disturbing Display 0.
 */
class VirtualDisplayController(private val context: Context?) {
    private val active = ConcurrentHashMap<Int, ActiveVirtualDisplay>()
    private val handlerThread = HandlerThread("vd-capture").apply { start() }
    private val handler = Handler(handlerThread.looper)

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
        }
    }

    fun list(): List<VirtualDisplayInfo> = active.values.map { it.info }

    fun create(
        name: String,
        width: Int,
        height: Int,
        densityDpi: Int,
        systemDecorations: Boolean,
        destroyContentOnClose: Boolean
    ): VirtualDisplayInfo {
        val baseCtx = context ?: error("Context unavailable in UserService")
        val shellCtx = runCatching { baseCtx.createPackageContext("com.android.shell", 0) }.getOrElse {
            object : android.content.ContextWrapper(baseCtx) {
                override fun getPackageName(): String = "com.android.shell"
                override fun getOpPackageName(): String = "com.android.shell"
            }
        }
        val dm = shellCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            ?: error("DisplayManager unavailable in UserService context")

        val safeW = width.coerceIn(320, 2560)
        val safeH = height.coerceIn(320, 3200)
        val safeDpi = densityDpi.coerceIn(120, 640)
        val reader = ImageReader.newInstance(safeW, safeH, PixelFormat.RGBA_8888, 2)

        // Progressive flag fallback ladder (matches scrcpy 3.x / 5.x non-root shell UID 2000 constraints)
        var baseFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or
            FLAG_ROTATES_WITH_CONTENT
        if (destroyContentOnClose) baseFlags = baseFlags or FLAG_DESTROY_CONTENT_ON_REMOVAL
        if (systemDecorations) baseFlags = baseFlags or FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS

        val rungs = listOf(
            // Rung 0 (API 34+): full isolation + no focus stealing from Display 0
            Pair(
                baseFlags or FLAG_TRUSTED or FLAG_ALWAYS_UNLOCKED or FLAG_OWN_DISPLAY_GROUP or
                    FLAG_OWN_FOCUS or FLAG_STEAL_TOP_FOCUS_DISABLED or FLAG_TOUCH_FEEDBACK_DISABLED,
                true
            ),
            // Rung 1 (API 33+): trusted + unlocked
            Pair(baseFlags or FLAG_TRUSTED or FLAG_ALWAYS_UNLOCKED or FLAG_TOUCH_FEEDBACK_DISABLED, true),
            // Rung 2 (API 29-32 fallback): untrusted public VD (avoids ADD_TRUSTED_DISPLAY SecurityException)
            Pair(baseFlags, false)
        )

        var vd: VirtualDisplay? = null
        var chosenRung = -1
        var trusted = false
        val warnings = mutableListOf<String>()

        for ((idx, pair) in rungs.withIndex()) {
            val (flags, isTrusted) = pair
            try {
                vd = dm.createVirtualDisplay(name, safeW, safeH, safeDpi, reader.surface, flags, null, handler)
                if (vd != null) {
                    chosenRung = idx
                    trusted = isTrusted
                    break
                }
            } catch (se: SecurityException) {
                warnings.add("Rung $idx SecurityException: ${se.message}")
            } catch (t: Throwable) {
                warnings.add("Rung $idx error: ${t.message}")
            }
        }

        val created = vd ?: run {
            reader.close()
            error("Failed to create virtual display: ${warnings.joinToString("; ")}")
        }

        val displayId = created.display.displayId
        var prevImePolicy: Int? = null
        var imeApplied = "default"
        if (trusted) {
            var applied = applyLocalImePolicy(displayId)
            if (!applied.first) {
                runCatching { Thread.sleep(120L) }
                applied = applyLocalImePolicy(displayId)
            }
            if (applied.first) {
                prevImePolicy = applied.second
                imeApplied = "local"
            } else {
                warnings.add("Could not set DISPLAY_IME_POLICY_LOCAL; soft keyboard may appear on Display 0")
            }
        } else {
            warnings.add("Untrusted VD (rung $chosenRung); IME may appear on Display 0 on Android < 13")
        }

        val info = VirtualDisplayInfo(
            displayId = displayId,
            name = name,
            width = safeW,
            height = safeH,
            densityDpi = safeDpi,
            trusted = trusted,
            imePolicyApplied = imeApplied,
            flagRung = chosenRung,
            warnings = warnings
        )
        active[displayId] = ActiveVirtualDisplay(info, created, reader, prevImePolicy)
        return info
    }

    fun destroy(displayId: Int): Boolean {
        val entry = active.remove(displayId) ?: return false
        entry.prevImePolicy?.let { restoreImePolicy(displayId, it) }
        runCatching { entry.virtualDisplay.release() }
        runCatching { entry.imageReader.close() }
        return true
    }

    fun destroyAll() {
        active.keys.toList().forEach { destroy(it) }
        runCatching { handlerThread.quitSafely() }
    }

    fun attachMirrorSurface(displayId: Int, surface: Surface, width: Int, height: Int): Boolean {
        val entry = active[displayId] ?: return false
        if (!surface.isValid) return false
        return runCatching {
            entry.virtualDisplay.setSurface(surface)
            entry.isPreviewAttached = true
            true
        }.getOrDefault(false)
    }

    fun detachMirrorSurface(displayId: Int) {
        val entry = active[displayId] ?: return
        runCatching {
            entry.virtualDisplay.setSurface(entry.imageReader.surface)
        }
        entry.isPreviewAttached = false
    }

    fun injectTouchEvent(
        displayId: Int,
        action: Int,
        x: Float,
        y: Float,
        downTime: Long,
        eventTime: Long
    ): Boolean {
        val event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        return try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            setEventDisplayId(event, displayId)
            injectInputEventCompat(event)
        } catch (_: Throwable) {
            false
        } finally {
            event.recycle()
        }
    }

    fun injectKeyEvent(displayId: Int, keyCode: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
        val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
        down.source = InputDevice.SOURCE_KEYBOARD
        up.source = InputDevice.SOURCE_KEYBOARD
        setEventDisplayId(down, displayId)
        setEventDisplayId(up, displayId)
        val injected = runCatching {
            injectInputEventCompat(down) && injectInputEventCompat(up)
        }.getOrDefault(false)
        if (injected) return true
        return runCatching {
            val proc = ProcessBuilder("sh", "-c", "input -d $displayId keyevent $keyCode").start()
            proc.waitFor() == 0
        }.getOrDefault(false)
    }

    private fun setEventDisplayId(event: InputEvent, displayId: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                InputEvent::class.java
                    .getMethod("setDisplayId", Int::class.javaPrimitiveType)
                    .invoke(event, displayId)
            }
        }
    }

    private fun injectInputEventCompat(event: InputEvent): Boolean {
        val globalInjected = runCatching {
            val imgClass = Class.forName("android.hardware.input.InputManagerGlobal")
            val img = imgClass.getMethod("getInstance").invoke(null) ?: return@runCatching false
            val method = imgClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            method.invoke(img, event, 0) as? Boolean ?: false
        }.getOrDefault(false)
        if (globalInjected) return true

        return runCatching {
            val imClass = Class.forName("android.hardware.input.InputManager")
            val im = imClass.getMethod("getInstance").invoke(null) ?: return@runCatching false
            val method = imClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            method.invoke(im, event, 0) as? Boolean ?: false
        }.getOrDefault(false)
    }

    fun captureToFile(displayId: Int, outPath: String): CaptureResult {
        val entry = active[displayId]
            ?: return CaptureResult(ok = false, error = "Virtual display $displayId not found")
        if (entry.isPreviewAttached) {
            val outFile = File(outPath)
            outFile.parentFile?.mkdirs()
            val scOk = runCatching {
                val proc = ProcessBuilder("sh", "-c", "screencap -d $displayId -p '${outFile.absolutePath}'").start()
                proc.waitFor() == 0 && outFile.exists() && outFile.length() > 0L
            }.getOrDefault(false)
            if (scOk) {
                runCatching { entry.lastPngBytes = outFile.readBytes() }
                return CaptureResult(ok = true, path = outFile.absolutePath, secureSurface = false)
            }
        }
        var image = entry.imageReader.acquireLatestImage()
        if (image == null) {
            runCatching { Thread.sleep(80L) }
            image = entry.imageReader.acquireLatestImage()
        }
        if (image == null) {
            val cached = entry.lastPngBytes
            if (cached != null && cached.isNotEmpty()) {
                val outFile = File(outPath)
                outFile.parentFile?.mkdirs()
                outFile.writeBytes(cached)
                return CaptureResult(ok = true, path = outFile.absolutePath, secureSurface = entry.lastSecureSurface)
            }
            return CaptureResult(
                ok = false,
                error = "No frame rendered on virtual display $displayId yet; launch an app onto it first"
            )
        }
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val rawBmp = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            rawBmp.copyPixelsFromBuffer(buffer)
            val cropped = if (rowPadding == 0) {
                rawBmp
            } else {
                Bitmap.createBitmap(rawBmp, 0, 0, image.width, image.height).also { rawBmp.recycle() }
            }
            val isBlack = isNearBlack(cropped)
            val baos = java.io.ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.PNG, 100, baos)
            cropped.recycle()
            val pngBytes = baos.toByteArray()
            entry.lastPngBytes = pngBytes
            entry.lastSecureSurface = isBlack
            val outFile = File(outPath)
            outFile.parentFile?.mkdirs()
            outFile.writeBytes(pngBytes)
            CaptureResult(ok = true, path = outFile.absolutePath, secureSurface = isBlack)
        } catch (t: Throwable) {
            CaptureResult(ok = false, error = t.message ?: t.javaClass.simpleName)
        } finally {
            image.close()
        }
    }

    private fun isNearBlack(bmp: Bitmap): Boolean {
        val stepX = (bmp.width / 12).coerceAtLeast(1)
        val stepY = (bmp.height / 12).coerceAtLeast(1)
        var x = stepX / 2
        while (x < bmp.width) {
            var y = stepY / 2
            while (y < bmp.height) {
                val p = bmp.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                if (r > 8 || g > 8 || b > 8) return false
                y += stepY
            }
            x += stepX
        }
        return true
    }

    private fun applyLocalImePolicy(displayId: Int): Pair<Boolean, Int?> {
        return runCatching {
            val wmGlobal = Class.forName("android.view.WindowManagerGlobal")
            val getWm = wmGlobal.getMethod("getWindowManagerService")
            val iwm = getWm.invoke(null) ?: return false to null
            val prev = runCatching {
                iwm.javaClass.getMethod("getDisplayImePolicy", Int::class.javaPrimitiveType)
                    .invoke(iwm, displayId) as? Int
            }.getOrNull()
            iwm.javaClass.getMethod(
                "setDisplayImePolicy",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            ).invoke(iwm, displayId, DISPLAY_IME_POLICY_LOCAL)
            true to prev
        }.getOrDefault(false to null)
    }

    private fun restoreImePolicy(displayId: Int, policy: Int) {
        runCatching {
            val wmGlobal = Class.forName("android.view.WindowManagerGlobal")
            val iwm = wmGlobal.getMethod("getWindowManagerService").invoke(null) ?: return
            iwm.javaClass.getMethod(
                "setDisplayImePolicy",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            ).invoke(iwm, displayId, policy)
        }
    }

    companion object {
        // Hidden DisplayManager virtual display flags (AOSP)
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS = 1 shl 9
        private const val FLAG_TRUSTED = 1 shl 10
        private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        private const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
        private const val FLAG_OWN_FOCUS = 1 shl 14
        private const val FLAG_STEAL_TOP_FOCUS_DISABLED = 1 shl 16
        private const val DISPLAY_IME_POLICY_LOCAL = 0
    }
}
