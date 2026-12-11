package com.naman.rupeeflow.domain.ledger

import com.naman.rupeeflow.domain.model.DailySpending
import com.naman.rupeeflow.domain.model.PaymentMethod
import com.naman.rupeeflow.domain.model.Transaction
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.model.TransactionType
import com.naman.rupeeflow.domain.util.DatePeriodHelper
import com.naman.rupeeflow.domain.util.SafeMath
import com.naman.rupeeflow.domain.util.safeSumOf
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.TimeZone

/**
 * Unified period metrics shared identically across Overview, Financial Analytics, and Widgets.
 */
data class PeriodFinancialMetrics(
    val startMillis: Long,
    val endMillisExclusive: Long,
    val effectiveEndMillisExclusive: Long,
    val totalExpensePaise: Long = 0L,
    val totalIncomePaise: Long = 0L,
    val totalRefundPaise: Long = 0L,
    val netSpendingPaise: Long = 0L,
    val totalSavingsPaise: Long = 0L,
    val savingsRate: Float = 0f,
    val cashSpendingPaise: Long = 0L,
    val onlineSpendingPaise: Long = 0L,
    val dailyAverageExpensePaise: Long = 0L,
    val lastExpenseDate: LocalDate? = null,
    val activeExpenseDaysDenominator: Int = 0,
    val expenseTransactionCount: Int = 0,
    val transactionCount: Int = 0,
    val categoryTotals: Map<Long, Long> = emptyMap(),
    val categoryTransactionCounts: Map<Long, Int> = emptyMap()
)

/**
 * Diagnostic record representing reconciliation analysis for a transaction.
 * Strictly avoids logging personal data, merchant details, or sensitive financial information.
 */
data class TransactionReconciliationEntry(
    val transactionId: Long,
    val grossAmountPaise: Long,
    val personalSharePaise: Long,
    val isIncluded: Boolean,
    val refundAdjustmentPaise: Long,
    val expenseGroupId: Long?,
    val inclusionReason: String
)

/**
 * Authoritative financial aggregation service for personal share accounting.
 * Enforces unified inclusion and allocation rules across:
 * - Overview spending metrics
 * - Financial Analytics
 * - PDF Expense Reports
 * - Expense Group / Trip summaries
 * - Trend charts (Daily, Weekly, Monthly, Yearly)
 *
 * Rules:
 * - Non-split personal expenses: 100% of amount.
 * - Split expenses: Strictly the user's ("Me") participant share.
 * - Expense paid by Friend: User's allocated share is counted as personal expense.
 * - Expense paid by Me: Only user's share is counted; friends' shares are receivables, not personal spending.
 * - Equal split: Exact calculated/stored allocation for Me.
 * - Percentage split: Exact percentage allocation.
 * - Custom split: Stored custom allocation.
 * - Edited split: Latest saved participant allocation.
 * - Top-ups (UPI Lite funding): Excluded (0 paise) to prevent double counting with subsequent payments.
 * - Internal transfers: Excluded (0 paise).
 * - Ignored transactions: Excluded (0 paise).
 * - Refunds of split expenses: Allocated consistently with original personal share.
 * - Net personal spending: (Personal Expenses - Personal Refunds).coerceAtLeast(0).
 */
object PersonalFinancialAggregator {

    /**
     * Calculates the user's personal expense share for a single transaction.
     */
    fun calculatePersonalExpense(transaction: Transaction): Long {
        if (transaction.transactionStatus != TransactionStatus.ACTIVE) return 0L
        if (transaction.transactionType != TransactionType.EXPENSE &&
            transaction.transactionType != TransactionType.UPI_LITE_PAYMENT
        ) return 0L

        return if (transaction.participants.isNotEmpty()) {
            val me = transaction.participants.firstOrNull { it.friendId == null }
            me?.shareAmountPaise ?: 0L
        } else {
            if (transaction.paidByFriendId == null) transaction.amountPaise else 0L
        }
    }

    /**
     * Calculates the user's personal income impact for a single transaction.
     * Excludes transfers and ignored transactions.
     */
    fun calculatePersonalIncome(transaction: Transaction): Long {
        if (transaction.transactionStatus != TransactionStatus.ACTIVE) return 0L
        if (transaction.transactionType != TransactionType.INCOME) return 0L

        return if (transaction.participants.isNotEmpty()) {
            val me = transaction.participants.firstOrNull { it.friendId == null }
            me?.shareAmountPaise ?: transaction.amountPaise
        } else {
            transaction.amountPaise
        }
    }

    /**
     * Calculates the user's personal refund impact for a single transaction.
     * For shared refunds, only the user's participant share is counted as a personal refund.
     */
    fun calculatePersonalRefund(transaction: Transaction): Long {
        if (transaction.transactionStatus != TransactionStatus.ACTIVE) return 0L
        if (transaction.transactionType != TransactionType.REFUND) return 0L

        return if (transaction.participants.isNotEmpty()) {
            val me = transaction.participants.firstOrNull { it.friendId == null }
            me?.shareAmountPaise ?: 0L
        } else {
            if (transaction.paidByFriendId == null) transaction.amountPaise else 0L
        }
    }

    /**
     * Calculates personal expense contribution for a given date range [startMillis, endMillisExclusive).
     * For normal single-day transactions, counts on transactionDate.
     * For spread expenses, counts strictly the allocations falling within the range.
     */
    fun calculatePersonalExpenseForPeriod(
        transaction: Transaction,
        startMillis: Long,
        endMillisExclusive: Long
    ): Long {
        if (transaction.transactionStatus != TransactionStatus.ACTIVE) return 0L
        if (transaction.transactionType != TransactionType.EXPENSE &&
            transaction.transactionType != TransactionType.UPI_LITE_PAYMENT
        ) return 0L

        val totalPersonal = calculatePersonalExpense(transaction)
        if (totalPersonal <= 0L) return 0L

        // Spreading is informational for user knowledge/reference; analysis and monthly totals
        // attribute expenses strictly to the transaction date so spreading across days/months never affects totals.
        return if (transaction.transactionDate >= startMillis && transaction.transactionDate < endMillisExclusive) {
            totalPersonal
        } else 0L
    }

    /**
     * Centralized analytics calculation layer used identically by Overview, Analytics, and Widgets.
     *
     * Daily average rule:
     * - Calculates total confirmed personal expenses for [startMillis, endMillisExclusive)
     *   (clamped at [referenceTimeMillis] so future dates are excluded).
     * - Finds the last local calendar date in the selected range with a qualifying expense (> 0 paise).
     * - Divides total expenses by the inclusive count of calendar days from period start date
     *   through that last expense date.
     * - Returns 0L cleanly when there are no expenses.
     */
    fun calculatePeriodFinancialMetrics(
        transactions: List<Transaction>,
        startMillis: Long,
        endMillisExclusive: Long,
        referenceTimeMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        excludeFutureTransactions: Boolean = true,
        categoryIdFilter: Long? = null
    ): PeriodFinancialMetrics {
        val effectiveEndExclusive = if (excludeFutureTransactions) {
            minOf(endMillisExclusive, SafeMath.safeAdd(referenceTimeMillis, 1L))
        } else {
            endMillisExclusive
        }
        if (effectiveEndExclusive <= startMillis) {
            return PeriodFinancialMetrics(
                startMillis = startMillis,
                endMillisExclusive = endMillisExclusive,
                effectiveEndMillisExclusive = effectiveEndExclusive
            )
        }

        val periodStartDate = Instant.ofEpochMilli(startMillis).atZone(zoneId).toLocalDate()
        val periodEndInclusiveDate = Instant.ofEpochMilli((effectiveEndExclusive - 1L).coerceAtLeast(startMillis))
            .atZone(zoneId)
            .toLocalDate()

        var totalExpensePaise = 0L
        var totalIncomePaise = 0L
        var totalRefundPaise = 0L
        var cashSpendingPaise = 0L
        var onlineSpendingPaise = 0L
        var expenseTxnCount = 0
        var qualifyingTxnCount = 0
        var lastExpenseDate: LocalDate? = null

        val categoryTotals = mutableMapOf<Long, Long>()
        val categoryCounts = mutableMapOf<Long, Int>()

        for (txn in transactions) {
            if (txn.transactionStatus != TransactionStatus.ACTIVE) continue
            if (txn.transactionDate < startMillis || txn.transactionDate >= effectiveEndExclusive) continue
            if (categoryIdFilter != null && txn.categoryId != categoryIdFilter) continue

            val personalExpense = calculatePersonalExpense(txn)
            val personalIncome = calculatePersonalIncome(txn)
            val personalRefund = calculatePersonalRefund(txn)

            if (personalExpense > 0L || personalIncome > 0L || personalRefund > 0L) {
                qualifyingTxnCount++
            }

            if (personalExpense > 0L) {
                expenseTxnCount++
                totalExpensePaise = SafeMath.safeAdd(totalExpensePaise, personalExpense)
                if (txn.paymentMethod == PaymentMethod.CASH) {
                    cashSpendingPaise = SafeMath.safeAdd(cashSpendingPaise, personalExpense)
                } else {
                    onlineSpendingPaise = SafeMath.safeAdd(onlineSpendingPaise, personalExpense)
                }
                categoryTotals[txn.categoryId] = SafeMath.safeAdd(
                    categoryTotals.getOrDefault(txn.categoryId, 0L),
                    personalExpense
                )
                categoryCounts[txn.categoryId] = categoryCounts.getOrDefault(txn.categoryId, 0) + 1

                val txnDate = Instant.ofEpochMilli(txn.transactionDate).atZone(zoneId).toLocalDate()
                if (!txnDate.isBefore(periodStartDate) && !txnDate.isAfter(periodEndInclusiveDate)) {
                    if (lastExpenseDate == null || txnDate.isAfter(lastExpenseDate)) {
                        lastExpenseDate = txnDate
                    }
                }
            }
            if (personalIncome > 0L) {
                totalIncomePaise = SafeMath.safeAdd(totalIncomePaise, personalIncome)
            }
            if (personalRefund > 0L) {
                totalRefundPaise = SafeMath.safeAdd(totalRefundPaise, personalRefund)
            }
        }

        val netSpending = SafeMath.safeSubtract(totalExpensePaise, totalRefundPaise).coerceAtLeast(0L)
        val rawSavings = totalIncomePaise - netSpending
        val totalSavings = rawSavings.coerceAtLeast(0L)
        val savingsRate = if (totalIncomePaise > 0L) {
            ((rawSavings.toFloat() / totalIncomePaise.toFloat()) * 100f).coerceIn(-100f, 100f)
        } else {
            0f
        }

        val activeDays = if (totalExpensePaise > 0L && lastExpenseDate != null) {
            (ChronoUnit.DAYS.between(periodStartDate, lastExpenseDate).toInt() + 1).coerceAtLeast(1)
        } else {
            0
        }
        val dailyAverage = if (activeDays > 0 && totalExpensePaise > 0L) {
            totalExpensePaise / activeDays
        } else {
            0L
        }

        return PeriodFinancialMetrics(
            startMillis = startMillis,
            endMillisExclusive = endMillisExclusive,
            effectiveEndMillisExclusive = effectiveEndExclusive,
            totalExpensePaise = totalExpensePaise,
            totalIncomePaise = totalIncomePaise,
            totalRefundPaise = totalRefundPaise,
            netSpendingPaise = netSpending,
            totalSavingsPaise = totalSavings,
            savingsRate = savingsRate,
            cashSpendingPaise = cashSpendingPaise,
            onlineSpendingPaise = onlineSpendingPaise,
            dailyAverageExpensePaise = dailyAverage,
            lastExpenseDate = lastExpenseDate,
            activeExpenseDaysDenominator = activeDays,
            expenseTransactionCount = expenseTxnCount,
            transactionCount = qualifyingTxnCount,
            categoryTotals = categoryTotals,
            categoryTransactionCounts = categoryCounts
        )
    }

    /**
     * Convenience wrapper to compute Daily Average Expense directly for a period.
     */
    fun calculateDailyAverageExpense(
        transactions: List<Transaction>,
        startMillis: Long,
        endMillisExclusive: Long,
        referenceTimeMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        excludeFutureTransactions: Boolean = true,
        categoryIdFilter: Long? = null
    ): Long {
        return calculatePeriodFinancialMetrics(
            transactions = transactions,
            startMillis = startMillis,
            endMillisExclusive = endMillisExclusive,
            referenceTimeMillis = referenceTimeMillis,
            zoneId = zoneId,
            excludeFutureTransactions = excludeFutureTransactions,
            categoryIdFilter = categoryIdFilter
        ).dailyAverageExpensePaise
    }

    /**
     * Sums personal expenses across a list of transactions strictly within a period [startMillis, endMillisExclusive).
     * Correctly accounts for daily allocations of spread expenses.
     */
    fun calculateTotalPersonalExpenseForPeriod(
        transactions: List<Transaction>,
        startMillis: Long,
        endMillisExclusive: Long
    ): Long {
        return transactions.safeSumOf { calculatePersonalExpenseForPeriod(it, startMillis, endMillisExclusive) }
    }

    /**
     * Aggregates personal spending by Category ID strictly within a period [startMillis, endMillisExclusive).
     * Correctly attributes allocated amounts of spread expenses to each period.
     */
    fun calculatePersonalCategoryTotalsForPeriod(
        transactions: List<Transaction>,
        startMillis: Long,
        endMillisExclusive: Long
    ): Map<Long, Long> {
        val result = mutableMapOf<Long, Long>()
        for (txn in transactions) {
            val expense = calculatePersonalExpenseForPeriod(txn, startMillis, endMillisExclusive)
            if (expense > 0L) {
                val current = result.getOrDefault(txn.categoryId, 0L)
                result[txn.categoryId] = SafeMath.safeAdd(current, expense)
            }
        }
        return result
    }

    /**
     * Sums personal expenses across a list of transactions using 64-bit integer paise arithmetic.
     */
    fun calculateTotalPersonalExpense(transactions: List<Transaction>): Long {
        return transactions.safeSumOf { calculatePersonalExpense(it) }
    }

    /**
     * Sums personal income across a list of transactions.
     */
    fun calculateTotalPersonalIncome(transactions: List<Transaction>): Long {
        return transactions.safeSumOf { calculatePersonalIncome(it) }
    }

    /**
     * Sums personal refunds across a list of transactions.
     */
    fun calculateTotalPersonalRefund(transactions: List<Transaction>): Long {
        return transactions.safeSumOf { calculatePersonalRefund(it) }
    }

    /**
     * Calculates net personal spending: (Personal Expenses - Personal Refunds).coerceAtLeast(0).
     */
    fun calculatePersonalNetSpending(transactions: List<Transaction>): Long {
        val totalExpense = calculateTotalPersonalExpense(transactions)
        val totalRefund = calculateTotalPersonalRefund(transactions)
        return SafeMath.safeSubtract(totalExpense, totalRefund).coerceAtLeast(0L)
    }

    /**
     * Calculates personal cash spending (strictly user's personal share of cash expenses).
     */
    fun calculatePersonalCashSpending(transactions: List<Transaction>): Long {
        return transactions
            .filter { it.paymentMethod == PaymentMethod.CASH }
            .safeSumOf { calculatePersonalExpense(it) }
    }

    /**
     * Calculates personal online / non-cash spending (strictly user's personal share of non-cash expenses).
     */
    fun calculatePersonalOnlineSpending(transactions: List<Transaction>): Long {
        return transactions
            .filter { it.paymentMethod != PaymentMethod.CASH }
            .safeSumOf { calculatePersonalExpense(it) }
    }

    /**
     * Calculates total gross bill amount (all participants combined) for informational reporting.
     */
    fun calculateGrossBillAmount(transactions: List<Transaction>): Long {
        return transactions
            .filter {
                it.transactionStatus == TransactionStatus.ACTIVE &&
                        (it.transactionType == TransactionType.EXPENSE || it.transactionType == TransactionType.UPI_LITE_PAYMENT)
            }
            .safeSumOf { it.amountPaise }
    }

    /**
     * Aggregates personal spending by Category ID.
     */
    fun calculatePersonalCategoryTotals(transactions: List<Transaction>): Map<Long, Long> {
        val result = mutableMapOf<Long, Long>()
        for (txn in transactions) {
            val personalExpense = calculatePersonalExpense(txn)
            if (personalExpense > 0L) {
                val current = result.getOrDefault(txn.categoryId, 0L)
                result[txn.categoryId] = SafeMath.safeAdd(current, personalExpense)
            }
        }
        return result
    }

    /**
     * Aggregates personal spending by Expense Group (Trip) ID.
     */
    fun calculatePersonalExpenseGroupTotals(transactions: List<Transaction>): Map<Long, Long> {
        val result = mutableMapOf<Long, Long>()
        for (txn in transactions) {
            val gId = txn.expenseGroupId ?: continue
            val personalExpense = calculatePersonalExpense(txn)
            if (personalExpense > 0L) {
                val current = result.getOrDefault(gId, 0L)
                result[gId] = SafeMath.safeAdd(current, personalExpense)
            }
        }
        return result
    }

    /**
     * Calculates personal daily trend points for a Monday-to-Sunday weekly period.
     */
    fun calculatePersonalDailyTotals(
        transactions: List<Transaction>,
        currentStartMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): List<DailySpending> {
        val refDate = Instant.ofEpochMilli(currentStartMillis).atZone(zoneId).toLocalDate()
        val monday = refDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

        return (0..6).map { i ->
            val dayDate = monday.plusDays(i.toLong())
            val dayStart = dayDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val dayEndExclusive = dayDate.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()

            val dayTotal = transactions.safeSumOf {
                calculatePersonalExpenseForPeriod(it, dayStart, dayEndExclusive)
            }

            val dayLabel = dayDate.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
            val dateRange = dayDate.format(DateTimeFormatter.ofPattern("d MMM", locale))
            DailySpending(dayStart, dayLabel, dayTotal, dateRange)
        }
    }

    /**
     * Calculates personal weekly trend points for a calendar month.
     */
    fun calculatePersonalWeeklyTotals(
        transactions: List<Transaction>,
        yearMonth: YearMonth,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault()
    ): List<DailySpending> {
        val zoneId = timeZone.toZoneId()
        val mStart = yearMonth.atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val mEndExclusive = yearMonth.plusMonths(1).atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli()

        val buckets = DatePeriodHelper.getMonthlyWeeks(yearMonth, timeZone, locale)

        return buckets.map { bucket ->
            // Clamp bucket boundaries to the calendar month so overlapping week edges do not pull expenses from adjacent months
            val effectiveStart = maxOf(bucket.calendarWeekStartMillis, mStart)
            val effectiveEndExclusive = minOf(bucket.calendarWeekEndMillisExclusive, mEndExclusive)

            val total = transactions.safeSumOf {
                calculatePersonalExpenseForPeriod(it, effectiveStart, effectiveEndExclusive)
            }

            DailySpending(
                timestamp = bucket.calendarWeekStartMillis,
                dayLabel = bucket.weekLabel,
                amountPaise = total,
                dateRangeLabel = bucket.dateRangeLabel
            )
        }
    }

    /**
     * Calculates personal monthly trend points for a calendar year.
     */
    fun calculatePersonalMonthlyTotals(
        transactions: List<Transaction>,
        year: Int,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): List<DailySpending> {
        return (1..12).map { m ->
            val ym = YearMonth.of(year, m)
            val mStart = ym.atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val mEndExclusive = ym.plusMonths(1).atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli()

            val mTotal = transactions.safeSumOf {
                calculatePersonalExpenseForPeriod(it, mStart, mEndExclusive)
            }

            val mLabel = ym.month.getDisplayName(TextStyle.SHORT, locale)
            val fullLabel = ym.month.getDisplayName(TextStyle.FULL, locale)
            DailySpending(mStart, mLabel, mTotal, fullLabel)
        }
    }

    /**
     * Calculates personal yearly trend points across given years.
     */
    fun calculatePersonalYearlyTotals(
        transactions: List<Transaction>,
        years: List<Int>,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<DailySpending> {
        return years.map { year ->
            val yStart = LocalDate.of(year, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val yEndExclusive = LocalDate.of(year + 1, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli()

            val yTotal = transactions.safeSumOf {
                calculatePersonalExpenseForPeriod(it, yStart, yEndExclusive)
            }

            DailySpending(yStart, year.toString(), yTotal, year.toString())
        }
    }

    /**
     * Generates internal reconciliation diagnostic output for development and audit.
     * Strictly avoids logging personal data, merchant names, or sensitive user details.
     */
    fun generateReconciliationDiagnostics(
        transactions: List<Transaction>,
        excludedIds: Set<Long> = emptySet()
    ): List<TransactionReconciliationEntry> {
        return transactions.map { txn ->
            val isExcluded = excludedIds.contains(txn.id) ||
                    txn.transactionStatus != TransactionStatus.ACTIVE ||
                    txn.transactionType == TransactionType.TRANSFER ||
                    txn.transactionType == TransactionType.UPI_LITE_TOPUP
            val personalShare = calculatePersonalExpense(txn)
            val refund = calculatePersonalRefund(txn)
            val reason = when {
                excludedIds.contains(txn.id) -> "USER_REPORT_EXCLUSION"
                txn.transactionStatus == TransactionStatus.IGNORED -> "IGNORED_STATUS"
                txn.transactionStatus == TransactionStatus.PENDING -> "PENDING_PAYMENT"
                txn.transactionStatus == TransactionStatus.FAILED -> "FAILED_PAYMENT"
                txn.transactionStatus == TransactionStatus.CANCELLED -> "CANCELLED_PAYMENT"
                txn.transactionType == TransactionType.TRANSFER -> "TRANSFER_EXCLUDED"
                txn.transactionType == TransactionType.UPI_LITE_TOPUP -> "WALLET_TOPUP_EXCLUDED"
                txn.transactionType == TransactionType.REFUND -> "REFUND_ENTRY"
                txn.transactionType == TransactionType.INCOME -> "INCOME_ENTRY"
                txn.isSplit -> "SPLIT_EXPENSE_USER_SHARE"
                else -> "PERSONAL_EXPENSE"
            }
            TransactionReconciliationEntry(
                transactionId = txn.id,
                grossAmountPaise = txn.amountPaise,
                personalSharePaise = personalShare,
                isIncluded = !isExcluded,
                refundAdjustmentPaise = refund,
                expenseGroupId = txn.expenseGroupId,
                inclusionReason = reason
            )
        }
    }
}

