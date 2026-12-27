package dev.adbgateway.capabilities

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lightweight pure Android Camera2 single-shot capture helper (zero CameraX dependency).
 * Always releases the camera device, capture session, ImageReader, and HandlerThread inside finally.
 */
object CameraCaptureHelper {
    private const val CAPTURE_TIMEOUT_MS = 10_000L

    data class CaptureResult(
        val base64Jpeg: String,
        val width: Int,
        val height: Int,
        val facing: String,
        val bytes: Int
    )

    suspend fun captureJpegBase64(
        context: Context,
        facing: String = "back",
        maxWidth: Int = 1280,
        quality: Int = 75
    ): Result<CaptureResult> = withContext(Dispatchers.IO) {
        runCatching {
            val appCtx = context.applicationContext ?: context
            if (appCtx.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("CAMERA_PERMISSION_DENIED")
            }

            val cm = appCtx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: throw IllegalStateException("CAMERA_SERVICE_UNAVAILABLE")

            val requestedFront = facing.trim().equals("front", ignoreCase = true)
            val targetFacing = if (requestedFront) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }

            val cameraId = selectCameraId(cm, targetFacing)
                ?: throw IllegalStateException("NO_CAMERA_AVAILABLE")

            val characteristics = cm.getCameraCharacteristics(cameraId)
            val actualLensFacing = characteristics.get(CameraCharacteristics.LENS_FACING)
            val resolvedFacing = if (actualLensFacing == CameraCharacteristics.LENS_FACING_FRONT) "front" else "back"
            val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0

            val safeMaxWidth = maxWidth.coerceIn(320, 4096)
            val safeQuality = quality.coerceIn(25, 95)

            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val jpegSizes = map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            val captureSize = chooseOutputSize(jpegSizes, safeMaxWidth)

            val handlerThread = HandlerThread("ghostdroid-camera2").apply { start() }
            val handler = Handler(handlerThread.looper)

            var cameraDevice: CameraDevice? = null
            var captureSession: CameraCaptureSession? = null
            var imageReader: ImageReader? = null

            try {
                val rawJpegBytes = withTimeout(CAPTURE_TIMEOUT_MS) {
                    val reader = ImageReader.newInstance(
                        captureSize.width,
                        captureSize.height,
                        ImageFormat.JPEG,
                        2
                    )
                    imageReader = reader

                    val device = openCamera(cm, cameraId, handler)
                    cameraDevice = device

                    captureSingleFrame(device, reader, handler) { session ->
                        captureSession = session
                    }
                }

                val (compressedBytes, outWidth, outHeight) = processJpeg(
                    rawBytes = rawJpegBytes,
                    sensorOrientation = sensorOrientation,
                    isFrontCamera = resolvedFacing == "front",
                    maxWidth = safeMaxWidth,
                    quality = safeQuality
                )

                CaptureResult(
                    base64Jpeg = Base64.encodeToString(compressedBytes, Base64.NO_WRAP),
                    width = outWidth,
                    height = outHeight,
                    facing = resolvedFacing,
                    bytes = compressedBytes.size
                )
            } finally {
                runCatching { captureSession?.close() }
                runCatching { cameraDevice?.close() }
                runCatching { imageReader?.close() }
                runCatching { handlerThread.quitSafely() }
            }
        }
    }

    private fun selectCameraId(cm: CameraManager, preferredFacing: Int): String? {
        val ids = cm.cameraIdList
        if (ids.isEmpty()) return null
        val match = ids.firstOrNull { id ->
            runCatching {
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == preferredFacing
            }.getOrDefault(false)
        }
        return match ?: ids.first()
    }

    private fun chooseOutputSize(sizes: List<Size>, maxWidth: Int): Size {
        if (sizes.isEmpty()) return Size(1280, 720)
        val withinLimit = sizes.filter { it.width <= maxWidth && it.height <= maxWidth }
        if (withinLimit.isNotEmpty()) {
            // Pick largest resolution within limit for clean quality before compression
            return withinLimit.maxByOrNull { it.width.toLong() * it.height.toLong() } ?: withinLimit.first()
        }
        // Fallback to smallest available closest to maxWidth
        return sizes.minByOrNull { abs(it.width - maxWidth) } ?: sizes.first()
    }

    @Suppress("MissingPermission")
    private suspend fun openCamera(
        cm: CameraManager,
        cameraId: String,
        handler: Handler
    ): CameraDevice = suspendCancellableCoroutine { cont ->
        val resumed = AtomicBoolean(false)
        val stateCallback = object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (resumed.compareAndSet(false, true)) {
                    cont.resume(camera)
                } else {
                    camera.close()
                }
            }

            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                if (resumed.compareAndSet(false, true)) {
                    cont.resumeWithException(IllegalStateException("CAMERA_DISCONNECTED"))
                }
            }

            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                if (resumed.compareAndSet(false, true)) {
                    cont.resumeWithException(IllegalStateException("CAMERA_OPEN_ERROR_$error"))
                }
            }
        }
        cm.openCamera(cameraId, stateCallback, handler)
    }

    @Suppress("DEPRECATION")
    private suspend fun captureSingleFrame(
        device: CameraDevice,
        imageReader: ImageReader,
        handler: Handler,
        onSessionCreated: (CameraCaptureSession) -> Unit
    ): ByteArray = suspendCancellableCoroutine { cont ->
        val resumed = AtomicBoolean(false)

        imageReader.setOnImageAvailableListener({ reader ->
            val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val buffer = plane.buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                if (resumed.compareAndSet(false, true)) {
                    cont.resume(bytes)
                }
            } catch (t: Throwable) {
                if (resumed.compareAndSet(false, true)) {
                    cont.resumeWithException(t)
                }
            } finally {
                image.close()
            }
        }, handler)

        val sessionCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                onSessionCreated(session)
                try {
                    val template = runCatching {
                        device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                    }.getOrElse {
                        device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    }
                    template.addTarget(imageReader.surface)
                    template.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    template.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    template.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    session.capture(template.build(), null, handler)
                } catch (t: Throwable) {
                    if (resumed.compareAndSet(false, true)) {
                        cont.resumeWithException(t)
                    }
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                if (resumed.compareAndSet(false, true)) {
                    cont.resumeWithException(IllegalStateException("CAMERA_SESSION_CONFIGURE_FAILED"))
                }
            }
        }

        device.createCaptureSession(listOf(imageReader.surface), sessionCallback, handler)
    }

    private fun processJpeg(
        rawBytes: ByteArray,
        sensorOrientation: Int,
        isFrontCamera: Boolean,
        maxWidth: Int,
        quality: Int
    ): Triple<ByteArray, Int, Int> {
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            ?: return Triple(rawBytes, 0, 0)

        var working = decoded
        if (sensorOrientation != 0 || isFrontCamera) {
            val matrix = Matrix()
            if (sensorOrientation != 0) {
                matrix.postRotate(sensorOrientation.toFloat())
            }
            if (isFrontCamera) {
                matrix.postScale(-1f, 1f)
            }
            val rotated = runCatching {
                Bitmap.createBitmap(working, 0, 0, working.width, working.height, matrix, true)
            }.getOrNull()
            if (rotated != null && rotated !== working) {
                working.recycle()
                working = rotated
            }
        }

        if (working.width > maxWidth) {
            val ratio = maxWidth.toFloat() / working.width.toFloat()
            val targetH = (working.height * ratio).roundToInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(working, maxWidth, targetH, true)
            if (scaled !== working) {
                working.recycle()
                working = scaled
            }
        }

        val outW = working.width
        val outH = working.height
        val baos = ByteArrayOutputStream()
        working.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        working.recycle()
        return Triple(baos.toByteArray(), outW, outH)
    }
}
