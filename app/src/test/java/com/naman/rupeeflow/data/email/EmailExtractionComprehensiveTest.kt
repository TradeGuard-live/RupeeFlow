package com.naman.rupeeflow.data.email

import androidx.room.Room
import com.google.api.services.gmail.model.Message
import com.google.api.services.gmail.model.MessagePart
import com.google.api.services.gmail.model.MessagePartBody
import com.google.api.services.gmail.model.MessagePartHeader
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.CategoryEntity
import com.naman.rupeeflow.data.local.entity.PendingTransactionEntity
import com.naman.rupeeflow.data.local.entity.TransactionEntity
import com.naman.rupeeflow.data.sms.SmsParser
import com.naman.rupeeflow.domain.matching.MerchantNormalizer
import com.naman.rupeeflow.domain.model.PaymentMethod
import com.naman.rupeeflow.domain.model.PendingStatus
import com.naman.rupeeflow.domain.model.TransactionSource
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.model.TransactionType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.nio.charset.StandardCharsets
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
class EmailExtractionComprehensiveTest {

    private lateinit var database: RupeeFlowDatabase
    private lateinit var coordinator: TransactionIngestionCoordinator

    private val defaultZone = ZoneId.systemDefault()
    private val baseTimestamp = ZonedDateTime.of(2026, 12, 6, 10, 15, 30, 0, defaultZone).toInstant().toEpochMilli()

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
    fun fixture01_successfulHdfcUpiDebitWithVpaAndTrailingMerchant() {
        val parsed = HdfcEmailParser.parse(
            fromHeader = "HDFC Bank InstaAlerts <alerts@hdfcbank.net>",
            subject = "❗ You have done a UPI txn. Check details!",
            body = """
                Dear Customer,
                Rs. 385.50 has been debited from account **1234 to VPA swiggy@icici SWIGGY ORDER on 06-12-2026 10:15:30.
                Your UPI transaction reference number is 634012345678.
                If you did not authorize this transaction, please call 18002026161.
            """.trimIndent(),
            timestamp = baseTimestamp
        )

        assertNotNull(parsed)
        assertEquals(TransactionType.EXPENSE, parsed!!.type)
        assertEquals(38550L, parsed.amountPaise)
        assertEquals("Swiggy Order", parsed.merchant)
        assertEquals("Swiggy Order", parsed.suggestedTitle)
        assertEquals("swiggy@icici", parsed.upiId)
        assertEquals("1234", parsed.accountLast4)
        assertEquals("634012345678", parsed.upiReferenceNumber)
        assertEquals("634012345678", parsed.referenceNumber)
        assertEquals(
            ZonedDateTime.of(2026, 12, 6, 10, 15, 30, 0, defaultZone).toInstant().toEpochMilli(),
            parsed.timestamp
        )
    }

    @Test
    fun fixture02_successfulHdfcUpiCreditReceivedFromBusiness() {
        val parsed = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.com",
            subject = "HDFC Bank: Money credited to your account",
            body = """
                Dear Customer,
                Rs. 25,000.00 has been credited to your account XX5678 on 06-12-2026 09:05:00 by VPA abcltd@icici ABC PVT LTD.
                UPI Reference Number: 634098761234
            """.trimIndent(),
            timestamp = baseTimestamp
        )

        assertNotNull(parsed)
        assertEquals(TransactionType.INCOME, parsed!!.type)
        assertEquals(2500000L, parsed.amountPaise)
        assertEquals("ABC Pvt Ltd", parsed.merchant)
        assertEquals("ABC Pvt Ltd", parsed.suggestedTitle)
        assertEquals("abcltd@icici", parsed.upiId)
        assertEquals("5678", parsed.accountLast4)
        assertEquals("634098761234", parsed.upiReferenceNumber)
    }

    @Test
    fun fixture03_merchantNameInSubject() {
        val parsed = HdfcEmailParser.parse(
            fromHeader = "HDFC Bank <alerts@hdfcbank.net>",
            subject = "UPI payment to AMAZON of Rs. 1,499.00 completed",
            body = "Dear Customer, Rs. 1,499.00 was debited from A/c XX4321 on 06-Dec-2026. RRN: 700123456789.",
            timestamp = baseTimestamp
        )

        assertNotNull(parsed)
        assertEquals(TransactionType.EXPENSE, parsed!!.type)
        assertEquals(149900L, parsed.amountPaise)
        assertEquals("Amazon", parsed.merchant)
        assertEquals("Amazon", parsed.suggestedTitle)
        assertEquals("700123456789", parsed.upiReferenceNumber)
    }

    @Test
    fun fixture04_merchantNameOnlyInHtmlBodyTable() {
        val html = """
            <html>
              <head><style>.hdr{font-weight:bold;color:#004c8f;}</style><title>HDFC Alert</title></head>
              <body>
                <p class="hdr">Transaction Details</p>
                <table>
                  <tr><td>Transaction Type</td><td>UPI Debit</td></tr>
                  <tr><td>Amount</td><td>Rs. 640.00</td></tr>
                  <tr><td>Paid to</td><td>Rahul Sharma</td></tr>
                  <tr><td>Account</td><td>XX8899</td></tr>
                  <tr><td>UTR Number</td><td>612345678912</td></tr>
                  <tr><td>Date</td><td>06-12-2026 11:20:00</td></tr>
                </table>
              </body>
            </html>
        """.trimIndent()

        val parsed = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "Alert: Update on your HDFC Bank Account",
            body = html,
            timestamp = baseTimestamp
        )

        assertNotNull(parsed)
        assertEquals(TransactionType.EXPENSE, parsed!!.type)
        assertEquals(64000L, parsed.amountPaise)
        assertEquals("Rahul Sharma", parsed.merchant)
        assertEquals("Rahul Sharma", parsed.suggestedTitle)
        assertEquals("612345678912", parsed.upiReferenceNumber)
        assertEquals("8899", parsed.accountLast4)
    }

    @Test
    fun fixture05_merchantNameInPlainTextBody() {
        val parsed = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "UPI Transaction Notification",
            body = """
                Hello,
                Paid to Zomato via UPI from your HDFC Bank A/c XX1122 for Rs. 295.00 on 06-12-2026 13:45:10.
                Bank Reference Number: 711223344556.
            """.trimIndent(),
            timestamp = baseTimestamp
        )

        assertNotNull(parsed)
        assertEquals(TransactionType.EXPENSE, parsed!!.type)
        assertEquals(29500L, parsed.amountPaise)
        assertEquals("Zomato", parsed.merchant)
        assertEquals("Zomato", parsed.suggestedTitle)
        assertEquals("711223344556", parsed.upiReferenceNumber)
    }

    @Test
    fun fixture06_utrAppearingOnlyInEmailSubject() {
        val parsed = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "HDFC UPI Debit Rs. 520.00 - UTR 823456789012",
            body = "Dear Customer, Rs. 520.00 debited from A/c XX3344 towards VPA starbucks@icici STARBUCKS COFFEE on 06-12-2026.",
            timestamp = baseTimestamp
        )

        assertNotNull(parsed)
        assertEquals("823456789012", parsed!!.upiReferenceNumber)
        assertEquals("Starbucks Coffee", parsed.merchant)
        assertEquals("Starbucks Coffee", parsed.suggestedTitle)
    }

    @Test
    fun fixture07_utrInBodyAndFixture08_allLabelVariationsAndAlphanumeric() {
        val labelSamples = listOf(
            "UTR: 400112233445" to "400112233445",
            "UTR Number - 400112233446" to "400112233446",
            "UPI Reference Number is 400112233447" to "400112233447",
            "UPI Transaction ID : 400112233448" to "400112233448",
            "Transaction Reference Number = HDFCR520261206123456" to "HDFCR520261206123456",
            "RRN: 400112233449" to "400112233449",
            "Reference No. : 400112233450" to "400112233450",
            "Ref No - 400112233451" to "400112233451",
            "Bank Reference Number: 400112233452" to "400112233452"
        )

        for ((labelLine, expectedRef) in labelSamples) {
            val parsed = HdfcEmailParser.parse(
                fromHeader = "alerts@hdfcbank.net",
                subject = "HDFC Bank UPI Alert",
                body = "Rs. 199.00 debited from A/c XX1234 paid to Swiggy on 06-12-2026. $labelLine.",
                timestamp = baseTimestamp
            )
            assertNotNull("Expected valid parse for $labelLine", parsed)
            assertEquals("Mismatch for label: $labelLine", expectedRef, parsed!!.upiReferenceNumber)
            assertEquals("Swiggy", parsed.merchant)
        }
    }

    @Test
    fun fixture09_nestedMultipartMixedAndAlternativeMimeWithQuotedPrintableHtml() {
        val plainStub = "Your email client does not support HTML. View this email in your browser."
        val qpHtml = """
            <html><body>
              <table>
                <tr><td>Paid To</td><td>Blinkit=20Store</td></tr>
                <tr><td>Amount</td><td>Rs. 412.00</td></tr>
                <tr><td>Account</td><td>XX6789</td></tr>
                <tr><td>UPI Transaction ID</td><td>901234567890</td></tr>
              </table>
              <p>Debited from your HDFC Bank A/c XX6789 on 06-12-2026 08:30:00.</p>
            </body></html>
        """.trimIndent()

        val message = Message().apply {
            id = "gmail-nested-mime-1"
            internalDate = baseTimestamp
            payload = MessagePart().apply {
                mimeType = "multipart/mixed"
                headers = listOf(
                    MessagePartHeader().setName("From").setValue("HDFC Bank <alerts@hdfcbank.net>"),
                    MessagePartHeader().setName("Subject").setValue("Alert: Debit on HDFC Bank A/c")
                )
                parts = listOf(
                    MessagePart().apply {
                        mimeType = "multipart/alternative"
                        parts = listOf(
                            MessagePart().apply {
                                mimeType = "text/plain; charset=UTF-8"
                                body = MessagePartBody().setData(encodeUrlBase64(plainStub))
                            },
                            MessagePart().apply {
                                mimeType = "text/html; charset=UTF-8"
                                headers = listOf(
                                    MessagePartHeader().setName("Content-Transfer-Encoding").setValue("quoted-printable")
                                )
                                body = MessagePartBody().setData(encodeUrlBase64(qpHtml))
                            }
                        )
                    }
                )
            }
        }

        val mimeResult = EmailMimeExtractor.extractFromGmailMessage(message)
        assertTrue(mimeResult.discoveredMimeTypes.containsAll(listOf("multipart/mixed", "multipart/alternative", "text/plain", "text/html")))
        assertEquals("text/html", mimeResult.selectedMimeType)

        val headers = message.payload.headers
        val from = headers.first { it.name == "From" }.value
        val subject = headers.first { it.name == "Subject" }.value
        val parsed = EmailParserRegistry.parseWithDiagnostics(
            fromHeader = from,
            subject = subject,
            body = mimeResult.body,
            timestamp = message.internalDate,
            messageId = message.id,
            discoveredMimeTypes = mimeResult.discoveredMimeTypes,
            selectedMimeType = mimeResult.selectedMimeType
        )

        assertNotNull(parsed)
        assertEquals(TransactionType.EXPENSE, parsed!!.type)
        assertEquals(41200L, parsed.amountPaise)
        assertEquals("Blinkit Store", parsed.merchant)
        assertEquals("Blinkit Store", parsed.suggestedTitle)
        assertEquals("901234567890", parsed.upiReferenceNumber)
        assertEquals("6789", parsed.accountLast4)
    }

    @Test
    fun fixture10_htmlEntitiesAndUnusualWhitespace() {
        val html = """
            <html>
              <head><title>Transaction&nbsp;Alert</title><style>td{padding:4px}</style></head>
              <body>
                <table>
                  <tr><td><div>Merchant&nbsp;Name:</div></td><td><div>&#82;ahul&rsquo;s&nbsp;&nbsp;Cafe&#8203;</div></td></tr>
                  <tr><td>Amount&nbsp;Debited:</td><td>&#8377;&nbsp;185.00</td></tr>
                  <tr><td><div>UTR&nbsp;Number</div></td><td><div>556677889900</div></td></tr>
                </table>
                <p>Debited&nbsp;from&nbsp;A/c&nbsp;XX1234&nbsp;on&nbsp;06-Dec-2026.</p>
              </body>
            </html>
        """.trimIndent()

        val parsed = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.com",
            subject = "UPI Transaction Alert",
            body = html,
            timestamp = baseTimestamp
        )

        assertNotNull(parsed)
        assertEquals(18500L, parsed!!.amountPaise)
        assertEquals("Rahul's Cafe", parsed.merchant)
        assertEquals("Rahul's Cafe", parsed.suggestedTitle)
        assertEquals("556677889900", parsed.upiReferenceNumber)
    }

    @Test
    fun fixture11_emailWithMissingMerchantKeepsMerchantNullAndProducesMeaningfulTitle() {
        val parsed = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "Credit alert for your HDFC Bank Account",
            body = "Dear Customer, Rs. 75,000.00 has been credited to A/c XX1234 towards monthly salary payroll on 06-12-2026. Bank Reference Number: NEFT202612061234.",
            timestamp = baseTimestamp
        )

        assertNotNull(parsed)
        assertEquals(TransactionType.INCOME, parsed!!.type)
        assertEquals(7500000L, parsed.amountPaise)
        assertNull("Unknown/missing merchant must remain null rather than polluted with noise", parsed.merchant)
        assertEquals("Salary Credit", parsed.suggestedTitle)
        assertEquals("NEFT202612061234", parsed.upiReferenceNumber)
    }

    @Test
    fun fixture12_emailWithMissingUtrDoesNotFabricateFakeUtrAndDoesNotMergeUnrelatedTransactions() = runBlocking {
        val emailA = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "Debit Alert",
            body = "Rs. 250.00 debited from A/c XX1234 paid to Blue Tokai Coffee on 06-12-2026 10:00:00.",
            timestamp = baseTimestamp
        )!!
        val emailB = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "Debit Alert",
            body = "Rs. 250.00 debited from A/c XX1234 paid to Metro Rail on 06-12-2026 10:05:00.",
            timestamp = baseTimestamp + 300_000L
        )!!

        assertNull(emailA.referenceNumber)
        assertNull(emailA.upiReferenceNumber)
        assertEquals("Blue Tokai Coffee", emailA.merchant)
        assertEquals("Metro Rail", emailB.merchant)

        val outA = coordinator.ingestDetectedTransaction(toPendingEntity(emailA), externalMessageId = "gmail-no-utr-1")
        val outB = coordinator.ingestDetectedTransaction(toPendingEntity(emailB), externalMessageId = "gmail-no-utr-2")

        assertTrue(outA is IngestionOutcome.InsertedPending)
        assertTrue(outB is IngestionOutcome.InsertedPending)
        assertEquals(2, database.pendingTransactionDao().getAllDetectedTransactionsList().size)
    }

    @Test
    fun fixture13_unrelatedNumbersIfscAccountPhoneDatesBalancesNeverMisclassified() {
        val parsed = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "Debit alert on your HDFC Bank Account",
            body = """
                Dear Customer,
                Rs. 310.00 has been debited from account 00123456789012 (IFSC HDFC0001234) on 06122026.
                Paid to Uber India.
                For help contact 9876543210 or 18002026161. Available balance is Rs. 95,432.10.
            """.trimIndent(),
            timestamp = baseTimestamp
        )

        assertNotNull(parsed)
        assertEquals(31000L, parsed!!.amountPaise)
        assertEquals("Uber India", parsed.merchant)
        assertNull("Account/IFSC/phone/date/helpline/balance must never be extracted as UTR", parsed.upiReferenceNumber)
        assertNull(parsed.referenceNumber)
    }

    @Test
    fun fixture14_smsArrivesFirstMissingMerchant_emailEnrichesPendingAndActiveWithoutDuplicate() = runBlocking {
        database.categoryDao().insertCategory(
            CategoryEntity(id = 1L, name = "Food", iconName = "restaurant", colorHex = "#F97316", isDefault = true)
        )

        // 1. Terse SMS arrives first without merchant name
        val smsParsed = SmsParser.parse(
            "HDFC Bank: Rs. 480.00 debited from A/c **1234 on 06-12-26 via UPI. UPI Ref No 634055667788.",
            sender = "AD-HDFCBK",
            timestamp = baseTimestamp
        )
        val smsOutcome = coordinator.ingestDetectedTransaction(
            PendingTransactionEntity(
                detectedAmountPaise = smsParsed.amountPaise,
                detectedType = smsParsed.type,
                detectedBank = smsParsed.bankName ?: "HDFC Bank",
                detectedAccount = smsParsed.accountLast4,
                detectedMerchant = smsParsed.merchant, // null
                detectedTitle = null,
                referenceNumber = smsParsed.referenceNumber,
                upiReferenceNumber = smsParsed.upiReferenceNumber,
                rawContent = smsParsed.rawBody,
                timestamp = smsParsed.timestamp,
                status = PendingStatus.PENDING,
                source = TransactionSource.SMS
            )
        )
        assertTrue(smsOutcome is IngestionOutcome.InsertedPending)

        // 2. Full HDFC email arrives shortly after with the same UTR + merchant & title
        val emailParsed = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "UPI payment to SWIGGY",
            body = "Rs. 480.00 debited from A/c XX1234 to VPA swiggy@icici SWIGGY INSTAMART. UPI Reference Number: 634055667788.",
            timestamp = baseTimestamp + 15_000L
        )!!
        val emailOutcome = coordinator.ingestDetectedTransaction(
            pending = toPendingEntity(emailParsed),
            externalMessageId = "gmail-enrich-pending"
        )

        assertTrue(emailOutcome is IngestionOutcome.EnrichedExistingPending)
        val pendingRows = database.pendingTransactionDao().getAllDetectedTransactionsList()
        assertEquals(1, pendingRows.size)
        val enrichedPending = pendingRows.single()
        assertEquals("Swiggy Instamart", enrichedPending.detectedMerchant)
        assertEquals("Swiggy Instamart", enrichedPending.detectedTitle)
        assertEquals("swiggy@icici", enrichedPending.upiId)
        assertEquals(baseTimestamp, enrichedPending.timestamp) // original date preserved

        // 3. Also test enriching an already-confirmed active transaction whose title/merchant was incomplete
        val txnId = database.transactionDao().insertTransactionEntity(
            TransactionEntity(
                title = "UPI Payment",
                description = "",
                amountPaise = 92000L,
                categoryId = 1L,
                transactionDate = baseTimestamp,
                paymentMethod = PaymentMethod.UPI,
                accountSource = "HDFC Bank **1234",
                transactionType = TransactionType.EXPENSE,
                transactionStatus = TransactionStatus.ACTIVE,
                source = TransactionSource.SMS,
                merchantName = null,
                referenceNumber = "734099887766",
                upiReferenceNumber = "734099887766"
            )
        )
        val emailForActive = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "Debit Alert",
            body = "Rs. 920.00 debited from A/c XX1234 paid to Zomato on 06-12-2026. UTR: 734099887766.",
            timestamp = baseTimestamp + 60_000L
        )!!
        val activeDupOutcome = coordinator.ingestDetectedTransaction(
            pending = toPendingEntity(emailForActive),
            externalMessageId = "gmail-enrich-active"
        )
        assertTrue(activeDupOutcome is IngestionOutcome.DuplicateSkipped)

        val updatedActive = database.transactionDao().getTransactionById(txnId)!!.transaction
        assertEquals("Zomato", updatedActive.merchantName)
        assertEquals("Zomato", updatedActive.title)
        assertEquals(92000L, updatedActive.amountPaise)
        assertEquals("HDFC Bank **1234", updatedActive.accountSource)
    }

    @Test
    fun fixture15_emailContainingMultipleCandidateReferencesPrefersExplicitUpiReference() {
        val parsed = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "Payment confirmation for Order ID ord_99887766",
            body = """
                Dear Customer,
                Google Pay Transaction ID: CICAgKD9876543
                Order ID: order_123456789
                Bank Reference Number: BNK99887766
                Rs. 1,150.00 has been debited from A/c XX1234 to VPA amazonpay@icici AMAZON PAY INDIA on 06-12-2026 16:00:00.
                UPI Reference Number: 634077889900
            """.trimIndent(),
            timestamp = baseTimestamp
        )

        assertNotNull(parsed)
        assertEquals("634077889900", parsed!!.upiReferenceNumber)
        assertNotEquals("CICAgKD9876543", parsed.upiReferenceNumber)
        assertNotEquals("BNK99887766", parsed.upiReferenceNumber)
        assertEquals("Amazon Pay India", parsed.merchant)
        assertEquals("Amazon Pay India", parsed.suggestedTitle)
    }

    private fun toPendingEntity(parsed: com.naman.rupeeflow.data.sms.ParsedSmsResult): PendingTransactionEntity {
        val ref = parsed.upiReferenceNumber ?: parsed.referenceNumber
        return PendingTransactionEntity(
            detectedAmountPaise = parsed.amountPaise,
            detectedType = parsed.type,
            detectedBank = parsed.bankName ?: "HDFC Bank",
            detectedAccount = parsed.accountLast4,
            detectedMerchant = parsed.merchant,
            rawMerchant = parsed.merchant,
            merchantNormalized = MerchantNormalizer.normalize(parsed.merchant).takeIf(String::isNotBlank),
            detectedTitle = parsed.suggestedTitle ?: parsed.merchant,
            sourcePackage = "gmail",
            phoneNumber = parsed.phoneNumber,
            upiId = parsed.upiId,
            referenceNumber = ref,
            upiReferenceNumber = parsed.upiReferenceNumber ?: ref,
            rawContent = parsed.rawBody,
            timestamp = parsed.timestamp,
            status = PendingStatus.PENDING,
            source = TransactionSource.EMAIL
        )
    }

    private fun encodeUrlBase64(text: String): String {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(StandardCharsets.UTF_8))
    }
}
