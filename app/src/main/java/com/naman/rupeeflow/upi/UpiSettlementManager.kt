package com.naman.rupeeflow.upi

import android.content.Context
import android.content.Intent
import com.naman.rupeeflow.data.repository.FriendRepository
import com.naman.rupeeflow.data.repository.GroupActivityRepository
import com.naman.rupeeflow.data.repository.SettlementRepository
import com.naman.rupeeflow.domain.model.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class UpiSettlementManager(
    private val settlementRepository: SettlementRepository,
    private val groupActivityRepository: GroupActivityRepository? = null,
    private val friendRepository: FriendRepository? = null
) {

    private val _settlementReconciledEvents = MutableSharedFlow<Settlement>(extraBufferCapacity = 16)
    val settlementReconciledEvents: SharedFlow<Settlement> = _settlementReconciledEvents.asSharedFlow()

    /**
     * Creates an INITIATED settlement record and builds the corresponding UPI payment Intent.
     * Supports actual UPI IDs only. A phone-number-only recipient must use the
     * separate manual-transfer flow; a number is never converted into a VPA.
     * The settlement does not affect the financial ledger while in INITIATED or PENDING status.
     */
    suspend fun initiateSettlement(
        friend: Friend,
        amountPaise: Long,
        groupId: Long? = null,
        note: String? = null,
        targetPackage: String? = null,
        customVpa: String? = null,
        phoneNumber: String? = null
    ): Pair<Long, Intent> {
        val upiId = when {
            !customVpa.isNullOrBlank() -> {
                val clean = customVpa.trim()
                require(UpiValidator.isValidUpiId(clean)) { "Invalid custom UPI ID: $clean" }
                clean
            }
            !phoneNumber.isNullOrBlank() -> throw IllegalArgumentException(
                "A mobile number is not a UPI ID. Open the selected app and enter the number manually."
            )
            !friend.upiId.isNullOrBlank() -> {
                val clean = friend.upiId.trim()
                require(UpiValidator.isValidUpiId(clean)) { "Friend does not have a valid UPI ID" }
                clean
            }
            !friend.phoneNumber.isNullOrBlank() -> throw IllegalArgumentException(
                "This recipient has a phone number but no verified UPI ID. Use manual transfer."
            )
            else -> {
                throw IllegalArgumentException("Friend does not have a valid UPI ID or phone number")
            }
        }
        require(amountPaise > 0L) {
            "Settlement amount must be greater than zero"
        }

        val transactionRef = UpiIntentBuilder.generateTransactionReference()
        val defaultNote = note?.trim()?.takeIf { it.isNotBlank() }
            ?: "RupeeFlow settlement to ${friend.name}"

        val settlement = Settlement(
            id = 0L,
            payerId = null, // ME
            receiverId = friend.id,
            amountPaise = amountPaise,
            settlementDate = System.currentTimeMillis(),
            paymentMethod = PaymentMethod.UPI,
            referenceNumber = transactionRef,
            notes = defaultNote,
            groupId = groupId,
            isReversed = false,
            upiPaymentStatus = SettlementPaymentStatus.INITIATED,
            upiVerificationStatus = SettlementVerificationStatus.PENDING,
            upiTransactionRef = transactionRef,
            upiReceiverVpa = upiId
        )

        val settlementId = settlementRepository.recordSettlement(settlement)

        // For peer-to-peer friend settlements, transactionRef (tr) must NOT be passed to UPI URI.
        // NPCI UPI specification restricts 'tr' to merchant transactions.
        // Supplying 'tr' for personal accounts causes BHIM and MobiKwik to display an error.
        val intent = UpiIntentBuilder.buildUpiIntent(
            receiverUpiId = upiId,
            receiverName = friend.upiVerifiedName ?: friend.name,
            amountPaise = amountPaise,
            note = defaultNote,
            transactionRef = null,
            targetPackage = targetPackage
        )

        UpiDiagnostics.logIntentBuilt(
            action = intent.action ?: "android.intent.action.VIEW",
            targetPackage = targetPackage,
            uriString = intent.dataString
        )

        return Pair(settlementId, intent)
    }

    /**
     * Creates an INITIATED settlement record when launching PhonePe or BHIM directly
     * without an automated UPI intent (e.g. when the user chooses to open the app directly,
     * paste the phone number, and enter the amount manually due to third-party intent restrictions).
     */
    suspend fun initiateDirectAppSettlement(
        friend: Friend,
        amountPaise: Long,
        targetPackage: String,
        groupId: Long? = null,
        note: String? = null,
        phoneNumber: String? = null
    ): Long {
        require(amountPaise > 0L) { "Settlement amount must be greater than zero" }

        val cleanPhone = phoneNumber?.let { UpiValidator.cleanPhoneNumber(it) }
            ?: friend.phoneNumber?.let { UpiValidator.cleanPhoneNumber(it) }
        // ✅ Keep the VPA empty unless the friend supplied a real, validated VPA.
        // The phone number is intentionally not persisted as a fabricated payment address.
        val receiverIdentifier = friend.upiId?.trim()?.takeIf(UpiValidator::isValidUpiId)

        val transactionRef = UpiIntentBuilder.generateTransactionReference()
        val defaultNote = note?.trim()?.takeIf { it.isNotBlank() }
            ?: "RupeeFlow settlement to ${friend.name}"

        val settlement = Settlement(
            id = 0L,
            payerId = null, // ME
            receiverId = friend.id,
            amountPaise = amountPaise,
            settlementDate = System.currentTimeMillis(),
            paymentMethod = PaymentMethod.UPI,
            referenceNumber = transactionRef,
            notes = defaultNote,
            groupId = groupId,
            isReversed = false,
            upiPaymentStatus = SettlementPaymentStatus.INITIATED,
            upiVerificationStatus = SettlementVerificationStatus.PENDING,
            upiTransactionRef = transactionRef,
            upiReceiverVpa = receiverIdentifier
        )

        return settlementRepository.recordSettlement(settlement)
    }

    /**
     * Builds a fallback generic UPI intent without package constraint for system chooser.
     */
    fun buildGenericUpiIntent(
        friend: Friend,
        amountPaise: Long,
        note: String? = null
    ): Intent {
        val upiId = friend.upiId?.trim() ?: ""
        val defaultNote = note?.trim()?.takeIf { it.isNotBlank() }
            ?: "RupeeFlow settlement to ${friend.name}"
        return UpiIntentBuilder.buildUpiIntent(
            receiverUpiId = upiId,
            receiverName = friend.upiVerifiedName ?: friend.name,
            amountPaise = amountPaise,
            note = defaultNote,
            transactionRef = null,
            targetPackage = null
        )
    }

    /**
     * Processes activity result upon return from external UPI app.
     * Prevents duplicate execution if payment was already recorded as SUCCESS.
     */
    suspend fun handlePaymentResult(
        settlementId: Long,
        resultCode: Int,
        data: Intent?,
        recentDetectedDebits: List<PendingTransaction> = emptyList()
    ): Settlement {
        val existing = settlementRepository.getSettlementById(settlementId)
            ?: throw IllegalArgumentException("Settlement with ID $settlementId not found")

        // Idempotency: if already SUCCESS and ledger-applied, do not re-process
        if (existing.upiPaymentStatus == SettlementPaymentStatus.SUCCESS &&
            (existing.upiVerificationStatus == SettlementVerificationStatus.AUTOMATIC_VERIFIED ||
             existing.upiVerificationStatus == SettlementVerificationStatus.MANUAL_UNVERIFIED)) {
            return existing
        }

        val returnedKeys = UpiResponseParser.extractResponseKeys(data)
        val parsed = UpiResponseParser.parseActivityResult(resultCode, data)
        UpiDiagnostics.logActivityResult(resultCode, returnedKeys, parsed.paymentStatus.name)

        var finalPaymentStatus = parsed.paymentStatus
        var finalVerificationStatus = parsed.verificationStatus
        val approvalRef = parsed.approvalRefNo ?: parsed.txnId

        // ✅ Only promote to AUTOMATIC_VERIFIED when corroborated by an authoritative bank debit
        // matching both amount and normalized UTR/reference. Never trust external app callbacks alone.
        val normApprovalRef = com.naman.rupeeflow.data.email.TransactionIngestionCoordinator.normalizeReference(approvalRef)
        val bankMatched = if (!normApprovalRef.isNullOrBlank() && recentDetectedDebits.isNotEmpty()) {
            recentDetectedDebits.any { det ->
                val detRef = com.naman.rupeeflow.data.email.TransactionIngestionCoordinator.normalizeReference(
                    det.upiReferenceNumber ?: det.referenceNumber
                )
                det.detectedAmountPaise == existing.amountPaise && detRef == normApprovalRef
            }
        } else {
            false
        }

        if (bankMatched) {
            finalPaymentStatus = SettlementPaymentStatus.SUCCESS
            finalVerificationStatus = SettlementVerificationStatus.AUTOMATIC_VERIFIED
        }

        val updated = existing.copy(
            upiPaymentStatus = finalPaymentStatus,
            upiVerificationStatus = finalVerificationStatus,
            referenceNumber = approvalRef ?: existing.referenceNumber,
            upiTransactionRef = parsed.txnId ?: existing.upiTransactionRef,
            upiResponseRaw = parsed.rawResponse ?: existing.upiResponseRaw
        )

        settlementRepository.updateSettlement(updated)

        UpiDiagnostics.logStateTransition(
            entityType = "Settlement",
            recordId = updated.id,
            fromState = existing.upiPaymentStatus.name,
            toState = "${updated.upiPaymentStatus.name}/${updated.upiVerificationStatus.name}",
            reason = if (bankMatched) "Matched supplied bank debit UTR" else "External UPI app callback"
        )

        UpiDiagnostics.logLedgerSafety(
            settlementId = updated.id,
            affectsLedger = updated.affectsLedger,
            reason = "Payment status is ${updated.upiPaymentStatus}, verification is ${updated.upiVerificationStatus}"
        )

        // Record group activity if settlement is verified and has groupId
        if (updated.affectsLedger && updated.groupId != null && groupActivityRepository != null) {
            try {
                groupActivityRepository.recordActivity(
                    groupId = updated.groupId,
                    activityType = GroupActivityType.SETTLEMENT_RECORDED,
                    actorName = "You",
                    description = "You settled UPI payment of ${updated.amountPaise / 100} INR"
                )
            } catch (_: Exception) {
                // Non-fatal activity logging
            }
        }

        return updated
    }

    /**
     * Explicit manual user confirmation when authoritative bank verification is unavailable.
     * Strictly records verificationStatus as MANUAL_UNVERIFIED (never labeled bank-verified).
     */
    suspend fun confirmManuallyUnverified(settlementId: Long): Settlement {
        val existing = settlementRepository.getSettlementById(settlementId)
            ?: throw IllegalArgumentException("Settlement with ID $settlementId not found")

        if (existing.upiPaymentStatus == SettlementPaymentStatus.SUCCESS &&
            (existing.upiVerificationStatus == SettlementVerificationStatus.AUTOMATIC_VERIFIED ||
             existing.upiVerificationStatus == SettlementVerificationStatus.MANUAL_UNVERIFIED)) {
            return existing
        }

        val updated = existing.copy(
            upiPaymentStatus = SettlementPaymentStatus.SUCCESS,
            upiVerificationStatus = SettlementVerificationStatus.MANUAL_UNVERIFIED
        )

        settlementRepository.updateSettlement(updated)

        if (updated.affectsLedger && updated.groupId != null && groupActivityRepository != null) {
            try {
                groupActivityRepository.recordActivity(
                    groupId = updated.groupId,
                    activityType = GroupActivityType.SETTLEMENT_RECORDED,
                    actorName = "You",
                    description = "You settled payment of ${updated.amountPaise / 100} INR (Manual Confirmation)"
                )
            } catch (_: Exception) {
                // Non-fatal
            }
        }

        return updated
    }

    /**
     * Cancels an initiated settlement without affecting the ledger.
     */
    suspend fun cancelSettlement(settlementId: Long): Settlement {
        val existing = settlementRepository.getSettlementById(settlementId)
            ?: throw IllegalArgumentException("Settlement with ID $settlementId not found")

        val updated = existing.copy(
            upiPaymentStatus = SettlementPaymentStatus.CANCELLED,
            upiVerificationStatus = SettlementVerificationStatus.UNVERIFIED
        )

        settlementRepository.updateSettlement(updated)
        return updated
    }

    /**
     * Creates an INITIATED settlement record for a QR code payment session.
     * Does not affect the financial ledger while in INITIATED or PENDING status.
     */
    suspend fun initiateQrSettlement(
        friend: Friend,
        amountPaise: Long,
        isPayingFriend: Boolean,
        qrReference: String,
        groupId: Long? = null,
        note: String? = null
    ): Long {
        require(amountPaise > 0L) { "Settlement amount must be greater than zero" }

        val defaultNote = note?.trim()?.takeIf { it.isNotBlank() }
            ?: if (isPayingFriend) "RupeeFlow settlement to ${friend.name}" else "RupeeFlow settlement from ${friend.name}"

        val settlement = Settlement(
            id = 0L,
            payerId = if (isPayingFriend) null else friend.id,
            receiverId = if (isPayingFriend) friend.id else null,
            amountPaise = amountPaise,
            settlementDate = System.currentTimeMillis(),
            paymentMethod = PaymentMethod.UPI,
            referenceNumber = qrReference,
            notes = defaultNote,
            groupId = groupId,
            isReversed = false,
            upiPaymentStatus = SettlementPaymentStatus.INITIATED,
            upiVerificationStatus = SettlementVerificationStatus.PENDING,
            upiTransactionRef = qrReference,
            upiPayerVpa = if (!isPayingFriend) friend.upiId else null,
            upiReceiverVpa = if (isPayingFriend) friend.upiId else null
        )

        return settlementRepository.recordSettlement(settlement)
    }

    /**
     * Updates an initiated settlement's amount and reference.
     */
    suspend fun updatePendingSettlementAmount(
        settlementId: Long,
        newAmountPaise: Long,
        newQrReference: String? = null
    ): Settlement {
        val existing = settlementRepository.getSettlementById(settlementId)
            ?: throw IllegalArgumentException("Settlement with ID $settlementId not found")
        require(newAmountPaise > 0L) { "Settlement amount must be greater than zero" }

        val updated = existing.copy(
            amountPaise = newAmountPaise,
            referenceNumber = newQrReference ?: existing.referenceNumber,
            upiTransactionRef = newQrReference ?: existing.upiTransactionRef
        )
        settlementRepository.updateSettlement(updated)
        return updated
    }

    /**
     * Matches an incoming bank/UPI transaction against active pending settlement sessions.
     * Reconciles matching settlement by updating it to SUCCESS with AUTOMATIC_VERIFIED.
     */
    suspend fun reconcileIncomingTransaction(
        amountPaise: Long,
        type: TransactionType,
        referenceNumber: String? = null,
        upiReferenceNumber: String? = null,
        merchantOrPayee: String? = null,
        senderUpiId: String? = null,
        timestamp: Long = System.currentTimeMillis(),
        rawContent: String? = null
    ): Settlement? {
        if (amountPaise <= 0L) return null

        val allSettlements = settlementRepository.getAllSettlementsList()
        val pendingCandidates = allSettlements.filter { s ->
            !s.isReversed &&
            (s.upiPaymentStatus == SettlementPaymentStatus.INITIATED ||
             s.upiPaymentStatus == SettlementPaymentStatus.PENDING_VERIFICATION)
        }

        if (pendingCandidates.isEmpty()) return null

        // Exact amount match
        val amountMatches = pendingCandidates.filter { it.amountPaise == amountPaise }
        if (amountMatches.isEmpty()) return null

        // Direction match:
        // EXPENSE: User paid friend (payerId == null, receiverId != null)
        // INCOME: Friend paid user (payerId != null, receiverId == null)
        val directionMatches = amountMatches.filter { s ->
            when (type) {
                TransactionType.EXPENSE -> s.payerId == null && s.receiverId != null
                TransactionType.INCOME -> s.payerId != null && s.receiverId == null
                else -> false
            }
        }
        if (directionMatches.isEmpty()) return null

        val extractedFromContent = rawContent?.let {
            com.naman.rupeeflow.data.sms.parser.ReferenceExtractor.extractUpiReference(it)
                ?: com.naman.rupeeflow.data.sms.parser.ReferenceExtractor.extract(it)
        }
        val ref = upiReferenceNumber?.trim()?.takeIf { it.isNotBlank() }
            ?: referenceNumber?.trim()?.takeIf { it.isNotBlank() }
            ?: extractedFromContent?.trim()?.takeIf { it.isNotBlank() }
        // ✅ Never auto-verify when no bank reference/UTR exists on the incoming transaction.
        if (ref.isNullOrBlank()) {
            UpiDiagnostics.logReconciliationResult("Settlement", "BANK_ALERT", false, reason = "Missing bank reference/UTR")
            return null
        }

        val normRef = com.naman.rupeeflow.data.email.TransactionIngestionCoordinator.normalizeReference(ref)
            ?: return null
        val matchCandidates = directionMatches.map { candidate ->
            val friendId = candidate.receiverId ?: candidate.payerId
            val friend = if (friendId != null) friendRepository?.getFriendById(friendId) else null
            val expectedVpa = (candidate.upiReceiverVpa ?: candidate.upiPayerVpa ?: friend?.upiId)
                ?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            val expectedName = (friend?.upiVerifiedName ?: friend?.name
                ?: candidate.notes?.substringAfter(" to ", "")?.ifBlank { candidate.notes.substringAfter(" from ", "") })
                ?.trim().orEmpty()
            val knownRefs = setOfNotNull(
                com.naman.rupeeflow.data.email.TransactionIngestionCoordinator.normalizeReference(candidate.upiTransactionRef),
                com.naman.rupeeflow.data.email.TransactionIngestionCoordinator.normalizeReference(candidate.referenceNumber)
            )
            val isLocalPlaceholderOnly = candidate.upiPaymentStatus == SettlementPaymentStatus.INITIATED ||
                setOfNotNull(candidate.upiTransactionRef, candidate.referenceNumber)
                    .all { it.startsWith("RF", ignoreCase = true) || it.startsWith("REF", ignoreCase = true) }

            com.naman.rupeeflow.domain.matching.MatchCandidate(
                id = candidate.id.toString(),
                amountPaise = candidate.amountPaise,
                timestampMillis = candidate.settlementDate.takeIf { it > 0L } ?: candidate.createdAt,
                knownRefsNormalized = knownRefs,
                hasOnlyLocalPlaceholderRef = isLocalPlaceholderOnly,
                expectedVpa = expectedVpa,
                expectedCounterpartyName = expectedName
            )
        }

        val decision = com.naman.rupeeflow.domain.matching.TransactionMatchingEngine.evaluate(
            amountPaise = amountPaise,
            incomingRefsNormalized = setOf(normRef),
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
                // ✅ Flag ambiguous same-amount pending settlements as NEEDS_REVIEW rather than guessing.
                for (idStr in decision.candidateIds) {
                    val cId = idStr.toLongOrNull() ?: continue
                    val cand = directionMatches.firstOrNull { it.id == cId } ?: continue
                    if (cand.upiVerificationStatus != SettlementVerificationStatus.NEEDS_REVIEW) {
                        settlementRepository.updateSettlement(
                            cand.copy(
                                upiPaymentStatus = SettlementPaymentStatus.PENDING_VERIFICATION,
                                upiVerificationStatus = SettlementVerificationStatus.NEEDS_REVIEW
                            )
                        )
                    }
                    UpiDiagnostics.logCandidateRejection("Settlement", cId, decision.reason)
                }
                UpiDiagnostics.logReconciliationResult("Settlement", "BANK_ALERT", false, reason = decision.reason)
                return null
            }
            is com.naman.rupeeflow.domain.matching.BankMatchDecision.NoMatch -> {
                UpiDiagnostics.logReconciliationResult("Settlement", "BANK_ALERT", false, reason = decision.reason)
                return null
            }
        }
        val bestCandidate = directionMatches.first { it.id == matchedId }

        val finalRef = ref
        val updated = bestCandidate.copy(
            upiPaymentStatus = SettlementPaymentStatus.SUCCESS,
            upiVerificationStatus = SettlementVerificationStatus.AUTOMATIC_VERIFIED,
            referenceNumber = finalRef,
            upiTransactionRef = finalRef,
            upiResponseRaw = rawContent ?: bestCandidate.upiResponseRaw,
            settlementDate = timestamp
        )

        settlementRepository.updateSettlement(updated)

        UpiDiagnostics.logReconciliationResult("Settlement", "BANK_ALERT", true, updated.id, "Matched bank UTR safely")
        UpiDiagnostics.logLedgerSafety(
            settlementId = updated.id,
            affectsLedger = updated.affectsLedger,
            reason = "Auto-reconciled through authoritative bank UTR verification"
        )

        if (updated.affectsLedger && updated.groupId != null && groupActivityRepository != null) {
            try {
                groupActivityRepository.recordActivity(
                    groupId = updated.groupId,
                    activityType = GroupActivityType.SETTLEMENT_RECORDED,
                    actorName = "You",
                    description = "Settlement of ${updated.amountPaise / 100} INR auto-reconciled via bank transaction"
                )
            } catch (_: Exception) {}
        }

        _settlementReconciledEvents.tryEmit(updated)
        return updated
    }
}
