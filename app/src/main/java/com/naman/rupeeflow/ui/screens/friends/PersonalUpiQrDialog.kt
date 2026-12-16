package com.naman.rupeeflow.ui.screens.friends

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.naman.rupeeflow.data.repository.SettlementRepository
import com.naman.rupeeflow.domain.model.*
import com.naman.rupeeflow.domain.util.CurrencyUtils
import com.naman.rupeeflow.ui.components.rupeeFlowTextFieldColors
import com.naman.rupeeflow.ui.theme.*
import com.naman.rupeeflow.upi.UpiQrCodeGenerator
import com.naman.rupeeflow.upi.UpiSettlementManager
import com.naman.rupeeflow.upi.UpiValidator
import kotlinx.coroutines.delay

@Composable
fun PersonalUpiQrDialog(
    friend: Friend,
    personalUpiId: String?,
    personalUpiName: String?,
    initialAmountPaise: Long = 0L,
    totalOutstandingPaise: Long = 0L,
    upiSettlementManager: UpiSettlementManager? = null,
    settlementRepository: SettlementRepository? = null,
    onSavePersonalUpi: (upiId: String, name: String?) -> Unit,
    onMarkAsReceived: (Settlement) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var isConfiguringUpi by remember { mutableStateOf(personalUpiId.isNullOrBlank()) }

    var upiInput by remember(personalUpiId) { mutableStateOf(personalUpiId ?: "") }
    var nameInput by remember(personalUpiName) { mutableStateOf(personalUpiName ?: "") }
    var upiError by remember { mutableStateOf<String?>(null) }

    // Settlement amount state (Bug 3 fix: editable with separate original and remaining values)
    val defaultTargetPaise = if (initialAmountPaise > 0L) initialAmountPaise else totalOutstandingPaise
    var amountInput by remember(defaultTargetPaise) {
        mutableStateOf(
            if (defaultTargetPaise > 0L) CurrencyUtils.formatPaiseToRupees(defaultTargetPaise, includeSymbol = false) else ""
        )
    }
    val currentAmountPaise = remember(amountInput) {
        CurrencyUtils.parseInputToPaise(amountInput)
    }

    var currentRef by remember { mutableStateOf(UpiQrCodeGenerator.generateQrReference()) }
    var isOpenAmount by remember { mutableStateOf(false) }
    var linkNoteInput by remember { mutableStateOf("RupeeFlow settlement from ${friend.name}") }
    var showConfirmReceiveDialog by remember { mutableStateOf(false) }
    var isProcessingMark by remember { mutableStateOf(false) }
    var noUpiAppWarning by remember { mutableStateOf<String?>(null) }

    // Real-time automatic reconciliation state (Bug 2 fix)
    var activePendingSettlementId by remember { mutableStateOf<Long?>(null) }
    var reconciledSettlement by remember { mutableStateOf<Settlement?>(null) }
    var autoCloseJobStarted by remember { mutableStateOf(false) }

    // Initiate or update pending settlement session in Room (only when a fixed positive amount is set)
    LaunchedEffect(friend.id, personalUpiId, currentAmountPaise, currentRef, isOpenAmount) {
        if (!personalUpiId.isNullOrBlank() && !isOpenAmount && currentAmountPaise > 0L && upiSettlementManager != null) {
            try {
                val currentId = activePendingSettlementId
                if (currentId == null) {
                    val sId = upiSettlementManager.initiateQrSettlement(
                        friend = friend,
                        amountPaise = currentAmountPaise,
                        isPayingFriend = false, // Friend is paying Me
                        qrReference = currentRef,
                        note = linkNoteInput.trim().ifBlank { "RupeeFlow QR settlement from ${friend.name}" }
                    )
                    activePendingSettlementId = sId
                } else {
                    upiSettlementManager.updatePendingSettlementAmount(
                        settlementId = currentId,
                        newAmountPaise = currentAmountPaise,
                        newQrReference = currentRef
                    )
                }
            } catch (_: Exception) {}
        }
    }

    // Observe active pending settlement for real-time bank SMS reconciliation
    LaunchedEffect(activePendingSettlementId, settlementRepository) {
        val sId = activePendingSettlementId ?: return@LaunchedEffect
        val repo = settlementRepository ?: return@LaunchedEffect
        repo.getSettlementByIdFlow(sId).collect { settlement ->
            if (settlement?.upiPaymentStatus == SettlementPaymentStatus.SUCCESS) {
                reconciledSettlement = settlement
                if (!autoCloseJobStarted) {
                    autoCloseJobStarted = true
                    delay(1200L)
                    onDismiss()
                }
            }
        }
    }

    // ✅ Single-source native UPI payment URI shared identically by QR code, Copy Link, Share Link & Pay Using UPI
    val nativePaymentUri = remember(personalUpiId, personalUpiName, currentAmountPaise, isOpenAmount, linkNoteInput) {
        if (!personalUpiId.isNullOrBlank() && (isOpenAmount || currentAmountPaise > 0L)) {
            try {
                UpiQrCodeGenerator.buildNativePaymentLinkUri(
                    receiverUpiId = personalUpiId,
                    receiverName = personalUpiName ?: "RupeeFlow User",
                    amountPaise = if (isOpenAmount) null else currentAmountPaise,
                    note = linkNoteInput
                )
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }

    val qrBitmap: Bitmap? = remember(nativePaymentUri) {
        nativePaymentUri?.let { uri ->
            try {
                UpiQrCodeGenerator.generateQrBitmap(uri, 512)
            } catch (_: Exception) {
                null
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .padding(vertical = 12.dp),
            shape = RoundedCornerShape(24.dp),
            color = AppTheme.colors.surfaceElevated,
            border = BorderStroke(1.dp, AppTheme.colors.cardBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isConfiguringUpi) "Personal UPI Setup" else "UPI Settlement QR",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.textPrimary
                        )
                        Text(
                            text = "Payment request for ${friend.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppTheme.colors.textSecondary
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = AppTheme.colors.textSecondary
                        )
                    }
                }

                // If UPI is missing or user requested reconfiguration
                if (isConfiguringUpi) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = AppTheme.colors.surface,
                            border = BorderStroke(1.dp, AppTheme.colors.divider)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Info,
                                    contentDescription = null,
                                    tint = AppTheme.colors.primaryAccent,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "Enter your personal UPI ID (VPA) to generate offline QR payment requests. RupeeFlow will never ask for your PIN, bank password, or OTP.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppTheme.colors.textSecondary
                                )
                            }
                        }

                        OutlinedTextField(
                            value = upiInput,
                            onValueChange = {
                                upiInput = it
                                val trimmed = it.trim()
                                upiError = if (trimmed.isNotBlank() && !UpiValidator.isValidUpiId(trimmed)) {
                                    "Invalid UPI ID format (e.g. name@bank)"
                                } else {
                                    null
                                }
                            },
                            label = { Text("My UPI ID (VPA) *") },
                            placeholder = { Text("e.g. yourname@okhdfcbank") },
                            singleLine = true,
                            isError = upiError != null,
                            supportingText = {
                                if (upiError != null) {
                                    Text(upiError ?: "", color = CoralRed)
                                } else {
                                    Text("Standard personal UPI address", color = AppTheme.colors.textTertiary)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = rupeeFlowTextFieldColors(),
                            shape = RoundedCornerShape(12.dp)
                        )

                        OutlinedTextField(
                            value = nameInput,
                            onValueChange = { nameInput = it },
                            label = { Text("My UPI Display Name") },
                            placeholder = { Text("e.g. Rahul Sharma") },
                            singleLine = true,
                            supportingText = {
                                Text("Name shown to friends on their payment app", color = AppTheme.colors.textTertiary)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = rupeeFlowTextFieldColors(),
                            shape = RoundedCornerShape(12.dp)
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (!personalUpiId.isNullOrBlank()) {
                                OutlinedButton(
                                    onClick = { isConfiguringUpi = false },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text("Cancel")
                                }
                            }
                            Button(
                                onClick = {
                                    val trimmed = upiInput.trim()
                                    if (trimmed.isBlank() || !UpiValidator.isValidUpiId(trimmed)) {
                                        upiError = "Please enter a valid UPI address"
                                        return@Button
                                    }
                                    onSavePersonalUpi(trimmed, nameInput.trim().ifBlank { null })
                                    isConfiguringUpi = false
                                    Toast.makeText(context, "Personal UPI details saved", Toast.LENGTH_SHORT).show()
                                },
                                enabled = upiInput.isNotBlank() && upiError == null,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = AppTheme.colors.primaryAccent)
                            ) {
                                Text("Save & Generate QR")
                            }
                        }
                    }
                } else if (totalOutstandingPaise <= 0L && currentAmountPaise <= 0L && !isOpenAmount) {
                    // Friend owes ₹0.00: fixed-amount QR disabled unless user intentionally chooses Open Amount
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = AppTheme.colors.surface,
                        border = BorderStroke(1.dp, AppTheme.colors.divider)
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = EmeraldMint,
                                modifier = Modifier.size(48.dp)
                            )
                            Text(
                                text = "All Settled Up",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = AppTheme.colors.textPrimary
                            )
                            Text(
                                text = "${friend.name} does not currently owe you any money.",
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                color = AppTheme.colors.textSecondary
                            )
                            OutlinedButton(
                                onClick = { isOpenAmount = true },
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Create Open-Amount Request")
                            }
                            Button(
                                onClick = onDismiss,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = AppTheme.colors.primaryAccent)
                            ) {
                                Text("Close")
                            }
                        }
                    }
                } else {
                    // Active QR Code & Amount Configuration
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Real-time Reconciliation Status Banner
                        if (reconciledSettlement != null) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = EmeraldMint.copy(alpha = 0.15f),
                                border = BorderStroke(1.dp, EmeraldMint.copy(alpha = 0.5f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = EmeraldMint,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Payment Detected & Reconciled!",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = EmeraldMint
                                        )
                                        Text(
                                            text = "Received ${CurrencyUtils.formatPaiseToRupees(reconciledSettlement?.amountPaise ?: currentAmountPaise)} • Closing in a moment...",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = AppTheme.colors.textPrimary
                                        )
                                    }
                                }
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = AppTheme.colors.surfaceSecondary,
                                border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = AppTheme.colors.primaryAccent
                                    )
                                    Text(
                                        text = "Awaiting bank payment • Reconciles automatically on SMS",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = AppTheme.colors.textSecondary
                                    )
                                }
                            }
                        }

                        // Editable Settlement Amount Input & Open-Amount Toggle
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Amount Mode",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = AppTheme.colors.textSecondary
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = !isOpenAmount,
                                        onClick = { isOpenAmount = false },
                                        label = { Text("Fixed Amount") }
                                    )
                                    FilterChip(
                                        selected = isOpenAmount,
                                        onClick = { isOpenAmount = true },
                                        label = { Text("Open Amount") }
                                    )
                                }
                            }
                            if (!isOpenAmount) {
                                OutlinedTextField(
                                    value = amountInput,
                                    onValueChange = { input ->
                                        amountInput = input
                                        val parsed = CurrencyUtils.parseInputToPaise(input)
                                        if (parsed > 0L && parsed != currentAmountPaise) {
                                            currentRef = UpiQrCodeGenerator.generateQrReference()
                                        }
                                    },
                                    label = { Text("Settlement Amount") },
                                    placeholder = { Text("0.00") },
                                    prefix = { Text("₹ ", fontWeight = FontWeight.Bold) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    isError = currentAmountPaise <= 0L,
                                    supportingText = {
                                        if (currentAmountPaise <= 0L) {
                                            Text("Please enter a valid amount greater than zero", color = CoralRed)
                                        } else {
                                            Text("QR code & UPI link update immediately", color = AppTheme.colors.textTertiary)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = rupeeFlowTextFieldColors(),
                                    shape = RoundedCornerShape(14.dp)
                                )
                            } else {
                                Text(
                                    text = "Open-amount request: the payer can enter any amount in their UPI app.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AppTheme.colors.textSecondary,
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                            }

                            OutlinedTextField(
                                value = linkNoteInput,
                                onValueChange = { linkNoteInput = it },
                                label = { Text("Transaction Note / Description") },
                                placeholder = { Text("e.g. Dinner bill split") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                colors = rupeeFlowTextFieldColors(),
                                shape = RoundedCornerShape(14.dp)
                            )

                            // Quick Partial/Full Shortcuts
                            if (totalOutstandingPaise > 0L) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    AssistChip(
                                        onClick = {
                                            amountInput = CurrencyUtils.formatPaiseToRupees(totalOutstandingPaise, includeSymbol = false)
                                            currentRef = UpiQrCodeGenerator.generateQrReference()
                                        },
                                        label = { Text("Full Balance (${CurrencyUtils.formatPaiseToRupees(totalOutstandingPaise)})") }
                                    )
                                    if (totalOutstandingPaise > 200L) {
                                        AssistChip(
                                            onClick = {
                                                val half = totalOutstandingPaise / 2L
                                                amountInput = CurrencyUtils.formatPaiseToRupees(half, includeSymbol = false)
                                                currentRef = UpiQrCodeGenerator.generateQrReference()
                                            },
                                            label = { Text("50% Partial") }
                                        )
                                    }
                                }
                            }

                            // Remaining Balance Preview (Bug 3 Requirement 6)
                            if (totalOutstandingPaise > 0L && currentAmountPaise > 0L) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = when {
                                        currentAmountPaise < totalOutstandingPaise -> AppTheme.colors.surfaceSecondary
                                        currentAmountPaise == totalOutstandingPaise -> AppTheme.colors.incomeGreen.copy(alpha = 0.12f)
                                        else -> AmberGold.copy(alpha = 0.12f)
                                    },
                                    border = BorderStroke(
                                        1.dp,
                                        when {
                                            currentAmountPaise < totalOutstandingPaise -> AppTheme.colors.cardBorder
                                            currentAmountPaise == totalOutstandingPaise -> AppTheme.colors.incomeGreen.copy(alpha = 0.3f)
                                            else -> AmberGold.copy(alpha = 0.3f)
                                        }
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = when {
                                                currentAmountPaise < totalOutstandingPaise -> "Remaining balance after payment:"
                                                currentAmountPaise == totalOutstandingPaise -> "Full Settlement status:"
                                                else -> "Advance / Credit after payment:"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = AppTheme.colors.textSecondary
                                        )
                                        Text(
                                            text = when {
                                                currentAmountPaise < totalOutstandingPaise -> CurrencyUtils.formatPaiseToRupees(totalOutstandingPaise - currentAmountPaise)
                                                currentAmountPaise == totalOutstandingPaise -> "Fully Settled (₹0.00)"
                                                else -> "+${CurrencyUtils.formatPaiseToRupees(currentAmountPaise - totalOutstandingPaise)}"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = when {
                                                currentAmountPaise < totalOutstandingPaise -> AppTheme.colors.primaryAccent
                                                currentAmountPaise == totalOutstandingPaise -> AppTheme.colors.incomeGreen
                                                else -> AmberGold
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        // QR Code Card
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = Color.White,
                            shadowElevation = 3.dp,
                            border = BorderStroke(1.dp, Color(0xFFE2E8F0))
                        ) {
                            Box(
                                modifier = Modifier.padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (qrBitmap != null) {
                                    Image(
                                        bitmap = qrBitmap.asImageBitmap(),
                                        contentDescription = "Settlement QR Code",
                                        modifier = Modifier.size(220.dp)
                                    )
                                } else {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(48.dp),
                                        color = AppTheme.colors.primaryAccent
                                    )
                                }
                            }
                        }

                        // Exact Settlement Amount Display
                        Text(
                            text = if (isOpenAmount) "Open Amount" else CurrencyUtils.formatPaiseToRupees(currentAmountPaise),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = EmeraldMint
                        )

                        // Request Details & Native UPI Payment Link Card
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = AppTheme.colors.surface,
                            border = BorderStroke(1.dp, AppTheme.colors.divider)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("Receiver Name:", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                                    Text(
                                        text = personalUpiName?.takeIf { it.isNotBlank() } ?: "RupeeFlow User",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AppTheme.colors.textPrimary
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Receiver UPI ID:", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = personalUpiId ?: "",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = AppTheme.colors.primaryAccent,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        IconButton(
                                            onClick = {
                                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                clipboard?.setPrimaryClip(ClipData.newPlainText("Receiver UPI ID", personalUpiId ?: ""))
                                                Toast.makeText(context, "Receiver UPI ID copied", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier.size(24.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.ContentCopy,
                                                contentDescription = "Copy UPI ID",
                                                tint = AppTheme.colors.primaryAccent,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("Amount:", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                                    Text(
                                        text = if (isOpenAmount) "Open Amount" else CurrencyUtils.formatPaiseToRupees(currentAmountPaise),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AppTheme.colors.textPrimary
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("Note:", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                                    Text(
                                        text = linkNoteInput.trim().ifBlank { "—" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = AppTheme.colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 200.dp)
                                    )
                                }

                                if (!nativePaymentUri.isNullOrBlank()) {
                                    HorizontalDivider(color = AppTheme.colors.divider)
                                    Text(
                                        text = "Generated UPI Payment Link",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = AppTheme.colors.textSecondary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = AppTheme.colors.surfaceSecondary,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = nativePaymentUri,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = AppTheme.colors.textPrimary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(8.dp)
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Reference:", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = currentRef,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = AppTheme.colors.textTertiary
                                        )
                                        IconButton(
                                            onClick = {
                                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                clipboard?.setPrimaryClip(ClipData.newPlainText("Reference", currentRef))
                                                Toast.makeText(context, "Reference copied", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier.size(24.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.ContentCopy,
                                                contentDescription = "Copy Reference",
                                                tint = AppTheme.colors.textTertiary,
                                                modifier = Modifier.size(13.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // ✅ Native UPI Payment Link Actions: Share Link, Copy Link, Pay Using UPI, Share QR & Save QR
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = {
                                        val uri = nativePaymentUri ?: return@Button
                                        val intent = UpiQrCodeGenerator.buildShareNativePaymentLinkIntent(
                                            upiUri = uri,
                                            receiverName = personalUpiName,
                                            receiverUpiId = personalUpiId.orEmpty(),
                                            amountPaise = if (isOpenAmount) null else currentAmountPaise,
                                            note = linkNoteInput
                                        )
                                        context.startActivity(intent)
                                    },
                                    enabled = !nativePaymentUri.isNullOrBlank(),
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = AppTheme.colors.primaryAccent)
                                ) {
                                    Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Share Link", maxLines = 1)
                                }

                                OutlinedButton(
                                    onClick = {
                                        val uri = nativePaymentUri ?: return@OutlinedButton
                                        if (UpiQrCodeGenerator.copyUpiLinkToClipboard(context, uri)) {
                                            Toast.makeText(context, "UPI link copied to clipboard", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "Unable to copy UPI link", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    enabled = !nativePaymentUri.isNullOrBlank(),
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Copy Link", maxLines = 1)
                                }
                            }

                            OutlinedButton(
                                onClick = {
                                    val uri = nativePaymentUri ?: return@OutlinedButton
                                    noUpiAppWarning = null
                                    val intent = UpiQrCodeGenerator.buildPayUsingUpiIntent(context, uri)
                                    if (intent == null) {
                                        noUpiAppWarning = "No compatible UPI app found on this device. You can Copy Link or Share QR instead."
                                        Toast.makeText(context, "No compatible UPI app installed", Toast.LENGTH_SHORT).show()
                                    } else {
                                        try {
                                            context.startActivity(intent)
                                        } catch (_: ActivityNotFoundException) {
                                            noUpiAppWarning = "Unable to open a UPI application on this device. Copy Link or Share QR instead."
                                        } catch (_: Exception) {
                                            noUpiAppWarning = "Could not launch UPI app. Please copy or share the UPI link."
                                        }
                                    }
                                },
                                enabled = !nativePaymentUri.isNullOrBlank(),
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, AppTheme.colors.primaryAccent)
                            ) {
                                Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(18.dp), tint = AppTheme.colors.primaryAccent)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Pay Using UPI", fontWeight = FontWeight.SemiBold, color = AppTheme.colors.primaryAccent)
                            }

                            if (!noUpiAppWarning.isNullOrBlank()) {
                                Text(
                                    text = noUpiAppWarning!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CoralRed
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        qrBitmap?.let { bmp ->
                                            val amtStr = if (isOpenAmount) "an open amount" else CurrencyUtils.formatPaiseToRupees(currentAmountPaise)
                                            val shareText = "RupeeFlow Settlement Request: Please pay $amtStr to $personalUpiId using any UPI app (Ref: $currentRef).\nUPI Link: ${nativePaymentUri.orEmpty()}"
                                            UpiQrCodeGenerator.shareQrCode(context, bmp, shareText, currentRef)
                                        }
                                    },
                                    enabled = qrBitmap != null && !nativePaymentUri.isNullOrBlank(),
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Share QR", maxLines = 1)
                                }

                                OutlinedButton(
                                    onClick = {
                                        qrBitmap?.let { bmp ->
                                            val uri = UpiQrCodeGenerator.saveQrBitmapToStorage(context, bmp, currentRef)
                                            if (uri != null) {
                                                Toast.makeText(context, "QR saved to Pictures/RupeeFlow", Toast.LENGTH_SHORT).show()
                                            } else {
                                                Toast.makeText(context, "Failed to save QR to storage", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                    enabled = qrBitmap != null && !nativePaymentUri.isNullOrBlank(),
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Save QR", maxLines = 1)
                                }
                            }

                            Text(
                                text = "Opening a UPI app or sharing a link does not mark the payment as paid. RupeeFlow updates balances only after bank SMS/email confirmation or manual verification.",
                                style = MaterialTheme.typography.labelSmall,
                                color = AppTheme.colors.textSecondary
                            )
                        }

                        // Regenerate QR / Edit UPI Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = {
                                    currentRef = UpiQrCodeGenerator.generateQrReference()
                                    Toast.makeText(context, "Regenerated fresh QR code reference", Toast.LENGTH_SHORT).show()
                                }
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Regenerate QR", style = MaterialTheme.typography.labelMedium)
                            }

                            TextButton(
                                onClick = { isConfiguringUpi = true }
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Edit My UPI", style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        HorizontalDivider(color = AppTheme.colors.divider)

                        // Manual Confirmation Action
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Automatic Reconcile: RupeeFlow automatically records the settlement when your bank credit SMS arrives.",
                                style = MaterialTheme.typography.labelSmall,
                                color = AppTheme.colors.textSecondary
                            )

                            Button(
                                onClick = { showConfirmReceiveDialog = true },
                                enabled = !isProcessingMark && currentAmountPaise > 0L,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = EmeraldMint)
                            ) {
                                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Mark as received (${CurrencyUtils.formatPaiseToRupees(currentAmountPaise)})",
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Confirmation Prompt before recording settlement manually
    if (showConfirmReceiveDialog) {
        val confirmFormatted = CurrencyUtils.formatPaiseToRupees(currentAmountPaise)
        AlertDialog(
            onDismissRequest = { showConfirmReceiveDialog = false },
            title = {
                Text("Confirm Payment Received", fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    "Have you verified that $confirmFormatted has been credited to your bank account?\n\n" +
                    "This will record a settlement of $confirmFormatted from ${friend.name} and update their ledger balance."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmReceiveDialog = false
                        isProcessingMark = true
                        val settlement = Settlement(
                            id = activePendingSettlementId ?: 0L,
                            payerId = friend.id,
                            receiverId = null, // ME
                            amountPaise = currentAmountPaise,
                            settlementDate = System.currentTimeMillis(),
                            paymentMethod = PaymentMethod.UPI,
                            referenceNumber = currentRef,
                            notes = "Personal UPI QR Settlement from ${friend.name}",
                            isReversed = false,
                            upiPaymentStatus = SettlementPaymentStatus.SUCCESS,
                            upiVerificationStatus = SettlementVerificationStatus.MANUAL_UNVERIFIED,
                            upiTransactionRef = currentRef,
                            upiReceiverVpa = personalUpiId
                        )
                        onMarkAsReceived(settlement)
                        Toast.makeText(context, "Settlement recorded: $confirmFormatted received", Toast.LENGTH_SHORT).show()
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldMint)
                ) {
                    Text("Confirm & Settle")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showConfirmReceiveDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
