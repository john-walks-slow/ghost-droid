package dev.adbgateway.log

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AuditLogEntry(
    val timestamp: String,
    val tag: String,
    val message: String,
    val isError: Boolean = false
)

class AuditLogStore(private val maxEntries: Int = 200) {
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val _entries = MutableStateFlow<List<AuditLogEntry>>(emptyList())
    val entries: StateFlow<List<AuditLogEntry>> = _entries.asStateFlow()

    @Synchronized
    fun add(tag: String, message: String, isError: Boolean = false) {
        val entry = AuditLogEntry(
            timestamp = fmt.format(Date()),
            tag = tag,
            message = message.take(300),
            isError = isError
        )
        val next = (_entries.value + entry).takeLast(maxEntries)
        _entries.value = next
    }

    @Synchronized
    fun clear() {
        _entries.value = emptyList()
    }
}
