package com.naman.rupeeflow.upi

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.room.Room
import com.naman.rupeeflow.data.email.IngestionOutcome
import com.naman.rupeeflow.data.email.TransactionIngestionCoordinator
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.CategoryEntity
import com.naman.rupeeflow.data.local.entity.PendingTransactionEntity
import com.naman.rupeeflow.data.repository.CategoryRepository
import com.naman.rupeeflow.data.repository.CategoryRepositoryImpl
import com.naman.rupeeflow.data.repository.FriendRepositoryImpl
import com.naman.rupeeflow.data.repository.PendingTransactionRepository
import com.naman.rupeeflow.data.repository.PendingTransactionRepositoryImpl
import com.naman.rupeeflow.data.repository.SettlementRepositoryImpl
import com.naman.rupeeflow.data.repository.TransactionRepository
import com.naman.rupeeflow.data.repository.TransactionRepositoryImpl
import com.naman.rupeeflow.domain.model.TransactionSource
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.model.TransactionType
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
class UpiPaymentInitiationAndReconciliationTest {

    private lateinit var database: RupeeFlowDatabase
    private lateinit var transactionRepository: TransactionRepository
    private lateinit var pendingTransactionRepository: PendingTransactionRepository
    private lateinit var categoryRepository: CategoryRepository
    private lateinit var friendRepository: FriendRepositoryImpl
    private lateinit var settlementRepository: SettlementRepositoryImpl
    private lateinit var reconciler: UpiPaymentReconciler
    private lateinit var coordinator: TransactionIngestionCoordinator

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val testNow: Long = ZonedDateTime.of(2026, 12, 6, 11, 30, 0, 0, istZone).toInstant().toEpochMilli()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            RupeeFlowDatabase::class.java
        ).allowMainThreadQueries().build()

        transactionRepository = TransactionRepositoryImpl(
            transactionDao = database.transactionDao(),
            categoryDao = database.categoryDao(),
            friendDao = database.friendDao()
        )
        pendingTransactionRepository = PendingTransactionRepositoryImpl(database.pendingTransactionDao())
        categoryRepository = CategoryRepositoryImpl(database.categoryDao())
        friendRepository = FriendRepositoryImpl(database.friendDao())
        settlementRepository = SettlementRepositoryImpl(database.settlementDao(), database.friendDao())
        reconciler = UpiPaymentReconciler(transactionRepository, pendingTransactionRepository)
        coordinator = TransactionIngestionCoordinator(database)

        runBlocking {
            database.categoryDao().insertCategory(
                CategoryEntity(id = 1L, name = "Food", iconName = "restaurant", colorHex = "#F97316", isDefault = true)
            )
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun buildsValidStandardPaymentUriWithExpectedQueryParameters() {
        val uriString = UpiIntentBuilder.buildStandardPaymentUri(
            receiverUpiId = "Merchant@OKAXIS",
            receiverName = "Swiggy Food!!",
            amountPaise = 49950L,
            description = "Dinner order",
            transactionRef = "RF202612060001"
        )
        val uri = Uri.parse(uriString)
        assertEquals("upi", uri.scheme)
        assertEquals("pay", uri.host)
        assertEquals("merchant@okaxis", uri.getQueryParameter("pa"))
        assertEquals("Swiggy Food", uri.getQueryParameter("pn"))
        assertEquals("499.50", uri.getQueryParameter("am"))
        assertEquals("INR", uri.getQueryParameter("cu"))
        assertEquals("Dinner order", uri.getQueryParameter("tn"))
        // Local P2P tracking refs are never sent as `tr`
        assertNull(uri.getQueryParameter("tr"))
        assertNull(uri.getQueryParameter("mc"))

        val minimalUri = Uri.parse(
            UpiIntentBuilder.buildMinimalPaymentUri(
                receiverUpiId = "Merchant@OKAXIS",
                receiverName = "Swiggy Food!!",
                amountPaise = 49950L
            )
        )
        assertEquals("merchant@okaxis", minimalUri.getQueryParameter("pa"))
        assertEquals("499.50", minimalUri.getQueryParameter("am"))
        assertNull(minimalUri.getQueryParameter("tn"))
        assertNull(minimalUri.getQueryParameter("tr"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidUpiId() = runBlocking<Unit> {
        reconciler.initiatePayment(
            recipientUpiId = "not-a-valid-vpa",
            recipientName = "Test",
            amountPaise = 10000L,
            title = "Test"
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroOrNegativeAmount() = runBlocking<Unit> {
        reconciler.initiatePayment(
            recipientUpiId = "friend@okicici",
            recipientName = "Test",
            amountPaise = 0L,
            title = "Test"
        )
    }

    @Test
    fun initiatePaymentCreatesPendingTransactionWithUniqueInternalId_neverConfirmedOnUpiAppReturnAlone() = runBlocking {
        val first = reconciler.initiatePayment(
            recipientUpiId = "chai@okhdfcbank",
            recipientName = "Chai Point",
            amountPaise = 15000L,
            title = "Tea & Snacks",
            transactionDate = testNow
        )
        val second = reconciler.initiatePayment(
            recipientUpiId = "chai@okhdfcbank",
            recipientName = "Chai Point",
            amountPaise = 15000L,
            title = "Evening Tea",
            transactionDate = testNow + 1000L
        )
        assertNotEquals(first.internalTransactionId, second.internalTransactionId)

        val savedFirst = transactionRepository.getTransactionById(first.transactionId)!!
        assertEquals(TransactionStatus.PENDING, savedFirst.transactionStatus)
        assertEquals(TransactionSource.UPI_INITIATED, savedFirst.source)
        assertFalse(savedFirst.bankConfirmationArrived)

        // Simulate external UPI app returning RESULT_OK + Status=SUCCESS without bank SMS/email
        val callbackIntent = Intent().putExtra(
            "response",
            "txnId=TXN9988&responseCode=00&Status=SUCCESS&ApprovalRefNo=612398765432"
        )
        val afterCallback = reconciler.handleUpiActivityResult(
            transactionId = first.transactionId,
            resultCode = Activity.RESULT_OK,
            data = callbackIntent
        )

        assertEquals(TransactionStatus.PENDING, afterCallback.transactionStatus)
        assertFalse(afterCallback.bankConfirmationArrived)
        assertEquals("612398765432", afterCallback.upiReferenceNumber)
    }

    @Test
    fun marksFailedWhenUpiAppUnavailableAndCancelledWhenUserCancels() = runBlocking {
        val unavail = reconciler.initiatePayment("shopone@okaxis", "Shop One", 10000L, "Test A", transactionDate = testNow)
        val failedTxn = reconciler.markUpiAppUnavailable(unavail.transactionId)
        assertEquals(TransactionStatus.FAILED, failedTxn.transactionStatus)
        assertNotNull(failedTxn.upiFailureReason)

        val cancelInit = reconciler.initiatePayment("shoptwo@okaxis", "Shop Two", 20000L, "Test B", transactionDate = testNow)
        val cancelledTxn = reconciler.handleUpiActivityResult(
            cancelInit.transactionId,
            Activity.RESULT_CANCELED,
            Intent().putExtra("response", "Status=FAILURE&responseCode=ZA")
        )
        assertTrue(
            cancelledTxn.transactionStatus == TransactionStatus.CANCELLED ||
                cancelledTxn.transactionStatus == TransactionStatus.FAILED
        )
    }

    @Test
    fun authoritativeBankSmsReconcilesPendingPaymentInPlaceWithoutDuplicate() = runBlocking {
        val init = reconciler.initiatePayment(
            recipientUpiId = "swiggy@icici",
            recipientName = "Swiggy",
            amountPaise = 42000L,
            title = "Dinner",
            transactionDate = testNow
        )

        val smsOutcome = coordinator.ingestDetectedTransaction(
            pending = PendingTransactionEntity(
                detectedAmountPaise = 42000L,
                detectedType = TransactionType.EXPENSE,
                detectedBank = "HDFC Bank",
                detectedMerchant = "SWIGGY",
                referenceNumber = "511223344556",
                upiReferenceNumber = "511223344556",
                rawContent = "Amt Sent Rs.420.00 From HDFC Bank A/C *1234 To SWIGGY Ref 511223344556",
                timestamp = testNow + 15_000L,
                source = TransactionSource.SMS
            ),
            upiPaymentReconciler = reconciler
        )

        assertTrue(smsOutcome is IngestionOutcome.ReconciledUpiPayment)
        val allTxns = transactionRepository.getAllTransactionsList()
        assertEquals(1, allTxns.size)
        val confirmed = allTxns.single()
        assertEquals(init.transactionId, confirmed.id)
        assertEquals(TransactionStatus.ACTIVE, confirmed.transactionStatus)
        assertTrue(confirmed.bankConfirmationArrived)
        assertEquals(TransactionSource.SMS.name, confirmed.reconciliationSource)
        assertEquals("511223344556", confirmed.referenceNumber)
        assertEquals(0, pendingTransactionRepository.getPendingTransactionsList().size)
    }

    @Test
    fun retryReconciliationMatchesAlreadyArrivedBankAlertAndManualConfirmWorksWithoutDuplicate() = runBlocking {
        val init = reconciler.initiatePayment(
            recipientUpiId = "metro@sbi",
            recipientName = "Metro Card",
            amountPaise = 30000L,
            title = "Metro Recharge",
            transactionDate = testNow
        )
        // UPI app returned SUCCESS with reference hint, still pending
        reconciler.handleUpiActivityResult(
            init.transactionId,
            Activity.RESULT_OK,
            Intent().putExtra("response", "Status=SUCCESS&ApprovalRefNo=700112233445")
        )
        // Bank alert was ingested earlier via pending notification store
        pendingTransactionRepository.addPendingTransaction(
            com.naman.rupeeflow.domain.model.PendingTransaction(
                detectedAmountPaise = 30000L,
                detectedType = TransactionType.EXPENSE,
                detectedMerchant = "Metro Card",
                referenceNumber = "700112233445",
                upiReferenceNumber = "700112233445",
                rawContent = "Paid Rs 300 to Metro Card UTR 700112233445",
                timestamp = testNow + 5_000L,
                source = TransactionSource.EMAIL
            )
        )

        val retried = reconciler.retryReconciliation(init.transactionId)
        assertNotNull(retried)
        assertEquals(TransactionStatus.ACTIVE, retried!!.transactionStatus)
        assertEquals(TransactionSource.EMAIL.name, retried.reconciliationSource)
        assertEquals(1, transactionRepository.getAllTransactionsList().size)

        // Manual confirm on another unverified pending payment
        val manualInit = reconciler.initiatePayment(
            recipientUpiId = "shop@ybl",
            recipientName = "Local Shop",
            amountPaise = 12000L,
            title = "Groceries",
            transactionDate = testNow + 60_000L
        )
        val manuallyConfirmed = reconciler.confirmManually(manualInit.transactionId, "UTR999888777666")
        assertEquals(TransactionStatus.ACTIVE, manuallyConfirmed.transactionStatus)
        assertEquals("UTR999888777666", manuallyConfirmed.referenceNumber)
        assertEquals(2, transactionRepository.getAllTransactionsList().size)
    }

    @Test
    fun pendingFailedAndCancelledUpiPaymentsAreExcludedFromOverviewTotals() = runBlocking {
        val overviewVm = OverviewViewModel(
            transactionRepository = transactionRepository,
            friendRepository = friendRepository,
            settlementRepository = settlementRepository,
            pendingTransactionRepository = pendingTransactionRepository,
            categoryRepository = categoryRepository,
            referenceTimeProvider = { testNow },
            zoneIdProvider = { istZone }
        )

        val p1 = reconciler.initiatePayment("p1@okaxis", "P1", 50000L, "Pending", transactionDate = testNow)
        val p2 = reconciler.initiatePayment("p2@okaxis", "P2", 60000L, "Failed", transactionDate = testNow)
        reconciler.markUpiAppUnavailable(p2.transactionId)
        val p3 = reconciler.initiatePayment("p3@okaxis", "P3", 70000L, "Cancelled", transactionDate = testNow)
        reconciler.cancelPayment(p3.transactionId)

        val stateBeforeConfirm = overviewVm.uiState.first { !it.isLoading && it.pendingUpiPaymentsCount == 1 }
        assertEquals(0L, stateBeforeConfirm.summary.totalExpenseThisMonthPaise)
        assertEquals(0, stateBeforeConfirm.summary.transactionCount)

        // Confirm only p1 via authoritative email
        reconciler.reconcileIncomingBankTransaction(
            amountPaise = 50000L,
            type = TransactionType.EXPENSE,
            referenceNumber = "887766554433",
            upiReferenceNumber = "887766554433",
            merchantOrPayee = "P1",
            senderUpiId = null,
            accountLast4 = "1234",
            timestamp = testNow + 10_000L,
            rawContent = "Debited Rs 500",
            source = TransactionSource.EMAIL
        )

        val stateAfterConfirm = overviewVm.uiState.first {
            !it.isLoading && it.summary.totalExpenseThisMonthPaise == 50000L
        }
        assertEquals(0, stateAfterConfirm.pendingUpiPaymentsCount)
        assertEquals(1, stateAfterConfirm.summary.transactionCount)
        assertEquals(TransactionStatus.PENDING, TransactionStatus.PENDING)
        assertEquals(p1.transactionId, transactionRepository.getAllTransactionsList().first { it.transactionStatus == TransactionStatus.ACTIVE }.id)
    }
}
