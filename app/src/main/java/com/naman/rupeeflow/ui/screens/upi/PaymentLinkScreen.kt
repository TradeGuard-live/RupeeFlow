package com.naman.rupeeflow.ui.screens.upi

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.naman.rupeeflow.RupeeFlowApplication
import com.naman.rupeeflow.domain.util.CurrencyUtils
import com.naman.rupeeflow.ui.components.RupeeFlowCard
import com.naman.rupeeflow.ui.theme.AmberGold
import com.naman.rupeeflow.ui.theme.AppTheme
import com.naman.rupeeflow.ui.theme.CoralRed
import com.naman.rupeeflow.ui.theme.EmeraldMint
import com.naman.rupeeflow.upi.PaymentLinkManager
import com.naman.rupeeflow.upi.UpiDiagnostics
import com.naman.rupeeflow.upi.UpiIntentBuilder
import com.naman.rupeeflow.upi.UpiQrCodeGenerator
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaymentLinkScreen(
    rawLinkUrl: String,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val app = context.applicationContext as? RupeeFlowApplication

    val parsed = remember(rawLinkUrl) {
        PaymentLinkManager.parsePaymentLink(Uri.parse(rawLinkUrl))
    }

    var launchStatus by remember { mutableStateOf<String?>(null) }
    var showQrFallback by remember { mutableStateOf(false) }

    LaunchedEffect(parsed?.requestId) {
        if (parsed != null && app != null) {
            scope.launch {
                runCatching {
                    val repo = app.appContainer.paymentRequestRepository
                    val existing = repo.getByRequestId(parsed.requestId)
                    if (existing != null) {
                        // Opening link records openedAt ONLY — never settles payment.
                        repo.markOpened(parsed.requestId)
                    }
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("UPI Payment Link", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = AppTheme.colors.background,
                    titleContentColor = AppTheme.colors.textPrimary
                )
            )
        },
        containerColor = AppTheme.colors.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (parsed == null) {
                RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = CoralRed, modifier = Modifier.size(40.dp))
                        Text("Invalid Payment Link", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = CoralRed)
                        Text(
                            "This payment link is invalid, malformed, or missing required UPI details.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppTheme.colors.textSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                val expired = parsed.isExpired()

                RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = parsed.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.textPrimary
                        )
                        if (parsed.description.isNotBlank() && parsed.description != parsed.title) {
                            Text(
                                text = parsed.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = AppTheme.colors.textSecondary,
                                textAlign = TextAlign.Center
                            )
                        }
                        Text(
                            text = CurrencyUtils.formatPaiseToRupees(parsed.amountPaise),
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = EmeraldMint
                        )
                        HorizontalDivider(color = AppTheme.colors.divider)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Receiver", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                            Text(parsed.receiverName, fontWeight = FontWeight.SemiBold, color = AppTheme.colors.textPrimary)
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("UPI ID", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                            Text(parsed.receiverUpiId, fontWeight = FontWeight.SemiBold, color = AppTheme.colors.primaryAccent)
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Request ID", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                            Text(parsed.requestId, style = MaterialTheme.typography.labelSmall, color = AppTheme.colors.textTertiary)
                        }
                    }
                }

                if (expired) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = CoralRed.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, CoralRed.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "This payment link has expired. Ask the requester for a fresh payment link.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CoralRed,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                } else {
                    Text(
                        "Confirm the recipient and amount with the sender before paying. This link does not verify the sender's identity.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textSecondary
                    )
                    Button(
                        onClick = {
                            if (parsed.isExpired()) {
                                launchStatus = "This payment link has expired. Ask for a fresh link."
                                return@Button
                            }
                            val ladder = UpiIntentBuilder.buildFallbackLaunchLadder(
                                receiverUpiId = parsed.receiverUpiId,
                                receiverName = parsed.receiverName,
                                amountPaise = parsed.amountPaise,
                                note = parsed.description.ifBlank { parsed.title },
                                targetPackage = null
                            )
                            var launched = false
                            for (candidate in ladder) {
                                if (!UpiIntentBuilder.isIntentResolvable(context, candidate.intent) &&
                                    candidate.targetPackage != null
                                ) {
                                    continue
                                }
                                try {
                                    context.startActivity(
                                        android.content.Intent.createChooser(candidate.intent, "Pay using UPI")
                                    )
                                    UpiDiagnostics.logFallbackAttempt(candidate.strategy.name, null, "LAUNCHED_FROM_LINK")
                                    launchStatus = "UPI app opened. Opening a link does not confirm payment; RupeeFlow verifies only after bank SMS/email arrives."
                                    launched = true
                                    break
                                } catch (e: ActivityNotFoundException) {
                                    UpiDiagnostics.logLaunchException(null, e)
                                } catch (e: SecurityException) {
                                    UpiDiagnostics.logLaunchException(null, e)
                                }
                            }
                            if (!launched) {
                                showQrFallback = true
                                launchStatus = "No UPI app could open the link directly. Use the QR code or Copy UPI ID below."
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldMint, contentColor = Color.White)
                    ) {
                        Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Pay using UPI", fontWeight = FontWeight.Bold)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText("UPI ID", parsed.receiverUpiId))
                                Toast.makeText(context, "Copied UPI ID: ${parsed.receiverUpiId}", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Copy UPI ID")
                        }
                        OutlinedButton(
                            onClick = { showQrFallback = !showQrFallback },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.QrCode, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (showQrFallback) "Hide QR" else "QR Fallback")
                        }
                    }

                    if (showQrFallback) {
                        val qrBitmap = remember(parsed) {
                            runCatching {
                                val uri = UpiQrCodeGenerator.buildSettlementQrUri(
                                    receiverUpiId = parsed.receiverUpiId,
                                    receiverName = parsed.receiverName,
                                    amountPaise = parsed.amountPaise,
                                    note = parsed.description.ifBlank { parsed.title },
                                    transactionRef = ""
                                )
                                UpiQrCodeGenerator.generateQrBitmap(uri, 460)
                            }.getOrNull()
                        }
                        if (qrBitmap != null) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = Color.White,
                                border = BorderStroke(1.dp, AppTheme.colors.cardBorder)
                            ) {
                                Image(
                                    bitmap = qrBitmap.asImageBitmap(),
                                    contentDescription = "UPI QR Fallback",
                                    modifier = Modifier.size(210.dp).padding(12.dp)
                                )
                            }
                        }
                    }
                }

                if (launchStatus != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AmberGold.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, AmberGold.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = launchStatus!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = AppTheme.colors.textPrimary,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
        }
    }
}
