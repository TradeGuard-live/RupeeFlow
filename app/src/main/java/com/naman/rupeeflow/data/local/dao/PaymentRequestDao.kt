package com.naman.rupeeflow.data.local.dao

import androidx.room.*
import com.naman.rupeeflow.data.local.entity.PaymentRequestEntity
import com.naman.rupeeflow.domain.model.SettlementPaymentStatus
import com.naman.rupeeflow.domain.model.SettlementVerificationStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface PaymentRequestDao {
    @Query("SELECT * FROM payment_requests ORDER BY createdAt DESC")
    fun getAllRequests(): Flow<List<PaymentRequestEntity>>

    @Query("SELECT * FROM payment_requests ORDER BY createdAt DESC")
    suspend fun getAllRequestsList(): List<PaymentRequestEntity>

    @Query("SELECT * FROM payment_requests WHERE requestId = :requestId LIMIT 1")
    suspend fun getByRequestId(requestId: String): PaymentRequestEntity?

    @Query("SELECT * FROM payment_requests WHERE requestId = :requestId LIMIT 1")
    fun getByRequestIdFlow(requestId: String): Flow<PaymentRequestEntity?>

    @Query("SELECT * FROM payment_requests WHERE status IN ('CREATED', 'INITIATED', 'PENDING_VERIFICATION') ORDER BY createdAt DESC")
    suspend fun getOpenRequestsList(): List<PaymentRequestEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(request: PaymentRequestEntity)

    @Update
    suspend fun update(request: PaymentRequestEntity)

    @Query("""
        UPDATE payment_requests
        SET openedAt = :openedAt,
            updatedAt = :openedAt
        WHERE requestId = :requestId
    """)
    suspend fun markOpened(requestId: String, openedAt: Long = System.currentTimeMillis())

    @Query("""
        UPDATE payment_requests
        SET status = :status,
            verificationStatus = :verificationStatus,
            matchedUtr = COALESCE(:matchedUtr, matchedUtr),
            updatedAt = :updatedAt
        WHERE requestId = :requestId
    """)
    suspend fun updateStatus(
        requestId: String,
        status: SettlementPaymentStatus,
        verificationStatus: SettlementVerificationStatus,
        matchedUtr: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )
}
