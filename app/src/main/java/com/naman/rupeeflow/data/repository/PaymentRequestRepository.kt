package com.naman.rupeeflow.data.repository

import com.naman.rupeeflow.data.local.dao.PaymentRequestDao
import com.naman.rupeeflow.data.local.entity.PaymentRequestEntity
import com.naman.rupeeflow.domain.model.PaymentRequest
import com.naman.rupeeflow.domain.model.SettlementPaymentStatus
import com.naman.rupeeflow.domain.model.SettlementVerificationStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface PaymentRequestRepository {
    fun getAllRequests(): Flow<List<PaymentRequest>>
    suspend fun getByRequestId(requestId: String): PaymentRequest?
    fun getByRequestIdFlow(requestId: String): Flow<PaymentRequest?>
    suspend fun getOpenRequestsList(): List<PaymentRequest>
    suspend fun save(request: PaymentRequest)
    suspend fun markOpened(requestId: String)
    suspend fun updateStatus(
        requestId: String,
        status: SettlementPaymentStatus,
        verificationStatus: SettlementVerificationStatus,
        matchedUtr: String? = null
    )
}

class PaymentRequestRepositoryImpl(
    private val dao: PaymentRequestDao
) : PaymentRequestRepository {

    override fun getAllRequests(): Flow<List<PaymentRequest>> =
        dao.getAllRequests().map { list -> list.map { it.toDomain() } }

    override suspend fun getByRequestId(requestId: String): PaymentRequest? =
        dao.getByRequestId(requestId)?.toDomain()

    override fun getByRequestIdFlow(requestId: String): Flow<PaymentRequest?> =
        dao.getByRequestIdFlow(requestId).map { it?.toDomain() }

    override suspend fun getOpenRequestsList(): List<PaymentRequest> =
        dao.getOpenRequestsList().map { it.toDomain() }

    override suspend fun save(request: PaymentRequest) {
        dao.upsert(request.toEntity())
    }

    override suspend fun markOpened(requestId: String) {
        dao.markOpened(requestId, System.currentTimeMillis())
    }

    override suspend fun updateStatus(
        requestId: String,
        status: SettlementPaymentStatus,
        verificationStatus: SettlementVerificationStatus,
        matchedUtr: String?
    ) {
        dao.updateStatus(requestId, status, verificationStatus, matchedUtr, System.currentTimeMillis())
    }

    private fun PaymentRequestEntity.toDomain() = PaymentRequest(
        requestId = requestId,
        friendId = friendId,
        settlementId = settlementId,
        transactionId = transactionId,
        receiverName = receiverName,
        receiverUpiId = receiverUpiId,
        amountPaise = amountPaise,
        title = title,
        description = description,
        paymentUrl = paymentUrl,
        status = status,
        verificationStatus = verificationStatus,
        matchedUtr = matchedUtr,
        createdAt = createdAt,
        expiresAt = expiresAt,
        updatedAt = updatedAt,
        openedAt = openedAt
    )

    private fun PaymentRequest.toEntity() = PaymentRequestEntity(
        requestId = requestId,
        friendId = friendId,
        settlementId = settlementId,
        transactionId = transactionId,
        receiverName = receiverName,
        receiverUpiId = receiverUpiId,
        amountPaise = amountPaise,
        title = title,
        description = description,
        paymentUrl = paymentUrl,
        status = status,
        verificationStatus = verificationStatus,
        matchedUtr = matchedUtr,
        createdAt = createdAt,
        expiresAt = expiresAt,
        updatedAt = updatedAt,
        openedAt = openedAt
    )
}
