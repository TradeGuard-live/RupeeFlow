package com.naman.rupeeflow.ui.screens.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.naman.rupeeflow.domain.model.AnalyticsDateFilter
import com.naman.rupeeflow.domain.util.CurrencyUtils
import com.naman.rupeeflow.ui.components.*
import com.naman.rupeeflow.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalyticsScreen(
    viewModel: AnalyticsViewModel
) {
    val state by viewModel.uiState.collectAsState()
    val data = state.analyticsData
    var showCustomRangeDialog by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Header
            item {
                Text(
                    text = "Financial Analytics",
                    style = MaterialTheme.typography.headlineLarge,
                    color = AppTheme.colors.textPrimary
                )
            }

            // Period Selector Tabs (Weekly, Monthly, Yearly)
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(AppTheme.colors.surfaceSecondary)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("WEEKLY" to "Weekly", "MONTHLY" to "Monthly", "YEARLY" to "Yearly").forEach { (key, label) ->
                        val isSelected = state.selectedDateFilter == null && state.selectedPeriod == key
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) AppTheme.colors.accentContainer else Color.Transparent)
                                .clickable { viewModel.setPeriod(key) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isSelected) AppTheme.colors.primaryAccent else AppTheme.colors.textSecondary,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            }

            // ✅ Date Range Presets (Today, This Week, This Month, Prev Month, 3M, 6M, Year, Custom)
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AnalyticsDateFilter.entries.forEach { preset ->
                        val isSelected = state.selectedDateFilter == preset
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                if (preset == AnalyticsDateFilter.CUSTOM) {
                                    showCustomRangeDialog = true
                                } else {
                                    viewModel.selectDateFilter(if (isSelected) null else preset)
                                }
                            },
                            label = {
                                Text(
                                    text = preset.label,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            leadingIcon = if (preset == AnalyticsDateFilter.CUSTOM) {
                                { Icon(Icons.Default.DateRange, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null
                        )
                    }
                }
            }

            // ✅ Spending Tag Filter Strip
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = state.selectedTagFilterId == null,
                        onClick = { viewModel.selectTagFilter(null) },
                        label = { Text("All Tags") },
                        leadingIcon = { Icon(Icons.Default.Label, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    state.tags.forEach { tag ->
                        val tagColor = parseTagColor(tag.colorHex)
                        FilterChip(
                            selected = state.selectedTagFilterId == tag.id,
                            onClick = { viewModel.selectTagFilter(tag.id) },
                            label = { Text(tag.name) },
                            leadingIcon = {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(tagColor)
                                )
                            }
                        )
                    }
                    FilterChip(
                        selected = state.selectedTagFilterId == AnalyticsViewModel.UNCATEGORIZED_TAG_FILTER_ID,
                        onClick = { viewModel.selectTagFilter(AnalyticsViewModel.UNCATEGORIZED_TAG_FILTER_ID) },
                        label = { Text("Uncategorized") }
                    )
                }
            }

            // Period Navigator (or Active Preset Banner)
            item {
                if (state.selectedDateFilter == null) {
                    PeriodNavigator(
                        label = state.periodInfo,
                        canNavigatePrevious = state.canNavigatePrevious,
                        canNavigateNext = state.canNavigateNext,
                        onPrevious = { viewModel.previousPeriod() },
                        onNext = { viewModel.nextPeriod() },
                        showCurrentPill = state.periodOffset != 0,
                        onCurrent = { viewModel.currentPeriod() },
                        currentPillText = when (state.selectedPeriod) {
                            "WEEKLY" -> "This Week"
                            "YEARLY" -> "This Year"
                            else -> "This Month"
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        contentDescriptionPrefix = state.selectedPeriod.lowercase()
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AppTheme.colors.surfaceSecondary)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${state.selectedDateFilter?.label} • ${state.selectedTagLabel}",
                                style = MaterialTheme.typography.labelLarge,
                                color = AppTheme.colors.textPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = state.periodInfo,
                                style = MaterialTheme.typography.bodySmall,
                                color = AppTheme.colors.textSecondary
                            )
                        }
                        TextButton(onClick = { viewModel.selectDateFilter(null) }) {
                            Text("Reset")
                        }
                    }
                }
            }

            if (data.totalSpentPaise == 0L && data.totalIncomePaise == 0L) {
                item {
                    MascotEmptyState(
                        pose = MascotPose.SAVING,
                        title = "No activity in this period",
                        subtitle = "You have not recorded any expenses or income for this ${state.selectedPeriod.lowercase()}."
                    )
                }
            }

            // Total Spending Card with % change vs previous period
            item {
                RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "TOTAL SPENDING",
                            style = MaterialTheme.typography.labelSmall,
                            color = AppTheme.colors.textSecondary
                        )

                        if (data.percentageChangeVsPrevious != 0f) {
                            val isHigher = data.percentageChangeVsPrevious > 0f
                            val badgeColor = if (isHigher) CoralRed else AppTheme.colors.incomeGreen
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = badgeColor.copy(alpha = 0.15f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (isHigher) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                        contentDescription = null,
                                        tint = badgeColor,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "${kotlin.math.abs(data.percentageChangeVsPrevious).toInt()}% vs prev",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = badgeColor
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = CurrencyUtils.formatPaiseToRupees(data.totalSpentPaise),
                        style = MaterialTheme.typography.displayLarge,
                        color = AppTheme.colors.textPrimary
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = "Daily average: ${CurrencyUtils.formatPaiseToRupees(data.dailyAveragePaise)} • ${data.transactionCount} txns (${state.selectedTagLabel})",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppTheme.colors.textSecondary
                    )
                }
            }

            // ✅ Average & Highest Transaction Cards
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    MiniStatCard(
                        title = "Avg Transaction",
                        amountFormatted = CurrencyUtils.formatPaiseToRupees(data.averageTransactionPaise),
                        accentColor = AppTheme.colors.primaryAccent,
                        modifier = Modifier.weight(1f)
                    )
                    MiniStatCard(
                        title = "Highest Transaction",
                        amountFormatted = CurrencyUtils.formatPaiseToRupees(data.highestTransactionPaise),
                        accentColor = CoralRed,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Income & Savings Cards
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    MiniStatCard(
                        title = "Income Recorded",
                        amountFormatted = CurrencyUtils.formatPaiseToRupees(data.totalIncomePaise),
                        accentColor = AppTheme.colors.incomeGreen,
                        modifier = Modifier.weight(1f)
                    )
                    MiniStatCard(
                        title = "Savings",
                        amountFormatted = CurrencyUtils.formatPaiseToRupees(data.totalSavingsPaise),
                        accentColor = AppTheme.colors.primaryAccent,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Cash vs Online Breakdown
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    MiniStatCard(
                        title = "Online Spending",
                        amountFormatted = CurrencyUtils.formatPaiseToRupees(data.onlineSpendingPaise),
                        accentColor = AppTheme.colors.primaryAccent,
                        modifier = Modifier.weight(1f)
                    )
                    MiniStatCard(
                        title = "Cash Spending",
                        amountFormatted = CurrencyUtils.formatPaiseToRupees(data.cashSpendingPaise),
                        accentColor = AmberGold,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Spending Trend Chart (With Month/Year Info & Line/Bar Toggle)
            item {
                var isBarChart by remember { mutableStateOf(true) }

                RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Spending Trend",
                            style = MaterialTheme.typography.titleMedium,
                            color = AppTheme.colors.textPrimary
                        )

                        // Toggle between Line and Bar Chart
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(AppTheme.colors.surfaceSecondary)
                                .padding(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            IconButton(
                                onClick = { isBarChart = true },
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isBarChart) AppTheme.colors.accentContainer else Color.Transparent)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.BarChart,
                                    contentDescription = "Bar Chart",
                                    tint = if (isBarChart) AppTheme.colors.primaryAccent else AppTheme.colors.textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            IconButton(
                                onClick = { isBarChart = false },
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (!isBarChart) AppTheme.colors.accentContainer else Color.Transparent)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ShowChart,
                                    contentDescription = "Line Chart",
                                    tint = if (!isBarChart) AppTheme.colors.primaryAccent else AppTheme.colors.textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Month/Period Navigation Row: [ < ] November 2026 [ > ]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AppTheme.colors.surfaceSecondary.copy(alpha = 0.5f))
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { viewModel.previousPeriod() },
                            enabled = state.canNavigatePrevious,
                            modifier = Modifier.size(38.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ChevronLeft,
                                contentDescription = "Previous ${state.selectedPeriod.lowercase()}",
                                tint = if (state.canNavigatePrevious) AppTheme.colors.primaryAccent else AppTheme.colors.textTertiary
                            )
                        }

                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = state.periodInfo,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = AppTheme.colors.textPrimary
                            )
                            if (state.periodOffset != 0) {
                                Text(
                                    text = when (state.selectedPeriod) {
                                        "WEEKLY" -> "Return to This Week"
                                        "YEARLY" -> "Return to This Year"
                                        else -> "Return to This Month"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppTheme.colors.primaryAccent,
                                    fontSize = 10.sp,
                                    modifier = Modifier.clickable { viewModel.currentPeriod() }
                                )
                            }
                        }

                        IconButton(
                            onClick = { viewModel.nextPeriod() },
                            enabled = state.canNavigateNext,
                            modifier = Modifier.size(38.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = "Next ${state.selectedPeriod.lowercase()}",
                                tint = if (state.canNavigateNext) AppTheme.colors.primaryAccent else AppTheme.colors.textTertiary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    if (isBarChart) {
                        CustomBarChart(data = data.dailySpendingTrend, modifier = Modifier.fillMaxWidth())
                    } else {
                        CustomLineChart(data = data.dailySpendingTrend, modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            // Category Distribution Donut Chart
            item {
                RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Category Distribution",
                        style = MaterialTheme.typography.titleMedium,
                        color = AppTheme.colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    CustomDonutChart(
                        breakdown = data.categoryBreakdown,
                        totalAmountPaise = data.totalSpentPaise,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // ✅ Tag-Wise Spending Breakdown
            if (data.tagBreakdown.isNotEmpty()) {
                item {
                    RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Spending by Tag",
                            style = MaterialTheme.typography.titleMedium,
                            color = AppTheme.colors.textPrimary
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        data.tagBreakdown.forEachIndexed { idx, item ->
                            val tagColor = parseTagColor(item.colorHex)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(tagColor)
                                    )
                                    Column {
                                        Text(
                                            text = item.displayName,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = AppTheme.colors.textPrimary,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "${item.transactionCount} txns • Avg ${CurrencyUtils.formatPaiseToRupees(item.averageTransactionPaise)} • Max ${CurrencyUtils.formatPaiseToRupees(item.highestTransactionPaise)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = AppTheme.colors.textSecondary
                                        )
                                    }
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = CurrencyUtils.formatPaiseToRupees(item.totalSpentPaise),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = AppTheme.colors.textPrimary,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = String.format("%.1f%%", item.percentageOfTotal),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = AppTheme.colors.textSecondary
                                    )
                                }
                            }
                            if (idx < data.tagBreakdown.lastIndex) {
                                HorizontalDivider(color = AppTheme.colors.divider)
                            }
                        }
                    }
                }
            }

            // Friends Debt & Credit Overview in Analytics
            item {
                RupeeFlowCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Friend Debt & Credit Position",
                        style = MaterialTheme.typography.titleMedium,
                        color = AppTheme.colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(text = "Total Friends Owe You", style = MaterialTheme.typography.bodyMedium, color = AppTheme.colors.textSecondary)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = CurrencyUtils.formatPaiseToRupees(state.totalOwedToMe),
                                style = MaterialTheme.typography.titleLarge,
                                color = AppTheme.colors.incomeGreen
                            )
                        }

                        Column(horizontalAlignment = Alignment.End) {
                            Text(text = "Total You Owe Friends", style = MaterialTheme.typography.bodyMedium, color = AppTheme.colors.textSecondary)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = CurrencyUtils.formatPaiseToRupees(state.totalIOwe),
                                style = MaterialTheme.typography.titleLarge,
                                color = CoralRed
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCustomRangeDialog) {
        val dateRangePickerState = rememberDateRangePickerState(
            initialSelectedStartDateMillis = state.customStartMillis,
            initialSelectedEndDateMillis = state.customEndMillis
        )
        DatePickerDialog(
            onDismissRequest = { showCustomRangeDialog = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val s = dateRangePickerState.selectedStartDateMillis
                        val e = dateRangePickerState.selectedEndDateMillis ?: s
                        if (s != null && e != null) {
                            viewModel.setCustomDateRange(s, e)
                        }
                        showCustomRangeDialog = false
                    },
                    enabled = dateRangePickerState.selectedStartDateMillis != null
                ) {
                    Text("Apply")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomRangeDialog = false }) {
                    Text("Cancel")
                }
            }
        ) {
            DateRangePicker(state = dateRangePickerState, modifier = Modifier.height(420.dp))
        }
    }
}
