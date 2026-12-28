package dev.adbgateway.capabilities

import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates exclusive microphone access between AudioRecorderHelper and CameraCaptureHelper
 * (video recording with audio) to prevent hardware/AudioRecord collisions.
 */
object AudioInputCoordinator {
    private val mutex = Mutex()
    private val holderRef = AtomicReference<String?>(null)

    fun isMicBusy(): Boolean = holderRef.get() != null || mutex.isLocked

    fun activeHolder(): String? = holderRef.get()

    /**
     * Non-blocking attempt to acquire the microphone lock for long-running / background capture.
     * Returns true if acquired, false if another holder currently owns the microphone.
     */
    fun tryAcquireMic(holder: String): Boolean {
        val cleanHolder = holder.trim().ifEmpty { "unknown" }
        if (!holderRef.compareAndSet(null, cleanHolder)) {
            return false
        }
        val locked = runCatching { mutex.tryLock(cleanHolder) }.getOrDefault(false)
        if (!locked) {
            holderRef.compareAndSet(cleanHolder, null)
            return false
        }
        return true
    }

    /**
     * Releases the microphone lock if owned by [holder].
     * Returns true if released, false if [holder] was not the active owner.
     */
    fun releaseMic(holder: String): Boolean {
        val cleanHolder = holder.trim().ifEmpty { "unknown" }
        if (!holderRef.compareAndSet(cleanHolder, null)) {
            return false
        }
        runCatching { mutex.unlock(cleanHolder) }
        return true
    }

    /**
     * Suspends until the microphone lock is available, executes [block], and guarantees release.
     */
    suspend fun <T> withMicLock(holder: String, block: suspend () -> T): T {
        val cleanHolder = holder.trim().ifEmpty { "unknown" }
        mutex.lock(cleanHolder)
        holderRef.set(cleanHolder)
        return try {
            block()
        } finally {
            holderRef.compareAndSet(cleanHolder, null)
            runCatching { mutex.unlock(cleanHolder) }
        }
    }
}
