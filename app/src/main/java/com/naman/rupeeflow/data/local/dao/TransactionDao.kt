package com.naman.rupeeflow.data.local.dao

import androidx.room.*
import com.naman.rupeeflow.data.local.entity.ExpenseAllocationEntity
import com.naman.rupeeflow.data.local.entity.TransactionEntity
import com.naman.rupeeflow.data.local.entity.TransactionItemAllocationEntity
import com.naman.rupeeflow.data.local.entity.TransactionItemEntity
import com.naman.rupeeflow.data.local.entity.TransactionParticipantEntity
import com.naman.rupeeflow.data.local.entity.TransactionTagEntity
import com.naman.rupeeflow.domain.model.TransactionStatus
import kotlinx.coroutines.flow.Flow

data class TransactionWithParticipants(
    @Embedded val transaction: TransactionEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "transactionId"
    )
    val participants: List<TransactionParticipantEntity>,
    @Relation(
        parentColumn = "id",
        entityColumn = "transactionId"
    )
    val allocations: List<ExpenseAllocationEntity> = emptyList(),
    @Relation(
        parentColumn = "id",
        entityColumn = "transactionId"
    )
    val items: List<TransactionItemEntity> = emptyList(),
    @Relation(
        parentColumn = "id",
        entityColumn = "transactionId"
    )
    val itemAllocations: List<TransactionItemAllocationEntity> = emptyList(),
    // ✅ Query-level relation loading all assigned tags per transaction without schema changes
    @Relation(
        parentColumn = "id",
        entityColumn = "transactionId"
    )
    val tagMappings: List<TransactionTagEntity> = emptyList()
)

@Dao
interface TransactionDao {

    @androidx.room.Transaction
    @Query("SELECT * FROM transactions ORDER BY transactionDate DESC, id DESC")
    fun getAllTransactions(): Flow<List<TransactionWithParticipants>>

    @androidx.room.Transaction
    @Query("SELECT * FROM transactions ORDER BY transactionDate DESC, id DESC")
    suspend fun getAllTransactionsList(): List<TransactionWithParticipants>

    @androidx.room.Transaction
    @Query("SELECT * FROM transactions WHERE transactionStatus = :status ORDER BY transactionDate DESC, id DESC")
    fun getTransactionsByStatus(status: TransactionStatus): Flow<List<TransactionWithParticipants>>

    @androidx.room.Transaction
    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun getTransactionById(id: Long): TransactionWithParticipants?

    @androidx.room.Transaction
    @Query("SELECT * FROM transactions WHERE id = :id")
    fun getTransactionByIdFlow(id: Long): Flow<TransactionWithParticipants?>

    @androidx.room.Transaction
    @Query("SELECT * FROM transactions WHERE expenseGroupId = :expenseGroupId ORDER BY transactionDate DESC, id DESC")
    fun getTransactionsForExpenseGroup(expenseGroupId: Long): Flow<List<TransactionWithParticipants>>

    @androidx.room.Transaction
    @Query("SELECT * FROM transactions WHERE expenseGroupId = :expenseGroupId ORDER BY transactionDate DESC, id DESC")
    suspend fun getTransactionsForExpenseGroupList(expenseGroupId: Long): List<TransactionWithParticipants>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransactionEntity(transaction: TransactionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertParticipantEntities(participants: List<TransactionParticipantEntity>)

    @Update
    suspend fun updateTransactionEntity(transaction: TransactionEntity): Int

    @Query("DELETE FROM transaction_participants WHERE transactionId = :transactionId")
    suspend fun deleteParticipantsForTransaction(transactionId: Long)

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteTransactionById(id: Long)

    @Query("UPDATE transactions SET expenseGroupName = :newName WHERE expenseGroupId = :expenseGroupId")
    suspend fun updateExpenseGroupNameForGroup(expenseGroupId: Long, newName: String)

    @Query("UPDATE transactions SET transactionStatus = :status WHERE id = :id")
    suspend fun updateTransactionStatus(id: Long, status: TransactionStatus)

    @Query("UPDATE transactions SET tagId = :tagId, updatedAt = :updatedAt WHERE id = :transactionId")
    suspend fun updateTransactionTag(transactionId: Long, tagId: Long?, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE transactions SET tagId = NULL WHERE tagId = :tagId")
    suspend fun clearTagFromTransactions(tagId: Long)

    @Query("SELECT * FROM transactions WHERE referenceNumber = :refNumber LIMIT 1")
    suspend fun findByReferenceNumber(refNumber: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE upiReferenceNumber = :upiRef LIMIT 1")
    suspend fun findByUpiReferenceNumber(upiRef: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE internalTransactionId = :internalId LIMIT 1")
    suspend fun findByInternalTransactionId(internalId: String): TransactionEntity?

    @androidx.room.Transaction
    @Query("SELECT * FROM transactions WHERE transactionStatus IN ('PENDING', 'FAILED', 'CANCELLED') ORDER BY transactionDate DESC, id DESC")
    fun getUnconfirmedPaymentTransactions(): Flow<List<TransactionWithParticipants>>

    @androidx.room.Transaction
    @Query("SELECT * FROM transactions WHERE transactionStatus = 'PENDING' ORDER BY transactionDate DESC, id DESC")
    suspend fun getPendingPaymentTransactionsList(): List<TransactionWithParticipants>

    @Query("SELECT * FROM transactions WHERE amountPaise = :amountPaise AND transactionDate BETWEEN :startMillis AND :endMillis")
    suspend fun findSimilarRecent(amountPaise: Long, startMillis: Long, endMillis: Long): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE amountPaise = :amountPaise AND transactionDate BETWEEN :startMillis AND :endMillis LIMIT 1")
    suspend fun findDuplicate(amountPaise: Long, startMillis: Long, endMillis: Long): TransactionEntity?

    @Query("""
        SELECT categoryId FROM transactions 
        WHERE (
            (merchantName IS NOT NULL AND LOWER(TRIM(merchantName)) = LOWER(TRIM(:merchant)))
            OR (:norm != '' AND merchantNormalized IS NOT NULL AND merchantNormalized = :norm)
            OR (title IS NOT NULL AND LOWER(TRIM(title)) = LOWER(TRIM(:merchant)))
            OR (:norm != '' AND title IS NOT NULL AND LOWER(TRIM(title)) = LOWER(TRIM(:norm)))
            OR (merchantName IS NOT NULL AND LOWER(TRIM(merchantName)) LIKE LOWER(TRIM(:merchant)) || '%')
            OR (title IS NOT NULL AND LOWER(TRIM(title)) LIKE LOWER(TRIM(:merchant)) || '%')
        ) 
        AND categoryId > 0 
        AND transactionStatus = 'ACTIVE'
        ORDER BY 
            CASE 
                WHEN (merchantName IS NOT NULL AND LOWER(TRIM(merchantName)) = LOWER(TRIM(:merchant))) THEN 1
                WHEN (:norm != '' AND merchantNormalized IS NOT NULL AND merchantNormalized = :norm) THEN 2
                WHEN (title IS NOT NULL AND LOWER(TRIM(title)) = LOWER(TRIM(:merchant))) THEN 3
                ELSE 4
            END ASC,
            transactionDate DESC 
        LIMIT 1
    """)
    suspend fun findLatestCategoryForMerchant(merchant: String, norm: String): Long?

    @androidx.room.Transaction
    @Query("SELECT * FROM transactions WHERE merchantName = :merchantName AND latitude IS NOT NULL AND longitude IS NOT NULL ORDER BY transactionDate DESC LIMIT 1")
    suspend fun findLatestLocationByMerchant(merchantName: String): TransactionWithParticipants?

    @Query("UPDATE transactions SET latitude = NULL, longitude = NULL, accuracyMeters = NULL, locationCapturedAt = NULL, locationSource = NULL, locationLabel = NULL, googleMapsUrl = NULL")
    suspend fun clearAllLocations()

    @Query("DELETE FROM expense_allocations WHERE transactionId = :transactionId")
    suspend fun deleteAllocationsForTransaction(transactionId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllocationEntities(allocations: List<ExpenseAllocationEntity>)

    @Query("SELECT * FROM expense_allocations WHERE transactionId = :transactionId ORDER BY allocationDate ASC")
    suspend fun getAllocationsForTransaction(transactionId: Long): List<ExpenseAllocationEntity>

    @Query("DELETE FROM transaction_items WHERE transactionId = :transactionId")
    suspend fun deleteItemsForTransaction(transactionId: Long)

    @Query("DELETE FROM transaction_item_allocations WHERE transactionId = :transactionId")
    suspend fun deleteItemAllocationsForTransaction(transactionId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItemEntity(item: TransactionItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItemEntities(items: List<TransactionItemEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItemAllocationEntities(allocations: List<TransactionItemAllocationEntity>)

    @Query("SELECT * FROM transaction_items WHERE transactionId = :transactionId ORDER BY id ASC")
    suspend fun getItemsForTransaction(transactionId: Long): List<TransactionItemEntity>

    @Query("SELECT * FROM transaction_item_allocations WHERE transactionId = :transactionId ORDER BY id ASC")
    suspend fun getItemAllocationsForTransaction(transactionId: Long): List<TransactionItemAllocationEntity>

    // Atomic save/update inside a single Room transaction
    // Enforces strict share balance validation, duplicate participant rejection,
    // safe participant replacement, and deterministic allocation persistence.
    @androidx.room.Transaction
    suspend fun saveTransactionWithParticipants(
        transaction: TransactionEntity,
        participants: List<TransactionParticipantEntity>
    ): Long {
        return saveTransactionWithParticipantsAndAllocations(transaction, participants, emptyList(), emptyList())
    }

    @androidx.room.Transaction
    suspend fun saveTransactionWithParticipantsAndAllocations(
        transaction: TransactionEntity,
        participants: List<TransactionParticipantEntity>,
        allocations: List<ExpenseAllocationEntity>,
        itemsWithAllocations: List<Pair<TransactionItemEntity, List<TransactionItemAllocationEntity>>> = emptyList()
    ): Long {
        require(transaction.amountPaise > 0L) { "Transaction amount must be greater than zero" }

        if (participants.isNotEmpty()) {
            val totalSharePaise = participants.sumOf { it.shareAmountPaise }
            require(totalSharePaise == transaction.amountPaise) {
                "Participant shares ($totalSharePaise paise) must strictly equal total amount (${transaction.amountPaise} paise)"
            }
            val friendIds = participants.map { it.friendId }
            require(friendIds.distinct().size == friendIds.size) {
                "Duplicate participants are not allowed"
            }
            require(participants.all { it.shareAmountPaise >= 0L }) {
                "Participant shares cannot be negative"
            }
        }

        if (transaction.isSpread && allocations.isNotEmpty()) {
            val totalAllocated = allocations.sumOf { it.amountPaise }
            require(totalAllocated == transaction.amountPaise) {
                "Total allocations ($totalAllocated paise) must strictly equal total amount (${transaction.amountPaise} paise)"
            }
        }

        val txnId = if (transaction.id == 0L) {
            insertTransactionEntity(transaction)
        } else {
            deleteParticipantsForTransaction(transaction.id)
            deleteAllocationsForTransaction(transaction.id)
            deleteItemAllocationsForTransaction(transaction.id)
            deleteItemsForTransaction(transaction.id)
            val rows = updateTransactionEntity(transaction)
            if (rows == 0) {
                insertTransactionEntity(transaction)
            } else {
                transaction.id
            }
        }

        if (participants.isNotEmpty()) {
            val updatedParticipants = participants.map { it.copy(id = 0L, transactionId = txnId) }
            insertParticipantEntities(updatedParticipants)
        }

        if (transaction.isSpread && allocations.isNotEmpty()) {
            val updatedAllocations = allocations.map { it.copy(id = 0L, transactionId = txnId) }
            insertAllocationEntities(updatedAllocations)
        }

        if (itemsWithAllocations.isNotEmpty()) {
            for ((itemEntity, itemAllocEntities) in itemsWithAllocations) {
                val savedItemId = insertItemEntity(itemEntity.copy(id = 0L, transactionId = txnId))
                if (itemAllocEntities.isNotEmpty()) {
                    val updatedAllocations = itemAllocEntities.map {
                        it.copy(id = 0L, itemId = savedItemId, transactionId = txnId)
                    }
                    insertItemAllocationEntities(updatedAllocations)
                }
            }
        }

        return txnId
    }
}
