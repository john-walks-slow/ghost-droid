package dev.adbgateway.shizuku

import android.content.ClipData
import android.content.Context
import android.os.Build
import android.os.IBinder
import androidx.annotation.Keep
import dev.adbgateway.IShellService
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

@Serializable
data class ShellExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
)

class ShizukuShellService : IShellService.Stub {
    private val serviceContext: Context?
    private val vdController: VirtualDisplayController

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
        }
    }

    @Keep
    constructor() : super() {
        serviceContext = null
        vdController = VirtualDisplayController(null)
    }

    @Keep
    constructor(context: Context) : super() {
        serviceContext = context
        vdController = VirtualDisplayController(context)
    }

    private val json = Json { encodeDefaults = true }

    override fun destroy() {
        vdController.destroyAll()
        exitProcess(0)
    }

    private fun drainStreamCapped(stream: InputStream, maxBytes: Int = MAX_STREAM_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        try {
            stream.use { inp ->
                while (true) {
                    val read = inp.read(buf)
                    if (read == -1) break
                    val remaining = maxBytes - total
                    if (remaining > 0) {
                        val toWrite = minOf(read, remaining)
                        out.write(buf, 0, toWrite)
                        total += toWrite
                    }
                }
            }
        } catch (_: Throwable) {
            // Stream closed on process termination
        }
        return out.toByteArray()
    }

    override fun exec(command: String, timeoutMs: Long): String {
        return try {
            val process = ProcessBuilder("sh", "-c", command).start()
            var stdoutBytes = ByteArray(0)
            var stderrBytes = ByteArray(0)
            val outThread = thread(isDaemon = true, name = "sh-stdout") {
                stdoutBytes = drainStreamCapped(process.inputStream)
            }
            val errThread = thread(isDaemon = true, name = "sh-stderr") {
                stderrBytes = drainStreamCapped(process.errorStream)
            }
            val finished = process.waitFor(timeoutMs.coerceIn(1000L, 120_000L), TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                outThread.join(300L)
                errThread.join(300L)
                return json.encodeToString(ShellExecResult(124, "", "Command timed out after ${timeoutMs}ms"))
            }
            outThread.join(1500L)
            errThread.join(1500L)
            val stdout = String(stdoutBytes, Charsets.UTF_8)
            val stderr = String(stderrBytes, Charsets.UTF_8)
            json.encodeToString(ShellExecResult(process.exitValue(), stdout, stderr))
        } catch (t: Throwable) {
            json.encodeToString(ShellExecResult(-1, "", t.message ?: t.javaClass.simpleName))
        }
    }

    override fun screencapPng(): ByteArray {
        val process = ProcessBuilder("screencap", "-p").start()
        val bytes = process.inputStream.readBytes()
        process.waitFor(10, TimeUnit.SECONDS)
        return bytes
    }

    override fun dumpUiTree(displayId: Int): String {
        val tmpPath = "/data/local/tmp/adb_gw_window_dump_${displayId}.xml"
        val cmd = if (displayId > 0) {
            "(uiautomator dump --windows $tmpPath || uiautomator dump $tmpPath) >/dev/null 2>&1 && cat $tmpPath"
        } else {
            "uiautomator dump $tmpPath >/dev/null 2>&1 && cat $tmpPath"
        }
        val p = ProcessBuilder("sh", "-c", cmd).start()
        val xml = p.inputStream.bufferedReader().use { it.readText() }
        p.waitFor(15, TimeUnit.SECONDS)
        return xml
    }

    override fun writeFile(remotePath: String, data: ByteArray): Boolean {
        return try {
            val file = File(remotePath)
            file.parentFile?.mkdirs()
            file.writeBytes(data)
            true
        } catch (_: Throwable) {
            false
        }
    }

    override fun readFile(remotePath: String): ByteArray {
        val file = File(remotePath)
        return if (file.exists() && file.canRead()) file.readBytes() else ByteArray(0)
    }

    override fun createVirtualDisplay(
        name: String,
        width: Int,
        height: Int,
        densityDpi: Int,
        systemDecorations: Boolean,
        destroyContentOnClose: Boolean
    ): String {
        return try {
            val info = vdController.create(name, width, height, densityDpi, systemDecorations, destroyContentOnClose)
            json.encodeToString(info)
        } catch (t: Throwable) {
            "{\"error\":\"${(t.message ?: t.javaClass.simpleName).replace("\"", "'")}\"}"
        }
    }

    override fun destroyVirtualDisplay(displayId: Int): Boolean = vdController.destroy(displayId)

    override fun listVirtualDisplays(): String = json.encodeToString(vdController.list())

    override fun captureVirtualDisplayToFile(displayId: Int, outPath: String): String {
        return json.encodeToString(vdController.captureToFile(displayId, outPath))
    }

    override fun attachMirrorSurface(displayId: Int, surface: android.view.Surface, width: Int, height: Int): Boolean {
        return vdController.attachMirrorSurface(displayId, surface, width, height)
    }

    override fun detachMirrorSurface(displayId: Int) {
        vdController.detachMirrorSurface(displayId)
    }

    override fun injectTouchEvent(
        displayId: Int,
        action: Int,
        x: Float,
        y: Float,
        downTime: Long,
        eventTime: Long
    ): Boolean {
        return vdController.injectTouchEvent(displayId, action, x, y, downTime, eventTime)
    }

    override fun injectKeyEvent(displayId: Int, keyCode: Int): Boolean {
        return vdController.injectKeyEvent(displayId, keyCode)
    }

    private fun getIClipboard(): Any? {
        return runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java).invoke(null, "clipboard") as? IBinder
                ?: return null
            val stubClass = Class.forName("android.content.IClipboard\$Stub")
            stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        }.getOrNull()
    }

    override fun getClipboardText(): String? {
        val iclip = getIClipboard() ?: return null
        val methods = iclip.javaClass.methods.filter { it.name == "getPrimaryClip" }
        for (m in methods.sortedByDescending { it.parameterTypes.size }) {
            val args = buildClipboardArgs(m.parameterTypes, clip = null) ?: continue
            try {
                val clipResult = m.invoke(iclip, *args) as? ClipData ?: return ""
                return if (clipResult.itemCount > 0) {
                    clipResult.getItemAt(0)?.text?.toString()
                        ?: clipResult.getItemAt(0)?.let { item ->
                            serviceContext?.let { item.coerceToText(it)?.toString() }
                        }
                        ?: ""
                } else {
                    ""
                }
            } catch (_: Throwable) {
                continue
            }
        }
        return null
    }

    override fun setClipboardText(text: String): Boolean {
        val iclip = getIClipboard() ?: return false
        val clip = ClipData.newPlainText("GhostDroid", text)
        val methods = iclip.javaClass.methods.filter { it.name == "setPrimaryClip" }
        for (m in methods.sortedByDescending { it.parameterTypes.size }) {
            val args = buildClipboardArgs(m.parameterTypes, clip = clip) ?: continue
            val ok = runCatching {
                m.invoke(iclip, *args)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    private fun buildClipboardArgs(paramTypes: Array<Class<*>>, clip: ClipData?): Array<Any?>? {
        val args = arrayOfNulls<Any?>(paramTypes.size)
        var stringIdx = 0
        for (i in paramTypes.indices) {
            val t = paramTypes[i]
            args[i] = when {
                t == ClipData::class.java -> clip ?: return null
                t == String::class.java -> {
                    val v = if (stringIdx == 0) SHELL_PKG else null
                    stringIdx++
                    v
                }
                t == Int::class.javaPrimitiveType || t == Int::class.javaObjectType -> 0
                t == Boolean::class.javaPrimitiveType || t == Boolean::class.javaObjectType -> false
                else -> return null
            }
        }
        return args
    }

    companion object {
        private const val SHELL_PKG = "com.android.shell"
        private const val MAX_STREAM_BYTES = 2 * 1024 * 1024
    }
}
