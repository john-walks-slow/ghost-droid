package dev.adbgateway.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.view.Surface
import dev.adbgateway.BuildConfig
import dev.adbgateway.IShellService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import rikka.shizuku.Shizuku

enum class ShizukuState {
    NOT_RUNNING,
    PERMISSION_REQUIRED,
    BINDING,
    CONNECTED
}

class ShizukuManager(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(ShizukuState.NOT_RUNNING)
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    private val _humanTakeover = MutableStateFlow(false)
    val humanTakeover: StateFlow<Boolean> = _humanTakeover.asStateFlow()

    @Volatile
    var shellService: IShellService? = null
        private set

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(context.packageName, ShizukuShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                shellService = IShellService.Stub.asInterface(binder)
                _state.value = ShizukuState.CONNECTED
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            refreshState()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshState()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shellService = null
        _state.value = ShizukuState.NOT_RUNNING
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            bindService()
        } else {
            _state.value = ShizukuState.PERMISSION_REQUIRED
        }
    }

    fun init() {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        refreshState()
    }

    fun refreshState() {
        if (!Shizuku.pingBinder()) {
            _state.value = ShizukuState.NOT_RUNNING
            return
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) {
            _state.value = ShizukuState.PERMISSION_REQUIRED
            return
        }
        if (shellService == null) {
            bindService()
        } else {
            _state.value = ShizukuState.CONNECTED
        }
    }

    fun requestPermission() {
        if (Shizuku.pingBinder() && !Shizuku.isPreV11()) {
            Shizuku.requestPermission(1001)
        }
    }

    private fun bindService() {
        _state.value = ShizukuState.BINDING
        runCatching {
            Shizuku.bindUserService(userServiceArgs, connection)
        }.onFailure {
            _state.value = ShizukuState.NOT_RUNNING
        }
    }

    fun unbind() {
        runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
        shellService = null
    }

    suspend fun listVirtualDisplaysParsed(): List<VirtualDisplayInfo> = withContext(Dispatchers.IO) {
        val svc = shellService ?: return@withContext emptyList()
        runCatching {
            json.decodeFromString<List<VirtualDisplayInfo>>(svc.listVirtualDisplays())
        }.getOrDefault(emptyList())
    }

    suspend fun ensureDefaultVirtualDisplay(): Result<VirtualDisplayInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val svc = shellService ?: error("Shizuku is not connected")
            val existing = runCatching {
                json.decodeFromString<List<VirtualDisplayInfo>>(svc.listVirtualDisplays())
            }.getOrDefault(emptyList())
            existing.firstOrNull()?.let { return@runCatching it }
            val raw = svc.createVirtualDisplay("ai-agent-vd", 1080, 2400, 420, false, true)
            if (raw.contains("\"error\"")) error(raw)
            json.decodeFromString<VirtualDisplayInfo>(raw)
        }
    }

    suspend fun destroyVirtualDisplay(displayId: Int): Boolean = withContext(Dispatchers.IO) {
        val svc = shellService ?: return@withContext false
        runCatching { svc.destroyVirtualDisplay(displayId) }.getOrDefault(false)
    }

    fun attachPreviewSurface(displayId: Int, surface: Surface, width: Int, height: Int): Boolean {
        val svc = shellService ?: return false
        return runCatching { svc.attachMirrorSurface(displayId, surface, width, height) }.getOrDefault(false)
    }

    fun detachPreviewSurface(displayId: Int) {
        val svc = shellService ?: return
        runCatching { svc.detachMirrorSurface(displayId) }
    }

    fun setHumanTakeover(active: Boolean) {
        _humanTakeover.value = active
    }

    fun injectTouchEvent(
        displayId: Int,
        action: Int,
        x: Float,
        y: Float,
        downTime: Long,
        eventTime: Long
    ): Boolean {
        val svc = shellService ?: return false
        return runCatching {
            svc.injectTouchEvent(displayId, action, x, y, downTime, eventTime)
        }.getOrDefault(false)
    }

    fun injectKeyEvent(displayId: Int, keyCode: Int): Boolean {
        val svc = shellService ?: return false
        return runCatching {
            svc.injectKeyEvent(displayId, keyCode)
        }.getOrDefault(false)
    }
}
