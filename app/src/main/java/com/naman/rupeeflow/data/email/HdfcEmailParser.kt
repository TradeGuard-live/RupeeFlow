package com.naman.rupeeflow.data.email

import com.naman.rupeeflow.data.sms.ParsedSmsResult
import com.naman.rupeeflow.data.sms.SmsParser
import com.naman.rupeeflow.data.sms.parser.AmountExtractor
import com.naman.rupeeflow.data.sms.parser.ExtractedRecipientInfo
import com.naman.rupeeflow.data.sms.parser.NotificationCategory
import com.naman.rupeeflow.data.sms.parser.NotificationCategoryClassifier
import com.naman.rupeeflow.data.sms.parser.PaymentRecipientExtractor
import com.naman.rupeeflow.data.sms.parser.ReferenceExtractionResult
import com.naman.rupeeflow.data.sms.parser.ReferenceExtractor
import com.naman.rupeeflow.domain.model.PaymentMethod
import com.naman.rupeeflow.domain.model.TransactionType
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

enum class HdfcEmailTemplate {
    UPI_DEBIT,
    UPI_CREDIT,
    CARD_PURCHASE,
    REFUND_REVERSAL,
    BANK_TRANSFER,
    GENERIC_ALERT
}

data class HdfcEmailParseDetails(
    val template: HdfcEmailTemplate,
    val parsedResult: ParsedSmsResult,
    val hasMerchant: Boolean,
    val hasTitle: Boolean,
    val hasUtr: Boolean,
    val rejectedUtrReasons: List<String>
)

/**
 * ✅ Modular, template-aware HDFC Bank email parser for HTML & plain-text alerts.
 * Decomposes HTML cleanup, direction/channel template classification, UTR/RRN extraction,
 * merchant/payee extraction, title resolution, and timestamp extraction into small functions.
 */
object HdfcEmailParser : BankEmailParser {

    override val bankName: String = "HDFC Bank"

    private val trustedDomains = setOf("hdfcbank.com", "hdfcbank.net")

    private val NON_TRANSACTION_EMAIL_REGEX = Regex(
        "(?i)\\b(e-statement|monthly\\s+statement|account\\s+statement|credit\\s+card\\s+statement|minimum\\s+amount\\s+due|total\\s+amount\\s+due|bill\\s+generated|pre-?approved|apply\\s*now|special\\s*offer|limited\\s*period|exclusive\\s*deal|lifetime\\s*free|reward\\s*points|loan\\s*offer|cashback\\s*offer|refer\\s*(?:&|and)?\\s*earn|discount\\s*voucher|unsubscribe)\\b"
    )

    private val TRANSACTION_EVIDENCE_REGEX = Regex(
        "(?i)(?:\\b(?:debited|credited|spent|paid|received|deposited|withdrawn|deducted|transferred|refund(?:ed)?|reversed|upi\\s+(?:transaction|txn|payment)|transaction\\s+(?:of|for)|txn\\s+(?:of|for))\\b|thank\\s+you\\s+for\\s+using\\s+(?:your\\s+)?hdfc\\s+bank\\s+(?:credit\\s+|debit\\s+)?card)"
    )

    private val DATE_TIME_PATTERNS = listOf(
        Regex("(\\d{2}[-/]\\d{2}[-/]\\d{4}\\s+\\d{2}:\\d{2}:\\d{2})"),
        Regex("(\\d{2}[-/][A-Za-z]{3}[-/]\\d{4}\\s+\\d{2}:\\d{2}:\\d{2})"),
        Regex("(\\d{2}[-/]\\d{2}[-/]\\d{2}\\s+\\d{2}:\\d{2}:\\d{2})"),
        Regex("(?i)(?:on\\s+)(\\d{2}[-/][A-Za-z]{3}[-/]\\d{2,4})"),
        Regex("(?i)(?:on\\s+)(\\d{2}[-/]\\d{2}[-/]\\d{2,4})")
    )

    private val DATE_TIME_FORMATTERS = listOf(
        DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss", Locale.ENGLISH),
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd-MMM-yyyy HH:mm:ss").toFormatter(Locale.ENGLISH),
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd/MMM/yyyy HH:mm:ss").toFormatter(Locale.ENGLISH),
        DateTimeFormatter.ofPattern("dd-MM-yy HH:mm:ss", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("dd/MM/yy HH:mm:ss", Locale.ENGLISH)
    )

    private val DATE_ONLY_FORMATTERS = listOf(
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd-MMM-yyyy").toFormatter(Locale.ENGLISH),
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd/MMM/yyyy").toFormatter(Locale.ENGLISH),
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd-MMM-yy").toFormatter(Locale.ENGLISH),
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd/MMM/yy").toFormatter(Locale.ENGLISH),
        DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("dd-MM-yy", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("dd/MM/yy", Locale.ENGLISH)
    )

    private val ACCOUNT_LAST4_PATTERNS = listOf(
        Regex("(?i)(?:a/c|acct|account|card)\\s*(?:no\\.?)?\\s*(?:ending\\s*(?:with|in)?\\s*)?[:\\-#]*\\s*[xX*]*(\\d{4})\\b"),
        Regex("(?i)(?:ending\\s*(?:with|in)?\\s*|[*xX]{2,})(\\d{4})\\b")
    )

    // ✅ Explicit labeled field patterns checked first on HDFC HTML tables & plain-text key-value emails
    private val LABELED_MERCHANT_PATTERNS = listOf(
        Regex("(?im)^\\s*(?:merchant\\s*name|merchant|payee\\s*name|payee|recipient\\s*name|recipient|beneficiary\\s*name|beneficiary|paid\\s*to|sent\\s*to|transferred\\s*to|received\\s*from|credited\\s*by|vendor|narration)\\s*[:\\-=]+\\s*(.+?)\\s*$"),
        Regex("(?i)(?:merchant\\s*name|payee\\s*name|beneficiary\\s*name|paid\\s*to|received\\s*from)\\s*[:\\-]\\s*([^\\n|;]+)")
    )

    // ✅ HDFC UPI templates pairing VPA + display name (both debit "to VPA" and credit "by VPA / from VPA")
    private val HDFC_VPA_WITH_NAME_PATTERNS = listOf(
        Regex("(?i)(?:to|towards)\\s+vpa\\s+([a-zA-Z0-9.\\-_]+@[a-zA-Z0-9.\\-_]+)(?:\\s+([a-zA-Z0-9&.,'\\-\\s]{2,45}?))(?=\\s+(?:on|via|using|with|for|ref|upi|utr|rrn|your|avl|bal)\\b|[\\n.]|$)"),
        Regex("(?i)(?:by|from)\\s+vpa\\s+([a-zA-Z0-9.\\-_]+@[a-zA-Z0-9.\\-_]+)(?:\\s+([a-zA-Z0-9&.,'\\-\\s]{2,45}?))(?=\\s+(?:on|via|using|with|for|ref|upi|utr|rrn|your|avl|bal|in)\\b|[\\n.]|$)")
    )

    // ✅ HDFC narrative templates ("Paid to Swiggy", "UPI payment to AMAZON", "Received from ABC Pvt Ltd", "at AMAZON PAY INDIA")
    private val HDFC_PREPOSITIONAL_MERCHANT_PATTERNS = listOf(
        Regex("(?i)(?:upi\\s+payment\\s+(?:to|towards)|paid\\s+to|sent\\s+to|transferred\\s+to|debited\\s+.*?(?:to|towards))\\s+(?:vpa\\s+[a-zA-Z0-9.\\-_@]+\\s+)?([a-zA-Z0-9@&.,'\\-\\s]{2,45}?)(?=\\s+(?:of\\s+(?:rs\\.?|inr|₹)|rs\\.?\\s*\\d|inr\\s*\\d|₹\\s*\\d|on|via|using|with|ref|upi|utr|rrn|your|avl|bal|from\\s+your|from\\s+a/c|is\\s+successful)\\b|[\\n;]|\\.(?:\\s|$)|$)"),
        Regex("(?i)(?:received\\s+from|money\\s+received\\s+from|credited\\s+.*?from|credited\\s+.*?by)\\s+(?:vpa\\s+[a-zA-Z0-9.\\-_@]+\\s+)?([a-zA-Z0-9@&.,'\\-\\s]{2,45}?)(?=\\s+(?:of\\s+(?:rs\\.?|inr|₹)|rs\\.?\\s*\\d|inr\\s*\\d|₹\\s*\\d|on|via|using|with|ref|upi|utr|rrn|your|avl|bal|to\\s+your|in\\s+your|in\\s+a/c)\\b|[\\n;]|\\.(?:\\s|$)|$)"),
        Regex("(?i)(?:thank\\s+you\\s+for\\s+using\\s+(?:your\\s+)?hdfc\\s+bank\\s+.*?card\\s+.*?\\bat\\s+|spent\\s+.*?\\bat\\s+|debited\\s+.*?\\bat\\s+)([a-zA-Z0-9@&.,'\\-\\s]{2,45}?)(?=\\s+(?:of\\s+(?:rs\\.?|inr|₹)|rs\\.?\\s*\\d|inr\\s*\\d|₹\\s*\\d|on|via|using|for|ref|upi|utr|rrn|your|avl|bal)\\b|[\\n;]|\\.(?:\\s|$)|$)")
    )

    private val GENERIC_OR_NOISE_MERCHANTS = setOf(
        "upi", "vpa", "payment", "transaction", "txn", "bank", "hdfc", "hdfc bank",
        "successful", "success", "debit", "debited", "credit", "credited", "reference",
        "ref", "utr", "rrn", "account", "a/c", "acct", "card", "credit card", "debit card",
        "your account", "your a/c", "your hdfc bank account", "unknown", "na", "none",
        "null", "customer", "dear customer", "alert", "debit alert", "upi transaction",
        "bank transaction", "payment successful", "online", "transfer", "self", "rs", "inr"
    )

    private val KNOWN_ACRONYMS = setOf("ABC", "KFC", "IBM", "HP", "BPCL", "HPCL", "IOCL", "IRCTC", "SBI", "HDFC", "ICICI", "ATM", "LLP")
    private val TITLE_LOWER_WORDS = setOf("and", "of", "the", "for", "at", "in", "on", "to", "from", "by", "via")
    private val GENERIC_FORBIDDEN_TITLES = setOf(
        "upi transaction",
        "bank transaction",
        "payment successful",
        "debit alert",
        "credit alert",
        "transaction alert",
        "upi txn",
        "hdfc bank",
        "hdfc",
        "bank",
        "expense",
        "income"
    )

    override fun canParse(fromHeader: String?, subject: String?, body: String?): Boolean {
        val sender = EmailTextExtractor.extractAddress(fromHeader) ?: return false
        return EmailTextExtractor.domainMatches(sender, trustedDomains)
    }

    override fun parse(
        fromHeader: String?,
        subject: String?,
        body: String?,
        timestamp: Long
    ): ParsedSmsResult? {
        return parseDetailed(fromHeader, subject, body, timestamp)?.parsedResult
    }

    /**
     * ✅ Modular end-to-end HDFC email parser returning extracted fields alongside template & UTR diagnostics.
     */
    fun parseDetailed(
        fromHeader: String?,
        subject: String?,
        body: String?,
        timestamp: Long
    ): HdfcEmailParseDetails? {
        if (!canParse(fromHeader, subject, body)) return null

        val cleanSubject = subject?.trim().orEmpty()
        val plainBody = EmailTextExtractor.toPlainText(body)
        val combined = listOf(cleanSubject, plainBody)
            .filter(String::isNotBlank)
            .joinToString("\n")
        if (combined.isBlank()) return null

        // Reject statements, marketing offers, OTPs, failed payments, and pure balance inquiries
        if (NON_TRANSACTION_EMAIL_REGEX.containsMatchIn(combined) && !hasStrongDirectPostingPhrase(combined)) {
            return null
        }

        val classification = NotificationCategoryClassifier.classify(
            title = cleanSubject,
            body = plainBody,
            senderOrPackage = "HDFCBK"
        )
        when (classification.category) {
            NotificationCategory.OTP,
            NotificationCategory.PROMOTIONAL,
            NotificationCategory.FAILED_TRANSACTION,
            NotificationCategory.BALANCE_UPDATE,
            NotificationCategory.INFORMATIONAL -> return null
            else -> Unit
        }

        if (!TRANSACTION_EVIDENCE_REGEX.containsMatchIn(combined)) return null

        val amountPaise = extractTransactionAmountPaise(plainBody, cleanSubject)
        if (amountPaise <= 0L) return null

        val (template, txnType, paymentMethod) = detectTemplateAndDirection(combined)
        val resolvedTimestamp = extractEmailTimestampOrFallback(combined, timestamp)
        val accountLast4 = extractAccountLast4(plainBody) ?: extractAccountLast4(cleanSubject)
        val refResult = extractUpiReferenceFromEmail(cleanSubject, plainBody)
        val recipient = extractMerchantAndPayee(cleanSubject, plainBody)

        val cleanMerchant = recipient.merchantName?.let(::formatMerchantDisplayName)
        val resolvedTitle = resolveTransactionTitle(
            merchant = cleanMerchant,
            recipient = recipient,
            template = template,
            txnType = txnType,
            subject = cleanSubject,
            plainBody = plainBody
        )

        val parsed = ParsedSmsResult(
            isValidTransaction = true,
            amountPaise = amountPaise,
            type = txnType,
            bankName = bankName,
            accountLast4 = accountLast4,
            merchant = cleanMerchant,
            suggestedTitle = resolvedTitle,
            phoneNumber = recipient.phoneNumber,
            upiId = recipient.upiId,
            referenceNumber = refResult.reference,
            upiReferenceNumber = refResult.reference,
            paymentMethod = paymentMethod,
            timestamp = resolvedTimestamp,
            rawSender = fromHeader,
            rawBody = SmsParser.sanitizeRawContent(combined)
        )

        return HdfcEmailParseDetails(
            template = template,
            parsedResult = parsed,
            hasMerchant = !cleanMerchant.isNullOrBlank(),
            hasTitle = resolvedTitle.isNotBlank(),
            hasUtr = !refResult.reference.isNullOrBlank(),
            rejectedUtrReasons = refResult.rejectedReasons
        )
    }

    /**
     * ✅ Detects HDFC email template + transaction direction (debit/credit/refund) + payment method.
     */
    fun detectTemplateAndDirection(content: String): Triple<HdfcEmailTemplate, TransactionType, PaymentMethod> {
        val lower = content.lowercase(Locale.ROOT)
        val isRefund = lower.contains("refund") || lower.contains("reversed") || lower.contains("reversal")
        val hasCredit = lower.contains("credited") || lower.contains("received") || lower.contains("deposited")
        val hasDebit = lower.contains("debited") || lower.contains("spent") || lower.contains("paid") ||
            lower.contains("withdrawn") || lower.contains("deducted") ||
            lower.contains("thank you for using") || lower.contains("used your hdfc bank")
        val hasCard = lower.contains("credit card") || lower.contains("debit card") || lower.contains("hdfc bank card")
        val hasUpi = lower.contains("upi") || lower.contains("vpa")
        val hasTransfer = lower.contains("neft") || lower.contains("rtgs") || lower.contains("imps") || lower.contains("netbanking")

        val txnType = when {
            isRefund -> TransactionType.REFUND
            hasCredit && !hasDebit -> TransactionType.INCOME
            hasDebit -> TransactionType.EXPENSE
            else -> TransactionType.EXPENSE
        }

        val paymentMethod = when {
            hasUpi -> PaymentMethod.UPI
            lower.contains("credit card") -> PaymentMethod.CREDIT_CARD
            lower.contains("debit card") || lower.contains("hdfc bank card") -> PaymentMethod.DEBIT_CARD
            lower.contains("atm") || lower.contains("cash") -> PaymentMethod.CASH
            hasTransfer -> PaymentMethod.BANK_TRANSFER
            else -> PaymentMethod.UPI
        }

        val template = when {
            txnType == TransactionType.REFUND -> HdfcEmailTemplate.REFUND_REVERSAL
            hasCard -> HdfcEmailTemplate.CARD_PURCHASE
            hasUpi && txnType == TransactionType.INCOME -> HdfcEmailTemplate.UPI_CREDIT
            hasUpi -> HdfcEmailTemplate.UPI_DEBIT
            hasTransfer -> HdfcEmailTemplate.BANK_TRANSFER
            else -> HdfcEmailTemplate.GENERIC_ALERT
        }
        return Triple(template, txnType, paymentMethod)
    }

    /**
     * ✅ Extracts UTR / RRN / UPI reference checking email body first, then subject.
     * Supports table/newline separation and rejects non-bank IDs, IFSCs, amounts, dates, and phones.
     */
    fun extractUpiReferenceFromEmail(subject: String, plainBody: String): ReferenceExtractionResult {
        val normalizedBody = normalizeTableLines(plainBody)
        val bodyResult = ReferenceExtractor.extractWithDiagnostics(normalizedBody)
        if (bodyResult.reference != null) return bodyResult

        val subjectResult = ReferenceExtractor.extractWithDiagnostics(subject)
        if (subjectResult.reference != null) return subjectResult

        return ReferenceExtractionResult(
            reference = null,
            rejectedReasons = (bodyResult.rejectedReasons + subjectResult.rejectedReasons).distinct()
        )
    }

    /**
     * ✅ Extracts merchant/recipient using HDFC email templates:
     * 1) Explicit labeled fields in HTML tables/text
     * 2) HDFC VPA + trailing payee/payer name (`to VPA vpa@bank NAME`)
     * 3) Prepositional phrases (`Paid to X`, `UPI payment to X`, `Received from X`, `at X`)
     * 4) Validated subject fallback & PaymentRecipientExtractor
     * Never mistakes bank names, VPAs, account numbers, phones, or status tokens for merchant names.
     */
    fun extractMerchantAndPayee(subject: String, plainBody: String): ExtractedRecipientInfo {
        val normalizedBody = normalizeTableLines(plainBody)

        // 1. Explicit key-value labels (HTML tables & structured HDFC alerts)
        for (pattern in LABELED_MERCHANT_PATTERNS) {
            for (match in pattern.findAll(normalizedBody)) {
                val raw = cleanTrailingMerchantClauses(match.groupValues[1])
                val classified = classifyCleanCandidate(raw)
                if (classified.merchantName != null || classified.upiId != null || classified.phoneNumber != null) {
                    if (classified.merchantName != null) return classified
                }
            }
        }

        // 2. HDFC VPA + Name pattern (`to VPA swiggy@icici SWIGGY`, `by VPA abc@icici ABC PVT LTD`)
        var capturedVpa: String? = null
        var capturedPhone: String? = null
        for (pattern in HDFC_VPA_WITH_NAME_PATTERNS) {
            val match = pattern.find(normalizedBody) ?: continue
            val vpa = match.groupValues.getOrNull(1)?.trim()
            val trailing = match.groupValues.getOrNull(2)?.trim()?.let(::cleanTrailingMerchantClauses)
            val vpaInfo = vpa?.let { PaymentRecipientExtractor.classifyCandidate(it) } ?: ExtractedRecipientInfo()
            capturedVpa = vpaInfo.upiId ?: vpa
            capturedPhone = vpaInfo.phoneNumber
            val trailingMerchant = trailing?.let(::validateMerchantToken)
            if (trailingMerchant != null) {
                return ExtractedRecipientInfo(
                    merchantName = trailingMerchant,
                    phoneNumber = capturedPhone,
                    upiId = capturedVpa
                )
            }
        }

        // 3. HDFC narrative phrasing in body (`Paid to Zomato`, `UPI payment to AMAZON`, `Received from ABC Pvt Ltd`)
        for (pattern in HDFC_PREPOSITIONAL_MERCHANT_PATTERNS) {
            for (match in pattern.findAll(normalizedBody)) {
                val raw = cleanTrailingMerchantClauses(match.groupValues[1])
                val classified = classifyCleanCandidate(raw)
                if (classified.merchantName != null) {
                    return classified.copy(
                        upiId = classified.upiId ?: capturedVpa,
                        phoneNumber = classified.phoneNumber ?: capturedPhone
                    )
                }
                if (capturedVpa == null && classified.upiId != null) capturedVpa = classified.upiId
                if (capturedPhone == null && classified.phoneNumber != null) capturedPhone = classified.phoneNumber
            }
        }

        // 4. Explicit merchant/payee phrase in subject (e.g. Subject: "Paid Rs. 250 to Swiggy")
        for (pattern in HDFC_PREPOSITIONAL_MERCHANT_PATTERNS) {
            for (match in pattern.findAll(subject)) {
                val raw = cleanTrailingMerchantClauses(match.groupValues[1])
                val classified = classifyCleanCandidate(raw)
                if (classified.merchantName != null) {
                    return classified.copy(
                        upiId = classified.upiId ?: capturedVpa,
                        phoneNumber = classified.phoneNumber ?: capturedPhone
                    )
                }
            }
        }

        // 5. General recipient fallback
        val fallback = PaymentRecipientExtractor.extract(normalizedBody)
        val validatedFallbackMerchant = fallback.merchantName?.let(::validateMerchantToken)
        if (validatedFallbackMerchant != null) {
            return fallback.copy(
                merchantName = validatedFallbackMerchant,
                upiId = fallback.upiId ?: capturedVpa,
                phoneNumber = fallback.phoneNumber ?: capturedPhone
            )
        }

        return ExtractedRecipientInfo(
            merchantName = null,
            phoneNumber = fallback.phoneNumber ?: capturedPhone,
            upiId = fallback.upiId ?: capturedVpa
        )
    }

    /**
     * ✅ Generates a meaningful transaction title:
     * Uses extracted merchant first, else meaningful description from email context,
     * never emitting generic noise like "UPI Transaction" or unvalidated raw email subjects.
     */
    fun resolveTransactionTitle(
        merchant: String?,
        recipient: ExtractedRecipientInfo,
        template: HdfcEmailTemplate,
        txnType: TransactionType,
        subject: String,
        plainBody: String
    ): String {
        if (!merchant.isNullOrBlank()) return merchant

        val combinedLower = "${subject.lowercase(Locale.ROOT)}\n${plainBody.lowercase(Locale.ROOT)}"

        // Explicit meaningful narration/description if present
        val narration = Regex("(?im)^\\s*(?:narration|description|remarks|purpose)\\s*[:\\-=]+\\s*(.+?)\\s*$")
            .find(normalizeTableLines(plainBody))
            ?.groupValues?.getOrNull(1)
            ?.let(::cleanTrailingMerchantClauses)
            ?.takeIf { isMeaningfulTitleCandidate(it) }
        if (narration != null) {
            return formatMerchantDisplayName(narration)
        }

        // Domain-specific meaningful descriptions when merchant name isn't present
        val descriptiveContext = when {
            Regex("\\b(salary|payroll|stipend)\\b").containsMatchIn(combinedLower) -> "Salary Credit"
            Regex("\\b(electricity|power\\s+bill|bescom|tata\\s+power)\\b").containsMatchIn(combinedLower) -> "Electricity Bill"
            Regex("\\b(broadband|wifi|internet\\s+bill|recharge|mobile\\s+bill)\\b").containsMatchIn(combinedLower) -> "Bill / Recharge"
            Regex("\\b(petrol|diesel|fuel|iocl|bpcl|hpcl)\\b").containsMatchIn(combinedLower) -> "Fuel Purchase"
            Regex("\\b(atm\\s+withdrawal|cash\\s+withdrawn|withdrawn\\s+at\\s+atm)\\b").containsMatchIn(combinedLower) -> "ATM Cash Withdrawal"
            Regex("\\b(interest\\s+credited)\\b").containsMatchIn(combinedLower) -> "Bank Interest Credit"
            Regex("\\b(auto\\s*-?pay|mandate|si\\s+execution|standing\\s+instruction)\\b").containsMatchIn(combinedLower) -> "AutoPay / Mandate"
            else -> null
        }
        if (descriptiveContext != null) return descriptiveContext

        if (!recipient.phoneNumber.isNullOrBlank()) {
            return if (txnType == TransactionType.INCOME) {
                "Received from ${recipient.phoneNumber}"
            } else {
                "Payment to ${recipient.phoneNumber}"
            }
        }
        if (!recipient.upiId.isNullOrBlank()) {
            return if (txnType == TransactionType.INCOME) {
                "Received from ${recipient.upiId}"
            } else {
                "Payment to ${recipient.upiId}"
            }
        }

        return when (template) {
            HdfcEmailTemplate.REFUND_REVERSAL -> "Merchant Refund"
            HdfcEmailTemplate.CARD_PURCHASE -> "HDFC Card Purchase"
            HdfcEmailTemplate.BANK_TRANSFER -> if (txnType == TransactionType.INCOME) "Bank Transfer Credit" else "Bank Transfer Debit"
            HdfcEmailTemplate.UPI_CREDIT -> "UPI Receipt"
            HdfcEmailTemplate.UPI_DEBIT -> "UPI Merchant Payment"
            HdfcEmailTemplate.GENERIC_ALERT -> if (txnType == TransactionType.INCOME) "HDFC Account Credit" else "HDFC Account Debit"
        }
    }

    private fun extractTransactionAmountPaise(plainBody: String, subject: String): Long {
        val bodyAmt = AmountExtractor.extract(plainBody)
        if (bodyAmt > 0L) return bodyAmt
        return AmountExtractor.extract(subject)
    }

    private fun extractAccountLast4(text: String): String? {
        for (pattern in ACCOUNT_LAST4_PATTERNS) {
            val match = pattern.find(text)?.groupValues?.getOrNull(1)
            if (!match.isNullOrBlank()) return match
        }
        return null
    }

    private fun normalizeTableLines(text: String): String {
        // Collapses label:\nvalue pairs (common in HTML <div>/<p> inside table cells) onto one line
        return Regex("(?im)(upi\\s*(?:transaction|txn)?\\s*(?:reference|ref\\.?)\\s*(?:no\\.?|number|id)?|utr\\s*(?:no\\.?|number)?|rrn\\s*(?:no\\.?|number)?|reference\\s*(?:no\\.?|number)|ref\\.?\\s*no\\.?|merchant\\s*name|merchant|payee\\s*name|payee|paid\\s*to|received\\s*from|beneficiary\\s*name|narration)\\s*[:\\-]?\\s*\\n+\\s*")
            .replace(text) { m -> "${m.groupValues[1]}: " }
    }

    private fun cleanTrailingMerchantClauses(raw: String): String {
        var cleaned = raw.trim()
        if (cleaned.contains("\n")) cleaned = cleaned.substringBefore("\n")
        cleaned = cleaned.replace(
            Regex("(?i)\\s+(?:of\\s+(?:rs\\.?|inr|₹)|(?:rs\\.?|inr|₹)\\s*\\d|on|via|using|with|for|ref(?:erence)?|upi\\s+ref|utr|rrn|avl\\s*bal|available\\s*balance|is\\s+successful|your\\s+upi).*$"),
            ""
        )
        return cleaned
            .trim()
            .trimStart(':', '-', '=', '|', '*', '#', '"', '\'')
            .trimEnd('.', ',', ';', ':', '-', '|', '"', '\'')
            .replace(Regex("\\s+"), " ")
    }

    private fun classifyCleanCandidate(rawCandidate: String): ExtractedRecipientInfo {
        if (rawCandidate.isBlank()) return ExtractedRecipientInfo()
        val firstPass = PaymentRecipientExtractor.classifyCandidate(rawCandidate)
        val validMerchant = firstPass.merchantName?.let(::validateMerchantToken)
            ?: validateMerchantToken(rawCandidate)
        return firstPass.copy(merchantName = validMerchant)
    }

    private fun validateMerchantToken(candidate: String): String? {
        val trimmed = cleanTrailingMerchantClauses(candidate)
        if (trimmed.isBlank()) return null
        if (trimmed.contains("@")) return null
        if (trimmed.count { it.isLetter() } < 2) return null

        // Reject account/card tokens (e.g. "A/c XX1234", "**1234", "HDFC0001234")
        val lower = trimmed.lowercase(Locale.ROOT)
        if (GENERIC_OR_NOISE_MERCHANTS.contains(lower)) return null
        if (Regex("(?i)^(?:a/c|acct|account|card)\\b.*").matches(lower)) return null
        if (Regex("^[xX*]+\\d+$").matches(trimmed)) return null
        if (Regex("^[A-Z]{4}0[A-Z0-9]{6}$").matches(trimmed.uppercase(Locale.ROOT))) return null
        if (Regex("^(?:\\+?91)?[6-9]\\d{9}$").matches(trimmed.replace(Regex("[\\s\\-]"), ""))) return null
        if (Regex("(?i)^(?:hdfc|icici|sbi|axis|kotak)(?:\\s+bank)?(?:\\s+account)?$").matches(lower)) return null

        // If PaymentRecipientExtractor rejects it as bank/provider/phone/digits, respect that
        val recheck = PaymentRecipientExtractor.classifyCandidate(trimmed)
        if (recheck.phoneNumber != null || recheck.upiId != null) return null
        if (recheck.merchantName == null) return null

        return trimmed.take(45).trim()
    }

    private fun formatMerchantDisplayName(raw: String): String {
        val clean = raw.trim().replace(Regex("\\s+"), " ")
        val letters = clean.filter { it.isLetter() }
        if (letters.isEmpty()) return clean

        val isAllUpper = letters.all { it.isUpperCase() }
        val isAllLower = letters.all { it.isLowerCase() }
        if (!isAllUpper && !isAllLower) return clean

        val words = clean.split(' ')
        return words.mapIndexed { idx, word ->
            val upper = word.uppercase(Locale.ROOT)
            val lower = word.lowercase(Locale.ROOT)
            when {
                KNOWN_ACRONYMS.contains(upper) -> upper
                idx > 0 && TITLE_LOWER_WORDS.contains(lower) -> lower
                lower == "pvt" || lower == "ltd" -> lower.replaceFirstChar { it.titlecase(Locale.ENGLISH) }
                else -> lower.replaceFirstChar { it.titlecase(Locale.ENGLISH) }
            }
        }.joinToString(" ")
    }

    private fun isMeaningfulTitleCandidate(candidate: String): Boolean {
        val lower = candidate.trim().lowercase(Locale.ROOT)
        if (lower.length < 3 || candidate.count { it.isLetter() } < 3) return false
        if (GENERIC_FORBIDDEN_TITLES.contains(lower)) return false
        if (GENERIC_OR_NOISE_MERCHANTS.contains(lower)) return false
        return true
    }

    private fun hasStrongDirectPostingPhrase(content: String): Boolean {
        return Regex(
            "(?i)\\b(?:has\\s+been\\s+(?:debited|credited)|debited\\s+from\\s+(?:your\\s+)?a/c|credited\\s+to\\s+(?:your\\s+)?a/c)\\b"
        ).containsMatchIn(content)
    }

    private fun extractEmailTimestampOrFallback(
        content: String,
        fallbackTimestamp: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long {
        for (pattern in DATE_TIME_PATTERNS) {
            val match = pattern.find(content)?.groupValues?.getOrNull(1)?.trim() ?: continue
            for (fmt in DATE_TIME_FORMATTERS) {
                try {
                    val ldt = LocalDateTime.parse(match, fmt)
                    return ldt.atZone(zoneId).toInstant().toEpochMilli()
                } catch (_: Exception) {
                }
            }
            for (fmt in DATE_ONLY_FORMATTERS) {
                try {
                    val ld = LocalDate.parse(match, fmt)
                    val fallbackInstant = java.time.Instant.ofEpochMilli(fallbackTimestamp).atZone(zoneId)
                    val resolvedDateTime = if (fallbackInstant.toLocalDate() == ld) {
                        fallbackInstant.toLocalDateTime()
                    } else {
                        ld.atTime(fallbackInstant.toLocalTime())
                    }
                    return resolvedDateTime.atZone(zoneId).toInstant().toEpochMilli()
                } catch (_: Exception) {
                }
            }
        }
        return fallbackTimestamp
    }
}
