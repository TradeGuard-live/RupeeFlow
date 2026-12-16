package com.naman.rupeeflow.ui.screens.upi

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naman.rupeeflow.data.email.GmailSyncScheduler
import com.naman.rupeeflow.data.repository.CategoryRepository
import com.naman.rupeeflow.data.repository.MerchantPreferenceRepository
import com.naman.rupeeflow.data.repository.TagRepository
import com.naman.rupeeflow.data.repository.TransactionRepository
import com.naman.rupeeflow.domain.model.Category
import com.naman.rupeeflow.domain.model.Tag
import com.naman.rupeeflow.domain.model.Transaction
import com.naman.rupeeflow.domain.model.TransactionSource
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.util.CurrencyUtils
import com.naman.rupeeflow.upi.UpiInitiationResult
import com.naman.rupeeflow.upi.UpiIntentBuilder
import com.naman.rupeeflow.upi.UpiPaymentReconciler
import com.naman.rupeeflow.upi.UpiQrCodeParser
import com.naman.rupeeflow.upi.UpiQrParseOutcome
import com.naman.rupeeflow.upi.UpiValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ✅ Explicit steps for redesigned merchant UPI payment flow
enum class UpiPaymentFlowStep {
    ENTRY,
    PAYMENT_DETAILS
}

data class UpiPaymentUiState(
    val isLoading: Boolean = true,
    val flowStep: UpiPaymentFlowStep = UpiPaymentFlowStep.ENTRY,
    val recipientUpiId: String = "",
    val recipientName: String = "",
    val hasExplicitMerchantName: Boolean = false,
    val amountInput: String = "",
    val originalQrAmountDisplay: String? = null,
    val paymentTitle: String = "",
    val description: String = "",
    val selectedCategory: Category? = null,
    val suggestedCategoryName: String? = null,
    val availableTags: List<Tag> = emptyList(),
    val selectedTagIds: Set<Long> = emptySet(),
    val accountSourceInput: String = "",
    val availableAccounts: List<String> = emptyList(),
    val transactionDateMillis: Long = System.currentTimeMillis(),
    val scannedMerchantCode: String? = null,
    val scannedTransactionRef: String? = null,
    val scannedTransactionIdParam: String? = null,
    val scannedRawQrPayload: String? = null,
    val isDynamicQr: Boolean = false,
    val selectedTargetPackage: String? = null,
    val isScannedFromQr: Boolean = false,
    val isScanningQr: Boolean = false,
    val categories: List<Category> = emptyList(),
    val pendingPayments: List<Transaction> = emptyList(),
    val recentConfirmedPayments: List<Transaction> = emptyList(),
    val upiIdError: String? = null,
    val recipientNameError: String? = null,
    val amountError: String? = null,
    val formError: String? = null,
    val statusBanner: String? = null,
    val activeTransactionId: Long? = null,
    val fallbackPromptTransaction: Transaction? = null,
    val isSubmitting: Boolean = false
)

class UpiPaymentViewModel(
    private val transactionRepository: TransactionRepository,
    private val categoryRepository: CategoryRepository,
    private val upiPaymentReconciler: UpiPaymentReconciler,
    private val tagRepository: TagRepository? = null,
    private val merchantPreferenceRepository: MerchantPreferenceRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(UpiPaymentUiState())
    val uiState: StateFlow<UpiPaymentUiState> = _uiState.asStateFlow()

    init {
        loadData()
        observeReconciledEvents()
    }

    private fun loadData() {
        viewModelScope.launch {
            val tagsFlow = tagRepository?.getAllTags() ?: flowOf(emptyList())
            combine(
                transactionRepository.getUnconfirmedPaymentTransactions(),
                transactionRepository.getAllTransactions(),
                categoryRepository.getAllCategories(),
                tagsFlow
            ) { unconfirmed, allTxns, categories, tags ->
                listOf(unconfirmed, allTxns, categories, tags)
            }.collect { tuple ->
                @Suppress("UNCHECKED_CAST")
                val unconfirmed = tuple[0] as List<Transaction>
                @Suppress("UNCHECKED_CAST")
                val allTxns = tuple[1] as List<Transaction>
                @Suppress("UNCHECKED_CAST")
                val categories = tuple[2] as List<Category>
                @Suppress("UNCHECKED_CAST")
                val tags = tuple[3] as List<Tag>

                val confirmedUpi = allTxns
                    .filter {
                        it.source == TransactionSource.UPI_INITIATED &&
                            it.transactionStatus == TransactionStatus.ACTIVE
                    }
                    .take(5)

                val knownAccounts = allTxns
                    .mapNotNull { it.accountSource?.trim()?.takeIf { acc -> acc.isNotBlank() } }
                    .distinct()
                    .take(6)

                _uiState.update { current ->
                    current.copy(
                        isLoading = false,
                        categories = categories,
                        availableTags = tags,
                        availableAccounts = knownAccounts,
                        selectedCategory = current.selectedCategory
                            ?: categories.firstOrNull { it.isDefault }
                            ?: categories.firstOrNull(),
                        pendingPayments = unconfirmed,
                        recentConfirmedPayments = confirmedUpi
                    )
                }
            }
        }
    }

    private fun observeReconciledEvents() {
        viewModelScope.launch {
            upiPaymentReconciler.reconciledEvents.collect { txn ->
                val refLabel = txn.upiReferenceNumber ?: txn.referenceNumber ?: ""
                val msg = if (txn.bankConfirmationArrived && refLabel.isNotBlank()) {
                    "Payment confirmed via ${txn.reconciliationSource ?: "Bank"} (UTR: $refLabel)"
                } else {
                    "Payment '${txn.title}' confirmed"
                }
                _uiState.update { it.copy(statusBanner = msg) }
            }
        }
    }

    fun startManualEntry() {
        _uiState.update { current ->
            current.copy(
                flowStep = UpiPaymentFlowStep.PAYMENT_DETAILS,
                isScannedFromQr = false,
                hasExplicitMerchantName = false,
                scannedMerchantCode = null,
                scannedTransactionRef = null,
                scannedTransactionIdParam = null,
                scannedRawQrPayload = null,
                isDynamicQr = false,
                originalQrAmountDisplay = null,
                suggestedCategoryName = null,
                transactionDateMillis = System.currentTimeMillis(),
                upiIdError = null,
                recipientNameError = null,
                amountError = null,
                formError = null
            )
        }
    }

    fun backToEntry() {
        _uiState.update {
            it.copy(
                flowStep = UpiPaymentFlowStep.ENTRY,
                formError = null,
                upiIdError = null,
                recipientNameError = null,
                amountError = null
            )
        }
    }

    fun onRecipientUpiChanged(value: String) {
        _uiState.update {
            it.copy(
                recipientUpiId = value,
                upiIdError = null,
                formError = null,
                isScannedFromQr = false,
                scannedMerchantCode = null,
                scannedTransactionRef = null,
                scannedTransactionIdParam = null,
                scannedRawQrPayload = null,
                isDynamicQr = false,
                originalQrAmountDisplay = null
            )
        }
    }

    fun applyScannedQrPayload(rawPayload: String?): Boolean {
        val outcome = UpiQrCodeParser.parseQrWithOutcome(rawPayload)
        if (outcome is UpiQrParseOutcome.Failure) {
            _uiState.update {
                it.copy(
                    isScanningQr = false,
                    formError = outcome.reason
                )
            }
            return false
        }
        val parsed = (outcome as UpiQrParseOutcome.Success).parsed

        val scanNow = System.currentTimeMillis()
        var matchedCatIdForAsyncCheck: Long? = null

        _uiState.update { current ->
            val suggestedCatId = UpiQrCodeParser.suggestCategoryId(parsed, current.categories)
            matchedCatIdForAsyncCheck = suggestedCatId
            val matchedCategory = suggestedCatId?.let { id ->
                current.categories.firstOrNull { it.id == id }
            }
            val updatedAmount = parsed.formattedAmount.orEmpty()
            val updatedDesc = parsed.transactionNote
                ?: parsed.transactionRef?.let { "Ref: $it" }
                ?: ""
            val banner = when {
                !parsed.hasExplicitMerchantName ->
                    "QR scanned (${parsed.recipientUpiId}). Merchant name was not embedded in QR — please enter it below."
                parsed.formattedAmount != null ->
                    "Merchant QR scanned: ${parsed.recipientName} • ₹${parsed.formattedAmount}. Review or edit details before paying."
                else ->
                    "Merchant QR scanned: ${parsed.recipientName}. Enter amount, category & tags below."
            }

            current.copy(
                flowStep = UpiPaymentFlowStep.PAYMENT_DETAILS,
                recipientUpiId = parsed.recipientUpiId,
                recipientName = parsed.recipientName,
                hasExplicitMerchantName = parsed.hasExplicitMerchantName,
                amountInput = updatedAmount,
                originalQrAmountDisplay = parsed.formattedAmount?.let { "₹$it" },
                paymentTitle = "",
                description = updatedDesc,
                selectedCategory = matchedCategory ?: current.selectedCategory,
                suggestedCategoryName = matchedCategory?.name,
                transactionDateMillis = scanNow,
                scannedMerchantCode = parsed.merchantCode,
                scannedTransactionRef = parsed.transactionRef,
                scannedTransactionIdParam = parsed.transactionIdParam,
                scannedRawQrPayload = parsed.rawPayload,
                isDynamicQr = parsed.isDynamicQr,
                isScannedFromQr = true,
                isScanningQr = false,
                upiIdError = null,
                recipientNameError = null,
                amountError = if (parsed.formattedAmount != null) null else current.amountError,
                formError = null,
                statusBanner = banner
            )
        }

        // ✅ If QR MCC/keywords didn't match a category, check learned merchant preferences
        if (matchedCatIdForAsyncCheck == null && merchantPreferenceRepository != null) {
            viewModelScope.launch {
                val prefId = parsed.recipientName.takeIf { it.isNotBlank() }
                    ?.let { merchantPreferenceRepository.getSuggestedCategory(it) }
                    ?: merchantPreferenceRepository.getSuggestedCategory(parsed.recipientUpiId)
                if (prefId != null) {
                    _uiState.update { current ->
                        val cat = current.categories.firstOrNull { it.id == prefId } ?: return@update current
                        current.copy(
                            selectedCategory = cat,
                            suggestedCategoryName = cat.name
                        )
                    }
                }
            }
        }
        return true
    }

    fun decodeQrFromImageUri(context: Context, uri: Uri) {
        _uiState.update { it.copy(isScanningQr = true, formError = null) }
        viewModelScope.launch {
            val raw = withContext(Dispatchers.IO) {
                UpiQrCodeParser.decodeQrFromUri(context, uri)
            }
            if (raw.isNullOrBlank()) {
                _uiState.update {
                    it.copy(
                        isScanningQr = false,
                        formError = "No QR code detected in the selected image."
                    )
                }
            } else {
                applyScannedQrPayload(raw)
            }
        }
    }

    fun setScanningQr(scanning: Boolean) {
        _uiState.update { it.copy(isScanningQr = scanning) }
    }

    fun showScanError(message: String) {
        _uiState.update { it.copy(isScanningQr = false, formError = message) }
    }

    fun onTargetAppSelected(packageName: String?) {
        _uiState.update { it.copy(selectedTargetPackage = packageName) }
    }

    fun onRecipientNameChanged(value: String) {
        _uiState.update { it.copy(recipientName = value, recipientNameError = null, formError = null) }
    }

    fun onAmountChanged(value: String) {
        val filtered = value.filter { it.isDigit() || it == '.' }
        val parts = filtered.split('.')
        if (parts.size <= 2 && (parts.size < 2 || parts[1].length <= 2)) {
            _uiState.update { it.copy(amountInput = filtered, amountError = null, formError = null) }
        }
    }

    fun onTitleChanged(value: String) {
        _uiState.update { it.copy(paymentTitle = value, formError = null) }
    }

    fun onDescriptionChanged(value: String) {
        _uiState.update { it.copy(description = value, formError = null) }
    }

    fun onCategorySelected(category: Category) {
        _uiState.update { it.copy(selectedCategory = category) }
    }

    fun onToggleTag(tagId: Long) {
        _uiState.update { current ->
            val updated = current.selectedTagIds.toMutableSet()
            if (!updated.add(tagId)) {
                updated.remove(tagId)
            }
            current.copy(selectedTagIds = updated)
        }
    }

    fun onClearTags() {
        _uiState.update { it.copy(selectedTagIds = emptySet()) }
    }

    fun onAccountSourceChanged(value: String) {
        _uiState.update { it.copy(accountSourceInput = value) }
    }

    fun onDateSelected(dateMillis: Long) {
        _uiState.update { it.copy(transactionDateMillis = dateMillis) }
    }

    /**
     * ✅ Single source of truth for generating the outgoing UPI URI from current confirmed details
     * (used identically for app launching, copy link, share link, and fallback QR).
     */
    fun buildCurrentOutgoingPaymentUri(): String? {
        val state = _uiState.value
        val cleanUpi = state.recipientUpiId.trim()
        val cleanName = state.recipientName.trim()
        val amountPaise = CurrencyUtils.parseInputToPaiseOrNull(state.amountInput) ?: 0L
        if (!UpiValidator.isValidUpiId(cleanUpi) || cleanName.isBlank() || amountPaise <= 0L) {
            return null
        }
        val note = state.description.trim().ifBlank { state.paymentTitle.trim().ifBlank { cleanName } }
        return UpiIntentBuilder.buildStandardPaymentUri(
            receiverUpiId = cleanUpi,
            receiverName = cleanName,
            amountPaise = amountPaise,
            description = note
        )
    }

    fun clearBanner() {
        _uiState.update { it.copy(statusBanner = null, formError = null) }
    }

    fun validateAndInitiatePayment(
        onReadyToLaunch: (UpiInitiationResult) -> Unit
    ) {
        val state = _uiState.value
        val cleanUpi = state.recipientUpiId.trim()
        val cleanName = state.recipientName.trim()
        val amountPaise = CurrencyUtils.parseInputToPaiseOrNull(state.amountInput) ?: 0L

        var valid = true
        var upiErr: String? = null
        var nameErr: String? = null
        var amtErr: String? = null

        if (!UpiValidator.isValidUpiId(cleanUpi)) {
            upiErr = "Enter a valid UPI ID (e.g. merchant@okicici)"
            valid = false
        }
        if (cleanName.isBlank()) {
            nameErr = "Enter recipient name"
            valid = false
        }
        if (amountPaise <= 0L) {
            amtErr = "Enter a valid amount greater than ₹0"
            valid = false
        }

        if (!valid) {
            _uiState.update {
                it.copy(
                    upiIdError = upiErr,
                    recipientNameError = nameErr,
                    amountError = amtErr
                )
            }
            return
        }

        _uiState.update { it.copy(isSubmitting = true, formError = null) }

        viewModelScope.launch {
            try {
                val result = upiPaymentReconciler.initiatePayment(
                    recipientUpiId = cleanUpi,
                    recipientName = cleanName,
                    amountPaise = amountPaise,
                    title = state.paymentTitle.trim().ifBlank { cleanName },
                    description = state.description.trim(),
                    categoryId = state.selectedCategory?.id ?: 1L,
                    transactionDate = state.transactionDateMillis,
                    merchantCode = state.scannedMerchantCode,
                    targetPackage = state.selectedTargetPackage,
                    tagIds = state.selectedTagIds.toList(),
                    accountSource = state.accountSourceInput.trim().ifBlank { null },
                    scannedMerchantRef = state.scannedTransactionRef
                )
                _uiState.update {
                    it.copy(
                        isSubmitting = false,
                        flowStep = UpiPaymentFlowStep.ENTRY,
                        activeTransactionId = result.transactionId,
                        recipientUpiId = "",
                        recipientName = "",
                        hasExplicitMerchantName = false,
                        amountInput = "",
                        originalQrAmountDisplay = null,
                        paymentTitle = "",
                        description = "",
                        suggestedCategoryName = null,
                        selectedTagIds = emptySet(),
                        accountSourceInput = "",
                        scannedMerchantCode = null,
                        scannedTransactionRef = null,
                        scannedTransactionIdParam = null,
                        scannedRawQrPayload = null,
                        isDynamicQr = false,
                        isScannedFromQr = false,
                        statusBanner = "Payment initiated for $cleanName. Complete authorization in your UPI app; RupeeFlow will confirm when bank SMS or email arrives."
                    )
                }
                onReadyToLaunch(result)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSubmitting = false,
                        formError = e.message ?: "Unable to initiate UPI payment"
                    )
                }
            }
        }
    }

    fun handleUpiActivityResult(resultCode: Int, data: Intent?) {
        val txnId = _uiState.value.activeTransactionId ?: return
        viewModelScope.launch {
            try {
                val updated = upiPaymentReconciler.handleUpiActivityResult(txnId, resultCode, data)
                val banner = when (updated.transactionStatus) {
                    TransactionStatus.ACTIVE -> "Payment successful — bank confirmation matched!"
                    TransactionStatus.FAILED -> "Payment failed (${updated.upiFailureReason ?: "UPI app rejected request"}). Use Share QR, Save QR, or Copy UPI ID below to pay safely."
                    TransactionStatus.CANCELLED -> updated.upiFailureReason ?: "Payment cancelled."
                    else -> "Verification pending — waiting for bank SMS, notification, or email confirmation."
                }
                _uiState.update {
                    it.copy(
                        statusBanner = banner,
                        activeTransactionId = null,
                        fallbackPromptTransaction = if (updated.transactionStatus == TransactionStatus.FAILED) {
                            updated
                        } else {
                            null
                        }
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(formError = e.message ?: "Error processing UPI return", activeTransactionId = null)
                }
            }
        }
    }

    fun handleUpiAppUnavailable(transactionId: Long) {
        viewModelScope.launch {
            try {
                upiPaymentReconciler.markUpiAppUnavailable(transactionId)
                _uiState.update {
                    it.copy(
                        formError = "No UPI application installed on this device. Payment marked Failed and kept out of expenses.",
                        activeTransactionId = null
                    )
                }
            } catch (_: Exception) {}
        }
    }

    fun dismissFallbackPrompt() {
        _uiState.update { it.copy(fallbackPromptTransaction = null) }
    }

    fun prepareTransactionForExternalFallback(transactionId: Long) {
        viewModelScope.launch {
            val existing = transactionRepository.getTransactionById(transactionId) ?: return@launch
            if (existing.transactionStatus == TransactionStatus.FAILED ||
                existing.transactionStatus == TransactionStatus.CANCELLED
            ) {
                transactionRepository.saveTransaction(
                    existing.copy(
                        transactionStatus = TransactionStatus.PENDING,
                        upiFailureReason = null,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun retryLaunchExistingPayment(
        txn: Transaction,
        onReadyToLaunch: (Long, Intent) -> Unit
    ) {
        val upiId = txn.upiId?.trim()
        if (upiId.isNullOrBlank() || !UpiValidator.isValidUpiId(upiId)) {
            _uiState.update { it.copy(formError = "Missing valid UPI ID for this transaction") }
            return
        }
        viewModelScope.launch {
            val resetTxn = txn.copy(
                transactionStatus = TransactionStatus.PENDING,
                upiFailureReason = null,
                updatedAt = System.currentTimeMillis()
            )
            transactionRepository.saveTransaction(resetTxn)
            val chooser = UpiIntentBuilder.buildPaymentChooserIntent(
                receiverUpiId = upiId,
                receiverName = txn.merchantName ?: txn.title,
                amountPaise = txn.amountPaise,
                description = txn.description.ifBlank { txn.title },
                transactionRef = txn.internalTransactionId ?: txn.referenceNumber,
                targetPackage = _uiState.value.selectedTargetPackage
            )
            _uiState.update { it.copy(activeTransactionId = txn.id) }
            onReadyToLaunch(txn.id, chooser)
        }
    }

    fun retryReconciliation(transactionId: Long, context: Context? = null) {
        viewModelScope.launch {
            if (context != null && GmailSyncScheduler.isConnected(context)) {
                GmailSyncScheduler.triggerImmediateSync(context)
            }
            val matched = upiPaymentReconciler.retryReconciliation(transactionId)
            _uiState.update {
                it.copy(
                    statusBanner = if (matched != null) {
                        "Matched bank confirmation! Payment confirmed."
                    } else {
                        "No matching bank SMS or email found yet. Sync checked."
                    }
                )
            }
        }
    }

    fun confirmManually(transactionId: Long, manualUtr: String?) {
        viewModelScope.launch {
            try {
                upiPaymentReconciler.confirmManually(transactionId, manualUtr)
                _uiState.update { it.copy(statusBanner = "Payment manually confirmed without creating duplicates.") }
            } catch (e: Exception) {
                _uiState.update { it.copy(formError = e.message ?: "Could not confirm payment") }
            }
        }
    }

    fun cancelPendingPayment(transactionId: Long) {
        viewModelScope.launch {
            try {
                upiPaymentReconciler.cancelPayment(transactionId)
                _uiState.update { it.copy(statusBanner = "Pending UPI payment cancelled.") }
            } catch (_: Exception) {}
        }
    }

    fun deleteUnconfirmedPayment(transactionId: Long) {
        viewModelScope.launch {
            try {
                upiPaymentReconciler.deleteUnconfirmedPayment(transactionId)
                _uiState.update { it.copy(statusBanner = "Unconfirmed payment deleted.") }
            } catch (_: Exception) {}
        }
    }
}
