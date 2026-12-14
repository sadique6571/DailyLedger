package com.sadique.dailyledger.security

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class AppLockGateTest {
    private val now = 1_000_000L

    @Before fun setUp() { AppLockGate.lock(); SystemFlowGuard.reset() }
    @After fun tearDown() { AppLockGate.lock(); SystemFlowGuard.reset() }

    @Test fun leavingTheAppLocksItAtOnceWhenALockIsConfigured() {
        AppLockGate.markUnlocked("alice")
        assertTrue(AppLockGate.onBackground(lockConfigured = true, changingConfigurations = false, now = now))
        assertNull(AppLockGate.unlockedOwner)
    }

    @Test fun rotationAndNoLockKeepTheSession() {
        AppLockGate.markUnlocked("alice")
        assertFalse(AppLockGate.onBackground(lockConfigured = true, changingConfigurations = true, now = now))
        assertEquals("alice", AppLockGate.unlockedOwner)
        // No lock configured: the session stays unlocked, so switching a PIN
        // on in Settings does not lock the user out of that very screen.
        assertFalse(AppLockGate.onBackground(lockConfigured = false, changingConfigurations = false, now = now))
        assertEquals("alice", AppLockGate.unlockedOwner)
    }

    @Test fun aSystemFlowLeaseSuppressesTheLockUntilItsCallback() {
        AppLockGate.markUnlocked("alice")
        val lease = SystemFlowGuard.begin(now)
        assertFalse(AppLockGate.onBackground(true, false, now + 1_000))
        assertEquals("alice", AppLockGate.unlockedOwner)
        lease.end()
        lease.end() // safe twice
        assertTrue(AppLockGate.onBackground(true, false, now + 2_000))
        assertNull(AppLockGate.unlockedOwner)
    }

    @Test fun aLostCallbackOnlyDelaysTheLock() {
        AppLockGate.markUnlocked("alice")
        SystemFlowGuard.begin(now) // its result never arrives
        assertFalse(AppLockGate.onBackground(true, false, now + SystemFlowGuard.SUPPRESSION_MILLIS - 1))
        assertTrue(AppLockGate.onBackground(true, false, now + SystemFlowGuard.SUPPRESSION_MILLIS))
        assertNull(AppLockGate.unlockedOwner)
    }

    @Test fun fireAndForgetFlowIsSuppressedUntilTheAppReturns() {
        AppLockGate.markUnlocked("alice")
        assertEquals("launched", SystemFlowGuard.runSystemFlow(now) { "launched" })
        assertFalse(AppLockGate.onBackground(true, false, now + 1_000))
        SystemFlowGuard.onForeground()
        assertTrue(AppLockGate.onBackground(true, false, now + 2_000))
    }

    @Test fun aFailedLaunchLeavesNoSuppressionBehind() {
        AppLockGate.markUnlocked("alice")
        assertThrows(IllegalStateException::class.java) {
            SystemFlowGuard.runSystemFlow(now) { throw IllegalStateException("no installer") }
        }
        assertTrue(AppLockGate.onBackground(true, false, now + 1_000))
        assertNull(AppLockGate.unlockedOwner)
    }
}
