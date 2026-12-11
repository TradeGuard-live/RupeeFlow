package com.naman.rupeeflow.data.email

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)

class HdfcEmailParserTest {
    @Test
    fun parsesHdfcTransactionEmailUsingSharedBankParser() {
        val result = HdfcEmailParser.parse(
            fromHeader = "HDFC Bank <alerts@hdfcbank.com>",
            subject = "UPI transaction alert",
            body = "Dear Customer, your A/c XX1234 has been debited by Rs. 850.00 on 02-Nov-2026 for UPI transaction to SWIGGY. UPI Ref 432190812345.",
            timestamp = 1793610000000L
        )
        assertNotNull(result)
        assertTrue(result!!.isValidTransaction)
        assertEquals(85000L, result.amountPaise)
        assertEquals("432190812345", result.referenceNumber)
    }

    @Test
    fun rejectsHdfcMarketingEmailThatOnlyMentionsAnAmount() {
        val result = HdfcEmailParser.parse(
            fromHeader = "HDFC Bank <offers@hdfcbank.com>",
            subject = "Special offer: save Rs. 500 today",
            body = "Explore our latest offers and rewards.",
            timestamp = System.currentTimeMillis()
        )
        assertNull(result)
    }

    @Test
    fun rejectsNonHdfcSenderDomain() {
        val result = HdfcEmailParser.parse(
            fromHeader = "HDFC Alerts <alerts@not-hdfc.example>",
            subject = "UPI transaction alert",
            body = "Your account debited by Rs. 100",
            timestamp = System.currentTimeMillis()
        )
        assertNull(result)
    }

    @Test
    fun parsesHdfcCreditEmailWithUtrAndMerchant() {
        val result = HdfcEmailParser.parse(
            fromHeader = "HDFC Bank <alerts@hdfcbank.net>",
            subject = "You have received money in your HDFC Bank Account",
            body = "Dear Customer, Rs. 12,500.50 has been credited to your account XX5678 on 05-Dec-2026 via UPI from ACME CONSULTING. UPI Ref No 612345678901.",
            timestamp = 1796448600000L
        )
        assertNotNull(result)
        assertTrue(result!!.isValidTransaction)
        assertEquals(com.naman.rupeeflow.domain.model.TransactionType.INCOME, result.type)
        assertEquals(1250050L, result.amountPaise)
        assertEquals("612345678901", result.referenceNumber)
        assertEquals("5678", result.accountLast4)
        assertEquals("HDFC Bank", result.bankName)
    }

    @Test
    fun parsesHtmlEmailWithTablesStylesAndEntities() {
        val htmlBody = """
            <html>
              <head><style>.muted{color:#888;font-size:12px;} body{font-family:Arial;}</style></head>
              <body>
                <script>trackOpen('abc');</script>
                <table>
                  <tr><td>Dear Customer,</td></tr>
                  <tr><td>Amount&nbsp;Debited:</td><td>&#8377;&nbsp;1,249.00</td></tr>
                  <tr><td>Account:</td><td>XX9012</td></tr>
                  <tr><td>Paid&nbsp;to:</td><td>ZOMATO ORDER</td></tr>
                  <tr><td>Reference&nbsp;Number:</td><td>701234567890</td></tr>
                </table>
                <p class="muted">Thank you for banking with HDFC Bank.</p>
              </body>
            </html>
        """.trimIndent()

        val result = EmailParserRegistry.parse(
            fromHeader = "HDFC Bank InstaAlerts <alerts@hdfcbank.net>",
            subject = "Alert: Debited via UPI",
            body = htmlBody,
            timestamp = 1796500000000L
        )
        assertNotNull(result)
        assertTrue(result!!.isValidTransaction)
        assertEquals(124900L, result.amountPaise)
        assertEquals(com.naman.rupeeflow.domain.model.TransactionType.EXPENSE, result.type)
        assertEquals("701234567890", result.referenceNumber)
        assertEquals("9012", result.accountLast4)
        assertFalse(result.rawBody.contains("<style>"))
        assertFalse(result.rawBody.contains("trackOpen"))
    }

    @Test
    fun parsesHdfcCardPurchaseEmail() {
        val result = HdfcEmailParser.parse(
            fromHeader = "HDFC Bank Cards <alerts@hdfcbank.com>",
            subject = "Transaction alert on your HDFC Bank Credit Card",
            body = "Thank you for using your HDFC Bank Card ending 4321 for Rs. 2,399.00 at AMAZON PAY INDIA on 06-Dec-2026 14:30:00. Auth Code 889911.",
            timestamp = 1796547600000L
        )
        assertNotNull(result)
        assertTrue(result!!.isValidTransaction)
        assertEquals(239900L, result.amountPaise)
        assertEquals(com.naman.rupeeflow.domain.model.TransactionType.EXPENSE, result.type)
        assertEquals("4321", result.accountLast4)
    }

    @Test
    fun rejectsOtpPromotionalStatementAndBalanceOnlyEmails() {
        val otp = HdfcEmailParser.parse(
            fromHeader = "HDFC Bank <alerts@hdfcbank.net>",
            subject = "One Time Password for transaction of Rs. 500",
            body = "482910 is your OTP for Rs. 500.00 transaction at Flipkart. Valid for 10 mins.",
            timestamp = System.currentTimeMillis()
        )
        val statement = HdfcEmailParser.parse(
            fromHeader = "HDFC Bank <statements@hdfcbank.net>",
            subject = "Your HDFC Bank E-Statement for Nov 2026",
            body = "Please find attached your monthly account statement. Total debits Rs. 15,000.00.",
            timestamp = System.currentTimeMillis()
        )
        val balanceOnly = HdfcEmailParser.parse(
            fromHeader = "HDFC Bank <alerts@hdfcbank.net>",
            subject = "Account Balance Alert",
            body = "Available balance in your HDFC Bank A/c XX1234 as on 06-Dec-2026 is Rs. 45,000.00.",
            timestamp = System.currentTimeMillis()
        )
        assertNull(otp)
        assertNull(statement)
        assertNull(balanceOnly)
    }

    @Test
    fun parsesValidTransactionEvenWithoutUtrReference() {
        val result = HdfcEmailParser.parse(
            fromHeader = "HDFC Bank <alerts@hdfcbank.net>",
            subject = "Debit Alert for your HDFC Bank Account",
            body = "Dear Customer, Rs. 320.00 has been debited from A/c XX1234 towards BLUE TOKAI COFFEE on 05-Dec-2026.",
            timestamp = 1796448600000L
        )
        assertNotNull(result)
        assertTrue(result!!.isValidTransaction)
        assertEquals(32000L, result.amountPaise)
        assertNull(result.referenceNumber)
    }

    @Test
    fun classifiesGmailNotificationsAccuratelyBetweenCompleteIncompleteNonTxnAndUnrelated() {
        val complete = EmailParserRegistry.parseGmailNotification(
            title = "HDFC Bank: UPI transaction alert",
            body = "Rs. 450.00 debited from A/c XX1234 to SWIGGY. UPI Ref 512345678901.",
            timestamp = 1796448600000L
        )
        assertTrue(complete is GmailNotificationParseOutcome.ParsedComplete)
        assertEquals(45000L, (complete as GmailNotificationParseOutcome.ParsedComplete).result.amountPaise)

        val incomplete = EmailParserRegistry.parseGmailNotification(
            title = "HDFC Bank - Alert: Update on your account XX1234",
            body = "Tap to view transaction alert details from HDFC Bank",
            timestamp = 1796448600000L
        )
        assertTrue(incomplete is GmailNotificationParseOutcome.IncompleteNeedsSync)

        val promo = EmailParserRegistry.parseGmailNotification(
            title = "HDFC Bank Pre-approved Loan Offer",
            body = "Get instant Rs. 5,00,000 personal loan offer today!",
            timestamp = 1796448600000L
        )
        assertTrue(promo is GmailNotificationParseOutcome.NonTransaction)

        val unrelated = EmailParserRegistry.parseGmailNotification(
            title = "Newsletter Weekly",
            body = "Top 10 Kotlin tips this week",
            timestamp = 1796448600000L
        )
        assertTrue(unrelated is GmailNotificationParseOutcome.NotBankEmail)
    }
}
