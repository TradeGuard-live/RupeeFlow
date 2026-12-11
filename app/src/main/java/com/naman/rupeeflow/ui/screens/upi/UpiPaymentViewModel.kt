package com.naman.rupeeflow.ui.screens.upi

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naman.rupeeflow.data.email.GmailSyncScheduler
import com.naman.rupeeflow.data.repository.CategoryRepository
import com.naman.rupeeflow.data.repository.TransactionRepository
import com.naman.rupeeflow.domain.model.Category
import com.naman.rupeeflow.domain.model.Transaction
import com.naman.rupeeflow.domain.model.TransactionSource
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.util.CurrencyUtils
import com.naman.rupeeflow.upi.UpiInitiationResult
import com.naman.rupeeflow.upi.UpiIntentBuilder
import com.naman.rupeeflow.upi.UpiPaymentReconciler
import com.naman.rupeeflow.upi.UpiQrCodeParser
import com.naman.rupeeflow.upi.UpiValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UpiPaymentUiState(
    val isLoading: Boolean = true,
    val recipientUpiId: String = "",
    val recipientName: String = "",
    val amountInput: String = "",
    val paymentTitle: String = "",
    val description: String = "",
    val selectedCategory: Category? = null,
    val transactionDateMillis: Long = System.currentTimeMillis(),
    val scannedMerchantCode: String? = null,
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
    private val upiPaymentReconciler: UpiPaymentReconciler
) : ViewModel() {

    private val _uiState = MutableStateFlow(UpiPaymentUiState())
    val uiState: StateFlow<UpiPaymentUiState> = _uiState.asStateFlow()

    init {
        loadData()
        observeReconciledEvents()
    }

    private fun loadData() {
        viewModelScope.launch {
            combine(
                transactionRepository.getUnconfirmedPaymentTransactions(),
                transactionRepository.getAllTransactions(),
                categoryRepository.getAllCategories()
            ) { unconfirmed, allTxns, categories ->
                Triple(unconfirmed, allTxns, categories)
            }.collect { (unconfirmed, allTxns, categories) ->
                val confirmedUpi = allTxns
                    .filter {
                        it.source == TransactionSource.UPI_INITIATED &&
                            it.transactionStatus == TransactionStatus.ACTIVE
                    }
                    .take(5)

                _uiState.update { current ->
                    current.copy(
                        isLoading = false,
                        categories = categories,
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

    fun onRecipientUpiChanged(value: String) {
        _uiState.update {
            it.copy(
                recipientUpiId = value,
                upiIdError = null,
                formError = null,
                isScannedFromQr = false,
                scannedMerchantCode = null
            )
        }
    }

    fun applyScannedQrPayload(rawPayload: String?): Boolean {
        val parsed = UpiQrCodeParser.parseUriPayload(rawPayload)
        if (parsed == null) {
            _uiState.update {
                it.copy(
                    isScanningQr = false,
                    formError = "Could not find a valid UPI QR payment payload."
                )
            }
            return false
        }

        _uiState.update { current ->
            val suggestedCatId = UpiQrCodeParser.suggestCategoryId(parsed, current.categories)
            val matchedCategory = suggestedCatId?.let { id ->
                current.categories.firstOrNull { it.id == id }
            }
            val updatedAmount = parsed.formattedAmount ?: current.amountInput
            val updatedDesc = if (current.description.isBlank() && !parsed.transactionNote.isNullOrBlank()) {
                parsed.transactionNote
            } else {
                current.description
            }
            val banner = if (parsed.formattedAmount != null) {
                "QR scanned: ${parsed.recipientName} (${parsed.recipientUpiId}) • ₹${parsed.formattedAmount} filled. Add title, description & category and tap Pay using UPI."
            } else {
                "QR scanned: ${parsed.recipientName} (${parsed.recipientUpiId}). Enter amount, title, description & category and tap Pay using UPI."
            }

            current.copy(
                recipientUpiId = parsed.recipientUpiId,
                recipientName = parsed.recipientName,
                amountInput = updatedAmount,
                description = updatedDesc,
                selectedCategory = matchedCategory ?: current.selectedCategory,
                scannedMerchantCode = parsed.merchantCode,
                isScannedFromQr = true,
                isScanningQr = false,
                upiIdError = null,
                recipientNameError = null,
                amountError = if (parsed.formattedAmount != null) null else current.amountError,
                formError = null,
                statusBanner = banner
            )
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

    fun onDateSelected(dateMillis: Long) {
        _uiState.update { it.copy(transactionDateMillis = dateMillis) }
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
                    title = state.paymentTitle.trim().ifBlank { "UPI Payment to $cleanName" },
                    description = state.description.trim(),
                    categoryId = state.selectedCategory?.id ?: 1L,
                    transactionDate = state.transactionDateMillis,
                    merchantCode = state.scannedMerchantCode,
                    targetPackage = state.selectedTargetPackage
                )
                _uiState.update {
                    it.copy(
                        isSubmitting = false,
                        activeTransactionId = result.transactionId,
                        recipientUpiId = "",
                        recipientName = "",
                        amountInput = "",
                        paymentTitle = "",
                        description = "",
                        scannedMerchantCode = null,
                        isScannedFromQr = false,
                        statusBanner = "Payment initiated. Complete payment in your UPI app; waiting for bank SMS/email confirmation."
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
