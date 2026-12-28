package dev.adbgateway.capabilities

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Zero-Base64 streaming HTTP file plane helper.
 * Streams files directly between disk and HTTP sockets using 64KB buffers
 * without buffering entire payloads in RAM or LLM context.
 */
object FileTransferHelper {
    private const val STREAM_BUFFER_SIZE = 64 * 1024
    private const val MAX_RESPONSE_BODY_CHARS = 2048
    const val TEMP_APK_ROOT = "/data/local/tmp"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES)
            .writeTimeout(10, TimeUnit.MINUTES)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun effectiveAllowedRoots(allowedRoots: List<String>): List<String> {
        val merged = LinkedHashSet<String>()
        for (root in allowedRoots) {
            val trimmed = root.trim()
            if (trimmed.isNotEmpty()) merged.add(trimmed)
        }
        merged.add(TEMP_APK_ROOT)
        return merged.toList()
    }

    fun canonicalizePath(path: String): String {
        val trimmed = path.trim()
        return runCatching { File(trimmed).canonicalPath }
            .getOrElse { File(trimmed).absolutePath }
    }

    fun isPathAllowed(path: String, allowedRoots: List<String>): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty() || trimmed.contains('\u0000')) return false

        val candidateCanonical = runCatching { File(trimmed).canonicalPath }.getOrNull() ?: return false
        val effectiveRoots = effectiveAllowedRoots(allowedRoots)

        return effectiveRoots.any { rawRoot ->
            val rootCanonical = runCatching { File(rawRoot).canonicalPath }.getOrNull() ?: return@any false
            val normRoot = rootCanonical.trimEnd('/')
            val normCandidate = candidateCanonical.trimEnd('/')
            normRoot.isNotEmpty() && (normCandidate == normRoot || normCandidate.startsWith("$normRoot/"))
        }
    }

    fun validatePath(path: String, allowedRoots: List<String>): JsonObject? {
        if (isPathAllowed(path, allowedRoots)) return null
        val effectiveRoots = effectiveAllowedRoots(allowedRoots)
        return buildJsonObject {
            put("ok", false)
            put("error", "PATH_NOT_ALLOWED")
            put("message", "Path '$path' is outside allowed file roots. Allowed roots: ${effectiveRoots.joinToString(", ")}")
            putJsonArray("allowed_roots") {
                for (root in effectiveRoots) add(root)
            }
        }
    }

    fun downloadFromUrl(
        url: String,
        destPath: String,
        headers: Map<String, String> = emptyMap(),
        allowedRoots: List<String> = emptyList()
    ): JsonObject {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://", ignoreCase = true) && !cleanUrl.startsWith("https://", ignoreCase = true)) {
            return errorJson("download", "INVALID_URL", "URL must start with http:// or https://")
        }
        validatePath(destPath, allowedRoots)?.let { return it }

        val destFile = File(canonicalizePath(destPath))
        val reqBuilder = Request.Builder().url(cleanUrl).get()
        headers.forEach { (k, v) ->
            if (k.isNotBlank()) reqBuilder.header(k, v)
        }

        return try {
            client.newCall(reqBuilder.build()).execute().use { response ->
                val statusCode = response.code
                val body = response.body
                if (!response.isSuccessful || body == null) {
                    val snippet = runCatching { body?.string()?.take(MAX_RESPONSE_BODY_CHARS) }.getOrNull().orEmpty()
                    return buildJsonObject {
                        put("ok", false)
                        put("action", "download")
                        put("path", destFile.path)
                        put("bytes", 0L)
                        put("status_code", statusCode)
                        put("error", "HTTP_ERROR")
                        put("message", "Download failed with HTTP $statusCode")
                        if (snippet.isNotEmpty()) put("response_body", snippet)
                    }
                }

                val parent = destFile.parentFile
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    return ioFailureJson(
                        action = "download",
                        path = destFile.path,
                        statusCode = statusCode,
                        message = "Failed to create parent directory: ${parent.path}"
                    )
                }

                val tmpFile = File(parent ?: destFile.parentFile, ".gd_tmp_${System.currentTimeMillis()}_${destFile.name}")
                var totalBytes = 0L
                try {
                    body.byteStream().use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            val buf = ByteArray(STREAM_BUFFER_SIZE)
                            while (true) {
                                val read = input.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                                totalBytes += read
                            }
                            output.flush()
                        }
                    }

                    if (!tmpFile.renameTo(destFile)) {
                        // Fallback if atomic rename fails across filesystems or existing target
                        if (destFile.exists()) destFile.delete()
                        if (!tmpFile.renameTo(destFile)) {
                            FileInputStream(tmpFile).use { inp ->
                                FileOutputStream(destFile).use { out ->
                                    val buf = ByteArray(STREAM_BUFFER_SIZE)
                                    while (true) {
                                        val read = inp.read(buf)
                                        if (read == -1) break
                                        out.write(buf, 0, read)
                                    }
                                    out.flush()
                                }
                            }
                            tmpFile.delete()
                        }
                    }
                } catch (e: IOException) {
                    runCatching { tmpFile.delete() }
                    return ioFailureJson("download", destFile.path, statusCode, e.message ?: e.javaClass.simpleName)
                } catch (e: SecurityException) {
                    runCatching { tmpFile.delete() }
                    return ioFailureJson("download", destFile.path, statusCode, e.message ?: e.javaClass.simpleName)
                }

                buildJsonObject {
                    put("ok", true)
                    put("action", "download")
                    put("path", destFile.path)
                    put("bytes", totalBytes)
                    put("status_code", statusCode)
                }
            }
        } catch (t: Throwable) {
            errorJson("download", "NETWORK_ERROR", t.message ?: t.javaClass.simpleName)
        }
    }

    fun uploadToUrl(
        srcPath: String,
        url: String,
        method: String = "PUT",
        headers: Map<String, String> = emptyMap(),
        allowedRoots: List<String> = emptyList()
    ): JsonObject {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://", ignoreCase = true) && !cleanUrl.startsWith("https://", ignoreCase = true)) {
            return errorJson("upload", "INVALID_URL", "URL must start with http:// or https://")
        }
        val httpMethod = method.trim().uppercase()
        if (httpMethod != "PUT" && httpMethod != "POST") {
            return errorJson("upload", "INVALID_METHOD", "Upload method must be PUT or POST")
        }
        validatePath(srcPath, allowedRoots)?.let { return it }

        val srcFile = File(canonicalizePath(srcPath))
        if (!srcFile.exists() || !srcFile.isFile) {
            return errorJson("upload", "FILE_NOT_FOUND", "File does not exist or is not a regular file: ${srcFile.path}")
        }
        if (!srcFile.canRead()) {
            return errorJson("upload", "PERMISSION_DENIED", "Cannot read file: ${srcFile.path}")
        }

        val fileLength = srcFile.length()
        val contentTypeHeader = headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value
        val mediaType = (contentTypeHeader ?: "application/octet-stream").toMediaTypeOrNull()

        val streamingBody = object : RequestBody() {
            override fun contentType() = mediaType
            override fun contentLength(): Long = fileLength

            override fun writeTo(sink: BufferedSink) {
                FileInputStream(srcFile).use { input ->
                    val buf = ByteArray(STREAM_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        sink.write(buf, 0, read)
                    }
                    sink.flush()
                }
            }
        }

        val reqBuilder = Request.Builder().url(cleanUrl)
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && !k.equals("Content-Type", ignoreCase = true)) {
                reqBuilder.header(k, v)
            }
        }
        if (httpMethod == "POST") {
            reqBuilder.post(streamingBody)
        } else {
            reqBuilder.put(streamingBody)
        }

        return try {
            client.newCall(reqBuilder.build()).execute().use { response ->
                val statusCode = response.code
                val respBody = runCatching { response.body?.string()?.take(MAX_RESPONSE_BODY_CHARS) }.getOrNull().orEmpty()
                buildJsonObject {
                    put("ok", response.isSuccessful)
                    put("action", "upload")
                    put("path", srcFile.path)
                    put("bytes", fileLength)
                    put("status_code", statusCode)
                    put("response_body", respBody)
                    if (!response.isSuccessful) {
                        put("error", "HTTP_ERROR")
                        put("message", "Upload failed with HTTP $statusCode")
                    }
                }
            }
        } catch (t: Throwable) {
            errorJson("upload", "NETWORK_ERROR", t.message ?: t.javaClass.simpleName)
        }
    }

    fun listDir(
        path: String,
        allowedRoots: List<String> = emptyList(),
        limit: Int = 100
    ): JsonObject {
        validatePath(path, allowedRoots)?.let { return it }
        val dir = File(canonicalizePath(path))
        if (!dir.exists()) {
            return errorJson("list", "NOT_FOUND", "Directory does not exist: ${dir.path}")
        }
        if (!dir.isDirectory) {
            return errorJson("list", "NOT_A_DIRECTORY", "Path is not a directory: ${dir.path}")
        }

        val maxItems = limit.coerceIn(1, 500)
        val rawFiles = dir.listFiles()
            ?: return errorJson("list", "PERMISSION_DENIED", "Unable to list directory: ${dir.path}")

        val sorted = rawFiles
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            .take(maxItems)

        return buildJsonObject {
            put("ok", true)
            put("action", "list")
            put("path", dir.path)
            put("count", sorted.size)
            putJsonArray("entries") {
                for (f in sorted) {
                    add(
                        buildJsonObject {
                            put("name", f.name)
                            put("path", f.path)
                            put("is_dir", f.isDirectory)
                            put("size", if (f.isFile) f.length() else 0L)
                            put("modified_ms", f.lastModified())
                        }
                    )
                }
            }
        }
    }

    fun statFile(
        path: String,
        allowedRoots: List<String> = emptyList()
    ): JsonObject {
        validatePath(path, allowedRoots)?.let { return it }
        val f = File(canonicalizePath(path))
        val exists = f.exists()
        return buildJsonObject {
            put("ok", true)
            put("action", "stat")
            put("exists", exists)
            put("path", f.path)
            put("is_dir", exists && f.isDirectory)
            put("size", if (exists && f.isFile) f.length() else 0L)
            put("modified_ms", if (exists) f.lastModified() else 0L)
        }
    }

    fun deleteFile(
        path: String,
        allowedRoots: List<String> = emptyList()
    ): JsonObject {
        validatePath(path, allowedRoots)?.let { return it }
        val canonical = canonicalizePath(path)
        val normTarget = canonical.trimEnd('/')
        val effectiveRoots = effectiveAllowedRoots(allowedRoots)

        val isRoot = normTarget.isEmpty() || effectiveRoots.any { rawRoot ->
            val rootCanonical = runCatching { File(rawRoot).canonicalPath }.getOrNull()?.trimEnd('/') ?: return@any false
            normTarget == rootCanonical
        }
        if (isRoot) {
            return errorJson("delete", "REFUSED_ROOT_DELETE", "Refusing to delete allowed root directory: $canonical")
        }

        val target = File(canonical)
        if (!target.exists()) {
            return errorJson("delete", "NOT_FOUND", "File does not exist: $canonical")
        }
        if (target.isDirectory) {
            return errorJson("delete", "IS_DIRECTORY", "Refusing to delete directory; only single files are supported: $canonical")
        }

        val deleted = runCatching { target.delete() }.getOrDefault(false)
        return buildJsonObject {
            put("ok", deleted)
            put("action", "delete")
            put("path", canonical)
            put("deleted", deleted)
            if (!deleted) {
                put("error", "DELETE_FAILED")
                put("message", "Failed to delete file: $canonical")
            }
        }
    }

    private fun ioFailureJson(action: String, path: String, statusCode: Int, message: String): JsonObject {
        val hint = if (path.startsWith(TEMP_APK_ROOT)) {
            " App UID may lack write permission to $TEMP_APK_ROOT; try downloading to /sdcard/Download/ or app cache instead."
        } else {
            ""
        }
        return buildJsonObject {
            put("ok", false)
            put("action", action)
            put("path", path)
            put("bytes", 0L)
            put("status_code", statusCode)
            put("error", "IO_ERROR")
            put("message", message + hint)
        }
    }

    private fun errorJson(action: String, code: String, message: String): JsonObject = buildJsonObject {
        put("ok", false)
        put("action", action)
        put("error", code)
        put("message", message)
    }
}
