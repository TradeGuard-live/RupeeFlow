package com.naman.rupeeflow.ui.screens.upi

import android.app.DatePickerDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.naman.rupeeflow.upi.UpiQrCodeGenerator
import java.io.File
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.naman.rupeeflow.domain.model.Transaction
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.util.CurrencyUtils
import com.naman.rupeeflow.domain.util.DateTimeUtils
import com.naman.rupeeflow.ui.components.AmountInputField
import com.naman.rupeeflow.ui.components.CategorySelectorRow
import com.naman.rupeeflow.ui.components.RupeeFlowCard
import com.naman.rupeeflow.ui.components.rupeeFlowTextFieldColors
import com.naman.rupeeflow.ui.theme.*
import com.naman.rupeeflow.upi.UpiDiagnostics
import com.naman.rupeeflow.upi.UpiIntentBuilder
import com.naman.rupeeflow.upi.UpiLaunchStrategy
import com.naman.rupeeflow.upi.UpiValidator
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
    var showReviewBeforeLaunch by remember { mutableStateOf(false) }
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
            viewModel.showScanError("Unable to open camera. Try selecting a QR image from Gallery.")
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Pay with UPI",
                            color = AppTheme.colors.textPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Initiate via RupeeFlow • Auto-reconciled",
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.textSecondary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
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
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 48.dp),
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

            // Payment Creation Card
            item {
                RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "New UPI Payment",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.textPrimary
                        )
                        if (state.isScannedFromQr) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = EmeraldMint.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, EmeraldMint.copy(alpha = 0.45f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Verified,
                                        contentDescription = null,
                                        tint = EmeraldMint,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "Filled from QR",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = EmeraldMint
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Scan QR Code & Gallery QR quick actions
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = launchQrScanner,
                            enabled = !state.isScanningQr && !state.isSubmitting,
                            modifier = Modifier
                                .weight(1.35f)
                                .height(46.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AppTheme.colors.primaryAccent,
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp)
                        ) {
                            if (state.isScanningQr) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Scanning...",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.QrCodeScanner,
                                    contentDescription = "Scan UPI QR",
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Scan QR Code",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = { galleryQrLauncher.launch("image/*") },
                            enabled = !state.isScanningQr && !state.isSubmitting,
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
                            contentPadding = PaddingValues(horizontal = 10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PhotoLibrary,
                                contentDescription = "Pick QR Image",
                                tint = AppTheme.colors.textPrimary,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Gallery QR",
                                style = MaterialTheme.typography.labelMedium,
                                color = AppTheme.colors.textPrimary,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = state.recipientUpiId,
                        onValueChange = { viewModel.onRecipientUpiChanged(it) },
                        label = { Text("Recipient UPI ID / VPA *", color = AppTheme.colors.textSecondary) },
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
                        onValueChange = { viewModel.onRecipientNameChanged(it) },
                        label = { Text("Recipient Name *", color = AppTheme.colors.textSecondary) },
                        placeholder = { Text("e.g. Cafe Coffee Day", color = AppTheme.colors.textTertiary) },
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

                    Spacer(modifier = Modifier.height(10.dp))

                    AmountInputField(
                        value = state.amountInput,
                        onValueChange = { viewModel.onAmountChanged(it) },
                        label = "Amount (INR) *",
                        placeholder = "0.00"
                    )
                    if (state.amountError != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = state.amountError ?: "",
                            style = MaterialTheme.typography.labelSmall,
                            color = CoralRed
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = state.paymentTitle,
                        onValueChange = { viewModel.onTitleChanged(it) },
                        label = { Text("Payment Title", color = AppTheme.colors.textSecondary) },
                        placeholder = { Text("e.g. Team Lunch / Groceries", color = AppTheme.colors.textTertiary) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = AppTheme.colors.textPrimary),
                        colors = rupeeFlowTextFieldColors(),
                        shape = RoundedCornerShape(14.dp)
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = state.description,
                        onValueChange = { viewModel.onDescriptionChanged(it) },
                        label = { Text("Description / Transaction Note", color = AppTheme.colors.textSecondary) },
                        placeholder = { Text("Optional note passed to UPI app", color = AppTheme.colors.textTertiary) },
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = AppTheme.colors.textPrimary),
                        colors = rupeeFlowTextFieldColors(),
                        shape = RoundedCornerShape(14.dp)
                    )

                    if (state.categories.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Category (Optional)",
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.textSecondary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        CategorySelectorRow(
                            categories = state.categories,
                            selectedCategory = state.selectedCategory,
                            onSelect = { viewModel.onCategorySelected(it) }
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Date Selector
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AppTheme.colors.surfaceSecondary,
                        border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val cal = Calendar.getInstance().apply { timeInMillis = state.transactionDateMillis }
                                DatePickerDialog(
                                    context,
                                    { _, year, month, day ->
                                        val picked = Calendar.getInstance().apply {
                                            timeInMillis = state.transactionDateMillis
                                            set(year, month, day)
                                        }.timeInMillis
                                        viewModel.onDateSelected(picked)
                                    },
                                    cal.get(Calendar.YEAR),
                                    cal.get(Calendar.MONTH),
                                    cal.get(Calendar.DAY_OF_MONTH)
                                ).show()
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.CalendarToday,
                                    contentDescription = null,
                                    tint = AppTheme.colors.primaryAccent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Date: ${DateTimeUtils.formatDate(state.transactionDateMillis)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AppTheme.colors.textPrimary
                                )
                            }
                            Text(
                                text = "Change",
                                style = MaterialTheme.typography.labelSmall,
                                color = AppTheme.colors.primaryAccent,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (installedUpiApps.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "UPI App (Optional)",
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.textSecondary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                FilterChip(
                                    selected = state.selectedTargetPackage == null,
                                    onClick = { viewModel.onTargetAppSelected(null) },
                                    label = { Text("System Chooser", style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                            items(installedUpiApps, key = { it.packageName }) { app ->
                                FilterChip(
                                    selected = state.selectedTargetPackage == app.packageName,
                                    onClick = { viewModel.onTargetAppSelected(app.packageName) },
                                    label = { Text(app.appName, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Button(
                        onClick = {
                            if (UpiValidator.isValidUpiId(state.recipientUpiId.trim()) &&
                                state.recipientName.isNotBlank() &&
                                (CurrencyUtils.parseInputToPaiseOrNull(state.amountInput) ?: 0L) > 0L
                            ) {
                                showReviewBeforeLaunch = true
                            } else {
                                // Let ViewModel validate and show field-level errors
                                viewModel.validateAndInitiatePayment { }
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
                                text = "Pay using UPI",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Opens your UPI app chooser (Google Pay, PhonePe, Paytm, BHIM). Confirmed automatically once bank SMS, notification, or email arrives.",
                        style = MaterialTheme.typography.labelSmall,
                        color = AppTheme.colors.textTertiary
                    )
                }
            }

            // Pending / Unconfirmed UPI Payments Section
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
                                text = "No pending or unmatched UPI payments.",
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
                            val vpa = txn.upiId ?: ""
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
                                val vpa = txn.upiId?.trim().orEmpty()
                                val ladder = if (UpiValidator.isValidUpiId(vpa)) {
                                    UpiIntentBuilder.buildFallbackLaunchLadder(
                                        receiverUpiId = vpa,
                                        receiverName = txn.merchantName ?: txn.title,
                                        amountPaise = txn.amountPaise,
                                        note = txn.description.ifBlank { txn.title },
                                        targetPackage = state.selectedTargetPackage
                                    )
                                } else emptyList()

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
                                        upiActivityLauncher.launch(chooserIntent)
                                    } catch (e: ActivityNotFoundException) {
                                        UpiDiagnostics.logLaunchException(state.selectedTargetPackage, e)
                                        viewModel.handleUpiAppUnavailable(txnId)
                                        qrFallbackTarget = txn
                                    } catch (e: SecurityException) {
                                        UpiDiagnostics.logLaunchException(state.selectedTargetPackage, e)
                                        viewModel.handleUpiAppUnavailable(txnId)
                                        qrFallbackTarget = txn
                                    }
                                }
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
                                    text = txn.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = AppTheme.colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${txn.merchantName ?: txn.upiId ?: ""} • ${txn.reconciliationSource ?: "Confirmed"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppTheme.colors.textSecondary
                                )
                                val utr = txn.upiReferenceNumber ?: txn.referenceNumber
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
                                text = CurrencyUtils.formatPaiseToRupees(txn.amountPaise),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = EmeraldMint
                            )
                        }
                    }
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

    qrFallbackTarget?.let { target ->
        val qrUri = remember(target.id, target.upiId, target.amountPaise) {
            target.upiId?.trim()?.takeIf { UpiValidator.isValidUpiId(it) }?.let { vpa ->
                UpiQrCodeGenerator.buildSettlementQrUri(
                    receiverUpiId = vpa,
                    receiverName = target.merchantName ?: target.title,
                    amountPaise = target.amountPaise,
                    note = target.description.ifBlank { target.title },
                    transactionRef = ""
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
                        text = "Enterprise apps like IRCTC use NPCI-whitelisted merchant payment gateways. For direct P2P/shop payments from personal apps, GPay/PhonePe/BHIM often block raw deep-link intents for security — use Share QR to UPI App, Save QR, or Copy UPI ID + Open App instead. RupeeFlow still auto-confirms when your bank SMS/email arrives.",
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
                            Text("Share to App", style = MaterialTheme.typography.labelSmall, maxLines = 1)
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
                                if (savedUri != null) "QR saved to Pictures/RupeeFlow (scan in UPI app)" else "Could not save QR",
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
    if (showReviewBeforeLaunch) {
        val reviewUpi = state.recipientUpiId.trim()
        val reviewName = state.recipientName.trim()
        val reviewPaise = CurrencyUtils.parseInputToPaiseOrNull(state.amountInput) ?: 0L
        val reviewNote = state.description.trim().ifBlank { state.paymentTitle.trim().ifBlank { "Payment" } }
        val selectedAppName = installedUpiApps.find { it.packageName == state.selectedTargetPackage }?.appName
            ?: "System UPI Chooser"

        AlertDialog(
            onDismissRequest = { showReviewBeforeLaunch = false },
            title = { Text("Review UPI Payment", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Recipient:", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                        Text(reviewName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = AppTheme.colors.textPrimary)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("UPI ID:", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                        Text(reviewUpi, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = AppTheme.colors.primaryAccent)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Amount:", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                        Text(CurrencyUtils.formatPaiseToRupees(reviewPaise), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = EmeraldMint)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Note:", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                        Text(reviewNote, style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("App:", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                        Text(selectedAppName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = AppTheme.colors.textPrimary)
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "You will authorize the payment and enter your UPI PIN inside the external UPI app. Expense is confirmed only after bank SMS/email verification.",
                        style = MaterialTheme.typography.labelSmall,
                        color = AppTheme.colors.textSecondary
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showReviewBeforeLaunch = false
                        viewModel.validateAndInitiatePayment { result ->
                            val ladder = UpiIntentBuilder.buildFallbackLaunchLadder(
                                receiverUpiId = reviewUpi,
                                receiverName = reviewName,
                                amountPaise = reviewPaise,
                                note = reviewNote,
                                targetPackage = state.selectedTargetPackage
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
                                viewModel.handleUpiAppUnavailable(result.transactionId)
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldMint, contentColor = Color.White)
                ) {
                    Text("Proceed to Pay", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showReviewBeforeLaunch = false }) {
                    Text("Edit Details")
                }
            }
        )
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
