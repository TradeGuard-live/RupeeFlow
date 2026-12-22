package com.naman.rupeeflow.domain.shared

import com.naman.rupeeflow.domain.model.*
import com.naman.rupeeflow.domain.ledger.LedgerCalculator
import java.security.SecureRandom
import java.util.UUID

/** IDs are opaque and never interpreted as a local friend ID or as "me". */
object SharedIds {
    fun newId(): String = UUID.randomUUID().toString()
    fun invitationToken(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    fun valid(id: String): Boolean = id.matches(Regex("[A-Za-z0-9_-]{1,128}"))
}

enum class SyncMode { OFFLINE, SHARED }
enum class SyncStatus { SYNCED, PENDING, SYNCING, FAILED, CONFLICT }

data class SharedMember(val id: String, val name: String, val uid: String? = null, val active: Boolean = true)
data class SharedExpense(
    val id: String, val creatorUid: String, val payerId: String,
    val title: String, val amountPaise: Long, val participantIds: List<String>,
    val sharesPaise: List<Long>, val kind: String = "EXPENSE", val state: String = "ACTIVE",
    val occurredAt: Long = System.currentTimeMillis(), val version: Long = 0,
    val deleted: Boolean = false
) {
    fun validate(memberIds: Set<String>) {
        require(SharedIds.valid(id) && creatorUid.isNotBlank())
        require(title.isNotBlank() && title.length <= 200)
        require(amountPaise in 1..MAX_AMOUNT)
        require(payerId in memberIds)
        require(participantIds.size in 1..10 && participantIds.size == sharesPaise.size)
        require(participantIds.distinct().size == participantIds.size && memberIds.containsAll(participantIds))
        require(sharesPaise.all { it in 0..MAX_AMOUNT })
        require(sharesPaise.fold(0L, Math::addExact) == amountPaise)
        require(kind in setOf("EXPENSE", "REFUND"))
        require(state in TransactionStatus.entries.map { it.name })
        require(version >= 0 && occurredAt >= 0)
    }
    companion object { const val MAX_AMOUNT = 9_000_000_000_000L }
}

data class SharedSettlement(
    val id: String, val creatorUid: String, val payerId: String, val receiverId: String,
    val amountPaise: Long, val reversed: Boolean = false, val affectsLedger: Boolean = true,
    val occurredAt: Long = System.currentTimeMillis(), val version: Long = 0, val deleted: Boolean = false
) {
    fun validate(memberIds: Set<String>) {
        require(SharedIds.valid(id) && creatorUid.isNotBlank())
        require(payerId != receiverId && payerId in memberIds && receiverId in memberIds)
        require(amountPaise in 1..SharedExpense.MAX_AMOUNT && occurredAt >= 0 && version >= 0)
    }
}

data class SharedDebt(val from: String, val to: String, val amountPaise: Long)
data class SharedLedger(val balances: Map<String, Long>, val debts: List<SharedDebt>)

/** Reuse the tested local calculator through a deterministic, in-memory identity projection.
 * These numbers are never persisted or transmitted. No shared identity maps to null.
 */
object SharedLedgerCalculator {
    fun calculate(members: List<SharedMember>, expenses: List<SharedExpense>, settlements: List<SharedSettlement>): SharedLedger {
        require(members.size in 1..50 && members.map { it.id }.distinct().size == members.size)
        require(members.all { SharedIds.valid(it.id) })
        val ids = members.map { it.id }.sorted()
        val local = ids.mapIndexed { index, id -> id to index.toLong() + 1 }.toMap()
        val reverse = local.entries.associate { it.value to it.key }
        expenses.forEach { it.validate(local.keys) }
        settlements.forEach { it.validate(local.keys) }
        // Prevent saturation from masking an invalid ledger, preserving existing SafeMath behavior otherwise.
        (expenses.map { it.amountPaise } + settlements.map { it.amountPaise }).fold(0L, Math::addExact)
        val result = LedgerCalculator.computeGroupBalances(1,
            expenses.filterNot { it.deleted }.map { e -> Transaction(
                title = e.title, amountPaise = e.amountPaise, paidByFriendId = local.getValue(e.payerId),
                transactionType = TransactionType.valueOf(e.kind), transactionStatus = TransactionStatus.valueOf(e.state),
                participants = e.participantIds.mapIndexed { i, id -> TransactionParticipant(friendId = local.getValue(id), shareAmountPaise = e.sharesPaise[i]) }
            ) },
            settlements.filterNot { it.deleted }.map { s -> Settlement(
                payerId = local.getValue(s.payerId), receiverId = local.getValue(s.receiverId), amountPaise = s.amountPaise,
                isReversed = s.reversed, paymentMethod = PaymentMethod.CASH,
                upiPaymentStatus = if (s.affectsLedger) SettlementPaymentStatus.SUCCESS else SettlementPaymentStatus.FAILED
            ) }, members.map { Friend(id = local.getValue(it.id), name = it.name) })
        return SharedLedger(result.memberBalances.filter { it.memberId != null }.associate { reverse.getValue(it.memberId!!) to it.netBalancePaise },
            result.simplifiedDebts.map { SharedDebt(reverse.getValue(it.fromMemberId!!), reverse.getValue(it.toMemberId!!), it.amountPaise) })
    }
}

object SharedPermissions {
    fun editExpense(uid: String, leaderUid: String, creatorUid: String) = uid == leaderUid || uid == creatorUid
    fun recordSettlement(uid: String, leaderUid: String, currentMemberId: String, payerId: String) = uid == leaderUid || currentMemberId == payerId
}

object RetryPolicy {
    fun delayMillis(attempt: Int): Long = (30_000L * (1L shl attempt.coerceIn(0, 10))).coerceAtMost(6 * 60 * 60 * 1000L)
}
