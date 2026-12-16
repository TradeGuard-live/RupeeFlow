package com.naman.rupeeflow.ui.screens.upi

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.naman.rupeeflow.domain.model.Transaction
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.util.CurrencyUtils
import com.naman.rupeeflow.domain.util.DateTimeUtils
import com.naman.rupeeflow.ui.components.AmountInputField
import com.naman.rupeeflow.ui.components.CategorySelectorRow
import com.naman.rupeeflow.ui.components.MultiTagSelectorSection
import com.naman.rupeeflow.ui.components.RupeeFlowCard
import com.naman.rupeeflow.ui.components.rupeeFlowTextFieldColors
import com.naman.rupeeflow.ui.theme.*
import com.naman.rupeeflow.upi.UpiAppInfo
import com.naman.rupeeflow.upi.UpiDiagnostics
import com.naman.rupeeflow.upi.UpiIntentBuilder
import com.naman.rupeeflow.upi.UpiQrCodeGenerator
import com.naman.rupeeflow.upi.UpiValidator
import java.io.File
import java.util.Calendar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpiPaymentScreen(
    viewModel: UpiPaymentViewModel,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsState()
    var manualConfirmTarget by remember { mutableStateOf<Transaction?>(null) }
    var manualUtrInput by remember { mutableStateOf("") }
    var qrFallbackTarget by remember { mutableStateOf<Transaction?>(null) }
    var previewOutgoingQrUri by remember { mutableStateOf<String?>(null) }
    val installedUpiApps = remember(context) { UpiIntentBuilder.getInstalledUpiApps(context) }

    LaunchedEffect(state.fallbackPromptTransaction) {
        val failedTxn = state.fallbackPromptTransaction
        if (failedTxn != null) {
            qrFallbackTarget = failedTxn
            viewModel.dismissFallbackPrompt()
        }
    }

    val upiActivityLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.handleUpiActivityResult(result.resultCode, result.data)
    }

    var cameraCaptureUri by remember { mutableStateOf<Uri?>(null) }
    val cameraQrLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { captured ->
        val uri = cameraCaptureUri
        if (captured && uri != null) {
            viewModel.decodeQrFromImageUri(context, uri)
        } else {
            viewModel.setScanningQr(false)
        }
    }

    val galleryQrLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.decodeQrFromImageUri(context, uri)
        }
    }

    val launchCameraFallback: () -> Unit = {
        try {
            val receiptsDir = File(context.filesDir, "receipts").apply { if (!exists()) mkdirs() }
            val tempFile = File(receiptsDir, "upi_qr_scan_temp.jpg")
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                tempFile
            )
            cameraCaptureUri = uri
            cameraQrLauncher.launch(uri)
        } catch (_: Exception) {
            viewModel.showScanError("Unable to open camera. Try importing a QR image from Gallery.")
        }
    }

    val launchQrScanner: () -> Unit = {
        viewModel.setScanningQr(true)
        try {
            val options = GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .enableAutoZoom()
                .build()
            val scanner = GmsBarcodeScanning.getClient(context, options)
            scanner.startScan()
                .addOnSuccessListener { barcode ->
                    viewModel.applyScannedQrPayload(barcode.rawValue)
                }
                .addOnCanceledListener {
                    viewModel.setScanningQr(false)
                }
                .addOnFailureListener {
                    launchCameraFallback()
                }
        } catch (_: Exception) {
            launchCameraFallback()
        }
    }

    val launchUpiWithLadder: (
        txnId: Long,
        vpa: String,
        merchantName: String,
        amountPaise: Long,
        note: String,
        targetPkg: String?,
        fallbackChooser: android.content.Intent
    ) -> Unit = { txnId, vpa, merchantName, amountPaise, note, targetPkg, fallbackChooser ->
        val ladder = UpiIntentBuilder.buildFallbackLaunchLadder(
            receiverUpiId = vpa,
            receiverName = merchantName,
            amountPaise = amountPaise,
            note = note,
            targetPackage = targetPkg
        )
        var launched = false
        for (candidate in ladder) {
            if (candidate.targetPackage != null &&
                !UpiIntentBuilder.isIntentResolvable(context, candidate.intent)
            ) {
                continue
            }
            try {
                UpiDiagnostics.logFallbackAttempt(candidate.strategy.name, candidate.targetPackage, "ATTEMPTING")
                upiActivityLauncher.launch(candidate.intent)
                launched = true
                break
            } catch (e: ActivityNotFoundException) {
                UpiDiagnostics.logLaunchException(candidate.targetPackage, e)
            } catch (e: SecurityException) {
                UpiDiagnostics.logLaunchException(candidate.targetPackage, e)
            }
        }
        if (!launched) {
            try {
                upiActivityLauncher.launch(fallbackChooser)
            } catch (e: ActivityNotFoundException) {
                UpiDiagnostics.logLaunchException(targetPkg, e)
                viewModel.handleUpiAppUnavailable(txnId)
            } catch (e: SecurityException) {
                UpiDiagnostics.logLaunchException(targetPkg, e)
                viewModel.handleUpiAppUnavailable(txnId)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = if (state.flowStep == UpiPaymentFlowStep.PAYMENT_DETAILS) {
                                "Smart Payment Details"
                            } else {
                                "Pay with UPI"
                            },
                            color = AppTheme.colors.textPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (state.flowStep == UpiPaymentFlowStep.PAYMENT_DETAILS) {
                                "Review merchant, amount & tags • Authorize in UPI app"
                            } else {
                                "Scan Merchant QR or Pay by UPI ID • Auto-reconciled"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.textSecondary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (state.flowStep == UpiPaymentFlowStep.PAYMENT_DETAILS) {
                                viewModel.backToEntry()
                            } else {
                                onNavigateBack()
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = AppTheme.colors.textPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        },
        bottomBar = {
            if (state.flowStep == UpiPaymentFlowStep.PAYMENT_DETAILS) {
                val parsedPaise = CurrencyUtils.parseInputToPaiseOrNull(state.amountInput)
                val ctaLabel = if (parsedPaise != null && parsedPaise > 0L) {
                    "Pay ${CurrencyUtils.formatPaiseToRupees(parsedPaise)}"
                } else {
                    "Pay with UPI"
                }
                val selectedAppLabel = installedUpiApps
                    .firstOrNull { it.packageName == state.selectedTargetPackage }
                    ?.appName ?: "UPI App Chooser"

                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Button(
                            onClick = {
                                val capturedUpi = state.recipientUpiId.trim()
                                val capturedName = state.recipientName.trim()
                                val capturedAmountPaise = CurrencyUtils.parseInputToPaiseOrNull(state.amountInput) ?: 0L
                                val capturedNote = state.description.trim()
                                    .ifBlank { state.paymentTitle.trim().ifBlank { capturedName } }
                                val capturedPkg = state.selectedTargetPackage

                                viewModel.validateAndInitiatePayment { result ->
                                    launchUpiWithLadder(
                                        result.transactionId,
                                        capturedUpi,
                                        capturedName,
                                        capturedAmountPaise,
                                        capturedNote,
                                        capturedPkg,
                                        result.chooserIntent
                                    )
                                }
                            },
                            enabled = !state.isSubmitting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = EmeraldMint,
                                contentColor = Color.White
                            )
                        ) {
                            if (state.isSubmitting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = ctaLabel,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (installedUpiApps.isEmpty()) {
                                "No UPI app detected — use Copy Link or QR fallback above, or install Google Pay / PhonePe / BHIM."
                            } else {
                                "Opens $selectedAppLabel with details prefilled. Authorize with your UPI PIN; paid only when bank SMS/email confirms."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.textTertiary
                        )
                    }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (!state.statusBanner.isNullOrBlank()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = AppTheme.colors.primaryAccentContainer,
                        border = BorderStroke(1.dp, AppTheme.colors.primaryAccent.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = null,
                                tint = AppTheme.colors.primaryAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = state.statusBanner ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = AppTheme.colors.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.clearBanner() }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }

            if (!state.formError.isNullOrBlank()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = CoralRed.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, CoralRed.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = CoralRed, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = state.formError ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = CoralRed,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.clearBanner() }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = CoralRed, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }

            if (state.flowStep == UpiPaymentFlowStep.ENTRY) {
                // Step 1 — Scan Merchant QR or Enter UPI ID Manually
                item {
                    MerchantEntryCard(
                        isScanningQr = state.isScanningQr,
                        isSubmitting = state.isSubmitting,
                        onScanQr = launchQrScanner,
                        onGalleryQr = { galleryQrLauncher.launch("image/*") },
                        onEnterManually = { viewModel.startManualEntry() }
                    )
                }

                // Pending / Unconfirmed Payments
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Pending & Unconfirmed Payments",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.textPrimary
                        )
                        if (state.pendingPayments.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = AmberGold.copy(alpha = 0.2f)
                            ) {
                                Text(
                                    text = "${state.pendingPayments.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = AmberGold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }

                if (state.pendingPayments.isEmpty()) {
                    item {
                        RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = AppTheme.colors.incomeGreen,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "No pending or unconfirmed UPI payments.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AppTheme.colors.textSecondary
                                )
                            }
                        }
                    }
                } else {
                    items(state.pendingPayments, key = { it.id }) { txn ->
                        PendingUpiPaymentCard(
                            transaction = txn,
                            onRetryReconciliation = { viewModel.retryReconciliation(txn.id, context) },
                            onShowQrFallback = { qrFallbackTarget = txn },
                            onCopyUpiId = {
                                val vpa = txn.upiId.orEmpty()
                                if (vpa.isNotBlank()) {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("UPI ID", vpa))
                                    Toast.makeText(context, "Copied UPI ID: $vpa", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onConfirmManual = {
                                manualUtrInput = txn.upiReferenceNumber ?: ""
                                manualConfirmTarget = txn
                            },
                            onRetryUpiLaunch = {
                                viewModel.retryLaunchExistingPayment(txn) { txnId, chooserIntent ->
                                    launchUpiWithLadder(
                                        txnId,
                                        txn.upiId?.trim().orEmpty(),
                                        txn.merchantName ?: txn.title,
                                        txn.amountPaise,
                                        txn.description.ifBlank { txn.title },
                                        state.selectedTargetPackage,
                                        chooserIntent
                                    )
                                }
                            },
                            onCancel = { viewModel.cancelPendingPayment(txn.id) },
                            onDelete = { viewModel.deleteUnconfirmedPayment(txn.id) }
                        )
                    }
                }

                if (state.recentConfirmedPayments.isNotEmpty()) {
                    item {
                        Text(
                            text = "Recently Confirmed UPI Payments",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.textPrimary
                        )
                    }
                    items(state.recentConfirmedPayments, key = { "confirmed_${it.id}" }) { txn ->
                        ConfirmedUpiPaymentCard(transaction = txn)
                    }
                }
            } else {
                // Step 2 — Smart Payment Details Screen
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = launchQrScanner,
                            enabled = !state.isScanningQr && !state.isSubmitting,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Re-scan QR", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { galleryQrLauncher.launch("image/*") },
                            enabled = !state.isScanningQr && !state.isSubmitting,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Gallery QR", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
                }

                // Merchant Details Card (separated from RupeeFlow transaction metadata)
                item {
                    MerchantDetailsCard(
                        state = state,
                        onUpiIdChanged = { viewModel.onRecipientUpiChanged(it) },
                        onMerchantNameChanged = { viewModel.onRecipientNameChanged(it) }
                    )
                }

                // Payment Details Card (Amount, Date/Time, Category, Multi-Tags, Description, Account)
                item {
                    PaymentMetadataCard(
                        state = state,
                        context = context,
                        onAmountChanged = { viewModel.onAmountChanged(it) },
                        onTitleChanged = { viewModel.onTitleChanged(it) },
                        onDescriptionChanged = { viewModel.onDescriptionChanged(it) },
                        onCategorySelected = { viewModel.onCategorySelected(it) },
                        onToggleTag = { viewModel.onToggleTag(it) },
                        onClearTags = { viewModel.onClearTags() },
                        onDateSelected = { viewModel.onDateSelected(it) },
                        onAccountSourceChanged = { viewModel.onAccountSourceChanged(it) }
                    )
                }

                // UPI App Selection & Single-URI Utilities (Copy/Share/QR Preview)
                item {
                    UpiAppSelectionAndLinkCard(
                        state = state,
                        installedUpiApps = installedUpiApps,
                        outgoingUri = remember(
                            state.recipientUpiId,
                            state.recipientName,
                            state.amountInput,
                            state.paymentTitle,
                            state.description
                        ) {
                            viewModel.buildCurrentOutgoingPaymentUri()
                        },
                        onTargetAppSelected = { viewModel.onTargetAppSelected(it) },
                        onCopyLink = { uri ->
                            val copied = UpiQrCodeGenerator.copyUpiLinkToClipboard(context, uri)
                            Toast.makeText(
                                context,
                                if (copied) "UPI payment link copied" else "Could not copy UPI link",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onShareLink = { uri ->
                            val amountPaise = CurrencyUtils.parseInputToPaiseOrNull(state.amountInput)
                            val shareIntent = UpiQrCodeGenerator.buildShareNativePaymentLinkIntent(
                                upiUri = uri,
                                receiverName = state.recipientName.trim().ifBlank { null },
                                receiverUpiId = state.recipientUpiId.trim(),
                                amountPaise = amountPaise,
                                note = state.description.trim().ifBlank { state.paymentTitle.trim().ifBlank { null } }
                            )
                            try {
                                context.startActivity(shareIntent)
                            } catch (_: Exception) {
                                Toast.makeText(context, "No sharing app available", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onPreviewQr = { uri -> previewOutgoingQrUri = uri }
                    )
                }
            }
        }
    }

    manualConfirmTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { manualConfirmTarget = null },
            title = { Text("Confirm Payment Manually", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Bank confirmation has not been matched automatically for ${CurrencyUtils.formatPaiseToRupees(target.amountPaise)} to ${target.merchantName ?: target.upiId}. Confirm only if money was debited.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textSecondary
                    )
                    OutlinedTextField(
                        value = manualUtrInput,
                        onValueChange = { manualUtrInput = it },
                        label = { Text("UTR / UPI Reference (Optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = rupeeFlowTextFieldColors()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.confirmManually(target.id, manualUtrInput.trim().ifBlank { null })
                        manualConfirmTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldMint, contentColor = Color.White)
                ) {
                    Text("Confirm Expense")
                }
            },
            dismissButton = {
                TextButton(onClick = { manualConfirmTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // ✅ Single reusable URI service (`UpiIntentBuilder.buildStandardPaymentUri`) powers QR fallback
    qrFallbackTarget?.let { target ->
        val qrUri = remember(target.id, target.upiId, target.amountPaise, target.merchantName, target.description) {
            target.upiId?.trim()?.takeIf { UpiValidator.isValidUpiId(it) }?.let { vpa ->
                UpiIntentBuilder.buildStandardPaymentUri(
                    receiverUpiId = vpa,
                    receiverName = target.merchantName ?: target.title,
                    amountPaise = target.amountPaise,
                    description = target.description.ifBlank { target.title }
                )
            }
        }
        val qrBitmap = remember(qrUri) { qrUri?.let { UpiQrCodeGenerator.generateQrBitmap(it, sizePixels = 480) } }

        AlertDialog(
            onDismissRequest = { qrFallbackTarget = null },
            title = { Text("Pay via QR / Copy UPI ID", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "If a UPI app rejects direct intent launch, share/save this payment QR or copy the UPI ID and open your UPI app. RupeeFlow still confirms automatically once bank SMS/email arrives.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textSecondary
                    )
                    if (qrBitmap != null) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color.White,
                            border = BorderStroke(1.dp, AppTheme.colors.cardBorder)
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "Payment QR Code",
                                modifier = Modifier
                                    .size(190.dp)
                                    .padding(10.dp)
                            )
                        }
                    }
                    Text(
                        text = "${target.merchantName ?: target.title} • ${CurrencyUtils.formatPaiseToRupees(target.amountPaise)}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.textPrimary
                    )
                    if (!target.upiId.isNullOrBlank()) {
                        Text(
                            text = target.upiId,
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.textSecondary
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (qrBitmap != null) {
                                    viewModel.prepareTransactionForExternalFallback(target.id)
                                    UpiQrCodeGenerator.shareQrCode(
                                        context = context,
                                        bitmap = qrBitmap,
                                        shareText = "Pay ${CurrencyUtils.formatPaiseToRupees(target.amountPaise)} to ${target.upiId}",
                                        reference = target.internalTransactionId ?: target.id.toString()
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("Share QR", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                val vpa = target.upiId.orEmpty()
                                if (vpa.isNotBlank()) {
                                    viewModel.prepareTransactionForExternalFallback(target.id)
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("UPI ID", vpa))
                                    val pkg = state.selectedTargetPackage ?: installedUpiApps.firstOrNull()?.packageName
                                    val appIntent = pkg?.let { UpiIntentBuilder.getAppLaunchIntent(context, it) }
                                    Toast.makeText(
                                        context,
                                        "Copied $vpa • Pay ${CurrencyUtils.formatPaiseToRupees(target.amountPaise)}",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    if (appIntent != null) {
                                        context.startActivity(appIntent)
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("Copy & Open", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (qrBitmap != null) {
                            viewModel.prepareTransactionForExternalFallback(target.id)
                            val savedUri = UpiQrCodeGenerator.saveQrBitmapToStorage(
                                context,
                                qrBitmap,
                                target.internalTransactionId ?: target.id.toString()
                            )
                            Toast.makeText(
                                context,
                                if (savedUri != null) "QR saved to Pictures/RupeeFlow" else "Could not save QR",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldMint, contentColor = Color.White)
                ) {
                    Text("Save QR")
                }
            },
            dismissButton = {
                TextButton(onClick = { qrFallbackTarget = null }) {
                    Text("Close")
                }
            }
        )
    }

    previewOutgoingQrUri?.let { uri ->
        val qrBitmap = remember(uri) { UpiQrCodeGenerator.generateQrBitmap(uri, sizePixels = 480) }
        AlertDialog(
            onDismissRequest = { previewOutgoingQrUri = null },
            title = { Text("Payment QR Preview", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "Outgoing Payment QR",
                        modifier = Modifier.size(200.dp)
                    )
                    Text(
                        text = "${state.recipientName.trim()} (${state.recipientUpiId.trim()})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = AppTheme.colors.textPrimary
                    )
                    Text(
                        text = "Generated directly from the same outgoing UPI URI used for Pay & Share.",
                        style = MaterialTheme.typography.labelSmall,
                        color = AppTheme.colors.textSecondary
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { previewOutgoingQrUri = null }) {
                    Text("Done")
                }
            }
        )
    }
}

@Composable
private fun MerchantEntryCard(
    isScanningQr: Boolean,
    isSubmitting: Boolean,
    onScanQr: () -> Unit,
    onGalleryQr: () -> Unit,
    onEnterManually: () -> Unit
) {
    RupeeFlowCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = AppTheme.colors.primaryAccent.copy(alpha = 0.3f)
    ) {
        Text(
            text = "Merchant UPI Payment",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = AppTheme.colors.textPrimary
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Scan any merchant UPI QR to auto-fill details, customize amount, category & multiple tags, and authorize via your preferred UPI app.",
            style = MaterialTheme.typography.bodySmall,
            color = AppTheme.colors.textSecondary
        )
        Spacer(modifier = Modifier.height(14.dp))

        Button(
            onClick = onScanQr,
            enabled = !isScanningQr && !isSubmitting,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = AppTheme.colors.primaryAccent,
                contentColor = Color.White
            )
        ) {
            if (isScanningQr) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Scanning QR...", fontWeight = FontWeight.Bold)
            } else {
                Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Scan Merchant QR", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onEnterManually,
                enabled = !isScanningQr && !isSubmitting,
                modifier = Modifier
                    .weight(1.3f)
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, AppTheme.colors.primaryAccent.copy(alpha = 0.5f)),
                contentPadding = PaddingValues(horizontal = 10.dp)
            ) {
                Icon(Icons.Default.AlternateEmail, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Enter UPI ID Manually",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onGalleryQr,
                enabled = !isScanningQr && !isSubmitting,
                modifier = Modifier
                    .weight(0.9f)
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
                contentPadding = PaddingValues(horizontal = 10.dp)
            ) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Gallery QR", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

@Composable
private fun MerchantDetailsCard(
    state: UpiPaymentUiState,
    onUpiIdChanged: (String) -> Unit,
    onMerchantNameChanged: (String) -> Unit
) {
    var editingScannedMerchant by remember(state.scannedRawQrPayload) {
        mutableStateOf(!state.isScannedFromQr || !state.hasExplicitMerchantName || state.upiIdError != null)
    }

    RupeeFlowCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = if (state.isScannedFromQr) EmeraldMint.copy(alpha = 0.4f) else AppTheme.colors.cardBorder
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (state.isScannedFromQr) Icons.Default.Verified else Icons.Default.AlternateEmail,
                    contentDescription = null,
                    tint = if (state.isScannedFromQr) EmeraldMint else AppTheme.colors.primaryAccent,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Merchant Details",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = AppTheme.colors.textPrimary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (state.isScannedFromQr) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = EmeraldMint.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = if (state.isDynamicQr) "Dynamic QR" else "Static QR",
                            style = MaterialTheme.typography.labelSmall,
                            color = EmeraldMint,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    IconButton(
                        onClick = { editingScannedMerchant = !editingScannedMerchant },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Edit merchant details",
                            tint = AppTheme.colors.primaryAccent,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (state.isScannedFromQr && !editingScannedMerchant) {
            Text(
                text = state.recipientName.ifBlank { "Unnamed Merchant" },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = AppTheme.colors.textPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = state.recipientUpiId,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = AppTheme.colors.primaryAccent
            )
        } else {
            OutlinedTextField(
                value = state.recipientUpiId,
                onValueChange = onUpiIdChanged,
                label = { Text("Merchant UPI ID / VPA *", color = AppTheme.colors.textSecondary) },
                placeholder = { Text("e.g. merchant@okicici", color = AppTheme.colors.textTertiary) },
                isError = state.upiIdError != null,
                supportingText = state.upiIdError?.let { { Text(it, color = CoralRed) } },
                singleLine = true,
                leadingIcon = {
                    Icon(Icons.Default.AlternateEmail, contentDescription = null, tint = AppTheme.colors.primaryAccent)
                },
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = AppTheme.colors.textPrimary),
                colors = rupeeFlowTextFieldColors(),
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = state.recipientName,
                onValueChange = onMerchantNameChanged,
                label = { Text("Merchant / Recipient Name *", color = AppTheme.colors.textSecondary) },
                placeholder = { Text("e.g. Fresh Mart", color = AppTheme.colors.textTertiary) },
                isError = state.recipientNameError != null,
                supportingText = state.recipientNameError?.let { { Text(it, color = CoralRed) } },
                singleLine = true,
                leadingIcon = {
                    Icon(Icons.Default.Person, contentDescription = null, tint = AppTheme.colors.primaryAccent)
                },
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = AppTheme.colors.textPrimary),
                colors = rupeeFlowTextFieldColors(),
                shape = RoundedCornerShape(14.dp)
            )
        }

        if (state.isScannedFromQr) {
            val qrBadges = buildList {
                state.originalQrAmountDisplay?.let { add("QR Amount: $it") }
                state.scannedMerchantCode?.let { add("MCC: $it") }
                state.scannedTransactionRef?.let { add("QR Ref: $it") }
            }
            if (qrBadges.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(qrBadges) { badge ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = AppTheme.colors.surfaceSecondary,
                            border = BorderStroke(1.dp, AppTheme.colors.cardBorder)
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = AppTheme.colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PaymentMetadataCard(
    state: UpiPaymentUiState,
    context: Context,
    onAmountChanged: (String) -> Unit,
    onTitleChanged: (String) -> Unit,
    onDescriptionChanged: (String) -> Unit,
    onCategorySelected: (com.naman.rupeeflow.domain.model.Category) -> Unit,
    onToggleTag: (Long) -> Unit,
    onClearTags: () -> Unit,
    onDateSelected: (Long) -> Unit,
    onAccountSourceChanged: (String) -> Unit
) {
    RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Payment Details",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = AppTheme.colors.textPrimary
        )
        Spacer(modifier = Modifier.height(10.dp))

        AmountInputField(
            value = state.amountInput,
            onValueChange = onAmountChanged,
            label = "Amount (INR) *",
            placeholder = "0.00"
        )
        if (state.amountError != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = state.amountError,
                style = MaterialTheme.typography.labelSmall,
                color = CoralRed
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Transaction Date & Time pickers
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = AppTheme.colors.surfaceSecondary,
                border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
                modifier = Modifier
                    .weight(1.25f)
                    .clickable {
                        val cal = Calendar.getInstance().apply { timeInMillis = state.transactionDateMillis }
                        DatePickerDialog(
                            context,
                            { _, year, month, day ->
                                val picked = Calendar.getInstance().apply {
                                    timeInMillis = state.transactionDateMillis
                                    set(year, month, day)
                                }.timeInMillis
                                onDateSelected(picked)
                            },
                            cal.get(Calendar.YEAR),
                            cal.get(Calendar.MONTH),
                            cal.get(Calendar.DAY_OF_MONTH)
                        ).show()
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.CalendarToday,
                        contentDescription = null,
                        tint = AppTheme.colors.primaryAccent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = DateTimeUtils.formatDate(state.transactionDateMillis),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = AppTheme.colors.surfaceSecondary,
                border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
                modifier = Modifier
                    .weight(0.95f)
                    .clickable {
                        val cal = Calendar.getInstance().apply { timeInMillis = state.transactionDateMillis }
                        TimePickerDialog(
                            context,
                            { _, hourOfDay, minute ->
                                val picked = Calendar.getInstance().apply {
                                    timeInMillis = state.transactionDateMillis
                                    set(Calendar.HOUR_OF_DAY, hourOfDay)
                                    set(Calendar.MINUTE, minute)
                                }.timeInMillis
                                onDateSelected(picked)
                            },
                            cal.get(Calendar.HOUR_OF_DAY),
                            cal.get(Calendar.MINUTE),
                            false
                        ).show()
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        tint = AppTheme.colors.primaryAccent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = DateTimeUtils.formatDate(state.transactionDateMillis, "hh:mm a"),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textPrimary,
                        maxLines = 1
                    )
                }
            }
        }

        if (state.categories.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Category",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = AppTheme.colors.textSecondary
                )
                if (!state.suggestedCategoryName.isNullOrBlank()) {
                    Text(
                        text = "Suggested: ${state.suggestedCategoryName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = EmeraldMint,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            CategorySelectorRow(
                categories = state.categories,
                selectedCategory = state.selectedCategory,
                onSelect = onCategorySelected
            )
        }

        if (state.availableTags.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            MultiTagSelectorSection(
                tags = state.availableTags,
                selectedTagIds = state.selectedTagIds,
                onToggleTag = onToggleTag,
                onClearTags = onClearTags
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        OutlinedTextField(
            value = state.description,
            onValueChange = onDescriptionChanged,
            label = { Text("Description / UPI Note", color = AppTheme.colors.textSecondary) },
            placeholder = { Text("Optional note passed to UPI app", color = AppTheme.colors.textTertiary) },
            maxLines = 2,
            modifier = Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = AppTheme.colors.textPrimary),
            colors = rupeeFlowTextFieldColors(),
            shape = RoundedCornerShape(14.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = state.paymentTitle,
            onValueChange = onTitleChanged,
            label = { Text("Expense Label in RupeeFlow (Optional)", color = AppTheme.colors.textSecondary) },
            placeholder = {
                Text(
                    state.recipientName.trim().ifBlank { "Defaults to merchant name" },
                    color = AppTheme.colors.textTertiary
                )
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = AppTheme.colors.textPrimary),
            colors = rupeeFlowTextFieldColors(),
            shape = RoundedCornerShape(14.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = state.accountSourceInput,
            onValueChange = onAccountSourceChanged,
            label = { Text("Account / Payment Source (Optional)", color = AppTheme.colors.textSecondary) },
            placeholder = { Text("e.g. HDFC 4321", color = AppTheme.colors.textTertiary) },
            singleLine = true,
            leadingIcon = {
                Icon(Icons.Default.AccountBalanceWallet, contentDescription = null, tint = AppTheme.colors.primaryAccent)
            },
            modifier = Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = AppTheme.colors.textPrimary),
            colors = rupeeFlowTextFieldColors(),
            shape = RoundedCornerShape(14.dp)
        )

        if (state.availableAccounts.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.availableAccounts) { account ->
                    FilterChip(
                        selected = state.accountSourceInput.equals(account, ignoreCase = true),
                        onClick = { onAccountSourceChanged(account) },
                        label = { Text(account, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }
    }
}

@Composable
private fun UpiAppSelectionAndLinkCard(
    state: UpiPaymentUiState,
    installedUpiApps: List<UpiAppInfo>,
    outgoingUri: String?,
    onTargetAppSelected: (String?) -> Unit,
    onCopyLink: (String) -> Unit,
    onShareLink: (String) -> Unit,
    onPreviewQr: (String) -> Unit
) {
    RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Choose UPI App",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = AppTheme.colors.textPrimary
        )
        Spacer(modifier = Modifier.height(6.dp))

        if (installedUpiApps.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = CoralRed.copy(alpha = 0.1f),
                border = BorderStroke(1.dp, CoralRed.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = CoralRed, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "No UPI payment apps were found on this device. Install Google Pay, PhonePe, Paytm or BHIM, or share/copy the link below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CoralRed
                    )
                }
            }
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = state.selectedTargetPackage == null,
                        onClick = { onTargetAppSelected(null) },
                        label = { Text("System Chooser", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                items(installedUpiApps, key = { it.packageName }) { app ->
                    FilterChip(
                        selected = state.selectedTargetPackage == app.packageName,
                        onClick = { onTargetAppSelected(app.packageName) },
                        label = { Text(app.appName, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }

        if (outgoingUri != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Outgoing Native UPI Link Actions",
                style = MaterialTheme.typography.labelSmall,
                color = AppTheme.colors.textSecondary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onCopyLink(outgoingUri) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Copy Link", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onShareLink(outgoingUri) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Share Link", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onPreviewQr(outgoingUri) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.QrCode, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Show QR", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun ConfirmedUpiPaymentCard(transaction: Transaction) {
    RupeeFlowCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = EmeraldMint.copy(alpha = 0.4f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = transaction.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = AppTheme.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = listOfNotNull(
                        transaction.merchantName ?: transaction.upiId,
                        transaction.reconciliationSource ?: "Confirmed"
                    ).joinToString(" • "),
                    style = MaterialTheme.typography.labelSmall,
                    color = AppTheme.colors.textSecondary
                )
                if (transaction.tags.isNotEmpty()) {
                    Text(
                        text = transaction.tags.joinToString(", ") { "#${it.name}" },
                        style = MaterialTheme.typography.labelSmall,
                        color = AppTheme.colors.primaryAccent
                    )
                }
                val utr = transaction.upiReferenceNumber ?: transaction.referenceNumber
                if (!utr.isNullOrBlank()) {
                    Text(
                        text = "UTR: $utr",
                        style = MaterialTheme.typography.labelSmall,
                        color = EmeraldMint,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Text(
                text = CurrencyUtils.formatPaiseToRupees(transaction.amountPaise),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = EmeraldMint
            )
        }
    }
}

@Composable
private fun PendingUpiPaymentCard(
    transaction: Transaction,
    onRetryReconciliation: () -> Unit,
    onShowQrFallback: () -> Unit,
    onCopyUpiId: () -> Unit,
    onConfirmManual: () -> Unit,
    onRetryUpiLaunch: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val (statusLabel, statusColor) = when (transaction.transactionStatus) {
        TransactionStatus.PENDING -> "Verification pending" to AmberGold
        TransactionStatus.FAILED -> "Payment failed" to CoralRed
        TransactionStatus.CANCELLED -> "Payment cancelled" to AppTheme.colors.textMuted
        TransactionStatus.ACTIVE -> if (transaction.bankConfirmationArrived) {
            "Payment successful" to EmeraldMint
        } else {
            "Manual verification required" to EmeraldMint
        }
        TransactionStatus.IGNORED -> "Ignored" to AppTheme.colors.textMuted
    }

    RupeeFlowCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = statusColor.copy(alpha = 0.5f)
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = transaction.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = listOfNotNull(transaction.merchantName, transaction.upiId)
                            .distinct()
                            .joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textSecondary
                    )
                    if (transaction.tags.isNotEmpty() || !transaction.accountSource.isNullOrBlank()) {
                        Text(
                            text = buildList {
                                if (transaction.tags.isNotEmpty()) {
                                    add(transaction.tags.joinToString(", ") { "#${it.name}" })
                                }
                                transaction.accountSource?.takeIf { it.isNotBlank() }?.let { add(it) }
                            }.joinToString(" • "),
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.primaryAccent
                        )
                    }
                    if (transaction.description.isNotBlank()) {
                        Text(
                            text = transaction.description,
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.textTertiary
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = CurrencyUtils.formatPaiseToRupees(transaction.amountPaise),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.textPrimary
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = statusColor.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = statusColor,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (transaction.bankConfirmationArrived) {
                        "Bank confirmation arrived"
                    } else {
                        transaction.upiFailureReason ?: "Awaiting bank SMS / email confirmation"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (transaction.bankConfirmationArrived) EmeraldMint else AppTheme.colors.textSecondary,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = DateTimeUtils.formatDate(transaction.transactionDate, "dd MMM, hh:mm a"),
                    style = MaterialTheme.typography.labelSmall,
                    color = AppTheme.colors.textTertiary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (transaction.transactionStatus == TransactionStatus.PENDING) {
                    OutlinedButton(
                        onClick = onRetryReconciliation,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Check SMS/Email", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    Button(
                        onClick = onConfirmManual,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AppTheme.colors.primaryAccent, contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text("Confirm Paid", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    IconButton(onClick = onShowQrFallback, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.QrCode, contentDescription = "Pay via QR", tint = AppTheme.colors.primaryAccent)
                    }
                    IconButton(onClick = onCancel, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Cancel Payment", tint = CoralRed)
                    }
                } else {
                    OutlinedButton(
                        onClick = onRetryUpiLaunch,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Retry UPI", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onShowQrFallback,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.QrCode, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Show QR", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onCopyUpiId,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy UPI ID", modifier = Modifier.size(15.dp))
                    }
                    OutlinedButton(
                        onClick = onConfirmManual,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text("Resolve", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", tint = CoralRed)
                    }
                }
            }
        }
    }
}
