package com.naman.rupeeflow.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.naman.rupeeflow.domain.ledger.LedgerCalculator
import com.naman.rupeeflow.domain.matching.MerchantNormalizer
import com.naman.rupeeflow.domain.model.*
import com.naman.rupeeflow.domain.util.CurrencyUtils
import com.naman.rupeeflow.domain.util.DateTimeUtils
import com.naman.rupeeflow.ui.theme.*
import com.naman.rupeeflow.voice.ui.VoiceAssistantSheet
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.roundToLong

enum class SheetEntryType {
    EXPENSE,
    INCOME,
    SETTLEMENT
}

data class ItemWiseEntryState(
    val tempId: Long = System.currentTimeMillis() + (1..9999).random(),
    val name: String = "",
    val quantity: Int = 1,
    val unitPriceRupees: String = "",
    val assignedParticipantIds: Set<Long?> = emptySet()
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FastAddExpenseSheet(
    categories: List<Category>,
    friends: List<Friend>,
    groups: List<FriendGroup> = emptyList(),
    expenseGroups: List<ExpenseGroup> = emptyList(),
    onCreateExpenseGroup: ((String) -> Unit)? = null,
    onDismiss: () -> Unit,
    onSave: (Transaction) -> Unit,
    onSaveSettlement: ((Settlement) -> Unit)? = null,
    onPayWithUpi: ((Friend, Long) -> Unit)? = null,
    initialAmountPaise: Long? = null,
    initialTitle: String? = null,
    initialMerchant: String? = null,
    initialUpiReferenceNumber: String? = null,
    initialType: TransactionType? = null,
    initialPaymentMethod: PaymentMethod? = null,
    initialPendingId: Long? = null,
    onPendingResolved: ((Long) -> Unit)? = null,
    initialCategory: Category? = null,
    suggestedFromPrevious: Boolean = false,
    originalDetectedMerchant: String? = null,
    initialSource: TransactionSource? = null,
    initialSourcePackage: String? = null,
    initialLocation: TransactionLocation? = null,
    onSearchMerchantLocation: (suspend (String) -> TransactionLocation?)? = null,
    onSearchMerchantCategory: (suspend (String) -> Category?)? = null,
    initialDateMillis: Long? = null,
    initialExpenseGroupId: Long? = null,
    lockToExpenseGroup: Boolean = false,
    tags: List<com.naman.rupeeflow.domain.model.Tag> = emptyList(),
    initialTagId: Long? = null
) {
    val sheetTagContext = androidx.compose.ui.platform.LocalContext.current
    val resolvedFlowTags by remember(sheetTagContext) {
        val repo = (sheetTagContext.applicationContext as? com.naman.rupeeflow.RupeeFlowApplication)?.appContainer?.tagRepository
        repo?.getAllTags() ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsState(initial = emptyList())
    val effectiveTags = if (tags.isNotEmpty()) tags else resolvedFlowTags
    var selectedTagId by rememberSaveable { mutableStateOf(initialTagId) }
    // Mode: Expense, Income, or Settlement (rememberSaveable survives recreation)
    var selectedEntryType by rememberSaveable {
        mutableStateOf(
            when (initialType) {
                TransactionType.INCOME -> SheetEntryType.INCOME
                else -> SheetEntryType.EXPENSE
            }
        )
    }

    // Form inputs preserved across biometric prompt, camera, and picker
    var selectedDateTimeMillis by rememberSaveable {
        mutableStateOf(initialDateMillis ?: System.currentTimeMillis())
    }
    var title by rememberSaveable { mutableStateOf(initialTitle ?: "") }
    var merchantName by rememberSaveable {
        mutableStateOf(initialMerchant ?: originalDetectedMerchant ?: "")
    }
    var upiReferenceNumber by rememberSaveable {
        mutableStateOf(initialUpiReferenceNumber ?: "")
    }
    var isSpreadExpense by rememberSaveable { mutableStateOf(false) }
    var spreadStartDateMillis by rememberSaveable {
        mutableStateOf(initialDateMillis ?: System.currentTimeMillis())
    }
    var spreadDurationDays by rememberSaveable { mutableStateOf(5) }
    var description by rememberSaveable { mutableStateOf("") }
    var amountText by rememberSaveable {
        mutableStateOf(
            if (initialAmountPaise != null && initialAmountPaise > 0L) {
                (initialAmountPaise / 100.0).toString()
            } else ""
        )
    }
    var selectedCategory by remember { mutableStateOf(initialCategory ?: categories.firstOrNull()) }
    var isSuggestedActive by remember { mutableStateOf(suggestedFromPrevious) }
    var userManuallySelectedCategory by rememberSaveable { mutableStateOf(false) }
    var selectedPaymentMethod by rememberSaveable { mutableStateOf(initialPaymentMethod ?: PaymentMethod.UPI) }
    var selectedPayerId by rememberSaveable { mutableStateOf<Long?>(null) } // null = Me
    val initialGroup = remember(initialExpenseGroupId, expenseGroups) {
        if (initialExpenseGroupId != null) expenseGroups.firstOrNull { it.id == initialExpenseGroupId } else null
    }
    var selectedExpenseGroup by remember { mutableStateOf<ExpenseGroup?>(initialGroup) }

    // Automatic category learning & selection when entering store / merchant name
    LaunchedEffect(merchantName, title) {
        if (userManuallySelectedCategory) return@LaunchedEffect
        val storeQuery = merchantName.trim().ifBlank { title.trim() }
        if (storeQuery.length >= 2 && onSearchMerchantCategory != null) {
            kotlinx.coroutines.delay(150)
            val suggestedCat = onSearchMerchantCategory(storeQuery)
            if (suggestedCat != null && !userManuallySelectedCategory) {
                selectedCategory = suggestedCat
                isSuggestedActive = true
            }
        }
    }

    // Location state & merchant location memory
    var attachedLocation by remember { mutableStateOf<TransactionLocation?>(initialLocation) }
    var merchantSuggestion by remember { mutableStateOf<TransactionLocation?>(null) }

    LaunchedEffect(merchantName) {
        val merchant = merchantName.trim().ifBlank { originalDetectedMerchant?.trim() ?: "" }
        if (merchant.isNotBlank() && attachedLocation == null && onSearchMerchantLocation != null) {
            merchantSuggestion = onSearchMerchantLocation(merchant)
        }
    }

    // Settlement state
    var selectedSettlementFriend by remember { mutableStateOf<Friend?>(friends.firstOrNull()) }
    var isFriendPayingMe by remember {
        mutableStateOf(
            if (selectedSettlementFriend != null) {
                selectedSettlementFriend!!.status == FriendBalanceStatus.THEY_OWE_ME
            } else true
        )
    }
    var settlementRefNumber by rememberSaveable { mutableStateOf(initialUpiReferenceNumber ?: "") }

    val defaultGroupFriendIds = remember(initialGroup, friends) {
        if (initialGroup != null && initialGroup.memberFriendIds.isNotEmpty()) {
            initialGroup.memberFriendIds.filter { mId -> friends.any { it.id == mId } }.toSet()
        } else {
            setOf()
        }
    }

    // Splitting state
    var isSplitEnabled by rememberSaveable { mutableStateOf(initialExpenseGroupId != null) }
    var isMeIncluded by rememberSaveable { mutableStateOf(true) }
    var selectedFriendIds by remember { mutableStateOf(defaultGroupFriendIds) }
    var selectedGroupFilterId by remember { mutableStateOf<Long?>(null) }
    var splitMethod by rememberSaveable { mutableStateOf(SplitMethod.EQUAL) }
    var customRupeeInputs by remember { mutableStateOf(mapOf<Long?, String>()) } // null = Me
    var percentageInputs by remember { mutableStateOf(mapOf<Long?, String>()) } // null = Me
    var itemEntries by remember {
        mutableStateOf(
            listOf(
                ItemWiseEntryState(
                    name = "Item 1",
                    quantity = 1,
                    unitPriceRupees = "",
                    assignedParticipantIds = if (isMeIncluded) setOf(null) else emptySet()
                )
            )
        )
    }
    var deliveryFeeRupees by remember { mutableStateOf("") }
    // Bill attachment path preserved across biometric prompt, camera, and picker
    var billImagePath by rememberSaveable { mutableStateOf<String?>(null) }
    var showVoiceSheet by remember { mutableStateOf(false) }

    val amountPaise = remember(amountText) { CurrencyUtils.parseInputToPaise(amountText) }

    // Participant IDs list (Me included only if isMeIncluded == true)
    val allParticipantIds: List<Long?> = remember(isMeIncluded, selectedFriendIds) {
        val list = mutableListOf<Long?>()
        if (isMeIncluded) list.add(null)
        list.addAll(selectedFriendIds)
        list
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = AppTheme.colors.surfaceElevated,
        dragHandle = { BottomSheetDefaults.DragHandle(color = AppTheme.colors.cardBorder) },
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 36.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when (selectedEntryType) {
                        SheetEntryType.EXPENSE -> "Add Expense"
                        SheetEntryType.INCOME -> "Add Income"
                        SheetEntryType.SETTLEMENT -> "Add Settlement"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = AppTheme.colors.textPrimary
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { showVoiceSheet = true }) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = "Voice Assistant",
                            tint = AppTheme.colors.primaryAccent
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(imageVector = Icons.Default.Close, contentDescription = "Close", tint = AppTheme.colors.textSecondary)
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (isSuggestedActive) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AppTheme.colors.accentContainer,
                    border = BorderStroke(1.dp, AppTheme.colors.primaryAccent.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Suggested from previous expense",
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.primaryAccent,
                            fontWeight = FontWeight.SemiBold
                        )
                        TextButton(
                            onClick = {
                                selectedCategory = initialCategory ?: categories.firstOrNull()
                                isSuggestedActive = false
                                userManuallySelectedCategory = false
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text(
                                text = "Undo",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = AppTheme.colors.primaryAccent
                            )
                        }
                    }
                }
            }

            // Entry Type Selector Row (Expense | Income | Settlement) - Removed Transfer / Added Settlement
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AppTheme.colors.surfaceSecondary)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    SheetEntryType.EXPENSE to "Expense",
                    SheetEntryType.INCOME to "Income",
                    SheetEntryType.SETTLEMENT to "Settlement"
                ).forEach { (type, label) ->
                    val isSelected = selectedEntryType == type
                    val activeColor = when (type) {
                        SheetEntryType.EXPENSE -> CoralRed
                        SheetEntryType.INCOME -> AppTheme.colors.incomeGreen
                        SheetEntryType.SETTLEMENT -> AppTheme.colors.primaryAccent
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSelected) activeColor.copy(alpha = 0.2f) else Color.Transparent)
                            .clickable { selectedEntryType = type }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) activeColor else AppTheme.colors.textSecondary,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // ==================== SETTLEMENT SECTION ====================
            if (selectedEntryType == SheetEntryType.SETTLEMENT) {
                if (friends.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No friends added yet. Please add a friend from the Friends tab to record a settlement.",
                            color = AppTheme.colors.textSecondary,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                } else {
                    // Friend Selector
                    Text(
                        text = "Select Friend",
                        style = MaterialTheme.typography.labelSmall,
                        color = AppTheme.colors.textSecondary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        friends.forEach { friend ->
                            val isSelected = selectedSettlementFriend?.id == friend.id
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = if (isSelected) AppTheme.colors.accentContainer else AppTheme.colors.cardBackground,
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) AppTheme.colors.primaryAccent else AppTheme.colors.cardBorder
                                ),
                                modifier = Modifier.clickable {
                                    selectedSettlementFriend = friend
                                    isFriendPayingMe = friend.status == FriendBalanceStatus.THEY_OWE_ME
                                }
                            ) {
                                Text(
                                    text = friend.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSelected) AppTheme.colors.primaryAccent else AppTheme.colors.textSecondary,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Direction Toggle
                    selectedSettlementFriend?.let { friend ->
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

                        // Outstanding balance quick fill helper
                        val friendBal = if (friend.status == FriendBalanceStatus.THEY_OWE_ME) friend.totalTheyOweMePaise else friend.totalIOweThemPaise
                        if (friendBal > 0L) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (friend.status == FriendBalanceStatus.THEY_OWE_ME) "${friend.name} owes you ${CurrencyUtils.formatPaiseToRupees(friendBal)}"
                                    else "You owe ${friend.name} ${CurrencyUtils.formatPaiseToRupees(friendBal)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (friend.status == FriendBalanceStatus.THEY_OWE_ME) AppTheme.colors.incomeGreen else CoralRed
                                )
                                TextButton(
                                    onClick = { amountText = (friendBal / 100.0).toString() },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text("Fill Total", style = MaterialTheme.typography.labelSmall, color = AppTheme.colors.primaryAccent)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Custom Amount Input
                    AmountInputField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        label = "Settlement Amount (Custom)"
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Payment Method
                    Text(
                        text = "Payment Method",
                        style = MaterialTheme.typography.labelSmall,
                        color = AppTheme.colors.textSecondary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    PaymentMethodSelectorRow(
                        selectedMethod = selectedPaymentMethod,
                        onSelect = { selectedPaymentMethod = it }
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Notes / Reference Number
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("Settlement Notes (Optional)", color = AppTheme.colors.textSecondary) },
                        placeholder = { Text("e.g. Cleared dinner bill, Google Pay settlement", color = AppTheme.colors.textMuted) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        colors = rupeeFlowTextFieldColors(),
                        shape = RoundedCornerShape(16.dp)
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = settlementRefNumber,
                        onValueChange = { settlementRefNumber = it },
                        label = { Text("Reference / UPI Transaction ID (Optional)", color = AppTheme.colors.textSecondary) },
                        placeholder = { Text("e.g. 12-digit UTR ref no.", color = AppTheme.colors.textMuted) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        colors = rupeeFlowTextFieldColors(),
                        shape = RoundedCornerShape(16.dp)
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    // Recipient UPI ID info when user is paying friend
                    if (!isFriendPayingMe && selectedSettlementFriend != null && !selectedSettlementFriend!!.upiId.isNullOrBlank()) {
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
                                    text = "Recipient UPI: ${selectedSettlementFriend!!.upiId}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppTheme.colors.textPrimary
                                )
                            }
                        }
                    }

                    // Direct UPI Payment Button
                    if (!isFriendPayingMe && selectedSettlementFriend != null && onPayWithUpi != null) {
                        Button(
                            onClick = {
                                val targetFriend = selectedSettlementFriend ?: return@Button
                                if (amountPaise <= 0L) return@Button
                                onPayWithUpi(targetFriend, amountPaise)
                                onDismiss()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = EmeraldMint,
                                contentColor = Color.White
                            ),
                            enabled = amountPaise > 0L && selectedSettlementFriend != null
                        ) {
                            Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Pay with UPI",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    // Save Settlement Button
                    Button(
                        onClick = {
                            val targetFriend = selectedSettlementFriend ?: return@Button
                            if (amountPaise <= 0L) return@Button

                            val settlement = Settlement(
                                payerId = if (isFriendPayingMe) targetFriend.id else null,
                                receiverId = if (isFriendPayingMe) null else targetFriend.id,
                                amountPaise = amountPaise,
                                settlementDate = System.currentTimeMillis(),
                                paymentMethod = selectedPaymentMethod,
                                referenceNumber = settlementRefNumber.trim().ifBlank { null } ?: initialUpiReferenceNumber?.trim()?.ifBlank { null },
                                upiTransactionRef = settlementRefNumber.trim().ifBlank { null } ?: initialUpiReferenceNumber?.trim()?.ifBlank { null },
                                notes = description.trim().ifBlank { null },
                                isReversed = false,
                                tagId = selectedTagId
                            )
                            onSaveSettlement?.invoke(settlement)
                            if (initialPendingId != null) {
                                onPendingResolved?.invoke(initialPendingId)
                            }
                            onDismiss()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AppTheme.colors.primaryAccent,
                            contentColor = Color.White
                        ),
                        enabled = amountPaise > 0L && selectedSettlementFriend != null
                    ) {
                        Text(
                            text = "Save Settlement",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // ==================== EXPENSE / INCOME SECTION ====================
            if (selectedEntryType != SheetEntryType.SETTLEMENT) {
                // Amount Input
                AmountInputField(
                    value = amountText,
                    onValueChange = { amountText = it }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Title
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title / Description", color = AppTheme.colors.textSecondary) },
                    placeholder = { Text("e.g. Dinner with friends, Weekly groceries", color = AppTheme.colors.textMuted) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    colors = rupeeFlowTextFieldColors(),
                    shape = RoundedCornerShape(16.dp)
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Dedicated Merchant Field
                OutlinedTextField(
                    value = merchantName,
                    onValueChange = { merchantName = it },
                    label = { Text("Merchant / Store (Optional)", color = AppTheme.colors.textSecondary) },
                    placeholder = { Text("e.g. Domino's, Swiggy, Amazon", color = AppTheme.colors.textMuted) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    colors = rupeeFlowTextFieldColors(),
                    shape = RoundedCornerShape(16.dp)
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Dedicated UPI Reference Number / UTR Field
                OutlinedTextField(
                    value = upiReferenceNumber,
                    onValueChange = { upiReferenceNumber = it },
                    label = { Text("UPI Reference Number / UTR (Optional)", color = AppTheme.colors.textSecondary) },
                    placeholder = { Text("e.g. 12-digit UTR ref no.", color = AppTheme.colors.textMuted) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    colors = rupeeFlowTextFieldColors(),
                    shape = RoundedCornerShape(16.dp)
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Description / Notes Field
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description / Notes (Optional)", color = AppTheme.colors.textSecondary) },
                    placeholder = { Text("Add extra details, itemized breakdown, or notes...", color = AppTheme.colors.textMuted) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4,
                    colors = rupeeFlowTextFieldColors(),
                    shape = RoundedCornerShape(16.dp)
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Category Selector
                Text(
                    text = "Category",
                    style = MaterialTheme.typography.labelSmall,
                    color = AppTheme.colors.textSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))
                CategorySelectorRow(
                    categories = categories,
                    selectedCategory = selectedCategory,
                    onSelect = {
                        selectedCategory = it
                        userManuallySelectedCategory = true
                        isSuggestedActive = false
                    }
                )

                Spacer(modifier = Modifier.height(14.dp))

                // ✅ Primary Spending Tag selector
                TagSelectorSection(
                    tags = effectiveTags,
                    selectedTagId = selectedTagId,
                    onTagSelected = { selectedTagId = it }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Expense Group / Trip Selector
                ExpenseGroupSelector(
                    expenseGroups = expenseGroups,
                    selectedExpenseGroupId = selectedExpenseGroup?.id,
                    selectedExpenseGroupName = selectedExpenseGroup?.name,
                    enabled = !lockToExpenseGroup,
                    onSelectGroup = { selectedExpenseGroup = it },
                    onCreateNewGroup = { newName ->
                        onCreateExpenseGroup?.invoke(newName)
                    }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Transaction Date
                val sheetContext = androidx.compose.ui.platform.LocalContext.current
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Date",
                        style = MaterialTheme.typography.labelSmall,
                        color = AppTheme.colors.textSecondary
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = AppTheme.colors.surfaceElevated,
                        border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
                        modifier = Modifier.clickable {
                            val cal = Calendar.getInstance().apply { timeInMillis = selectedDateTimeMillis }
                            android.app.DatePickerDialog(
                                sheetContext,
                                { _, y, m, d ->
                                    val updated = Calendar.getInstance().apply {
                                        timeInMillis = selectedDateTimeMillis
                                        set(Calendar.YEAR, y)
                                        set(Calendar.MONTH, m)
                                        set(Calendar.DAY_OF_MONTH, d)
                                    }
                                    selectedDateTimeMillis = updated.timeInMillis
                                },
                                cal.get(Calendar.YEAR),
                                cal.get(Calendar.MONTH),
                                cal.get(Calendar.DAY_OF_MONTH)
                            ).show()
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CalendarToday,
                                contentDescription = null,
                                tint = AppTheme.colors.primaryAccent,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = DateTimeUtils.formatDate(selectedDateTimeMillis, "dd MMM yyyy"),
                                style = MaterialTheme.typography.labelSmall,
                                color = AppTheme.colors.textPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Expense Duration Spreading Section (Only for Expenses)
                if (selectedEntryType == SheetEntryType.EXPENSE) {
                    ExpenseSpreadingSection(
                        isSpreadEnabled = isSpreadExpense,
                        onSpreadEnabledChange = { enabled ->
                            isSpreadExpense = enabled
                            if (enabled) {
                                spreadStartDateMillis = selectedDateTimeMillis
                            }
                        },
                        startDateMillis = spreadStartDateMillis,
                        onStartDateChange = { newStart ->
                            spreadStartDateMillis = newStart
                            selectedDateTimeMillis = newStart
                        },
                        durationDays = spreadDurationDays,
                        onDurationDaysChange = { spreadDurationDays = it },
                        amountPaise = amountPaise
                    )

                    Spacer(modifier = Modifier.height(16.dp))
                }

                // Payment Method
                Text(
                    text = "Payment Method",
                    style = MaterialTheme.typography.labelSmall,
                    color = AppTheme.colors.textSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))
                PaymentMethodSelectorRow(
                    selectedMethod = selectedPaymentMethod,
                    onSelect = { selectedPaymentMethod = it }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Bill / Receipt Photo Attachment
                BillAttachmentSection(
                    billImagePath = billImagePath,
                    onImageSelected = { billImagePath = it }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Paid By Dropdown (Single-selection with default = Me)
                if (selectedEntryType == SheetEntryType.EXPENSE) {
                    PayerDropdownSelector(
                        friends = friends,
                        selectedPayerId = selectedPayerId,
                        onPayerSelect = { selectedPayerId = it }
                    )

                    Spacer(modifier = Modifier.height(20.dp))
                }

                // Split with Friends Section (Only when friends exist)
                if (selectedEntryType == SheetEntryType.EXPENSE && friends.isNotEmpty()) {
                    RupeeFlowCard(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = if (isSplitEnabled) AppTheme.colors.primaryAccent.copy(alpha = 0.5f) else AppTheme.colors.cardBorder
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Split with Friends",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = AppTheme.colors.textPrimary
                                )
                                Text(
                                    text = if (isMeIncluded) "Your personal share will be counted in spendings"
                                    else "You are excluded; full amount owed by friends",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AppTheme.colors.textSecondary
                                )
                            }
                            Switch(
                                checked = isSplitEnabled,
                                onCheckedChange = { isSplitEnabled = it },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = AppTheme.colors.primaryAccent,
                                    checkedTrackColor = AppTheme.colors.accentContainer
                                )
                            )
                        }

                        if (isSplitEnabled) {
                            Spacer(modifier = Modifier.height(16.dp))

                            // Group-First Split Participant Selector
                            GroupFirstFriendSelector(
                                groups = groups,
                                allFriends = friends,
                                selectedGroupId = selectedGroupFilterId,
                                onGroupSelect = { selectedGroupFilterId = it },
                                isMultiSelect = true,
                                selectedFriendIds = selectedFriendIds,
                                onSelectionChange = { selectedFriendIds = it },
                                includeMe = isMeIncluded,
                                onIncludeMeChange = { isMeIncluded = it },
                                totalPaise = amountPaise
                            )

                            if (allParticipantIds.isNotEmpty()) {
                                // Split Method Tabs (Equal, Percentage, Custom Rupee)
                                Spacer(modifier = Modifier.height(14.dp))
                                Text(
                                    text = "Split Method",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppTheme.colors.textSecondary
                                )
                                Spacer(modifier = Modifier.height(6.dp))

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(AppTheme.colors.surfaceSecondary)
                                        .padding(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    listOf(
                                        SplitMethod.EQUAL to "Equal (=)",
                                        SplitMethod.PERCENTAGE to "Percentage (%)",
                                        SplitMethod.EXACT_AMOUNT to "Custom ₹",
                                        SplitMethod.ITEM_WISE to "By Items"
                                    ).forEach { (method, label) ->
                                        val isSelected = splitMethod == method
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (isSelected) AppTheme.colors.primaryAccent.copy(alpha = 0.2f) else Color.Transparent)
                                                .clickable { splitMethod = method }
                                                .padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = label,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isSelected) AppTheme.colors.primaryAccent else AppTheme.colors.textSecondary,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(16.dp))

                                // 1. EQUAL SPLIT BREAKDOWN
                                if (splitMethod == SplitMethod.EQUAL) {
                                    val totalParticipants = allParticipantIds.size
                                    val shares = if (amountPaise > 0L && totalParticipants > 0) {
                                        LedgerCalculator.calculateEqualSplit(amountPaise, totalParticipants)
                                    } else {
                                        List(totalParticipants) { 0L }
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = AppTheme.colors.surfaceSecondary,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Text(
                                                text = "Equal Split (${totalParticipants} participants" + (if (!isMeIncluded) ", excluding you" else "") + ")",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = AppTheme.colors.incomeGreen,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Spacer(modifier = Modifier.height(6.dp))
                                            allParticipantIds.forEachIndexed { idx, pId ->
                                                val pName = if (pId == null) "Me (Your Expense)" else friends.firstOrNull { it.id == pId }?.name ?: "Friend"
                                                val pShare = shares.getOrElse(idx) { 0L }
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(vertical = 3.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    Text(pName, style = MaterialTheme.typography.bodyMedium, color = if (pId == null) AppTheme.colors.textPrimary else AppTheme.colors.textSecondary)
                                                    Text(
                                                        CurrencyUtils.formatPaiseToRupees(pShare),
                                                        style = MaterialTheme.typography.titleSmall,
                                                        color = if (pId == null) AppTheme.colors.incomeGreen else AppTheme.colors.primaryAccent
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // 2. PERCENTAGE SPLIT BREAKDOWN
                                if (splitMethod == SplitMethod.PERCENTAGE) {
                                    val totalPct = allParticipantIds.sumOf { pId ->
                                        percentageInputs[pId]?.toDoubleOrNull() ?: 0.0
                                    }
                                    val pctDiff = 100.0 - totalPct
                                    val isPctValid = abs(pctDiff) < 0.1

                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        allParticipantIds.forEach { pId ->
                                            val pName = if (pId == null) "Me (You)" else friends.firstOrNull { it.id == pId }?.name ?: "Friend"
                                            val currentPctStr = percentageInputs[pId] ?: ""
                                            val currentPct = currentPctStr.toDoubleOrNull() ?: 0.0
                                            val calculatedPaise = if (amountPaise > 0L) {
                                                ((amountPaise * currentPct) / 100.0).roundToLong()
                                            } else 0L

                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(pName, style = MaterialTheme.typography.bodyMedium, color = AppTheme.colors.textPrimary)
                                                    Text(
                                                        CurrencyUtils.formatPaiseToRupees(calculatedPaise),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = if (pId == null) AppTheme.colors.incomeGreen else AppTheme.colors.primaryAccent
                                                    )
                                                }

                                                OutlinedTextField(
                                                    value = currentPctStr,
                                                    onValueChange = { input ->
                                                        val filtered = input.filter { it.isDigit() || it == '.' }
                                                        percentageInputs = percentageInputs + (pId to filtered)
                                                    },
                                                    trailingIcon = { Text("%", color = AppTheme.colors.textSecondary, fontSize = 12.sp) },
                                                    singleLine = true,
                                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                                    modifier = Modifier.width(110.dp),
                                                    shape = RoundedCornerShape(10.dp),
                                                    colors = rupeeFlowTextFieldColors()
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = if (isPctValid) {
                                                    "Total: 100% ✓"
                                                } else if (pctDiff > 0) {
                                                    "Total: ${String.format("%.1f", totalPct)}% (${String.format("%.1f", pctDiff)}% left)"
                                                } else {
                                                    "Total: ${String.format("%.1f", totalPct)}% (Exceeds by ${String.format("%.1f", -pctDiff)}%)"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isPctValid) AppTheme.colors.incomeGreen else if (pctDiff > 0) AmberGold else CoralRed,
                                                fontWeight = FontWeight.Bold
                                            )

                                            if (!isPctValid && pctDiff > 0 && isMeIncluded) {
                                                TextButton(
                                                    onClick = {
                                                        val myCurrent = percentageInputs[null]?.toDoubleOrNull() ?: 0.0
                                                        val newMyPct = String.format(java.util.Locale.US, "%.1f", myCurrent + pctDiff)
                                                        percentageInputs = percentageInputs + (null to newMyPct)
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                                ) {
                                                    Text("Remaining % to Me", style = MaterialTheme.typography.labelSmall, color = AppTheme.colors.primaryAccent)
                                                }
                                            }
                                        }
                                    }
                                }

                                // 3. CUSTOM RUPEE SPLIT BREAKDOWN
                                if (splitMethod == SplitMethod.EXACT_AMOUNT) {
                                    val sumEnteredPaise = allParticipantIds.sumOf { pId ->
                                        CurrencyUtils.parseInputToPaise(customRupeeInputs[pId] ?: "")
                                    }
                                    val diffPaise = amountPaise - sumEnteredPaise
                                    val isExactMatched = diffPaise == 0L && amountPaise > 0L

                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        allParticipantIds.forEach { pId ->
                                            val pName = if (pId == null) "Me (You)" else friends.firstOrNull { it.id == pId }?.name ?: "Friend"
                                            val currentRupeeStr = customRupeeInputs[pId] ?: ""

                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = pName,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = AppTheme.colors.textPrimary,
                                                    modifier = Modifier.weight(1f)
                                                )

                                                OutlinedTextField(
                                                    value = currentRupeeStr,
                                                    onValueChange = { input ->
                                                        val filtered = input.filter { it.isDigit() || it == '.' }
                                                        customRupeeInputs = customRupeeInputs + (pId to filtered)
                                                    },
                                                    leadingIcon = { Text("₹", color = AppTheme.colors.primaryAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold) },
                                                    placeholder = { Text("0.00", color = AppTheme.colors.textMuted) },
                                                    singleLine = true,
                                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                                    modifier = Modifier.width(135.dp),
                                                    shape = RoundedCornerShape(10.dp),
                                                    colors = rupeeFlowTextFieldColors()
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = if (isExactMatched) {
                                                    "Total matched: ${CurrencyUtils.formatPaiseToRupees(amountPaise)} ✓"
                                                } else if (diffPaise > 0) {
                                                    "${CurrencyUtils.formatPaiseToRupees(diffPaise)} remaining to assign"
                                                } else {
                                                    "Exceeds total by ${CurrencyUtils.formatPaiseToRupees(-diffPaise)}"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isExactMatched) AppTheme.colors.incomeGreen else if (diffPaise > 0) AmberGold else CoralRed,
                                                fontWeight = FontWeight.Bold
                                            )

                                            if (diffPaise > 0 && isMeIncluded) {
                                                TextButton(
                                                    onClick = {
                                                        val myCurrentPaise = CurrencyUtils.parseInputToPaise(customRupeeInputs[null] ?: "")
                                                        val newMyPaise = myCurrentPaise + diffPaise
                                                        val formattedRupees = CurrencyUtils.formatPaiseToRupees(newMyPaise, includeSymbol = false)
                                                        customRupeeInputs = customRupeeInputs + (null to formattedRupees)
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                                ) {
                                                    Text("Remaining ₹ to Me", style = MaterialTheme.typography.labelSmall, color = AppTheme.colors.primaryAccent)
                                                }
                                            }
                                        }
                                    }
                                }

                                // 4. ITEM-WISE EXPENSE SPLIT BREAKDOWN
                                if (splitMethod == SplitMethod.ITEM_WISE) {
                                    val itemsTotalPaise = itemEntries.sumOf {
                                        it.quantity.coerceAtLeast(1) * CurrencyUtils.parseInputToPaise(it.unitPriceRupees)
                                    }

                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        itemEntries.forEachIndexed { itemIdx, itemEntry ->
                                            val itemTotalPaise = itemEntry.quantity.coerceAtLeast(1) * CurrencyUtils.parseInputToPaise(itemEntry.unitPriceRupees)
                                            val assignedCount = itemEntry.assignedParticipantIds.size
                                            val perPersonEstimate = if (assignedCount > 0 && itemTotalPaise > 0L) {
                                                itemTotalPaise / assignedCount
                                            } else 0L

                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = AppTheme.colors.surfaceSecondary,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Column(modifier = Modifier.padding(12.dp)) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(
                                                            text = "Item #${itemIdx + 1}",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = AppTheme.colors.primaryAccent,
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                        if (itemEntries.size > 1) {
                                                            IconButton(
                                                                onClick = {
                                                                    itemEntries = itemEntries.toMutableList().apply { removeAt(itemIdx) }
                                                                },
                                                                modifier = Modifier.size(24.dp)
                                                            ) {
                                                                Icon(
                                                                    imageVector = Icons.Default.Close,
                                                                    contentDescription = "Remove Item",
                                                                    tint = CoralRed,
                                                                    modifier = Modifier.size(16.dp)
                                                                )
                                                            }
                                                        }
                                                    }

                                                    Spacer(modifier = Modifier.height(4.dp))

                                                    OutlinedTextField(
                                                        value = itemEntry.name,
                                                        onValueChange = { newName ->
                                                            itemEntries = itemEntries.toMutableList().apply {
                                                                this[itemIdx] = itemEntry.copy(name = newName)
                                                            }
                                                        },
                                                        placeholder = { Text("Item name (e.g. Pizza, Drinks)", color = AppTheme.colors.textMuted, fontSize = 13.sp) },
                                                        singleLine = true,
                                                        modifier = Modifier.fillMaxWidth(),
                                                        shape = RoundedCornerShape(10.dp),
                                                        colors = rupeeFlowTextFieldColors()
                                                    )

                                                    Spacer(modifier = Modifier.height(8.dp))

                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        // Quantity Selector (- / +)
                                                        Row(
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            modifier = Modifier
                                                                .clip(RoundedCornerShape(8.dp))
                                                                .background(AppTheme.colors.surfaceElevated)
                                                                .padding(horizontal = 4.dp, vertical = 2.dp)
                                                        ) {
                                                            IconButton(
                                                                onClick = {
                                                                    if (itemEntry.quantity > 1) {
                                                                        itemEntries = itemEntries.toMutableList().apply {
                                                                            this[itemIdx] = itemEntry.copy(quantity = itemEntry.quantity - 1)
                                                                        }
                                                                    }
                                                                },
                                                                modifier = Modifier.size(28.dp)
                                                            ) {
                                                                Text("−", fontWeight = FontWeight.Bold, color = AppTheme.colors.textPrimary)
                                                            }
                                                            Text(
                                                                text = "${itemEntry.quantity}",
                                                                style = MaterialTheme.typography.bodyMedium,
                                                                fontWeight = FontWeight.Bold,
                                                                color = AppTheme.colors.textPrimary,
                                                                modifier = Modifier.padding(horizontal = 6.dp)
                                                            )
                                                            IconButton(
                                                                onClick = {
                                                                    itemEntries = itemEntries.toMutableList().apply {
                                                                        this[itemIdx] = itemEntry.copy(quantity = itemEntry.quantity + 1)
                                                                    }
                                                                },
                                                                modifier = Modifier.size(28.dp)
                                                            ) {
                                                                Text("+", fontWeight = FontWeight.Bold, color = AppTheme.colors.textPrimary)
                                                            }
                                                        }

                                                        // Unit Price Input
                                                        OutlinedTextField(
                                                            value = itemEntry.unitPriceRupees,
                                                            onValueChange = { priceInput ->
                                                                val filtered = priceInput.filter { it.isDigit() || it == '.' }
                                                                itemEntries = itemEntries.toMutableList().apply {
                                                                    this[itemIdx] = itemEntry.copy(unitPriceRupees = filtered)
                                                                }
                                                            },
                                                            leadingIcon = { Text("₹", color = AppTheme.colors.primaryAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold) },
                                                            placeholder = { Text("0.00", color = AppTheme.colors.textMuted) },
                                                            singleLine = true,
                                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                                            modifier = Modifier.weight(1f),
                                                            shape = RoundedCornerShape(10.dp),
                                                            colors = rupeeFlowTextFieldColors()
                                                        )

                                                        // Item Total
                                                        Column(horizontalAlignment = Alignment.End) {
                                                            Text(
                                                                text = CurrencyUtils.formatPaiseToRupees(itemTotalPaise),
                                                                style = MaterialTheme.typography.titleSmall,
                                                                fontWeight = FontWeight.Bold,
                                                                color = AppTheme.colors.textPrimary
                                                            )
                                                            if (assignedCount > 1 && perPersonEstimate > 0L) {
                                                                Text(
                                                                    text = "~${CurrencyUtils.formatPaiseToRupees(perPersonEstimate)}/ea",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = AppTheme.colors.incomeGreen
                                                                )
                                                            }
                                                        }
                                                    }

                                                    Spacer(modifier = Modifier.height(8.dp))

                                                    // Assigned Participants Selector
                                                    Text(
                                                        text = "Assigned to:",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = AppTheme.colors.textSecondary
                                                    )
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .horizontalScroll(rememberScrollState()),
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        allParticipantIds.forEach { pId ->
                                                            val isAssigned = itemEntry.assignedParticipantIds.contains(pId)
                                                            val pName = if (pId == null) "Me" else friends.firstOrNull { it.id == pId }?.name ?: "Friend"
                                                            Surface(
                                                                shape = RoundedCornerShape(8.dp),
                                                                color = if (isAssigned) AppTheme.colors.primaryAccent.copy(alpha = 0.2f) else AppTheme.colors.surfaceElevated,
                                                                border = BorderStroke(1.dp, if (isAssigned) AppTheme.colors.primaryAccent else AppTheme.colors.cardBorder),
                                                                modifier = Modifier
                                                                    .clip(RoundedCornerShape(8.dp))
                                                                    .clickable {
                                                                        val updatedSet = if (isAssigned) {
                                                                            itemEntry.assignedParticipantIds - pId
                                                                        } else {
                                                                            itemEntry.assignedParticipantIds + pId
                                                                        }
                                                                        itemEntries = itemEntries.toMutableList().apply {
                                                                            this[itemIdx] = itemEntry.copy(assignedParticipantIds = updatedSet)
                                                                        }
                                                                    }
                                                            ) {
                                                                Text(
                                                                    text = if (isAssigned) "✓ $pName" else pName,
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = if (isAssigned) AppTheme.colors.primaryAccent else AppTheme.colors.textSecondary,
                                                                    fontWeight = if (isAssigned) FontWeight.Bold else FontWeight.Normal,
                                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        // Add Item Button
                                        OutlinedButton(
                                            onClick = {
                                                itemEntries = itemEntries + ItemWiseEntryState(
                                                    name = "Item ${itemEntries.size + 1}",
                                                    quantity = 1,
                                                    unitPriceRupees = "",
                                                    assignedParticipantIds = if (isMeIncluded) setOf(null) else emptySet()
                                                )
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, AppTheme.colors.primaryAccent.copy(alpha = 0.5f))
                                        ) {
                                            Text("+ Add Another Item", color = AppTheme.colors.primaryAccent, fontWeight = FontWeight.SemiBold)
                                        }

                                        // Handling Fee / Delivery Fees Option
                                        val includedParticipantIds = allParticipantIds.filter { pId ->
                                            itemEntries.any { it.assignedParticipantIds.contains(pId) }
                                        }.ifEmpty { allParticipantIds }
                                        val deliveryFeePaise = CurrencyUtils.parseInputToPaise(deliveryFeeRupees)
                                        val feeSplits = if (deliveryFeePaise > 0L && includedParticipantIds.isNotEmpty()) {
                                            LedgerCalculator.calculateEqualSplit(deliveryFeePaise, includedParticipantIds.size)
                                        } else emptyList()
                                        val feeShareByParticipant = includedParticipantIds.mapIndexed { idx, pId ->
                                            pId to feeSplits.getOrElse(idx) { 0L }
                                        }.toMap()

                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = AppTheme.colors.surfaceSecondary,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = "Delivery / Handling Fee",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = AppTheme.colors.primaryAccent,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    if (deliveryFeePaise > 0L && includedParticipantIds.isNotEmpty()) {
                                                        Text(
                                                            text = "+${CurrencyUtils.formatPaiseToRupees(deliveryFeePaise / includedParticipantIds.size)}/person",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = AppTheme.colors.incomeGreen,
                                                            fontWeight = FontWeight.SemiBold
                                                        )
                                                    }
                                                }

                                                Spacer(modifier = Modifier.height(4.dp))
                                                Text(
                                                    text = "Evenly spread across all ${includedParticipantIds.size} member${if (includedParticipantIds.size != 1) "s" else ""} included in this expense",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = AppTheme.colors.textSecondary,
                                                    fontSize = 11.sp
                                                )

                                                Spacer(modifier = Modifier.height(8.dp))
                                                OutlinedTextField(
                                                    value = deliveryFeeRupees,
                                                    onValueChange = { priceInput ->
                                                        deliveryFeeRupees = priceInput.filter { it.isDigit() || it == '.' }
                                                    },
                                                    leadingIcon = { Text("₹", color = AppTheme.colors.primaryAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold) },
                                                    placeholder = { Text("0.00 (optional delivery / handling fee)", color = AppTheme.colors.textMuted, fontSize = 13.sp) },
                                                    singleLine = true,
                                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                                    modifier = Modifier.fillMaxWidth(),
                                                    shape = RoundedCornerShape(10.dp),
                                                    colors = rupeeFlowTextFieldColors()
                                                )
                                            }
                                        }

                                        // Summary of calculated participant shares
                                        val tempShares = mutableMapOf<Long?, Long>()
                                        allParticipantIds.forEach { tempShares[it] = 0L }
                                        itemEntries.forEach { itm ->
                                            val total = itm.quantity.coerceAtLeast(1) * CurrencyUtils.parseInputToPaise(itm.unitPriceRupees)
                                            val assigned = itm.assignedParticipantIds.toList()
                                            if (assigned.isNotEmpty() && total > 0L) {
                                                val splits = LedgerCalculator.calculateEqualSplit(total, assigned.size)
                                                assigned.forEachIndexed { i, pId ->
                                                    tempShares[pId] = (tempShares[pId] ?: 0L) + splits[i]
                                                }
                                            }
                                        }
                                        // Spread delivery fee to participating members
                                        feeShareByParticipant.forEach { (pId, feeShare) ->
                                            tempShares[pId] = (tempShares[pId] ?: 0L) + feeShare
                                        }

                                        val finalCalculatedTotalPaise = itemsTotalPaise + deliveryFeePaise

                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = AppTheme.colors.surfaceSecondary,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    Text(
                                                        text = "Calculated Total: ${CurrencyUtils.formatPaiseToRupees(finalCalculatedTotalPaise)}",
                                                        style = MaterialTheme.typography.titleSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = AppTheme.colors.textPrimary
                                                    )
                                                    Text(
                                                        text = if (deliveryFeePaise > 0L) "${itemEntries.size} items + Fee" else "${itemEntries.size} items",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = AppTheme.colors.textSecondary
                                                    )
                                                }
                                                Spacer(modifier = Modifier.height(6.dp))
                                                allParticipantIds.forEach { pId ->
                                                    val pName = if (pId == null) "Me (Your Share)" else friends.firstOrNull { it.id == pId }?.name ?: "Friend"
                                                    val share = tempShares[pId] ?: 0L
                                                    val personFee = feeShareByParticipant[pId] ?: 0L
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = 2.dp),
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Column {
                                                            Text(pName, style = MaterialTheme.typography.bodySmall, color = if (pId == null) AppTheme.colors.textPrimary else AppTheme.colors.textSecondary)
                                                            if (personFee > 0L) {
                                                                Text(
                                                                    text = "incl. ${CurrencyUtils.formatPaiseToRupees(personFee)} fee",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = AppTheme.colors.textMuted,
                                                                    fontSize = 10.sp
                                                                )
                                                            }
                                                        }
                                                        Text(
                                                            CurrencyUtils.formatPaiseToRupees(share),
                                                            style = MaterialTheme.typography.bodySmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = if (share > 0L) (if (pId == null) AppTheme.colors.incomeGreen else AppTheme.colors.primaryAccent) else AppTheme.colors.textMuted
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Location Picker (Offline GPS, Coordinates, Maps Link, Merchant Memory)
                TransactionLocationPicker(
                    location = attachedLocation,
                    onLocationChanged = { attachedLocation = it },
                    merchantSuggestion = merchantSuggestion,
                    merchantName = merchantName.trim().ifBlank { originalDetectedMerchant },
                    onApplyMerchantSuggestion = {
                        attachedLocation = merchantSuggestion?.copy(locationSource = LocationSource.HISTORICAL_LOCATION_SUGGESTION)
                        merchantSuggestion = null
                    },
                    onDismissMerchantSuggestion = { merchantSuggestion = null }
                )

                Spacer(modifier = Modifier.height(24.dp))

                // Validation Check for Split
                val isSplitValid = remember(isSplitEnabled, allParticipantIds, splitMethod, amountPaise, percentageInputs, customRupeeInputs, itemEntries) {
                    if (!isSplitEnabled || allParticipantIds.isEmpty()) {
                        true
                    } else when (splitMethod) {
                        SplitMethod.EQUAL -> true
                        SplitMethod.PERCENTAGE -> {
                            val totalPct = allParticipantIds.sumOf { percentageInputs[it]?.toDoubleOrNull() ?: 0.0 }
                            abs(totalPct - 100.0) <= 0.5
                        }
                        SplitMethod.EXACT_AMOUNT, SplitMethod.CUSTOM -> {
                            val sumPaise = allParticipantIds.sumOf { CurrencyUtils.parseInputToPaise(customRupeeInputs[it] ?: "") }
                            sumPaise == amountPaise
                        }
                        SplitMethod.SHARES -> true
                        SplitMethod.ITEM_WISE -> {
                            val itemsTotalPaise = itemEntries.sumOf {
                                it.quantity.coerceAtLeast(1) * CurrencyUtils.parseInputToPaise(it.unitPriceRupees)
                            }
                            val deliveryFeePaise = CurrencyUtils.parseInputToPaise(deliveryFeeRupees)
                            itemEntries.isNotEmpty() &&
                            (itemsTotalPaise + deliveryFeePaise) > 0L &&
                            itemEntries.all { it.name.isNotBlank() && CurrencyUtils.parseInputToPaise(it.unitPriceRupees) > 0L && it.assignedParticipantIds.isNotEmpty() }
                        }
                    }
                }

                if (!isSplitValid && isSplitEnabled && allParticipantIds.isNotEmpty()) {
                    Text(
                        text = when (splitMethod) {
                            SplitMethod.PERCENTAGE -> "Please adjust percentages so the total equals 100%."
                            SplitMethod.ITEM_WISE -> "Please ensure all items have a name, unit price, and at least one assigned participant."
                            else -> "Please ensure the sum of participant shares strictly equals the total bill."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = AmberGold,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }

                val deliveryFeePaise = if (isSplitEnabled && splitMethod == SplitMethod.ITEM_WISE) CurrencyUtils.parseInputToPaise(deliveryFeeRupees) else 0L
                val itemsTotalPaise = if (isSplitEnabled && splitMethod == SplitMethod.ITEM_WISE) {
                    itemEntries.sumOf { it.quantity.coerceAtLeast(1) * CurrencyUtils.parseInputToPaise(it.unitPriceRupees) }
                } else 0L
                val effectiveAmountPaise = if (isSplitEnabled && splitMethod == SplitMethod.ITEM_WISE && (itemsTotalPaise + deliveryFeePaise) > 0L) (itemsTotalPaise + deliveryFeePaise) else amountPaise

                // Save Button
                Button(
                    onClick = {
                        if (effectiveAmountPaise <= 0L || !isSplitValid) return@Button
                        val finalTitle = title.ifBlank { selectedCategory?.name ?: (if (selectedEntryType == SheetEntryType.INCOME) "Income" else "Expense") }
                        val categoryId = selectedCategory?.id ?: 1L

                        // Build participants
                        val participants = mutableListOf<TransactionParticipant>()
                        val domainItems = mutableListOf<TransactionItem>()

                        if (isSplitEnabled && allParticipantIds.isNotEmpty()) {
                            when (splitMethod) {
                                SplitMethod.EQUAL -> {
                                    val shares = LedgerCalculator.calculateEqualSplit(effectiveAmountPaise, allParticipantIds.size)
                                    val pct = if (allParticipantIds.isNotEmpty()) 100.0 / allParticipantIds.size else 0.0
                                    allParticipantIds.forEachIndexed { index, pId ->
                                        val pName = if (pId == null) "Me" else friends.firstOrNull { it.id == pId }?.name ?: "Friend"
                                        participants.add(
                                            TransactionParticipant(
                                                friendId = pId,
                                                friendName = pName,
                                                shareAmountPaise = shares.getOrElse(index) { 0L },
                                                percentage = pct,
                                                splitMethod = SplitMethod.EQUAL
                                            )
                                        )
                                    }
                                }
                                SplitMethod.PERCENTAGE -> {
                                    val pcts = allParticipantIds.map { percentageInputs[it]?.toDoubleOrNull() ?: 0.0 }
                                    val shares = LedgerCalculator.calculatePercentageSplit(effectiveAmountPaise, pcts)
                                    allParticipantIds.forEachIndexed { index, pId ->
                                        val pName = if (pId == null) "Me" else friends.firstOrNull { it.id == pId }?.name ?: "Friend"
                                        participants.add(
                                            TransactionParticipant(
                                                friendId = pId,
                                                friendName = pName,
                                                shareAmountPaise = shares.getOrElse(index) { 0L },
                                                percentage = pcts.getOrElse(index) { 0.0 },
                                                splitMethod = SplitMethod.PERCENTAGE
                                            )
                                        )
                                    }
                                }
                                SplitMethod.EXACT_AMOUNT, SplitMethod.CUSTOM -> {
                                    allParticipantIds.forEach { pId ->
                                        val pName = if (pId == null) "Me" else friends.firstOrNull { it.id == pId }?.name ?: "Friend"
                                        val sharePaise = CurrencyUtils.parseInputToPaise(customRupeeInputs[pId] ?: "")
                                        val pct = if (effectiveAmountPaise > 0L) (sharePaise.toDouble() / effectiveAmountPaise.toDouble()) * 100.0 else 0.0
                                        participants.add(
                                            TransactionParticipant(
                                                friendId = pId,
                                                friendName = pName,
                                                shareAmountPaise = sharePaise,
                                                percentage = pct,
                                                splitMethod = splitMethod
                                            )
                                        )
                                    }
                                }
                                SplitMethod.SHARES -> {
                                    val weights = allParticipantIds.map { 1 }
                                    val shares = LedgerCalculator.calculateSharesSplit(effectiveAmountPaise, weights)
                                    val pct = if (allParticipantIds.isNotEmpty()) 100.0 / allParticipantIds.size else 0.0
                                    allParticipantIds.forEachIndexed { index, pId ->
                                        val pName = if (pId == null) "Me" else friends.firstOrNull { it.id == pId }?.name ?: "Friend"
                                        participants.add(
                                            TransactionParticipant(
                                                friendId = pId,
                                                friendName = pName,
                                                shareAmountPaise = shares.getOrElse(index) { 0L },
                                                percentage = pct,
                                                splitMethod = SplitMethod.SHARES
                                            )
                                        )
                                    }
                                }
                                SplitMethod.ITEM_WISE -> {
                                    val deliveryFeePaise = CurrencyUtils.parseInputToPaise(deliveryFeeRupees)
                                    val includedParticipantIds = allParticipantIds.filter { pId ->
                                        itemEntries.any { it.assignedParticipantIds.contains(pId) }
                                    }.ifEmpty { allParticipantIds }
                                    val feeSplits = if (deliveryFeePaise > 0L && includedParticipantIds.isNotEmpty()) {
                                        LedgerCalculator.calculateEqualSplit(deliveryFeePaise, includedParticipantIds.size)
                                    } else emptyList()
                                    val feeShareByParticipant = includedParticipantIds.mapIndexed { idx, pId ->
                                        pId to feeSplits.getOrElse(idx) { 0L }
                                    }.toMap()

                                    val participantSharesMap = mutableMapOf<Long?, Long>()
                                    allParticipantIds.forEach { participantSharesMap[it] = 0L }

                                    itemEntries.forEach { itemEntry ->
                                        val itemTotal = itemEntry.quantity.coerceAtLeast(1) * CurrencyUtils.parseInputToPaise(itemEntry.unitPriceRupees)
                                        val assignedList = itemEntry.assignedParticipantIds.toList()
                                        val itemSplits = if (assignedList.isNotEmpty() && itemTotal > 0L) {
                                            LedgerCalculator.calculateEqualSplit(itemTotal, assignedList.size)
                                        } else emptyList()

                                        val allocs = assignedList.mapIndexed { idx, pId ->
                                            val share = itemSplits.getOrElse(idx) { 0L }
                                            participantSharesMap[pId] = (participantSharesMap[pId] ?: 0L) + share
                                            ItemAllocation(
                                                id = 0L,
                                                itemId = 0L,
                                                transactionId = 0L,
                                                friendId = pId,
                                                allocatedAmountPaise = share
                                            )
                                        }

                                        domainItems.add(
                                            TransactionItem(
                                                id = 0L,
                                                transactionId = 0L,
                                                name = itemEntry.name.trim().ifBlank { "Item" },
                                                quantity = itemEntry.quantity.coerceAtLeast(1),
                                                unitPricePaise = CurrencyUtils.parseInputToPaise(itemEntry.unitPriceRupees),
                                                totalAmountPaise = itemTotal,
                                                allocations = allocs
                                            )
                                        )
                                    }

                                    // If delivery & handling fee was entered, add as a transaction item and include allocations
                                    if (deliveryFeePaise > 0L && includedParticipantIds.isNotEmpty()) {
                                        val feeAllocs = includedParticipantIds.mapIndexed { idx, pId ->
                                            ItemAllocation(
                                                id = 0L,
                                                itemId = 0L,
                                                transactionId = 0L,
                                                friendId = pId,
                                                allocatedAmountPaise = feeSplits.getOrElse(idx) { 0L }
                                            )
                                        }
                                        domainItems.add(
                                            TransactionItem(
                                                id = 0L,
                                                transactionId = 0L,
                                                name = "Delivery & Handling Fee",
                                                quantity = 1,
                                                unitPricePaise = deliveryFeePaise,
                                                totalAmountPaise = deliveryFeePaise,
                                                allocations = feeAllocs
                                            )
                                        )
                                    }

                                    allParticipantIds.forEach { pId ->
                                        val pName = if (pId == null) "Me" else friends.firstOrNull { it.id == pId }?.name ?: "Friend"
                                        val pShare = (participantSharesMap[pId] ?: 0L) + (feeShareByParticipant[pId] ?: 0L)
                                        val pct = if (effectiveAmountPaise > 0L) (pShare.toDouble() / effectiveAmountPaise.toDouble()) * 100.0 else 0.0
                                        participants.add(
                                            TransactionParticipant(
                                                friendId = pId,
                                                friendName = pName,
                                                shareAmountPaise = pShare,
                                                percentage = pct,
                                                splitMethod = SplitMethod.ITEM_WISE
                                            )
                                        )
                                    }
                                }
                            }
                        }

                        val transactionType = when {
                            initialType == TransactionType.UPI_LITE_TOPUP -> TransactionType.UPI_LITE_TOPUP
                            initialType == TransactionType.UPI_LITE_PAYMENT -> TransactionType.UPI_LITE_PAYMENT
                            initialType == TransactionType.UPI_LITE_REFUND -> TransactionType.UPI_LITE_REFUND
                            initialType == TransactionType.UPI_LITE_REVERSAL -> TransactionType.UPI_LITE_REVERSAL
                            selectedEntryType == SheetEntryType.INCOME -> TransactionType.INCOME
                            else -> TransactionType.EXPENSE
                        }

                        val effectivePaymentMethod = if (transactionType == TransactionType.UPI_LITE_TOPUP ||
                            transactionType == TransactionType.UPI_LITE_PAYMENT
                        ) {
                            PaymentMethod.UPI_LITE
                        } else {
                            selectedPaymentMethod
                        }

                        val effectiveMerchant = merchantName.trim().takeIf { it.isNotBlank() }
                        val cleanUpiRef = upiReferenceNumber.trim().ifBlank { null } ?: initialUpiReferenceNumber?.trim()?.ifBlank { null }

                        val isSpreadActive = isSpreadExpense && spreadDurationDays > 1 && selectedEntryType == SheetEntryType.EXPENSE
                        val domainAllocations = if (isSpreadActive) {
                            val calculated = com.naman.rupeeflow.domain.util.ExpenseAllocationCalculator.calculateAllocations(
                                amountPaise = effectiveAmountPaise,
                                durationDays = spreadDurationDays,
                                startDateMillis = spreadStartDateMillis
                            )
                            calculated.map {
                                ExpenseAllocation(
                                    id = 0L,
                                    transactionId = 0L,
                                    allocationDate = it.allocationDate,
                                    amountPaise = it.amountPaise
                                )
                            }
                        } else emptyList()

                        val newTxn = Transaction(
                            title = finalTitle,
                            description = description.trim(),
                            amountPaise = effectiveAmountPaise,
                            categoryId = categoryId,
                            category = selectedCategory,
                            tagId = selectedTagId,
                            tag = effectiveTags.firstOrNull { it.id == selectedTagId },
                            transactionDate = selectedDateTimeMillis,
                            paymentMethod = effectivePaymentMethod,
                            paidByFriendId = selectedPayerId,
                            paidByName = if (selectedPayerId == null) "Me" else friends.firstOrNull { it.id == selectedPayerId }?.name ?: "Friend",
                            participants = participants,
                            splitMethod = splitMethod,
                            transactionType = transactionType,
                            transactionStatus = TransactionStatus.ACTIVE,
                            source = initialSource ?: if (initialPendingId != null) TransactionSource.SMS else TransactionSource.MANUAL,
                            merchantName = effectiveMerchant,
                            merchantNormalized = effectiveMerchant?.let { MerchantNormalizer.normalize(it).takeIf { n -> n.isNotBlank() } },
                            rawMerchant = originalDetectedMerchant ?: effectiveMerchant,
                            sourcePackage = initialSourcePackage,
                            referenceNumber = cleanUpiRef,
                            upiReferenceNumber = cleanUpiRef,
                            groupId = selectedGroupFilterId,
                            expenseGroupId = selectedExpenseGroup?.id ?: initialExpenseGroupId,
                            expenseGroupName = selectedExpenseGroup?.name ?: initialGroup?.name,
                            billImagePath = billImagePath,
                            latitude = attachedLocation?.latitude,
                            longitude = attachedLocation?.longitude,
                            accuracyMeters = attachedLocation?.accuracyMeters,
                            locationCapturedAt = attachedLocation?.locationCapturedAt,
                            locationSource = attachedLocation?.locationSource,
                            locationLabel = attachedLocation?.locationLabel,
                            googleMapsUrl = attachedLocation?.googleMapsUrl,
                            isSpread = isSpreadActive,
                            spreadDurationDays = if (isSpreadActive) spreadDurationDays else 1,
                            spreadStartDate = if (isSpreadActive) spreadStartDateMillis else null,
                            spreadEndDate = if (isSpreadActive) com.naman.rupeeflow.domain.util.ExpenseAllocationCalculator.calculateEndDate(spreadStartDateMillis, spreadDurationDays) else null,
                            allocations = domainAllocations,
                            items = domainItems
                        )
                        onSave(newTxn)
                        if (initialPendingId != null) {
                            onPendingResolved?.invoke(initialPendingId)
                        }
                        onDismiss()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selectedEntryType == SheetEntryType.INCOME) AppTheme.colors.incomeGreen else AppTheme.colors.primaryAccent,
                        contentColor = Color.White
                    ),
                    enabled = effectiveAmountPaise > 0L && isSplitValid
                ) {
                    Text(
                        text = if (selectedEntryType == SheetEntryType.INCOME) "Save Income" else "Save Expense",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    if (showVoiceSheet) {
        VoiceAssistantSheet(onDismiss = { showVoiceSheet = false })
    }
}
