package com.naman.rupeeflow.security

import android.net.Uri
import androidx.room.Room
import com.naman.rupeeflow.data.email.*
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.*
import com.naman.rupeeflow.data.repository.*
import com.naman.rupeeflow.data.sms.SmsParser
import com.naman.rupeeflow.domain.model.*
import com.naman.rupeeflow.upi.PaymentLinkManager
import com.naman.rupeeflow.upi.UpiPaymentReconciler
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ComprehensiveHardeningTest {
    private lateinit var db: RupeeFlowDatabase
    private lateinit var backup: BackupRestoreRepository
    private lateinit var savings: SavingsGoalRepositoryImpl
    private val context get() = RuntimeEnvironment.getApplication()

    @Before fun setup(): Unit = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, RupeeFlowDatabase::class.java).allowMainThreadQueries().build()
        val categories = CategoryRepositoryImpl(db.categoryDao())
        val friends = FriendRepositoryImpl(db.friendDao())
        val transactions = TransactionRepositoryImpl(db.transactionDao(), db.categoryDao(), db.friendDao())
        backup = BackupRestoreRepository(db, transactions, friends,
            SettlementRepositoryImpl(db.settlementDao(), db.friendDao()), categories, context = context)
        savings = SavingsGoalRepositoryImpl(db.savingsGoalDao(), db.savingsEntryDao(), db)
        db.categoryDao().insertCategory(CategoryEntity(1, "Food", "restaurant", "#000000"))
    }
    @After fun close() { db.close() }

    private fun detection(type: TransactionType = TransactionType.EXPENSE, ref: String? = "123456789012") =
        PendingTransactionEntity(detectedAmountPaise = 10000, detectedType = type,
            detectedMerchant = "Cafe", referenceNumber = ref, upiReferenceNumber = ref,
            rawContent = "$type Cafe 100.00", timestamp = 1796500000000L, source = TransactionSource.SMS)

    @Test fun refundSharingOriginalReferenceIsRetained() = runBlocking {
        val gate = TransactionIngestionCoordinator(db)
        assertNotNull(gate.insertIfNew(detection()))
        assertNotNull(gate.insertIfNew(detection(TransactionType.REFUND)))
        assertNull(gate.insertIfNew(detection(TransactionType.REFUND).copy(source = TransactionSource.EMAIL)))
        assertEquals(2, db.pendingTransactionDao().getAllDetectedTransactionsList().size)
    }

    @Test fun referenceWithDifferentAmountIsNotSilentlyDiscarded() = runBlocking {
        val gate = TransactionIngestionCoordinator(db)
        gate.insertIfNew(detection())
        assertNotNull(gate.insertIfNew(detection().copy(detectedAmountPaise = 5000)))
    }

    @Test fun activeDebitDoesNotSuppressUnreferencedRefund() = runBlocking {
        val incoming = detection(TransactionType.REFUND, null)
        db.transactionDao().insertTransactionEntity(TransactionEntity(title = "Cafe", amountPaise = 10000,
            categoryId = 1, transactionDate = incoming.timestamp, merchantName = "Cafe"))
        assertNotNull(TransactionIngestionCoordinator(db).insertIfNew(incoming))
    }

    @Test fun concurrentSourcesClaimReferenceExactlyOnce() = runBlocking {
        val gate = TransactionIngestionCoordinator(db)
        coroutineScope { (1..20).map { async(Dispatchers.IO) { gate.insertIfNew(detection()) } }.awaitAll() }
        assertEquals(1, db.pendingTransactionDao().getAllDetectedTransactionsList().size)
    }

    @Test fun reconciliationFailureRollsBackClaimsSoRetryCanSucceed() = runBlocking {
        val gate = TransactionIngestionCoordinator(db)
        val broken = mock(UpiPaymentReconciler::class.java) { throw IllegalStateException("Injected storage failure") }
        try {
            gate.ingestDetectedTransaction(detection(), "message", upiPaymentReconciler = broken)
            fail("Failure must propagate, not commit a half-reconciled posting")
        } catch (_: IllegalStateException) { }
        assertNotNull(gate.insertIfNew(detection(), "message"))
    }

    @Test fun cancellationRollsBackClaims() = runBlocking {
        val gate = TransactionIngestionCoordinator(db)
        val cancelled = mock(UpiPaymentReconciler::class.java) { throw CancellationException("Injected cancellation") }
        try {
            gate.ingestDetectedTransaction(detection(), "cancelled-message", upiPaymentReconciler = cancelled)
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
        assertNotNull(gate.insertIfNew(detection(), "cancelled-message"))
    }

    @Test fun concurrentSavingsDepositsKeepHistoryAndBalanceConsistent() = runBlocking {
        val id = savings.createGoal("Emergency", 100000)
        coroutineScope { (1..20).map { async(Dispatchers.IO) { savings.addDeposit(id, 100, 1, "Deposit") } }.awaitAll() }
        assertEquals(2000L, savings.getGoalByIdSync(id)!!.currentSavedPaise)
        assertEquals(2000L, savings.getEntriesForGoalList(id).sumOf { it.amountPaise })
    }

    @Test fun racingWithdrawalsCannotOverdrawSavings() = runBlocking {
        val id = savings.createGoal("Emergency", 100000, 10000)
        val results = coroutineScope { (1..2).map { async(Dispatchers.IO) {
            runCatching { savings.withdraw(id, 10000, 1, "Withdrawal") }.isSuccess
        } }.awaitAll() }
        assertEquals(1, results.count { it })
        assertEquals(0L, savings.getGoalByIdSync(id)!!.currentSavedPaise)
        assertEquals(2, savings.getEntriesForGoalList(id).size)
    }

    @Test fun overflowDepositDoesNotLeaveHistoryEntry() = runBlocking {
        val id = savings.createGoal("Emergency", Long.MAX_VALUE, Long.MAX_VALUE - 1)
        try { savings.addDeposit(id, 2, 1, "Overflow"); fail("Overflow must fail") } catch (_: ArithmeticException) { }
        assertEquals(1, savings.getEntriesForGoalList(id).size)
        assertEquals(Long.MAX_VALUE - 1, savings.getGoalByIdSync(id)!!.currentSavedPaise)
    }

    @Test fun oversizedBankInputIsRejectedBeforeParsing() {
        val parsed = SmsParser.parse("HDFC INR 100 debited " + "x".repeat(SmsParser.MAX_MESSAGE_CHARS))
        assertFalse(parsed.isValidTransaction)
        assertEquals("MESSAGE_TOO_LARGE", parsed.rejectionReason)
        assertTrue(parsed.rawBody.isEmpty())
    }

    private fun validLink() = PaymentLinkManager.buildPaymentLinkUrl("rf_abcdefghijklmnop", "alice@upi", "Alice", 10000, "Lunch")
    @Test fun conflictingAndDeceptivePaymentLinksAreRejected() {
        val link = validLink()
        val base = PaymentLinkManager.getConfiguredBaseUrl()
        val bad = listOf(link + "&pa=attacker@upi", link + "&%61m=1", link + "&exp=bad",
            link.replace(base, base + "-attacker"), link.replace("https://", "https://alice@"),
            link + "#ignored", link.replace("am=100.00", "am=1e2"),
            link.replace("am=100.00", "am=100.001"), link.replace("exp=", "exp=invalid"))
        for (candidate in bad) assertNull(candidate, PaymentLinkManager.parsePaymentLink(Uri.parse(candidate)))
        assertNotNull(PaymentLinkManager.parsePaymentLink(Uri.parse(link)))
    }

    @Test fun encodedNoteDoesNotBecomeAnotherPaymentParameter() {
        val url = PaymentLinkManager.buildPaymentLinkUrl("rf_abcdefghijklmnop", "alice@upi", "Alice", 10000, "Lunch & am=1")
        val parsed = PaymentLinkManager.parsePaymentLink(Uri.parse(url))!!
        assertEquals(10000L, parsed.amountPaise)
        assertEquals("Lunch & am=1", parsed.title)
    }

    @Test fun futureBackupVersionIsRejectedWithoutMutation() = runBlocking {
        val root = JSONObject(backup.exportToJson()).put("version", 999)
        assertFalse(backup.inspectBackup(root.toString()).isValid)
        assertFalse(backup.restoreFromJson(root.toString()))
        assertEquals("Food", db.categoryDao().getCategoryById(1)!!.name)
    }

    @Test fun backupRetainsTagsRequestsAndIngestionTombstones() = runBlocking {
        db.tagDao().insertTag(TagEntity(id = 1, name = "Holiday", normalizedName = "holiday"))
        db.transactionIngestionKeyDao().claim(TransactionIngestionKeyEntity("GMAIL:already-seen"))
        db.paymentRequestDao().upsert(PaymentRequestEntity(requestId = "rf_abcdefghijklmnop", receiverName = "Alice",
            receiverUpiId = "alice@upi", amountPaise = 10000, title = "Lunch", paymentUrl = validLink()))
        val json = backup.exportToJson()
        assertTrue(json.contains("transaction_items"))
        assertTrue(json.contains("report_drafts"))
        db.clearAllTables() // Isolated in-memory test database only.
        assertTrue(backup.restoreFromJson(json))
        assertEquals("Holiday", db.tagDao().getTagById(1)!!.name)
        assertNotNull(db.paymentRequestDao().getByRequestId("rf_abcdefghijklmnop"))
        assertEquals(-1L, db.transactionIngestionKeyDao().claim(TransactionIngestionKeyEntity("GMAIL:already-seen")))
    }

    @Test fun corruptLastTableRollsBackEarlierTableChanges() = runBlocking {
        val root = JSONObject(backup.exportToJson())
        root.getJSONArray("categories").getJSONObject(0).put("name", "Should roll back")
        root.getJSONArray("payment_requests").put(JSONObject().put("requestId", "broken"))
        assertFalse(backup.restoreFromJson(root.toString()))
        assertEquals("Food", db.categoryDao().getCategoryById(1)!!.name)
    }

    @Test fun legacyImportedAttachmentCannotReferencePrivatePreferences() = runBlocking {
        val root = JSONObject().put("version", 5).put("appName", "RupeeFlow")
        root.put("friends", org.json.JSONArray().put(JSONObject().put("id", 1).put("name", "Alice")
            .put("profileImagePath", File(context.filesDir, "datastore/rupeeflow_preferences.preferences_pb").path)))
        assertTrue(backup.restoreFromJson(root.toString()))
        assertNull(db.friendDao().getFriendById(1)!!.profileImagePath)
    }

    @Test fun parentUpsertPreservesExistingChildRecords() = runBlocking {
        val id = savings.createGoal("Emergency", 100000, 500)
        val goal = db.savingsGoalDao().getGoalById(id)!!
        db.savingsGoalDao().insertGoal(goal.copy(name = "Renamed"))
        assertEquals(1, db.savingsEntryDao().getEntriesForGoalList(id).size)
    }

    @Test fun gmailFailureClassificationDistinguishesQuotaFromRevocation() {
        assertEquals(GmailSyncPolicy.Failure.RETRY, GmailSyncPolicy.classify(403, setOf("rateLimitExceeded")))
        assertEquals(GmailSyncPolicy.Failure.REAUTHORIZE, GmailSyncPolicy.classify(401))
        assertEquals(GmailSyncPolicy.Failure.RETRY, GmailSyncPolicy.classify(503))
        assertEquals(GmailSyncPolicy.Failure.PERMANENT, GmailSyncPolicy.classify(404))
    }
    @Test fun invalidSnapshotTransactionStateCannotBecomeActive() = runBlocking {
        db.transactionDao().insertTransactionEntity(TransactionEntity(title = "Cafe", amountPaise = 10000,
            categoryId = 1, transactionDate = 1))
        val root = JSONObject(backup.exportToJson())
        root.getJSONArray("categories").getJSONObject(0).put("name", "Changed")
        root.getJSONArray("transactions").getJSONObject(0).put("transactionStatus", "CORRUPTED")
        assertFalse(backup.restoreFromJson(root.toString()))
        assertEquals("Food", db.categoryDao().getCategoryById(1)!!.name)
    }

    @Test fun invalidPaymentStateCannotBecomeSuccessful() = runBlocking {
        db.paymentRequestDao().upsert(PaymentRequestEntity(requestId = "rf_abcdefghijklmnop", receiverName = "Alice",
            receiverUpiId = "alice@upi", amountPaise = 10000, title = "Lunch", paymentUrl = validLink()))
        val root = JSONObject(backup.exportToJson())
        root.getJSONArray("payment_requests").getJSONObject(0).put("status", "SUCESS")
        assertFalse(backup.restoreFromJson(root.toString()))
        assertEquals(SettlementPaymentStatus.CREATED, db.paymentRequestDao().getByRequestId("rf_abcdefghijklmnop")!!.status)
    }

    @Test fun invalidLegacySavingsDirectionIsRejected() = runBlocking {
        val id = savings.createGoal("Emergency", 100000, 500)
        val root = JSONObject(backup.exportToJson()).put("version", 5)
        root.remove("format")
        root.getJSONArray("savings_entries").getJSONObject(0).put("entryType", "WITHDRAWL")
        assertFalse(backup.restoreFromJson(root.toString()))
        assertEquals(500L, savings.getGoalByIdSync(id)!!.currentSavedPaise)
    }

    @Test fun invalidSnapshotBooleanRollsBackAllChanges() = runBlocking {
        val root = JSONObject(backup.exportToJson())
        root.getJSONArray("categories").getJSONObject(0).put("isDefault", 2).put("name", "Changed")
        assertFalse(backup.restoreFromJson(root.toString()))
        assertEquals("Food", db.categoryDao().getCategoryById(1)!!.name)
    }

    @Test fun deletingSpentDepositRollsBackHistoryAndBalance() = runBlocking {
        val id = savings.createGoal("Emergency", 100000, 500)
        val deposit = savings.getEntriesForGoalList(id).single()
        savings.withdraw(id, 400, 1, "Withdrawal")
        try { savings.deleteEntry(deposit.id, id); fail("Cannot delete a spent deposit") }
        catch (_: IllegalArgumentException) { }
        assertEquals(100L, savings.getGoalByIdSync(id)!!.currentSavedPaise)
        assertEquals(2, savings.getEntriesForGoalList(id).size)
    }

    @Test fun editingDepositBeyondLongRangeRollsBack() = runBlocking {
        val id = savings.createGoal("Emergency", Long.MAX_VALUE, 500)
        savings.addDeposit(id, 100, 1, "Second")
        val entry = savings.getEntriesForGoalList(id).first()
        try { savings.updateEntry(entry.copy(amountPaise = Long.MAX_VALUE)); fail("Overflow must fail") }
        catch (_: ArithmeticException) { }
        assertEquals(600L, savings.getGoalByIdSync(id)!!.currentSavedPaise)
        assertEquals(600L, savings.getEntriesForGoalList(id).sumOf { it.amountPaise })
    }

    @Test fun trustedEvidenceAfterPreviewReconcilesOneLedgerAndOneAuditRow() = runBlocking {
        val gate = TransactionIngestionCoordinator(db)
        val incoming = detection()
        val id = db.transactionDao().insertTransactionEntity(TransactionEntity(title = "Cafe", amountPaise = 10000,
            categoryId = 1, transactionDate = incoming.timestamp, transactionStatus = TransactionStatus.PENDING,
            upiReferenceNumber = incoming.upiReferenceNumber))
        gate.ingestDetectedTransaction(incoming.copy(source = TransactionSource.NOTIFICATION, locationLabel = "Preserved location"), allowAutomaticReconciliation = false)
        val reconciler = UpiPaymentReconciler(TransactionRepositoryImpl(db.transactionDao(), db.categoryDao(), db.friendDao()))
        val outcome = gate.ingestDetectedTransaction(incoming, "trusted-message", upiPaymentReconciler = reconciler)
        assertTrue(outcome is com.naman.rupeeflow.data.email.IngestionOutcome.ReconciledUpiPayment)
        assertEquals(id, (outcome as com.naman.rupeeflow.data.email.IngestionOutcome.ReconciledUpiPayment).transactionId)
        val rows = db.pendingTransactionDao().getAllDetectedTransactionsList()
        assertEquals(1, rows.size)
        assertEquals(PendingStatus.RESOLVED, rows.single().status)
        assertEquals("Preserved location", rows.single().locationLabel)
        gate.ingestDetectedTransaction(incoming.copy(source = TransactionSource.EMAIL), "other-message", upiPaymentReconciler = reconciler)
        assertEquals(1, db.pendingTransactionDao().getAllDetectedTransactionsList().size)
        assertEquals(TransactionStatus.ACTIVE, db.transactionDao().findByUpiReferenceNumber(incoming.upiReferenceNumber!!)!!.transactionStatus)
    }

    @Test fun terminalPreviewCannotTriggerAnotherReconciliation() = runBlocking {
        val gate = TransactionIngestionCoordinator(db)
        val id = gate.insertIfNew(detection())!!
        val mustNotRun = mock(UpiPaymentReconciler::class.java) { throw AssertionError("Terminal record must not reconcile") }
        for (status in listOf(PendingStatus.IGNORED, PendingStatus.RESOLVED)) {
            db.pendingTransactionDao().updateStatus(id, status)
            gate.ingestDetectedTransaction(detection(), upiPaymentReconciler = mustNotRun)
            assertEquals(status, db.pendingTransactionDao().getById(id)!!.status)
        }
    }

    @Test fun untrustedRepeatCannotUpgradePreview() = runBlocking {
        val gate = TransactionIngestionCoordinator(db)
        gate.insertIfNew(detection())
        val mustNotRun = mock(UpiPaymentReconciler::class.java) { throw AssertionError("Untrusted evidence must not reconcile") }
        gate.ingestDetectedTransaction(detection(), upiPaymentReconciler = mustNotRun, allowAutomaticReconciliation = false)
        assertEquals(PendingStatus.PENDING, db.pendingTransactionDao().getAllDetectedTransactionsList().single().status)
    }

    @Test fun previewUpgradeFailurePreservesRetryAndOriginalRow() = runBlocking {
        val gate = TransactionIngestionCoordinator(db)
        val id = gate.insertIfNew(detection())!!
        val broken = mock(UpiPaymentReconciler::class.java) { throw IllegalStateException("Storage failure") }
        repeat(2) {
            try {
                gate.ingestDetectedTransaction(detection(), "retry-upgrade", upiPaymentReconciler = broken)
                fail("Failure must propagate on each retry")
            } catch (_: IllegalStateException) { }
        }
        assertEquals(PendingStatus.PENDING, db.pendingTransactionDao().getById(id)!!.status)
        assertEquals(1, db.pendingTransactionDao().getAllDetectedTransactionsList().size)
    }

    @Test fun ambiguousPreviewsCannotAutoReconcile() = runBlocking {
        val gate = TransactionIngestionCoordinator(db)
        gate.insertIfNew(detection())
        db.pendingTransactionDao().insert(detection())
        val mustNotRun = mock(UpiPaymentReconciler::class.java) { throw AssertionError("Ambiguous previews must not reconcile") }
        gate.ingestDetectedTransaction(detection(), upiPaymentReconciler = mustNotRun)
        assertTrue(db.pendingTransactionDao().getAllDetectedTransactionsList().all { it.status == PendingStatus.PENDING })
    }

    @Test fun activeLedgerPostingPreventsPreviewReconciliation() = runBlocking {
        val gate = TransactionIngestionCoordinator(db)
        val incoming = detection()
        gate.insertIfNew(incoming)
        db.transactionDao().insertTransactionEntity(TransactionEntity(title = "Cafe", amountPaise = 10000,
            categoryId = 1, transactionDate = incoming.timestamp, upiReferenceNumber = incoming.upiReferenceNumber))
        val mustNotRun = mock(UpiPaymentReconciler::class.java) { throw AssertionError("Existing ledger posting must not reconcile again") }
        gate.ingestDetectedTransaction(incoming, upiPaymentReconciler = mustNotRun)
        assertEquals(1, db.pendingTransactionDao().getAllDetectedTransactionsList().size)
    }

}
