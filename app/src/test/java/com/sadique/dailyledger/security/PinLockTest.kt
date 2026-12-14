package com.sadique.dailyledger.security

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class PinLockTest {
    /** Exactly what the old app stored, so migration is tested against the real format. */
    private fun legacy(pin: String): String =
        MessageDigest.getInstance("SHA-256").digest(("dailyledger-app-lock-v1:" + pin).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    @Test fun newHashesAreVersionedRandomlySaltedPbkdf2() {
        val first = PinLock.hash("1234")
        val second = PinLock.hash("1234")
        assertTrue(first.startsWith("pbkdf2-sha256\$v2\$${PinLock.ITERATIONS}\$"))
        assertEquals(5, first.split('$').size)
        // A fresh salt every time: the same PIN never stores the same value.
        assertNotEquals(first, second)
        assertTrue(PinLock.matches("1234", first))
        assertTrue(PinLock.matches("1234", second))
        assertFalse(PinLock.matches("1235", first))
        assertFalse(PinLock.needsMigration(first))
    }

    @Test fun legacyHashStillUnlocksOnceAndAsksToBeMigrated() {
        val stored = legacy("9876")
        assertTrue(PinLock.matches("9876", stored))
        assertFalse(PinLock.matches("9875", stored))
        assertTrue(PinLock.needsMigration(stored))
        // What the lock screen stores after that unlock.
        val migrated = PinLock.hash("9876")
        assertTrue(PinLock.matches("9876", migrated))
        assertFalse(PinLock.needsMigration(migrated))
    }

    @Test fun weakerOrBrokenStoredValuesNeverMatch() {
        val weak = PinLock.hash("1234", ByteArray(16) { it.toByte() }, 1_000)
        assertTrue(PinLock.matches("1234", weak))
        assertTrue(PinLock.needsMigration(weak))
        assertFalse(PinLock.matches("1234", ""))
        assertFalse(PinLock.matches("", weak))
        assertFalse(PinLock.matches("1234", "not a hash"))
        assertFalse(PinLock.matches("1234", weak.replace("v2", "v9")))
        assertFalse(PinLock.matches("1234", weak.replace("\$1000\$", "\$999999999\$")))
        assertFalse(PinLock.matches("1234", weak.dropLast(4)))
        assertFalse(PinLock.matches("1234", legacy("1234").uppercase()))
    }

    @Test fun cooldownStartsAtTheFifthFailureAndGrowsToACap() {
        var state = PinAttemptState()
        var now = 1_000_000L
        val waits = mutableListOf<Long>()
        repeat(12) {
            state = PinLock.recordFailure(state, now)
            waits += PinLock.remainingMillis(state, now)
            now = state.lockedUntil // the next guess only after waiting it out
        }
        assertEquals(
            listOf(0L, 0L, 0L, 0L, 30_000L, 60_000L, 120_000L, 300_000L, 600_000L, 900_000L, 900_000L, 900_000L),
            waits,
        )
        assertEquals(12, state.failures)
    }

    @Test fun guessingDuringACooldownNeitherCountsNorExtendsIt() {
        var state = PinAttemptState()
        repeat(5) { state = PinLock.recordFailure(state, 1_000_000L) }
        assertEquals(PinAttemptState(5, 1_030_000L), state)
        assertEquals(state, PinLock.recordFailure(state, 1_010_000L))
        assertEquals(20_000L, PinLock.remainingMillis(state, 1_010_000L))
        assertEquals(0L, PinLock.remainingMillis(state, 1_030_000L))
        // One more wrong PIN after the wait is the sixth failure, not a fresh start.
        assertEquals(PinAttemptState(6, 1_090_000L), PinLock.recordFailure(state, 1_030_000L))
    }
}
