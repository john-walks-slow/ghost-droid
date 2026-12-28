package dev.adbgateway.capabilities

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import dev.adbgateway.service.MediaFgsLease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Pure Android microphone recorder (MPEG-4 / AAC `.m4a`).
 * Supports fixed-duration blocking capture and background start/stop recording with a 300s safety cap.
 * Never returns Base64 payloads — always writes binary media to disk.
 */
object AudioRecorderHelper {
    const val MAX_DURATION_SEC = 300
    private const val MIC_HOLDER = "audio_recorder"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()

    private class ActiveSession(
        val appContext: Context,
        val recorder: MediaRecorder,
        val workingFile: File,
        val targetFile: File,
        val startMs: Long,
        val leaseId: Long,
        val maxDurationSec: Int,
        var autoStopJob: Job? = null
    )

    @Volatile
    private var activeSession: ActiveSession? = null

    /**
     * Records audio to an `.m4a` file.
     * - When [durationSec] is non-null: records synchronously for `durationSec.coerceIn(1, 300)` seconds.
     * - When [durationSec] is null: starts background recording capped at [MAX_DURATION_SEC] (300s).
     */
    suspend fun record(
        context: Context,
        durationSec: Int? = null,
        savePath: String? = null,
        sampleRate: Int = 44100,
        bitRate: Int = 128000
    ): JsonObject = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        if (appCtx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return@withContext errorJson("record", "RECORD_AUDIO permission not granted.")
        }

        val safeSampleRate = sampleRate.coerceIn(8000, 48000)
        val safeBitRate = bitRate.coerceIn(16000, 320000)

        if (durationSec != null) {
            recordFixed(
                appCtx = appCtx,
                durationSec = durationSec.coerceIn(1, MAX_DURATION_SEC),
                savePath = savePath,
                sampleRate = safeSampleRate,
                bitRate = safeBitRate
            )
        } else {
            startBackground(
                appCtx = appCtx,
                savePath = savePath,
                sampleRate = safeSampleRate,
                bitRate = safeBitRate
            )
        }
    }

    /**
     * Stops an active background audio recording, releases locks/leases, and returns file metadata.
     */
    suspend fun stop(): JsonObject = withContext(Dispatchers.IO) {
        val session = synchronized(stateLock) {
            val s = activeSession
            activeSession = null
            s
        } ?: return@withContext errorJson("stop", "No active audio recording")

        finalizeSession(session, action = "stop")
    }

    /**
     * Returns current background audio recording status.
     */
    fun status(): JsonObject {
        val session = activeSession
        return if (session == null) {
            buildJsonObject {
                put("ok", true)
                put("action", "status")
                put("recording", false)
                put("path", JsonNull)
                put("elapsed_ms", 0L)
                put("max_duration_sec", MAX_DURATION_SEC)
            }
        } else {
            val elapsed = (System.currentTimeMillis() - session.startMs).coerceAtLeast(0L)
            buildJsonObject {
                put("ok", true)
                put("action", "status")
                put("recording", true)
                put("path", session.targetFile.absolutePath)
                put("elapsed_ms", elapsed)
                put("max_duration_sec", session.maxDurationSec)
            }
        }
    }

    private suspend fun recordFixed(
        appCtx: Context,
        durationSec: Int,
        savePath: String?,
        sampleRate: Int,
        bitRate: Int
    ): JsonObject {
        if (!AudioInputCoordinator.tryAcquireMic(MIC_HOLDER)) {
            val holder = AudioInputCoordinator.activeHolder() ?: "another consumer"
            return errorJson("record", "Microphone is currently busy (held by '$holder').")
        }

        val targetFile: File
        val workingFile: File
        try {
            targetFile = MediaFileWriter.ensureTargetFile(
                context = appCtx,
                requestedPath = savePath,
                defaultDirName = Environment.DIRECTORY_MUSIC,
                prefix = "audio",
                ext = "m4a"
            )
            workingFile = if (MediaFileWriter.canWriteDirectly(targetFile)) {
                targetFile
            } else {
                MediaFileWriter.createStagingFile(
                    context = appCtx,
                    defaultDirName = Environment.DIRECTORY_MUSIC,
                    prefix = "audio",
                    ext = "m4a"
                )
            }
        } catch (t: Throwable) {
            AudioInputCoordinator.releaseMic(MIC_HOLDER)
            return errorJson("record", t.message ?: t.javaClass.simpleName)
        }

        return try {
            MediaFgsLease.withLease(appCtx, camera = false, mic = true) {
                var recorder: MediaRecorder? = null
                var started = false
                var startMs = 0L
                var endMs = 0L
                try {
                    val mr = prepareRecorder(appCtx, workingFile, sampleRate, bitRate)
                    recorder = mr
                    mr.start()
                    started = true
                    startMs = System.currentTimeMillis()
                    delay(durationSec * 1000L)
                    endMs = System.currentTimeMillis()
                } finally {
                    if (started) {
                        runCatching { recorder?.stop() }
                        if (endMs == 0L) endMs = System.currentTimeMillis()
                    }
                    runCatching { recorder?.reset() }
                    runCatching { recorder?.release() }
                }

                if (!workingFile.exists() || workingFile.length() == 0L) {
                    return@withLease errorJson("record", "Recorded audio file is missing or empty.")
                }

                val writeRes = MediaFileWriter.finalizeStagedFile(
                    context = appCtx,
                    staging = workingFile,
                    requestedTarget = targetFile,
                    defaultDirName = Environment.DIRECTORY_MUSIC,
                    prefix = "audio",
                    ext = "m4a"
                )
                val durationMs = if (startMs > 0L && endMs >= startMs) endMs - startMs else durationSec * 1000L

                buildJsonObject {
                    put("ok", true)
                    put("action", "record")
                    put("mode", "fixed")
                    put("path", writeRes.file.absolutePath)
                    put("bytes", writeRes.bytes)
                    put("duration_ms", durationMs)
                    put("mime_type", "audio/mp4")
                    if (writeRes.usedFallback) {
                        put("fallback", true)
                        writeRes.note?.let { put("note", it) }
                    }
                }
            }
        } catch (t: Throwable) {
            errorJson("record", t.message ?: t.javaClass.simpleName)
        } finally {
            AudioInputCoordinator.releaseMic(MIC_HOLDER)
        }
    }

    private fun startBackground(
        appCtx: Context,
        savePath: String?,
        sampleRate: Int,
        bitRate: Int
    ): JsonObject {
        synchronized(stateLock) {
            if (activeSession != null) {
                return errorJson("record", "An audio recording is already active.")
            }
            if (!AudioInputCoordinator.tryAcquireMic(MIC_HOLDER)) {
                val holder = AudioInputCoordinator.activeHolder() ?: "another consumer"
                return errorJson("record", "Microphone is currently busy (held by '$holder').")
            }

            var leaseId = -1L
            var recorder: MediaRecorder? = null
            return try {
                val targetFile = MediaFileWriter.ensureTargetFile(
                    context = appCtx,
                    requestedPath = savePath,
                    defaultDirName = Environment.DIRECTORY_MUSIC,
                    prefix = "audio",
                    ext = "m4a"
                )
                val workingFile = if (MediaFileWriter.canWriteDirectly(targetFile)) {
                    targetFile
                } else {
                    MediaFileWriter.createStagingFile(
                        context = appCtx,
                        defaultDirName = Environment.DIRECTORY_MUSIC,
                        prefix = "audio",
                        ext = "m4a"
                    )
                }

                leaseId = MediaFgsLease.acquire(appCtx, camera = false, mic = true)
                val mr = prepareRecorder(appCtx, workingFile, sampleRate, bitRate)
                recorder = mr
                mr.start()
                val startMs = System.currentTimeMillis()

                val session = ActiveSession(
                    appContext = appCtx,
                    recorder = mr,
                    workingFile = workingFile,
                    targetFile = targetFile,
                    startMs = startMs,
                    leaseId = leaseId,
                    maxDurationSec = MAX_DURATION_SEC
                )
                session.autoStopJob = scope.launch {
                    delay(MAX_DURATION_SEC * 1000L)
                    val shouldStop = synchronized(stateLock) {
                        if (activeSession === session) {
                            activeSession = null
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldStop) {
                        finalizeSession(session, action = "auto_stop")
                    }
                }
                activeSession = session

                buildJsonObject {
                    put("ok", true)
                    put("action", "record")
                    put("mode", "background")
                    put("recording", true)
                    put("path", targetFile.absolutePath)
                    put("max_duration_sec", MAX_DURATION_SEC)
                }
            } catch (t: Throwable) {
                runCatching { recorder?.reset() }
                runCatching { recorder?.release() }
                if (leaseId >= 0L) {
                    runCatching { MediaFgsLease.release(appCtx, leaseId) }
                }
                AudioInputCoordinator.releaseMic(MIC_HOLDER)
                errorJson("record", t.message ?: t.javaClass.simpleName)
            }
        }
    }

    private fun finalizeSession(session: ActiveSession, action: String): JsonObject {
        session.autoStopJob?.cancel()
        val endMs: Long
        try {
            runCatching { session.recorder.stop() }
            endMs = System.currentTimeMillis()
        } finally {
            runCatching { session.recorder.reset() }
            runCatching { session.recorder.release() }
            runCatching { MediaFgsLease.release(session.appContext, session.leaseId) }
            AudioInputCoordinator.releaseMic(MIC_HOLDER)
        }

        if (!session.workingFile.exists() || session.workingFile.length() == 0L) {
            return errorJson(action, "Recorded audio file is missing or empty.")
        }

        val writeRes = MediaFileWriter.finalizeStagedFile(
            context = session.appContext,
            staging = session.workingFile,
            requestedTarget = session.targetFile,
            defaultDirName = Environment.DIRECTORY_MUSIC,
            prefix = "audio",
            ext = "m4a"
        )
        val durationMs = (endMs - session.startMs).coerceAtLeast(0L)

        return buildJsonObject {
            put("ok", true)
            put("action", action)
            put("path", writeRes.file.absolutePath)
            put("bytes", writeRes.bytes)
            put("duration_ms", durationMs)
            put("mime_type", "audio/mp4")
            if (writeRes.usedFallback) {
                put("fallback", true)
                writeRes.note?.let { put("note", it) }
            }
        }
    }

    private fun prepareRecorder(
        context: Context,
        outputFile: File,
        sampleRate: Int,
        bitRate: Int
    ): MediaRecorder {
        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        mr.setAudioSource(MediaRecorder.AudioSource.MIC)
        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mr.setOutputFile(outputFile.absolutePath)
        mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        mr.setAudioSamplingRate(sampleRate)
        mr.setAudioEncodingBitRate(bitRate)
        mr.prepare()
        return mr
    }

    private fun errorJson(action: String, message: String): JsonObject = buildJsonObject {
        put("ok", false)
        put("action", action)
        put("error", message)
    }
}
