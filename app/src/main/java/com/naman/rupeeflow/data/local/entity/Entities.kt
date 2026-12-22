package com.naman.rupeeflow.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.naman.rupeeflow.domain.model.*

@Entity(
    tableName = "tags",
    indices = [Index(value = ["normalizedName"], unique = true)]
)
data class TagEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val normalizedName: String,
    val colorHex: String = "#6366F1",
    val isDefault: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "transaction_tags",
    primaryKeys = ["transactionId", "tagId"],
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tagId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["transactionId"]),
        Index(value = ["tagId"])
    ]
)
data class TransactionTagEntity(
    val transactionId: Long,
    val tagId: Long,
    val isPrimary: Boolean = true,
    val assignedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "payment_requests",
    indices = [
        Index(value = ["status"]),
        Index(value = ["createdAt"]),
        Index(value = ["expiresAt"]),
        Index(value = ["matchedUtr"]),
        Index(value = ["friendId"]),
        Index(value = ["settlementId"])
    ]
)
data class PaymentRequestEntity(
    @PrimaryKey
    val requestId: String,
    val friendId: Long? = null,
    val settlementId: Long? = null,
    val transactionId: Long? = null,
    val receiverName: String,
    val receiverUpiId: String,
    val amountPaise: Long,
    val title: String,
    val description: String = "",
    val paymentUrl: String,
    val status: SettlementPaymentStatus = SettlementPaymentStatus.CREATED,
    val verificationStatus: SettlementVerificationStatus = SettlementVerificationStatus.PENDING,
    val matchedUtr: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long = System.currentTimeMillis() + 24L * 60L * 60L * 1000L,
    val updatedAt: Long = System.currentTimeMillis(),
    val openedAt: Long? = null
)

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val iconName: String,
    val colorHex: String,
    val isDefault: Boolean = false
)

@Entity(
    tableName = "friends",
    indices = [Index(value = ["name"])]
)
data class FriendEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val phoneNumber: String? = null,
    val email: String? = null,
    val notes: String? = null,
    val profileImagePath: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val isArchived: Boolean = false,
    val upiId: String? = null,
    val upiVerifiedName: String? = null,
    val upiVerificationStatus: FriendUpiVerificationStatus = FriendUpiVerificationStatus.UNVERIFIED,
    val upiLastUpdated: Long? = null
)

@Entity(
    tableName = "transactions",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = FriendEntity::class,
            parentColumns = ["id"],
            childColumns = ["paidByFriendId"],
            onDelete = ForeignKey.RESTRICT // RESTRICT prevents friend deletion from setting paidByFriendId to NULL (ME)
        ),
        ForeignKey(
            entity = FriendGroupEntity::class,
            parentColumns = ["id"],
            childColumns = ["groupId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = ExpenseGroupEntity::class,
            parentColumns = ["id"],
            childColumns = ["expenseGroupId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["categoryId"]),
        Index(value = ["paidByFriendId"]),
        Index(value = ["groupId"]),
        Index(value = ["expenseGroupId"]),
        Index(value = ["transactionDate"]),
        Index(value = ["transactionType"]),
        Index(value = ["transactionStatus"]),
        Index(value = ["source"]),
        Index(value = ["tagId"]),
        Index(value = ["referenceNumber"]),
        Index(value = ["upiReferenceNumber"]),
        Index(value = ["internalTransactionId"]),
        Index(value = ["isSpread"])
    ]
)
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val title: String,
    val description: String = "",
    val amountPaise: Long,
    val categoryId: Long,
    val transactionDate: Long,
    val paymentMethod: PaymentMethod = PaymentMethod.UPI,
    val accountSource: String? = null,
    val paidByFriendId: Long? = null, // null represents "ME"
    val splitMethod: SplitMethod = SplitMethod.EQUAL,
    val transactionType: TransactionType = TransactionType.EXPENSE,
    val transactionStatus: TransactionStatus = TransactionStatus.ACTIVE,
    val source: TransactionSource = TransactionSource.MANUAL,
    val merchantName: String? = null,
    val merchantNormalized: String? = null,
    val rawMerchant: String? = null,
    val sourcePackage: String? = null,
    val referenceNumber: String? = null,
    val upiReferenceNumber: String? = null,
    val phoneNumber: String? = null,
    val upiId: String? = null,
    val groupId: Long? = null,
    val expenseGroupId: Long? = null,
    val expenseGroupName: String? = null,
    val billImagePath: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracyMeters: Float? = null,
    val locationCapturedAt: Long? = null,
    val locationSource: LocationSource? = null,
    val locationLabel: String? = null,
    val googleMapsUrl: String? = null,
    val isSpread: Boolean = false,
    val spreadDurationDays: Int = 1,
    val spreadStartDate: Long? = null,
    val spreadEndDate: Long? = null,
    val internalTransactionId: String? = null,
    val reconciliationSource: String? = null,
    val reconciledAt: Long? = null,
    val bankConfirmationArrived: Boolean = false,
    val upiFailureReason: String? = null,
    val tagId: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "expense_allocations",
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["transactionId"]),
        Index(value = ["allocationDate"])
    ]
)
data class ExpenseAllocationEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val transactionId: Long,
    val allocationDate: Long,
    val amountPaise: Long,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "transaction_items",
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["transactionId"])
    ]
)
data class TransactionItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val transactionId: Long,
    val name: String,
    val quantity: Int = 1,
    val unitPricePaise: Long,
    val totalAmountPaise: Long,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "transaction_item_allocations",
    foreignKeys = [
        ForeignKey(
            entity = TransactionItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["itemId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = FriendEntity::class,
            parentColumns = ["id"],
            childColumns = ["friendId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["itemId"]),
        Index(value = ["transactionId"]),
        Index(value = ["friendId"])
    ]
)
data class TransactionItemAllocationEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val itemId: Long,
    val transactionId: Long,
    val friendId: Long?, // null represents "ME"
    val allocatedAmountPaise: Long
)

@Entity(
    tableName = "transaction_participants",
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = FriendEntity::class,
            parentColumns = ["id"],
            childColumns = ["friendId"],
            onDelete = ForeignKey.RESTRICT // RESTRICT prevents friend deletion from setting friendId to NULL (ME)
        )
    ],
    indices = [
        Index(value = ["transactionId"]),
        Index(value = ["friendId"])
    ]
)
data class TransactionParticipantEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val transactionId: Long,
    val friendId: Long?, // null represents "ME"
    val shareAmountPaise: Long,
    val percentage: Double = 0.0,
    val splitMethod: SplitMethod = SplitMethod.EQUAL
)

@Entity(
    tableName = "settlements",
    foreignKeys = [
        ForeignKey(
            entity = FriendEntity::class,
            parentColumns = ["id"],
            childColumns = ["payerId"],
            onDelete = ForeignKey.RESTRICT // RESTRICT prevents friend deletion from setting payerId to NULL (ME)
        ),
        ForeignKey(
            entity = FriendEntity::class,
            parentColumns = ["id"],
            childColumns = ["receiverId"],
            onDelete = ForeignKey.RESTRICT // RESTRICT prevents friend deletion from setting receiverId to NULL (ME)
        )
    ],
    indices = [
        Index(value = ["payerId"]),
        Index(value = ["receiverId"]),
        Index(value = ["settlementDate"]),
        Index(value = ["groupId"])
    ]
)
data class SettlementEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val payerId: Long?, // null represents "ME"
    val receiverId: Long?, // null represents "ME"
    val amountPaise: Long,
    val settlementDate: Long,
    val paymentMethod: PaymentMethod = PaymentMethod.UPI,
    val referenceNumber: String? = null,
    val notes: String? = null,
    val groupId: Long? = null,
    val proofImagePath: String? = null,
    val isReversed: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val upiPaymentStatus: SettlementPaymentStatus = SettlementPaymentStatus.SUCCESS,
    val upiVerificationStatus: SettlementVerificationStatus = SettlementVerificationStatus.MANUAL_UNVERIFIED,
    val upiTransactionRef: String? = null,
    val upiResponseRaw: String? = null,
    val upiPayerVpa: String? = null,
    val upiReceiverVpa: String? = null,
    val tagId: Long? = null
)

// Group Activity entity for tracking timeline events inside Split Pro groups
@Entity(
    tableName = "group_activities",
    foreignKeys = [
        ForeignKey(
            entity = ExpenseGroupEntity::class,
            parentColumns = ["id"],
            childColumns = ["groupId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["groupId"]),
        Index(value = ["timestamp"])
    ]
)
data class GroupActivityEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val groupId: Long,
    val activityType: String,
    val actorName: String,
    val description: String,
    val amountPaise: Long? = null,
    val targetId: Long? = null,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "pending_transactions",
    indices = [
        Index(value = ["status"]),
        Index(value = ["timestamp"]),
        Index(value = ["referenceNumber"]),
        Index(value = ["upiReferenceNumber"])
    ]
)
data class PendingTransactionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val detectedAmountPaise: Long,
    val detectedType: TransactionType = TransactionType.EXPENSE,
    val detectedBank: String? = null,
    val detectedAccount: String? = null,
    val detectedMerchant: String? = null,
    val rawMerchant: String? = null,
    val merchantNormalized: String? = null,
    // ✅ Preserves extracted transaction title independently of nullable merchant
    val detectedTitle: String? = null,
    val sourcePackage: String? = null,
    val phoneNumber: String? = null,
    val upiId: String? = null,
    val referenceNumber: String? = null,
    val upiReferenceNumber: String? = null,
    val rawContent: String,
    val timestamp: Long,
    val status: PendingStatus = PendingStatus.PENDING,
    val source: TransactionSource = TransactionSource.SMS,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracyMeters: Float? = null,
    val locationCapturedAt: Long? = null,
    val locationSource: LocationSource? = null,
    val locationLabel: String? = null,
    val googleMapsUrl: String? = null,
    val tagId: Long? = null,
    val verificationStatus: SettlementVerificationStatus? = null,
    val reviewReason: String? = null
)

// Friend Group entities for organizing friends into custom groups
@Entity(tableName = "friend_groups")
data class FriendGroupEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val description: String? = null,
    val iconName: String? = null,
    val colorHex: String? = null,
    val groupImagePath: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

// Expense Group entities for organizing transactions into events/trips
@Entity(
    tableName = "expense_groups",
    indices = [
        Index(value = ["name"]),
        Index(value = ["linkedFriendGroupId"])
    ]
)
data class ExpenseGroupEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    @ColumnInfo(defaultValue = "'OFFLINE'")
    val syncMode: String = "OFFLINE",
    val description: String? = null,
    val destination: String? = null,
    val startDate: Long? = null,
    val endDate: Long? = null,
    val coverImageUri: String? = null,
    val iconName: String? = null,
    val colorHex: String? = null,
    val linkedFriendGroupId: Long? = null,
    val groupType: String = "CUSTOM",
    val currencyCode: String = "INR",
    val simplifyDebts: Boolean = true,
    val isArchived: Boolean = false,
    val archivedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

// Report Draft entity for saving customized report configurations and exclusions
@Entity(tableName = "report_drafts")
data class ReportDraftEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val periodType: ReportPeriodType = ReportPeriodType.MONTHLY,
    val startDate: Long,
    val endDate: Long,
    val excludedTransactionIdsJson: String = "[]",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "friend_group_members",
    primaryKeys = ["groupId", "friendId"],
    foreignKeys = [
        ForeignKey(
            entity = FriendGroupEntity::class,
            parentColumns = ["id"],
            childColumns = ["groupId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = FriendEntity::class,
            parentColumns = ["id"],
            childColumns = ["friendId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["groupId"]),
        Index(value = ["friendId"])
    ]
)
data class FriendGroupMemberEntity(
    val groupId: Long,
    val friendId: Long,
    val addedAt: Long = System.currentTimeMillis()
)

// Dynamic smart input ranking entity for adaptive user suggestions
@Entity(
    tableName = "input_usage",
    indices = [Index(value = ["fieldType", "optionId"], unique = true)]
)
data class InputUsageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val fieldType: String,
    val optionId: String,
    val usageCount: Long = 1,
    val lastUsedAt: Long = System.currentTimeMillis(),
    val preferenceScore: Double = 0.0
)

// Savings Goals & Dated Savings Entries Entities
@Entity(
    tableName = "savings_goals",
    indices = [
        Index(value = ["status"]),
        Index(value = ["category"])
    ]
)
data class SavingsGoalEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val description: String? = null,
    val targetAmountPaise: Long,
    val targetDate: Long? = null,
    val category: SavingsGoalCategory = SavingsGoalCategory.CUSTOM,
    val imageUri: String? = null,
    val colorHex: String = "#FFAD91",
    val priority: SavingsGoalPriority = SavingsGoalPriority.MEDIUM,
    val status: SavingsGoalStatus = SavingsGoalStatus.ACTIVE,
    val currentSavedPaise: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "savings_entries",
    foreignKeys = [
        ForeignKey(
            entity = SavingsGoalEntity::class,
            parentColumns = ["id"],
            childColumns = ["goalId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["goalId"]),
        Index(value = ["entryDate"]),
        Index(value = ["entryType"])
    ]
)
data class SavingsEntryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val goalId: Long,
    val amountPaise: Long,
    val entryType: SavingsEntryType = SavingsEntryType.DEPOSIT,
    val entryDate: Long,
    val createdAt: Long = System.currentTimeMillis(),
    val description: String,
    val paymentMethod: String? = null,
    val note: String? = null
)

