package com.naman.rupeeflow.ui.screens.analytics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naman.rupeeflow.data.repository.CategoryRepository
import com.naman.rupeeflow.data.repository.FriendRepository
import com.naman.rupeeflow.data.repository.SettlementRepository
import com.naman.rupeeflow.data.repository.TagRepository
import com.naman.rupeeflow.data.repository.TransactionRepository
import com.naman.rupeeflow.domain.ledger.LedgerCalculator
import com.naman.rupeeflow.domain.ledger.PersonalFinancialAggregator
import com.naman.rupeeflow.domain.model.AnalyticsData
import com.naman.rupeeflow.domain.model.AnalyticsDateFilter
import com.naman.rupeeflow.domain.model.Category
import com.naman.rupeeflow.domain.model.CategorySpending
import com.naman.rupeeflow.domain.model.DailySpending
import com.naman.rupeeflow.domain.model.Friend
import com.naman.rupeeflow.domain.model.PaymentMethod
import com.naman.rupeeflow.domain.model.Settlement
import com.naman.rupeeflow.domain.model.Tag
import com.naman.rupeeflow.domain.model.TagSpending
import com.naman.rupeeflow.domain.model.Transaction
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.model.TransactionType
import com.naman.rupeeflow.domain.util.DatePeriodHelper
import com.naman.rupeeflow.domain.util.PeriodRange
import com.naman.rupeeflow.domain.util.PeriodType
import com.naman.rupeeflow.domain.util.SafeMath
import com.naman.rupeeflow.domain.util.safeSumOf
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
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

private data class AnalyticsBaseBundle(
    val txns: List<Transaction>,
    val categories: List<Category>,
    val friends: List<Friend>,
    val settlements: List<Settlement>,
    val tags: List<Tag>
)

private data class AnalyticsFilterState(
    val period: String,
    val offset: Int,
    val dateFilter: AnalyticsDateFilter?,
    val customStartMillis: Long?,
    val customEndMillis: Long?,
    val selectedTagFilterId: Long? // null = All Tags, -1L = Uncategorized, >0L = specific tagId
)

data class AnalyticsUiState(
    val isLoading: Boolean = true,
    val selectedPeriod: String = "MONTHLY", // "WEEKLY", "MONTHLY", "YEARLY"
    val periodOffset: Int = 0,
    val periodInfo: String = "",
    val canNavigateNext: Boolean = false,
    val canNavigatePrevious: Boolean = true,
    val analyticsData: AnalyticsData = AnalyticsData(),
    val categories: List<Category> = emptyList(),
    val totalOwedToMe: Long = 0L,
    val totalIOwe: Long = 0L,
    // ✅ Tag & Date preset filter state
    val tags: List<Tag> = emptyList(),
    val selectedTagFilterId: Long? = null,
    val selectedTagLabel: String = "All Tags",
    val selectedDateFilter: AnalyticsDateFilter? = null,
    val customStartMillis: Long? = null,
    val customEndMillis: Long? = null
)

class AnalyticsViewModel(
    private val transactionRepository: TransactionRepository,
    private val categoryRepository: CategoryRepository,
    private val friendRepository: FriendRepository,
    private val settlementRepository: SettlementRepository,
    private val referenceTimeProvider: () -> Long = { System.currentTimeMillis() },
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val tagRepository: TagRepository? = null
) : ViewModel() {

    private val selectedPeriodFlow = MutableStateFlow("MONTHLY")
    private val periodOffsetFlow = MutableStateFlow(0)
    private val selectedDateFilterFlow = MutableStateFlow<AnalyticsDateFilter?>(null)
    private val customRangeFlow = MutableStateFlow<Pair<Long?, Long?>>(null to null)
    private val selectedTagFilterIdFlow = MutableStateFlow<Long?>(null)

    private val _uiState = MutableStateFlow(AnalyticsUiState())
    val uiState: StateFlow<AnalyticsUiState> = _uiState.asStateFlow()

    init {
        loadAnalytics()
    }

    private fun loadAnalytics() {
        viewModelScope.launch {
            val tagsFlow = tagRepository?.getAllTags() ?: flowOf(emptyList())
            val baseFlow = combine(
                transactionRepository.getAllTransactions(),
                categoryRepository.getAllCategories(),
                friendRepository.getActiveFriends(),
                settlementRepository.getAllSettlements(),
                tagsFlow
            ) { txns, categories, friends, settlements, tags ->
                AnalyticsBaseBundle(txns, categories, friends, settlements, tags)
            }

            val filterFlow = combine(
                selectedPeriodFlow,
                periodOffsetFlow,
                selectedDateFilterFlow,
                customRangeFlow,
                selectedTagFilterIdFlow
            ) { period, offset, dateFilter, customRange, tagId ->
                AnalyticsFilterState(
                    period = period,
                    offset = offset,
                    dateFilter = dateFilter,
                    customStartMillis = customRange.first,
                    customEndMillis = customRange.second,
                    selectedTagFilterId = tagId
                )
            }

            combine(baseFlow, filterFlow) { bundle, filter ->
                val friendsWithLedger = LedgerCalculator.computeFriendLedgers(bundle.friends, bundle.txns, bundle.settlements)
                val owedToMe = friendsWithLedger.filter { it.netBalancePaise > 0L }.safeSumOf { it.netBalancePaise }
                val iOwe = friendsWithLedger.filter { it.netBalancePaise < 0L }.safeSumOf { SafeMath.safeAbs(it.netBalancePaise) }

                val (data, info) = computeAnalyticsForPeriod(
                    allTxns = bundle.txns,
                    categories = bundle.categories,
                    tags = bundle.tags,
                    filter = filter
                )
                val selectedTagLabel = when (filter.selectedTagFilterId) {
                    null -> "All Tags"
                    UNCATEGORIZED_TAG_FILTER_ID -> "Uncategorized"
                    else -> bundle.tags.find { it.id == filter.selectedTagFilterId }?.name ?: "Tag"
                }

                AnalyticsUiState(
                    isLoading = false,
                    selectedPeriod = filter.period,
                    periodOffset = filter.offset,
                    periodInfo = info,
                    canNavigateNext = filter.dateFilter == null && filter.offset < 0,
                    canNavigatePrevious = filter.dateFilter == null,
                    analyticsData = data,
                    categories = bundle.categories,
                    totalOwedToMe = owedToMe,
                    totalIOwe = iOwe,
                    tags = bundle.tags,
                    selectedTagFilterId = filter.selectedTagFilterId,
                    selectedTagLabel = selectedTagLabel,
                    selectedDateFilter = filter.dateFilter,
                    customStartMillis = filter.customStartMillis,
                    customEndMillis = filter.customEndMillis
                )
            }.collect { state ->
                _uiState.value = state
            }
        }
    }

    fun setPeriod(period: String) {
        selectedDateFilterFlow.value = null
        selectedPeriodFlow.value = period
        periodOffsetFlow.value = 0
    }

    fun previousPeriod() {
        if (selectedDateFilterFlow.value == null) {
            periodOffsetFlow.update { it - 1 }
        }
    }

    fun nextPeriod() {
        if (selectedDateFilterFlow.value == null) {
            periodOffsetFlow.update { (it + 1).coerceAtMost(0) }
        }
    }

    fun currentPeriod() {
        selectedDateFilterFlow.value = null
        periodOffsetFlow.value = 0
    }

    fun selectTagFilter(tagId: Long?) {
        selectedTagFilterIdFlow.value = tagId
    }

    fun selectDateFilter(filter: AnalyticsDateFilter?) {
        selectedDateFilterFlow.value = filter
        if (filter == AnalyticsDateFilter.CUSTOM && customRangeFlow.value.first == null) {
            val zoneId = zoneIdProvider()
            val today = Instant.ofEpochMilli(referenceTimeProvider()).atZone(zoneId).toLocalDate()
            val start = today.withDayOfMonth(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val end = today.atStartOfDay(zoneId).toInstant().toEpochMilli()
            customRangeFlow.value = start to end
        }
    }

    fun setCustomDateRange(startMillis: Long, endMillis: Long) {
        val safeStart = minOf(startMillis, endMillis)
        val safeEnd = maxOf(startMillis, endMillis)
        customRangeFlow.value = safeStart to safeEnd
        selectedDateFilterFlow.value = AnalyticsDateFilter.CUSTOM
    }

    private fun resolveDateRanges(filter: AnalyticsFilterState): Pair<PeriodRange, PeriodRange> {
        val now = referenceTimeProvider()
        val zoneId = zoneIdProvider()
        val timeZone = TimeZone.getTimeZone(zoneId)
        val locale = Locale.getDefault()

        val dateFilter = filter.dateFilter
        if (dateFilter == null) {
            val periodType = when (filter.period) {
                "WEEKLY" -> PeriodType.WEEK
                "YEARLY" -> PeriodType.YEAR
                else -> PeriodType.MONTH
            }
            val currentRange = DatePeriodHelper.getRange(periodType, filter.offset, referenceTime = now, timeZone = timeZone, locale = locale)
            val previousRange = DatePeriodHelper.getRange(periodType, filter.offset - 1, referenceTime = now, timeZone = timeZone, locale = locale)
            return currentRange to previousRange
        }

        val today = Instant.ofEpochMilli(now).atZone(zoneId).toLocalDate()
        val fmt = DateTimeFormatter.ofPattern("dd MMM yyyy", locale)
        return when (dateFilter) {
            AnalyticsDateFilter.TODAY -> {
                val start = today.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val endExcl = today.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                val prevStart = today.minusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                PeriodRange(PeriodType.WEEK, 0, start, endExcl - 1L, "Today (${today.format(fmt)})", canNavigateNext = false, endMillisExclusive = endExcl) to
                    PeriodRange(PeriodType.WEEK, -1, prevStart, start - 1L, "Yesterday", canNavigateNext = false, endMillisExclusive = start)
            }
            AnalyticsDateFilter.THIS_WEEK -> {
                val cur = DatePeriodHelper.getRange(PeriodType.WEEK, 0, referenceTime = now, timeZone = timeZone, locale = locale)
                val prev = DatePeriodHelper.getRange(PeriodType.WEEK, -1, referenceTime = now, timeZone = timeZone, locale = locale)
                cur to prev
            }
            AnalyticsDateFilter.THIS_MONTH -> {
                val cur = DatePeriodHelper.getRange(PeriodType.MONTH, 0, referenceTime = now, timeZone = timeZone, locale = locale)
                val prev = DatePeriodHelper.getRange(PeriodType.MONTH, -1, referenceTime = now, timeZone = timeZone, locale = locale)
                cur to prev
            }
            AnalyticsDateFilter.PREVIOUS_MONTH -> {
                val cur = DatePeriodHelper.getRange(PeriodType.MONTH, -1, referenceTime = now, timeZone = timeZone, locale = locale)
                val prev = DatePeriodHelper.getRange(PeriodType.MONTH, -2, referenceTime = now, timeZone = timeZone, locale = locale)
                cur to prev
            }
            AnalyticsDateFilter.LAST_3_MONTHS -> {
                val startDate = today.withDayOfMonth(1).minusMonths(2)
                val start = startDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val endExcl = today.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                val prevStart = startDate.minusMonths(3).atStartOfDay(zoneId).toInstant().toEpochMilli()
                PeriodRange(PeriodType.MONTH, 0, start, endExcl - 1L, "${startDate.format(DateTimeFormatter.ofPattern("MMM yyyy", locale))} – ${today.format(DateTimeFormatter.ofPattern("MMM yyyy", locale))}", canNavigateNext = false, endMillisExclusive = endExcl) to
                    PeriodRange(PeriodType.MONTH, -1, prevStart, start - 1L, "Previous 3 Months", canNavigateNext = false, endMillisExclusive = start)
            }
            AnalyticsDateFilter.LAST_6_MONTHS -> {
                val startDate = today.withDayOfMonth(1).minusMonths(5)
                val start = startDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val endExcl = today.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                val prevStart = startDate.minusMonths(6).atStartOfDay(zoneId).toInstant().toEpochMilli()
                PeriodRange(PeriodType.MONTH, 0, start, endExcl - 1L, "${startDate.format(DateTimeFormatter.ofPattern("MMM yyyy", locale))} – ${today.format(DateTimeFormatter.ofPattern("MMM yyyy", locale))}", canNavigateNext = false, endMillisExclusive = endExcl) to
                    PeriodRange(PeriodType.MONTH, -1, prevStart, start - 1L, "Previous 6 Months", canNavigateNext = false, endMillisExclusive = start)
            }
            AnalyticsDateFilter.THIS_YEAR -> {
                val cur = DatePeriodHelper.getRange(PeriodType.YEAR, 0, referenceTime = now, timeZone = timeZone, locale = locale)
                val prev = DatePeriodHelper.getRange(PeriodType.YEAR, -1, referenceTime = now, timeZone = timeZone, locale = locale)
                cur to prev
            }
            AnalyticsDateFilter.CUSTOM -> {
                val startLocal = Instant.ofEpochMilli(filter.customStartMillis ?: now).atZone(zoneId).toLocalDate()
                val endLocal = Instant.ofEpochMilli(filter.customEndMillis ?: now).atZone(zoneId).toLocalDate()
                val orderedStart = minOf(startLocal, endLocal)
                val orderedEnd = maxOf(startLocal, endLocal)
                val start = orderedStart.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val endExcl = orderedEnd.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                val days = (ChronoUnit.DAYS.between(orderedStart, orderedEnd) + 1L).coerceAtLeast(1L)
                val prevStart = orderedStart.minusDays(days).atStartOfDay(zoneId).toInstant().toEpochMilli()
                PeriodRange(PeriodType.MONTH, 0, start, endExcl - 1L, "${orderedStart.format(fmt)} – ${orderedEnd.format(fmt)}", canNavigateNext = false, endMillisExclusive = endExcl) to
                    PeriodRange(PeriodType.MONTH, -1, prevStart, start - 1L, "Previous $days Days", canNavigateNext = false, endMillisExclusive = start)
            }
        }
    }

    private fun computeAnalyticsForPeriod(
        allTxns: List<Transaction>,
        categories: List<Category>,
        tags: List<Tag>,
        filter: AnalyticsFilterState
    ): Pair<AnalyticsData, String> {
        val now = referenceTimeProvider()
        val zoneId = zoneIdProvider()
        val timeZone = TimeZone.getTimeZone(zoneId)
        val locale = Locale.getDefault()

        val (currentRange, previousRange) = resolveDateRanges(filter)
        val currentStart = currentRange.startMillis
        val currentEndExclusive = currentRange.endMillisExclusive
        val previousStart = previousRange.startMillis
        val previousEndExclusive = previousRange.endMillisExclusive

        val baseActiveTxns = allTxns.filter { it.transactionStatus == TransactionStatus.ACTIVE }
        // ✅ Apply Tag Filter cleanly without mutating underlying transactions
        val activeTxns = when (filter.selectedTagFilterId) {
            null -> baseActiveTxns // All Tags (includes Uncategorized)
            UNCATEGORIZED_TAG_FILTER_ID -> baseActiveTxns.filter { (it.tagId ?: it.tag?.id) == null }
            else -> baseActiveTxns.filter { (it.tagId ?: it.tag?.id) == filter.selectedTagFilterId }
        }

        val metrics = PersonalFinancialAggregator.calculatePeriodFinancialMetrics(
            transactions = activeTxns,
            startMillis = currentStart,
            endMillisExclusive = currentEndExclusive,
            referenceTimeMillis = now,
            zoneId = zoneId,
            excludeFutureTransactions = true
        )
        val prevMetrics = PersonalFinancialAggregator.calculatePeriodFinancialMetrics(
            transactions = activeTxns,
            startMillis = previousStart,
            endMillisExclusive = previousEndExclusive,
            referenceTimeMillis = now,
            zoneId = zoneId,
            excludeFutureTransactions = true
        )

        val totalSpent = metrics.totalExpensePaise
        val totalIncome = metrics.totalIncomePaise
        val totalRefund = metrics.totalRefundPaise
        val prevSpent = prevMetrics.netSpendingPaise
        val cashSpending = metrics.cashSpendingPaise
        val onlineSpending = metrics.onlineSpendingPaise
        val netSpending = metrics.netSpendingPaise

        // ✅ Compute per-transaction average & highest personal expense inside period
        val inPeriodExpenseAmounts = activeTxns
            .filter { it.transactionDate <= now }
            .mapNotNull { txn ->
                val amt = PersonalFinancialAggregator.calculatePersonalExpenseForPeriod(txn, currentStart, currentEndExclusive)
                if (amt > 0L) amt else null
            }
        val avgTxnPaise = if (inPeriodExpenseAmounts.isNotEmpty()) {
            totalSpent / inPeriodExpenseAmounts.size
        } else 0L
        val highestTxnPaise = inPeriodExpenseAmounts.maxOrNull() ?: 0L

        val catLookup = categories.associateBy { it.id }
        val categoryBreakdown = metrics.categoryTotals.mapNotNull { (catId, amount) ->
            val cat = catLookup[catId] ?: Category(catId, "Other", "category", "#94A3B8")
            val pct = if (totalSpent > 0L) (amount.toFloat() / totalSpent.toFloat()) * 100f else 0f
            val count = metrics.categoryTransactionCounts.getOrDefault(catId, 0)
            CategorySpending(cat, amount, pct, count)
        }.sortedByDescending { it.totalSpentPaise }

        // ✅ Compute Tag-wise spending breakdown
        val tagLookup = tags.associateBy { it.id }
        val tagGrouped = activeTxns
            .filter { it.transactionDate <= now }
            .mapNotNull { txn ->
                val amt = PersonalFinancialAggregator.calculatePersonalExpenseForPeriod(txn, currentStart, currentEndExclusive)
                if (amt > 0L) {
                    val effectiveTag = txn.tag ?: txn.tagId?.let { tagLookup[it] }
                    Triple(effectiveTag?.id ?: UNCATEGORIZED_TAG_FILTER_ID, effectiveTag, amt)
                } else null
            }
            .groupBy { it.first }

        val tagBreakdown = tagGrouped.map { (_, entries) ->
            val resolvedTag = entries.firstNotNullOfOrNull { it.second }
            val sum = entries.safeSumOf { it.third }
            val max = entries.maxOfOrNull { it.third } ?: 0L
            val avg = if (entries.isNotEmpty()) sum / entries.size else 0L
            val pct = if (totalSpent > 0L) (sum.toFloat() / totalSpent.toFloat()) * 100f else 0f
            TagSpending(
                tag = resolvedTag,
                displayName = resolvedTag?.name ?: "Uncategorized",
                colorHex = resolvedTag?.colorHex ?: "#94A3B8",
                totalSpentPaise = sum,
                percentageOfTotal = pct,
                transactionCount = entries.size,
                averageTransactionPaise = avg,
                highestTransactionPaise = max
            )
        }.sortedByDescending { it.totalSpentPaise }

        val highestCategory = categoryBreakdown.firstOrNull()?.category

        val effectiveTrendTxns = activeTxns.filter { it.transactionDate <= now }
        val (trendPoints, periodInfo) = if (filter.dateFilter == null) {
            when (filter.period) {
                "WEEKLY" -> {
                    val trend = PersonalFinancialAggregator.calculatePersonalDailyTotals(
                        transactions = effectiveTrendTxns,
                        currentStartMillis = currentStart,
                        zoneId = zoneId,
                        locale = locale
                    )
                    Pair(trend, currentRange.label)
                }
                "YEARLY" -> {
                    val year = Instant.ofEpochMilli(currentStart).atZone(zoneId).toLocalDate().year
                    val trend = PersonalFinancialAggregator.calculatePersonalMonthlyTotals(
                        transactions = effectiveTrendTxns,
                        year = year,
                        zoneId = zoneId,
                        locale = locale
                    )
                    Pair(trend, currentRange.label)
                }
                else -> {
                    val yearMonth = YearMonth.from(Instant.ofEpochMilli(currentStart).atZone(zoneId))
                    val trend = PersonalFinancialAggregator.calculatePersonalWeeklyTotals(
                        transactions = effectiveTrendTxns,
                        yearMonth = yearMonth,
                        timeZone = timeZone,
                        locale = locale
                    )
                    Pair(trend, currentRange.label)
                }
            }
        } else {
            val startLocal = Instant.ofEpochMilli(currentStart).atZone(zoneId).toLocalDate()
            val endInclusiveLocal = Instant.ofEpochMilli(currentEndExclusive - 1L).atZone(zoneId).toLocalDate()
            val days = (ChronoUnit.DAYS.between(startLocal, endInclusiveLocal) + 1L).coerceAtLeast(1L)
            val points = when {
                days <= 14L -> (0 until days.toInt()).map { idx ->
                    val d = startLocal.plusDays(idx.toLong())
                    val s = d.atStartOfDay(zoneId).toInstant().toEpochMilli()
                    val e = d.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                    val amt = effectiveTrendTxns.safeSumOf {
                        PersonalFinancialAggregator.calculatePersonalExpenseForPeriod(it, s, e)
                    }
                    DailySpending(timestamp = s, dayLabel = d.format(DateTimeFormatter.ofPattern("dd MMM", locale)), amountPaise = amt)
                }
                days <= 45L -> {
                    val list = mutableListOf<DailySpending>()
                    var cursor = startLocal
                    var idx = 1
                    while (!cursor.isAfter(endInclusiveLocal)) {
                        val bucketEnd = minOf(cursor.plusDays(6), endInclusiveLocal)
                        val s = cursor.atStartOfDay(zoneId).toInstant().toEpochMilli()
                        val e = bucketEnd.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                        val amt = effectiveTrendTxns.safeSumOf {
                            PersonalFinancialAggregator.calculatePersonalExpenseForPeriod(it, s, e)
                        }
                        list.add(DailySpending(timestamp = s, dayLabel = "W$idx", amountPaise = amt))
                        cursor = bucketEnd.plusDays(1)
                        idx++
                    }
                    list
                }
                else -> {
                    val list = mutableListOf<DailySpending>()
                    var ym = YearMonth.from(startLocal)
                    val endYm = YearMonth.from(endInclusiveLocal)
                    while (!ym.isAfter(endYm)) {
                        val s = maxOf(ym.atDay(1), startLocal).atStartOfDay(zoneId).toInstant().toEpochMilli()
                        val e = minOf(ym.atEndOfMonth(), endInclusiveLocal).plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                        val amt = effectiveTrendTxns.safeSumOf {
                            PersonalFinancialAggregator.calculatePersonalExpenseForPeriod(it, s, e)
                        }
                        list.add(DailySpending(timestamp = s, dayLabel = ym.month.getDisplayName(TextStyle.SHORT, locale), amountPaise = amt))
                        ym = ym.plusMonths(1)
                    }
                    list
                }
            }
            Pair(points, currentRange.label)
        }

        val dailyAvg = metrics.dailyAverageExpensePaise

        val pctChange = if (prevSpent > 0L) {
            ((netSpending - prevSpent).toFloat() / prevSpent.toFloat()) * 100f
        } else 0f

        val analyticsData = AnalyticsData(
            totalSpentPaise = totalSpent,
            totalIncomePaise = totalIncome,
            totalRefundPaise = totalRefund,
            netSpendingPaise = netSpending,
            totalSavingsPaise = metrics.totalSavingsPaise,
            savingsRate = metrics.savingsRate,
            cashSpendingPaise = cashSpending,
            onlineSpendingPaise = onlineSpending,
            dailyAveragePaise = dailyAvg,
            highestCategory = highestCategory,
            categoryBreakdown = categoryBreakdown,
            dailySpendingTrend = trendPoints,
            previousPeriodSpentPaise = prevSpent,
            percentageChangeVsPrevious = pctChange,
            transactionCount = metrics.transactionCount,
            averageTransactionPaise = avgTxnPaise,
            highestTransactionPaise = highestTxnPaise,
            tagBreakdown = tagBreakdown
        )
        return Pair(analyticsData, periodInfo)
    }

    companion object {
        const val UNCATEGORIZED_TAG_FILTER_ID = -1L
    }
}
