package com.naman.rupeeflow.data.repository

import com.naman.rupeeflow.domain.model.*
import org.json.JSONObject

/** Reject explicit unknown states instead of allowing Room/legacy fallbacks to invent ledger meaning. */
internal object BackupDomainValidation {
    private inline fun <reified T : Enum<T>> names() = enumValues<T>().map { it.name }.toSet()
    private val transactionFields = mapOf(
        "paymentMethod" to names<PaymentMethod>(), "splitMethod" to names<SplitMethod>(),
        "transactionType" to names<TransactionType>(), "transactionStatus" to names<TransactionStatus>(),
        "source" to names<TransactionSource>(), "locationSource" to names<LocationSource>()
    )
    private val fields = mapOf(
        "transactions" to transactionFields,
        "transaction_participants" to mapOf("splitMethod" to names<SplitMethod>()),
        "friends" to mapOf("upiVerificationStatus" to names<FriendUpiVerificationStatus>()),
        "settlements" to mapOf("paymentMethod" to names<PaymentMethod>(),
            "upiPaymentStatus" to names<SettlementPaymentStatus>(),
            "upiVerificationStatus" to names<SettlementVerificationStatus>()),
        "payment_requests" to mapOf("status" to names<SettlementPaymentStatus>(),
            "verificationStatus" to names<SettlementVerificationStatus>()),
        "pending_transactions" to mapOf("detectedType" to names<TransactionType>(),
            "status" to names<PendingStatus>(), "source" to names<TransactionSource>(),
            "locationSource" to names<LocationSource>(), "verificationStatus" to names<SettlementVerificationStatus>()),
        "savings_goals" to mapOf("category" to names<SavingsGoalCategory>(),
            "priority" to names<SavingsGoalPriority>(), "status" to names<SavingsGoalStatus>()),
        "savings_entries" to mapOf("entryType" to names<SavingsEntryType>()),
        "report_drafts" to mapOf("periodType" to names<ReportPeriodType>())
    )
    private val nullable = setOf("locationSource", "verificationStatus")

    fun validate(root: JSONObject) {
        for ((table, columns) in fields) {
            val rows = root.optJSONArray(table) ?: continue
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                validateRow(row, columns, table)
                if (table == "transactions") {
                    val participants = row.optJSONArray("participants") ?: continue
                    for (j in 0 until participants.length()) {
                        validateRow(participants.getJSONObject(j), fields.getValue("transaction_participants"), "transaction_participants")
                    }
                }
            }
        }
    }

    private fun validateRow(row: JSONObject, columns: Map<String, Set<String>>, table: String) {
        for ((column, allowed) in columns) {
            // Older formats legitimately omit fields introduced in later versions.
            if (!row.has(column)) continue
            if (row.isNull(column) && column in nullable && table != "payment_requests") continue
            require(row.opt(column) is String && row.getString(column) in allowed) {
                "Invalid backup state: $table.$column"
            }
        }
    }
}
