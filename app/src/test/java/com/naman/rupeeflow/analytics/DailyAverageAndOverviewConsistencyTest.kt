package com.naman.rupeeflow.analytics

import androidx.room.Room
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.CategoryEntity
import com.naman.rupeeflow.data.repository.CategoryRepository
import com.naman.rupeeflow.data.repository.CategoryRepositoryImpl
import com.naman.rupeeflow.data.repository.FriendRepository
import com.naman.rupeeflow.data.repository.FriendRepositoryImpl
import com.naman.rupeeflow.data.repository.PendingTransactionRepository
import com.naman.rupeeflow.data.repository.PendingTransactionRepositoryImpl
import com.naman.rupeeflow.data.repository.SettlementRepository
import com.naman.rupeeflow.data.repository.SettlementRepositoryImpl
import com.naman.rupeeflow.data.repository.TransactionRepository
import com.naman.rupeeflow.data.repository.TransactionRepositoryImpl
import com.naman.rupeeflow.domain.ledger.PersonalFinancialAggregator
import com.naman.rupeeflow.domain.model.PaymentMethod
import com.naman.rupeeflow.domain.model.Transaction
import com.naman.rupeeflow.domain.model.TransactionSource
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.model.TransactionType
import com.naman.rupeeflow.domain.util.DatePeriodHelper
import com.naman.rupeeflow.ui.screens.analytics.AnalyticsViewModel
import com.naman.rupeeflow.ui.screens.overview.OverviewViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
class DailyAverageAndOverviewConsistencyTest {

    private lateinit var database: RupeeFlowDatabase
    private lateinit var transactionRepository: TransactionRepository
    private lateinit var categoryRepository: CategoryRepository
    private lateinit var friendRepository: FriendRepository
    private lateinit var settlementRepository: SettlementRepository
    private lateinit var pendingTransactionRepository: PendingTransactionRepository

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val istTimeZone: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            RupeeFlowDatabase::class.java
        ).allowMainThreadQueries().build()

        friendRepository = FriendRepositoryImpl(database.friendDao())
        transactionRepository = TransactionRepositoryImpl(
            transactionDao = database.transactionDao(),
            categoryDao = database.categoryDao(),
            friendDao = database.friendDao()
        )
        categoryRepository = CategoryRepositoryImpl(database.categoryDao())
        settlementRepository = SettlementRepositoryImpl(database.settlementDao(), database.friendDao())
        pendingTransactionRepository = PendingTransactionRepositoryImpl(database.pendingTransactionDao())

        runBlocking {
            database.categoryDao().insertCategory(
                CategoryEntity(id = 1L, name = "Food", iconName = "restaurant", colorHex = "#F97316", isDefault = true)
            )
            database.categoryDao().insertCategory(
                CategoryEntity(id = 2L, name = "Travel", iconName = "flight", colorHex = "#06B6D4", isDefault = true)
            )
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    private fun istMillis(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long {
        return ZonedDateTime.of(year, month, day, hour, minute, 0, 0, istZone)
            .toInstant()
            .toEpochMilli()
    }

    private fun txn(
        amountPaise: Long,
        dateMillis: Long,
        type: TransactionType = TransactionType.EXPENSE,
        status: TransactionStatus = TransactionStatus.ACTIVE,
        categoryId: Long = 1L,
        paymentMethod: PaymentMethod = PaymentMethod.UPI,
        source: TransactionSource = TransactionSource.MANUAL,
        title: String = "Item"
    ) = Transaction(
        title = title,
        amountPaise = amountPaise,
        categoryId = categoryId,
        transactionDate = dateMillis,
        paymentMethod = paymentMethod,
        transactionType = type,
        transactionStatus = status,
        source = source
    )

    @Test
    fun requirementExample_dec1To10ExpensesWithTodayDec25_dividesBy10Days() {
        val monthRange = DatePeriodHelper.getMonthRange(
            offset = 0,
            referenceTime = istMillis(2026, 12, 25),
            timeZone = istTimeZone
        )
        val transactions = listOf(
            txn(amountPaise = 100_00L, dateMillis = istMillis(2026, 12, 2)),
            txn(amountPaise = 200_00L, dateMillis = istMillis(2026, 12, 4)),
            txn(amountPaise = 500_00L, dateMillis = istMillis(2026, 12, 10))
        )

        val metrics = PersonalFinancialAggregator.calculatePeriodFinancialMetrics(
            transactions = transactions,
            startMillis = monthRange.startMillis,
            endMillisExclusive = monthRange.endMillisExclusive,
            referenceTimeMillis = istMillis(2026, 12, 25),
            zoneId = istZone
        )

        assertEquals(800_00L, metrics.totalExpensePaise)
        assertEquals(LocalDate.of(2026, 12, 10), metrics.lastExpenseDate)
        assertEquals(10, metrics.activeExpenseDaysDenominator)
        assertEquals(80_00L, metrics.dailyAverageExpensePaise)
    }

    @Test
    fun expenseOnTenthOnly_dividesBy10Days() {
        val monthRange = DatePeriodHelper.getMonthRange(
            offset = 0,
            referenceTime = istMillis(2026, 12, 28),
            timeZone = istTimeZone
        )
        val metrics = PersonalFinancialAggregator.calculatePeriodFinancialMetrics(
            transactions = listOf(txn(500_00L, istMillis(2026, 12, 10))),
            startMillis = monthRange.startMillis,
            endMillisExclusive = monthRange.endMillisExclusive,
            referenceTimeMillis = istMillis(2026, 12, 28),
            zoneId = istZone
        )
        assertEquals(500_00L, metrics.totalExpensePaise)
        assertEquals(10, metrics.activeExpenseDaysDenominator)
        assertEquals(50_00L, metrics.dailyAverageExpensePaise)
    }

    @Test
    fun noExpenses_returnsZeroWithoutDivideByZero() {
        val monthRange = DatePeriodHelper.getMonthRange(
            offset = 0,
            referenceTime = istMillis(2026, 12, 20),
            timeZone = istTimeZone
        )
        val metrics = PersonalFinancialAggregator.calculatePeriodFinancialMetrics(
            transactions = emptyList(),
            startMillis = monthRange.startMillis,
            endMillisExclusive = monthRange.endMillisExclusive,
            referenceTimeMillis = istMillis(2026, 12, 20),
            zoneId = istZone
        )
        assertEquals(0L, metrics.totalExpensePaise)
        assertNull(metrics.lastExpenseDate)
        assertEquals(0, metrics.activeExpenseDaysDenominator)
        assertEquals(0L, metrics.dailyAverageExpensePaise)
    }

    @Test
    fun expenseOnFirstDayOnly_dividesBy1Day() {
        val monthRange = DatePeriodHelper.getMonthRange(
            offset = 0,
            referenceTime = istMillis(2026, 12, 20),
            timeZone = istTimeZone
        )
        val metrics = PersonalFinancialAggregator.calculatePeriodFinancialMetrics(
            transactions = listOf(txn(450_00L, istMillis(2026, 12, 1, 9, 0))),
            startMillis = monthRange.startMillis,
            endMillisExclusive = monthRange.endMillisExclusive,
            referenceTimeMillis = istMillis(2026, 12, 20),
            zoneId = istZone
        )
        assertEquals(1, metrics.activeExpenseDaysDenominator)
        assertEquals(450_00L, metrics.dailyAverageExpensePaise)
    }

    @Test
    fun expenseOnLastDayOfRange_dividesByFullRangeDays() {
        val monthRange = DatePeriodHelper.getMonthRange(
            offset = -1,
            referenceTime = istMillis(2026, 12, 5),
            timeZone = istTimeZone
        )
        val metrics = PersonalFinancialAggregator.calculatePeriodFinancialMetrics(
            transactions = listOf(
                txn(1000_00L, istMillis(2026, 11, 5)),
                txn(2000_00L, istMillis(2026, 11, 30, 23, 0))
            ),
            startMillis = monthRange.startMillis,
            endMillisExclusive = monthRange.endMillisExclusive,
            referenceTimeMillis = istMillis(2026, 12, 5),
            zoneId = istZone
        )
        assertEquals(30, metrics.activeExpenseDaysDenominator)
        assertEquals(100_00L, metrics.dailyAverageExpensePaise)
    }

    @Test
    fun customDateRange_usesStartOfCustomRangeThroughLastExpenseDateInclusive() {
        val start = istMillis(2026, 12, 5, 0, 0)
        val endExclusive = istMillis(2026, 12, 21, 0, 0) // Dec 5..Dec 20
        val metrics = PersonalFinancialAggregator.calculatePeriodFinancialMetrics(
            transactions = listOf(
                txn(300_00L, istMillis(2026, 12, 6)),
                txn(900_00L, istMillis(2026, 12, 10))
            ),
            startMillis = start,
            endMillisExclusive = endExclusive,
            referenceTimeMillis = istMillis(2026, 12, 25),
            zoneId = istZone
        )
        // Dec 5..Dec 10 inclusive = 6 days; 1200 / 6 = 200
        assertEquals(6, metrics.activeExpenseDaysDenominator)
        assertEquals(200_00L, metrics.dailyAverageExpensePaise)
    }

    @Test
    fun excludesFuturePendingFailedCancelledAndIgnored_andHandlesRefundsAndCreditsConsistently() {
        val now = istMillis(2026, 12, 15, 14, 0)
        val monthRange = DatePeriodHelper.getMonthRange(0, now, istTimeZone)

        val transactions = listOf(
            txn(1000_00L, istMillis(2026, 12, 10), status = TransactionStatus.ACTIVE),
            txn(5000_00L, istMillis(2026, 12, 12), status = TransactionStatus.PENDING),
            txn(5000_00L, istMillis(2026, 12, 12), status = TransactionStatus.FAILED),
            txn(5000_00L, istMillis(2026, 12, 12), status = TransactionStatus.CANCELLED),
            txn(5000_00L, istMillis(2026, 12, 12), status = TransactionStatus.IGNORED),
            txn(9000_00L, istMillis(2026, 12, 22), status = TransactionStatus.ACTIVE), // Future
            txn(250_00L, istMillis(2026, 12, 11), type = TransactionType.REFUND, status = TransactionStatus.ACTIVE),
            txn(3000_00L, istMillis(2026, 12, 5), type = TransactionType.INCOME, status = TransactionStatus.ACTIVE)
        )

        val metrics = PersonalFinancialAggregator.calculatePeriodFinancialMetrics(
            transactions = transactions,
            startMillis = monthRange.startMillis,
            endMillisExclusive = monthRange.endMillisExclusive,
            referenceTimeMillis = now,
            zoneId = istZone
        )

        assertEquals(1000_00L, metrics.totalExpensePaise)
        assertEquals(250_00L, metrics.totalRefundPaise)
        assertEquals(750_00L, metrics.netSpendingPaise)
        assertEquals(3000_00L, metrics.totalIncomePaise)
        assertEquals(2250_00L, metrics.totalSavingsPaise)
        assertEquals(LocalDate.of(2026, 12, 10), metrics.lastExpenseDate)
        assertEquals(100_00L, metrics.dailyAverageExpensePaise)
        assertEquals(1, metrics.expenseTransactionCount)
        assertEquals(3, metrics.transactionCount) // expense + refund + income (excludes pending/failed/cancelled/ignored/future)
    }

    @Test
    fun overviewAndAnalyticsViewModelsStayIdenticalAcrossAddConfirmUpdateAndDelete() = runBlocking {
        val now = istMillis(2026, 12, 20, 15, 0)
        val overviewVm = OverviewViewModel(
            transactionRepository = transactionRepository,
            friendRepository = friendRepository,
            settlementRepository = settlementRepository,
            pendingTransactionRepository = pendingTransactionRepository,
            categoryRepository = categoryRepository,
            referenceTimeProvider = { now },
            zoneIdProvider = { istZone }
        )
        val analyticsVm = AnalyticsViewModel(
            transactionRepository = transactionRepository,
            categoryRepository = categoryRepository,
            friendRepository = friendRepository,
            settlementRepository = settlementRepository,
            referenceTimeProvider = { now },
            zoneIdProvider = { istZone }
        )
        analyticsVm.setPeriod("MONTHLY")

        // 1. Add transactions on Dec 2, Dec 4, Dec 10 + income on Dec 1 + pending UPI txn
        val id1 = transactionRepository.saveTransaction(txn(100_00L, istMillis(2026, 12, 2), categoryId = 1L, paymentMethod = PaymentMethod.CASH))
        transactionRepository.saveTransaction(txn(200_00L, istMillis(2026, 12, 4), categoryId = 2L, paymentMethod = PaymentMethod.UPI))
        transactionRepository.saveTransaction(txn(500_00L, istMillis(2026, 12, 10), categoryId = 1L, paymentMethod = PaymentMethod.UPI))
        transactionRepository.saveTransaction(txn(2000_00L, istMillis(2026, 12, 1), type = TransactionType.INCOME, categoryId = 1L))
        val pendingId = transactionRepository.saveTransaction(
            txn(400_00L, istMillis(2026, 12, 12), categoryId = 2L, status = TransactionStatus.PENDING, source = TransactionSource.UPI_INITIATED)
        )

        var ov = overviewVm.uiState.first {
            !it.isLoading &&
                it.summary.totalExpenseThisMonthPaise == 800_00L &&
                it.summary.totalIncomeThisMonthPaise == 2000_00L &&
                it.pendingUpiPaymentsCount == 1
        }
        var an = analyticsVm.uiState.first {
            !it.isLoading &&
                it.analyticsData.totalSpentPaise == 800_00L &&
                it.analyticsData.totalIncomePaise == 2000_00L
        }

        assertOverviewMatchesAnalytics(ov.summary, an.analyticsData)
        assertEquals(80_00L, ov.summary.averageDailySpendingPaise)
        assertEquals(1, ov.summary.pendingTransactionsCount.let { ov.pendingUpiPaymentsCount })

        // 2. Confirm pending UPI payment -> moves to ACTIVE on Dec 12 -> total 1200 / 12 = 100/day
        val pendingLoaded = transactionRepository.getTransactionById(pendingId)!!
        transactionRepository.saveTransaction(pendingLoaded.copy(transactionStatus = TransactionStatus.ACTIVE, bankConfirmationArrived = true))

        ov = overviewVm.uiState.first { it.summary.totalExpenseThisMonthPaise == 1200_00L }
        an = analyticsVm.uiState.first { it.analyticsData.totalSpentPaise == 1200_00L }
        assertOverviewMatchesAnalytics(ov.summary, an.analyticsData)
        assertEquals(100_00L, ov.summary.averageDailySpendingPaise)

        // 3. Edit Dec 2 transaction from 100 to 400 -> total 1500 / 12 = 125/day
        val t1Loaded = transactionRepository.getTransactionById(id1)!!
        transactionRepository.saveTransaction(t1Loaded.copy(amountPaise = 400_00L))
        ov = overviewVm.uiState.first { it.summary.totalExpenseThisMonthPaise == 1500_00L }
        an = analyticsVm.uiState.first { it.analyticsData.totalSpentPaise == 1500_00L }
        assertOverviewMatchesAnalytics(ov.summary, an.analyticsData)
        assertEquals(125_00L, ov.summary.averageDailySpendingPaise)

        // 4. Delete Dec 2 transaction -> total 1100
        transactionRepository.deleteTransaction(id1)
        ov = overviewVm.uiState.first { it.summary.totalExpenseThisMonthPaise == 1100_00L }
        an = analyticsVm.uiState.first { it.analyticsData.totalSpentPaise == 1100_00L }
        assertOverviewMatchesAnalytics(ov.summary, an.analyticsData)
    }

    private fun assertOverviewMatchesAnalytics(
        summary: com.naman.rupeeflow.domain.model.FinancialSummary,
        analytics: com.naman.rupeeflow.domain.model.AnalyticsData
    ) {
        assertEquals(analytics.totalSpentPaise, summary.totalExpenseThisMonthPaise)
        assertEquals(analytics.totalIncomePaise, summary.totalIncomeThisMonthPaise)
        assertEquals(analytics.totalRefundPaise, summary.totalRefundThisMonthPaise)
        assertEquals(analytics.netSpendingPaise, summary.netSpendingPaise)
        assertEquals(analytics.totalSavingsPaise, summary.totalSavingsPaise)
        assertEquals(analytics.dailyAveragePaise, summary.averageDailySpendingPaise)
        assertEquals(analytics.cashSpendingPaise, summary.totalCashSpendingPaise)
        assertEquals(analytics.onlineSpendingPaise, summary.totalOnlineSpendingPaise)
        assertEquals(analytics.transactionCount, summary.transactionCount)

        val analyticsCategoryMap = analytics.categoryBreakdown.associate { it.category.id to it.totalSpentPaise }
        assertEquals(analyticsCategoryMap, summary.categoryTotalsPaise)
    }
}
