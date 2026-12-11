package com.naman.rupeeflow.ui.screens.tags

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naman.rupeeflow.data.repository.TagRepository
import com.naman.rupeeflow.data.repository.TransactionRepository
import com.naman.rupeeflow.domain.ledger.PersonalFinancialAggregator
import com.naman.rupeeflow.domain.model.Tag
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.util.CurrencyUtils
import com.naman.rupeeflow.domain.util.safeSumOf
import com.naman.rupeeflow.ui.components.RupeeFlowCard
import com.naman.rupeeflow.ui.components.parseTagColor
import com.naman.rupeeflow.ui.components.rupeeFlowTextFieldColors
import com.naman.rupeeflow.ui.theme.AppTheme
import com.naman.rupeeflow.ui.theme.CoralRed
import com.naman.rupeeflow.ui.theme.EmeraldMint
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class TagSummaryItem(
    val tag: Tag,
    val totalSpentPaise: Long,
    val transactionCount: Int
)

data class TagManagementUiState(
    val isLoading: Boolean = true,
    val tagSummaries: List<TagSummaryItem> = emptyList(),
    val uncategorizedSpentPaise: Long = 0L,
    val uncategorizedCount: Int = 0,
    val errorMessage: String? = null,
    val statusMessage: String? = null
)

class TagManagementViewModel(
    private val tagRepository: TagRepository,
    private val transactionRepository: TransactionRepository
) : ViewModel() {

    private val _statusMessage = MutableStateFlow<String?>(null)
    private val _errorMessage = MutableStateFlow<String?>(null)

    val uiState: StateFlow<TagManagementUiState> = combine(
        tagRepository.getAllTags(),
        transactionRepository.getAllTransactions(),
        _statusMessage,
        _errorMessage
    ) { tags, txns, status, error ->
        val activeTxns = txns.filter { it.transactionStatus == TransactionStatus.ACTIVE }
        val byTag = activeTxns.groupBy { it.tagId ?: it.tag?.id }

        val summaries = tags.map { tag ->
            val matching = byTag[tag.id].orEmpty()
            val spent = matching.safeSumOf { PersonalFinancialAggregator.calculatePersonalExpense(it) }
            TagSummaryItem(
                tag = tag,
                totalSpentPaise = spent,
                transactionCount = matching.size
            )
        }
        val uncatTxns = byTag[null].orEmpty()
        val uncatSpent = uncatTxns.safeSumOf { PersonalFinancialAggregator.calculatePersonalExpense(it) }

        TagManagementUiState(
            isLoading = false,
            tagSummaries = summaries,
            uncategorizedSpentPaise = uncatSpent,
            uncategorizedCount = uncatTxns.size,
            errorMessage = error,
            statusMessage = status
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TagManagementUiState())

    init {
        viewModelScope.launch { tagRepository.ensureDefaultTags() }
    }

    fun createTag(name: String, colorHex: String) {
        viewModelScope.launch {
            try {
                val created = tagRepository.createTag(name, colorHex)
                _errorMessage.value = null
                _statusMessage.value = "Tag '${created.name}' created"
            } catch (e: Exception) {
                _errorMessage.value = e.message ?: "Unable to create tag"
            }
        }
    }

    fun updateTag(tagId: Long, name: String, colorHex: String) {
        viewModelScope.launch {
            try {
                val updated = tagRepository.updateTag(tagId, name, colorHex)
                _errorMessage.value = null
                _statusMessage.value = "Tag '${updated.name}' updated"
            } catch (e: Exception) {
                _errorMessage.value = e.message ?: "Unable to update tag"
            }
        }
    }

    fun deleteTag(tagId: Long) {
        viewModelScope.launch {
            try {
                tagRepository.deleteTag(tagId)
                _errorMessage.value = null
                _statusMessage.value = "Tag deleted; existing transactions remain intact as Uncategorized."
            } catch (e: Exception) {
                _errorMessage.value = e.message ?: "Unable to delete tag"
            }
        }
    }

    fun clearMessages() {
        _errorMessage.value = null
        _statusMessage.value = null
    }
}

private val PRESET_TAG_COLORS = listOf(
    "#6366F1", "#10B981", "#F97316", "#06B6D4",
    "#EC4899", "#8B5CF6", "#EF4444", "#14B8A6",
    "#EAB308", "#F43F5E", "#64748B", "#3B82F6"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagManagementScreen(
    viewModel: TagManagementViewModel,
    onNavigateBack: () -> Unit,
    onFilterTransactionsByTag: ((Long?) -> Unit)? = null
) {
    val state by viewModel.uiState.collectAsState()
    var showCreateDialog by remember { mutableStateOf(false) }
    var editingTag by remember { mutableStateOf<Tag?>(null) }
    var deletingTag by remember { mutableStateOf<Tag?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Spending Tags", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showCreateDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Create Tag", tint = AppTheme.colors.primaryAccent)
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
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            state.errorMessage?.let { err ->
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = CoralRed.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, CoralRed.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(err, color = CoralRed, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                    }
                }
            }
            state.statusMessage?.let { msg ->
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = EmeraldMint.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, EmeraldMint.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(msg, color = EmeraldMint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                    }
                }
            }

            item {
                Button(
                    onClick = { showCreateDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AppTheme.colors.primaryAccent, contentColor = Color.White)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Create Custom Tag", fontWeight = FontWeight.Bold)
                }
            }

            items(state.tagSummaries, key = { it.tag.id }) { item ->
                val tagColor = parseTagColor(item.tag.colorHex)
                RupeeFlowCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .let { mod ->
                            if (onFilterTransactionsByTag != null) {
                                mod.clickable { onFilterTransactionsByTag(item.tag.id) }
                            } else mod
                        }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(tagColor)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = item.tag.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = AppTheme.colors.textPrimary
                                )
                                Text(
                                    text = "${item.transactionCount} transactions • ${CurrencyUtils.formatPaiseToRupees(item.totalSpentPaise)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AppTheme.colors.textSecondary
                                )
                            }
                        }
                        Row {
                            IconButton(onClick = { editingTag = item.tag }) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit Tag", tint = AppTheme.colors.textSecondary)
                            }
                            IconButton(onClick = { deletingTag = item.tag }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete Tag", tint = CoralRed)
                            }
                        }
                    }
                }
            }

            item {
                RupeeFlowCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .let { mod ->
                            if (onFilterTransactionsByTag != null) {
                                mod.clickable { onFilterTransactionsByTag(-1L) }
                            } else mod
                        }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Uncategorized", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = AppTheme.colors.textPrimary)
                            Text(
                                text = "${state.uncategorizedCount} transactions without a tag",
                                style = MaterialTheme.typography.bodySmall,
                                color = AppTheme.colors.textSecondary
                            )
                        }
                        Text(
                            text = CurrencyUtils.formatPaiseToRupees(state.uncategorizedSpentPaise),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = AppTheme.colors.textPrimary
                        )
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        TagEditorDialog(
            title = "Create Tag",
            initialName = "",
            initialColorHex = PRESET_TAG_COLORS.first(),
            onDismiss = { showCreateDialog = false },
            onSave = { name, color ->
                viewModel.createTag(name, color)
                showCreateDialog = false
            }
        )
    }

    editingTag?.let { target ->
        TagEditorDialog(
            title = "Edit Tag",
            initialName = target.name,
            initialColorHex = target.colorHex,
            onDismiss = { editingTag = null },
            onSave = { name, color ->
                viewModel.updateTag(target.id, name, color)
                editingTag = null
            }
        )
    }

    deletingTag?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingTag = null },
            title = { Text("Delete '${target.name}'?", fontWeight = FontWeight.Bold) },
            text = {
                Text("Transactions tagged with '${target.name}' will stay intact and become Uncategorized.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteTag(target.id)
                        deletingTag = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralRed, contentColor = Color.White)
                ) {
                    Text("Delete Tag")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingTag = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun TagEditorDialog(
    title: String,
    initialName: String,
    initialColorHex: String,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    var selectedColor by remember(initialColorHex) { mutableStateOf(initialColorHex) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Tag Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = rupeeFlowTextFieldColors()
                )
                Text("Tag Color", style = MaterialTheme.typography.labelMedium, color = AppTheme.colors.textSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PRESET_TAG_COLORS.take(6).forEach { hex ->
                        val col = parseTagColor(hex)
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(col)
                                .clickable { selectedColor = hex }
                                .let {
                                    if (selectedColor.equals(hex, ignoreCase = true)) {
                                        it.padding(3.dp)
                                    } else it
                                }
                        ) {
                            if (selectedColor.equals(hex, ignoreCase = true)) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.45f))
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PRESET_TAG_COLORS.drop(6).forEach { hex ->
                        val col = parseTagColor(hex)
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(col)
                                .clickable { selectedColor = hex }
                        ) {
                            if (selectedColor.equals(hex, ignoreCase = true)) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.45f))
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, selectedColor) },
                enabled = name.trim().isNotBlank()
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
