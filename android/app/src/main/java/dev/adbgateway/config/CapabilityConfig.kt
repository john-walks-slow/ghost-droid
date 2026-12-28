package dev.adbgateway.config

import android.Manifest
import android.os.Build
import kotlinx.serialization.Serializable

enum class PermissionId(
    val label: String,
    val androidPermissions: List<String> = emptyList(),
    val isBase: Boolean = false
) {
    SHIZUKU(label = "Shizuku"),
    OVERLAY(label = "悬浮窗", isBase = true),
    BATTERY_OPTIMIZATION(label = "忽略电池优化", isBase = true),
    NOTIFICATION_ACCESS(label = "通知使用权"),
    CALENDAR(
        label = "日历",
        androidPermissions = listOf(
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
    ),
    LOCATION(
        label = "定位",
        androidPermissions = listOf(Manifest.permission.ACCESS_COARSE_LOCATION)
    ),
    CAMERA(
        label = "相机",
        androidPermissions = listOf(Manifest.permission.CAMERA)
    ),
    AUDIO(
        label = "麦克风",
        androidPermissions = listOf(Manifest.permission.RECORD_AUDIO)
    ),
    CONTACTS(
        label = "通讯录",
        androidPermissions = listOf(Manifest.permission.READ_CONTACTS)
    ),
    SMS(
        label = "短信",
        androidPermissions = listOf(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS
        )
    ),
    CALLS(
        label = "通话",
        androidPermissions = listOf(
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.CALL_PHONE
        )
    )
}

@Serializable
enum class CapabilityId(
    val displayName: String,
    val subtitle: String,
    val tools: List<String>,
    val defaultEnabled: Boolean,
    val requiredPermissions: List<PermissionId> = emptyList(),
    val minApiLevel: Int = 29,
    val isHighRisk: Boolean = false
) {
    SCREEN_CONTROL(
        displayName = "屏幕操控",
        subtitle = "观察屏幕、点击、滑动、输入与应用启动",
        tools = listOf("observe", "act", "type", "key", "launch", "display"),
        defaultEnabled = true,
        requiredPermissions = listOf(PermissionId.SHIZUKU)
    ),
    SHELL(
        displayName = "Shell 与系统",
        subtitle = "执行命令行与读取设备信息",
        tools = listOf("shell", "device_info"),
        defaultEnabled = true,
        requiredPermissions = listOf(PermissionId.SHIZUKU),
        isHighRisk = true
    ),
    APP_FUNCTIONS(
        displayName = "AppFunctions",
        subtitle = "调用第三方应用原生能力",
        tools = listOf("app_functions_list", "app_functions_call"),
        defaultEnabled = true,
        minApiLevel = 36
    ),
    NOTIFICATIONS(
        displayName = "通知",
        subtitle = "读取、回复、清除与发送系统通知",
        tools = listOf("notifications"),
        defaultEnabled = true,
        requiredPermissions = listOf(PermissionId.NOTIFICATION_ACCESS)
    ),
    CLIPBOARD(
        displayName = "剪贴板",
        subtitle = "读取与写入系统剪贴板",
        tools = listOf("clipboard"),
        defaultEnabled = true,
        requiredPermissions = listOf(PermissionId.SHIZUKU)
    ),
    FILES(
        displayName = "文件传输",
        subtitle = "上传与下载手机本地文件",
        tools = listOf("file_transfer"),
        defaultEnabled = true,
        requiredPermissions = listOf(PermissionId.SHIZUKU),
        isHighRisk = true
    ),
    CALENDAR(
        displayName = "日历",
        subtitle = "读取与创建本地日程",
        tools = listOf("calendar"),
        defaultEnabled = true,
        requiredPermissions = listOf(PermissionId.CALENDAR)
    ),
    ALARM(
        displayName = "闹钟与计时",
        subtitle = "设置系统闹钟与倒计时",
        tools = listOf("alarm"),
        defaultEnabled = true
    ),
    LOCATION(
        displayName = "定位",
        subtitle = "获取当前位置信息",
        tools = listOf("location_get"),
        defaultEnabled = false,
        requiredPermissions = listOf(PermissionId.LOCATION)
    ),
    SENSORS(
        displayName = "传感器",
        subtitle = "读取电量、光线、加速度与步数",
        tools = listOf("sensors"),
        defaultEnabled = false
    ),
    CAMERA(
        displayName = "相机",
        subtitle = "按需拍照与录制视频",
        tools = listOf("camera"),
        defaultEnabled = false,
        requiredPermissions = listOf(PermissionId.CAMERA)
    ),
    AUDIO(
        displayName = "麦克风",
        subtitle = "录制语音备忘",
        tools = listOf("audio"),
        defaultEnabled = false,
        requiredPermissions = listOf(PermissionId.AUDIO)
    ),
    CONTACTS(
        displayName = "通讯录",
        subtitle = "检索联系人信息",
        tools = listOf("contacts_search"),
        defaultEnabled = false,
        requiredPermissions = listOf(PermissionId.CONTACTS)
    ),
    SMS(
        displayName = "短信",
        subtitle = "读取与发送短信",
        tools = listOf("sms"),
        defaultEnabled = false,
        requiredPermissions = listOf(PermissionId.SMS)
    ),
    CALLS(
        displayName = "通话",
        subtitle = "查询通话记录与拨号",
        tools = listOf("calls"),
        defaultEnabled = false,
        requiredPermissions = listOf(PermissionId.CALLS)
    );

    val androidPermissions: List<String>
        get() = requiredPermissions.flatMap { it.androidPermissions }

    val requiresNotificationAccess: Boolean
        get() = PermissionId.NOTIFICATION_ACCESS in requiredPermissions

    fun isAvailableOnDevice(): Boolean = Build.VERSION.SDK_INT >= minApiLevel
}

@Serializable
data class CapabilityToggles(
    val screenControl: Boolean = true,
    val shell: Boolean = true,
    val appFunctions: Boolean = true,
    val notifications: Boolean = true,
    val clipboard: Boolean = true,
    val files: Boolean = true,
    val calendar: Boolean = true,
    val alarm: Boolean = true,
    val location: Boolean = false,
    val sensors: Boolean = false,
    val camera: Boolean = false,
    val audio: Boolean = false,
    val contacts: Boolean = false,
    val sms: Boolean = false,
    val calls: Boolean = false
) {
    companion object {
        fun allEnabled(): CapabilityToggles = CapabilityToggles(
            screenControl = true,
            shell = true,
            appFunctions = true,
            notifications = true,
            clipboard = true,
            files = true,
            calendar = true,
            alarm = true,
            location = true,
            sensors = true,
            camera = true,
            audio = true,
            contacts = true,
            sms = true,
            calls = true
        )

        fun allDisabled(): CapabilityToggles = CapabilityToggles(
            screenControl = false,
            shell = false,
            appFunctions = false,
            notifications = false,
            clipboard = false,
            files = false,
            calendar = false,
            alarm = false,
            location = false,
            sensors = false,
            camera = false,
            audio = false,
            contacts = false,
            sms = false,
            calls = false
        )
    }

    fun isEnabled(id: CapabilityId): Boolean = when (id) {
        CapabilityId.SCREEN_CONTROL -> screenControl
        CapabilityId.SHELL -> shell
        CapabilityId.APP_FUNCTIONS -> appFunctions
        CapabilityId.NOTIFICATIONS -> notifications
        CapabilityId.CLIPBOARD -> clipboard
        CapabilityId.FILES -> files
        CapabilityId.CALENDAR -> calendar
        CapabilityId.ALARM -> alarm
        CapabilityId.LOCATION -> location
        CapabilityId.SENSORS -> sensors
        CapabilityId.CAMERA -> camera
        CapabilityId.AUDIO -> audio
        CapabilityId.CONTACTS -> contacts
        CapabilityId.SMS -> sms
        CapabilityId.CALLS -> calls
    }

    fun withEnabled(id: CapabilityId, enabled: Boolean): CapabilityToggles = when (id) {
        CapabilityId.SCREEN_CONTROL -> copy(screenControl = enabled)
        CapabilityId.SHELL -> copy(shell = enabled)
        CapabilityId.APP_FUNCTIONS -> copy(appFunctions = enabled)
        CapabilityId.NOTIFICATIONS -> copy(notifications = enabled)
        CapabilityId.CLIPBOARD -> copy(clipboard = enabled)
        CapabilityId.FILES -> copy(files = enabled)
        CapabilityId.CALENDAR -> copy(calendar = enabled)
        CapabilityId.ALARM -> copy(alarm = enabled)
        CapabilityId.LOCATION -> copy(location = enabled)
        CapabilityId.SENSORS -> copy(sensors = enabled)
        CapabilityId.CAMERA -> copy(camera = enabled)
        CapabilityId.AUDIO -> copy(audio = enabled)
        CapabilityId.CONTACTS -> copy(contacts = enabled)
        CapabilityId.SMS -> copy(sms = enabled)
        CapabilityId.CALLS -> copy(calls = enabled)
    }

    fun capabilityForTool(toolName: String): CapabilityId? = when (toolName) {
        "observe", "act", "type", "key", "launch", "display", "virtual_display", "screenshot" -> CapabilityId.SCREEN_CONTROL
        "shell", "device_info", "keepalive_tune" -> CapabilityId.SHELL
        "app_functions_list", "app_functions_call" -> CapabilityId.APP_FUNCTIONS
        "notifications", "notifications_read" -> CapabilityId.NOTIFICATIONS
        "clipboard" -> CapabilityId.CLIPBOARD
        "file_transfer", "push_file", "pull_file" -> CapabilityId.FILES
        "calendar" -> CapabilityId.CALENDAR
        "alarm" -> CapabilityId.ALARM
        "location_get" -> CapabilityId.LOCATION
        "sensors", "sensors_read" -> CapabilityId.SENSORS
        "camera", "camera_capture" -> CapabilityId.CAMERA
        "audio" -> CapabilityId.AUDIO
        "contacts_search" -> CapabilityId.CONTACTS
        "sms" -> CapabilityId.SMS
        "calls" -> CapabilityId.CALLS
        else -> null
    }

    fun enabledCount(): Int = CapabilityId.entries.count { it.tools.isNotEmpty() && isEnabled(it) }
}
