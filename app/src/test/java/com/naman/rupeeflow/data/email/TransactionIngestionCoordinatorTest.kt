package com.naman.rupeeflow.data.email

import androidx.room.Room
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.PendingTransactionEntity
import com.naman.rupeeflow.domain.model.TransactionSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TransactionIngestionCoordinatorTest {
    private lateinit var database: RupeeFlowDatabase
    private lateinit var coordinator: TransactionIngestionCoordinator

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            RupeeFlowDatabase::class.java
        ).allowMainThreadQueries().build()
        coordinator = TransactionIngestionCoordinator(database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun sameReferenceFromSmsAndEmailIsInsertedOnlyOnce() = runBlocking {
        val now = System.currentTimeMillis()
        val smsId = coordinator.insertIfNew(pending("123456789012", TransactionSource.SMS, now))
        val emailId = coordinator.insertIfNew(pending("123456789012", TransactionSource.EMAIL, now + 1000))
        assertNotNull(smsId)
        assertNull(emailId)
        assertEquals(1, database.pendingTransactionDao().getAllDetectedTransactionsList().size)
    }

    @Test
    fun differentReferencesWithSameAmountAreBothRetained() = runBlocking {
        val now = System.currentTimeMillis()
        val first = coordinator.insertIfNew(pending("123456789012", TransactionSource.EMAIL, now))
        val second = coordinator.insertIfNew(pending("987654321098", TransactionSource.SMS, now + 1000))
        assertNotNull(first)
        assertNotNull(second)
        assertEquals(2, database.pendingTransactionDao().getAllDetectedTransactionsList().size)
    }

    @Test
    fun repeatedGmailMessageIsClaimedEvenWithoutReference() = runBlocking {
        val now = System.currentTimeMillis()
        val first = coordinator.insertIfNew(pending(null, TransactionSource.EMAIL, now), "gmail-message-1")
        val second = coordinator.insertIfNew(pending(null, TransactionSource.EMAIL, now), "gmail-message-1")
        assertNotNull(first)
        assertNull(second)
    }

    @Test
    fun sameReferenceAcrossGmailNotificationAndGmailApiSyncProducesSingleEntry() = runBlocking {
        val now = System.currentTimeMillis()
        val first = coordinator.ingestDetectedTransaction(
            pending = pending("445566778899", TransactionSource.NOTIFICATION, now),
            externalMessageId = null
        )
        val second = coordinator.ingestDetectedTransaction(
            pending = pending("445566778899", TransactionSource.EMAIL, now + 5000),
            externalMessageId = "gmail-msg-4455"
        )
        assertTrue(first is IngestionOutcome.InsertedPending)
        assertTrue(second is IngestionOutcome.DuplicateSkipped)
        assertEquals(1, database.pendingTransactionDao().getAllDetectedTransactionsList().size)
    }

    @Test
    fun incompleteNotificationWithoutUtrIsEnrichedWhenFullGmailEmailArrives() = runBlocking {
        val now = 1796500000000L
        val notifOutcome = coordinator.ingestDetectedTransaction(
            pending = pending(
                ref = null,
                source = TransactionSource.NOTIFICATION,
                time = now,
                merchant = "Swiggy"
            ),
            externalMessageId = null
        )
        assertTrue(notifOutcome is IngestionOutcome.InsertedPending)

        val emailOutcome = coordinator.ingestDetectedTransaction(
            pending = pending(
                ref = "998877665544",
                source = TransactionSource.EMAIL,
                time = now + 20_000L,
                merchant = "Swiggy"
            ),
            externalMessageId = "gmail-full-9988"
        )
        assertTrue(emailOutcome is IngestionOutcome.EnrichedExistingPending)
        val rows = database.pendingTransactionDao().getAllDetectedTransactionsList()
        assertEquals(1, rows.size)
        assertEquals("998877665544", rows.single().referenceNumber)
        assertEquals(TransactionSource.EMAIL, rows.single().source)
    }

    @Test
    fun twoDistinctSameAmountPurchasesWithoutUtrAcrossDifferentMerchantsAreBothRetained() = runBlocking {
        val now = 1796500000000L
        val first = coordinator.ingestDetectedTransaction(
            pending = pending(null, TransactionSource.EMAIL, now, merchant = "Cafe Coffee Day"),
            externalMessageId = "msg-ccd-1"
        )
        val second = coordinator.ingestDetectedTransaction(
            pending = pending(null, TransactionSource.EMAIL, now + 5000L, merchant = "Metro Rail"),
            externalMessageId = "msg-metro-2"
        )
        assertTrue(first is IngestionOutcome.InsertedPending)
        assertTrue(second is IngestionOutcome.InsertedPending)
        assertEquals(2, database.pendingTransactionDao().getAllDetectedTransactionsList().size)
    }

    @Test
    fun bankEmailReconcilesPendingUpiPaymentInPlaceWithoutDuplicatePendingOrTxn() = runBlocking {
        database.categoryDao().insertCategory(
            com.naman.rupeeflow.data.local.entity.CategoryEntity(
                id = 1L,
                name = "Food",
                iconName = "restaurant",
                colorHex = "#F97316",
                isDefault = true
            )
        )
        val txnRepo = com.naman.rupeeflow.data.repository.TransactionRepositoryImpl(
            database.transactionDao(),
            database.categoryDao(),
            database.friendDao()
        )
        val pendingRepo = com.naman.rupeeflow.data.repository.PendingTransactionRepositoryImpl(
            database.pendingTransactionDao()
        )
        val reconciler = com.naman.rupeeflow.upi.UpiPaymentReconciler(txnRepo, pendingRepo)

        val now = 1796500000000L
        val initiated = reconciler.initiatePayment(
            recipientUpiId = "swiggy@icici",
            recipientName = "Swiggy",
            amountPaise = 25000L,
            title = "Lunch",
            transactionDate = now
        )

        val emailOutcome = coordinator.ingestDetectedTransaction(
            pending = pending(
                ref = "776655443322",
                source = TransactionSource.EMAIL,
                time = now + 30_000L,
                merchant = "Swiggy"
            ),
            externalMessageId = "gmail-swiggy-upi",
            upiPaymentReconciler = reconciler
        )

        assertTrue(emailOutcome is IngestionOutcome.ReconciledUpiPayment)
        val updated = txnRepo.getTransactionById(initiated.transactionId)!!
        assertEquals(com.naman.rupeeflow.domain.model.TransactionStatus.ACTIVE, updated.transactionStatus)
        assertEquals("776655443322", updated.referenceNumber)
        assertTrue(updated.bankConfirmationArrived)
        assertEquals(TransactionSource.EMAIL.name, updated.reconciliationSource)
        assertEquals(0, database.pendingTransactionDao().getPendingTransactionsList().size)
        assertEquals(1, txnRepo.getAllTransactionsList().size)
    }

    private fun pending(
        ref: String?,
        source: TransactionSource,
        time: Long,
        merchant: String = "Merchant"
    ) = PendingTransactionEntity(
        detectedAmountPaise = 25000L,
        detectedBank = "HDFC Bank",
        detectedMerchant = merchant,
        referenceNumber = ref,
        upiReferenceNumber = ref,
        rawContent = "HDFC UPI Rs 250 to $merchant",
        timestamp = time,
        source = source
    )
}
