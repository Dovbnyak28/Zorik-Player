package app.zorik.player.player

import android.content.Context
import android.os.PowerManager
import app.zorik.player.log.AppLog

private const val TAG = "CpuWakeLock"

/** Keeps the CPU running with the screen off until [hold]'s timeout runs out or [release]. */
interface CpuWakeLock {
    /** Takes the lock, or moves its timeout to [timeoutMillis] from now when it is already held. */
    fun hold(timeoutMillis: Long)

    fun release()

    /** For owners that never need the CPU on their own, and for tests. */
    object None : CpuWakeLock {
        override fun hold(timeoutMillis: Long) = Unit
        override fun release() = Unit
    }
}

/**
 * A partial wake lock under [tag]. Not reference counted, so one [release] lets go however many
 * times [hold] was called, and the latest [hold] sets the timeout.
 */
class PartialCpuWakeLock(context: Context, private val tag: String) : CpuWakeLock {
    private val appContext = context.applicationContext
    private var lock: PowerManager.WakeLock? = null

    // Same reasoning as CastWakeLocks: a lock that cannot be taken (power service missing, an OEM
    // restriction) must not crash the player. The phone then just sleeps as it did before.
    @Suppress("TooGenericExceptionCaught")
    override fun hold(timeoutMillis: Long) {
        try {
            val wakeLock = lock ?: (appContext.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)
                .apply { setReferenceCounted(false) }
                .also { lock = it }
            wakeLock.acquire(timeoutMillis)
        } catch (e: Exception) {
            AppLog.w(TAG) { "Failed to acquire $tag: ${e.javaClass.simpleName}" }
        }
    }

    override fun release() {
        lock?.let { if (it.isHeld) it.release() }
    }
}
