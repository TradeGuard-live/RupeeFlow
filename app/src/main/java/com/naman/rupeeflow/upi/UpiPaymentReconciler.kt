package com.naman.rupeeflow.upi

import android.app.Activity
import android.content.Intent
import com.naman.rupeeflow.data.email.TransactionIngestionCoordinator
import com.naman.rupeeflow.data.repository.PendingTransactionRepository
import com.naman.rupeeflow.data.repository.TransactionRepository
import com.naman.rupeeflow.data.sms.parser.ReferenceExtractor
import com.naman.rupeeflow.domain.matching.MerchantNormalizer
import com.naman.rupeeflow.domain.model.PaymentMethod
import com.naman.rupeeflow.domain.model.PendingStatus
import com.naman.rupeeflow.domain.model.SettlementPaymentStatus
import com.naman.rupeeflow.domain.model.Transaction
import com.naman.rupeeflow.domain.model.TransactionSource
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.model.TransactionType
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.Locale

data class UpiInitiationResult(
    val transactionId: Long,
    val internalTransactionId: String,
    val paymentUri: String,
    val baseIntent: Intent,
    val chooserIntent: Intent
)

/**
 * Orchestrates direct UPI payment initiation from RupeeFlow and authoritative
 * bank SMS / notification / Gmail email UTR reconciliation.
 *
 * Security & Accounting Guarantees:
 * - Returning from an external UPI app NEVER marks a transaction as confirmed ([TransactionStatus.ACTIVE]).
 * - Transactions start in [TransactionStatus.PENDING] and only become [TransactionStatus.ACTIVE] when
 *   matched against authoritative bank confirmation (SMS/notification/email) or explicit manual resolution.
 * - Reconciles in-place against the original transaction record so zero duplicate expenses are created.
 * - Failed or cancelled transactions are never silently promoted to confirmed expenses.
 */
class UpiPaymentReconciler(
    private val transactionRepository: TransactionRepository,
    private val pendingTransactionRepository: PendingTransactionRepository? = null
) {

    private val _reconciledEvents = MutableSharedFlow<Transaction>(extraBufferCapacity = 16)
    val reconciledEvents: SharedFlow<Transaction> = _reconciledEvents.asSharedFlow()

    suspend fun initiatePayment(
        recipientUpiId: String,
        recipientName: String,
        amountPaise: Long,
        title: String,
        description: String = "",
        categoryId: Long = 1L,
        transactionDate: Long = System.currentTimeMillis(),
        merchantCode: String? = null,
        targetPackage: String? = null,
        tagIds: List<Long> = emptyList(),
        accountSource: String? = null,
        scannedMerchantRef: String? = null
    ): UpiInitiationResult {
        val cleanUpi = recipientUpiId.trim().lowercase(Locale.ROOT)
        require(UpiValidator.isValidUpiId(cleanUpi)) { "Please enter a valid recipient UPI ID" }
        require(amountPaise > 0L) { "Payment amount must be greater than zero" }

        val cleanName = recipientName.trim().ifBlank {
            throw IllegalArgumentException("Recipient / merchant name is required")
        }
        val cleanTitle = title.trim().ifBlank { cleanName }
        val cleanDescription = description.trim()
        val cleanAccountSource = accountSource?.trim()?.ifBlank { null }
        val cleanTagIds = tagIds.distinct()
        val primaryTagId = cleanTagIds.firstOrNull()
        val internalId = UpiIntentBuilder.generateTransactionReference()

        // ✅ Persist complete user-entered metadata (tags, account source, date, category, merchant) up-front.
        // Local internalId keeps `RF...` prefix so bank reconciliation still requires authoritative bank confirmation.
        val pendingTxn = Transaction(
            id = 0L,
            title = cleanTitle,
            description = cleanDescription,
            amountPaise = amountPaise,
            categoryId = categoryId.coerceAtLeast(1L),
            transactionDate = transactionDate,
            paymentMethod = PaymentMethod.UPI,
            accountSource = cleanAccountSource,
            paidByFriendId = null,
            transactionType = TransactionType.EXPENSE,
            transactionStatus = TransactionStatus.PENDING,
            source = TransactionSource.UPI_INITIATED,
            merchantName = cleanName,
            rawMerchant = cleanName,
            merchantNormalized = MerchantNormalizer.normalize(cleanName).takeIf { it.isNotBlank() },
            upiId = cleanUpi,
            referenceNumber = internalId,
            internalTransactionId = internalId,
            bankConfirmationArrived = false,
            reconciliationSource = null,
            reconciledAt = null,
            upiFailureReason = null,
            tagId = primaryTagId,
            tagIds = cleanTagIds
        )

        val savedId = transactionRepository.saveTransaction(pendingTxn)
        val noteForUri = cleanDescription.ifBlank {
            scannedMerchantRef?.trim()?.takeIf { it.isNotBlank() }?.let { "$cleanTitle ($it)" } ?: cleanTitle
        }
        val paymentUri = UpiIntentBuilder.buildStandardPaymentUri(
            receiverUpiId = cleanUpi,
            receiverName = cleanName,
            amountPaise = amountPaise,
            description = noteForUri,
            transactionRef = internalId,
            merchantCode = merchantCode
        )
        val baseIntent = UpiIntentBuilder.buildStandardPaymentIntent(
            receiverUpiId = cleanUpi,
            receiverName = cleanName,
            amountPaise = amountPaise,
            description = noteForUri,
            transactionRef = internalId,
            merchantCode = merchantCode,
            targetPackage = targetPackage
        )
        val chooserIntent = UpiIntentBuilder.buildPaymentChooserIntent(
            receiverUpiId = cleanUpi,
            receiverName = cleanName,
            amountPaise = amountPaise,
            description = noteForUri,
            transactionRef = internalId,
            merchantCode = merchantCode,
            targetPackage = targetPackage
        )

        return UpiInitiationResult(
            transactionId = savedId,
            internalTransactionId = internalId,
            paymentUri = paymentUri,
            baseIntent = baseIntent,
            chooserIntent = chooserIntent
        )
    }

    /**
     * Handles activity callback from external UPI app.
     * NEVER marks transaction ACTIVE solely from the UPI app response; waits for authoritative
     * bank SMS/notification/email confirmation or reconciles against an already-arrived bank alert.
     */
    suspend fun handleUpiActivityResult(
        transactionId: Long,
        resultCode: Int,
        data: Intent?
    ): Transaction {
        val existing = transactionRepository.getTransactionById(transactionId)
            ?: throw IllegalArgumentException("Transaction #$transactionId not found")

        // If bank SMS/notification/email already reconciled this transaction while in UPI app, return it intact.
        if (existing.transactionStatus == TransactionStatus.ACTIVE && existing.bankConfirmationArrived) {
            return existing
        }

        val parsed = UpiResponseParser.parseActivityResult(resultCode, data)
        val responseHintRef = parsed.approvalRefNo?.trim()?.takeIf { it.isNotBlank() }
            ?: parsed.txnId?.trim()?.takeIf { it.isNotBlank() }

        when (parsed.paymentStatus) {
            SettlementPaymentStatus.FAILED -> {
                val updated = existing.copy(
                    transactionStatus = TransactionStatus.FAILED,
                    upiReferenceNumber = responseHintRef ?: existing.upiReferenceNumber,
                    upiFailureReason = "UPI app reported payment failure" +
                        (parsed.responseCode?.takeIf { it.isNotBlank() }?.let { " (Code: $it)" } ?: "")
                )
                transactionRepository.saveTransaction(updated)
                return updated
            }
            SettlementPaymentStatus.CANCELLED -> {
                // Only mark cancelled if bank confirmation has not arrived independently
                val maybeConfirmed = retryReconciliation(transactionId)
                if (maybeConfirmed != null && maybeConfirmed.transactionStatus == TransactionStatus.ACTIVE) {
                    return maybeConfirmed
                }
                val updated = existing.copy(
                    transactionStatus = TransactionStatus.CANCELLED,
                    upiFailureReason = "Payment cancelled before completion"
                )
                transactionRepository.saveTransaction(updated)
                return updated
            }
            else -> {
                // Keep PENDING! Store any reference hint returned by the UPI app for matching,
                // and check if bank SMS/email has already landed.
                val withHint = if (
                    responseHintRef != null &&
                    (existing.upiReferenceNumber.isNullOrBlank() ||
                        existing.upiReferenceNumber == existing.internalTransactionId)
                ) {
                    existing.copy(upiReferenceNumber = responseHintRef).also {
                        transactionRepository.saveTransaction(it)
                    }
                } else {
                    existing
                }
                return retryReconciliation(transactionId) ?: withHint
            }
        }
    }

    /**
     * Marks a pending UPI transaction as failed when no UPI app is available or launch failed.
     */
    suspend fun markUpiAppUnavailable(transactionId: Long): Transaction {
        val existing = transactionRepository.getTransactionById(transactionId)
            ?: throw IllegalArgumentException("Transaction #$transactionId not found")
        if (existing.transactionStatus == TransactionStatus.ACTIVE) return existing
        val updated = existing.copy(
            transactionStatus = TransactionStatus.FAILED,
            upiFailureReason = "No compatible UPI app installed on device"
        )
        transactionRepository.saveTransaction(updated)
        return updated
    }

    /**
     * Reconciles an incoming bank SMS, banking notification, or Gmail email against active
     * [TransactionStatus.PENDING] UPI-initiated transactions.
     * Failed/cancelled/ignored transactions are NEVER auto-promoted.
     */
    suspend fun reconcileIncomingBankTransaction(
        amountPaise: Long,
        type: TransactionType,
        referenceNumber: String? = null,
        upiReferenceNumber: String? = null,
        merchantOrPayee: String? = null,
        senderUpiId: String? = null,
        accountLast4: String? = null,
        timestamp: Long = System.currentTimeMillis(),
        rawContent: String? = null,
        source: TransactionSource
    ): Transaction? {
        if (amountPaise <= 0L) return null
        if (type != TransactionType.EXPENSE && type != TransactionType.UPI_LITE_PAYMENT) return null

        val pendingCandidates = transactionRepository.getPendingPaymentTransactionsList()
            .filter { it.transactionStatus == TransactionStatus.PENDING && it.amountPaise == amountPaise }
        if (pendingCandidates.isEmpty()) return null

        val extractedFromContent = rawContent?.let {
            ReferenceExtractor.extractUpiReference(it) ?: ReferenceExtractor.extract(it)
        }
        val rawBestRef = upiReferenceNumber?.trim()?.takeIf { it.isNotBlank() }
            ?: referenceNumber?.trim()?.takeIf { it.isNotBlank() }
            ?: extractedFromContent?.trim()?.takeIf { it.isNotBlank() }

        val normIncomingRefs = setOfNotNull(
            TransactionIngestionCoordinator.normalizeReference(upiReferenceNumber),
            TransactionIngestionCoordinator.normalizeReference(referenceNumber),
            TransactionIngestionCoordinator.normalizeReference(extractedFromContent)
        )

        val incomingText = listOfNotNull(merchantOrPayee, senderUpiId, rawContent)
            .joinToString(" ")
            .lowercase(Locale.ROOT)
        val normIncomingMerchant = merchantOrPayee?.let { MerchantNormalizer.normalize(it) }.orEmpty()

        val matchCandidates = pendingCandidates.map { candidate ->
            val candidateRefs = setOfNotNull(
                TransactionIngestionCoordinator.normalizeReference(candidate.upiReferenceNumber),
                TransactionIngestionCoordinator.normalizeReference(candidate.referenceNumber),
                TransactionIngestionCoordinator.normalizeReference(candidate.internalTransactionId)
            )
            val isLocalOnly = candidate.upiReferenceNumber.isNullOrBlank() ||
                candidate.upiReferenceNumber.startsWith("RF", ignoreCase = true)
            com.naman.rupeeflow.domain.matching.MatchCandidate(
                id = candidate.id.toString(),
                amountPaise = candidate.amountPaise,
                timestampMillis = candidate.transactionDate,
                knownRefsNormalized = candidateRefs,
                hasOnlyLocalPlaceholderRef = isLocalOnly,
                expectedVpa = candidate.upiId,
                expectedCounterpartyName = candidate.merchantName
            )
        }

        val decision = com.naman.rupeeflow.domain.matching.TransactionMatchingEngine.evaluate(
            amountPaise = amountPaise,
            incomingRefsNormalized = normIncomingRefs,
            merchantOrPayee = merchantOrPayee,
            senderUpiId = senderUpiId,
            rawContent = rawContent,
            timestampMillis = timestamp,
            candidates = matchCandidates
        )

        val matchedId = when (decision) {
            is com.naman.rupeeflow.domain.matching.BankMatchDecision.ExactUtrMatch -> decision.candidateId.toLong()
            is com.naman.rupeeflow.domain.matching.BankMatchDecision.CorroboratedMatch -> decision.candidateId.toLong()
            is com.naman.rupeeflow.domain.matching.BankMatchDecision.AmbiguousNeedsReview -> {
                for (idStr in decision.candidateIds) {
                    val cId = idStr.toLongOrNull() ?: continue
                    val cand = pendingCandidates.firstOrNull { it.id == cId } ?: continue
                    transactionRepository.saveTransaction(
                        cand.copy(
                            upiFailureReason = "Multiple pending payments share this amount; confirm manually",
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    UpiDiagnostics.logCandidateRejection("Transaction", cId, decision.reason)
                }
                UpiDiagnostics.logReconciliationResult("Transaction", source.name, false, reason = decision.reason)
                return null
            }
            is com.naman.rupeeflow.domain.matching.BankMatchDecision.NoMatch -> {
                UpiDiagnostics.logReconciliationResult("Transaction", source.name, false, reason = decision.reason)
                return null
            }
        }
        val bestCandidate = pendingCandidates.first { it.id == matchedId }

        val confirmedUtr = rawBestRef ?: bestCandidate.upiReferenceNumber ?: bestCandidate.referenceNumber
        val now = System.currentTimeMillis()
        val reconciled = bestCandidate.copy(
            transactionStatus = TransactionStatus.ACTIVE,
            referenceNumber = confirmedUtr ?: bestCandidate.referenceNumber,
            upiReferenceNumber = confirmedUtr ?: bestCandidate.upiReferenceNumber,
            // ✅ Keep user-selected payment source when already provided; enrich with detected account otherwise
            accountSource = bestCandidate.accountSource?.takeIf { it.isNotBlank() } ?: accountLast4,
            reconciliationSource = source.name,
            reconciledAt = now,
            bankConfirmationArrived = true,
            upiFailureReason = null,
            updatedAt = now
        )

        transactionRepository.saveTransaction(reconciled)
        UpiDiagnostics.logReconciliationResult("Transaction", source.name, true, reconciled.id, "Confirmed via bank UTR")
        UpiDiagnostics.logStateTransition("Transaction", reconciled.id, TransactionStatus.PENDING.name, TransactionStatus.ACTIVE.name, source.name)
        _reconciledEvents.tryEmit(reconciled)
        return reconciled
    }

    /**
     * Retries reconciliation for a specific pending transaction against already-captured
     * bank SMS, notification, and email records in [PendingTransactionRepository].
     */
    suspend fun retryReconciliation(transactionId: Long): Transaction? {
        val target = transactionRepository.getTransactionById(transactionId) ?: return null
        if (target.transactionStatus == TransactionStatus.ACTIVE && target.bankConfirmationArrived) {
            return target
        }
        // Never silently promote failed or cancelled transactions
        if (target.transactionStatus != TransactionStatus.PENDING) return null

        val pendingDetections = pendingTransactionRepository?.getPendingTransactionsList().orEmpty()
        for (det in pendingDetections) {
            if (det.detectedAmountPaise != target.amountPaise) continue
            if (det.detectedType != TransactionType.EXPENSE && det.detectedType != TransactionType.UPI_LITE_PAYMENT) continue

            val reconciled = reconcileIncomingBankTransaction(
                amountPaise = det.detectedAmountPaise,
                type = det.detectedType,
                referenceNumber = det.referenceNumber,
                upiReferenceNumber = det.upiReferenceNumber,
                merchantOrPayee = det.detectedMerchant,
                senderUpiId = det.upiId,
                accountLast4 = det.detectedAccount,
                timestamp = det.timestamp,
                rawContent = det.rawContent,
                source = det.source
            )
            if (reconciled != null && reconciled.id == target.id) {
                pendingTransactionRepository?.resolvePendingTransaction(det.id)
                return reconciled
            }
        }
        return null
    }

    /**
     * Allows user to manually confirm an unmatched pending UPI payment without creating duplicates.
     * Requires explicit user action; optionally records user-entered UTR.
     */
    suspend fun confirmManually(transactionId: Long, manualUtr: String? = null): Transaction {
        val existing = transactionRepository.getTransactionById(transactionId)
            ?: throw IllegalArgumentException("Transaction #$transactionId not found")
        if (existing.transactionStatus == TransactionStatus.ACTIVE) return existing

        val cleanUtr = manualUtr?.trim()?.takeIf { it.isNotBlank() }
        val updated = existing.copy(
            transactionStatus = TransactionStatus.ACTIVE,
            referenceNumber = cleanUtr ?: existing.referenceNumber,
            upiReferenceNumber = cleanUtr ?: existing.upiReferenceNumber,
            reconciliationSource = if (cleanUtr != null) "MANUAL_WITH_UTR" else "MANUAL",
            reconciledAt = System.currentTimeMillis(),
            bankConfirmationArrived = existing.bankConfirmationArrived || cleanUtr != null,
            upiFailureReason = null,
            updatedAt = System.currentTimeMillis()
        )
        transactionRepository.saveTransaction(updated)

        // If a pending bank detection matches this UTR or exact amount+tight time, mark it RESOLVED to avoid duplicates
        val pendingDetections = pendingTransactionRepository?.getPendingTransactionsList().orEmpty()
        val matchingPending = pendingDetections.firstOrNull { det ->
            val utrMatches = cleanUtr != null && (
                det.upiReferenceNumber.equals(cleanUtr, ignoreCase = true) ||
                det.referenceNumber.equals(cleanUtr, ignoreCase = true)
            )
            val amountAndTimeMatch = det.detectedAmountPaise == existing.amountPaise &&
                kotlin.math.abs(det.timestamp - existing.transactionDate) <= 10L * 60 * 1000L &&
                (det.detectedMerchant.isNullOrBlank() ||
                 existing.merchantName.isNullOrBlank() ||
                 MerchantNormalizer.isSameMerchant(det.detectedMerchant, existing.merchantName))
            utrMatches || amountAndTimeMatch
        }
        if (matchingPending != null) {
            pendingTransactionRepository?.resolvePendingTransaction(matchingPending.id)
        }

        _reconciledEvents.tryEmit(updated)
        return updated
    }

    suspend fun cancelPayment(transactionId: Long): Transaction {
        val existing = transactionRepository.getTransactionById(transactionId)
            ?: throw IllegalArgumentException("Transaction #$transactionId not found")
        if (existing.transactionStatus == TransactionStatus.ACTIVE) return existing
        val updated = existing.copy(
            transactionStatus = TransactionStatus.CANCELLED,
            upiFailureReason = "Cancelled by user",
            updatedAt = System.currentTimeMillis()
        )
        transactionRepository.saveTransaction(updated)
        return updated
    }

    suspend fun deleteUnconfirmedPayment(transactionId: Long) {
        val existing = transactionRepository.getTransactionById(transactionId) ?: return
        if (existing.transactionStatus != TransactionStatus.ACTIVE) {
            transactionRepository.deleteTransaction(transactionId)
        }
    }
}
