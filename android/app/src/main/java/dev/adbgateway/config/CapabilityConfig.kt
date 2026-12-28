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
    val isHighRisk: Boolean = false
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
        subtitle = "读取通知摘要及后台剪贴板内容",
        tools = listOf("notifications_read", "clipboard"),
        defaultEnabled = false
    ),
    FILES(
        displayName = "文件传输",
        subtitle = "在手机与电脑之间上传和拉取文件",
        tools = listOf("file_transfer"),
        defaultEnabled = false,
        isHighRisk = true
    ),
    LOCATION_SENSORS(
        displayName = "定位与传感器",
        subtitle = "读取一次性位置快照与设备传感器列表/读数",
        tools = listOf("location_get", "sensors_read"),
        defaultEnabled = false,
        androidPermissions = listOf(Manifest.permission.ACCESS_COARSE_LOCATION)
    ),
    CAMERA(
        displayName = "相机抓拍",
        subtitle = "按需调用相机拍摄单张压缩照片",
        tools = listOf("camera_capture"),
        defaultEnabled = false,
        androidPermissions = listOf(Manifest.permission.CAMERA)
    ),
    CONTACTS_SMS(
        displayName = "通讯录与短信",
        subtitle = "检索联系人、收发短信与等待验证码",
        tools = listOf("contacts_search", "sms"),
        defaultEnabled = false,
        androidPermissions = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)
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
    val contactsSms: Boolean = false
) {
    fun isEnabled(id: CapabilityId): Boolean = when (id) {
        CapabilityId.SCREEN_CONTROL -> screenControl
        CapabilityId.SHELL -> shell
        CapabilityId.APP_FUNCTIONS -> appFunctions
        CapabilityId.NOTIFICATIONS_CLIPBOARD -> notificationsClipboard
        CapabilityId.FILES -> files
        CapabilityId.LOCATION_SENSORS -> locationSensors
        CapabilityId.CAMERA -> camera
        CapabilityId.CONTACTS_SMS -> contactsSms
    }

    fun withEnabled(id: CapabilityId, enabled: Boolean): CapabilityToggles = when (id) {
        CapabilityId.SCREEN_CONTROL -> copy(screenControl = enabled)
        CapabilityId.SHELL -> copy(shell = enabled)
        CapabilityId.APP_FUNCTIONS -> copy(appFunctions = enabled)
        CapabilityId.NOTIFICATIONS_CLIPBOARD -> copy(notificationsClipboard = enabled)
        CapabilityId.FILES -> copy(files = enabled)
        CapabilityId.LOCATION_SENSORS -> copy(locationSensors = enabled)
        CapabilityId.CAMERA -> copy(camera = enabled)
        CapabilityId.CONTACTS_SMS -> copy(contactsSms = enabled)
    }

    fun capabilityForTool(toolName: String): CapabilityId? = when (toolName) {
        "observe", "act", "type", "key", "launch", "display", "virtual_display", "screenshot" -> CapabilityId.SCREEN_CONTROL
        "shell", "device_info", "keepalive_tune" -> CapabilityId.SHELL
        "app_functions_list", "app_functions_call" -> CapabilityId.APP_FUNCTIONS
        "notifications_read", "clipboard" -> CapabilityId.NOTIFICATIONS_CLIPBOARD
        "file_transfer", "push_file", "pull_file" -> CapabilityId.FILES
        "location_get", "sensors_read" -> CapabilityId.LOCATION_SENSORS
        "camera_capture" -> CapabilityId.CAMERA
        "contacts_search", "sms" -> CapabilityId.CONTACTS_SMS
        else -> null
    }

    fun enabledCount(): Int = CapabilityId.entries.count { it.tools.isNotEmpty() && isEnabled(it) }
}
