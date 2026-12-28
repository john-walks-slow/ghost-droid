package dev.adbgateway.config

import android.Manifest
import android.os.Build
import kotlinx.serialization.Serializable

@Serializable
enum class CapabilityId(
    val displayName: String,
    val subtitle: String,
    val tools: List<String>,
    val defaultEnabled: Boolean,
    val androidPermissions: List<String> = emptyList(),
    val minApiLevel: Int = 29,
    val isHighRisk: Boolean = false,
    val requiresNotificationAccess: Boolean = false
) {
    SCREEN_CONTROL(
        displayName = "屏幕操控",
        subtitle = "虚拟屏/主屏观察、点击、滑动、输入与应用启动",
        tools = listOf("observe", "act", "type", "key", "launch", "display"),
        defaultEnabled = true
    ),
    SHELL(
        displayName = "Shell 与系统",
        subtitle = "UID 2000 命令行执行与设备信息读取",
        tools = listOf("shell", "device_info"),
        defaultEnabled = true,
        isHighRisk = true
    ),
    APP_FUNCTIONS(
        displayName = "AppFunctions 桥接",
        subtitle = "Android 16+ 发现并调用第三方应用原生函数",
        tools = listOf("app_functions_list", "app_functions_call"),
        defaultEnabled = true,
        minApiLevel = 36
    ),
    NOTIFICATIONS_CLIPBOARD(
        displayName = "通知与剪贴板",
        subtitle = "读取/等待/回复/清除/发送通知，以及剪贴板读写",
        tools = listOf("notifications", "clipboard"),
        defaultEnabled = false,
        requiresNotificationAccess = true
    ),
    FILES(
        displayName = "文件传输",
        subtitle = "局域网直传与零 Token 流式文件上传/下载",
        tools = listOf("file_transfer"),
        defaultEnabled = false,
        isHighRisk = true
    ),
    LOCATION_SENSORS(
        displayName = "定位与传感器",
        subtitle = "位置快照与实时传感器读数（电量、光线、加速度、步数等）",
        tools = listOf("location_get", "sensors"),
        defaultEnabled = false,
        androidPermissions = listOf(Manifest.permission.ACCESS_COARSE_LOCATION)
    ),
    CAMERA(
        displayName = "相机（拍照与录像）",
        subtitle = "按需静默拍照（预览或落盘）与录制视频",
        tools = listOf("camera"),
        defaultEnabled = false,
        androidPermissions = listOf(Manifest.permission.CAMERA)
    ),
    AUDIO(
        displayName = "麦克风录音",
        subtitle = "定长或后台持续录制 M4A 语音备忘",
        tools = listOf("audio"),
        defaultEnabled = false,
        androidPermissions = listOf(Manifest.permission.RECORD_AUDIO)
    ),
    CONTACTS_SMS(
        displayName = "通讯录、短信与通话",
        subtitle = "检索联系人、收发短信、等验证码、查通话记录与拨号",
        tools = listOf("contacts_search", "sms", "calls"),
        defaultEnabled = false,
        androidPermissions = listOf(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.CALL_PHONE
        )
    ),
    CALENDAR_ALARM(
        displayName = "日历与闹钟",
        subtitle = "读写本地日程、设置闹钟与倒计时",
        tools = listOf("calendar", "alarm"),
        defaultEnabled = false,
        androidPermissions = listOf(
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
    );

    fun isAvailableOnDevice(): Boolean = Build.VERSION.SDK_INT >= minApiLevel
}

@Serializable
data class CapabilityToggles(
    val screenControl: Boolean = true,
    val shell: Boolean = true,
    val appFunctions: Boolean = true,
    val notificationsClipboard: Boolean = false,
    val files: Boolean = false,
    val locationSensors: Boolean = false,
    val camera: Boolean = false,
    val audio: Boolean = false,
    val contactsSms: Boolean = false,
    val calendarAlarm: Boolean = false
) {
    companion object {
        fun allEnabled(): CapabilityToggles = CapabilityToggles(
            screenControl = true,
            shell = true,
            appFunctions = true,
            notificationsClipboard = true,
            files = true,
            locationSensors = true,
            camera = true,
            audio = true,
            contactsSms = true,
            calendarAlarm = true
        )

        fun allDisabled(): CapabilityToggles = CapabilityToggles(
            screenControl = false,
            shell = false,
            appFunctions = false,
            notificationsClipboard = false,
            files = false,
            locationSensors = false,
            camera = false,
            audio = false,
            contactsSms = false,
            calendarAlarm = false
        )
    }

    fun isEnabled(id: CapabilityId): Boolean = when (id) {
        CapabilityId.SCREEN_CONTROL -> screenControl
        CapabilityId.SHELL -> shell
        CapabilityId.APP_FUNCTIONS -> appFunctions
        CapabilityId.NOTIFICATIONS_CLIPBOARD -> notificationsClipboard
        CapabilityId.FILES -> files
        CapabilityId.LOCATION_SENSORS -> locationSensors
        CapabilityId.CAMERA -> camera
        CapabilityId.AUDIO -> audio
        CapabilityId.CONTACTS_SMS -> contactsSms
        CapabilityId.CALENDAR_ALARM -> calendarAlarm
    }

    fun withEnabled(id: CapabilityId, enabled: Boolean): CapabilityToggles = when (id) {
        CapabilityId.SCREEN_CONTROL -> copy(screenControl = enabled)
        CapabilityId.SHELL -> copy(shell = enabled)
        CapabilityId.APP_FUNCTIONS -> copy(appFunctions = enabled)
        CapabilityId.NOTIFICATIONS_CLIPBOARD -> copy(notificationsClipboard = enabled)
        CapabilityId.FILES -> copy(files = enabled)
        CapabilityId.LOCATION_SENSORS -> copy(locationSensors = enabled)
        CapabilityId.CAMERA -> copy(camera = enabled)
        CapabilityId.AUDIO -> copy(audio = enabled)
        CapabilityId.CONTACTS_SMS -> copy(contactsSms = enabled)
        CapabilityId.CALENDAR_ALARM -> copy(calendarAlarm = enabled)
    }

    fun capabilityForTool(toolName: String): CapabilityId? = when (toolName) {
        "observe", "act", "type", "key", "launch", "display", "virtual_display", "screenshot" -> CapabilityId.SCREEN_CONTROL
        "shell", "device_info", "keepalive_tune" -> CapabilityId.SHELL
        "app_functions_list", "app_functions_call" -> CapabilityId.APP_FUNCTIONS
        "notifications", "notifications_read", "clipboard" -> CapabilityId.NOTIFICATIONS_CLIPBOARD
        "file_transfer", "push_file", "pull_file" -> CapabilityId.FILES
        "location_get", "sensors", "sensors_read" -> CapabilityId.LOCATION_SENSORS
        "camera", "camera_capture" -> CapabilityId.CAMERA
        "audio" -> CapabilityId.AUDIO
        "contacts_search", "sms", "calls" -> CapabilityId.CONTACTS_SMS
        "calendar", "alarm" -> CapabilityId.CALENDAR_ALARM
        else -> null
    }

    fun enabledCount(): Int = CapabilityId.entries.count { it.tools.isNotEmpty() && isEnabled(it) }
}
