package com.sadique.dailyledger.data

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** Late historical installments update the kameti ledger, not today's cash balance.
 * Keep the original charge inside its salary cycle even if the calendar month changes.
 */
fun CommitteePaymentEntity.chargesSalaryBalance(zone: ZoneId = ZoneId.systemDefault()): Boolean =
    runCatching { YearMonth.from(Instant.ofEpochMilli(paidAt).atZone(zone)).toString() == month }.getOrDefault(false)

data class SalarySummary(
    val salary: Long,
    val expenses: Long,
    val otherIncome: Long,
    val committeeContributions: Long = 0,
    val savingsContributions: Long = 0,
    val openingBalanceMinor: Long = 0,
    val udharPayments: Long = 0L,
    /** Net cash out on LENT (udhar given) loans: principal given minus repayments
     * received in the same window. Negative when repayments on older loans exceed
     * new lending — money came back, so the balance rises again. */
    val lentNet: Long = 0L,
) {
    val remaining: Long get() = openingBalanceMinor + salary + otherIncome - expenses - committeeContributions - savingsContributions - udharPayments - lentNet
    val totalOutflow: Long get() = expenses + committeeContributions + savingsContributions + udharPayments + lentNet
}

/** Net udhar-given cash flow inside [inWindow]: LENT principal created in the window
 * minus repayments received in the window (on any LENT loan, including older ones —
 * a repayment in this window returns cash that an earlier window already deducted). */
private fun lentNetMinor(
    loans: List<LoanEntity>,
    payments: List<LoanPaymentEntity>,
    inWindow: (Long) -> Boolean,
): Long {
    val lentIds = loans.filter { it.direction == "LENT" }.map { it.id }.toSet()
    val given = loans.filter { it.direction == "LENT" && inWindow(it.createdAt) }.sumOf { it.principalMinor }
    val returned = payments.filter { it.loanId in lentIds && inWindow(it.createdAt) }.sumOf { it.amountMinor }
    return given - returned
}

fun ledgerCycleSummary(
    transactions: List<TransactionEntity>,
    committeePayments: List<CommitteePaymentEntity>,
    savings: List<SavingEntity>,
    cycle: LedgerCycleEntity,
    now: Long = System.currentTimeMillis(),
    creditPayments: List<CreditPaymentEntity> = emptyList(),
    loans: List<LoanEntity> = emptyList(),
    loanPayments: List<LoanPaymentEntity> = emptyList(),
): SalarySummary {
    val currentTransactions = transactions.filter { it.createdAt in cycle.startAt..now }
    return SalarySummary(
        salary = currentTransactions.filter { it.isSalary() }.sumOf { it.amountMinor },
        expenses = currentTransactions.filter { it.type == "EXPENSE" }.sumOf { it.expenseEffect() },
        otherIncome = currentTransactions.filter { it.type == "INCOME" && !it.isSalary() }.sumOf { it.amountMinor },
        committeeContributions = committeePayments.filter {
            it.paidAt in cycle.startAt..now && it.chargesSalaryBalance()
        }.sumOf { it.amountMinor },
        savingsContributions = savings.filter { it.createdAt in cycle.startAt..now }.sumOf { it.amountMinor },
        openingBalanceMinor = cycle.openingBalanceMinor,
        udharPayments = creditPayments.filter { it.createdAt in cycle.startAt..now }.sumOf { it.amountMinor },
        lentNet = lentNetMinor(loans, loanPayments) { it in cycle.startAt..now },
    )
}

fun TransactionEntity.isSalary(): Boolean = type == "INCOME" &&
    (category.trim().equals("Salary", ignoreCase = true) ||
        category.trim().equals("Monthly salary", ignoreCase = true) || category.trim() == "تنخواہ")

fun monthlySalarySummary(
    transactions: List<TransactionEntity>,
    month: String,
    committeePayments: List<CommitteePaymentEntity> = emptyList(),
    savings: List<SavingEntity> = emptyList(),
    creditPayments: List<CreditPaymentEntity> = emptyList(),
    loans: List<LoanEntity> = emptyList(),
    loanPayments: List<LoanPaymentEntity> = emptyList(),
): SalarySummary {
    val current = transactions.filter { it.date.startsWith("$month-") }
    val inMonth: (Long) -> Boolean = { createdAt -> createdInMonth(createdAt, month) }
    return SalarySummary(
        salary = current.filter { it.isSalary() }.sumOf { it.amountMinor },
        expenses = current.filter { it.type == "EXPENSE" }.sumOf { it.expenseEffect() },
        otherIncome = current.filter { it.type == "INCOME" && !it.isSalary() }.sumOf { it.amountMinor },
        committeeContributions = committeePayments.filter { it.month == month }.sumOf { it.amountMinor },
        savingsContributions = savings.filter { it.date.startsWith("$month-") }.sumOf { it.amountMinor },
        udharPayments = creditPayments.filter { it.date.startsWith("$month-") }.sumOf { it.amountMinor },
        lentNet = lentNetMinor(loans, loanPayments, inMonth),
    )
}

/** LoanEntity carries no date string, only createdAt millis — mirror
 * chargesSalaryBalance and derive the month from createdAt. */
private fun createdInMonth(createdAt: Long, month: String): Boolean =
    runCatching { YearMonth.from(Instant.ofEpochMilli(createdAt).atZone(ZoneId.systemDefault())).toString() == month }.getOrDefault(false)

/** The one closing-balance identity every archive must satisfy, in paisa:
 * opening + salary + other income − expenses (udhar payments included) − kameti
 * − savings − net money lent. [includeOtherIncome] is false only for backups and
 * archives written before other income entered the balance. */
fun LedgerArchiveEntity.canonicalClosingMinor(
    includeOtherIncome: Boolean = true,
    lentNet: Long = lentNetMinor,
): Long = Math.subtractExact(
    Math.addExact(Math.addExact(openingBalanceMinor, salaryMinor), if (includeOtherIncome) otherIncomeMinor else 0L),
    Math.addExact(Math.addExact(expensesMinor, Math.addExact(committeeMinor, savingsMinor)), lentNet),
)

/** Builds an archive row from a summary so no term of [SalarySummary.remaining]
 * can be dropped on the way to storage. Udhar payments stay inside expenses, as
 * they always have; net money lent keeps its own signed column. */
fun SalarySummary.toArchive(
    id: String, ownerId: String, archiveKey: String, label: String,
    startAt: Long, endAt: Long, archivedAt: Long,
): LedgerArchiveEntity = LedgerArchiveEntity(
    id = id, ownerId = ownerId, archiveKey = archiveKey, label = label,
    startAt = startAt, endAt = endAt, salaryMinor = salary,
    otherIncomeMinor = otherIncome, expensesMinor = Math.addExact(expenses, udharPayments),
    committeeMinor = committeeContributions, savingsMinor = savingsContributions,
    openingBalanceMinor = openingBalanceMinor, closingBalanceMinor = remaining,
    archivedAt = archivedAt, lentNetMinor = lentNet,
).also { check(it.closingBalanceMinor == it.canonicalClosingMinor()) { "Archive totals do not add up." } }

/** Net money lent inside the window an archive was generated from, recomputed from
 * loan entries with exactly the selection archive creation used: a salary cycle
 * counts createdAt in startAt..endAt, a calendar month counts the createdAt month.
 * Null when the archive key does not identify one of those app-generated windows. */
private fun LedgerArchiveEntity.entryLentNetMinor(loans: List<LoanEntity>, payments: List<LoanPaymentEntity>): Long? {
    val own = loans.filter { it.ownerId == ownerId }
    val ownPayments = payments.filter { it.ownerId == ownerId }
    return when {
        archiveKey == "cycle:$startAt" -> lentNetMinor(own, ownPayments) { it in startAt..endAt }
        archiveKey.startsWith("calendar:") -> archiveKey.removePrefix("calendar:")
            .takeIf { runCatching { YearMonth.parse(it) }.isSuccess }
            ?.let { month -> lentNetMinor(own, ownPayments) { createdInMonth(it, month) } }
        else -> null
    }
}

/** Validates a restored archive, repairing only the one known app-generated gap.
 *
 * Backups from version 11 on can hold archives whose closing balance already
 * subtracts net money lent (lentNet entered [SalarySummary.remaining] then) while
 * the row itself stored no such term, so the totals looked inconsistent and the
 * whole restore was rejected. When the loan entries in the same backup recompute
 * a net-lent amount that makes the identity hold exactly, that amount is the
 * missing term and the archive is restored with it filled in. Anything else —
 * a closing balance no entry selection explains, such as a corrupted field or a
 * loan deleted after archiving — returns null so the caller rejects the backup
 * instead of inventing a balancing figure. */
fun reconciledArchive(
    archive: LedgerArchiveEntity,
    backupVersion: Int,
    loans: List<LoanEntity>,
    loanPayments: List<LoanPaymentEntity>,
): LedgerArchiveEntity? {
    val includeOtherIncome = backupVersion >= 6
    if (archive.closingBalanceMinor == archive.canonicalClosingMinor(includeOtherIncome)) return archive
    // Archives written before other income entered the balance (also before
    // net money lent did), carried forward into newer backups.
    if (includeOtherIncome && archive.lentNetMinor == 0L &&
        archive.closingBalanceMinor == archive.canonicalClosingMinor(includeOtherIncome = false, lentNet = 0L)) return archive
    if (backupVersion < 11) return null
    val lent = archive.entryLentNetMinor(loans, loanPayments) ?: return null
    return archive.copy(lentNetMinor = lent)
        .takeIf { it.closingBalanceMinor == it.canonicalClosingMinor(includeOtherIncome) }
}

fun CommitteeEntity.monthlyContribution(): Long =
    Math.addExact(
        Math.multiplyExact(monthlyAmountMinor, (sharesHalfUnits / 2).toLong()),
        if (sharesHalfUnits % 2 == 1) monthlyAmountMinor / 2L else 0L,
    )
fun CommitteeEntity.expectedPayout(): Long = Math.multiplyExact(monthlyContribution(), totalInstallments.toLong())

data class CommitteeBalance(val expected: Long, val received: Long) {
    val remaining: Long get() = (expected - received).coerceAtLeast(0L)
    val complete: Boolean get() = expected > 0L && received >= expected
    val status: String get() = when { complete -> "Fully received"; received > 0L -> "Partially received"; else -> "Not received" }
}

fun committeeBalance(committee: CommitteeEntity, receipts: List<CommitteeReceiptEntity>): CommitteeBalance =
    CommitteeBalance(committee.expectedPayout(), receipts.filter { it.committeeId == committee.id && it.ownerId == committee.ownerId }.fold(0L) { total, receipt -> Math.addExact(total, receipt.amountMinor) })
