package com.sadique.dailyledger.sync

import org.junit.Assert.*
import org.junit.Test

class BackupWorkGateTest {
    private val now = 12_000_000L
    private val justChecked = now - 60_000L

    @Test fun editWorkIsNeverSkippedByThePeriodicInterval() {
        // The reported bug: an edit 15 minutes ago, a routine check a minute
        // ago, and the delayed backup used to report success without running.
        assertTrue(backupWorkShouldRun(SyncScheduler.REASON_EDIT, "pending", justChecked, now))
        assertTrue(backupWorkShouldRun(SyncScheduler.REASON_EDIT, "verified", justChecked, now))
        assertTrue(backupWorkShouldRun(SyncScheduler.REASON_EDIT, "unknown", now, now))
    }

    @Test fun periodicAndCatchUpRunForPendingChangesOrWhenDue() {
        for (reason in listOf(SyncScheduler.REASON_PERIODIC, SyncScheduler.REASON_CATCH_UP, null)) {
            assertTrue(backupWorkShouldRun(reason, "pending", justChecked, now))
            assertFalse(backupWorkShouldRun(reason, "verified", justChecked, now))
            assertTrue(backupWorkShouldRun(reason, "verified", now - 10_800_000L, now))
            assertTrue(backupWorkShouldRun(reason, "verified", 0L, now))
            assertTrue(backupWorkShouldRun(reason, "verified", now + 1, now))
        }
    }

    @Test fun backupUrlEncodesAccountAndSlotAsData() {
        assertEquals(
            "https://dailyledger-ai.sadique6571.workers.dev/backup?user=alice&slot=latest",
            CfBackup.backupUrl("alice", "latest"),
        )
        assertEquals(
            "https://dailyledger-ai.sadique6571.workers.dev/backup?user=alice",
            CfBackup.backupUrl("alice"),
        )
        val hostile = CfBackup.backupUrl("a&slot=prev1#x y+z", "prev1&user=bob")
        assertTrue(hostile.contains("user=a%26slot%3Dprev1%23x%20y%2Bz"))
        assertTrue(hostile.endsWith("&slot=prev1%26user%3Dbob"))
        assertEquals(1, hostile.count { it == '&' })
    }
}
