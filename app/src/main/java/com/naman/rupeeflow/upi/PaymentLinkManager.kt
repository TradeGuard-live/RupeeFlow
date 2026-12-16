package com.naman.rupeeflow.upi

import android.content.Intent
import android.net.Uri
import com.naman.rupeeflow.BuildConfig
import com.naman.rupeeflow.data.repository.PaymentRequestRepository
import com.naman.rupeeflow.domain.model.PaymentRequest
import com.naman.rupeeflow.domain.model.SettlementPaymentStatus
import com.naman.rupeeflow.domain.model.SettlementVerificationStatus
import com.naman.rupeeflow.domain.util.CurrencyUtils
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

data class ParsedPaymentLink(
    val requestId: String,
    val receiverUpiId: String,
    val receiverName: String,
    val amountPaise: Long,
    val title: String,
    val description: String,
    val expiresAtMillis: Long?,
    val rawUrl: String
) {
    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean {
        return expiresAtMillis != null && nowMillis >= expiresAtMillis
    }
}

/**
 * ✅ Generates, parses, validates, and tracks HTTPS shareable UPI payment links.
 * Never embeds sensitive account numbers, phone numbers, or emails in query parameters.
 * Opening a payment link or launching a UPI app never settles any payment.
 */
object PaymentLinkManager {

    private const val DEFAULT_EXPIRY_MS = 24L * 60L * 60L * 1000L
    private val REQUEST_ID_REGEX = Regex("^rf_[A-Za-z0-9_-]{12,64}$")
    private val secureRandom = SecureRandom()

    fun getConfiguredBaseUrl(): String = BuildConfig.PAYMENT_LINK_BASE_URL.trimEnd('/')

    fun generateRequestId(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        return "rf_$encoded"
    }

    fun isValidRequestId(requestId: String?): Boolean {
        if (requestId.isNullOrBlank()) return false
        return REQUEST_ID_REGEX.matches(requestId.trim())
    }

    fun buildPaymentLinkUrl(
        requestId: String,
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long,
        title: String,
        description: String = "",
        expiresAtMillis: Long = System.currentTimeMillis() + DEFAULT_EXPIRY_MS,
        baseUrl: String = getConfiguredBaseUrl()
    ): String {
        require(isValidRequestId(requestId)) { "Invalid payment request ID" }
        val cleanUpi = receiverUpiId.trim().lowercase(Locale.ROOT)
        require(UpiValidator.isValidUpiId(cleanUpi)) { "Valid receiver UPI ID is required for payment links" }
        require(amountPaise > 0L) { "Payment link amount must be greater than zero" }

        val cleanName = receiverName.trim()
            .replace(Regex("[^a-zA-Z0-9 ._-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(50)
            .ifBlank { "RupeeFlow User" }
        val cleanTitle = title.trim().replace(Regex("[\\r\\n]+"), " ").take(60).ifBlank { "Payment Request" }
        val cleanDesc = description.trim().replace(Regex("[\\r\\n]+"), " ").take(80)
        val noteText = listOf(cleanTitle, cleanDesc).filter { it.isNotBlank() }.distinct().joinToString(" - ").take(80)
        val formattedAmount = "%d.%02d".format(Locale.US, amountPaise / 100L, amountPaise % 100L)

        val cleanBase = baseUrl.trim().trimEnd('/')
        val base = runCatching { java.net.URI(cleanBase) }.getOrNull()
        require(base != null && base.scheme == "https" && !base.host.isNullOrBlank() &&
            base.userInfo == null && base.port == -1 && base.query == null && base.fragment == null) {
            "Payment link base URL must be an HTTPS origin and path without credentials, port, query or fragment"
        }
        require(expiresAtMillis > 0L) { "Invalid payment link expiry" }

        val params = LinkedHashMap<String, String>()
        params["rid"] = Uri.encode(requestId)
        params["pa"] = cleanUpi
        params["pn"] = Uri.encode(cleanName)
        params["am"] = formattedAmount
        params["cu"] = "INR"
        if (noteText.isNotBlank()) params["tn"] = Uri.encode(noteText)
        params["title"] = Uri.encode(cleanTitle)
        if (cleanDesc.isNotBlank()) params["desc"] = Uri.encode(cleanDesc)
        params["exp"] = expiresAtMillis.toString()

        return params.entries.joinToString(
            prefix = "$cleanBase?",
            separator = "&"
        ) { (k, v) -> "$k=$v" }
    }

    fun parsePaymentLink(uri: Uri?, configuredBaseUrl: String = getConfiguredBaseUrl()): ParsedPaymentLink? {
        if (uri == null || uri.toString().length > 4096) return null
        val strictUri = runCatching { java.net.URI(uri.toString()) }.getOrNull() ?: return null
        if (strictUri.isOpaque || strictUri.rawUserInfo != null || strictUri.port != -1 || strictUri.fragment != null) return null
        val scheme = strictUri.scheme?.lowercase(Locale.ROOT) ?: return null
        val host = strictUri.host?.lowercase(Locale.ROOT) ?: return null
        val expected = runCatching { java.net.URI(configuredBaseUrl) }.getOrNull() ?: return null
        val expectedPath = expected.path.orEmpty().trimEnd('/').ifBlank { "/pay" }
        val isSupportedHttps = scheme == "https" && expected.scheme == "https" &&
            host == expected.host?.lowercase(Locale.ROOT) && strictUri.path.orEmpty().trimEnd('/') == expectedPath
        val isSupportedCustomScheme = scheme == "rupeeflow" && host == "pay" && strictUri.path.orEmpty() in setOf("", "/")
        if (!isSupportedHttps && !isSupportedCustomScheme) return null
        val allowedKeys = setOf("rid", "pa", "pn", "am", "cu", "tn", "title", "desc", "exp")
        if (strictUri.rawQuery.orEmpty().split('&').any { it.substringBefore('=') !in allowedKeys }) return null
        if (uri.queryParameterNames.any { key -> key !in allowedKeys || uri.getQueryParameters(key).size != 1 }) return null
        if (uri.queryParameterNames.any { key -> uri.getQueryParameter(key).orEmpty().any {
                it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069'
            } }) return null

        val requestId = uri.getQueryParameter("rid")?.trim()
        if (!isValidRequestId(requestId)) return null

        val upiId = uri.getQueryParameter("pa")?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (!UpiValidator.isValidUpiId(upiId)) return null

        val currency = uri.getQueryParameter("cu")?.trim()?.uppercase(Locale.ROOT) ?: "INR"
        if (currency != "INR") return null

        val amRaw = uri.getQueryParameter("am")?.trim() ?: return null
        if (!Regex("[0-9]{1,17}(\\.[0-9]{1,2})?").matches(amRaw)) return null
        val amountPaise = CurrencyUtils.parseInputToPaiseOrNull(amRaw) ?: return null
        if (amountPaise <= 0L) return null

        val receiverName = uri.getQueryParameter("pn")?.trim()?.takeIf { it.isNotBlank() } ?: "Recipient"
        val note = uri.getQueryParameter("tn")?.trim().orEmpty()
        val title = uri.getQueryParameter("title")?.trim()?.takeIf { it.isNotBlank() }
            ?: note.takeIf { it.isNotBlank() }
            ?: "UPI Payment Request"
        val desc = uri.getQueryParameter("desc")?.trim()?.takeIf { it.isNotBlank() }
            ?: note
        if (receiverName.length > 50 || title.length > 80 || desc.length > 160 || note.length > 160) return null
        val expRaw = uri.getQueryParameter("exp")
        val exp = expRaw?.toLongOrNull()
        if (expRaw != null && (exp == null || exp <= 0L)) return null

        return ParsedPaymentLink(
            requestId = requestId!!,
            receiverUpiId = upiId,
            receiverName = receiverName,
            amountPaise = amountPaise,
            title = title,
            description = desc,
            expiresAtMillis = exp,
            rawUrl = uri.toString()
        )
    }

    suspend fun createAndSavePaymentRequest(
        repository: PaymentRequestRepository,
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long,
        title: String,
        description: String = "",
        friendId: Long? = null,
        settlementId: Long? = null,
        transactionId: Long? = null
    ): PaymentRequest {
        val now = System.currentTimeMillis()
        val expiresAt = now + DEFAULT_EXPIRY_MS
        val requestId = generateRequestId()
        val url = buildPaymentLinkUrl(
            requestId = requestId,
            receiverUpiId = receiverUpiId,
            receiverName = receiverName,
            amountPaise = amountPaise,
            title = title,
            description = description,
            expiresAtMillis = expiresAt
        )
        val request = PaymentRequest(
            requestId = requestId,
            friendId = friendId,
            settlementId = settlementId,
            transactionId = transactionId,
            receiverName = receiverName.trim().ifBlank { "RupeeFlow User" },
            receiverUpiId = receiverUpiId.trim().lowercase(Locale.ROOT),
            amountPaise = amountPaise,
            title = title.trim().ifBlank { "Payment Request" },
            description = description.trim(),
            paymentUrl = url,
            status = SettlementPaymentStatus.CREATED,
            verificationStatus = SettlementVerificationStatus.PENDING,
            createdAt = now,
            expiresAt = expiresAt,
            updatedAt = now
        )
        repository.save(request)
        UpiDiagnostics.logIntentBuilt("PAYMENT_LINK_CREATED", "HTTPS_LINK", "rid=&pa=&am=&cu=")
        return request
    }

    fun buildSharePaymentLinkIntent(request: PaymentRequest): Intent {
        val formattedAmount = CurrencyUtils.formatPaiseToRupees(request.amountPaise)
        val message = buildString {
            append(request.title)
            append("\nAmount: ").append(formattedAmount)
            append("\nPay to: ").append(request.receiverName).append(" (").append(request.receiverUpiId).append(")")
            if (request.description.isNotBlank() && request.description != request.title) {
                append("\nNote: ").append(request.description)
            }
            append("\n\nOpen link to pay using any UPI app:\n")
            append(request.paymentUrl)
        }
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "UPI Payment Request: $formattedAmount")
            putExtra(Intent.EXTRA_TEXT, message)
        }
        return Intent.createChooser(sendIntent, "Share UPI Payment Link")
    }
}
