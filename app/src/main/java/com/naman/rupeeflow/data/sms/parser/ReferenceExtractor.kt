package com.naman.rupeeflow.data.sms.parser

import java.util.Locale
import java.util.regex.Pattern

data class ReferenceExtractionResult(
    val reference: String? = null,
    val rejectedReasons: List<String> = emptyList()
)

object ReferenceExtractor {

    // Labels indicating non-UPI / app-internal / order IDs that must NEVER be extracted as UPI references
    private val APP_INTERNAL_OR_ORDER_LABELS = listOf(
        "google pay transaction id",
        "google transaction id",
        "gpay transaction id",
        "gpay txn id",
        "phonepe transaction id",
        "phonepe txn id",
        "paytm order id",
        "merchant order id",
        "order id",
        "order no",
        "order #",
        "order ref",
        "order reference",
        "ticket id",
        "booking id",
        "invoice no",
        "bill id",
        "ifsc"
    )

    // Contextual patterns indicating account numbers, phone numbers, or helplines
    private val ACCOUNT_PATTERNS = listOf(
        Pattern.compile("(?i)(?:a/c|account|acct|ac|card)\\s*(?:no\\.?)?\\s*(?:ending\\s*(?:with|in)?\\s*|number\\s*(?:is)?\\s*)?[xX*]*(\\d{4,18})"),
        Pattern.compile("(?i)(?:in|to|from)\\s+(?:a/c|account|acct|ac)\\s*[xX*]*(\\d{4,18})")
    )

    private val HELPLINE_PATTERNS = listOf(
        Pattern.compile("(?i)(?:call|helpline|toll\\s*free|contact|dial|sms\\s+block|customer\\s+care)\\s*[:#-]?\\s*(?:\\+?91[\\s-]?)?(\\d{6,15})")
    )

    private val OTP_PATTERNS = listOf(
        Pattern.compile("(?i)(?:\\botp|one\\s*time\\s*password|verification\\s*code|code\\s*is)\\s*[:#-]?\\s*(\\d{4,8})")
    )

    // ✅ Pattern hierarchy checks explicit UPI/UTR/RRN labels before general Bank/Reference numbers.
    // Connector accepts ':', '=', '-', '#', whitespace/newline, and literal 'is' (e.g. "number is 634012345678").
    private val UPI_REF_LABELED_PATTERNS = listOf(
        // 1. Direct UPI prefix with 12 digits: UPI:432612345678, UPI/CR/432612345678, UPI/P2A/432612345678
        Pattern.compile("(?i)(?:\\bupi[\\s:/-]+(?:(?:cr|dr|p2a|p2p|rev|inw|inward)[\\s:/-]+)?)([0-9]{12})\\b"),

        // 2. UPI Reference Number / UPI Transaction Reference Number / UPI Ref No / UPI Txn ID / UPI Transaction ID
        Pattern.compile("(?i)(?:\\bupi\\s*(?:transaction|txn)?\\s*(?:reference|ref\\.?)\\s*(?:no\\.?|id|num|number)?)\\s*(?:[:=#-]+|\\bis\\b)?\\s*([0-9a-zA-Z]{6,35})"),
        Pattern.compile("(?i)(?:\\bupi\\s*(?:transaction|txn)\\s*(?:id|no\\.?|num|number))\\s*(?:[:=#-]+|\\bis\\b)?\\s*([0-9a-zA-Z]{6,35})"),

        // 3. UTR / UTR No / UTR Number / Ref UTR / UTR: / UTR/ / UTR-
        Pattern.compile("(?i)(?:(?:\\bref\\s*)?\\butr\\.?\\s*(?:no\\.?|id|num|number)?)\\s*(?:[:/#=-]+|\\bis\\b)?\\s*([0-9a-zA-Z]{6,35})"),

        // 4. RRN / RRN No / RRN Number
        Pattern.compile("(?i)(?:\\brrn\\.?\\s*(?:no\\.?|id|num|number)?)\\s*(?:[:/#=-]+|\\bis\\b)?\\s*([0-9a-zA-Z]{6,35})"),

        // 5. Transaction Reference Number / Txn Ref No / Transaction ID / Txn ID (requires explicit ref/id/no keyword!)
        Pattern.compile("(?i)(?:\\b(?:transaction|txn)[\\s.]*(?:reference|ref\\.?)[\\s.]*(?:no\\.?|id|num|number)?)\\s*(?:[:=#-]+|\\bis\\b)?\\s*([0-9a-zA-Z]{6,35})"),
        Pattern.compile("(?i)(?:\\b(?:transaction|txn)[\\s.]*(?:id|no\\.?|num|number))\\s*(?:[:=#-]+|\\bis\\b)?\\s*([0-9a-zA-Z]{6,35})"),

        // 6. Bank Reference Number / Bank Ref No / Bank Ref. No.
        Pattern.compile("(?i)(?:\\bbank\\s*(?:reference|ref\\.?)\\s*(?:no\\.?|id|num|number)?)\\s*(?:[:=#-]+|\\bis\\b)?\\s*([0-9a-zA-Z]{6,35})"),

        // 7. Reference No / Ref No / Reference Number / Ref. No.
        Pattern.compile("(?i)(?:\\b(?:reference|ref\\.?)\\s*(?:no\\.?|num|number|#))\\s*(?:[:=#-]+|\\bis\\b)?\\s*([0-9a-zA-Z]{6,35})"),

        // 8. App-specific ref: PhonePe Ref, GPay Ref, Google Pay Ref
        Pattern.compile("(?i)(?:\\b(?:phonepe|gpay|google\\s*pay)\\s*(?:reference|ref\\.?)\\s*(?:no\\.?|id)?)\\s*(?:[:=#-]+|\\bis\\b)?\\s*([0-9a-zA-Z]{6,35})"),

        // 9. Direct IMPS / NEFT / RTGS reference
        Pattern.compile("(?i)(?:\\b(?:imps|neft|rtgs)[\\s:/-]+(?:(?:ref(?:erence)?\\.?\\s*(?:no\\.?)?|(?:cr|dr|p2a|p2p|inw|inward))[\\s:/-]+)?)([0-9a-zA-Z]{6,35})\\b"),

        // 10. Slash or colon delimited UTR / INF Inward
        Pattern.compile("(?i)(?:\\b(?:utr|inf/inward)[\\s:/-]+)([0-9a-zA-Z]{6,35})\\b"),

        // 11. Explicit Ref with separator (6+ characters)
        Pattern.compile("(?i)(?:\\bref\\.?)\\s*[:=#-]+\\s*([0-9a-zA-Z]{6,35})")
    )

    // Fallback general reference patterns
    private val GENERAL_FALLBACK_PATTERNS = listOf(
        Pattern.compile("(?i)(?:\\b(?:imps|neft|rtgs)\\s*(?:ref(?:erence)?\\.?|no\\.?)?)[\\s:=#-]+([0-9a-zA-Z]{6,35})"),
        Pattern.compile("(?i)(?:\\b(?:txn\\s*id|transaction\\s*id))[\\s:=#-]+([0-9a-zA-Z]{6,35})"),
        Pattern.compile("(?i)(?:\\b(?:reference|ref\\.?))[\\s:=#-]+(?:no\\.?\\s*[:=#-]*\\s*)?([0-9a-zA-Z]{6,35})")
    )

    private val INDIAN_PHONE_REGEX = Regex("^[6-9]\\d{9}$")
    private val DATE_YYYYMMDD_REGEX = Regex("^(?:19|20)\\d{6}$")
    private val DATE_DDMMYYYY_REGEX = Regex("^\\d{2}(?:0[1-9]|1[0-2])(?:19|20)\\d{2}$")
    private val IFSC_REGEX = Regex("^[A-Z]{4}0[A-Z0-9]{6}$")

    private val RESERVED_WORDS = setOf(
        "SUCCESSFUL", "PENDING", "AMOUNT", "BALANCE", "RUPEES", "INR", "DEBITED", "CREDITED",
        "ACCOUNT", "PAYMENT", "TRANSFER", "TRANSACTION", "WALLET", "FAILED", "REVERSED", "REFUND",
        "NUMBER", "REFERENCE", "DETAILS", "SUMMARY", "STATUS", "UPDATE", "ALERT", "CUSTOMER"
    )

    fun extractUpiReference(smsBody: String): String? = extractUpiReferenceWithDiagnostics(smsBody).reference

    fun extractUpiReferenceWithDiagnostics(smsBody: String): ReferenceExtractionResult {
        val trimmed = smsBody.trim()
        if (trimmed.isBlank()) return ReferenceExtractionResult()

        val rejections = mutableListOf<String>()
        for (pattern in UPI_REF_LABELED_PATTERNS) {
            val matcher = pattern.matcher(trimmed)
            while (matcher.find()) {
                val candidate = matcher.group(1)?.trim()
                    ?.trimStart('(', '[', '{', '<', '"', '\'', '/', '-', '#')
                    ?.trimEnd('.', ',', ';', ':', ')', ']', '}', '>', '"', '\'', '/', '-')
                    ?: continue
                val rejectionReason = validateCandidateReason(candidate, trimmed, matcher.start(), matcher.end(1))
                if (rejectionReason == null) {
                    return ReferenceExtractionResult(candidate, rejections)
                } else {
                    rejections += rejectionReason
                }
            }
        }
        return ReferenceExtractionResult(null, rejections)
    }

    fun extract(smsBody: String): String? = extractWithDiagnostics(smsBody).reference

    fun extractWithDiagnostics(smsBody: String): ReferenceExtractionResult {
        val upiResult = extractUpiReferenceWithDiagnostics(smsBody)
        if (upiResult.reference != null) return upiResult

        val trimmed = smsBody.trim()
        if (trimmed.isBlank()) return ReferenceExtractionResult()

        val rejections = upiResult.rejectedReasons.toMutableList()
        for (pattern in GENERAL_FALLBACK_PATTERNS) {
            val matcher = pattern.matcher(trimmed)
            while (matcher.find()) {
                val candidate = matcher.group(1)?.trim()
                    ?.trimStart('(', '[', '{', '<', '"', '\'', '/', '-', '#')
                    ?.trimEnd('.', ',', ';', ':', ')', ']', '}', '>', '"', '\'', '/', '-')
                    ?: continue
                val rejectionReason = validateCandidateReason(candidate, trimmed, matcher.start(), matcher.end(1))
                if (rejectionReason == null) {
                    return ReferenceExtractionResult(candidate, rejections)
                } else {
                    rejections += rejectionReason
                }
            }
        }
        return ReferenceExtractionResult(null, rejections)
    }

    /**
     * ✅ Validates a candidate reference token and returns a non-sensitive rejection reason code if invalid.
     */
    private fun validateCandidateReason(
        candidate: String,
        fullText: String,
        matchStart: Int,
        valueEnd: Int
    ): String? {
        if (candidate.length !in 6..35) return "LENGTH_OUT_OF_RANGE"

        val candidateUpper = candidate.uppercase(Locale.ROOT)
        if (RESERVED_WORDS.contains(candidateUpper)) return "RESERVED_WORD"

        // ✅ Real bank references (UTR / RRN / NEFT / IMPS / HDFC Refs) always contain at least one digit.
        if (!candidate.any { it.isDigit() }) return "NO_DIGITS"

        // ✅ Reject IFSC codes (e.g. HDFC0001234)
        if (IFSC_REGEX.matches(candidateUpper)) return "IFSC_CODE"

        // ✅ Reject currency amounts directly preceded by Rs/INR/₹ or decimal fractions
        val beforeCandidate = fullText.substring((matchStart - 12).coerceAtLeast(0), matchStart).lowercase(Locale.ROOT)
        val afterCandidate = fullText.substring(valueEnd.coerceAtMost(fullText.length), (valueEnd + 4).coerceAtMost(fullText.length))
        if (Regex("(?:rs\\.?|inr|₹)\\s*$").containsMatchIn(beforeCandidate) || afterCandidate.startsWith(".00")) {
            return "CURRENCY_AMOUNT"
        }

        // 1. Check immediate label context (stay within the same sentence/line so earlier clauses do not bleed)
        val lookbackStart = (matchStart - 48).coerceAtLeast(0)
        val rawPreceding = fullText.substring(lookbackStart, matchStart).lowercase(Locale.ROOT)
        val precedingText = rawPreceding
            .substringAfterLast('\n')
            .substringAfterLast(". ")
            .substringAfterLast(';')
        for (negLabel in APP_INTERNAL_OR_ORDER_LABELS) {
            if (precedingText.contains(negLabel)) {
                return "APP_OR_ORDER_ID"
            }
        }

        // 2. Reject Google Pay internal transaction IDs
        if (candidate.startsWith("CICAg", ignoreCase = true) || candidate.startsWith("CICA", ignoreCase = true)) {
            return "GPAY_INTERNAL_ID"
        }

        // 3. Reject PhonePe internal transaction IDs
        if (Regex("(?i)^[TP]\\d{14,}$").matches(candidate) || Regex("(?i)^T[0-9A-Z]{18,}$").matches(candidate)) {
            return "PHONEPE_INTERNAL_ID"
        }

        // 4. Reject Order IDs
        if (candidate.startsWith("order_", ignoreCase = true) ||
            candidate.startsWith("ord_", ignoreCase = true) ||
            candidate.startsWith("OD_", ignoreCase = true) ||
            candidate.contains("_")
        ) {
            return "ORDER_PREFIX"
        }

        // 5. Reject 10-digit Indian Mobile Numbers
        if (INDIAN_PHONE_REGEX.matches(candidate)) {
            return "MOBILE_NUMBER"
        }

        // 6. Reject Calendar Dates formatted as YYYYMMDD or DDMMYYYY
        if (DATE_YYYYMMDD_REGEX.matches(candidate) || DATE_DDMMYYYY_REGEX.matches(candidate)) {
            return "DATE_TOKEN"
        }

        // 7. Reject account numbers
        for (pattern in ACCOUNT_PATTERNS) {
            val matcher = pattern.matcher(fullText)
            while (matcher.find()) {
                val acctNumber = matcher.group(1)?.trim()
                if (!acctNumber.isNullOrBlank() && candidate == acctNumber) {
                    return "ACCOUNT_NUMBER"
                }
            }
        }

        // 8. Reject helpline numbers
        for (pattern in HELPLINE_PATTERNS) {
            val matcher = pattern.matcher(fullText)
            while (matcher.find()) {
                val helpline = matcher.group(1)?.trim()
                if (!helpline.isNullOrBlank() && candidate == helpline) {
                    return "HELPLINE_NUMBER"
                }
            }
        }

        // 9. Reject OTP numbers
        for (pattern in OTP_PATTERNS) {
            val matcher = pattern.matcher(fullText)
            while (matcher.find()) {
                val otp = matcher.group(1)?.trim()
                if (!otp.isNullOrBlank() && candidate == otp) {
                    return "OTP_TOKEN"
                }
            }
        }

        return null
    }
}
