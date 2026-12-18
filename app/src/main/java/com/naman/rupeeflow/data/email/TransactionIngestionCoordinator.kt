package com.naman.rupeeflow.data.email

import androidx.room.withTransaction
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.dao.PendingTransactionDao
import com.naman.rupeeflow.data.local.dao.TransactionDao
import com.naman.rupeeflow.data.local.entity.PendingTransactionEntity
import com.naman.rupeeflow.data.local.entity.TransactionEntity
import com.naman.rupeeflow.data.local.entity.TransactionIngestionKeyEntity
import com.naman.rupeeflow.domain.matching.MerchantNormalizer
import com.naman.rupeeflow.domain.model.PendingStatus
import com.naman.rupeeflow.domain.model.TransactionType
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.upi.UpiPaymentReconciler
import com.naman.rupeeflow.upi.UpiSettlementManager
import java.util.Locale

sealed class IngestionOutcome {
    data class DuplicateSkipped(val reason: String) : IngestionOutcome()
    data class EnrichedExistingPending(val pendingId: Long) : IngestionOutcome()
    data class ReconciledUpiPayment(val transactionId: Long, val pendingId: Long) : IngestionOutcome()
    data class ReconciledSettlement(val settlementId: Long, val pendingId: Long) : IngestionOutcome()
    data class InsertedPending(val pendingId: Long, val status: PendingStatus) : IngestionOutcome()
}

/**
 * Atomic unified ingestion gate for SMS, app notifications, Gmail notifications, and Gmail API sync.
 * Unique reference/message-ID claims, non-destructive cross-source enrichment, UPI/settlement reconciliation,
 * contextual deduplication, and pending-row persistence commit atomically inside a single Room transaction.
 */
class TransactionIngestionCoordinator(private val database: RupeeFlowDatabase) {

    /**
     * Backward-compatible entry point returning the inserted pending ID or null if duplicate/enriched.
     */
    suspend fun insertIfNew(
        pending: PendingTransactionEntity,
        externalMessageId: String? = null
    ): Long? {
        return when (val outcome = ingestDetectedTransaction(pending, externalMessageId)) {
            is IngestionOutcome.InsertedPending -> outcome.pendingId
            else -> null
        }
    }

    /**
     * Unified atomic ingestion + enrichment + reconciliation across SMS, Notification,
     * Gmail Notification, and Gmail API synchronization.
     */
    suspend fun ingestDetectedTransaction(
        pending: PendingTransactionEntity,
        externalMessageId: String? = null,
        upiSettlementManager: UpiSettlementManager? = null,
        upiPaymentReconciler: UpiPaymentReconciler? = null,
        allowAutomaticReconciliation: Boolean = true
    ): IngestionOutcome = database.withTransaction {
        val ingestionKeyDao = database.transactionIngestionKeyDao()
        val pendingDao = database.pendingTransactionDao()
        val transactionDao = database.transactionDao()

        suspend fun recordResolved(existingPendingId: Long?): Long {
            if (existingPendingId == null) return pendingDao.insert(pending.copy(status = PendingStatus.RESOLVED))
            // Reuse the preview's audit identity; never leave a second approvable pending row.
            val existing = requireNotNull(pendingDao.getById(existingPendingId))
            val enriched = mergePendingEnrichment(existing, pending,
                normalizeReference(pending.upiReferenceNumber ?: pending.referenceNumber)) ?: existing
            pendingDao.update(enriched.copy(status = PendingStatus.RESOLVED,
                rawContent = pending.rawContent, source = pending.source))
            return existingPendingId
        }

        suspend fun reconcile(existingPendingId: Long? = null): IngestionOutcome? {
            // Reconcile against locally created PENDING UPI-initiated transactions BEFORE creating new pending entries
            if (allowAutomaticReconciliation && pending.status != PendingStatus.UNKNOWN && upiPaymentReconciler != null) {
                val reconciledTxn = upiPaymentReconciler.reconcileIncomingBankTransaction(
                        amountPaise = pending.detectedAmountPaise,
                        type = pending.detectedType,
                        referenceNumber = pending.referenceNumber,
                        upiReferenceNumber = pending.upiReferenceNumber,
                        merchantOrPayee = pending.detectedMerchant,
                        senderUpiId = pending.upiId,
                        accountLast4 = pending.detectedAccount,
                        timestamp = pending.timestamp,
                        rawContent = pending.rawContent,
                        source = pending.source
                    )
                if (reconciledTxn != null) {
                    val auditId = recordResolved(existingPendingId)
                    return IngestionOutcome.ReconciledUpiPayment(reconciledTxn.id, auditId)
                }
            }

            // Reconcile against Split Pro pending QR / direct UPI settlements
            if (allowAutomaticReconciliation && pending.status != PendingStatus.UNKNOWN && upiSettlementManager != null) {
                val reconciledSettlement = upiSettlementManager.reconcileIncomingTransaction(
                        amountPaise = pending.detectedAmountPaise,
                        type = pending.detectedType,
                        referenceNumber = pending.referenceNumber,
                        upiReferenceNumber = pending.upiReferenceNumber,
                        merchantOrPayee = pending.detectedMerchant,
                        senderUpiId = pending.upiId,
                        timestamp = pending.timestamp,
                        rawContent = pending.rawContent
                    )
                if (reconciledSettlement != null) {
                    // Also mark any matching PaymentRequestEntity settled on independent bank UTR confirmation
                    reconcilePaymentRequestIfPresent(database, reconciledSettlement.id, rawRef = pending.upiReferenceNumber ?: pending.referenceNumber, pending = pending)
                    val auditId = recordResolved(existingPendingId)
                    return IngestionOutcome.ReconciledSettlement(reconciledSettlement.id, auditId)
                }
            }

            return null
        }

        suspend fun reconcileOpenPreview(rawRef: String?, normalizedRef: String): IngestionOutcome? {
            if (!allowAutomaticReconciliation || pending.status == PendingStatus.UNKNOWN) return null
            val window = 24L * 60 * 60 * 1000
            val matches = pendingDao.findSimilarRecent(pending.detectedAmountPaise,
                pending.timestamp - window, pending.timestamp + window).filter {
                samePosting(it, pending) && normalizeReference(it.upiReferenceNumber ?: it.referenceNumber) == normalizedRef
            }
            // Ambiguous or terminal detections must retain their prior decision.
            val existing = matches.singleOrNull()?.takeIf {
                it.status == PendingStatus.PENDING || it.status == PendingStatus.UNKNOWN
            } ?: return null
            val active = transactionDao.findSimilarRecent(pending.detectedAmountPaise,
                pending.timestamp - window, pending.timestamp + window).any {
                it.transactionStatus == TransactionStatus.ACTIVE && samePosting(it, pending) &&
                    normalizeReference(it.upiReferenceNumber ?: it.referenceNumber) == normalizedRef
            }
            val directActive = rawRef?.let { transactionDao.findByUpiReferenceNumber(it)
                ?: transactionDao.findByReferenceNumber(it) }
            if (active || directActive?.let { it.transactionStatus == TransactionStatus.ACTIVE && samePosting(it, pending) } == true) return null
            return reconcile(existing.id)
        }

        if (!externalMessageId.isNullOrBlank()) {
            val messageClaim = ingestionKeyDao.claim(
                TransactionIngestionKeyEntity("GMAIL:${externalMessageId.trim()}")
            )
            if (messageClaim == -1L) {
                return@withTransaction IngestionOutcome.DuplicateSkipped("GMAIL_MESSAGE_ID")
            }
        }

        val rawRef = pending.upiReferenceNumber ?: pending.referenceNumber
        val normalizedRef = normalizeReference(rawRef)

        if (normalizedRef != null) {
            val referenceClaim = ingestionKeyDao.claim(
                TransactionIngestionKeyEntity("REF:${postingDirection(pending.detectedType)}:${pending.detectedAmountPaise}:$normalizedRef")
            )
            if (referenceClaim == -1L) {
                reconcileOpenPreview(rawRef, normalizedRef)?.let { return@withTransaction it }
                // ✅ Reference already arrived from another source (e.g. SMS before Email).
                // Attempt non-destructive enrichment of incomplete merchant/title/UPI fields before skipping.
                val enrichedPendingId = enrichExistingPendingByRef(pendingDao, rawRef, normalizedRef, pending)
                if (enrichedPendingId != null) {
                    return@withTransaction IngestionOutcome.EnrichedExistingPending(enrichedPendingId)
                }
                enrichExistingActiveTransactionByRef(transactionDao, rawRef, normalizedRef, pending)
                return@withTransaction IngestionOutcome.DuplicateSkipped("REFERENCE:$normalizedRef")
            }

            // Legacy check against pending & confirmed rows stored before ingestion keys table
            val legacyPending = (pendingDao.findByUpiReference(rawRef!!)
                ?: pendingDao.findByReference(rawRef))?.takeIf { samePosting(it, pending) }
            if (legacyPending != null) {
                reconcileOpenPreview(rawRef, normalizedRef)?.let { return@withTransaction it }
                val enriched = mergePendingEnrichment(legacyPending, pending, normalizedRef)
                if (enriched != null) {
                    pendingDao.update(enriched)
                    return@withTransaction IngestionOutcome.EnrichedExistingPending(legacyPending.id)
                }
                return@withTransaction IngestionOutcome.DuplicateSkipped("LEGACY_PENDING_REF")
            }
            val legacyActiveTxn = (transactionDao.findByUpiReferenceNumber(rawRef)
                ?: transactionDao.findByReferenceNumber(rawRef))
                ?.takeIf { it.transactionStatus == TransactionStatus.ACTIVE && samePosting(it, pending) }
            if (legacyActiveTxn != null) {
                mergeActiveTransactionEnrichment(transactionDao, legacyActiveTxn, pending)
                return@withTransaction IngestionOutcome.DuplicateSkipped("LEGACY_TXN_REF")
            }
        }

        reconcile()?.let { return@withTransaction it }

        // Check open shareable payment requests independently (if not attached to a settlement)
        if (allowAutomaticReconciliation && pending.status != PendingStatus.UNKNOWN && pending.detectedType == com.naman.rupeeflow.domain.model.TransactionType.INCOME && normalizedRef != null) {
            reconcileOpenPaymentRequestByEvidence(database, normalizedRef, pending)
            // Request tracking is metadata. A standalone request must not consume the
            // incoming income posting; leave it available for normal ledger approval.
        }

        // ✅ If incoming record brings a reference number and an earlier preview (e.g. notification or terse SMS)
        // had NO reference number, enrich the existing pending row non-destructively.
        if (normalizedRef != null) {
            val enrichWindow = 15 * 60 * 1000L
            val candidates = pendingDao.findSimilarRecent(
                amountPaise = pending.detectedAmountPaise,
                startMillis = pending.timestamp - enrichWindow,
                endMillis = pending.timestamp + enrichWindow
            )
            val missingRefMatch = candidates.filter { existing ->
                val existingRef = normalizeReference(existing.upiReferenceNumber ?: existing.referenceNumber)
                existingRef == null &&
                    samePosting(existing, pending) &&
                    isSameMerchantOrBankAccount(existing, pending)
            }.singleOrNull()
            if (missingRefMatch != null) {
                val merged = mergePendingEnrichment(missingRefMatch, pending, normalizedRef)
                    ?: missingRefMatch.copy(
                        referenceNumber = pending.referenceNumber ?: normalizedRef,
                        upiReferenceNumber = pending.upiReferenceNumber ?: pending.referenceNumber ?: normalizedRef,
                        source = pending.source
                    )
                pendingDao.update(merged)
                return@withTransaction IngestionOutcome.EnrichedExistingPending(missingRefMatch.id)
            }
        }

        // Contextual deduplication within 2-minute window inside the atomic DB transaction
        val window = 2 * 60 * 1000L
        val recentPending = pendingDao.findSimilarRecent(
            amountPaise = pending.detectedAmountPaise,
            startMillis = pending.timestamp - window,
            endMillis = pending.timestamp + window
        )

        for (existing in recentPending) {
            if (!samePosting(existing, pending)) continue
            val existingRef = normalizeReference(existing.upiReferenceNumber ?: existing.referenceNumber)
            if (normalizedRef != null && existingRef != null && normalizedRef != existingRef) {
                continue
            }

            if (existing.rawContent.trim().equals(pending.rawContent.trim(), ignoreCase = true)) {
                return@withTransaction IngestionOutcome.DuplicateSkipped("RAW_CONTENT_MATCH")
            }

            if (!pending.detectedMerchant.isNullOrBlank() &&
                !existing.detectedMerchant.isNullOrBlank() &&
                !merchantsMatch(pending.detectedMerchant, existing.detectedMerchant)
            ) {
                continue
            }

            // Missing-UTR safety: never merge two entries of different direction (e.g. debit vs refund/credit)
            if (existing.detectedType != pending.detectedType) {
                continue
            }

            val timeDiff = kotlin.math.abs(existing.timestamp - pending.timestamp)
            if (timeDiff < 5_000L) {
                if (!pending.detectedMerchant.isNullOrBlank() &&
                    merchantsMatch(pending.detectedMerchant, existing.detectedMerchant)
                ) {
                    val enriched = mergePendingEnrichment(existing, pending, normalizedRef)
                    if (enriched != null) {
                        pendingDao.update(enriched)
                        return@withTransaction IngestionOutcome.EnrichedExistingPending(existing.id)
                    }
                    return@withTransaction IngestionOutcome.DuplicateSkipped("CONTEXTUAL_5S_MERCHANT")
                }
                val accountsMatch = !pending.detectedAccount.isNullOrBlank() &&
                    pending.detectedAccount == existing.detectedAccount
                val banksMatch = !pending.detectedBank.isNullOrBlank() &&
                    pending.detectedBank.equals(existing.detectedBank, ignoreCase = true)
                if (accountsMatch && banksMatch) {
                    val enriched = mergePendingEnrichment(existing, pending, normalizedRef)
                    if (enriched != null) {
                        pendingDao.update(enriched)
                        return@withTransaction IngestionOutcome.EnrichedExistingPending(existing.id)
                    }
                    return@withTransaction IngestionOutcome.DuplicateSkipped("CONTEXTUAL_5S_ACCOUNT")
                }
            }

            // Cross-source deduplication (e.g. SMS + Email without reference numbers) within 2 minutes
            // strictly requires matching merchant OR bank+account so unrelated purchases are never merged.
            if (existing.source != pending.source &&
                (normalizedRef == null || existingRef == null) &&
                isSameMerchantOrBankAccount(existing, pending)
            ) {
                val enriched = mergePendingEnrichment(existing, pending, normalizedRef)
                if (enriched != null) {
                    pendingDao.update(enriched)
                    return@withTransaction IngestionOutcome.EnrichedExistingPending(existing.id)
                }
                return@withTransaction IngestionOutcome.DuplicateSkipped("CROSS_SOURCE_CONTEXTUAL")
            }
        }

        val recentTxns = transactionDao.findSimilarRecent(
            amountPaise = pending.detectedAmountPaise,
            startMillis = pending.timestamp - window,
            endMillis = pending.timestamp + window
        )
        for (txn in recentTxns) {
            if (txn.transactionStatus != TransactionStatus.ACTIVE || !samePosting(txn, pending)) continue
            val txnRef = normalizeReference(txn.upiReferenceNumber ?: txn.referenceNumber)
            if (normalizedRef != null && txnRef != null && normalizedRef != txnRef) {
                continue
            }
            if (!pending.detectedMerchant.isNullOrBlank() &&
                !txn.merchantName.isNullOrBlank() &&
                !merchantsMatch(pending.detectedMerchant, txn.merchantName)
            ) {
                continue
            }
            if (kotlin.math.abs(txn.transactionDate - pending.timestamp) < 5_000L) {
                if (!pending.detectedMerchant.isNullOrBlank() &&
                    merchantsMatch(pending.detectedMerchant, txn.merchantName)
                ) {
                    mergeActiveTransactionEnrichment(transactionDao, txn, pending)
                    return@withTransaction IngestionOutcome.DuplicateSkipped("ACTIVE_TXN_5S_MERCHANT")
                }
                if (!pending.detectedAccount.isNullOrBlank() &&
                    txn.accountSource?.endsWith(pending.detectedAccount) == true
                ) {
                    mergeActiveTransactionEnrichment(transactionDao, txn, pending)
                    return@withTransaction IngestionOutcome.DuplicateSkipped("ACTIVE_TXN_5S_ACCOUNT")
                }
            }
        }

        val id = pendingDao.insert(pending)
        IngestionOutcome.InsertedPending(id, pending.status)
    }

    private suspend fun enrichExistingPendingByRef(
        pendingDao: PendingTransactionDao,
        rawRef: String?,
        normalizedRef: String,
        incoming: PendingTransactionEntity
    ): Long? {
        val candidates = pendingDao.findSimilarRecent(
            amountPaise = incoming.detectedAmountPaise,
            startMillis = incoming.timestamp - (24L * 60 * 60 * 1000L),
            endMillis = incoming.timestamp + (24L * 60 * 60 * 1000L)
        )
        val match = (rawRef?.let { pendingDao.findByUpiReference(it) ?: pendingDao.findByReference(it) })
            ?.takeIf { samePosting(it, incoming) }
            ?: candidates.firstOrNull { candidate ->
                val candRef = normalizeReference(candidate.upiReferenceNumber ?: candidate.referenceNumber)
                candRef == normalizedRef && samePosting(candidate, incoming)
            }
            ?: return null

        val merged = mergePendingEnrichment(match, incoming, normalizedRef) ?: return null
        pendingDao.update(merged)
        return match.id
    }

    private suspend fun enrichExistingActiveTransactionByRef(
        transactionDao: TransactionDao,
        rawRef: String?,
        normalizedRef: String,
        incoming: PendingTransactionEntity
    ) {
        val match = (rawRef?.let {
            transactionDao.findByUpiReferenceNumber(it) ?: transactionDao.findByReferenceNumber(it)
        })?.takeIf { it.transactionStatus == TransactionStatus.ACTIVE && samePosting(it, incoming) }
            ?: transactionDao.findSimilarRecent(
                amountPaise = incoming.detectedAmountPaise,
                startMillis = incoming.timestamp - (24L * 60 * 60 * 1000L),
                endMillis = incoming.timestamp + (24L * 60 * 60 * 1000L)
            ).firstOrNull {
                it.transactionStatus == TransactionStatus.ACTIVE &&
                    normalizeReference(it.upiReferenceNumber ?: it.referenceNumber) == normalizedRef && samePosting(it, incoming)
            }
            ?: return

        mergeActiveTransactionEnrichment(transactionDao, match, incoming)
    }

    /**
     * ✅ Non-destructively enriches an existing pending transaction with missing/higher-quality
     * merchant, title, UPI ID, phone, account, or reference while preserving original date/amount/direction.
     */
    private fun mergePendingEnrichment(
        existing: PendingTransactionEntity,
        incoming: PendingTransactionEntity,
        normalizedRef: String?
    ): PendingTransactionEntity? {
        val incomingMerchant = incoming.detectedMerchant?.takeIf { !isLowQualityMerchant(it) }
        val shouldReplaceMerchant = isLowQualityMerchant(existing.detectedMerchant) && incomingMerchant != null

        val effectiveExistingTitle = existing.detectedTitle?.takeIf { !isLowQualityTitle(it) }
            ?: existing.detectedMerchant?.takeIf { !isLowQualityMerchant(it) }
        val incomingTitle = incoming.detectedTitle?.takeIf { !isLowQualityTitle(it) }
            ?: incomingMerchant
        val shouldReplaceTitle = isLowQualityTitle(effectiveExistingTitle) && incomingTitle != null

        val existingRef = normalizeReference(existing.upiReferenceNumber ?: existing.referenceNumber)
        val incomingRefRaw = incoming.upiReferenceNumber ?: incoming.referenceNumber ?: normalizedRef
        val shouldAddRef = existingRef == null && !incomingRefRaw.isNullOrBlank()

        val shouldAddUpiId = existing.upiId.isNullOrBlank() && !incoming.upiId.isNullOrBlank()
        val shouldAddPhone = existing.phoneNumber.isNullOrBlank() && !incoming.phoneNumber.isNullOrBlank()
        val shouldAddAccount = existing.detectedAccount.isNullOrBlank() && !incoming.detectedAccount.isNullOrBlank()
        val shouldUpgradeSource = existingRef == null && incomingRefRaw != null

        if (!shouldReplaceMerchant && !shouldReplaceTitle && !shouldAddRef &&
            !shouldAddUpiId && !shouldAddPhone && !shouldAddAccount
        ) {
            return null
        }

        val finalMerchant = if (shouldReplaceMerchant) incomingMerchant else existing.detectedMerchant
        val finalNorm = if (shouldReplaceMerchant) {
            MerchantNormalizer.normalize(incomingMerchant!!).takeIf(String::isNotBlank)
        } else {
            existing.merchantNormalized
        }

        return existing.copy(
            detectedMerchant = finalMerchant,
            rawMerchant = if (shouldReplaceMerchant) incoming.rawMerchant ?: incomingMerchant else existing.rawMerchant,
            merchantNormalized = finalNorm,
            detectedTitle = if (shouldReplaceTitle) incomingTitle else (existing.detectedTitle ?: finalMerchant),
            upiId = if (shouldAddUpiId) incoming.upiId else existing.upiId,
            phoneNumber = if (shouldAddPhone) incoming.phoneNumber else existing.phoneNumber,
            detectedAccount = if (shouldAddAccount) incoming.detectedAccount else existing.detectedAccount,
            referenceNumber = if (shouldAddRef) (incoming.referenceNumber ?: incomingRefRaw) else existing.referenceNumber,
            upiReferenceNumber = if (shouldAddRef) incomingRefRaw else existing.upiReferenceNumber,
            source = if (shouldUpgradeSource) incoming.source else existing.source,
            rawContent = if (incoming.rawContent.length > existing.rawContent.length) incoming.rawContent else existing.rawContent
        )
    }

    /**
     * ✅ Enriches already-confirmed active transactions when email provides missing merchant/title/UPI details,
     * preserving original date, amount, direction, and account.
     */
    private suspend fun mergeActiveTransactionEnrichment(
        transactionDao: TransactionDao,
        existing: TransactionEntity,
        incoming: PendingTransactionEntity
    ) {
        val incomingMerchant = incoming.detectedMerchant?.takeIf { !isLowQualityMerchant(it) }
        val shouldReplaceMerchant = isLowQualityMerchant(existing.merchantName) && incomingMerchant != null

        val incomingTitle = incoming.detectedTitle?.takeIf { !isLowQualityTitle(it) } ?: incomingMerchant
        val shouldReplaceTitle = isLowQualityTitle(existing.title) && incomingTitle != null

        val shouldAddUpiId = existing.upiId.isNullOrBlank() && !incoming.upiId.isNullOrBlank()
        val shouldAddPhone = existing.phoneNumber.isNullOrBlank() && !incoming.phoneNumber.isNullOrBlank()

        if (!shouldReplaceMerchant && !shouldReplaceTitle && !shouldAddUpiId && !shouldAddPhone) return

        transactionDao.updateTransactionEntity(
            existing.copy(
                merchantName = if (shouldReplaceMerchant) incomingMerchant else existing.merchantName,
                rawMerchant = if (shouldReplaceMerchant) incoming.rawMerchant ?: incomingMerchant else existing.rawMerchant,
                merchantNormalized = if (shouldReplaceMerchant) {
                    MerchantNormalizer.normalize(incomingMerchant!!).takeIf(String::isNotBlank)
                } else {
                    existing.merchantNormalized
                },
                title = if (shouldReplaceTitle) incomingTitle!! else existing.title,
                upiId = if (shouldAddUpiId) incoming.upiId else existing.upiId,
                phoneNumber = if (shouldAddPhone) incoming.phoneNumber else existing.phoneNumber,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    private fun isLowQualityMerchant(value: String?): Boolean {
        val clean = value?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (clean.isBlank()) return true
        return clean in LOW_QUALITY_LABELS || clean.contains('@') || Regex("^[xX*\\d\\-]+$").matches(clean)
    }

    private fun isLowQualityTitle(value: String?): Boolean {
        val clean = value?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (clean.isBlank()) return true
        return clean in LOW_QUALITY_LABELS
    }

    private fun merchantsMatch(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        if (a.trim().equals(b.trim(), ignoreCase = true)) return true
        val normA = MerchantNormalizer.normalize(a)
        val normB = MerchantNormalizer.normalize(b)
        if (normA.isNotBlank() && normA == normB) return true
        return MerchantNormalizer.isSameMerchant(a, b)
    }

    private fun isSameMerchantOrBankAccount(
        a: PendingTransactionEntity,
        b: PendingTransactionEntity
    ): Boolean {
        if (merchantsMatch(a.detectedMerchant, b.detectedMerchant)) return true
        val accountsMatch = !a.detectedAccount.isNullOrBlank() && a.detectedAccount == b.detectedAccount
        val banksMatch = !a.detectedBank.isNullOrBlank() &&
            a.detectedBank.equals(b.detectedBank, ignoreCase = true)
        return accountsMatch && banksMatch
    }

    private suspend fun reconcilePaymentRequestIfPresent(
        database: RupeeFlowDatabase,
        settlementId: Long,
        rawRef: String?,
        pending: PendingTransactionEntity
    ) {
        val dao = database.paymentRequestDao()
        val openRequests = dao.getOpenRequestsList()
        val target = openRequests.firstOrNull { it.settlementId == settlementId } ?: return
        dao.updateStatus(
            requestId = target.requestId,
            status = com.naman.rupeeflow.domain.model.SettlementPaymentStatus.SUCCESS,
            verificationStatus = com.naman.rupeeflow.domain.model.SettlementVerificationStatus.AUTOMATIC_VERIFIED,
            matchedUtr = rawRef,
            updatedAt = System.currentTimeMillis()
        )
    }

    private suspend fun reconcileOpenPaymentRequestByEvidence(
        database: RupeeFlowDatabase,
        normalizedRef: String,
        pending: PendingTransactionEntity
    ): com.naman.rupeeflow.data.local.entity.PaymentRequestEntity? {
        val dao = database.paymentRequestDao()
        val openRequests = dao.getOpenRequestsList().filter {
            it.settlementId == null && pending.timestamp in it.createdAt..it.expiresAt
        }
        if (openRequests.isEmpty()) return null

        val candidates = openRequests.map { req ->
            val friend = req.friendId?.let { database.friendDao().getFriendById(it) }
            com.naman.rupeeflow.domain.matching.MatchCandidate(
                id = req.requestId,
                amountPaise = req.amountPaise,
                timestampMillis = req.createdAt,
                knownRefsNormalized = setOfNotNull(normalizeReference(req.matchedUtr)),
                hasOnlyLocalPlaceholderRef = req.matchedUtr.isNullOrBlank(),
                expectedVpa = friend?.upiId,
                expectedCounterpartyName = friend?.upiVerifiedName ?: friend?.name
            )
        }
        val decision = com.naman.rupeeflow.domain.matching.TransactionMatchingEngine.evaluate(
            amountPaise = pending.detectedAmountPaise,
            incomingRefsNormalized = setOf(normalizedRef),
            merchantOrPayee = pending.detectedMerchant,
            senderUpiId = pending.upiId,
            rawContent = pending.rawContent,
            timestampMillis = pending.timestamp,
            candidates = candidates
        )
        val matchedId = when (decision) {
            is com.naman.rupeeflow.domain.matching.BankMatchDecision.ExactUtrMatch -> decision.candidateId
            is com.naman.rupeeflow.domain.matching.BankMatchDecision.CorroboratedMatch -> decision.candidateId
            else -> return null
        }
        val matchedReq = openRequests.firstOrNull { it.requestId == matchedId } ?: return null
        dao.updateStatus(
            requestId = matchedReq.requestId,
            status = com.naman.rupeeflow.domain.model.SettlementPaymentStatus.SUCCESS,
            verificationStatus = com.naman.rupeeflow.domain.model.SettlementVerificationStatus.AUTOMATIC_VERIFIED,
            matchedUtr = pending.upiReferenceNumber ?: pending.referenceNumber ?: normalizedRef,
            updatedAt = System.currentTimeMillis()
        )
        return matchedReq
    }

    private fun samePosting(existing: PendingTransactionEntity, incoming: PendingTransactionEntity): Boolean =
        existing.detectedAmountPaise == incoming.detectedAmountPaise &&
            postingDirection(existing.detectedType) == postingDirection(incoming.detectedType)

    private fun samePosting(existing: TransactionEntity, incoming: PendingTransactionEntity): Boolean =
        existing.amountPaise == incoming.detectedAmountPaise &&
            postingDirection(existing.transactionType) == postingDirection(incoming.detectedType)

    companion object {
        private fun postingDirection(type: TransactionType): String = when (type) {
            TransactionType.INCOME, TransactionType.REFUND, TransactionType.UPI_LITE_REFUND,
            TransactionType.UPI_LITE_REVERSAL -> "CREDIT"
            TransactionType.EXPENSE, TransactionType.UPI_LITE_PAYMENT -> "DEBIT"
            else -> type.name
        }
        private val LOW_QUALITY_LABELS = setOf(
            "unknown", "na", "none", "null", "expense", "income", "bank",
            "hdfc", "hdfc bank", "upi transaction", "bank transaction",
            "payment successful", "debit alert", "credit alert", "upi payment", "transaction"
        )

        fun normalizeReference(value: String?): String? = value
            ?.uppercase(Locale.ROOT)
            ?.filter(Char::isLetterOrDigit)
            ?.takeIf { it.length >= 6 }
    }
}
