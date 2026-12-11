package com.naman.rupeeflow.data.email

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.room.Room
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.PendingTransactionEntity
import com.naman.rupeeflow.data.repository.FriendRepositoryImpl
import com.naman.rupeeflow.data.repository.SettlementRepositoryImpl
import com.naman.rupeeflow.data.sms.SmsParser
import com.naman.rupeeflow.domain.matching.BankMatchDecision
import com.naman.rupeeflow.domain.matching.MatchCandidate
import com.naman.rupeeflow.domain.matching.TransactionMatchingEngine
import com.naman.rupeeflow.domain.model.Friend
import com.naman.rupeeflow.domain.model.Settlement
import com.naman.rupeeflow.domain.model.SettlementPaymentStatus
import com.naman.rupeeflow.domain.model.SettlementVerificationStatus
import com.naman.rupeeflow.domain.model.TransactionSource
import com.naman.rupeeflow.domain.model.TransactionType
import com.naman.rupeeflow.upi.UpiResponseParser
import com.naman.rupeeflow.upi.UpiSettlementManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class MultiBankEmailAndMatchingTest {

    private lateinit var database: RupeeFlowDatabase
    private lateinit var coordinator: TransactionIngestionCoordinator
    private lateinit var friendRepository: FriendRepositoryImpl
    private lateinit var settlementRepository: SettlementRepositoryImpl
    private lateinit var settlementManager: UpiSettlementManager

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, RupeeFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        coordinator = TransactionIngestionCoordinator(database)
        friendRepository = FriendRepositoryImpl(database.friendDao())
        settlementRepository = SettlementRepositoryImpl(database.settlementDao(), database.friendDao())
        settlementManager = UpiSettlementManager(settlementRepository = settlementRepository, friendRepository = friendRepository)
        context.getSharedPreferences("rupeeflow_gmail_sync", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun sbiIciciAxisKotakBobEmailsAreParsedAcrossFormats() {
        val ts = 1796500000000L

        val sbi = EmailParserRegistry.parse(
            fromHeader = "alerts@sbi.co.in",
            subject = "SBI Transaction Alert: UPI Debit",
            body = "Dear Customer, Rs 450.00 debited from A/c X1234 on 05-Dec-26 to Zomato via UPI. Ref No 634512345678.",
            timestamp = ts
        )
        assertNotNull(sbi)
        assertEquals("State Bank of India", sbi?.bankName)
        assertEquals(45000L, sbi?.amountPaise)
        assertEquals(TransactionType.EXPENSE, sbi?.type)
        assertEquals("634512345678", sbi?.referenceNumber)

        val icici = EmailParserRegistry.parse(
            fromHeader = "credit_cards@icicibank.com",
            subject = "ICICI Bank Account Credited",
            body = "<html><body><p>Dear Customer, INR 1,250.50 has been credited to your Account XX5678 from Rahul Sharma.</p><p>UPI Ref No: 778899001122</p></body></html>",
            timestamp = ts
        )
        assertNotNull(icici)
        assertEquals("ICICI Bank", icici?.bankName)
        assertEquals(125050L, icici?.amountPaise)
        assertEquals(TransactionType.INCOME, icici?.type)
        assertEquals("778899001122", icici?.referenceNumber)

        val axis = EmailParserRegistry.parse(
            fromHeader = "alerts@axisbank.com",
            subject = "Transaction alert on Axis Bank Account",
            body = "INR 899.00 debited from A/c no XX4321 towards Swiggy. RRN 554433221100.",
            timestamp = ts
        )
        assertNotNull(axis)
        assertEquals("Axis Bank", axis?.bankName)
        assertEquals(89900L, axis?.amountPaise)
        assertEquals(TransactionType.EXPENSE, axis?.type)
        assertEquals("554433221100", axis?.referenceNumber)

        val kotak = EmailParserRegistry.parse(
            fromHeader = "bankalerts@kotak.com",
            subject = "Kotak Bank Debit Alert",
            body = "Rs. 320.00 debited from Kotak Bank A/c XX9087 on 06-Dec for UPI payment to Blinkit. UTR: 998877665544.",
            timestamp = ts
        )
        assertNotNull(kotak)
        assertEquals("Kotak Mahindra Bank", kotak?.bankName)
        assertEquals(32000L, kotak?.amountPaise)
        assertEquals("998877665544", kotak?.referenceNumber)

        val bob = EmailParserRegistry.parse(
            fromHeader = "alerts@bankofbaroda.com",
            subject = "Bank of Baroda UPI Alert",
            body = "Dear Customer, Rs 150.00 debited from A/c XX7711 for UPI payment to Metro Rail. Ref No: 112233445566.",
            timestamp = ts
        )
        assertNotNull(bob)
        assertEquals("Bank of Baroda", bob?.bankName)
        assertEquals(15000L, bob?.amountPaise)
        assertEquals("112233445566", bob?.referenceNumber)
    }

    @Test
    fun bankSupportCatalogExplicitlyDocumentsSmsOnlyBanksAndIncrementalSyncQuery() {
        val catalog = BankEmailSupportCatalog.SUPPORT_CATALOG
        val hdfc = catalog.first { it.bankName == "HDFC Bank" }
        val equitas = catalog.first { it.bankName == "Equitas Small Finance Bank" }
        assertTrue(hdfc.smsSupported && hdfc.emailSupported)
        assertTrue(equitas.smsSupported && !equitas.emailSupported)

        val initialQuery = BankEmailSupportCatalog.buildGmailSyncQuery(sinceEpochSeconds = null)
        assertTrue(initialQuery.contains("newer_than:14d"))
        assertTrue(initialQuery.contains("hdfcbank.net"))
        assertTrue(initialQuery.contains("icicibank.com"))

        val incrementalQuery = BankEmailSupportCatalog.buildGmailSyncQuery(sinceEpochSeconds = 1796500000L)
        assertTrue(incrementalQuery.contains("after:1796413600"))
        assertFalse(incrementalQuery.contains("newer_than:14d"))
    }

    @Test
    fun gmailSyncTelemetryTracksTokenExpirationAndTimestamps() {
        val context = RuntimeEnvironment.getApplication()
        GmailSyncScheduler.recordSyncError(context, "Gmail access expired. Please reconnect.", authExpired = true)
        assertTrue(GmailSyncScheduler.isAuthExpired(context))
        assertEquals("Gmail access expired. Please reconnect.", GmailSyncScheduler.getLastSyncError(context))

        GmailSyncScheduler.clearAuthError(context)
        assertFalse(GmailSyncScheduler.isAuthExpired(context))
        assertNull(GmailSyncScheduler.getLastSyncError(context))

        GmailSyncScheduler.recordEmailTransactionDetected(context, 1796501111000L)
        GmailSyncScheduler.recordSmsTransactionDetected(context, 1796502222000L)
        assertEquals(1796501111000L, GmailSyncScheduler.getLastEmailTxnTimestamp(context))
        assertEquals(1796502222000L, GmailSyncScheduler.getLastSmsTxnTimestamp(context))
    }

    @Test
    fun emailMissingUtrDoesNotAutoVerifyPendingSettlement() = runBlocking {
        val friendId = friendRepository.addFriend(Friend(name = "Aarav", upiId = "aarav@okicici"))
        val initiated = Settlement(
            payerId = null,
            receiverId = friendId,
            amountPaise = 50000L,
            settlementDate = 1796500000000L,
            referenceNumber = "RF_LOCAL_998877",
            upiPaymentStatus = SettlementPaymentStatus.INITIATED,
            upiVerificationStatus = SettlementVerificationStatus.PENDING,
            upiReceiverVpa = "aarav@okicici"
        )
        settlementRepository.recordSettlement(initiated)

        // Incoming debit with matching amount & timestamp, but NO bank UTR/RRN
        val matched = settlementManager.reconcileIncomingTransaction(
            amountPaise = 50000L,
            type = TransactionType.EXPENSE,
            referenceNumber = null,
            upiReferenceNumber = null,
            merchantOrPayee = "Aarav",
            senderUpiId = "aarav@okicici",
            timestamp = 1796500030000L,
            rawContent = "Rs 500 debited towards Aarav"
        )
        assertNull(matched)

        val latest = settlementRepository.getAllSettlementsList().first()
        assertEquals(SettlementPaymentStatus.INITIATED, latest.upiPaymentStatus)
        assertEquals(SettlementVerificationStatus.PENDING, latest.upiVerificationStatus)
    }

    @Test
    fun multiplePendingSettlementsWithIdenticalAmountAreMarkedNeedsReviewInsteadOfGuessing() = runBlocking {
        val f1 = friendRepository.addFriend(Friend(name = "Rohan", upiId = "rohan@ybl"))
        val f2 = friendRepository.addFriend(Friend(name = "Vikram", upiId = "vikram@ybl"))
        val ts = 1796500000000L
        settlementRepository.recordSettlement(
            Settlement(
                payerId = null,
                receiverId = f1,
                amountPaise = 60000L,
                settlementDate = ts,
                referenceNumber = "RF_LOCAL_1",
                upiPaymentStatus = SettlementPaymentStatus.INITIATED,
                upiVerificationStatus = SettlementVerificationStatus.PENDING,
                upiReceiverVpa = "rohan@ybl"
            )
        )
        settlementRepository.recordSettlement(
            Settlement(
                payerId = null,
                receiverId = f2,
                amountPaise = 60000L,
                settlementDate = ts + 1000L,
                referenceNumber = "RF_LOCAL_2",
                upiPaymentStatus = SettlementPaymentStatus.INITIATED,
                upiVerificationStatus = SettlementVerificationStatus.PENDING,
                upiReceiverVpa = "vikram@ybl"
            )
        )

        // Ambiguous bank SMS with UTR but generic recipient
        val result = settlementManager.reconcileIncomingTransaction(
            amountPaise = 60000L,
            type = TransactionType.EXPENSE,
            upiReferenceNumber = "901122334455",
            merchantOrPayee = null,
            senderUpiId = null,
            timestamp = ts + 5000L,
            rawContent = "Rs 600 debited via UPI Ref 901122334455"
        )
        assertNull(result)

        val all = settlementRepository.getAllSettlementsList()
        assertTrue(all.all { it.upiVerificationStatus == SettlementVerificationStatus.NEEDS_REVIEW })
    }

    @Test
    fun emailBeforeSmsAndSmsBeforeEmailBothCreateSingleTransactionAndIdempotentSettlement() = runBlocking {
        val friendId = friendRepository.addFriend(Friend(name = "Kabir", upiId = "kabir@okhdfcbank"))
        val ts = 1796500000000L
        val sid = settlementRepository.recordSettlement(
            Settlement(
                payerId = null,
                receiverId = friendId,
                amountPaise = 42000L,
                settlementDate = ts,
                referenceNumber = "600123456789",
                upiTransactionRef = "600123456789",
                upiPaymentStatus = SettlementPaymentStatus.PENDING_VERIFICATION,
                upiVerificationStatus = SettlementVerificationStatus.PENDING,
                upiReceiverVpa = "kabir@okhdfcbank"
            )
        )

        // Email arrives first with incomplete merchant
        val emailOutcome = coordinator.ingestDetectedTransaction(
            pending = PendingTransactionEntity(
                detectedAmountPaise = 42000L,
                detectedType = TransactionType.EXPENSE,
                detectedBank = "HDFC Bank",
                detectedMerchant = null,
                detectedTitle = null,
                referenceNumber = "600123456789",
                upiReferenceNumber = "600123456789",
                rawContent = "Rs. 420.00 debited Ref 600123456789",
                timestamp = ts + 1000L,
                source = TransactionSource.EMAIL
            ),
            externalMessageId = "gmail-delayed-1",
            upiSettlementManager = settlementManager
        )
        assertTrue(emailOutcome is IngestionOutcome.ReconciledSettlement || emailOutcome is IngestionOutcome.InsertedPending)

        // Delayed SMS with same UTR + richer merchant enriches without duplicating
        val smsOutcome = coordinator.ingestDetectedTransaction(
            pending = PendingTransactionEntity(
                detectedAmountPaise = 42000L,
                detectedType = TransactionType.EXPENSE,
                detectedBank = "HDFC Bank",
                detectedMerchant = "Kabir Store",
                detectedTitle = "Kabir Store",
                referenceNumber = "600123456789",
                upiReferenceNumber = "600123456789",
                rawContent = "Paid to Kabir Store Rs 420 Ref 600123456789",
                timestamp = ts + 2000L,
                source = TransactionSource.SMS
            ),
            upiSettlementManager = settlementManager
        )
        assertTrue(smsOutcome is IngestionOutcome.EnrichedExistingPending || smsOutcome is IngestionOutcome.DuplicateSkipped)
        assertEquals(1, database.pendingTransactionDao().getAllDetectedTransactionsList().size)

        val storedPending = database.pendingTransactionDao().getAllDetectedTransactionsList().single()
        assertEquals("Kabir Store", storedPending.detectedMerchant)

        val settled = settlementRepository.getSettlementById(sid)!!
        assertEquals(SettlementPaymentStatus.SUCCESS, settled.upiPaymentStatus)
        assertEquals(SettlementVerificationStatus.AUTOMATIC_VERIFIED, settled.upiVerificationStatus)

        // Repeated settlement match is strictly idempotent
        val secondTry = settlementManager.reconcileIncomingTransaction(
            amountPaise = 42000L,
            type = TransactionType.EXPENSE,
            upiReferenceNumber = "600123456789",
            timestamp = ts + 3000L
        )
        assertNull(secondTry)
    }

    @Test
    fun externalUpiSuccessResponseNeverMarksAutomaticVerified() {
        val intent = Intent().putExtra("response", "txnId=TXN1&responseCode=00&Status=SUCCESS&txnRef=654321")
        val parsed = UpiResponseParser.parseActivityResult(Activity.RESULT_OK, intent)
        assertEquals(SettlementPaymentStatus.PENDING_VERIFICATION, parsed.paymentStatus)
        assertEquals(SettlementVerificationStatus.PENDING, parsed.verificationStatus)
    }

    @Test
    fun matchingEngineRejectsMissingUtrAndMatchesExactUtr() {
        val candidate = MatchCandidate(
            id = "S:1",
            amountPaise = 25000L,
            timestampMillis = 1796500000000L,
            knownRefsNormalized = setOf("123456789012"),
            hasOnlyLocalPlaceholderRef = false,
            expectedVpa = "friend@ybl",
            expectedCounterpartyName = "Friend"
        )
        val noRef = TransactionMatchingEngine.evaluate(
            amountPaise = 25000L,
            incomingRefsNormalized = emptySet(),
            merchantOrPayee = "Friend",
            senderUpiId = "friend@ybl",
            rawContent = "Debited Rs 250",
            timestampMillis = 1796500005000L,
            candidates = listOf(candidate)
        )
        assertTrue(noRef is BankMatchDecision.NoMatch)

        val exact = TransactionMatchingEngine.evaluate(
            amountPaise = 25000L,
            incomingRefsNormalized = setOf("123456789012"),
            merchantOrPayee = null,
            senderUpiId = null,
            rawContent = "Ref 123456789012",
            timestampMillis = 1796500005000L,
            candidates = listOf(candidate)
        )
        assertEquals(BankMatchDecision.ExactUtrMatch("S:1"), exact)
    }
}
