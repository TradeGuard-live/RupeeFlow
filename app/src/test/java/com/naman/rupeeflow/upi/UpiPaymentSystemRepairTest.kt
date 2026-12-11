package com.naman.rupeeflow.upi

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.net.Uri
import androidx.room.Room
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.CategoryEntity
import com.naman.rupeeflow.data.repository.FriendRepositoryImpl
import com.naman.rupeeflow.data.repository.PendingTransactionRepositoryImpl
import com.naman.rupeeflow.data.repository.SettlementRepositoryImpl
import com.naman.rupeeflow.data.repository.TransactionRepositoryImpl
import com.naman.rupeeflow.domain.model.Friend
import com.naman.rupeeflow.domain.model.SettlementPaymentStatus
import com.naman.rupeeflow.domain.model.SettlementVerificationStatus
import com.naman.rupeeflow.domain.model.TransactionSource
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.model.TransactionType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class UpiPaymentSystemRepairTest {

    private lateinit var context: Context
    private lateinit var database: RupeeFlowDatabase
    private lateinit var friendRepository: FriendRepositoryImpl
    private lateinit var settlementRepository: SettlementRepositoryImpl
    private lateinit var transactionRepository: TransactionRepositoryImpl
    private lateinit var pendingTransactionRepository: PendingTransactionRepositoryImpl
    private lateinit var settlementManager: UpiSettlementManager
    private lateinit var reconciler: UpiPaymentReconciler

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, RupeeFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        friendRepository = FriendRepositoryImpl(database.friendDao())
        settlementRepository = SettlementRepositoryImpl(database.settlementDao(), database.friendDao(), context)
        transactionRepository = TransactionRepositoryImpl(
            database.transactionDao(),
            database.categoryDao(),
            database.friendDao()
        )
        pendingTransactionRepository = PendingTransactionRepositoryImpl(database.pendingTransactionDao())
        settlementManager = UpiSettlementManager(settlementRepository, null, friendRepository)
        reconciler = UpiPaymentReconciler(transactionRepository, pendingTransactionRepository)

        runBlocking {
            database.categoryDao().insertCategory(
                CategoryEntity(id = 1L, name = "General", iconName = "payments", colorHex = "#10B981", isDefault = true)
            )
        }
        UpiDiagnostics.clearLogs()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun uriBuilder_preservesExactPaise_encodesInjectionAttempts_andAvoidsDuplicates() {
        val uriStr = UpiIntentBuilder.buildUpiUri(
            receiverUpiId = "Test.User@OKHDFCBANK",
            receiverName = "Rahul & Friends",
            amountPaise = 1999L,
            note = "Dinner &tr=FAKE999&am=1.00\nSplit"
        )
        val parsed = Uri.parse(uriStr)
        assertTrue(uriStr.contains("pa=test.user@okhdfcbank"))
        assertEquals("19.99", parsed.getQueryParameter("am"))
        assertEquals("INR", parsed.getQueryParameter("cu"))
        assertNull("Note injection must never inject tr parameter", parsed.getQueryParameter("tr"))
        assertEquals("19.99", parsed.getQueryParameter("am"))
        assertTrue(parsed.getQueryParameter("tn")!!.contains("FAKE999"))

        val keys = uriStr.substringAfter('?').split('&').map { it.substringBefore('=') }
        assertEquals(keys.size, keys.distinct().size)
    }

    @Test
    fun uriBuilder_rejectsUnsafeVpaAndBuildsOrderedFallbackLadder() {
        assertThrows(IllegalArgumentException::class.java) {
            UpiIntentBuilder.buildUpiUri("bad@upi&am=1", "Bad", 1000L, "Note")
        }

        val ladder = UpiIntentBuilder.buildFallbackLaunchLadder(
            receiverUpiId = "priya@okicici",
            receiverName = "Priya",
            amountPaise = 25000L,
            note = "Coffee",
            targetPackage = UpiIntentBuilder.GOOGLE_PAY_PACKAGE
        )
        assertEquals(3, ladder.size)
        assertEquals(UpiLaunchStrategy.STANDARD_TARGET, ladder[0].strategy)
        assertTrue(ladder[0].uriString.contains("tn=Coffee"))
        assertEquals(UpiLaunchStrategy.MINIMAL_TARGET, ladder[1].strategy)
        assertFalse(ladder[1].uriString.contains("tn="))
        assertEquals(UpiLaunchStrategy.GENERIC_CHOOSER, ladder[2].strategy)
        assertNull(ladder[2].targetPackage)
    }

    @Test
    fun qrGenerator_usesExactPaise_andRejectsPhoneOnlyRecipients() {
        val qrUri = UpiQrCodeGenerator.buildSettlementQrUri(
            receiverUpiId = "shop@ybl",
            receiverName = "Fresh Mart",
            amountPaise = 105L,
            note = "Milk",
            transactionRef = ""
        )
        assertTrue(qrUri.contains("am=1.05"))
        assertTrue(qrUri.contains("pa=shop@ybl"))
        assertTrue(qrUri.contains("tn=Milk"))
        assertFalse(qrUri.contains("tr="))

        assertThrows(IllegalArgumentException::class.java) {
            UpiQrCodeGenerator.buildSettlementQrUri("9876543210", "Friend", 5000L)
        }

        // Valid mobile-number-based VPA (e.g. 9876543210@ptsbi) MUST generate QR cleanly
        val mobileAliasVpaQr = UpiQrCodeGenerator.buildSettlementQrUri(
            receiverUpiId = "9876543210@ptsbi",
            receiverName = "Personal User",
            amountPaise = 50000L
        )
        assertTrue(mobileAliasVpaQr.contains("pa=9876543210@ptsbi"))
        assertTrue(mobileAliasVpaQr.contains("am=500.00"))
    }

    @Test
    fun appDiscovery_filtersOutNonUpiApps_andIncludesVerifiedHandlersOnly() {
        val shadowPm = Shadows.shadowOf(context.packageManager)

        // Installed app that does NOT declare a `upi://pay` intent filter (must NOT appear even if known)
        shadowPm.installPackage(PackageInfo().apply { packageName = UpiIntentBuilder.PHONEPE_PACKAGE })

        // Installed app WITH verified `upi://pay` intent filter (MUST appear)
        val gpayPkg = UpiIntentBuilder.GOOGLE_PAY_PACKAGE
        val activityComponent = ComponentName(gpayPkg, "$gpayPkg.UpiPayActivity")
        shadowPm.addActivityIfNotPresent(activityComponent)
        shadowPm.addIntentFilterForActivity(
            activityComponent,
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("upi")
                addDataAuthority("pay", null)
            }
        )

        val apps = UpiIntentBuilder.getInstalledUpiApps(context)
        assertTrue(apps.any { it.packageName == gpayPkg })
        assertFalse("Unverified package without upi://pay filter must not appear", apps.any { it.packageName == UpiIntentBuilder.PHONEPE_PACKAGE })
    }

    @Test
    fun responseParser_handlesUrlEncodedMalformedCancelledAndSuccessSafely() {
        val urlEncoded = UpiResponseParser.parseResponseString(
            "txnId=TXN%201&Status=SUCCESS&ApprovalRefNo=612345678901&responseCode=00"
        )
        assertEquals(SettlementPaymentStatus.PENDING_VERIFICATION, urlEncoded.paymentStatus)
        assertEquals(SettlementVerificationStatus.PENDING, urlEncoded.verificationStatus)
        assertEquals("TXN 1", urlEncoded.txnId)
        assertEquals("612345678901", urlEncoded.approvalRefNo)

        val cancelled = UpiResponseParser.parseActivityResult(Activity.RESULT_CANCELED, null)
        assertEquals(SettlementPaymentStatus.CANCELLED, cancelled.paymentStatus)
        assertEquals(SettlementVerificationStatus.UNVERIFIED, cancelled.verificationStatus)

        val emptyOk = UpiResponseParser.parseActivityResult(Activity.RESULT_OK, Intent())
        assertEquals(SettlementPaymentStatus.PENDING_VERIFICATION, emptyOk.paymentStatus)
        assertEquals(SettlementVerificationStatus.PENDING, emptyOk.verificationStatus)

        val malformed = UpiResponseParser.parseResponseString("%%%garbage&&=empty&Status")
        assertEquals(SettlementPaymentStatus.UNKNOWN, malformed.paymentStatus)
        assertEquals(SettlementVerificationStatus.PENDING, malformed.verificationStatus)
    }

    @Test
    fun reconciliation_neverVerifiesWithoutUtr_andRejectsAmbiguousCandidates() = runBlocking {
        val f1Id = friendRepository.addFriend(Friend(name = "Riya", upiId = "riya@okaxis"))
        val f2Id = friendRepository.addFriend(Friend(name = "Sia", upiId = "sia@okaxis"))
        val f1 = friendRepository.getFriendById(f1Id)!!
        val f2 = friendRepository.getFriendById(f2Id)!!

        settlementManager.initiateSettlement(f1, 50000L)
        settlementManager.initiateSettlement(f2, 50000L)

        // Amount + time without UTR -> must NOT verify either settlement
        val noUtrResult = settlementManager.reconcileIncomingTransaction(
            amountPaise = 50000L,
            type = TransactionType.EXPENSE,
            referenceNumber = null,
            upiReferenceNumber = null,
            merchantOrPayee = "Riya",
            rawContent = "Rs 500.00 debited from account"
        )
        assertNull(noUtrResult)

        // Same rule in Pay with UPI reconciler: no UTR -> never auto-confirms
        reconciler.initiatePayment("vendor@okaxis", "Vendor", 25000L, "Order 1")
        reconciler.initiatePayment("vendor@okaxis", "Vendor", 25000L, "Order 2")
        val noUtrTxn = reconciler.reconcileIncomingBankTransaction(
            amountPaise = 25000L,
            type = TransactionType.EXPENSE,
            merchantOrPayee = "Vendor",
            rawContent = "Paid Rs 250.00 to Vendor",
            source = TransactionSource.SMS
        )
        assertNull(noUtrTxn)

        // Even with UTR, ambiguous same-amount same-merchant candidates without unique UTR hint must NOT guess
        val ambiguousTxn = reconciler.reconcileIncomingBankTransaction(
            amountPaise = 25000L,
            type = TransactionType.EXPENSE,
            upiReferenceNumber = "900112233445",
            merchantOrPayee = "Vendor",
            rawContent = "Paid Rs 250.00 to Vendor Ref 900112233445",
            source = TransactionSource.SMS
        )
        assertNull("Ambiguous 2 pending same-amount Vendor payments must not auto-pick one", ambiguousTxn)
    }

    @Test
    fun diagnostics_recordsLifecycleAndRejectionsWithoutLeakingSecrets() {
        UpiDiagnostics.logStateTransition("Settlement", 42L, "INITIATED", "PENDING_VERIFICATION", "app_callback")
        UpiDiagnostics.logFallbackAttempt("MINIMAL_TARGET", UpiIntentBuilder.BHIM_PACKAGE, "ATTEMPTING")
        UpiDiagnostics.logCandidateRejection("Transaction", 99L, "Missing bank UTR")
        UpiDiagnostics.logReconciliationResult("Transaction", "SMS", false, reason = "Ambiguous")

        val entries = UpiDiagnostics.getRecentLogs()
        assertEquals(4, entries.size)
        val joined = entries.joinToString("\n") { "${it.event}: ${it.details}" }
        assertFalse(joined.contains("@"))
        assertFalse(joined.contains("6123"))
        assertTrue(joined.contains("PENDING_VERIFICATION"))
        assertTrue(joined.contains("MINIMAL_TARGET"))
    }
}
