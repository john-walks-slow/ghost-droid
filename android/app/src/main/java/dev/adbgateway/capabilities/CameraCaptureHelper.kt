package dev.adbgateway.capabilities

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult as CameraCaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.util.Size
import android.view.Surface
import dev.adbgateway.service.MediaFgsLease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure Android Camera2 photo and video capture helper (zero CameraX / androidx.core dependency).
 * Serializes camera access with [cameraMutex], elevates FGS type via [MediaFgsLease],
 * coordinates mic usage via [AudioInputCoordinator], and uses Camera2 [SessionConfiguration] (API 28+).
 */
object CameraCaptureHelper {
    private const val CAPTURE_TIMEOUT_MS = 12_000L
    private const val WARMUP_TIMEOUT_MS = 600L
    private const val WARMUP_MIN_FRAMES = 4
    private const val MIC_HOLDER_VIDEO = "camera_video"

    private val cameraMutex = Mutex()

    data class CaptureResult(
        val base64Jpeg: String,
        val width: Int,
        val height: Int,
        val facing: String,
        val bytes: Int
    )

    /**
     * Backward-compatible single-shot Base64 JPEG capture used by existing [CapabilitiesProvider].
     */
    suspend fun captureJpegBase64(
        context: Context,
        facing: String = "back",
        maxWidth: Int = 1280,
        quality: Int = 75
    ): Result<CaptureResult> = runCatching {
        val raw = capturePhotoRaw(
            context = context,
            facing = facing,
            maxWidth = maxWidth,
            quality = quality,
            flash = "off"
        )
        CaptureResult(
            base64Jpeg = Base64.encodeToString(raw.bytes, Base64.NO_WRAP),
            width = raw.width,
            height = raw.height,
            facing = raw.facing,
            bytes = raw.bytes.size
        )
    }

    /**
     * Captures a still JPEG photo.
     * - When [savePath] is provided and non-blank, writes JPEG to disk and returns metadata WITHOUT base64.
     * - When [savePath] is null/blank, returns inline base64 preview along with image metadata.
     */
    suspend fun capturePhoto(
        context: Context,
        facing: String = "back",
        maxWidth: Int = 1280,
        quality: Int = 80,
        flash: String = "off",
        savePath: String? = null
    ): JsonObject = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        try {
            val raw = capturePhotoRaw(
                context = appCtx,
                facing = facing,
                maxWidth = maxWidth,
                quality = quality,
                flash = flash
            )
            val requestedPath = savePath?.trim()?.takeIf { it.isNotEmpty() }
            if (requestedPath != null) {
                val targetFile = MediaFileWriter.ensureTargetFile(
                    context = appCtx,
                    requestedPath = requestedPath,
                    defaultDirName = Environment.DIRECTORY_PICTURES,
                    prefix = "photo",
                    ext = "jpg"
                )
                val writeRes = MediaFileWriter.writeBytesWithFallback(
                    context = appCtx,
                    target = targetFile,
                    bytes = raw.bytes,
                    defaultDirName = Environment.DIRECTORY_PICTURES,
                    prefix = "photo",
                    ext = "jpg"
                )
                buildJsonObject {
                    put("ok", true)
                    put("action", "photo")
                    put("path", writeRes.file.absolutePath)
                    put("bytes", writeRes.bytes)
                    put("width", raw.width)
                    put("height", raw.height)
                    put("facing", raw.facing)
                    put("mime_type", "image/jpeg")
                    if (writeRes.usedFallback) {
                        put("fallback", true)
                        writeRes.note?.let { put("note", it) }
                    }
                }
            } else {
                buildJsonObject {
                    put("ok", true)
                    put("action", "photo")
                    put("mime_type", "image/jpeg")
                    put("base64", Base64.encodeToString(raw.bytes, Base64.NO_WRAP))
                    put("width", raw.width)
                    put("height", raw.height)
                    put("bytes", raw.bytes.size)
                    put("facing", raw.facing)
                }
            }
        } catch (se: SecurityException) {
            errorJson("photo", se.message ?: "CAMERA_PERMISSION_DENIED")
        } catch (t: Throwable) {
            errorJson("photo", t.message ?: t.javaClass.simpleName)
        }
    }

    /**
     * Records an MP4 video (H.264, optional AAC audio) to disk using Camera2 + [MediaRecorder].
     * Never returns Base64.
     */
    suspend fun captureVideo(
        context: Context,
        facing: String = "back",
        durationSec: Int = 5,
        quality: String = "720p",
        withAudio: Boolean = true,
        savePath: String? = null
    ): JsonObject = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        if (appCtx.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return@withContext errorJson("video", "CAMERA_PERMISSION_DENIED")
        }
        if (withAudio && appCtx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return@withContext errorJson(
                "video",
                "RECORD_AUDIO permission not granted. Grant microphone permission or set withAudio=false."
            )
        }

        val safeDurationSec = durationSec.coerceIn(1, 60)

        cameraMutex.withLock {
            var micAcquired = false
            if (withAudio) {
                if (!AudioInputCoordinator.tryAcquireMic(MIC_HOLDER_VIDEO)) {
                    val holder = AudioInputCoordinator.activeHolder() ?: "another consumer"
                    return@withLock errorJson("video", "Microphone is currently busy (held by '$holder').")
                }
                micAcquired = true
            }

            try {
                MediaFgsLease.withLease(appCtx, camera = true, mic = withAudio) {
                    recordVideoInternal(
                        appCtx = appCtx,
                        facing = facing,
                        durationSec = safeDurationSec,
                        quality = quality,
                        withAudio = withAudio,
                        savePath = savePath
                    )
                }
            } catch (t: Throwable) {
                errorJson("video", t.message ?: t.javaClass.simpleName)
            } finally {
                if (micAcquired) {
                    AudioInputCoordinator.releaseMic(MIC_HOLDER_VIDEO)
                }
            }
        }
    }

    private data class RawPhoto(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
        val facing: String
    )

    private suspend fun capturePhotoRaw(
        context: Context,
        facing: String,
        maxWidth: Int,
        quality: Int,
        flash: String
    ): RawPhoto = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        if (appCtx.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("CAMERA_PERMISSION_DENIED")
        }

        cameraMutex.withLock {
            MediaFgsLease.withLease(appCtx, camera = true, mic = false) {
                val cm = appCtx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                    ?: throw IllegalStateException("CAMERA_SERVICE_UNAVAILABLE")

                val targetFacing = if (facing.trim().equals("front", ignoreCase = true)) {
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
                val flashAvailable = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

                val safeMaxWidth = maxWidth.coerceIn(320, 4096)
                val safeQuality = quality.coerceIn(25, 95)

                val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val jpegSizes = map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                val captureSize = chooseOutputSize(jpegSizes, safeMaxWidth)
                val previewSizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
                val previewSize = chooseOutputSize(previewSizes, 640)

                val handlerThread = HandlerThread("ghostdroid-camera2-photo").apply { start() }
                val handler = Handler(handlerThread.looper)
                val executor = Executor { cmd -> handler.post(cmd) }

                var cameraDevice: CameraDevice? = null
                var captureSession: CameraCaptureSession? = null
                var imageReader: ImageReader? = null
                var surfaceTexture: SurfaceTexture? = null
                var previewSurface: Surface? = null

                try {
                    val rawJpegBytes = withTimeout(CAPTURE_TIMEOUT_MS) {
                        val reader = ImageReader.newInstance(
                            captureSize.width,
                            captureSize.height,
                            ImageFormat.JPEG,
                            2
                        )
                        imageReader = reader

                        val st = SurfaceTexture(0).apply {
                            setDefaultBufferSize(previewSize.width, previewSize.height)
                        }
                        surfaceTexture = st
                        val pSurface = Surface(st)
                        previewSurface = pSurface

                        val device = openCamera(cm, cameraId, handler)
                        cameraDevice = device

                        val session = createCaptureSession(
                            device = device,
                            surfaces = listOf(pSurface, reader.surface),
                            executor = executor
                        )
                        captureSession = session

                        val normalizedFlash = if (flashAvailable) flash.trim().lowercase() else "off"

                        // Warm up 3A (AE/AF) briefly on the offscreen preview surface before still capture
                        warmUp3A(device, session, pSurface, normalizedFlash, handler)

                        captureStillFrame(device, session, reader, normalizedFlash, handler)
                    }

                    val (compressedBytes, outWidth, outHeight) = processJpeg(
                        rawBytes = rawJpegBytes,
                        sensorOrientation = sensorOrientation,
                        isFrontCamera = resolvedFacing == "front",
                        maxWidth = safeMaxWidth,
                        quality = safeQuality
                    )

                    RawPhoto(
                        bytes = compressedBytes,
                        width = outWidth,
                        height = outHeight,
                        facing = resolvedFacing
                    )
                } finally {
                    runCatching { captureSession?.stopRepeating() }
                    runCatching { captureSession?.close() }
                    runCatching { cameraDevice?.close() }
                    runCatching { imageReader?.close() }
                    runCatching { previewSurface?.release() }
                    runCatching { surfaceTexture?.release() }
                    runCatching { handlerThread.quitSafely() }
                }
            }
        }
    }

    private suspend fun recordVideoInternal(
        appCtx: Context,
        facing: String,
        durationSec: Int,
        quality: String,
        withAudio: Boolean,
        savePath: String?
    ): JsonObject {
        val cm = appCtx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: throw IllegalStateException("CAMERA_SERVICE_UNAVAILABLE")

        val targetFacing = if (facing.trim().equals("front", ignoreCase = true)) {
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

        val (targetWidth, targetBitRate) = when (quality.trim().lowercase()) {
            "480p" -> 854 to 2_000_000
            "1080p" -> 1920 to 8_000_000
            else -> 1280 to 4_000_000 // default 720p
        }

        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val videoSizes = map?.getOutputSizes(MediaRecorder::class.java)?.toList().orEmpty()
        val videoSize = chooseVideoSize(videoSizes, targetWidth)

        val requestedFile = MediaFileWriter.ensureTargetFile(
            context = appCtx,
            requestedPath = savePath,
            defaultDirName = Environment.DIRECTORY_MOVIES,
            prefix = "video",
            ext = "mp4"
        )
        val workingFile = if (MediaFileWriter.canWriteDirectly(requestedFile)) {
            requestedFile
        } else {
            MediaFileWriter.createStagingFile(
                context = appCtx,
                defaultDirName = Environment.DIRECTORY_MOVIES,
                prefix = "video",
                ext = "mp4"
            )
        }

        val handlerThread = HandlerThread("ghostdroid-camera2-video").apply { start() }
        val handler = Handler(handlerThread.looper)
        val executor = Executor { cmd -> handler.post(cmd) }

        var recorder: MediaRecorder? = null
        var recorderStarted = false
        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null
        var startMs = 0L
        var endMs = 0L

        try {
            val mr = createMediaRecorder(appCtx)
            recorder = mr

            if (withAudio) {
                mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            }
            mr.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setOutputFile(workingFile.absolutePath)
            mr.setVideoEncodingBitRate(targetBitRate)
            mr.setVideoFrameRate(30)
            mr.setVideoSize(videoSize.width, videoSize.height)
            mr.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (withAudio) {
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                mr.setAudioEncodingBitRate(128_000)
                mr.setAudioSamplingRate(44_100)
            }
            mr.setOrientationHint(sensorOrientation)
            mr.prepare()

            val device = withTimeout(CAPTURE_TIMEOUT_MS) {
                openCamera(cm, cameraId, handler)
            }
            cameraDevice = device

            val recorderSurface = mr.surface
            val session = withTimeout(CAPTURE_TIMEOUT_MS) {
                createCaptureSession(device, listOf(recorderSurface), executor)
            }
            captureSession = session

            val recordReq = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(recorderSurface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            }
            session.setRepeatingRequest(recordReq.build(), null, handler)

            mr.start()
            recorderStarted = true
            startMs = System.currentTimeMillis()
            delay(durationSec * 1000L)
            endMs = System.currentTimeMillis()
        } finally {
            runCatching { captureSession?.stopRepeating() }
            runCatching { captureSession?.abortCaptures() }
            if (recorderStarted) {
                runCatching { recorder?.stop() }
                if (endMs == 0L) endMs = System.currentTimeMillis()
            }
            runCatching { recorder?.reset() }
            runCatching { recorder?.release() }
            runCatching { captureSession?.close() }
            runCatching { cameraDevice?.close() }
            runCatching { handlerThread.quitSafely() }
        }

        if (!workingFile.exists() || workingFile.length() == 0L) {
            return errorJson("video", "Recorded video file is missing or empty.")
        }

        val writeRes = MediaFileWriter.finalizeStagedFile(
            context = appCtx,
            staging = workingFile,
            requestedTarget = requestedFile,
            defaultDirName = Environment.DIRECTORY_MOVIES,
            prefix = "video",
            ext = "mp4"
        )
        val durationMs = if (startMs > 0L && endMs >= startMs) endMs - startMs else durationSec * 1000L

        return buildJsonObject {
            put("ok", true)
            put("action", "video")
            put("path", writeRes.file.absolutePath)
            put("bytes", writeRes.bytes)
            put("duration_ms", durationMs)
            put("width", videoSize.width)
            put("height", videoSize.height)
            put("facing", resolvedFacing)
            put("with_audio", withAudio)
            put("mime_type", "video/mp4")
            if (writeRes.usedFallback) {
                put("fallback", true)
                writeRes.note?.let { put("note", it) }
            }
        }
    }

    private fun createMediaRecorder(context: Context): MediaRecorder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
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
            return withinLimit.maxByOrNull { it.width.toLong() * it.height.toLong() } ?: withinLimit.first()
        }
        return sizes.minByOrNull { abs(it.width - maxWidth) } ?: sizes.first()
    }

    private fun chooseVideoSize(sizes: List<Size>, targetWidth: Int): Size {
        if (sizes.isEmpty()) return Size(1280, 720)
        val landscape = sizes.filter { it.width >= it.height }
        val pool = landscape.ifEmpty { sizes }
        return pool.minByOrNull { abs(it.width - targetWidth) } ?: pool.first()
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

    private suspend fun createCaptureSession(
        device: CameraDevice,
        surfaces: List<Surface>,
        executor: Executor
    ): CameraCaptureSession = suspendCancellableCoroutine { cont ->
        val resumed = AtomicBoolean(false)
        val outputs = surfaces.map { OutputConfiguration(it) }
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (resumed.compareAndSet(false, true)) {
                    cont.resume(session)
                } else {
                    runCatching { session.close() }
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                if (resumed.compareAndSet(false, true)) {
                    cont.resumeWithException(IllegalStateException("CAMERA_SESSION_CONFIGURE_FAILED"))
                }
            }
        }
        val config = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            outputs,
            executor,
            callback
        )
        device.createCaptureSession(config)
    }

    private suspend fun warmUp3A(
        device: CameraDevice,
        session: CameraCaptureSession,
        previewSurface: Surface,
        flashMode: String,
        handler: Handler
    ) {
        withTimeoutOrNull(WARMUP_TIMEOUT_MS) {
            suspendCancellableCoroutine<Unit> { cont ->
                val resumed = AtomicBoolean(false)
                val frameCount = AtomicInteger(0)

                val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(previewSurface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    applyFlashMode(this, flashMode, forStill = false)
                }

                val captureCallback = object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        val seen = frameCount.incrementAndGet()
                        val aeState = result.get(CameraCaptureResult.CONTROL_AE_STATE)
                        val aeSettled = aeState == null ||
                            aeState == CameraCaptureResult.CONTROL_AE_STATE_CONVERGED ||
                            aeState == CameraCaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                            aeState == CameraCaptureResult.CONTROL_AE_STATE_LOCKED
                        if (seen >= WARMUP_MIN_FRAMES && aeSettled && resumed.compareAndSet(false, true)) {
                            cont.resume(Unit)
                        }
                    }
                }

                runCatching {
                    session.setRepeatingRequest(req.build(), captureCallback, handler)
                }.onFailure {
                    if (resumed.compareAndSet(false, true)) cont.resume(Unit)
                }
            }
        }
        runCatching { session.stopRepeating() }
    }

    private suspend fun captureStillFrame(
        device: CameraDevice,
        session: CameraCaptureSession,
        imageReader: ImageReader,
        flashMode: String,
        handler: Handler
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

        try {
            val req = runCatching {
                device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            }.getOrElse {
                device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            }.apply {
                addTarget(imageReader.surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                applyFlashMode(this, flashMode, forStill = true)
            }
            session.capture(req.build(), null, handler)
        } catch (t: Throwable) {
            if (resumed.compareAndSet(false, true)) {
                cont.resumeWithException(t)
            }
        }
    }

    private fun applyFlashMode(builder: CaptureRequest.Builder, flashMode: String, forStill: Boolean) {
        when (flashMode) {
            "on" -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                if (forStill) {
                    builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_SINGLE)
                }
            }
            "auto" -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH)
            }
            "torch" -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
            }
            else -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
        }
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

    private fun errorJson(action: String, message: String): JsonObject = buildJsonObject {
        put("ok", false)
        put("action", action)
        put("error", message)
    }
}
