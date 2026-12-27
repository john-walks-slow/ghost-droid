package dev.adbgateway.config

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.util.Locale

object DeviceNameResolver {
    private const val MAX_LENGTH = 24
    private val NON_SLUG_CHARS = Regex("[^a-z0-9]+")

    fun resolveDefaultName(context: Context): String {
        val cr = context.contentResolver
        val fromGlobalConst = runCatching {
            Settings.Global.getString(cr, Settings.Global.DEVICE_NAME)
        }.getOrNull()
        val fromGlobalLiteral = if (fromGlobalConst.isNullOrBlank()) {
            runCatching {
                Settings.Global.getString(cr, "device_name")
            }.getOrNull()
        } else {
            fromGlobalConst
        }
        val candidate = when {
            !fromGlobalLiteral.isNullOrBlank() -> fromGlobalLiteral
            !Build.MODEL.isNullOrBlank() -> Build.MODEL
            else -> "android"
        }
        return slugify(candidate)
    }

    fun slugify(raw: String): String {
        val cleaned = raw
            .trim()
            .lowercase(Locale.US)
            .replace(NON_SLUG_CHARS, "-")
            .trim('-')
            .take(MAX_LENGTH)
            .trim('-')
        return cleaned.ifBlank { "android" }
    }
}
