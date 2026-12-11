package com.naman.rupeeflow.data.email

import com.naman.rupeeflow.data.sms.ParsedSmsResult
import com.naman.rupeeflow.data.sms.SmsParser
import com.naman.rupeeflow.data.sms.parser.AmountExtractor
import com.naman.rupeeflow.data.sms.parser.NotificationCategory
import com.naman.rupeeflow.data.sms.parser.NotificationCategoryClassifier
import com.naman.rupeeflow.data.sms.parser.PaymentRecipientExtractor
import com.naman.rupeeflow.data.sms.parser.ReferenceExtractor
import com.naman.rupeeflow.domain.model.BankEmailSupportInfo
import com.naman.rupeeflow.domain.model.PaymentMethod
import com.naman.rupeeflow.domain.model.TransactionType
import java.util.Locale

data class BankEmailRule(
    val bankName: String,
    val trustedDomains: Set<String>,
    val bodyKeywords: Set<String>
)

object BankEmailSupportCatalog {

    val EMAIL_BANK_RULES: List<BankEmailRule> = listOf(
        BankEmailRule(
            bankName = "State Bank of India",
            trustedDomains = setOf("sbi.co.in", "onlinesbi.com", "sbicard.com", "sbi.com"),
            bodyKeywords = setOf("state bank of india", "sbi", "yono")
        ),
        BankEmailRule(
            bankName = "ICICI Bank",
            trustedDomains = setOf("icicibank.com", "icicibank.co.in"),
            bodyKeywords = setOf("icici bank", "imobile", "icicibank")
        ),
        BankEmailRule(
            bankName = "Axis Bank",
            trustedDomains = setOf("axisbank.com", "axis.bank.in"),
            bodyKeywords = setOf("axis bank", "axisbank")
        ),
        BankEmailRule(
            bankName = "Kotak Mahindra Bank",
            trustedDomains = setOf("kotak.com", "kotakbank.com"),
            bodyKeywords = setOf("kotak mahindra bank", "kotak bank", "kotak")
        ),
        BankEmailRule(
            bankName = "Bank of Baroda",
            trustedDomains = setOf("bankofbaroda.co.in", "bankofbaroda.com", "bobibanking.com"),
            bodyKeywords = setOf("bank of baroda", "bob world", "bob")
        ),
        BankEmailRule(
            bankName = "IDFC FIRST Bank",
            trustedDomains = setOf("idfcfirstbank.com"),
            bodyKeywords = setOf("idfc first", "idfcfirst")
        ),
        BankEmailRule(
            bankName = "IndusInd Bank",
            trustedDomains = setOf("indusind.com"),
            bodyKeywords = setOf("indusind bank", "indusind")
        ),
        BankEmailRule(
            bankName = "Yes Bank",
            trustedDomains = setOf("yesbank.in", "yesbank.com"),
            bodyKeywords = setOf("yes bank", "yesbank")
        ),
        BankEmailRule(
            bankName = "Federal Bank",
            trustedDomains = setOf("federalbank.co.in"),
            bodyKeywords = setOf("federal bank", "fedmobile")
        ),
        BankEmailRule(
            bankName = "Punjab National Bank",
            trustedDomains = setOf("pnb.co.in", "pnbindia.in"),
            bodyKeywords = setOf("punjab national bank", "pnb")
        ),
        BankEmailRule(
            bankName = "Canara Bank",
            trustedDomains = setOf("canarabank.com"),
            bodyKeywords = setOf("canara bank", "canarabank")
        ),
        BankEmailRule(
            bankName = "Union Bank of India",
            trustedDomains = setOf("unionbankofindia.co.in", "unionbankonline.co.in"),
            bodyKeywords = setOf("union bank of india", "union bank")
        ),
        BankEmailRule(
            bankName = "RBL Bank",
            trustedDomains = setOf("rblbank.com"),
            bodyKeywords = setOf("rbl bank", "rblbank")
        ),
        BankEmailRule(
            bankName = "AU Small Finance Bank",
            trustedDomains = setOf("aubank.in"),
            bodyKeywords = setOf("au small finance", "au bank", "aubank")
        ),
        BankEmailRule(
            bankName = "IDBI Bank",
            trustedDomains = setOf("idbibank.co.in", "idbi.com"),
            bodyKeywords = setOf("idbi bank", "idbi")
        ),
        BankEmailRule(
            bankName = "Bank of India",
            trustedDomains = setOf("bankofindia.co.in"),
            bodyKeywords = setOf("bank of india", "boi")
        ),
        BankEmailRule(
            bankName = "Indian Bank",
            trustedDomains = setOf("indianbank.in"),
            bodyKeywords = setOf("indian bank", "indianbank")
        ),
        BankEmailRule(
            bankName = "Central Bank of India",
            trustedDomains = setOf("centralbankofindia.co.in"),
            bodyKeywords = setOf("central bank of india")
        ),
        BankEmailRule(
            bankName = "South Indian Bank",
            trustedDomains = setOf("southindianbank.com"),
            bodyKeywords = setOf("south indian bank")
        ),
        BankEmailRule(
            bankName = "Karnataka Bank",
            trustedDomains = setOf("karnatakabank.com"),
            bodyKeywords = setOf("karnataka bank")
        ),
        BankEmailRule(
            bankName = "UCO Bank",
            trustedDomains = setOf("ucobank.com"),
            bodyKeywords = setOf("uco bank")
        ),
        BankEmailRule(
            bankName = "Bank of Maharashtra",
            trustedDomains = setOf("mahabank.co.in"),
            bodyKeywords = setOf("bank of maharashtra", "mahabank")
        ),
        BankEmailRule(
            bankName = "Indian Overseas Bank",
            trustedDomains = setOf("iob.in", "iobnet.co.in"),
            bodyKeywords = setOf("indian overseas bank", "iob")
        ),
        BankEmailRule(
            bankName = "DCB Bank",
            trustedDomains = setOf("dcbbank.com"),
            bodyKeywords = setOf("dcb bank")
        ),
        BankEmailRule(
            bankName = "Bandhan Bank",
            trustedDomains = setOf("bandhanbank.com"),
            bodyKeywords = setOf("bandhan bank")
        )
    )

    val ALL_TRUSTED_GMAIL_DOMAINS: List<String> by lazy {
        (listOf("hdfcbank.com", "hdfcbank.net") + EMAIL_BANK_RULES.flatMap { it.trustedDomains }).distinct()
    }

    val SUPPORT_CATALOG: List<BankEmailSupportInfo> by lazy {
        val hdfc = BankEmailSupportInfo(
            bankName = "HDFC Bank",
            smsSupported = true,
            emailSupported = true,
            notes = "Full template-aware Gmail & SMS detection"
        )
        val ruleEntries = EMAIL_BANK_RULES.map {
            BankEmailSupportInfo(
                bankName = it.bankName,
                smsSupported = true,
                emailSupported = true,
                notes = "Gmail domain & alert parser enabled (availability depends on user's bank email alert subscription)"
            )
        }
        val smsOnlyBanks = listOf(
            "Punjab & Sind Bank",
            "Equitas Small Finance Bank",
            "Ujjivan Small Finance Bank",
            "Jana Small Finance Bank",
            "ESAF Small Finance Bank"
        ).map { name ->
            BankEmailSupportInfo(
                bankName = name,
                smsSupported = true,
                emailSupported = false,
                notes = "SMS detection supported; standard transaction email alerts are not guaranteed"
            )
        }
        listOf(hdfc) + ruleEntries + smsOnlyBanks
    }

    fun buildGmailSyncQuery(sinceEpochSeconds: Long? = null): String {
        val fromClause = ALL_TRUSTED_GMAIL_DOMAINS.joinToString(
            prefix = "{",
            postfix = "}",
            separator = " "
        ) { "from:($it)" }
        val timeFilter = if (sinceEpochSeconds != null && sinceEpochSeconds > 0L) {
            // 24h overlap protects against timezone boundary / delayed Gmail indexing; ingestion keys keep it idempotent
            val overlapSeconds = (sinceEpochSeconds - 86_400L).coerceAtLeast(0L)
            "after:$overlapSeconds"
        } else {
            "newer_than:14d"
        }
        return "$timeFilter $fromClause"
    }
}

/**
 * ✅ Extensible multi-bank email parser sharing normalized text extraction, category rejection,
 * amount extraction, UTR/RRN validation, and recipient/title normalization with SMS detection.
 */
object MultiBankEmailParser : BankEmailParser {

    override val bankName: String = "Supported Indian Banks"

    private val ACCOUNT_LAST4_REGEX = Regex(
        "(?i)(?:a/c|acct|account|card)\\s*(?:no\\.?|number|ending\\s*(?:with|in)?)?\\s*[:\\-#]*\\s*[xX*]*(\\d{3,4})"
    )

    private val LABELED_MERCHANT_REGEX = Regex(
        "(?im)^(?:merchant|payee|payer|beneficiary|paid\\s*to|sent\\s*to|received\\s*from|to\\s*vpa|from\\s*vpa|towards)\\s*[:\\-]\\s*(.+)$"
    )

    private val NON_TXN_SUBJECT_OR_BODY_REGEX = Regex(
        "(?i)\\b(e-?statement|monthly\\s+statement|credit\\s+card\\s+statement|statement\\s+is\\s+ready|statement\\s+for|newsletter|offer|pre-?approved|loan\\s+offer|otp|one\\s+time\\s+password|kyc\\s+update|bill\\s+due\\s+reminder)\\b"
    )

    override fun canParse(fromHeader: String?, subject: String?, body: String?): Boolean {
        val address = EmailTextExtractor.extractAddress(fromHeader) ?: return false
        return resolveRule(address, subject, body) != null
    }

    fun resolveRule(fromHeaderOrAddress: String?, subject: String?, body: String?): BankEmailRule? {
        val address = EmailTextExtractor.extractAddress(fromHeaderOrAddress) ?: fromHeaderOrAddress?.trim()
        if (!address.isNullOrBlank()) {
            BankEmailSupportCatalog.EMAIL_BANK_RULES.firstOrNull { rule ->
                EmailTextExtractor.domainMatches(address, rule.trustedDomains)
            }?.let { return it }
        }
        val combined = listOfNotNull(fromHeaderOrAddress, subject, body).joinToString(" ").lowercase(Locale.ROOT)
        return BankEmailSupportCatalog.EMAIL_BANK_RULES.firstOrNull { rule ->
            rule.bodyKeywords.any { kw -> combined.contains(kw) }
        }
    }

    override fun parse(fromHeader: String?, subject: String?, body: String?, timestamp: Long): ParsedSmsResult? {
        val address = EmailTextExtractor.extractAddress(fromHeader) ?: return null
        val rule = resolveRule(address, subject, body) ?: return null

        val plainSubject = subject?.trim().orEmpty()
        val plainBody = EmailTextExtractor.toPlainText(body)
        val combined = listOf(plainSubject, plainBody).filter(String::isNotBlank).joinToString("\n").trim()
        if (combined.isBlank()) return null

        val lower = combined.lowercase(Locale.ROOT)
        if (NON_TXN_SUBJECT_OR_BODY_REGEX.containsMatchIn(plainSubject) ||
            (NON_TXN_SUBJECT_OR_BODY_REGEX.containsMatchIn(lower) &&
                !lower.contains("debited") &&
                !lower.contains("credited") &&
                !lower.contains("spent"))
        ) {
            return null
        }

        val classification = NotificationCategoryClassifier.classify(plainSubject, plainBody, rule.bankName)
        when (classification.category) {
            NotificationCategory.OTP,
            NotificationCategory.PROMOTIONAL,
            NotificationCategory.FAILED_TRANSACTION,
            NotificationCategory.BALANCE_UPDATE,
            NotificationCategory.INFORMATIONAL -> return null
            else -> Unit
        }

        val amountPaise = AmountExtractor.extract(combined)
        if (amountPaise <= 0L) return null

        val hasDebit = lower.contains("debited") || lower.contains("spent") ||
            lower.contains("paid") || lower.contains("withdrawn") ||
            lower.contains("sent") || lower.contains("deducted")
        val hasCredit = lower.contains("credited") || lower.contains("received") ||
            lower.contains("deposited") || lower.contains("refund") || lower.contains("reversed")

        if (!hasDebit && !hasCredit) return null

        val txnType = when {
            lower.contains("refund") || lower.contains("reversed") -> TransactionType.REFUND
            hasCredit && !hasDebit -> TransactionType.INCOME
            else -> TransactionType.EXPENSE
        }

        val paymentMethod = when {
            lower.contains("upi") || lower.contains("vpa") -> PaymentMethod.UPI
            lower.contains("credit card") -> PaymentMethod.CREDIT_CARD
            lower.contains("debit card") || lower.contains("card") -> PaymentMethod.DEBIT_CARD
            lower.contains("neft") || lower.contains("imps") || lower.contains("rtgs") || lower.contains("netbanking") -> PaymentMethod.BANK_TRANSFER
            lower.contains("atm") -> PaymentMethod.CASH
            else -> PaymentMethod.UPI
        }

        val refResult = ReferenceExtractor.extractUpiReferenceWithDiagnostics(combined)
        val utrRef = refResult.reference ?: ReferenceExtractor.extract(combined)
        val accountLast4 = ACCOUNT_LAST4_REGEX.find(combined)?.groupValues?.getOrNull(1)?.takeLast(4)

        val recipientInfo = PaymentRecipientExtractor.extract(combined)
        val labeledMerchant = LABELED_MERCHANT_REGEX.find(combined)?.groupValues?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.length >= 2 && !it.contains("account", ignoreCase = true) }
        val merchantName = (labeledMerchant ?: recipientInfo.merchantName)
            ?.takeUnless { it.equals(rule.bankName, ignoreCase = true) }
            ?.take(60)
        val suggestedTitle = merchantName ?: when (txnType) {
            TransactionType.REFUND -> "${rule.bankName} Refund"
            TransactionType.INCOME -> "${rule.bankName} Credit Alert"
            else -> "${rule.bankName} ${paymentMethod.displayName} Payment"
        }

        return ParsedSmsResult(
            isValidTransaction = true,
            amountPaise = amountPaise,
            type = txnType,
            bankName = rule.bankName,
            accountLast4 = accountLast4,
            merchant = merchantName,
            suggestedTitle = suggestedTitle,
            referenceNumber = utrRef,
            upiReferenceNumber = utrRef,
            paymentMethod = paymentMethod,
            timestamp = timestamp,
            rawSender = fromHeader,
            rawBody = SmsParser.sanitizeRawContent(combined),
            phoneNumber = recipientInfo.phoneNumber,
            upiId = recipientInfo.upiId
        )
    }
}
