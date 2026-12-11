package com.naman.rupeeflow.upi

import android.app.Activity
import android.content.Intent
import com.naman.rupeeflow.domain.model.SettlementPaymentStatus
import com.naman.rupeeflow.domain.model.SettlementVerificationStatus
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class UpiParsedResponse(
    val paymentStatus: SettlementPaymentStatus,
    val verificationStatus: SettlementVerificationStatus,
    val txnId: String? = null,
    val approvalRefNo: String? = null,
    val responseCode: String? = null,
    val txnRef: String? = null,
    val rawResponse: String? = null,
    val appReportedStatus: String? = null
)

object UpiResponseParser {

    /**
     * Extracts keys present in the UPI activity result response without sensitive values.
     */
    fun extractResponseKeys(data: Intent?): Set<String> {
        val raw = extractRawResponse(data) ?: return emptySet()
        return parseParamMap(raw).keys
    }

    /**
     * Parses the response from a completed UPI activity callback.
     *
     * Never marks [SettlementVerificationStatus.AUTOMATIC_VERIFIED] solely from the
     * external UPI app returning `Status=SUCCESS` or `Activity.RESULT_OK`.
     */
    fun parseActivityResult(resultCode: Int, data: Intent?): UpiParsedResponse {
        val rawResponse = extractRawResponse(data)

        if (rawResponse.isNullOrBlank()) {
            return if (resultCode == Activity.RESULT_CANCELED) {
                UpiParsedResponse(
                    paymentStatus = SettlementPaymentStatus.CANCELLED,
                    verificationStatus = SettlementVerificationStatus.UNVERIFIED,
                    rawResponse = "Activity cancelled with no data"
                )
            } else {
                UpiParsedResponse(
                    paymentStatus = SettlementPaymentStatus.PENDING_VERIFICATION,
                    verificationStatus = SettlementVerificationStatus.PENDING,
                    rawResponse = "Activity finished with empty data"
                )
            }
        }

        val parsed = parseResponseString(rawResponse)
        // If Android reported RESULT_CANCELED without an explicit failure/submitted status, keep CANCELLED.
        return if (resultCode == Activity.RESULT_CANCELED &&
            parsed.appReportedStatus.isNullOrBlank() &&
            parsed.paymentStatus == SettlementPaymentStatus.UNKNOWN
        ) {
            parsed.copy(
                paymentStatus = SettlementPaymentStatus.CANCELLED,
                verificationStatus = SettlementVerificationStatus.UNVERIFIED
            )
        } else {
            parsed
        }
    }

    /**
     * Parses key-value pairs formatted as URL query parameters (e.g. txnId=...&Status=SUCCESS&...).
     * Handles URL-encoded values, malformed/truncated pairs, and inconsistent payloads defensively.
     */
    fun parseResponseString(raw: String): UpiParsedResponse {
        val params = parseParamMap(raw)

        val statusStr = params["status"]?.trim()?.uppercase() ?: ""
        val txnId = params["txnid"]?.trim()?.takeIf { it.isNotBlank() }
        val approvalRefNo = (params["approvalrefno"] ?: params["rrn"])?.trim()?.takeIf { it.isNotBlank() }
        val responseCode = params["responsecode"]?.trim()?.takeIf { it.isNotBlank() }
        val txnRef = params["txnref"]?.trim()?.takeIf { it.isNotBlank() }

        // ✅ Returning from an external UPI app claiming SUCCESS is treated as PENDING_VERIFICATION
        // (and PENDING verification status) until corroborated by authoritative bank confirmation
        // (SMS/notification/email) or explicit manual confirmation.
        val paymentStatus = when {
            statusStr == "SUCCESS" -> SettlementPaymentStatus.PENDING_VERIFICATION
            statusStr == "FAILURE" || statusStr == "FAILED" -> SettlementPaymentStatus.FAILED
            statusStr == "SUBMITTED" || statusStr == "PENDING" -> SettlementPaymentStatus.PENDING_VERIFICATION
            statusStr == "CANCELLED" || statusStr == "USER_CANCELLED" -> SettlementPaymentStatus.CANCELLED
            else -> SettlementPaymentStatus.UNKNOWN
        }

        val verificationStatus = when (paymentStatus) {
            SettlementPaymentStatus.PENDING_VERIFICATION,
            SettlementPaymentStatus.CREATED,
            SettlementPaymentStatus.INITIATED,
            SettlementPaymentStatus.UNKNOWN -> SettlementVerificationStatus.PENDING
            SettlementPaymentStatus.FAILED,
            SettlementPaymentStatus.CANCELLED -> SettlementVerificationStatus.UNVERIFIED
            SettlementPaymentStatus.SUCCESS -> SettlementVerificationStatus.PENDING
        }

        return UpiParsedResponse(
            paymentStatus = paymentStatus,
            verificationStatus = verificationStatus,
            txnId = txnId,
            approvalRefNo = approvalRefNo,
            responseCode = responseCode,
            txnRef = txnRef,
            rawResponse = raw,
            appReportedStatus = statusStr.ifBlank { null }
        )
    }

    private fun parseParamMap(raw: String): Map<String, String> {
        val params = LinkedHashMap<String, String>()
        val queryPart = raw.substringAfter('?', raw).trim()
        if (queryPart.isBlank()) return params

        for (pair in queryPart.split('&')) {
            if (pair.isBlank()) continue
            val parts = pair.split('=', limit = 2)
            val key = decodeSafe(parts[0]).trim().lowercase()
            if (key.isBlank()) continue
            val value = if (parts.size == 2) decodeSafe(parts[1]).trim() else ""
            if (value.isNotBlank() || !params.containsKey(key)) {
                params[key] = value
            }
        }
        return params
    }

    private fun decodeSafe(value: String): String {
        return try {
            URLDecoder.decode(value, StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            value
        }
    }

    private fun extractRawResponse(intent: Intent?): String? {
        if (intent == null) return null

        // 1. Check "response" string extra
        val responseExtra = intent.getStringExtra("response")
        if (!responseExtra.isNullOrBlank()) return responseExtra

        // 2. Check intent data URI query
        val dataQuery = intent.data?.query
        if (!dataQuery.isNullOrBlank()) return dataQuery

        // 3. Check intent data URI as full string if scheme is upi
        val dataString = intent.dataString
        if (!dataString.isNullOrBlank() && dataString.contains('=')) {
            return if (dataString.contains('?')) dataString.substringAfter('?') else dataString
        }

        // 4. Assemble from extras bundle if present
        val extras = intent.extras
        if (extras != null && !extras.isEmpty) {
            val sb = StringBuilder()
            for (key in extras.keySet()) {
                val value = extras.get(key)?.toString() ?: ""
                if (sb.isNotEmpty()) sb.append("&")
                sb.append("$key=$value")
            }
            if (sb.isNotEmpty()) return sb.toString()
        }

        return null
    }
}
