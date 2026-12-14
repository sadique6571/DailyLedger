package com.sadique.dailyledger.security

/**
 * Suppression for system screens this app deliberately sends the user to —
 * the biometric prompt, the contact picker, an installer or permission
 * screen, a document picker — so the trip out and back is not treated as
 * "the app was left in the background" by [AppLockGate].
 *
 * Two shapes, matching how Android flows end:
 *
 *  - A flow that reports back (activity result, prompt callback): hold a
 *    [Lease] from just before launching it until its callback runs.
 *    `val lease = SystemFlowGuard.begin()` … `lease.end()`
 *  - A fire-and-forget `startActivity` with no result (share sheet,
 *    installer): wrap the launch in [runSystemFlow]; the suppression is
 *    consumed when the app next comes to the foreground.
 *
 * Every suppression expires after [SUPPRESSION_MILLIS] even if its callback
 * never arrives, so a lost result can delay the background lock, never
 * disable it. State is process memory only: process death starts locked.
 */
object SystemFlowGuard {
    internal const val SUPPRESSION_MILLIS = 30L * 60L * 1_000L

    private var nextId = 0L
    private val leases = mutableMapOf<Long, Long>() // lease id -> expiry millis
    private var untilReturnExpiry = 0L

    class Lease internal constructor(private val id: Long) : AutoCloseable {
        /** Ends this suppression. Safe to call more than once. */
        fun end() = release(id)
        override fun close() = end()
    }

    @Synchronized
    fun begin(now: Long = System.currentTimeMillis()): Lease {
        val id = ++nextId
        leases[id] = now + SUPPRESSION_MILLIS
        return Lease(id)
    }

    @Synchronized
    private fun release(id: Long) { leases.remove(id) }

    /**
     * Runs [launch] (typically a `startActivity` with no result) with the
     * background lock suppressed until the app returns to the foreground.
     * If the launch throws, the suppression is dropped and the exception
     * rethrown, so a missing target app never leaves the lock suppressed.
     */
    fun <T> runSystemFlow(now: Long = System.currentTimeMillis(), launch: () -> T): T {
        synchronized(this) { untilReturnExpiry = now + SUPPRESSION_MILLIS }
        return try {
            launch()
        } catch (e: Throwable) {
            synchronized(this) { untilReturnExpiry = 0L }
            throw e
        }
    }

    @Synchronized
    internal fun isSuppressed(now: Long = System.currentTimeMillis()): Boolean {
        leases.entries.removeAll { it.value <= now }
        if (untilReturnExpiry <= now) untilReturnExpiry = 0L
        return leases.isNotEmpty() || untilReturnExpiry > 0L
    }

    /** The app is visible again: a fire-and-forget trip is over. Leases end in their own callbacks. */
    @Synchronized
    internal fun onForeground() { untilReturnExpiry = 0L }

    @Synchronized
    internal fun reset() { leases.clear(); untilReturnExpiry = 0L }
}

/**
 * Who, if anyone, has unlocked this process. Deliberately memory-only:
 * rotation and other configuration changes keep the same process, so the
 * user is not asked again for turning the phone, while process death —
 * including Android killing the app in the background and restoring its
 * saved state later — always starts locked. Nothing here is written to
 * disk or saved instance state.
 */
object AppLockGate {
    @Volatile
    var unlockedOwner: String? = null
        private set

    fun markUnlocked(owner: String) { unlockedOwner = owner }

    fun lock() { unlockedOwner = null }

    /**
     * Called when the activity stops. Locks immediately when a lock is
     * configured, except for a configuration change (rotation, theme,
     * font size — the same session continuing) and a suppressed system
     * flow (see [SystemFlowGuard]). With no lock configured the session
     * stays "unlocked", so turning a PIN or biometrics on in Settings
     * does not throw the user straight onto the lock screen.
     *
     * Returns true when this call locked the app.
     */
    fun onBackground(
        lockConfigured: Boolean,
        changingConfigurations: Boolean,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!lockConfigured || changingConfigurations || SystemFlowGuard.isSuppressed(now)) return false
        lock()
        return true
    }
}
