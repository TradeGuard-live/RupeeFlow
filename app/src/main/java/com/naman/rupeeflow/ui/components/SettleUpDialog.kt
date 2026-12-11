package com.naman.rupeeflow.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.naman.rupeeflow.RupeeFlowApplication
import com.naman.rupeeflow.domain.model.Friend
import com.naman.rupeeflow.domain.model.FriendBalanceStatus
import com.naman.rupeeflow.domain.model.PaymentMethod
import com.naman.rupeeflow.domain.model.Settlement
import com.naman.rupeeflow.domain.util.CurrencyUtils
import com.naman.rupeeflow.ui.theme.*
import kotlin.math.abs

@Composable
fun SettleUpDialog(
    friend: Friend,
    onDismiss: () -> Unit,
    onConfirm: (Settlement) -> Unit,
    onPayWithUpi: ((Friend, Long) -> Unit)? = null,
    onRequestPaymentQr: ((Friend, Long) -> Unit)? = null
) {
    // Default direction based on who owes whom
    val friendOwesMe = friend.status == FriendBalanceStatus.THEY_OWE_ME
    var isFriendPayingMe by remember { mutableStateOf(friendOwesMe) }

    val defaultAmount = if (friendOwesMe) friend.totalTheyOweMePaise else friend.totalIOweThemPaise
    var amountText by remember {
        mutableStateOf(if (defaultAmount > 0L) (defaultAmount / 100.0).toString() else "")
    }

    var selectedMethod by remember { mutableStateOf(PaymentMethod.UPI) }
    var notes by remember { mutableStateOf("") }
    var referenceNumber by remember { mutableStateOf("") }
    var selectedTagId by remember { mutableStateOf<Long?>(null) }
    val settleContext = LocalContext.current
    val settleTags by remember(settleContext) {
        val repo = (settleContext.applicationContext as? RupeeFlowApplication)?.appContainer?.tagRepository
        repo?.getAllTags() ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsState(initial = emptyList())

    val amountPaise = remember(amountText) { CurrencyUtils.parseInputToPaise(amountText) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = AppTheme.colors.surfaceElevated,
            border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Settle with ${friend.name}",
                        style = MaterialTheme.typography.titleLarge,
                        color = AppTheme.colors.textPrimary
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = AppTheme.colors.textSecondary)
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Direction Toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(AppTheme.colors.surfaceSecondary)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val opt1 = "${friend.name} paid Me"
                    val opt2 = "I paid ${friend.name}"

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isFriendPayingMe) AppTheme.colors.incomeGreen.copy(alpha = 0.2f) else Color.Transparent)
                            .clickable { isFriendPayingMe = true }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = opt1,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isFriendPayingMe) AppTheme.colors.incomeGreen else AppTheme.colors.textSecondary,
                            fontWeight = if (isFriendPayingMe) FontWeight.Bold else FontWeight.Normal
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (!isFriendPayingMe) CoralRed.copy(alpha = 0.2f) else Color.Transparent)
                            .clickable { isFriendPayingMe = false }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = opt2,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (!isFriendPayingMe) CoralRed else AppTheme.colors.textSecondary,
                            fontWeight = if (!isFriendPayingMe) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Amount
                AmountInputField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = "Settlement Amount"
                )

                // Real-time remaining balance preview
                if (defaultAmount > 0L && amountPaise > 0L) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = when {
                            amountPaise < defaultAmount -> AppTheme.colors.surfaceSecondary
                            amountPaise == defaultAmount -> AppTheme.colors.incomeGreen.copy(alpha = 0.12f)
                            else -> AmberGold.copy(alpha = 0.12f)
                        },
                        border = BorderStroke(
                            1.dp,
                            when {
                                amountPaise < defaultAmount -> AppTheme.colors.cardBorder
                                amountPaise == defaultAmount -> AppTheme.colors.incomeGreen.copy(alpha = 0.3f)
                                else -> AmberGold.copy(alpha = 0.3f)
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Total Outstanding:",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppTheme.colors.textSecondary
                                )
                                Text(
                                    text = CurrencyUtils.formatPaiseToRupees(defaultAmount),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AppTheme.colors.textPrimary
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = when {
                                        amountPaise < defaultAmount -> "Remaining balance after payment:"
                                        amountPaise == defaultAmount -> "Full Settlement status:"
                                        else -> "Advance / Credit after payment:"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = when {
                                        amountPaise < defaultAmount -> AppTheme.colors.textSecondary
                                        amountPaise == defaultAmount -> AppTheme.colors.incomeGreen
                                        else -> AmberGold
                                    },
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = when {
                                        amountPaise < defaultAmount -> CurrencyUtils.formatPaiseToRupees(defaultAmount - amountPaise)
                                        amountPaise == defaultAmount -> "Fully Settled (₹0.00)"
                                        else -> "+${CurrencyUtils.formatPaiseToRupees(amountPaise - defaultAmount)}"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = when {
                                        amountPaise < defaultAmount -> AppTheme.colors.primaryAccent
                                        amountPaise == defaultAmount -> AppTheme.colors.incomeGreen
                                        else -> AmberGold
                                    }
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Payment Method
                Text(
                    text = "Payment Method",
                    style = MaterialTheme.typography.labelSmall,
                    color = AppTheme.colors.textSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))
                PaymentMethodSelectorRow(
                    selectedMethod = selectedMethod,
                    onSelect = { selectedMethod = it }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Optional Reference
                OutlinedTextField(
                    value = referenceNumber,
                    onValueChange = { referenceNumber = it },
                    label = { Text("Reference / UPI UTR (Optional)", color = AppTheme.colors.textSecondary) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    colors = rupeeFlowTextFieldColors(),
                    shape = RoundedCornerShape(12.dp)
                )

                if (settleTags.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    TagSelectorSection(
                        tags = settleTags,
                        selectedTagId = selectedTagId,
                        onTagSelected = { selectedTagId = it }
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Recipient UPI ID or Phone info when user is paying friend
                if (!isFriendPayingMe && (!friend.upiId.isNullOrBlank() || !friend.phoneNumber.isNullOrBlank())) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AppTheme.colors.surfaceSecondary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.AccountBalanceWallet,
                                contentDescription = null,
                                tint = AppTheme.colors.primaryAccent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (!friend.upiId.isNullOrBlank()) {
                                    "Recipient UPI: ${friend.upiId}"
                                } else {
                                    "Recipient Phone: ${friend.phoneNumber} (PhonePe / BHIM ready)"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = AppTheme.colors.textPrimary
                            )
                        }
                    }
                }

                // Direct UPI / Phone Payment Button
                if (!isFriendPayingMe && onPayWithUpi != null) {
                    Button(
                        onClick = {
                            if (amountPaise > 0L) {
                                onPayWithUpi(friend, amountPaise)
                                onDismiss()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EmeraldMint,
                            contentColor = Color.White
                        ),
                        enabled = amountPaise > 0L
                    ) {
                        Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (!friend.phoneNumber.isNullOrBlank()) "Pay with UPI / Phone Number" else "Pay with UPI",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                // Request Payment (QR) Button
                if (isFriendPayingMe && onRequestPaymentQr != null) {
                    Button(
                        onClick = {
                            if (amountPaise > 0L) {
                                onRequestPaymentQr(friend, amountPaise)
                                onDismiss()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EmeraldMint,
                            contentColor = Color.White
                        ),
                        enabled = amountPaise > 0L
                    ) {
                        Icon(Icons.Default.QrCode, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Request Payment (QR)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                // Submit Button
                Button(
                    onClick = {
                        if (amountPaise <= 0L) return@Button
                        val settlement = Settlement(
                            payerId = if (isFriendPayingMe) friend.id else null,
                            receiverId = if (isFriendPayingMe) null else friend.id,
                            amountPaise = amountPaise,
                            settlementDate = System.currentTimeMillis(),
                            paymentMethod = selectedMethod,
                            referenceNumber = referenceNumber.takeIf { it.isNotBlank() },
                            notes = notes.takeIf { it.isNotBlank() },
                            tagId = selectedTagId
                        )
                        onConfirm(settlement)
                        onDismiss()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isFriendPayingMe) AppTheme.colors.incomeGreen else AppTheme.colors.primaryAccent,
                        contentColor = Color.White
                    ),
                    enabled = amountPaise > 0L
                ) {
                    Text(
                        text = "Record Settlement",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
