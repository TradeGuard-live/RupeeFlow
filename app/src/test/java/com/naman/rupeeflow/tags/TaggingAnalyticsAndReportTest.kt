package com.naman.rupeeflow.tags

import androidx.room.Room
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.CategoryEntity
import com.naman.rupeeflow.data.repository.CategoryRepositoryImpl
import com.naman.rupeeflow.data.repository.FriendRepositoryImpl
import com.naman.rupeeflow.data.repository.ReportDraftRepositoryImpl
import com.naman.rupeeflow.data.repository.SettlementRepositoryImpl
import com.naman.rupeeflow.data.repository.TagRepositoryImpl
import com.naman.rupeeflow.data.repository.TransactionRepositoryImpl
import com.naman.rupeeflow.domain.model.AnalyticsDateFilter
import com.naman.rupeeflow.domain.model.Category
import com.naman.rupeeflow.domain.model.PaymentMethod
import com.naman.rupeeflow.domain.model.ReportPeriodType
import com.naman.rupeeflow.domain.model.Transaction
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.model.TransactionType
import com.naman.rupeeflow.report.PdfReportGenerator
import com.naman.rupeeflow.report.ShadowPdfDocument
import com.naman.rupeeflow.ui.screens.analytics.AnalyticsViewModel
import com.naman.rupeeflow.ui.screens.report.ReportGeneratorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowPdfDocument::class])
class TaggingAnalyticsAndReportTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var database: RupeeFlowDatabase
    private lateinit var tagRepository: TagRepositoryImpl
    private lateinit var transactionRepository: TransactionRepositoryImpl
    private lateinit var categoryRepository: CategoryRepositoryImpl
    private lateinit var friendRepository: FriendRepositoryImpl
    private lateinit var settlementRepository: SettlementRepositoryImpl
    private lateinit var reportDraftRepository: ReportDraftRepositoryImpl

    private val zoneId = ZoneId.of("Asia/Kolkata")
    private val refNowMs = ZonedDateTime.of(2026, 12, 11, 14, 0, 0, 0, zoneId).toInstant().toEpochMilli()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            RupeeFlowDatabase::class.java
        ).allowMainThreadQueries().build()

        categoryRepository = CategoryRepositoryImpl(database.categoryDao())
        tagRepository = TagRepositoryImpl(database.tagDao(), database.transactionDao(), database)
        transactionRepository = TransactionRepositoryImpl(
            database.transactionDao(),
            database.categoryDao(),
            database.friendDao(),
            tagDao = database.tagDao()
        )
        friendRepository = FriendRepositoryImpl(database.friendDao())
        settlementRepository = SettlementRepositoryImpl(database.settlementDao(), database.friendDao())
        reportDraftRepository = ReportDraftRepositoryImpl(database.reportDraftDao())

        runBlocking {
            database.categoryDao().insertCategory(CategoryEntity(id = 1, name = "Food", iconName = "restaurant", colorHex = "#F97316", isDefault = true))
            tagRepository.ensureDefaultTags()
        }
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun tagCrudDuplicatesAndDeletingTagPreservesTransactionsAsUncategorized() = runBlocking {
        val allDefaults = tagRepository.getAllTagsList()
        assertTrue(allDefaults.any { it.name == "Hostel" })
        assertTrue(allDefaults.any { it.name == "Home" })

        val custom = tagRepository.createTag("Gym & Fitness", "#10B981")
        assertEquals("Gym & Fitness", custom.name)

        // Duplicate normalized name rejected
        try {
            tagRepository.createTag("  gym & fitness  ", "#EF4444")
            fail("Expected duplicate normalized tag to fail")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        val updated = tagRepository.updateTag(custom.id, "Fitness", "#3B82F6")
        assertEquals("Fitness", updated.name)
        assertEquals("#3B82F6", updated.colorHex)

        val txnId = transactionRepository.saveTransaction(
            Transaction(
                title = "Protein Shake",
                amountPaise = 45000L,
                categoryId = 1L,
                transactionDate = refNowMs,
                paymentMethod = PaymentMethod.UPI,
                transactionType = TransactionType.EXPENSE,
                tagId = updated.id
            )
        )
        val saved = transactionRepository.getAllTransactionsList().first { it.id == txnId }
        assertEquals(updated.id, saved.tagId)
        assertEquals("Fitness", saved.tag?.name)

        // Delete tag -> transaction stays intact as Uncategorized
        tagRepository.deleteTag(updated.id)
        val afterDelete = transactionRepository.getAllTransactionsList().first { it.id == txnId }
        assertEquals(45000L, afterDelete.amountPaise)
        assertEquals(TransactionStatus.ACTIVE, afterDelete.transactionStatus)
        assertNull(afterDelete.tagId)
        assertNull(afterDelete.tag)
    }

    @Test
    fun assigningOrChangingTagNeverAltersAmountDateOrStatus() = runBlocking {
        val tags = tagRepository.getAllTagsList()
        val hostel = tags.first { it.name == "Hostel" }
        val home = tags.first { it.name == "Home" }

        val txnId = transactionRepository.saveTransaction(
            Transaction(
                title = "Electricity",
                amountPaise = 120000L,
                categoryId = 1L,
                transactionDate = refNowMs,
                paymentMethod = PaymentMethod.UPI,
                transactionType = TransactionType.EXPENSE,
                tagId = hostel.id
            )
        )
        tagRepository.assignPrimaryTagToTransaction(txnId, home.id)

        val changed = transactionRepository.getAllTransactionsList().first { it.id == txnId }
        assertEquals(home.id, changed.tagId)
        assertEquals("Home", changed.tag?.name)
        assertEquals(120000L, changed.amountPaise)
        assertEquals(refNowMs, changed.transactionDate)
        assertEquals(TransactionStatus.ACTIVE, changed.transactionStatus)
    }

    @Test
    fun analyticsTagAndDateFiltersComputeExactMetricsWithoutMutatingTransactions() = runBlocking {
        val tags = tagRepository.getAllTagsList()
        val hostel = tags.first { it.name == "Hostel" }
        val home = tags.first { it.name == "Home" }

        val dec5 = ZonedDateTime.of(2026, 12, 5, 10, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val dec10 = ZonedDateTime.of(2026, 12, 10, 12, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val nov20 = ZonedDateTime.of(2026, 11, 20, 10, 0, 0, 0, zoneId).toInstant().toEpochMilli()

        transactionRepository.saveTransaction(
            Transaction(title = "Mess Dec", amountPaise = 300000L, categoryId = 1L, transactionDate = dec5, paymentMethod = PaymentMethod.UPI, transactionType = TransactionType.EXPENSE, tagId = hostel.id)
        )
        transactionRepository.saveTransaction(
            Transaction(title = "Hostel Laundry", amountPaise = 50000L, categoryId = 1L, transactionDate = dec10, paymentMethod = PaymentMethod.UPI, transactionType = TransactionType.EXPENSE, tagId = hostel.id)
        )
        transactionRepository.saveTransaction(
            Transaction(title = "Hostel Nov", amountPaise = 200000L, categoryId = 1L, transactionDate = nov20, paymentMethod = PaymentMethod.UPI, transactionType = TransactionType.EXPENSE, tagId = hostel.id)
        )
        transactionRepository.saveTransaction(
            Transaction(title = "Home Groceries", amountPaise = 150000L, categoryId = 1L, transactionDate = dec10, paymentMethod = PaymentMethod.CASH, transactionType = TransactionType.EXPENSE, tagId = home.id)
        )
        transactionRepository.saveTransaction(
            Transaction(title = "Misc Snack", amountPaise = 10000L, categoryId = 1L, transactionDate = dec10, paymentMethod = PaymentMethod.CASH, transactionType = TransactionType.EXPENSE, tagId = null)
        )

        val vm = AnalyticsViewModel(
            transactionRepository = transactionRepository,
            categoryRepository = categoryRepository,
            friendRepository = friendRepository,
            settlementRepository = settlementRepository,
            referenceTimeProvider = { refNowMs },
            zoneIdProvider = { zoneId },
            tagRepository = tagRepository
        )

        // 1. All Tags + This Month (Dec 2026): 3000 + 500 + 1500 + 100 = 5100 INR = 510000 paise
        vm.selectDateFilter(AnalyticsDateFilter.THIS_MONTH)
        vm.selectTagFilter(null)
        val allDec = vm.uiState.first { !it.isLoading }
        assertEquals(510000L, allDec.analyticsData.totalSpentPaise)
        assertEquals(4, allDec.analyticsData.transactionCount)
        assertTrue(allDec.analyticsData.tagBreakdown.any { it.displayName == "Uncategorized" })

        // 2. Hostel + This Month (Dec 2026): 3000 + 500 = 3500 INR = 350000 paise, avg = 175000, max = 300000, prev Nov = 200000 (+75%)
        vm.selectTagFilter(hostel.id)
        val hostelDec = vm.uiState.first { it.selectedTagFilterId == hostel.id }
        assertEquals(350000L, hostelDec.analyticsData.totalSpentPaise)
        assertEquals(2, hostelDec.analyticsData.transactionCount)
        assertEquals(175000L, hostelDec.analyticsData.averageTransactionPaise)
        assertEquals(300000L, hostelDec.analyticsData.highestTransactionPaise)
        assertEquals(200000L, hostelDec.analyticsData.previousPeriodSpentPaise)
        assertEquals(75.0f, hostelDec.analyticsData.percentageChangeVsPrevious, 0.5f)

        // 3. Uncategorized + Custom Dec 1..Dec 31
        val dec1 = LocalDate.of(2026, 12, 1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val dec31 = LocalDate.of(2026, 12, 31).atStartOfDay(zoneId).toInstant().toEpochMilli()
        vm.setCustomDateRange(dec1, dec31)
        vm.selectTagFilter(AnalyticsViewModel.UNCATEGORIZED_TAG_FILTER_ID)
        val uncatState = vm.uiState.first { it.selectedTagFilterId == AnalyticsViewModel.UNCATEGORIZED_TAG_FILTER_ID }
        assertEquals(10000L, uncatState.analyticsData.totalSpentPaise)
        assertEquals(1, uncatState.analyticsData.transactionCount)

        // Switching filters never mutated DB transactions
        assertEquals(5, transactionRepository.getAllTransactionsList().size)
    }

    @Test
    fun reportGeneratorTagFilterAndPdfIncludeAllOrSingleTagCleanly() = runBlocking {
        val tags = tagRepository.getAllTagsList()
        val hostel = tags.first { it.name == "Hostel" }
        val home = tags.first { it.name == "Home" }

        transactionRepository.saveTransaction(
            Transaction(title = "Hostel Room", amountPaise = 400000L, categoryId = 1L, transactionDate = refNowMs, paymentMethod = PaymentMethod.UPI, transactionType = TransactionType.EXPENSE, tagId = hostel.id)
        )
        transactionRepository.saveTransaction(
            Transaction(title = "Home Wifi", amountPaise = 99900L, categoryId = 1L, transactionDate = refNowMs, paymentMethod = PaymentMethod.UPI, transactionType = TransactionType.EXPENSE, tagId = home.id)
        )
        transactionRepository.saveTransaction(
            Transaction(title = "Bus Ticket", amountPaise = 5000L, categoryId = 1L, transactionDate = refNowMs, paymentMethod = PaymentMethod.CASH, transactionType = TransactionType.EXPENSE, tagId = null)
        )

        val reportVm = ReportGeneratorViewModel(
            transactionRepository = transactionRepository,
            categoryRepository = categoryRepository,
            reportDraftRepository = reportDraftRepository,
            tagRepository = tagRepository
        )
        reportVm.setPeriodType(ReportPeriodType.MONTHLY)
        reportVm.selectMonth(2026, 12)

        // All Tags includes Uncategorized + Hostel + Home
        val allState = reportVm.uiState.first { !it.isLoading }
        assertEquals(504900L, allState.totalExpensesPaise)
        assertEquals("All Tags", allState.selectedTagLabel)
        assertEquals(3, allState.tagBreakdown.size)

        // Single Tag = Hostel
        reportVm.selectTagFilter(hostel.id)
        val hostelReport = reportVm.uiState.first { it.selectedTagFilterId == hostel.id }
        assertEquals(400000L, hostelReport.totalExpensesPaise)
        assertEquals(1, hostelReport.includedTransactions.size)
        assertEquals("Hostel", hostelReport.selectedTagLabel)

        val context = RuntimeEnvironment.getApplication()
        reportVm.generatePdf(context)
        val pdfState = reportVm.uiState.first { it.generatedPdfFile != null }
        assertTrue(pdfState.generatedPdfFile!!.exists())
        assertTrue(pdfState.generatedPdfFile!!.length() > 0L)
    }
}
