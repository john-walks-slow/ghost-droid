package dev.adbgateway.capabilities

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Resolves and writes media capture output files safely across Android 10-15 (minSdk 29+).
 * Supports app-private default capture directories and safe fallback when scoped storage
 * blocks direct writes to shared paths.
 */
object MediaFileWriter {
    private const val STREAM_BUFFER_SIZE = 64 * 1024

    data class WriteResult(
        val file: File,
        val bytes: Long,
        val usedFallback: Boolean,
        val note: String? = null
    )

    fun defaultDirectory(context: Context, defaultDirName: String): File {
        val appCtx = context.applicationContext ?: context
        val dir = when (defaultDirName) {
            Environment.DIRECTORY_MOVIES,
            Environment.DIRECTORY_PICTURES,
            Environment.DIRECTORY_MUSIC,
            Environment.DIRECTORY_DCIM -> appCtx.getExternalFilesDir(defaultDirName)
            else -> appCtx.getExternalFilesDir(null)?.let { File(it, defaultDirName.ifBlank { "captures" }) }
        } ?: File(appCtx.filesDir, "captures")

        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun generateFilename(prefix: String, ext: String): String {
        val safePrefix = prefix.trim().ifEmpty { "capture" }
        val safeExt = ext.trim().trimStart('.').ifEmpty { "bin" }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "${safePrefix}_${ts}.$safeExt"
    }

    /**
     * Validates an optional caller-supplied [requestedPath] against null bytes and `..` traversal.
     * Falls back to an app-private default directory with a timestamped filename when blank.
     */
    fun ensureTargetFile(
        context: Context,
        requestedPath: String?,
        defaultDirName: String,
        prefix: String,
        ext: String
    ): File {
        val clean = requestedPath?.trim().orEmpty()
        if (clean.isEmpty()) {
            return File(defaultDirectory(context, defaultDirName), generateFilename(prefix, ext))
        }

        if (clean.contains('\u0000')) {
            throw IllegalArgumentException("Invalid savePath: contains null byte")
        }
        val segments = clean.split('/', '\\')
        if (segments.any { it == ".." }) {
            throw IllegalArgumentException("Invalid savePath: path traversal ('..') is not allowed")
        }

        val rawFile = File(clean)
        val canonical = runCatching { rawFile.canonicalFile }.getOrElse { rawFile.absoluteFile }
        val resolved = if (canonical.exists() && canonical.isDirectory) {
            File(canonical, generateFilename(prefix, ext))
        } else if (clean.endsWith('/') || clean.endsWith('\\')) {
            File(canonical, generateFilename(prefix, ext))
        } else {
            canonical
        }

        resolved.parentFile?.let { parent ->
            if (!parent.exists()) {
                runCatching { parent.mkdirs() }
            }
        }
        return resolved
    }

    /**
     * Creates a guaranteed-writable app-private staging file for MediaRecorder / camera writes.
     */
    fun createStagingFile(
        context: Context,
        defaultDirName: String,
        prefix: String,
        ext: String
    ): File {
        val dir = defaultDirectory(context, defaultDirName)
        return File(dir, ".staging_${System.currentTimeMillis()}_${generateFilename(prefix, ext)}")
    }

    /**
     * Best-effort check whether [target]'s parent directory is writable directly by this app UID.
     */
    fun canWriteDirectly(target: File): Boolean {
        val parent = target.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs()) return false
        return parent.isDirectory && parent.canWrite()
    }

    /**
     * Writes raw bytes to [target]. If scoped storage or permissions prevent writing there,
     * writes to an app-private fallback file under [defaultDirName] and returns an actionable note.
     */
    fun writeBytesWithFallback(
        context: Context,
        target: File,
        bytes: ByteArray,
        defaultDirName: String,
        prefix: String,
        ext: String
    ): WriteResult {
        try {
            val parent = target.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val tmp = File(parent ?: target.parentFile, ".gd_tmp_${System.currentTimeMillis()}_${target.name}")
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    copyFile(tmp, target)
                    tmp.delete()
                }
            }
            return WriteResult(file = target, bytes = target.length(), usedFallback = false)
        } catch (e: IOException) {
            return writeToFallback(context, bytes, defaultDirName, prefix, ext, target.path, e)
        } catch (e: SecurityException) {
            return writeToFallback(context, bytes, defaultDirName, prefix, ext, target.path, e)
        }
    }

    /**
     * Moves or copies a completed [staging] file to [requestedTarget]. If moving/copying fails
     * (e.g. scoped storage on shared `/sdcard/DCIM`), preserves [staging] at a clean final name
     * inside app-private storage and returns an actionable note.
     */
    fun finalizeStagedFile(
        context: Context,
        staging: File,
        requestedTarget: File,
        defaultDirName: String,
        prefix: String,
        ext: String
    ): WriteResult {
        val stagingCanon = runCatching { staging.canonicalPath }.getOrElse { staging.absolutePath }
        val targetCanon = runCatching { requestedTarget.canonicalPath }.getOrElse { requestedTarget.absolutePath }

        if (stagingCanon == targetCanon) {
            return WriteResult(file = staging, bytes = staging.length(), usedFallback = false)
        }

        try {
            val parent = requestedTarget.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            if (requestedTarget.exists()) requestedTarget.delete()
            if (staging.renameTo(requestedTarget)) {
                return WriteResult(file = requestedTarget, bytes = requestedTarget.length(), usedFallback = false)
            }
            copyFile(staging, requestedTarget)
            runCatching { staging.delete() }
            return WriteResult(file = requestedTarget, bytes = requestedTarget.length(), usedFallback = false)
        } catch (e: Exception) {
            val cleanFallback = File(defaultDirectory(context, defaultDirName), generateFilename(prefix, ext))
            val finalFile = if (staging.renameTo(cleanFallback)) cleanFallback else staging
            return WriteResult(
                file = finalFile,
                bytes = finalFile.length(),
                usedFallback = true,
                note = "Direct write to '${requestedTarget.path}' failed (${e.message ?: e.javaClass.simpleName}); saved to app-private storage '${finalFile.path}'."
            )
        }
    }

    private fun writeToFallback(
        context: Context,
        bytes: ByteArray,
        defaultDirName: String,
        prefix: String,
        ext: String,
        originalPath: String,
        cause: Throwable
    ): WriteResult {
        val fallback = File(defaultDirectory(context, defaultDirName), generateFilename(prefix, ext))
        FileOutputStream(fallback).use { out ->
            out.write(bytes)
            out.flush()
        }
        return WriteResult(
            file = fallback,
            bytes = fallback.length(),
            usedFallback = true,
            note = "Direct write to '$originalPath' failed (${cause.message ?: cause.javaClass.simpleName}); saved to app-private storage '${fallback.path}'."
        )
    }

    private fun copyFile(src: File, dst: File) {
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output ->
                val buf = ByteArray(STREAM_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buf)
                    if (read == -1) break
                    output.write(buf, 0, read)
                }
                output.flush()
            }
        }
    }
}
