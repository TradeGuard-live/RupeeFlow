package com.naman.rupeeflow.data.email

import android.util.Log
import com.google.api.services.gmail.model.Message
import com.google.api.services.gmail.model.MessagePart
import com.naman.rupeeflow.data.sms.ParsedSmsResult
import com.naman.rupeeflow.data.sms.parser.NotificationCategory
import com.naman.rupeeflow.data.sms.parser.NotificationCategoryClassifier
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * Extensible contract for bank-specific email parsers.
 * New bank email parsers can be added to [EmailParserRegistry].
 */
interface BankEmailParser {
    val bankName: String
    fun canParse(fromHeader: String?, subject: String?, body: String?): Boolean
    fun parse(fromHeader: String?, subject: String?, body: String?, timestamp: Long): ParsedSmsResult?
}

sealed class GmailNotificationParseOutcome {
    object NotBankEmail : GmailNotificationParseOutcome()
    object NonTransaction : GmailNotificationParseOutcome()
    data class ParsedComplete(val result: ParsedSmsResult) : GmailNotificationParseOutcome()
    data class IncompleteNeedsSync(val bankHint: String?) : GmailNotificationParseOutcome()
}

data class EmailMimeExtractionResult(
    val body: String,
    val discoveredMimeTypes: List<String> = emptyList(),
    val selectedMimeType: String = "none"
)

/**
 * ✅ Privacy-preserving diagnostic logger for email MIME extraction & parser telemetry.
 * Strictly never logs OAuth tokens, email bodies, subjects, merchants, UTRs, or account numbers.
 */
object EmailParserLogger {
    private const val TAG = "RupeeFlowEmailParser"

    fun logParseOutcome(
        messageId: String?,
        discoveredMimeTypes: List<String>,
        selectedMimeType: String,
        parserName: String,
        template: String,
        hasMerchant: Boolean,
        hasTitle: Boolean,
        hasUtr: Boolean,
        rejectedUtrReasons: List<String> = emptyList()
    ) {
        val msg = buildString {
            append("emailParse")
            append(" mimes=").append(discoveredMimeTypes.distinct().joinToString(",").ifBlank { "none" })
            append(" selectedMime=").append(selectedMimeType)
            append(" parser=").append(parserName)
            append(" template=").append(template)
            append(" merchant=").append(hasMerchant)
            append(" title=").append(hasTitle)
            append(" utr=").append(hasUtr)
            if (rejectedUtrReasons.isNotEmpty()) {
                append(" rejectedUtrReasons=").append(rejectedUtrReasons.distinct().joinToString(","))
            }
        }
        try {
            Log.d(TAG, msg)
        } catch (_: Exception) {
            // Safe no-op under plain JVM unit tests without Android Log mock
        }
    }

    fun logSkippedEmail(
        messageId: String?,
        discoveredMimeTypes: List<String>,
        reason: String
    ) {
        val msg = "emailSkipped mimes=${discoveredMimeTypes.distinct().joinToString(",")} skipped=$reason"
        try {
            Log.d(TAG, msg)
        } catch (_: Exception) {
        }
    }
}

/**
 * ✅ Pure-JVM Gmail MIME tree extractor handling plain text, HTML, multipart/alternative,
 * multipart/mixed, multipart/related, message/rfc822, charset headers, and quoted-printable text.
 */
object EmailMimeExtractor {

    private val HTML_STUB_REGEX = Regex(
        "(?i)(view\\s+this\\s+email\\s+in\\s+(?:your\\s+)?(?:web\\s+)?browser|does\\s+not\\s+support\\s+html|enable\\s+html|best\\s+viewed\\s+in\\s+html)"
    )
    private val TRANSACTION_HINT_TOKENS = Regex(
        "(?i)\\b(rs\\.?|inr|₹|utr|rrn|upi|vpa|debited|credited|spent|paid|received|reference)\\b"
    )

    fun extractFromGmailMessage(message: Message): EmailMimeExtractionResult {
        val root = message.payload
        val plainParts = mutableListOf<String>()
        val htmlParts = mutableListOf<String>()
        val discoveredMimes = mutableListOf<String>()

        var visited = 0
        var encodedChars = 0L
        var exceededLimit = false
        fun visit(part: MessagePart?, depth: Int) {
            if (part == null || exceededLimit) return
            if (++visited > 100 || depth > 16) { exceededLimit = true; return }
            val mimeType = part.mimeType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase(Locale.ROOT)
                .orEmpty()
            if (mimeType.isNotBlank()) {
                discoveredMimes += mimeType
            }

            val rawData = part.body?.data
            if (!rawData.isNullOrBlank() && mimeType in setOf("text/plain", "text/html", "")) {
                encodedChars += rawData.length
                if (encodedChars > 1_048_576) { exceededLimit = true; return }
                val decodedText = decodePartBody(rawData, part)
                if (decodedText.isNotBlank()) {
                    when (mimeType) {
                        "text/plain" -> plainParts += decodedText
                        "text/html" -> htmlParts += decodedText
                        "" -> if (decodedText.contains("<html", ignoreCase = true) || decodedText.contains("<td", ignoreCase = true)) {
                            htmlParts += decodedText
                        } else {
                            plainParts += decodedText
                        }
                    }
                }
            }

            part.parts.orEmpty().forEach { visit(it, depth + 1) }
        }

        visit(root, 0)
        if (exceededLimit) return EmailMimeExtractionResult("", selectedMimeType = "size_limit")

        val joinedPlain = plainParts.joinToString("\n").trim()
        val joinedHtml = htmlParts.joinToString("\n").trim()
        val htmlAsText = EmailTextExtractor.toPlainText(joinedHtml)

        val (selectedBody, selectedMime) = selectRichestBody(
            joinedPlain = joinedPlain,
            joinedHtml = joinedHtml,
            htmlAsText = htmlAsText,
            snippet = message.snippet.orEmpty().trim()
        )

        return EmailMimeExtractionResult(
            body = selectedBody,
            discoveredMimeTypes = discoveredMimes.distinct(),
            selectedMimeType = selectedMime
        )
    }

    private fun selectRichestBody(
        joinedPlain: String,
        joinedHtml: String,
        htmlAsText: String,
        snippet: String
    ): Pair<String, String> {
        if (joinedPlain.isBlank() && joinedHtml.isBlank()) {
            return if (snippet.isNotBlank()) snippet to "snippet" else "" to "none"
        }
        if (joinedPlain.isBlank()) return joinedHtml to "text/html"
        if (joinedHtml.isBlank()) return joinedPlain to "text/plain"

        if (HTML_STUB_REGEX.containsMatchIn(joinedPlain) && htmlAsText.isNotBlank()) {
            return joinedHtml to "text/html"
        }

        val plainScore = scoreTransactionalRichness(joinedPlain)
        val htmlScore = scoreTransactionalRichness(htmlAsText)

        return when {
            htmlScore > plainScore -> joinedHtml to "text/html"
            plainScore > htmlScore -> joinedPlain to "text/plain"
            htmlAsText.length > joinedPlain.length + 20 -> joinedHtml to "text/html"
            else -> joinedPlain to "text/plain"
        }
    }

    private fun scoreTransactionalRichness(text: String): Int {
        val matches = TRANSACTION_HINT_TOKENS.findAll(text).map { it.value.lowercase(Locale.ROOT) }.toSet().size
        return matches * 100 + text.length.coerceAtMost(400)
    }

    private fun decodePartBody(data: String, part: MessagePart): String {
        val bytes = try {
            Base64.getUrlDecoder().decode(data.replace('-', '-').replace('_', '_'))
        } catch (_: IllegalArgumentException) {
            try {
                Base64.getMimeDecoder().decode(data)
            } catch (_: Exception) {
                return ""
            }
        }

        val headers = part.headers.orEmpty()
        val contentType = headers.firstOrNull { it.name.equals("Content-Type", ignoreCase = true) }?.value.orEmpty()
        val transferEncoding = headers.firstOrNull {
            it.name.equals("Content-Transfer-Encoding", ignoreCase = true)
        }?.value.orEmpty()

        val charsetName = Regex("(?i)charset=[\"']?([a-zA-Z0-9._\\-]+)")
            .find(contentType)
            ?.groupValues
            ?.getOrNull(1)
        val charset = try {
            if (!charsetName.isNullOrBlank()) Charset.forName(charsetName) else StandardCharsets.UTF_8
        } catch (_: Exception) {
            StandardCharsets.UTF_8
        }

        val decodedBytes = if (transferEncoding.contains("quoted-printable", ignoreCase = true)) {
            decodeQuotedPrintable(bytes)
        } else {
            bytes
        }

        return String(decodedBytes, charset).trim()
    }

    private fun decodeQuotedPrintable(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(input.size)
        var i = 0
        while (i < input.size) {
            val b = input[i].toInt() and 0xFF
            if (b == '='.code && i + 1 < input.size) {
                val next = input[i + 1].toInt() and 0xFF
                if (next == '\r'.code && i + 2 < input.size && (input[i + 2].toInt() and 0xFF) == '\n'.code) {
                    i += 3
                    continue
                }
                if (next == '\n'.code) {
                    i += 2
                    continue
                }
                if (i + 2 < input.size) {
                    val hex = String(byteArrayOf(input[i + 1], input[i + 2]), StandardCharsets.US_ASCII)
                    val parsed = hex.toIntOrNull(16)
                    if (parsed != null) {
                        out.write(parsed)
                        i += 3
                        continue
                    }
                }
            }
            out.write(b)
            i++
        }
        return out.toByteArray()
    }
}

object EmailTextExtractor {

    private val HTML_COMMENT_REGEX = Regex("(?is)<!--.*?-->")
    private val STYLE_SCRIPT_REGEX = Regex("(?is)<(style|script|head|title|noscript|svg)[^>]*>.*?</\\1>")
    private val ADJACENT_CELL_REGEX = Regex("(?i)</(?:td|th)>\\s*<(?:td|th)[^>]*>")
    private val BLOCK_BREAK_REGEX = Regex("(?i)</?(?:p|div|tr|table|li|ul|ol|h[1-6]|section|article|header|footer|blockquote)[^>]*>|<br\\s*/?>")
    private val CELL_SEPARATOR_REGEX = Regex("(?i)</?(?:td|th|span)[^>]*>")
    private val TAG_REGEX = Regex("<[^>]+>")
    private val NUMERIC_ENTITY_DEC = Regex("&#(\\d+);")
    private val NUMERIC_ENTITY_HEX = Regex("(?i)&#x([0-9a-f]+);")
    private val HORIZONTAL_WS = Regex("[ \\t\\x0B\\f\\r\\u00A0\\u2007\\u202F]+")
    private val ZERO_WIDTH_REGEX = Regex("[\\u200B\\u200C\\u200D\\uFEFF]")
    private val MULTI_NEWLINE = Regex("\\n{3,}")

    /**
     * ✅ Converts HTML or plain-text email content into clean normalized plain text,
     * preserving table label-value adjacency without merging unrelated blocks or leaking CSS.
     */
    fun toPlainText(rawBody: String?): String {
        val raw = rawBody?.trim().orEmpty()
        if (raw.isBlank()) return ""

        val withoutComments = HTML_COMMENT_REGEX.replace(raw, " ")
        val withoutScripts = STYLE_SCRIPT_REGEX.replace(withoutComments, " ")
        val withAdjacentCells = ADJACENT_CELL_REGEX.replace(withoutScripts, " ")
        val withBreaks = BLOCK_BREAK_REGEX.replace(withAdjacentCells, "\n")
        val withCells = CELL_SEPARATOR_REGEX.replace(withBreaks, " ")
        val withoutTags = TAG_REGEX.replace(withCells, "")

        val decoded = decodeHtmlEntities(withoutTags)
        val withoutZeroWidth = ZERO_WIDTH_REGEX.replace(decoded, "")

        return withoutZeroWidth
            .lines()
            .joinToString("\n") { line -> HORIZONTAL_WS.replace(line, " ").trim() }
            .let { MULTI_NEWLINE.replace(it, "\n\n") }
            .trim()
    }

    private fun decodeHtmlEntities(text: String): String {
        var result = text
            .replace("&nbsp;", " ", ignoreCase = true)
            .replace("&ensp;", " ", ignoreCase = true)
            .replace("&emsp;", " ", ignoreCase = true)
            .replace("&thinsp;", " ", ignoreCase = true)
            .replace("&amp;", "&", ignoreCase = true)
            .replace("&lt;", "<", ignoreCase = true)
            .replace("&gt;", ">", ignoreCase = true)
            .replace("&quot;", "\"", ignoreCase = true)
            .replace("&#39;", "'", ignoreCase = true)
            .replace("&apos;", "'", ignoreCase = true)
            .replace("&rsquo;", "'", ignoreCase = true)
            .replace("&lsquo;", "'", ignoreCase = true)
            .replace("&rdquo;", "\"", ignoreCase = true)
            .replace("&ldquo;", "\"", ignoreCase = true)
            .replace("&ndash;", "-", ignoreCase = true)
            .replace("&mdash;", "-", ignoreCase = true)
            .replace("&rupee;", "₹", ignoreCase = true)
            .replace("&zwnj;", "", ignoreCase = true)
            .replace("&zwj;", "", ignoreCase = true)

        result = NUMERIC_ENTITY_DEC.replace(result) { match ->
            val code = match.groupValues[1].toIntOrNull()
            if (code != null && code in 32..0x10FFFF) String(Character.toChars(code)) else " "
        }
        result = NUMERIC_ENTITY_HEX.replace(result) { match ->
            val code = match.groupValues[1].toIntOrNull(16)
            if (code != null && code in 32..0x10FFFF) String(Character.toChars(code)) else " "
        }
        return result
    }

    fun extractAddress(header: String?): String? {
        val value = header?.trim().orEmpty()
        if (value.isBlank()) return null
        val address = Regex("<([^<>]+)>").find(value)?.groupValues?.get(1) ?: value
        return address.trim().trim('<', '>').takeIf { it.contains('@') }
    }

    fun domainMatches(address: String, trustedDomains: Set<String>): Boolean {
        val domain = address.substringAfterLast('@', "").lowercase(Locale.ROOT).trim()
        if (domain.isBlank()) return false
        return trustedDomains.any { trusted ->
            domain == trusted || domain.endsWith(".$trusted")
        }
    }
}

object EmailParserRegistry {

    private val parsers: List<BankEmailParser> = listOf(
        HdfcEmailParser,
        MultiBankEmailParser
    )

    fun parse(
        fromHeader: String?,
        subject: String?,
        body: String?,
        timestamp: Long
    ): ParsedSmsResult? {
        return parseWithDiagnostics(
            fromHeader = fromHeader,
            subject = subject,
            body = body,
            timestamp = timestamp,
            messageId = null,
            discoveredMimeTypes = emptyList(),
            selectedMimeType = "direct"
        )
    }

    fun parseWithDiagnostics(
        fromHeader: String?,
        subject: String?,
        body: String?,
        timestamp: Long,
        messageId: String?,
        discoveredMimeTypes: List<String>,
        selectedMimeType: String
    ): ParsedSmsResult? {
        if ((body?.length ?: 0) > 786_432 || (subject?.length ?: 0) > 4096) return null
        for (parser in parsers) {
            if (parser.canParse(fromHeader, subject, body)) {
                if (parser is HdfcEmailParser) {
                    val detailed = parser.parseDetailed(fromHeader, subject, body, timestamp)
                    if (detailed != null) {
                        EmailParserLogger.logParseOutcome(
                            messageId = messageId,
                            discoveredMimeTypes = discoveredMimeTypes,
                            selectedMimeType = selectedMimeType,
                            parserName = parser.bankName,
                            template = detailed.template.name,
                            hasMerchant = detailed.hasMerchant,
                            hasTitle = detailed.hasTitle,
                            hasUtr = detailed.hasUtr,
                            rejectedUtrReasons = detailed.rejectedUtrReasons
                        )
                        return detailed.parsedResult
                    } else {
                        EmailParserLogger.logSkippedEmail(messageId, discoveredMimeTypes, "NON_TXN_OR_UNPARSEABLE")
                        return null
                    }
                } else {
                    val parsed = parser.parse(fromHeader, subject, body, timestamp)
                    if (parsed != null && parsed.isValidTransaction && parsed.amountPaise > 0L) {
                        return parsed
                    }
                }
            }
        }
        EmailParserLogger.logSkippedEmail(messageId, discoveredMimeTypes, "NO_MATCHING_PARSER")
        return null
    }

    /**
     * Parses a Gmail status-bar notification without assuming the preview contains the full body.
     * Distinguishes complete bank alerts, incomplete previews needing full Gmail API sync,
     * non-transaction alerts (OTP/promo/balance), and unrelated emails.
     */
    fun parseGmailNotification(
        title: String?,
        body: String?,
        timestamp: Long
    ): GmailNotificationParseOutcome {
        val cleanTitle = title?.trim().orEmpty()
        val cleanBody = EmailTextExtractor.toPlainText(body)
        val combined = listOf(cleanTitle, cleanBody).filter(String::isNotBlank).joinToString("\n")
        if (combined.isBlank()) return GmailNotificationParseOutcome.NotBankEmail

        val lower = combined.lowercase(Locale.ROOT)
        val mentionsHdfc = lower.contains("hdfc") || lower.contains("hdfcbank")
        val mentionsOtherSupportedBank = lower.contains("icici") || lower.contains("sbi") ||
            lower.contains("axis bank") || lower.contains("kotak")
        if (!mentionsHdfc && !mentionsOtherSupportedBank) {
            return GmailNotificationParseOutcome.NotBankEmail
        }

        val classification = NotificationCategoryClassifier.classify(
            title = cleanTitle,
            body = cleanBody,
            senderOrPackage = "com.google.android.gm"
        )
        when (classification.category) {
            NotificationCategory.OTP,
            NotificationCategory.PROMOTIONAL,
            NotificationCategory.FAILED_TRANSACTION,
            NotificationCategory.BALANCE_UPDATE,
            NotificationCategory.INFORMATIONAL -> return GmailNotificationParseOutcome.NonTransaction
            else -> Unit
        }

        if (mentionsHdfc) {
            val syntheticFrom = "HDFC Bank <alerts@hdfcbank.net>"
            val parsed = HdfcEmailParser.parse(
                fromHeader = syntheticFrom,
                subject = cleanTitle,
                body = cleanBody,
                timestamp = timestamp
            )
            if (parsed != null && parsed.isValidTransaction && parsed.amountPaise > 0L) {
                return GmailNotificationParseOutcome.ParsedComplete(parsed)
            }
            val looksTransactionalHint = Regex(
                "(?i)\\b(transaction|txn|debited|credited|upi|alert|spent|paid|received|a/c|card|rs\\.?|inr|₹)\\b"
            ).containsMatchIn(lower)
            return if (looksTransactionalHint) {
                GmailNotificationParseOutcome.IncompleteNeedsSync("HDFC Bank")
            } else {
                GmailNotificationParseOutcome.NonTransaction
            }
        }

        val resolvedRule = MultiBankEmailParser.resolveRule(cleanTitle, cleanTitle, cleanBody)
        if (resolvedRule != null) {
            val primaryDomain = resolvedRule.trustedDomains.firstOrNull()
            if (primaryDomain != null) {
                val parsed = MultiBankEmailParser.parse(
                    fromHeader = "${resolvedRule.bankName} <alerts@$primaryDomain>",
                    subject = cleanTitle,
                    body = cleanBody,
                    timestamp = timestamp
                )
                if (parsed != null && parsed.isValidTransaction && parsed.amountPaise > 0L) {
                    return GmailNotificationParseOutcome.ParsedComplete(parsed)
                }
            }
            val looksTransactionalHint = Regex(
                "(?i)\\b(transaction|txn|debited|credited|upi|alert|spent|paid|received|a/c|card|rs\\.?|inr|₹)\\b"
            ).containsMatchIn(lower)
            return if (looksTransactionalHint) {
                GmailNotificationParseOutcome.IncompleteNeedsSync(resolvedRule.bankName)
            } else {
                GmailNotificationParseOutcome.NonTransaction
            }
        }

        return GmailNotificationParseOutcome.IncompleteNeedsSync(null)
    }
}
