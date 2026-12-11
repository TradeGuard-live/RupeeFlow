package com.naman.rupeeflow.data.sms.parser

import java.util.Locale
import java.util.regex.Pattern

data class ExtractedRecipientInfo(
    val merchantName: String? = null,
    val phoneNumber: String? = null,
    val upiId: String? = null,
    val referenceNumber: String? = null
)

object PaymentRecipientExtractor {

    private val INDIAN_PHONE_REGEX = Regex("^(?:\\+?91|0)?([6-9]\\d{9})$")
    private val GENERIC_PHONE_REGEX = Regex("^(\\d{10})$")

    private val STOP_WORDS = listOf(
        " using ", " via ", " on ", " ref ", " with ", " for ", " at ",
        " dated ", " successful", " done", " to ", " from ",
        " has ", " have ", " had ", " was ", " were ", " is ", " are ", " been ", " will ",
        " your ", " upi ", " ref no", " ref id", " txn id", " transaction id", " utr ",
        " rrn", " bank ref", " upi ref",
        " available balance", " avl bal", " balance is", " bal is", " a/c", " account"
    )

    private val RECIPIENT_PATTERNS = listOf(
        // HDFC UPI email / SMS phrasing with explicit VPA + trailing payee/payer name
        Pattern.compile("(?i)(?:to|towards|by|from)\\s+vpa\\s+([a-zA-Z0-9._\\-]+@[a-zA-Z0-9._\\-]+(?:\\s+[a-zA-Z0-9&._'\\-\\s]{2,40})?)"),
        // e.g. "Paid ₹250 to Swiggy", "Payment of ₹85.00 successful to Chai Point", "UPI payment to AMAZON"
        Pattern.compile("(?i)(?:paid|sent|transferred|payment|upi\\s+payment)\\s*(?:of)?\\s*(?:rs\\.?|inr|₹)?[\\d,.]*\\s*(?:successful)?\\s*(?:to|towards)\\s+([a-zA-Z0-9@._&'\\-\\s]{2,45})"),
        // e.g. "Received ₹1,000 from Rohit Sharma", "Refund of ₹300 from Uber", "Money received from 9876543210"
        Pattern.compile("(?i)(?:received|credited|refund|money\\s+received)\\s*(?:to\\s+your\\s+account\\s*)?(?:of)?\\s*(?:rs\\.?|inr|₹)?[\\d,.]*\\s*(?:from|by)\\s+([a-zA-Z0-9@._&'\\-\\s]{2,45})"),
        // e.g. "Karan sent you ₹750"
        Pattern.compile("(?i)([a-zA-Z0-9@._'\\-\\s]{2,30})\\s+(?:sent\\s+you)"),
        // e.g. "to Swiggy", "to 7308080808"
        Pattern.compile("(?i)(?:\\bto\\s+)([a-zA-Z0-9@._&'\\-\\s]{2,45})"),
        // e.g. "from Amit"
        Pattern.compile("(?i)(?:\\bfrom\\s+)([a-zA-Z0-9@._&'\\-\\s]{2,45})"),
        // e.g. "at Starbucks Coffee", "at Dominos"
        Pattern.compile("(?i)(?:\\bat\\s+)([a-zA-Z0-9&._'\\-\\s]{2,40})")
    )

    private val GENERIC_IGNORE_WORDS = setOf(
        "upi", "vpa", "account", "a/c", "acct", "bank", "card", "wallet",
        "payment", "transfer", "self", "atm", "branch", "sms", "alert",
        "successful", "done", "using", "via", "your", "the", "credited", "debited",
        "debit", "credit", "inr", "rs", "rupees", "balance", "total", "notification", "transaction",
        "reference", "utr", "rrn", "ref", "unknown", "na", "none", "null", "customer", "dear customer"
    )

    private val PAYMENT_PROVIDERS_AND_BANKS = setOf(
        "paytm", "phonepe", "gpay", "google pay", "googlepay", "bhim", "cred",
        "amazon pay", "amazonpay", "mobikwik", "freecharge", "airtel money", "jio payments bank",
        "paytm wallet", "phonepe wallet", "amazon pay wallet",
        "hdfc", "hdfc bank", "icici", "icici bank", "sbi", "state bank of india",
        "axis", "axis bank", "kotak", "kotak mahindra bank", "pnb", "punjab national bank",
        "bob", "bank of baroda", "canara bank", "union bank", "idbi", "yes bank", "indusind bank",
        "federal bank", "rbl", "rbl bank", "standard chartered", "hsbc", "citi", "citibank"
    )

    private fun isPaymentProviderOrBank(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT).trim()
        if (PAYMENT_PROVIDERS_AND_BANKS.contains(lower)) return true
        if (lower.endsWith(" bank") || lower.endsWith(" wallet")) return true
        return false
    }

    /**
     * Extracts and strictly categorizes payee details: merchant name, phone number,
     * UPI ID / VPA, and reference numbers.
     * Prevents phone numbers and reference numbers from being misidentified as merchants.
     */
    fun extract(body: String): ExtractedRecipientInfo {
        for (pattern in RECIPIENT_PATTERNS) {
            val matcher = pattern.matcher(body)
            while (matcher.find()) {
                val raw = matcher.group(1)?.trim()
                if (!raw.isNullOrBlank()) {
                    var cleanedCandidate: String = raw
                    if (cleanedCandidate.contains("\n")) {
                        cleanedCandidate = cleanedCandidate.substringBefore("\n")
                    }
                    if (cleanedCandidate.contains(". ") &&
                        !cleanedCandidate.startsWith("Dr. ", ignoreCase = true) &&
                        !cleanedCandidate.startsWith("Mr. ", ignoreCase = true) &&
                        !cleanedCandidate.startsWith("Ms. ", ignoreCase = true)
                    ) {
                        cleanedCandidate = cleanedCandidate.substringBefore(". ")
                    }
                    for (stopWord in STOP_WORDS) {
                        val idx = cleanedCandidate.indexOf(stopWord, ignoreCase = true)
                        if (idx != -1) {
                            cleanedCandidate = cleanedCandidate.substring(0, idx).trim()
                        }
                    }
                    val finalCandidate = cleanedCandidate.trimEnd('.', ',', '-', ':')
                    if (finalCandidate.isNotBlank()) {
                        val classified = classifyCandidate(finalCandidate)
                        if (classified.merchantName != null || classified.phoneNumber != null || classified.upiId != null) {
                            return classified
                        }
                    }
                }
            }
        }
        return ExtractedRecipientInfo()
    }

    /**
     * Strictly classifies a raw candidate recipient string into its correct component.
     */
    fun classifyCandidate(rawCandidate: String): ExtractedRecipientInfo {
        val candidate = rawCandidate.trim().trimEnd('.', ',', '-', ':')
        if (candidate.isBlank()) return ExtractedRecipientInfo()

        // 1. UPI VPA check (contains '@'): separates `<vpa>` and optional trailing `<Payee Name>`
        if (candidate.contains("@")) {
            val vpaMatch = Regex("^([a-zA-Z0-9.\\-_]+@[a-zA-Z0-9.\\-_]+)(?:\\s+(.+))?$").find(candidate)
            val vpa = vpaMatch?.groupValues?.getOrNull(1)?.trim() ?: candidate
            val trailingNameRaw = vpaMatch?.groupValues?.getOrNull(2)?.trim()?.takeIf { it.isNotBlank() }

            val parts = vpa.split("@")
            val prefix = parts.getOrNull(0)?.trim() ?: ""
            val phoneMatch = INDIAN_PHONE_REGEX.matchEntire(prefix) ?: GENERIC_PHONE_REGEX.matchEntire(prefix)
            val phone = phoneMatch?.groupValues?.getOrNull(1)

            // ✅ Preserve explicit payee/merchant name appearing after VPA (e.g. "rahul@okaxis RAHUL SHARMA")
            val validatedTrailingMerchant = trailingNameRaw?.let { classifyPlainTextName(it) }
            val fallbackBusiness = if (validatedTrailingMerchant == null && phone == null && isLikelyBusinessName(prefix)) {
                prefix
            } else {
                null
            }
            return ExtractedRecipientInfo(
                merchantName = validatedTrailingMerchant ?: fallbackBusiness,
                phoneNumber = phone,
                upiId = vpa
            )
        }

        // 2. Pure Phone number check (10-digit Indian phone number)
        val digitsOnly = candidate.replace(Regex("[\\s\\-]"), "")
        val phoneMatch = INDIAN_PHONE_REGEX.matchEntire(digitsOnly) ?: GENERIC_PHONE_REGEX.matchEntire(digitsOnly)
        if (phoneMatch != null) {
            val cleanPhone = phoneMatch.groupValues[1]
            return ExtractedRecipientInfo(
                merchantName = null,
                phoneNumber = cleanPhone,
                upiId = null
            )
        }

        // 3. Reject pure numeric sequences (account numbers, reference numbers, or unrelated digits)
        if (digitsOnly.length >= 6 && digitsOnly.all { it.isDigit() }) {
            return ExtractedRecipientInfo()
        }

        // 4. Filter out generic reserved non-merchant words, payment providers, and bank names
        val lower = candidate.lowercase(Locale.ROOT)
        if (GENERIC_IGNORE_WORDS.contains(lower) || isPaymentProviderOrBank(lower)) {
            return ExtractedRecipientInfo()
        }

        // 5. Check if it contains alphabetical characters (must have at least 2 letters)
        val letterCount = candidate.count { it.isLetter() }
        if (letterCount < 2) {
            return ExtractedRecipientInfo()
        }

        // 6. Valid Merchant / Payee name
        val cleanMerchant = candidate.take(40).trim()
        return ExtractedRecipientInfo(
            merchantName = cleanMerchant,
            phoneNumber = null,
            upiId = null
        )
    }

    private fun classifyPlainTextName(rawName: String): String? {
        val cleaned = rawName.trim().trimEnd('.', ',', '-', ':')
        if (cleaned.isBlank() || cleaned.contains("@")) return null
        val digitsOnly = cleaned.replace(Regex("[\\s\\-]"), "")
        if (INDIAN_PHONE_REGEX.matches(digitsOnly) || GENERIC_PHONE_REGEX.matches(digitsOnly)) return null
        if (digitsOnly.length >= 4 && digitsOnly.all { it.isDigit() }) return null
        val lower = cleaned.lowercase(Locale.ROOT)
        if (GENERIC_IGNORE_WORDS.contains(lower) || isPaymentProviderOrBank(lower)) return null
        if (cleaned.count { it.isLetter() } < 2) return null
        return cleaned.take(40).trim()
    }

    private fun isLikelyBusinessName(vpaPrefix: String): Boolean {
        val lower = vpaPrefix.lowercase(Locale.ROOT)
        val knownMerchants = listOf(
            "swiggy", "zomato", "uber", "ola", "amazon", "flipkart",
            "myntra", "zepto", "blinkit", "bigbasket", "dunzo",
            "starbucks", "dominos", "mcdonalds", "kfc", "tatacliq"
        )
        for (m in knownMerchants) {
            if (lower.contains(m)) return true
        }
        return false
    }
}
