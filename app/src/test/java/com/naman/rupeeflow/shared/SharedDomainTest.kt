package com.naman.rupeeflow.shared

import com.naman.rupeeflow.domain.shared.*
import org.junit.Assert.*
import org.junit.Test

class SharedDomainTest {
    private val members = listOf(SharedMember("alice", "Alice", "uid-a"), SharedMember("guest", "Guest"))
    private val expense = SharedExpense("dinner", "uid-a", "alice", "Dinner", 101, listOf("alice", "guest"), listOf(51, 50))
    @Test fun guestLinkPreservesLedgerAndRemainder() {
        val before = SharedLedgerCalculator.calculate(members, listOf(expense), emptyList())
        val after = SharedLedgerCalculator.calculate(members.map { it.copy(uid = "linked-${it.id}") }, listOf(expense), emptyList())
        assertEquals(before, after)
        assertEquals(mapOf("alice" to 50L, "guest" to -50L), before.balances)
        assertEquals(listOf(SharedDebt("guest", "alice", 50)), before.debts)
    }
    @Test fun reversalsRefundsAndDeletedStatesDoNotLoseHistory() {
        val settlement = SharedSettlement("paid", "uid-g", "guest", "alice", 20)
        val ledger = SharedLedgerCalculator.calculate(members, listOf(expense), listOf(settlement))
        assertEquals(30L, ledger.balances["alice"])
        assertEquals(50L, SharedLedgerCalculator.calculate(members, listOf(expense), listOf(settlement.copy(reversed = true))).balances["alice"])
        assertEquals(0L, SharedLedgerCalculator.calculate(members, listOf(expense.copy(deleted = true)), emptyList()).balances["alice"])
        assertEquals(-50L, SharedLedgerCalculator.calculate(members, listOf(expense.copy(kind = "REFUND")), emptyList()).balances["alice"])
    }
    @Test fun malformedFinancialRecordsAreRejected() {
        for (bad in listOf(expense.copy(sharesPaise = listOf(51, 51)), expense.copy(participantIds = listOf("alice", "alice")),
            expense.copy(payerId = "unknown"), expense.copy(amountPaise = Long.MAX_VALUE))) {
            assertThrows(IllegalArgumentException::class.java) { bad.validate(setOf("alice", "guest")) }
        }
    }
    @Test fun creatorAndPayerAreIndependent() {
        assertFalse(SharedPermissions.editExpense("payer", "leader", "creator"))
        assertTrue(SharedPermissions.editExpense("leader", "leader", "creator"))
        assertFalse(SharedPermissions.recordSettlement("uid", "leader", "me", "other"))
    }
    @Test fun tokensAndRetriesAreBounded() {
        val tokens = (1..100).map { SharedIds.invitationToken() }
        assertEquals(100, tokens.distinct().size)
        assertTrue(tokens.all { it.matches(Regex("[a-f0-9]{64}")) })
        assertTrue(RetryPolicy.delayMillis(Int.MAX_VALUE) <= 21_600_000)
    }
}
