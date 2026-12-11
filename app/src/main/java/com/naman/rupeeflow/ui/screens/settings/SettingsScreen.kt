package com.naman.rupeeflow.ui.screens.settings

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.naman.rupeeflow.domain.util.CurrencyUtils
import kotlinx.coroutines.launch
import com.naman.rupeeflow.ui.components.CategoryIconHelper
import com.naman.rupeeflow.ui.components.RupeeFlowCard
import com.naman.rupeeflow.ui.components.rupeeFlowTextFieldColors
import com.naman.rupeeflow.ui.theme.*
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateToPending: (() -> Unit)? = null,
    onNavigateToReportGenerator: (() -> Unit)? = null,
    onNavigateToExpenseGroups: (() -> Unit)? = null,
    onNavigateToTagManagement: (() -> Unit)? = null
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var showSmsTesterDialog by remember { mutableStateOf(false) }
    var showAddCategoryDialog by remember { mutableStateOf(false) }
    var showRestoreDialog by remember { mutableStateOf(false) }
    var showExportEncryptedDialog by remember { mutableStateOf(false) }
    var showResetConfirmDialog by remember { mutableStateOf(false) }
    var showSmsDisclosureDialog by remember { mutableStateOf(false) }
    var showNotificationDisclosureDialog by remember { mutableStateOf(false) }
    var showLocationModeDialog by remember { mutableStateOf(false) }
    var showClearLocationsConfirmDialog by remember { mutableStateOf(false) }
    var showLocationDiagnosticsDialog by remember { mutableStateOf(false) }
    var showSupportedBanksDialog by remember { mutableStateOf(false) }

    var pendingLocationModeToSet by remember { mutableStateOf<com.naman.rupeeflow.domain.model.LocationCaptureMode?>(null) }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fineGranted || coarseGranted) {
            val mode = pendingLocationModeToSet ?: com.naman.rupeeflow.domain.model.LocationCaptureMode.ON_REVIEW
            viewModel.setLocationCaptureMode(mode)
            Toast.makeText(context, "Location capture enabled: ${mode.name}", Toast.LENGTH_SHORT).show()
        } else {
            viewModel.setLocationCaptureMode(com.naman.rupeeflow.domain.model.LocationCaptureMode.OFF)
            Toast.makeText(context, "Location permission denied. Transaction location disabled.", Toast.LENGTH_LONG).show()
        }
        pendingLocationModeToSet = null
    }

    val smsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            viewModel.setSmsDetectionEnabled(true)
            Toast.makeText(context, "SMS Detection Enabled", Toast.LENGTH_SHORT).show()
        } else {
            viewModel.setSmsDetectionEnabled(false)
            Toast.makeText(context, "SMS permission denied. Manual transaction entry remains active.", Toast.LENGTH_LONG).show()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Title
            item {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineLarge,
                    color = AppTheme.colors.textPrimary
                )
            }

            // Theme Mode
            item {
                SettingsSectionHeader("Appearance")
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "App Theme",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.textPrimary
                    )
                    Text(
                        text = "Choose your preferred visual aesthetic for RupeeFlow",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textSecondary
                    )

                    Spacer(modifier = Modifier.height(2.dp))

                    // 1. Peachy Cozy (Active / Default)
                    val isPeachySelected = state.themeMode == "PEACHY" || state.themeMode.isBlank() || state.themeMode == "LIGHT"
                    ThemePreviewCard(
                        title = "Peachy Cozy",
                        subtitle = "Warm, cute, minimal and modern peach aesthetic",
                        paletteColors = listOf(Color(0xFFFFF8F1), Color(0xFFFFAD91), Color(0xFFF58B72), Color(0xFF268B65), Color(0xFF4A3028)),
                        sampleBackground = Color(0xFFFFF0E6),
                        sampleBorder = Color(0xFFF0DDD2),
                        sampleTextPrimary = Color(0xFF4A3028),
                        sampleTextSecondary = Color(0xFF92766B),
                        sampleAccent = Color(0xFFF58B72),
                        sampleExpenseColor = Color(0xFFD95757),
                        isSelected = isPeachySelected,
                        onClick = { viewModel.setThemeMode("PEACHY") }
                    )

                    // 2. Lavender Dream
                    val isLavenderSelected = state.themeMode == "LAVENDER"
                    ThemePreviewCard(
                        title = "Lavender Dream",
                        subtitle = "Soft lavender, pastel purple, lilac & tranquil serenity",
                        paletteColors = listOf(Color(0xFFF7F3FC), Color(0xFF9274C8), Color(0xFFB9A4E8), Color(0xFFE6BCEB), Color(0xFF342A45)),
                        sampleBackground = Color(0xFFEEE7F7),
                        sampleBorder = Color(0xFFE2D8EF),
                        sampleTextPrimary = Color(0xFF342A45),
                        sampleTextSecondary = Color(0xFF80748F),
                        sampleAccent = Color(0xFF9274C8),
                        sampleExpenseColor = Color(0xFFD95770),
                        isSelected = isLavenderSelected,
                        onClick = { viewModel.setThemeMode("LAVENDER") }
                    )

                    // 3. Midnight Mochi
                    val isMidnightMochiSelected = state.themeMode == "MIDNIGHT_MOCHI"
                    ThemePreviewCard(
                        title = "Midnight Mochi",
                        subtitle = "Deep midnight purple, dark plum surfaces & lavender glow",
                        paletteColors = listOf(Color(0xFF100E19), Color(0xFF191626), Color(0xFFB49AEF), Color(0xFFF0A9D5), Color(0xFFF5F0FC)),
                        sampleBackground = Color(0xFF211D31),
                        sampleBorder = Color(0xFF393149),
                        sampleTextPrimary = Color(0xFFF5F0FC),
                        sampleTextSecondary = Color(0xFFB6ADC9),
                        sampleAccent = Color(0xFFB49AEF),
                        sampleExpenseColor = Color(0xFFF07891),
                        isSelected = isMidnightMochiSelected,
                        onClick = { viewModel.setThemeMode("MIDNIGHT_MOCHI") }
                    )

                    // 4. Midnight Dark
                    val isDarkSelected = state.themeMode == "DARK"
                    ThemePreviewCard(
                        title = "Midnight Dark",
                        subtitle = "High-contrast dark mode with electric blue neon accents",
                        paletteColors = listOf(Color(0xFF0A0E17), Color(0xFF111827), Color(0xFF3B82F6), Color(0xFF10B981), Color(0xFFF8FAFC)),
                        sampleBackground = Color(0xFF1E293B),
                        sampleBorder = Color(0x3394A3B8),
                        sampleTextPrimary = Color(0xFFF8FAFC),
                        sampleTextSecondary = Color(0xFF94A3B8),
                        sampleAccent = Color(0xFF3B82F6),
                        sampleExpenseColor = Color(0xFFEF4444),
                        isSelected = isDarkSelected,
                        onClick = { viewModel.setThemeMode("DARK") }
                    )
                }
            }

            // Security & Privacy
            item {
                SettingsSectionHeader("Security & Privacy")
                RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                    SettingsSwitchRow(
                        title = "Biometric App Lock",
                        subtitle = "Require fingerprint or face authentication on open",
                        checked = state.biometricLockEnabled,
                        onCheckedChange = { viewModel.setBiometricLockEnabled(it) },
                        icon = Icons.Default.Fingerprint,
                        iconTint = AppTheme.colors.primaryAccent
                    )

                    HorizontalDivider(color = AppTheme.colors.divider, modifier = Modifier.padding(vertical = 12.dp))

                    val locationSubtitle = when (state.locationCaptureMode) {
                        com.naman.rupeeflow.domain.model.LocationCaptureMode.OFF -> "Off (No location captured)"
                        com.naman.rupeeflow.domain.model.LocationCaptureMode.ON_REVIEW -> "When reviewing a detected transaction"
                        com.naman.rupeeflow.domain.model.LocationCaptureMode.ON_DETECTION -> "When a transaction is detected"
                    }

                    SettingsActionRow(
                        title = "Transaction Location",
                        subtitle = locationSubtitle,
                        icon = Icons.Default.LocationOn,
                        onClick = { showLocationModeDialog = true }
                    )

                    HorizontalDivider(color = AppTheme.colors.divider, modifier = Modifier.padding(vertical = 12.dp))

                    SettingsActionRow(
                        title = "Clear All Saved Locations",
                        subtitle = "Permanently remove GPS coordinates from all transactions",
                        icon = Icons.Default.LocationOff,
                        onClick = { showClearLocationsConfirmDialog = true }
                    )

                    HorizontalDivider(color = AppTheme.colors.divider, modifier = Modifier.padding(vertical = 12.dp))

                    SettingsActionRow(
                        title = "Location Engine Diagnostics",
                        subtitle = "Verify location capture, test GPS & inspect real-time events",
                        icon = Icons.Default.BugReport,
                        onClick = { showLocationDiagnosticsDialog = true }
                    )
                }
            }

            // ✅ SMS, Email & Detection Reliability
            item {
                SettingsSectionHeader("SMS, Email & Detection Reliability")
                RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                    val hasSmsPermission = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECEIVE_SMS
                    ) == PackageManager.PERMISSION_GRANTED

                    SettingsSwitchRow(
                        title = "Auto-detect Financial SMS",
                        subtitle = "Automatically recognize debits, credits & UPI messages",
                        checked = state.smsDetectionEnabled,
                        onCheckedChange = { enable ->
                            if (enable) {
                                if (hasSmsPermission) {
                                    viewModel.setSmsDetectionEnabled(true)
                                } else {
                                    showSmsDisclosureDialog = true
                                }
                            } else {
                                viewModel.setSmsDetectionEnabled(false)
                            }
                        },
                        icon = Icons.Default.Sms,
                        iconTint = AppTheme.colors.primaryAccent
                    )

                    HorizontalDivider(color = AppTheme.colors.divider, modifier = Modifier.padding(vertical = 12.dp))

                    SettingsSwitchRow(
                        title = "Notification Listener Service",
                        subtitle = "Companion detection for Google Pay, PhonePe, Paytm & Bank apps",
                        checked = state.notificationListenerEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                showNotificationDisclosureDialog = true
                            } else {
                                viewModel.setNotificationListenerEnabled(false)
                            }
                        },
                        icon = Icons.Default.NotificationsActive,
                        iconTint = AmberGold
                    )

                    HorizontalDivider(color = AppTheme.colors.divider, modifier = Modifier.padding(vertical = 12.dp))

                    var gmailAccount by remember {
                        mutableStateOf(com.naman.rupeeflow.data.email.GmailSyncScheduler.getConnectedAccount(context))
                    }
                    var lastSyncMs by remember {
                        mutableStateOf(com.naman.rupeeflow.data.email.GmailSyncScheduler.getLastSyncTimestamp(context))
                    }
                    var lastSyncError by remember {
                        mutableStateOf(com.naman.rupeeflow.data.email.GmailSyncScheduler.getLastSyncError(context))
                    }
                    var authExpired by remember {
                        mutableStateOf(com.naman.rupeeflow.data.email.GmailSyncScheduler.isAuthExpired(context))
                    }
                    var lastEmailTxnMs by remember {
                        mutableStateOf(com.naman.rupeeflow.data.email.GmailSyncScheduler.getLastEmailTxnTimestamp(context))
                    }
                    var lastSmsTxnMs by remember {
                        mutableStateOf(com.naman.rupeeflow.data.email.GmailSyncScheduler.getLastSmsTxnTimestamp(context))
                    }

                    val refreshDetectionTelemetry = {
                        gmailAccount = com.naman.rupeeflow.data.email.GmailSyncScheduler.getConnectedAccount(context)
                        lastSyncMs = com.naman.rupeeflow.data.email.GmailSyncScheduler.getLastSyncTimestamp(context)
                        lastSyncError = com.naman.rupeeflow.data.email.GmailSyncScheduler.getLastSyncError(context)
                        authExpired = com.naman.rupeeflow.data.email.GmailSyncScheduler.isAuthExpired(context)
                        lastEmailTxnMs = com.naman.rupeeflow.data.email.GmailSyncScheduler.getLastEmailTxnTimestamp(context)
                        lastSmsTxnMs = com.naman.rupeeflow.data.email.GmailSyncScheduler.getLastSmsTxnTimestamp(context)
                    }

                    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
                    DisposableEffect(lifecycleOwner) {
                        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                                refreshDetectionTelemetry()
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                    }

                    SettingsActionRow(
                        title = when {
                            gmailAccount != null && authExpired -> "Gmail Sync Needs Reconnection"
                            gmailAccount != null -> "Gmail Transaction Sync Connected"
                            else -> "Connect Bank Transaction Emails"
                        },
                        subtitle = if (gmailAccount != null) {
                            "Account: $gmailAccount (Read-only sync for HDFC & supported Indian bank alerts)"
                        } else {
                            "Gmail read-only access for HDFC & supported bank debit/credit alerts."
                        },
                        icon = Icons.Default.Email,
                        onClick = {
                            context.startActivity(Intent(context, com.naman.rupeeflow.data.email.GmailConnectActivity::class.java))
                        }
                    )

                    if (gmailAccount != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (authExpired) {
                                Button(
                                    onClick = {
                                        context.startActivity(Intent(context, com.naman.rupeeflow.data.email.GmailConnectActivity::class.java))
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = AmberGold, contentColor = Color.Black)
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Reconnect Gmail", style = MaterialTheme.typography.labelSmall)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        com.naman.rupeeflow.data.email.GmailSyncScheduler.triggerImmediateSync(context)
                                        refreshDetectionTelemetry()
                                        Toast.makeText(context, "Syncing bank emails in background...", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Sync Now", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    com.naman.rupeeflow.data.email.GmailSyncScheduler.disconnect(context)
                                    refreshDetectionTelemetry()
                                    Toast.makeText(context, "Gmail sync disconnected", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = CoralRed)
                            ) {
                                Text("Disconnect", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    HorizontalDivider(color = AppTheme.colors.divider, modifier = Modifier.padding(vertical = 12.dp))

                    // ✅ Detection Health telemetry block
                    val emailBankCount = com.naman.rupeeflow.data.email.BankEmailSupportCatalog.SUPPORT_CATALOG.count { it.emailSupported }
                    Text(
                        text = "Detection Status",
                        style = MaterialTheme.typography.labelLarge,
                        color = AppTheme.colors.textPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    DetectionStatusLine(
                        label = "SMS Detection",
                        value = when {
                            !state.smsDetectionEnabled -> "Disabled"
                            !hasSmsPermission -> "Permission Missing"
                            else -> "Active"
                        }
                    )
                    DetectionStatusLine(
                        label = "Email Detection",
                        value = when {
                            gmailAccount == null -> "Not Connected"
                            authExpired -> "Token Expired (Reconnect)"
                            else -> "Connected ($emailBankCount bank rules)"
                        }
                    )
                    DetectionStatusLine(
                        label = "Last SMS Transaction",
                        value = formatTelemetryTimestamp(lastSmsTxnMs)
                    )
                    DetectionStatusLine(
                        label = "Last Email Transaction",
                        value = formatTelemetryTimestamp(lastEmailTxnMs)
                    )
                    DetectionStatusLine(
                        label = "Last Gmail Sync",
                        value = formatTelemetryTimestamp(lastSyncMs)
                    )
                    DetectionStatusLine(
                        label = "Awaiting Verification",
                        value = "${state.pendingCount} pending (${state.needsReviewCount} need manual confirmation)"
                    )
                    if (!lastSyncError.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Last Sync Error: $lastSyncError",
                            style = MaterialTheme.typography.bodySmall,
                            color = CoralRed
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    SettingsActionRow(
                        title = "Supported Bank Alerts (SMS & Email)",
                        subtitle = "Inspect which banks support Gmail parsing vs SMS-only detection",
                        icon = Icons.Default.AccountBalance,
                        onClick = { showSupportedBanksDialog = true }
                    )

                    if (onNavigateToPending != null) {
                        HorizontalDivider(color = AppTheme.colors.divider, modifier = Modifier.padding(vertical = 12.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNavigateToPending() }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(AmberGold.copy(alpha = 0.2f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Inbox,
                                        contentDescription = null,
                                        tint = AmberGold,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = "View Detected Transactions",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = AppTheme.colors.textPrimary
                                    )
                                    Text(
                                        text = "Review all captured SMS & app notifications",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = AppTheme.colors.textSecondary
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = AppTheme.colors.textSecondary
                            )
                        }
                    }
                }
            }

            // Category & Tag Management
            item {
                SettingsSectionHeader("Categories & Spending Tags")
                RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(text = "Categories", style = MaterialTheme.typography.titleMedium, color = AppTheme.colors.textPrimary)
                            Text(text = "${state.categories.size} categories active", style = MaterialTheme.typography.bodyMedium, color = AppTheme.colors.textSecondary)
                        }
                        IconButton(
                            onClick = { showAddCategoryDialog = true },
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(AppTheme.colors.accentContainer)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Add Category", tint = AppTheme.colors.primaryAccent)
                        }
                    }

                    if (onNavigateToTagManagement != null) {
                        HorizontalDivider(color = AppTheme.colors.divider, modifier = Modifier.padding(vertical = 12.dp))
                        SettingsActionRow(
                            title = "Manage Spending Tags",
                            subtitle = "${state.tagsCount} spending tags active (Hostel, Home, Food, Custom)",
                            icon = Icons.Default.Label,
                            onClick = onNavigateToTagManagement
                        )
                    }
                }
            }

            // Reports & Documents
            item {
                SettingsSectionHeader("Reports & Documents")
                RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                    // Generate PDF Expense Report
                    SettingsActionRow(
                        title = "Generate Expense Report (PDF)",
                        subtitle = "Create printable statements with date filters & custom exclusions",
                        icon = Icons.Default.PictureAsPdf,
                        onClick = { onNavigateToReportGenerator?.invoke() }
                    )

                    HorizontalDivider(color = AppTheme.colors.divider, modifier = Modifier.padding(vertical = 10.dp))

                    // Expense Groups / Trips
                    SettingsActionRow(
                        title = "Expense Groups / Trips",
                        subtitle = "Organize transactions into trips, vacations & shared events",
                        icon = Icons.Default.CardTravel,
                        onClick = { onNavigateToExpenseGroups?.invoke() }
                    )
                }
            }

            // Danger Zone: Reset Application
            item {
                SettingsSectionHeader("Danger Zone")
                RupeeFlowCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = CoralRed.copy(alpha = 0.5f),
                    backgroundColor = AppTheme.colors.cardBackground
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(CoralRed.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteForever,
                                contentDescription = null,
                                tint = CoralRed,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Reset Application",
                                style = MaterialTheme.typography.titleMedium,
                                color = CoralRed,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Wipe all transactions, split ledgers, friends & restore fresh defaults",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AppTheme.colors.textSecondary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Button(
                        onClick = { showResetConfirmDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CoralRed.copy(alpha = 0.2f),
                            contentColor = CoralRed
                        ),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CoralRed)
                    ) {
                        Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Reset App to Initial State", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    // SMS Tester Dialog
    if (showSmsTesterDialog) {
        SmsTesterDialog(
            viewModel = viewModel,
            onDismiss = {
                viewModel.clearTestSmsResult()
                showSmsTesterDialog = false
            }
        )
    }

    // Add Category Dialog
    if (showAddCategoryDialog) {
        AddCategoryDialog(
            onDismiss = { showAddCategoryDialog = false },
            onAdd = { name, icon, color ->
                viewModel.addCategory(name, icon, color)
                showAddCategoryDialog = false
            }
        )
    }

    // Restore Backup Dialog
    if (showRestoreDialog) {
        RestoreBackupDialog(
            viewModel = viewModel,
            onDismiss = { showRestoreDialog = false },
            onRestoreSuccess = {
                Toast.makeText(context, "Database restored successfully!", Toast.LENGTH_LONG).show()
                showRestoreDialog = false
            }
        )
    }

    if (showSupportedBanksDialog) {
        SupportedBanksCatalogDialog(onDismiss = { showSupportedBanksDialog = false })
    }

    // Export Encrypted Backup Dialog
    if (showExportEncryptedDialog) {
        ExportEncryptedBackupDialog(
            viewModel = viewModel,
            onDismiss = { showExportEncryptedDialog = false },
            onExportSuccess = {
                showExportEncryptedDialog = false
            }
        )
    }

    // Reset Application Confirmation Dialog
    if (showResetConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showResetConfirmDialog = false },
            containerColor = AppTheme.colors.surfaceElevated,
            title = {
                Text(
                    text = "Reset Entire Application?",
                    color = AppTheme.colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "This will permanently erase all transactions, friends, split debts, and custom categories. The app will be restored to its initial state.\n\nThis action cannot be undone.",
                    color = AppTheme.colors.textSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showResetConfirmDialog = false
                        viewModel.resetApp {
                            Toast.makeText(context, "RupeeFlow reset to initial state", Toast.LENGTH_LONG).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AppTheme.colors.error,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Yes, Reset Everything", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirmDialog = false }) {
                    Text("Cancel", color = AppTheme.colors.textSecondary)
                }
            }
        )
    }

    // SMS Detection Prominent Disclosure Dialog (Google Play Sensitive Permissions Compliance)
    if (showSmsDisclosureDialog) {
        AlertDialog(
            onDismissRequest = { showSmsDisclosureDialog = false },
            containerColor = AppTheme.colors.surfaceElevated,
            icon = {
                Icon(
                    imageVector = Icons.Default.Sms,
                    contentDescription = null,
                    tint = AppTheme.colors.primaryAccent,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(
                    text = "SMS Financial Detection",
                    style = MaterialTheme.typography.titleLarge,
                    color = AppTheme.colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "RupeeFlow requests SMS access strictly to automatically detect financial debit, credit, and UPI expense messages from your bank.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppTheme.colors.textPrimary
                    )
                    Text(
                        text = "• Only bank transaction alerts are parsed locally on your device.\n" +
                                "• Personal messages, OTPs, and private text chats are never stored or tracked.\n" +
                                "• All processing is 100% offline and on-device. No data is ever transmitted to remote servers.\n" +
                                "• You can disable this feature at any time. Manual transaction entry is always available.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textSecondary
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSmsDisclosureDialog = false
                        smsPermissionLauncher.launch(Manifest.permission.RECEIVE_SMS)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppTheme.colors.primaryAccent)
                ) {
                    Text("Consent & Enable")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSmsDisclosureDialog = false }) {
                    Text("Decline / Keep Manual", color = AppTheme.colors.textSecondary)
                }
            }
        )
    }

    // Notification Listener Service Disclosure Dialog
    if (showNotificationDisclosureDialog) {
        AlertDialog(
            onDismissRequest = { showNotificationDisclosureDialog = false },
            containerColor = AppTheme.colors.surfaceElevated,
            icon = {
                Icon(
                    imageVector = Icons.Default.NotificationsActive,
                    contentDescription = null,
                    tint = AmberGold,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(
                    text = "Notification Access",
                    style = MaterialTheme.typography.titleLarge,
                    color = AppTheme.colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "RupeeFlow can monitor payment notifications from apps like Google Pay, PhonePe, Paytm, and your bank to automatically create draft transactions for your review.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppTheme.colors.textPrimary
                    )
                    Text(
                        text = "• Notification content is processed strictly on-device to extract transaction amounts and merchants.\n" +
                                "• No private notifications, messages, or credentials are saved or uploaded.\n" +
                                "• You will be guided to Android System Settings to grant access.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textSecondary
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showNotificationDisclosureDialog = false
                        viewModel.setNotificationListenerEnabled(true)
                        try {
                            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            Toast.makeText(context, "Could not open Notification Settings", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AmberGold)
                ) {
                    Text("Proceed to Settings", color = Color.Black)
                }
            },
            dismissButton = {
                TextButton(onClick = { showNotificationDisclosureDialog = false }) {
                    Text("Cancel", color = AppTheme.colors.textSecondary)
                }
            }
        )
    }

    if (showLocationModeDialog) {
        AlertDialog(
            onDismissRequest = { showLocationModeDialog = false },
            title = {
                Text(
                    text = "Transaction Location",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = AppTheme.colors.textPrimary
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Choose when RupeeFlow attaches offline GPS coordinates to your transactions. Coordinates are kept strictly offline on your device and are never shared.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textSecondary
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    listOf(
                        com.naman.rupeeflow.domain.model.LocationCaptureMode.OFF to ("Off" to "Do not capture or store location coordinates"),
                        com.naman.rupeeflow.domain.model.LocationCaptureMode.ON_REVIEW to ("When Reviewing" to "Capture location only when you review and approve a detected transaction"),
                        com.naman.rupeeflow.domain.model.LocationCaptureMode.ON_DETECTION to ("On Detection" to "Capture hardware location when a transaction SMS/Notification arrives")
                    ).forEach { (mode, pair) ->
                        val (label, desc) = pair
                        val isSelected = state.locationCaptureMode == mode
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) AppTheme.colors.accentContainer else AppTheme.colors.surfaceSecondary,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) AppTheme.colors.primaryAccent else AppTheme.colors.cardBorder
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (mode == com.naman.rupeeflow.domain.model.LocationCaptureMode.OFF) {
                                        viewModel.setLocationCaptureMode(mode)
                                        showLocationModeDialog = false
                                    } else {
                                        if (com.naman.rupeeflow.location.OfflineLocationManager.hasPermission(context)) {
                                            viewModel.setLocationCaptureMode(mode)
                                            showLocationModeDialog = false
                                        } else {
                                            pendingLocationModeToSet = mode
                                            showLocationModeDialog = false
                                            locationPermissionLauncher.launch(
                                                arrayOf(
                                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                                )
                                            )
                                        }
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = null,
                                    colors = RadioButtonDefaults.colors(
                                        selectedColor = AppTheme.colors.primaryAccent
                                    )
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = AppTheme.colors.textPrimary
                                    )
                                    Text(
                                        text = desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = AppTheme.colors.textSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLocationModeDialog = false }) {
                    Text("Close", color = AppTheme.colors.primaryAccent)
                }
            },
            containerColor = AppTheme.colors.surfaceElevated,
            shape = RoundedCornerShape(20.dp)
        )
    }

    if (showClearLocationsConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearLocationsConfirmDialog = false },
            title = {
                Text(
                    text = "Clear All Saved Locations?",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = AppTheme.colors.textPrimary
                )
            },
            text = {
                Text(
                    text = "This will permanently remove saved latitude and longitude coordinates from all transactions and detected items. Financial amounts, dates, and categories will remain untouched.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppTheme.colors.textSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearAllLocations()
                        showClearLocationsConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralRed)
                ) {
                    Text("Clear All Locations", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearLocationsConfirmDialog = false }) {
                    Text("Cancel", color = AppTheme.colors.textSecondary)
                }
            },
            containerColor = AppTheme.colors.surfaceElevated,
            shape = RoundedCornerShape(20.dp)
        )
    }

    if (showLocationDiagnosticsDialog) {
        var testResultText by remember { mutableStateOf<String?>(null) }
        var isTestingGps by remember { mutableStateOf(false) }
        val logs = remember { mutableStateOf(com.naman.rupeeflow.location.LocationDiagnostics.getRecentLogs()) }

        AlertDialog(
            onDismissRequest = { showLocationDiagnosticsDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.BugReport, contentDescription = null, tint = AppTheme.colors.primaryAccent, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Location Diagnostics",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.textPrimary
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val hasPerm = com.naman.rupeeflow.location.OfflineLocationManager.hasPermission(context)
                    val isGpsEnabled = com.naman.rupeeflow.location.OfflineLocationManager.isLocationEnabled(context)

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AppTheme.colors.surfaceSecondary,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Current Setting: ${state.locationCaptureMode.name}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = AppTheme.colors.textPrimary)
                            Text("Location Permission: ${if (hasPerm) "Granted" else "Denied"}", style = MaterialTheme.typography.bodySmall, color = if (hasPerm) AppTheme.colors.incomeGreen else CoralRed)
                            Text("Device GPS/Location Services: ${if (isGpsEnabled) "Enabled" else "Disabled"}", style = MaterialTheme.typography.bodySmall, color = if (isGpsEnabled) AppTheme.colors.incomeGreen else CoralRed)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                coroutineScope.launch {
                                    isTestingGps = true
                                    val start = System.currentTimeMillis()
                                    val fix = com.naman.rupeeflow.location.OfflineLocationManager.requestFreshLocation(context, timeoutMs = 4000L)
                                    val duration = System.currentTimeMillis() - start
                                    isTestingGps = false
                                    testResultText = if (fix != null) {
                                        val acc = fix.accuracyMeters?.roundToInt()
                                        "GPS Fix acquired in ${duration}ms (Accuracy: ±${acc ?: 0}m)"
                                    } else {
                                        "Location request failed or timed out (${duration}ms)"
                                    }
                                    logs.value = com.naman.rupeeflow.location.LocationDiagnostics.getRecentLogs()
                                }
                            },
                            enabled = !isTestingGps,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AppTheme.colors.primaryAccent)
                        ) {
                            Text(if (isTestingGps) "Acquiring..." else "Test GPS Fix", style = MaterialTheme.typography.labelSmall)
                        }

                        OutlinedButton(
                            onClick = {
                                viewModel.simulateDetectedTransaction(context) { id ->
                                    testResultText = "Simulated pending transaction #$id created"
                                    logs.value = com.naman.rupeeflow.location.LocationDiagnostics.getRecentLogs()
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, AppTheme.colors.cardBorder)
                        ) {
                            Text("Simulate Detection", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    if (testResultText != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = AppTheme.colors.accentContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = testResultText!!,
                                modifier = Modifier.padding(8.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = AppTheme.colors.primaryAccent,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Text("Recent Diagnostic Logs (Sanitized):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = AppTheme.colors.textPrimary)

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = AppTheme.colors.surfaceSecondary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .padding(8.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (logs.value.isEmpty()) {
                                Text("No diagnostic events logged yet.", style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.textSecondary)
                            } else {
                                logs.value.reversed().forEach { entry ->
                                    Column {
                                        Text(
                                            text = "${com.naman.rupeeflow.domain.util.DateTimeUtils.formatTime(entry.timestamp)} - ${entry.event}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = AppTheme.colors.textPrimary
                                        )
                                        if (entry.details.isNotBlank()) {
                                            Text(
                                                text = entry.details,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = AppTheme.colors.textSecondary,
                                                fontSize = 10.sp
                                            )
                                        }
                                    }
                                    HorizontalDivider(color = AppTheme.colors.divider.copy(alpha = 0.5f))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLocationDiagnosticsDialog = false }) {
                    Text("Close", color = AppTheme.colors.primaryAccent)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        com.naman.rupeeflow.location.LocationDiagnostics.clearLogs()
                        logs.value = emptyList()
                    }
                ) {
                    Text("Clear Logs", color = CoralRed)
                }
            },
            containerColor = AppTheme.colors.surfaceElevated,
            shape = RoundedCornerShape(20.dp)
        )
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = AppTheme.colors.textSecondary,
        letterSpacing = 1.2.sp,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector,
    iconTint: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(iconTint.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(text = title, style = MaterialTheme.typography.titleMedium, color = AppTheme.colors.textPrimary)
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = subtitle, style = MaterialTheme.typography.bodyMedium, color = AppTheme.colors.textSecondary)
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = iconTint,
                checkedTrackColor = AppTheme.colors.accentContainer
            )
        )
    }
}

@Composable
private fun SettingsActionRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(AppTheme.colors.accentContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = AppTheme.colors.primaryAccent, modifier = Modifier.size(20.dp))
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(text = title, style = MaterialTheme.typography.titleMedium, color = AppTheme.colors.textPrimary)
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = subtitle, style = MaterialTheme.typography.bodyMedium, color = AppTheme.colors.textSecondary)
            }
        }
        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = AppTheme.colors.textMuted)
    }
}

@Composable
fun SmsTesterDialog(
    viewModel: SettingsViewModel,
    onDismiss: () -> Unit
) {
    var smsText by remember {
        mutableStateOf("Dear Customer, your A/c XX1234 has been debited by Rs. 850.00 on 02-Nov-2026 for UPI transaction to SWIGGY. UPI Ref 432190812345.")
    }
    val state by viewModel.uiState.collectAsState()
    val result = state.testSmsResult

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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("SMS Parser Diagnostic", style = MaterialTheme.typography.titleLarge, color = AppTheme.colors.textPrimary)
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = AppTheme.colors.textSecondary)
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = smsText,
                    onValueChange = { smsText = it },
                    label = { Text("Enter or Paste Financial SMS", color = AppTheme.colors.textSecondary) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp),
                    colors = rupeeFlowTextFieldColors(),
                    shape = RoundedCornerShape(12.dp)
                )

                Spacer(modifier = Modifier.height(12.dp))

                Button(
                    onClick = { viewModel.testParseSms(smsText, "HDFCBK") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AppTheme.colors.primaryAccent, contentColor = Color.White)
                ) {
                    Text("Run Diagnostic Parse")
                }

                if (result != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    RupeeFlowCard(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = if (result.isValidTransaction) AppTheme.colors.incomeGreen else AmberGold
                    ) {
                        Text(
                            text = if (result.isValidTransaction) "VALID TRANSACTION DETECTED" else "NOT A FINANCIAL TRANSACTION",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (result.isValidTransaction) AppTheme.colors.incomeGreen else AmberGold,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        if (result.isValidTransaction) {
                            Text("Amount: ${CurrencyUtils.formatPaiseToRupees(result.amountPaise)}", color = AppTheme.colors.textPrimary, style = MaterialTheme.typography.titleMedium)
                            Text("Type: ${result.type.name}", color = AppTheme.colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
                            Text("Bank: ${result.bankName}", color = AppTheme.colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
                            Text("Account ending: ${result.accountLast4 ?: "N/A"}", color = AppTheme.colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
                            Text("Merchant: ${result.merchant ?: "N/A"}", color = AppTheme.colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
                            Text("Ref No: ${result.referenceNumber ?: "N/A"}", color = AppTheme.colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
                        } else {
                            if (result.isOtp) Text("Classified as OTP verification message (excluded)", color = AppTheme.colors.textSecondary)
                            if (result.isFailed) Text("Classified as failed/declined transaction (excluded)", color = AppTheme.colors.textSecondary)
                            if (result.isBalanceInquiry) Text("Classified as balance-only inquiry (excluded)", color = AppTheme.colors.textSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AddCategoryDialog(
    onDismiss: () -> Unit,
    onAdd: (name: String, icon: String, color: String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var selectedColor by remember { mutableStateOf("#3B82F6") }

    val presetColors = listOf("#3B82F6", "#06B6D4", "#10B981", "#F59E0B", "#EF4444", "#8B5CF6", "#EC4899")

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = AppTheme.colors.surfaceElevated,
            border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text("Add Custom Category", style = MaterialTheme.typography.titleLarge, color = AppTheme.colors.textPrimary)
                Spacer(modifier = Modifier.height(14.dp))

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Category Name", color = AppTheme.colors.textSecondary) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = rupeeFlowTextFieldColors(),
                    shape = RoundedCornerShape(12.dp)
                )

                Spacer(modifier = Modifier.height(14.dp))

                Text("Pick Color", style = MaterialTheme.typography.labelSmall, color = AppTheme.colors.textSecondary)
                Spacer(modifier = Modifier.height(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    presetColors.forEach { colorHex ->
                        val isSelected = selectedColor == colorHex
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color(android.graphics.Color.parseColor(colorHex)))
                                .clickable { selectedColor = colorHex },
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    onClick = {
                        if (name.isNotBlank()) onAdd(name, "category", selectedColor)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AppTheme.colors.primaryAccent, contentColor = Color.White),
                    enabled = name.isNotBlank()
                ) {
                    Text("Add Category")
                }
            }
        }
    }
}

@Composable
fun RestoreBackupDialog(
    viewModel: SettingsViewModel,
    onDismiss: () -> Unit,
    onRestoreSuccess: () -> Unit
) {
    var jsonText by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var isRestoring by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val preview = remember(jsonText, password) {
        if (jsonText.isNotBlank()) {
            viewModel.inspectBackup(jsonText, password.takeIf { it.isNotBlank() })
        } else null
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = AppTheme.colors.surfaceElevated,
            border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "Restore Backup",
                    style = MaterialTheme.typography.titleLarge,
                    color = AppTheme.colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = jsonText,
                    onValueChange = {
                        jsonText = it
                        errorMessage = null
                    },
                    label = { Text("Paste Backup Content", color = AppTheme.colors.textSecondary) },
                    placeholder = { Text("Paste plaintext or encrypted JSON payload...", color = AppTheme.colors.textTertiary) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp),
                    colors = rupeeFlowTextFieldColors(),
                    shape = RoundedCornerShape(12.dp)
                )

                if (preview?.isEncrypted == true) {
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            errorMessage = null
                        },
                        label = { Text("Backup Password", color = AppTheme.colors.textSecondary) },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        colors = rupeeFlowTextFieldColors(),
                        shape = RoundedCornerShape(12.dp),
                        singleLine = true
                    )
                    Text(
                        text = "Password required to decrypt (minimum 12 characters for v4 backups; legacy backups also supported).",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textTertiary,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                    )
                }

                if (preview != null && preview.isValid && (!preview.isEncrypted || password.isNotBlank())) {
                    Spacer(modifier = Modifier.height(12.dp))
                    RupeeFlowCard(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = AppTheme.colors.incomeGreen
                    ) {
                        Text(
                            text = "BACKUP VERIFIED (v${preview.version})",
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.incomeGreen,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        DetailRow("Categories", "${preview.categoriesCount}")
                        DetailRow("Friends", "${preview.friendsCount}")
                        DetailRow("Friend Groups", "${preview.groupsCount}")
                        DetailRow("Transactions", "${preview.transactionsCount}")
                        DetailRow("Settlements", "${preview.settlementsCount}")
                        DetailRow("Total Volume", CurrencyUtils.formatPaiseToRupees(preview.totalVolumePaise))
                        if (preview.imagesCount > 0) {
                            DetailRow("Images / Receipts", "${preview.imagesCount}")
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Atomic restore guarantee: All records and attachments will be written together. If an error occurs, the live database will be preserved unchanged.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.textSecondary
                    )
                } else if (preview != null && !preview.isValid) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = preview.errorMessage ?: "Invalid or corrupted backup",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.error
                    )
                }

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.error
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Cancel", color = AppTheme.colors.textSecondary)
                    }

                    Button(
                        onClick = {
                            if (jsonText.isNotBlank()) {
                                isRestoring = true
                                errorMessage = null
                                if (preview?.isEncrypted == true) {
                                    viewModel.restoreEncryptedBackup(jsonText, password) { success ->
                                        isRestoring = false
                                        if (success) onRestoreSuccess() else errorMessage = "Decryption or restore failed. Check password."
                                    }
                                } else {
                                    viewModel.restoreBackup(jsonText) { success ->
                                        isRestoring = false
                                        if (success) onRestoreSuccess() else errorMessage = "Restore failed: Invalid schema or corrupted data."
                                    }
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AppTheme.colors.primaryAccent,
                            contentColor = Color.White
                        ),
                        enabled = jsonText.isNotBlank() && !isRestoring && (preview?.isValid == true)
                    ) {
                        if (isRestoring) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text("Confirm Restore")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = AppTheme.colors.textSecondary)
        Text(text = value, style = MaterialTheme.typography.titleSmall, color = AppTheme.colors.textPrimary)
    }
}


@Composable
fun ExportEncryptedBackupDialog(
    viewModel: SettingsViewModel,
    onDismiss: () -> Unit,
    onExportSuccess: () -> Unit
) {
    val context = LocalContext.current
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var isExporting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val isLengthValid = password.length >= 12
    val isMatch = password.isNotEmpty() && password == confirmPassword

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = AppTheme.colors.surfaceElevated,
            border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "Export Encrypted Backup",
                    style = MaterialTheme.typography.titleLarge,
                    color = AppTheme.colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Protect your financial data with AES-256-GCM authenticated encryption and 600,000 PBKDF2 rounds. Requires a password of at least 12 characters.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppTheme.colors.textSecondary
                )
                Spacer(modifier = Modifier.height(14.dp))

                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        errorMessage = null
                    },
                    label = { Text("Backup Password", color = AppTheme.colors.textSecondary) },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    colors = rupeeFlowTextFieldColors(),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true
                )

                if (password.isNotEmpty() && !isLengthValid) {
                    Text(
                        text = "Password must be at least 12 characters (currently: ${password.length})",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.error,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = {
                        confirmPassword = it
                        errorMessage = null
                    },
                    label = { Text("Confirm Password", color = AppTheme.colors.textSecondary) },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    colors = rupeeFlowTextFieldColors(),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true
                )

                if (confirmPassword.isNotEmpty() && !isMatch) {
                    Text(
                        text = "Passwords do not match",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.error,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                    )
                }

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = errorMessage ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.error
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = AppTheme.colors.textPrimary)
                    ) {
                        Text("Cancel")
                    }

                    Button(
                        onClick = {
                            if (!isLengthValid) {
                                errorMessage = "Password must be at least 12 characters long"
                                return@Button
                            }
                            if (!isMatch) {
                                errorMessage = "Passwords do not match"
                                return@Button
                            }
                            isExporting = true
                            viewModel.exportEncryptedBackup(password) { encrypted ->
                                isExporting = false
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = ClipData.newPlainText("RupeeFlow Encrypted Backup", encrypted)
                                clipboard.setPrimaryClip(clip)
                                Toast.makeText(context, "Encrypted backup copied to clipboard!", Toast.LENGTH_LONG).show()
                                onExportSuccess()
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AppTheme.colors.primaryAccent,
                            contentColor = Color.White
                        ),
                        enabled = isLengthValid && isMatch && !isExporting
                    ) {
                        if (isExporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text("Export")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemePreviewCard(
    title: String,
    subtitle: String,
    paletteColors: List<Color>,
    sampleBackground: Color,
    sampleBorder: Color,
    sampleTextPrimary: Color,
    sampleTextSecondary: Color,
    sampleAccent: Color,
    sampleExpenseColor: Color,
    isSelected: Boolean,
    badgeText: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor = if (isSelected) AppTheme.colors.primaryAccent else AppTheme.colors.cardBorder
    val borderWidth = if (isSelected) 2.dp else 1.dp

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = AppTheme.colors.surface,
        border = BorderStroke(borderWidth, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header: Title, Active Badge, Radio Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.textPrimary
                    )

                    if (badgeText != null) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = AppTheme.colors.surfaceSecondary,
                            border = BorderStroke(1.dp, AppTheme.colors.cardBorder)
                        ) {
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = AppTheme.colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    } else if (isSelected) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = AppTheme.colors.primaryAccentContainer
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(10.dp),
                                    tint = AppTheme.colors.primaryAccent
                                )
                                Text(
                                    text = "Active",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = AppTheme.colors.primaryAccent
                                )
                            }
                        }
                    }
                }

                RadioButton(
                    selected = isSelected,
                    onClick = onClick,
                    enabled = badgeText == null,
                    colors = RadioButtonDefaults.colors(
                        selectedColor = AppTheme.colors.primaryAccent,
                        unselectedColor = AppTheme.colors.textSecondary
                    )
                )
            }

            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = AppTheme.colors.textSecondary
            )

            // Color swatch dots preview
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                paletteColors.forEach { c ->
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(c)
                            .border(1.dp, AppTheme.colors.cardBorder, CircleShape)
                    )
                }
            }

            // Realistic Mini Transaction Sample Card Preview
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = sampleBackground,
                border = BorderStroke(1.dp, sampleBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(sampleAccent.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.ShoppingCart,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = sampleAccent
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Grocery Market",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = sampleTextPrimary
                            )
                            Text(
                                text = "Food & Supplies • Today",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = sampleTextSecondary
                            )
                        }
                    }

                    Text(
                        text = "-₹350.00",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = sampleExpenseColor
                    )
                }
            }

            // Apply Theme Action Button
            if (!isSelected) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AppTheme.colors.surfaceSecondary,
                    border = BorderStroke(1.dp, AppTheme.colors.cardBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onClick)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Apply Theme",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = AppTheme.colors.primaryAccent
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetectionStatusLine(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = AppTheme.colors.textSecondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = AppTheme.colors.textPrimary,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun formatTelemetryTimestamp(timestampMs: Long): String {
    if (timestampMs <= 0L) return "Not recorded"
    val fmt = java.text.SimpleDateFormat("dd MMM, hh:mm a", java.util.Locale.getDefault())
    return fmt.format(java.util.Date(timestampMs))
}

@Composable
private fun SupportedBanksCatalogDialog(onDismiss: () -> Unit) {
    val catalog = remember { com.naman.rupeeflow.data.email.BankEmailSupportCatalog.SUPPORT_CATALOG }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = AppTheme.colors.cardBackground,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Supported Bank Alerts",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = AppTheme.colors.textPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Email detection works only for banks that send transaction alert emails and have an email rule configured.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppTheme.colors.textSecondary
                )
                Spacer(modifier = Modifier.height(12.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    catalog.forEach { info ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(AppTheme.colors.surfaceSecondary)
                                .padding(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = info.bankName,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = AppTheme.colors.textPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (info.emailSupported) "SMS + Email" else "SMS Only",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (info.emailSupported) EmeraldMint else AmberGold,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = info.notes,
                                style = MaterialTheme.typography.bodySmall,
                                color = AppTheme.colors.textSecondary
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("Close")
                }
            }
        }
    }
}
