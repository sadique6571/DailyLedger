package com.sadique.dailyledger.data

import org.junit.Assert.*
import org.junit.Test

class LedgerTotalsTest {
    private fun tx(type: String, amount: Long, category: String, date: String = "2026-10-06") =
        TransactionEntity("t", "owner", type, amount, category, "", date, 1, 1)
    private fun committee(shares: Int = 2) = CommitteeEntity("c", "owner", "Office", 500000, 12, "2026-10", null, false, true, "", 1, shares)
    private fun receipt(id: String, amount: Long, owner: String = "owner", committee: String = "c") =
        CommitteeReceiptEntity(id, owner, committee, amount, "2026-10-06", "", 1)

    @Test fun salarySubtractsOnlyCurrentMonthExpenses() {
        val summary = monthlySalarySummary(listOf(
            tx("INCOME", 10000000, "Salary"), tx("EXPENSE", 2500000, "Rent"),
            tx("EXPENSE", 500000, "Food"), tx("INCOME", 3000000, "Gift"),
            tx("INCOME", 10000000, "Salary", "2026-09-30"),
            tx("EXPENSE", 800000, "Food", "2026-11-01")
        ), "2026-10")
        assertEquals(10000000L, summary.salary)
        assertEquals(3000000L, summary.expenses)
        assertEquals(10000000L, summary.remaining)
        assertEquals(3000000L, summary.otherIncome)
    }
    @Test fun udharPaymentsDeductFromCalendarBalanceWithoutDuplicatingExpenses() {
        val current = CreditPaymentEntity("p1", "owner", "credit", 2500, "2026-10-06", "", 105, "Cash")
        val old = current.copy(id = "p0", amountMinor = 900, date = "2026-09-30", createdAt = 90)
        val summary = monthlySalarySummary(
            listOf(tx("INCOME", 10000, "Salary"), tx("EXPENSE", 2000, "Food")),
            "2026-10", creditPayments = listOf(current, old)
        )
        assertEquals(2000L, summary.expenses)
        assertEquals(2500L, summary.udharPayments)
        assertEquals(4500L, summary.totalOutflow)
        assertEquals(5500L, summary.remaining)
    }

    @Test fun udharPaymentsOnlyChargeTheCycleWhenRecordedInThatCycle() {
        val cycle = LedgerCycleEntity("owner", 100, 10000)
        val old = CreditPaymentEntity("old", "owner", "credit", 3000, "2026-10-05", "", 99, "Cash")
        val current = old.copy(id = "current", amountMinor = 1200, createdAt = 125)
        val future = old.copy(id = "future", amountMinor = 700, createdAt = 200)
        val summary = ledgerCycleSummary(
            emptyList(), emptyList(), emptyList(), cycle, now = 150,
            creditPayments = listOf(old, current, future)
        )
        assertEquals(1200L, summary.udharPayments)
        assertEquals(8800L, summary.remaining)
        assertEquals(10000L, ledgerCycleSummary(
            emptyList(), emptyList(), emptyList(), cycle, now = 150,
            creditPayments = listOf(old, future)
        ).remaining)
    }

    @Test fun salaryLabelsAreRecognizedWithoutTreatingAllIncomeAsSalary() {
        assertTrue(tx("INCOME", 1, " salary ").isSalary())
        assertTrue(tx("INCOME", 1, "Monthly salary").isSalary())
        assertTrue(tx("INCOME", 1, "تنخواہ").isSalary())
        assertFalse(tx("INCOME", 1, "Other").isSalary())
        assertFalse(tx("EXPENSE", 1, "Salary").isSalary())
    }
    @Test fun overspendingRemainsNegative() {
        val summary = monthlySalarySummary(listOf(tx("INCOME", 10000, "Salary"), tx("EXPENSE", 12500, "Food")), "2026-10")
        assertEquals(-2500L, summary.remaining)
        assertEquals(0L, monthlySalarySummary(emptyList(), "2026-10").remaining)
    }
    @Test fun currentMonthKametiAndSavingsAreDeductedFromAvailableSalary() {
        val contribution = CommitteePaymentEntity("cp", "owner", "c", 1, "2026-10", 1500, 1)
        val previousContribution = contribution.copy(id = "cp-old", month = "2026-09")
        val saving = SavingEntity("s", "owner", "DIRECT", 500, "2026-10-06", "", 1)
        val previousSaving = saving.copy(id = "s-old", date = "2026-09-30")
        val summary = monthlySalarySummary(
            listOf(tx("INCOME", 10000, "Salary"), tx("EXPENSE", 2500, "Food")),
            "2026-10",
            listOf(contribution, previousContribution),
            listOf(saving, previousSaving),
        )
        assertEquals(1500L, summary.committeeContributions)
        assertEquals(500L, summary.savingsContributions)
        assertEquals(4500L, summary.totalOutflow)
        assertEquals(5500L, summary.remaining)
    }
    @Test fun manualSalaryCycleKeepsOpeningBalanceAndOnlyCountsNewEntries() {
        val start = java.time.LocalDate.parse("2026-10-01").atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val cycle = LedgerCycleEntity("owner", start + 100, 700)
        val transactions = listOf(
            tx("INCOME", 9000, "Salary").copy(createdAt = start + 99),
            tx("INCOME", 10000, "Salary").copy(createdAt = start + 100),
            tx("INCOME", 2000, "Bonus").copy(createdAt = start + 120),
            tx("EXPENSE", 3000, "Food").copy(createdAt = start + 130),
        )
        val payments = listOf(
            CommitteePaymentEntity("old", "owner", "c", 1, "2026-10", 400, start + 99),
            CommitteePaymentEntity("new", "owner", "c", 2, "2026-10", 500, start + 135),
        )
        val savings = listOf(
            SavingEntity("old", "owner", "DIRECT", 200, "2026-10-01", "", start + 99),
            SavingEntity("new", "owner", "DIRECT", 600, "2026-10-02", "", start + 140),
        )
        val summary = ledgerCycleSummary(transactions, payments, savings, cycle, now = start + 150)
        assertEquals(10000L, summary.salary)
        assertEquals(2000L, summary.otherIncome)
        assertEquals(3000L, summary.expenses)
        assertEquals(500L, summary.committeeContributions)
        assertEquals(600L, summary.savingsContributions)
        assertEquals(8600L, summary.remaining)
    }
    @Test fun oldInstallmentRecordedTodayDoesNotReduceThisCycleButStillCountsAsPaid() {
        val zone = java.time.ZoneId.systemDefault()
        fun time(day: String) = java.time.LocalDate.parse(day).atStartOfDay(zone).toInstant().toEpochMilli()
        val cycle = LedgerCycleEntity("owner", time("2026-10-01"), 10000)
        val historical = CommitteePaymentEntity("old", "owner", "c", 1, "2026-09", 1000, time("2026-10-14"))
        val current = historical.copy(id = "new", month = "2026-10", installmentNumber = 2)
        val payments = listOf(historical, current)
        assertEquals(2, payments.size)
        assertEquals(2000L, payments.sumOf { it.amountMinor })
        assertFalse(historical.chargesSalaryBalance(zone))
        assertEquals(9000L, ledgerCycleSummary(emptyList(), payments, emptyList(), cycle, time("2026-10-15")).remaining)
        // Crossing a calendar month cannot return a previously charged installment to the balance.
        assertEquals(9000L, ledgerCycleSummary(emptyList(), payments, emptyList(), cycle, time("2026-11-02")).remaining)
        assertEquals(10000L, ledgerCycleSummary(emptyList(), listOf(historical), emptyList(), cycle, time("2026-10-15")).remaining)
    }
    @Test fun twoKametisReceiveOneAtATime() {
        val c = committee()
        assertEquals(1000000L, c.monthlyContribution())
        assertEquals(12000000L, c.expectedPayout())
        val first = receipt("first", 6000000)
        val partial = committeeBalance(c, listOf(first))
        assertEquals("Partially received", partial.status)
        assertEquals(6000000L, partial.remaining)
        assertFalse(partial.complete)
        val full = committeeBalance(c, listOf(first, receipt("second", 6000000)))
        assertEquals("Fully received", full.status)
        assertEquals(0L, full.remaining)
        assertTrue(full.complete)
    }
    @Test fun arbitraryPartialAmountsAreSummedAndOtherAccountsIgnored() {
        val b = committeeBalance(committee(), listOf(receipt("1", 100000), receipt("2", 500000), receipt("3", 900000, owner = "other"), receipt("4", 900000, committee = "different")))
        assertEquals(600000L, b.received)
        assertEquals(11400000L, b.remaining)
    }
    @Test fun originalSingleKametiKeepsExpectedPayout() {
        val c = committee(1)
        assertEquals(6000000L, c.expectedPayout())
        assertEquals("Not received", committeeBalance(c, emptyList()).status)
    }
    private fun localTime(day: String) =
        java.time.LocalDate.parse(day).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** Every cash term at once: salary, other income, a refunded expense, udhar
     * payment, kameti, savings, new lending and repayments on two loans. */
    private fun cycleArchiveFixture(): Triple<LedgerArchiveEntity, List<LoanEntity>, List<LoanPaymentEntity>> {
        val start = localTime("2026-10-01"); val now = localTime("2026-10-31")
        fun at(day: String) = localTime(day) + 3_600_000
        val loans = listOf(
            LoanEntity("lent", "owner", "LENT", "Ali", 15000, null, "", at("2026-10-05")),
            LoanEntity("older", "owner", "LENT", "Bilal", 9000, null, "", at("2026-08-05")),
            LoanEntity("borrowed", "owner", "BORROWED", "Chacha", 99999, null, "", at("2026-10-06")),
        )
        val payments = listOf(
            LoanPaymentEntity("p1", "owner", "lent", 5000, "2026-10-20", "", at("2026-10-20")),
            LoanPaymentEntity("p2", "owner", "older", 2000, "2026-10-21", "", at("2026-10-21")),
            LoanPaymentEntity("p3", "owner", "borrowed", 4000, "2026-10-22", "", at("2026-10-22")),
        )
        val summary = ledgerCycleSummary(
            listOf(
                tx("INCOME", 100000, "Salary").copy(id = "salary", createdAt = at("2026-10-01")),
                tx("INCOME", 5000, "Bonus").copy(id = "bonus", createdAt = at("2026-10-02")),
                tx("EXPENSE", 20000, "Food").copy(id = "food", createdAt = at("2026-10-03")),
                tx("EXPENSE", 3000, "Food").copy(id = "refund", createdAt = at("2026-10-04"), refundOf = "food"),
            ),
            listOf(CommitteePaymentEntity("cp", "owner", "c", 1, "2026-10", 4000, at("2026-10-10"))),
            listOf(SavingEntity("s", "owner", "DIRECT", 6000, "2026-10-11", "", at("2026-10-11"))),
            LedgerCycleEntity("owner", start, 1000), now,
            creditPayments = listOf(CreditPaymentEntity("udhar", "owner", "credit", 2500, "2026-10-12", "", at("2026-10-12"), "Cash")),
            loans = loans, loanPayments = payments,
        )
        assertEquals(8000L, summary.lentNet) // 15000 given − 5000 − 2000 returned; borrowed stays separate
        assertEquals(68500L, summary.remaining)
        return Triple(summary.toArchive("owner:archive:cycle:$start", "owner", "cycle:$start",
            "Salary cycle", start, now, now), loans, payments)
    }

    @Test fun appGeneratedCycleArchiveStoresEveryTermOfItsClosingBalance() {
        val (archive, loans, payments) = cycleArchiveFixture()
        assertEquals(19500L, archive.expensesMinor) // 20000 − 3000 refund + 2500 udhar payment
        assertEquals(8000L, archive.lentNetMinor)
        assertEquals(archive.closingBalanceMinor, archive.canonicalClosingMinor())
        // A current backup validates as stored, even if entries change afterwards.
        assertEquals(archive, reconciledArchive(archive, 12, emptyList(), emptyList()))
        assertEquals(archive, reconciledArchive(archive, 12, loans, payments))
    }

    @Test fun legacyArchiveMissingNetLentIsRepairedOnlyWhenLoanEntriesProveIt() {
        val (archive, loans, payments) = cycleArchiveFixture()
        val legacy = archive.copy(lentNetMinor = 0) // exactly what version 11 wrote
        assertNotEquals(legacy.closingBalanceMinor, legacy.canonicalClosingMinor())
        assertEquals(archive, reconciledArchive(legacy, 11, loans, payments))
        // The same row re-exported by a newer app before any restore also heals.
        assertEquals(archive, reconciledArchive(legacy, 12, loans, payments))
        // Another account's loans never explain this archive.
        assertNull(reconciledArchive(legacy, 11, loans.map { it.copy(ownerId = "other") },
            payments.map { it.copy(ownerId = "other") }))
        // Backups from before net money lent entered the balance get no repair.
        assertNull(reconciledArchive(legacy, 10, loans, payments))
    }

    @Test fun unexplainedArchiveTotalsAreRejectedInsteadOfBalancedByGuesswork() {
        val (archive, loans, payments) = cycleArchiveFixture()
        val legacy = archive.copy(lentNetMinor = 0)
        assertNull(reconciledArchive(legacy.copy(closingBalanceMinor = legacy.closingBalanceMinor + 1), 11, loans, payments))
        assertNull(reconciledArchive(legacy.copy(salaryMinor = legacy.salaryMinor + 100), 11, loans, payments))
        // Loan deleted after archiving: the entries no longer prove the missing term.
        assertNull(reconciledArchive(legacy, 11, emptyList(), emptyList()))
        // A key that is not an app-generated window is ambiguous.
        assertNull(reconciledArchive(legacy.copy(archiveKey = "manual"), 11, loans, payments))
    }

    @Test fun calendarArchiveWithRepaymentsExceedingLendingKeepsItsNegativeTerm() {
        fun at(day: String) = localTime(day) + 3_600_000
        val loans = listOf(LoanEntity("older", "owner", "LENT", "Ali", 20000, null, "", at("2026-08-05")))
        val payments = listOf(
            LoanPaymentEntity("p1", "owner", "older", 7000, "2026-10-09", "", at("2026-10-09")),
            LoanPaymentEntity("p2", "owner", "older", 1000, "2026-11-09", "", at("2026-11-09")),
        )
        val summary = monthlySalarySummary(
            listOf(tx("INCOME", 50000, "Salary"), tx("EXPENSE", 10000, "Food")),
            "2026-10", loans = loans, loanPayments = payments,
        )
        assertEquals(-7000L, summary.lentNet)
        assertEquals(47000L, summary.remaining) // returned cash raises the balance again
        val archive = summary.toArchive("owner:archive:calendar:2026-10", "owner", "calendar:2026-10",
            "2026-10", localTime("2026-10-01"), localTime("2026-11-01"), localTime("2026-11-02"))
        assertEquals(archive.closingBalanceMinor, archive.canonicalClosingMinor())
        assertEquals(archive, reconciledArchive(archive.copy(lentNetMinor = 0), 11, loans, payments))
    }

    @Test fun archivesFromBeforeOtherIncomeEnteredTheBalanceStillRestore() {
        val (archive, loans, payments) = cycleArchiveFixture()
        val old = archive.copy(lentNetMinor = 0,
            closingBalanceMinor = archive.canonicalClosingMinor(includeOtherIncome = false, lentNet = 0))
        assertEquals(old, reconciledArchive(old, 11, loans, payments))
        assertEquals(old, reconciledArchive(old, 5, loans, payments))
    }

    @Test(expected = ArithmeticException::class) fun payoutOverflowIsRejected() {
        committee().copy(monthlyAmountMinor = Long.MAX_VALUE).expectedPayout()
    }
}
