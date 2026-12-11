package com.naman.rupeeflow.domain.matching

import java.util.Locale
import kotlin.math.abs

/**
 * Shared candidate projection evaluated uniformly by [TransactionMatchingEngine]
 * across Transactions, Split Pro Settlements, and Shareable Payment Requests.
 */
data class MatchCandidate(
    val id: String,
    val amountPaise: Long,
    val timestampMillis: Long,
    val knownRefsNormalized: Set<String>,
    val hasOnlyLocalPlaceholderRef: Boolean,
    val expectedVpa: String? = null,
    val expectedCounterpartyName: String? = null
)

sealed class BankMatchDecision {
    data class ExactUtrMatch(val candidateId: String) : BankMatchDecision()
    data class CorroboratedMatch(val candidateId: String) : BankMatchDecision()
    data class AmbiguousNeedsReview(
        val candidateIds: List<String>,
        val reason: String
    ) : BankMatchDecision()
    data class NoMatch(val reason: String) : BankMatchDecision()
}

/**
 * ✅ Centralized strict bank evidence matching engine.
 * Enforces:
 * 1. Exact normalized UTR/RRN matching takes top priority.
 * 2. Missing UTR/reference never produces automatic verification (amount+time alone rejected).
 * 3. Corroborated local-ref matching requires a valid incoming bank UTR + tight window + unique counterparty match.
 * 4. Multiple plausible candidates trigger [BankMatchDecision.AmbiguousNeedsReview] rather than guessing.
 */
object TransactionMatchingEngine {

    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val CORROBORATION_WINDOW_MS = 15L * 60L * 1000L

    fun evaluate(
        amountPaise: Long,
        incomingRefsNormalized: Set<String>,
        merchantOrPayee: String?,
        senderUpiId: String?,
        rawContent: String?,
        timestampMillis: Long,
        candidates: List<MatchCandidate>
    ): BankMatchDecision {
        if (amountPaise <= 0L) return BankMatchDecision.NoMatch("NON_POSITIVE_AMOUNT")
        if (incomingRefsNormalized.isEmpty()) return BankMatchDecision.NoMatch("MISSING_BANK_UTR")
        if (candidates.isEmpty()) return BankMatchDecision.NoMatch("NO_CANDIDATES")

        val withinDay = candidates.filter {
            it.amountPaise == amountPaise && abs(timestampMillis - it.timestampMillis) <= DAY_MS
        }
        if (withinDay.isEmpty()) return BankMatchDecision.NoMatch("OUTSIDE_24H_WINDOW_OR_AMOUNT_MISMATCH")

        // 1. Exact UTR / RRN match
        val exactMatches = withinDay.filter { candidate ->
            candidate.knownRefsNormalized.any { it in incomingRefsNormalized }
        }
        when {
            exactMatches.size == 1 -> return BankMatchDecision.ExactUtrMatch(exactMatches.single().id)
            exactMatches.size > 1 -> return BankMatchDecision.AmbiguousNeedsReview(
                candidateIds = exactMatches.map { it.id },
                reason = "MULTIPLE_EXACT_UTR_CANDIDATES"
            )
        }

        // 2. Corroborated local placeholder match (when P2P omitted `tr`, incoming bank alert has valid UTR)
        val incomingText = listOfNotNull(merchantOrPayee, senderUpiId, rawContent)
            .joinToString(" ")
            .lowercase(Locale.ROOT)
        val normIncomingMerchant = merchantOrPayee?.let { MerchantNormalizer.normalize(it) }.orEmpty()

        val corroborated = withinDay.filter { candidate ->
            if (!candidate.hasOnlyLocalPlaceholderRef) return@filter false
            if (abs(timestampMillis - candidate.timestampMillis) > CORROBORATION_WINDOW_MS) return@filter false

            val expectedVpa = candidate.expectedVpa?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
            val vpaMatch = expectedVpa != null && (
                senderUpiId?.trim()?.equals(expectedVpa, ignoreCase = true) == true ||
                    incomingText.contains(expectedVpa)
                )

            val expectedName = candidate.expectedCounterpartyName?.trim().orEmpty()
            val normExpected = MerchantNormalizer.normalize(expectedName)
            val nameMatch = expectedName.isNotBlank() && (
                (normExpected.length >= 2 && normIncomingMerchant.isNotBlank() &&
                    (normIncomingMerchant == normExpected ||
                        MerchantNormalizer.isSameMerchant(normIncomingMerchant, normExpected))) ||
                    (expectedName.length >= 3 && incomingText.contains(expectedName.lowercase(Locale.ROOT)))
                )
            vpaMatch || nameMatch
        }

        return when {
            corroborated.size == 1 -> BankMatchDecision.CorroboratedMatch(corroborated.single().id)
            corroborated.size > 1 -> BankMatchDecision.AmbiguousNeedsReview(
                candidateIds = corroborated.map { it.id },
                reason = "MULTIPLE_SAME_AMOUNT_COUNTERPARTY_MATCHES"
            )
            withinDay.size > 1 -> BankMatchDecision.AmbiguousNeedsReview(
                candidateIds = withinDay.map { it.id },
                reason = "MULTIPLE_UNCONFIRMED_SAME_AMOUNT_CANDIDATES"
            )
            else -> BankMatchDecision.NoMatch("NO_COUNTERPARTY_OR_UTR_CORROBORATION")
        }
    }
}
