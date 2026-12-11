package com.naman.rupeeflow.ui.screens.overview

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naman.rupeeflow.data.repository.*
import com.naman.rupeeflow.domain.ledger.LedgerCalculator
import com.naman.rupeeflow.domain.model.*
import com.naman.rupeeflow.domain.util.DateTimeUtils
import com.naman.rupeeflow.domain.util.safeSumOf
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.Calendar

private data class OverviewBundle(
    val transactions: List<Transaction>,
    val friends: List<Friend>,
    val settlements: List<Settlement>,
    val pendingList: List<PendingTransaction>,
    val categories: List<Category>
)

data class OverviewUiState(
    val isLoading: Boolean = true,
    val summary: FinancialSummary = FinancialSummary(),
    val weeklySpending: List<DailySpending> = emptyList(),
    val weekRangeLabel: String = "",
    val weekOffset: Int = 0,
    val canNavigateNextWeek: Boolean = false,
    val recentTransactions: List<Transaction> = emptyList(),
    val friendsWithBalances: List<Friend> = emptyList(),
    val pendingTransactions: List<PendingTransaction> = emptyList(),
    val pendingUpiPaymentsCount: Int = 0,
    val categories: List<Category> = emptyList(),
    val allFriends: List<Friend> = emptyList(),
    val friendGroups: List<FriendGroup> = emptyList(),
    val expenseGroups: List<com.naman.rupeeflow.domain.model.ExpenseGroup> = emptyList(),
    val savingsSummary: SavingsOverviewSummary = SavingsOverviewSummary()
)

class OverviewViewModel(
    private val transactionRepository: TransactionRepository,
    private val friendRepository: FriendRepository,
    private val settlementRepository: SettlementRepository,
    private val pendingTransactionRepository: PendingTransactionRepository,
    private val categoryRepository: CategoryRepository,
    private val friendGroupRepository: FriendGroupRepository? = null,
    private val expenseGroupRepository: com.naman.rupeeflow.data.repository.ExpenseGroupRepository? = null,
    private val inputRankingRepository: InputRankingRepository? = null,
    private val savingsGoalRepository: com.naman.rupeeflow.data.repository.SavingsGoalRepository? = null,
    private val merchantPreferenceRepository: com.naman.rupeeflow.data.repository.MerchantPreferenceRepository? = null,
    private val referenceTimeProvider: () -> Long = { System.currentTimeMillis() },
    private val zoneIdProvider: () -> java.time.ZoneId = { java.time.ZoneId.systemDefault() }
) : ViewModel() {

    private val _uiState = MutableStateFlow(OverviewUiState())
    val uiState: StateFlow<OverviewUiState> = _uiState.asStateFlow()

    private val weekOffset = MutableStateFlow(0)

    init {
        loadData()
    }

    private fun loadData() {
        viewModelScope.launch {
            val groupsFlow = friendGroupRepository?.getAllGroups() ?: flowOf(emptyList())
            val expenseGroupsFlow = expenseGroupRepository?.getActiveExpenseGroups() ?: flowOf(emptyList())
            val savingsFlow = savingsGoalRepository?.getOverviewSummary() ?: flowOf(SavingsOverviewSummary())
            val baseFlow = combine(
                transactionRepository.getAllTransactions(),
                friendRepository.getActiveFriends(),
                settlementRepository.getAllSettlements(),
                pendingTransactionRepository.getPendingTransactions(),
                categoryRepository.getAllCategories()
            ) { transactions, friends, settlements, pendingList, categories ->
                OverviewBundle(transactions, friends, settlements, pendingList, categories)
            }

            combine(baseFlow, groupsFlow, expenseGroupsFlow, savingsFlow, weekOffset) { bundle, groups, expGroups, savingsSummary, offset ->
                val friendsWithLedger = LedgerCalculator.computeFriendLedgers(bundle.friends, bundle.transactions, bundle.settlements)

                val now = referenceTimeProvider()
                val zoneId = zoneIdProvider()
                val currentMonthRange = com.naman.rupeeflow.domain.util.DatePeriodHelper.getMonthRange(
                    offset = 0,
                    referenceTime = now,
                    timeZone = java.util.TimeZone.getTimeZone(zoneId)
                )
                val summary = LedgerCalculator.computeFinancialSummary(
                    transactions = bundle.transactions,
                    friends = friendsWithLedger,
                    pendingCount = bundle.pendingList.size,
                    startOfMonth = currentMonthRange.startMillis,
                    now = now,
                    endOfMonthExclusive = currentMonthRange.endMillisExclusive,
                    zoneId = zoneId
                )

                // Weekly spending calculation starting strictly from Monday
                val (weeklySpending, weekLabel) = calculateWeeklySpending(bundle.transactions, offset)

                // Recent active transactions
                val recent = bundle.transactions
                    .filter { it.transactionStatus == TransactionStatus.ACTIVE }
                    .take(6)

                // Friends with outstanding non-zero balance
                val outstandingFriends = friendsWithLedger
                    .filter { it.netBalancePaise != 0L }
                    .sortedByDescending { kotlin.math.abs(it.netBalancePaise) }

                val rankedCategories = inputRankingRepository?.rankOptions("CATEGORY", bundle.categories) { it.id.toString() } ?: bundle.categories
                val rankedGroups = inputRankingRepository?.rankOptions("GROUP", groups) { it.id.toString() } ?: groups
                val rankedFriends = inputRankingRepository?.rankOptions("FRIEND", bundle.friends) { it.id.toString() } ?: bundle.friends

                val pendingUpiCount = bundle.transactions.count {
                    it.source == TransactionSource.UPI_INITIATED &&
                        it.transactionStatus == TransactionStatus.PENDING
                }

                OverviewUiState(
                    isLoading = false,
                    summary = summary,
                    weeklySpending = weeklySpending,
                    weekRangeLabel = weekLabel,
                    weekOffset = offset,
                    canNavigateNextWeek = offset < 0,
                    recentTransactions = recent,
                    friendsWithBalances = outstandingFriends,
                    pendingTransactions = bundle.pendingList,
                    pendingUpiPaymentsCount = pendingUpiCount,
                    categories = rankedCategories,
                    allFriends = rankedFriends,
                    friendGroups = rankedGroups,
                    expenseGroups = expGroups,
                    savingsSummary = savingsSummary
                )
            }.collect { state ->
                _uiState.value = state
            }
        }
    }

    fun createExpenseGroup(name: String) {
        viewModelScope.launch {
            expenseGroupRepository?.createExpenseGroup(name)
        }
    }

    private fun calculateWeeklySpending(transactions: List<Transaction>, offset: Int): Pair<List<DailySpending>, String> {
        val cal = Calendar.getInstance()
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
        val daysFromMonday = if (dayOfWeek == Calendar.SUNDAY) 6 else dayOfWeek - Calendar.MONDAY

        cal.add(Calendar.DAY_OF_YEAR, -daysFromMonday + (offset * 7))
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)

        val mondayStart = cal.timeInMillis

        val sundayCal = Calendar.getInstance().apply {
            timeInMillis = mondayStart
            add(Calendar.DAY_OF_YEAR, 6)
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }
        val sundayEnd = sundayCal.timeInMillis

        val dateFormat = java.text.SimpleDateFormat("dd MMM", java.util.Locale.getDefault())
        val rangeLabel = if (offset == 0) {
            "This Week (${dateFormat.format(java.util.Date(mondayStart))} - ${dateFormat.format(java.util.Date(sundayEnd))})"
        } else if (offset == -1) {
            "Last Week (${dateFormat.format(java.util.Date(mondayStart))} - ${dateFormat.format(java.util.Date(sundayEnd))})"
        } else {
            "${dateFormat.format(java.util.Date(mondayStart))} - ${dateFormat.format(java.util.Date(sundayEnd))}"
        }

        val days = mutableListOf<DailySpending>()
        val dayNames = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

        for (i in 0..6) {
            val dCal = Calendar.getInstance().apply {
                timeInMillis = mondayStart
                add(Calendar.DAY_OF_YEAR, i)
            }
            val startOfDay = dCal.timeInMillis
            val endOfDay = startOfDay + (24 * 60 * 60 * 1000L) - 1

            val dayTotal = transactions
                .filter {
                    it.transactionStatus == TransactionStatus.ACTIVE &&
                            it.transactionType == TransactionType.EXPENSE &&
                            it.transactionDate in startOfDay..endOfDay
                }
                .safeSumOf { it.userExpensePaise }

            val dayLabel = dayNames[i]
            val dateLabel = dateFormat.format(java.util.Date(startOfDay))
            days.add(DailySpending(startOfDay, dayLabel, dayTotal, dateLabel))
        }

        return Pair(days, rangeLabel)
    }

    fun previousWeek() {
        weekOffset.update { it - 1 }
    }

    fun nextWeek() {
        weekOffset.update { (it + 1).coerceAtMost(0) }
    }

    fun currentWeek() {
        weekOffset.value = 0
    }

    suspend fun getSuggestedCategoryForMerchant(merchant: String?): Category? {
        if (merchant.isNullOrBlank()) return null
        val prefCatId = merchantPreferenceRepository?.getSuggestedCategory(merchant)
        if (prefCatId != null && prefCatId > 0L) {
            val found = _uiState.value.categories.firstOrNull { it.id == prefCatId }
                ?: categoryRepository.getCategoryById(prefCatId)
            if (found != null) return found
        }
        val dbCatId = transactionRepository.getLatestCategoryForMerchant(merchant)
        if (dbCatId != null && dbCatId > 0L) {
            try {
                merchantPreferenceRepository?.recordMerchantCategory(merchant, dbCatId)
            } catch (_: Exception) {}
            return _uiState.value.categories.firstOrNull { it.id == dbCatId }
                ?: categoryRepository.getCategoryById(dbCatId)
        }
        return null
    }

    suspend fun getMerchantLatestLocation(merchant: String): TransactionLocation? {
        return transactionRepository.getLatestLocationByMerchant(merchant)
    }

    fun saveTransaction(transaction: Transaction) {
        viewModelScope.launch {
            transactionRepository.saveTransaction(transaction)
            val merchantToLearn = transaction.merchantName?.trim()?.ifBlank { null }
                ?: transaction.rawMerchant?.trim()?.ifBlank { null }
                ?: transaction.title.trim().takeIf { it.isNotBlank() }
            if (!merchantToLearn.isNullOrBlank() && transaction.categoryId > 0L) {
                try {
                    merchantPreferenceRepository?.recordMerchantCategory(merchantToLearn, transaction.categoryId)
                } catch (_: Exception) {}
            }
            inputRankingRepository?.let { ranking ->
                ranking.recordUsage("CATEGORY", transaction.categoryId.toString())
                ranking.recordUsage("PAYMENT_METHOD", transaction.paymentMethod.name)
                ranking.recordUsage("TRANSACTION_TYPE", transaction.transactionType.name)
                if (transaction.groupId != null) {
                    ranking.recordUsage("GROUP", transaction.groupId.toString())
                }
                if (transaction.paidByFriendId != null) {
                    ranking.recordUsage("FRIEND", transaction.paidByFriendId.toString())
                }
                transaction.participants.forEach { part ->
                    if (part.friendId != null) {
                        ranking.recordUsage("FRIEND", part.friendId.toString())
                    }
                }
            }
        }
    }

    fun toggleIgnore(transaction: Transaction) {
        viewModelScope.launch {
            val nextStatus = if (transaction.isIgnored) TransactionStatus.ACTIVE else TransactionStatus.IGNORED
            transactionRepository.updateTransactionStatus(transaction.id, nextStatus)
        }
    }

    fun duplicateTransaction(transaction: Transaction) {
        viewModelScope.launch {
            val copy = transaction.copy(
                id = 0,
                transactionDate = System.currentTimeMillis(),
                createdAt = System.currentTimeMillis()
            )
            transactionRepository.saveTransaction(copy)
        }
    }

    fun deleteTransaction(transaction: Transaction) {
        viewModelScope.launch {
            if (!transaction.billImagePath.isNullOrBlank()) {
                com.naman.rupeeflow.data.local.ImageStorageManager.deleteImage(transaction.billImagePath)
            }
            transactionRepository.deleteTransaction(transaction.id)
        }
    }

    fun recordSettlement(settlement: Settlement) {
        viewModelScope.launch {
            settlementRepository.recordSettlement(settlement)
        }
    }

    fun resolvePending(id: Long) {
        viewModelScope.launch {
            pendingTransactionRepository.resolvePendingTransaction(id)
        }
    }

    fun ignorePending(id: Long) {
        viewModelScope.launch {
            pendingTransactionRepository.ignorePendingTransaction(id)
        }
    }

    val upiSettlementManager = com.naman.rupeeflow.upi.UpiSettlementManager(
        settlementRepository = settlementRepository
    )

    fun updateFriend(friend: Friend) {
        viewModelScope.launch {
            try {
                friendRepository.updateFriend(friend)
            } catch (_: Exception) {}
        }
    }
}
