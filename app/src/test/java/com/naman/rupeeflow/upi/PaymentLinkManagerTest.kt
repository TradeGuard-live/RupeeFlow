package com.naman.rupeeflow.upi

import android.net.Uri
import androidx.room.Room
import com.naman.rupeeflow.data.email.TransactionIngestionCoordinator
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.PendingTransactionEntity
import com.naman.rupeeflow.data.repository.PaymentRequestRepositoryImpl
import com.naman.rupeeflow.domain.model.SettlementPaymentStatus
import com.naman.rupeeflow.domain.model.SettlementVerificationStatus
import com.naman.rupeeflow.domain.model.TransactionSource
import com.naman.rupeeflow.domain.model.TransactionType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PaymentLinkManagerTest {

    private lateinit var database: RupeeFlowDatabase
    private lateinit var repository: PaymentRequestRepositoryImpl
    private lateinit var coordinator: TransactionIngestionCoordinator

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            RupeeFlowDatabase::class.java
        ).allowMainThreadQueries().build()
        repository = PaymentRequestRepositoryImpl(database.paymentRequestDao())
        coordinator = TransactionIngestionCoordinator(database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun generatesValidHttpsUrlWithProperEncodingAndNoSensitiveLeaks() {
        val reqId = PaymentLinkManager.generateRequestId()
        assertTrue(PaymentLinkManager.isValidRequestId(reqId))
        assertFalse(PaymentLinkManager.isValidRequestId("bad_id"))
        assertFalse(PaymentLinkManager.isValidRequestId(""))

        val url = PaymentLinkManager.buildPaymentLinkUrl(
            requestId = reqId,
            receiverUpiId = "naman@okhdfcbank",
            receiverName = "Naman Sharma",
            amountPaise = 75550L,
            title = "Hostel & Mess Split",
            description = "December mess bill & chai",
            expiresAtMillis = 1799999999000L,
            baseUrl = "https://rupeeflow-pay.web.app/pay"
        )
        assertTrue(url.startsWith("https://rupeeflow-pay.web.app/pay?"))
        assertFalse(url.contains("account"))
        assertFalse(url.contains("password"))

        val parsed = PaymentLinkManager.parsePaymentLink(
            Uri.parse(url),
            configuredBaseUrl = "https://rupeeflow-pay.web.app/pay"
        )
        assertNotNull(parsed)
        assertEquals(reqId, parsed!!.requestId)
        assertEquals("naman@okhdfcbank", parsed.receiverUpiId)
        assertEquals("Naman Sharma", parsed.receiverName)
        assertEquals(75550L, parsed.amountPaise)
        assertEquals("Hostel & Mess Split", parsed.title)
        assertEquals("December mess bill & chai", parsed.description)

        // QR fallback URI preserves exact amount and VPA
        val qrUri = UpiQrCodeGenerator.buildSettlementQrUri(
            receiverUpiId = parsed.receiverUpiId,
            receiverName = parsed.receiverName,
            amountPaise = parsed.amountPaise,
            note = parsed.description
        )
        assertEquals("755.50", Uri.parse(qrUri).getQueryParameter("am"))
        assertEquals("naman@okhdfcbank", Uri.parse(qrUri).getQueryParameter("pa"))
    }

    @Test
    fun rejectsInvalidRequestIdsSchemesCurrenciesAndNonUpiVpas() {
        val reqId = PaymentLinkManager.generateRequestId()
        assertThrows(IllegalArgumentException::class.java) {
            PaymentLinkManager.buildPaymentLinkUrl(
                requestId = "invalid",
                receiverUpiId = "naman@okaxis",
                receiverName = "Naman",
                amountPaise = 10000L,
                title = "Test"
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaymentLinkManager.buildPaymentLinkUrl(
                requestId = reqId,
                receiverUpiId = "9876543210",
                receiverName = "Naman",
                amountPaise = 10000L,
                title = "Test"
            )
        }
        assertNull(
            PaymentLinkManager.parsePaymentLink(
                Uri.parse("http://evil.example/pay?rid=$reqId&pa=naman@okaxis&am=100.00&cu=INR")
            )
        )
        assertNull(
            PaymentLinkManager.parsePaymentLink(
                Uri.parse("https://rupeeflow-pay.web.app/pay?rid=$reqId&pa=naman@okaxis&am=100.00&cu=USD")
            )
        )
        assertNull(
            PaymentLinkManager.parsePaymentLink(
                Uri.parse("https://rupeeflow-pay.web.app/pay?rid=bad&pa=naman@okaxis&am=100.00&cu=INR")
            )
        )
    }

    @Test
    fun parsesCustomAppLinkSchemeAndDetectsExpiry() {
        val reqId = PaymentLinkManager.generateRequestId()
        val past = System.currentTimeMillis() - 60_000L
        val customUri = Uri.parse("rupeeflow://pay?rid=$reqId&pa=priya@okicici&pn=Priya&am=200.00&cu=INR&exp=$past")
        val parsed = PaymentLinkManager.parsePaymentLink(customUri)
        assertNotNull(parsed)
        assertTrue(parsed!!.isExpired(System.currentTimeMillis()))
    }

    @Test
    fun openingLinkDoesNotSettlePaymentOnlyBankUtrReconcilesIt() = runBlocking {
        val req = PaymentLinkManager.createAndSavePaymentRequest(
            repository = repository,
            receiverUpiId = "naman@okhdfcbank",
            receiverName = "Naman",
            amountPaise = 35000L,
            title = "Dinner Split",
            description = "Cafe",
            friendId = 7L
        )
        assertEquals(SettlementPaymentStatus.CREATED, req.status)
        assertEquals(SettlementVerificationStatus.PENDING, req.verificationStatus)

        // Opening the payment link sets openedAt ONLY — must NOT settle
        repository.markOpened(req.requestId)
        val afterOpen = repository.getByRequestId(req.requestId)!!
        assertNotNull(afterOpen.openedAt)
        assertEquals(SettlementPaymentStatus.CREATED, afterOpen.status)
        assertEquals(SettlementVerificationStatus.PENDING, afterOpen.verificationStatus)

        // Uncorroborated generic credit without UTR+counterparty evidence must NOT settle request
        coordinator.ingestDetectedTransaction(
            pending = PendingTransactionEntity(
                detectedAmountPaise = 35000L,
                detectedType = TransactionType.INCOME,
                detectedBank = "HDFC Bank",
                detectedMerchant = null,
                referenceNumber = "111222333444",
                upiReferenceNumber = "111222333444",
                rawContent = "Rs 350.00 credited to HDFC A/c Ref 111222333444",
                timestamp = System.currentTimeMillis(),
                source = TransactionSource.SMS
            )
        )
        assertEquals(SettlementPaymentStatus.CREATED, repository.getByRequestId(req.requestId)!!.status)

        // Corroborated bank credit mentioning VPA/counterparty + UTR reconciles payment request to SUCCESS + AUTOMATIC_VERIFIED
        val outcome = coordinator.ingestDetectedTransaction(
            pending = PendingTransactionEntity(
                detectedAmountPaise = 35000L,
                detectedType = TransactionType.INCOME,
                detectedBank = "HDFC Bank",
                detectedMerchant = "Rahul",
                upiId = "naman@okhdfcbank",
                referenceNumber = "887766554433",
                upiReferenceNumber = "887766554433",
                rawContent = "Rs 350.00 credited to VPA naman@okhdfcbank Ref 887766554433",
                timestamp = System.currentTimeMillis(),
                source = TransactionSource.EMAIL
            ),
            externalMessageId = "gmail-credit-link-1"
        )
        assertNotNull(outcome)
        val afterBank = repository.getByRequestId(req.requestId)!!
        assertEquals(SettlementPaymentStatus.SUCCESS, afterBank.status)
        assertEquals(SettlementVerificationStatus.AUTOMATIC_VERIFIED, afterBank.verificationStatus)
        assertEquals("887766554433", afterBank.matchedUtr)
    }
}
