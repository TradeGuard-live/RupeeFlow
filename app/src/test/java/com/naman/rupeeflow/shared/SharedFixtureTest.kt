package com.naman.rupeeflow.shared

import com.naman.rupeeflow.domain.shared.*
import com.naman.rupeeflow.data.shared.SharedJson
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SharedFixtureTest {
    @Test fun crossPlatformLedgerFixtures() {
        val fixtures=JSONArray(File("../shared/fixtures/ledger-v1.json").readText())
        for(i in 0 until fixtures.length()) {
            val f=fixtures.getJSONObject(i)
            val members=f.getJSONArray("members").let {a->(0 until a.length()).map {a.getJSONObject(it).let {m->SharedMember(m.getString("id"),m.getString("name"),if(m.isNull("uid"))null else m.getString("uid"),m.getBoolean("active"))}}}
            val expenses=f.getJSONArray("expenses").let {a->(0 until a.length()).map {a.getJSONObject(it).let {e->SharedJson.expense(e.getString("id"),e.toString())}}}
            val settlements=f.getJSONArray("settlements").let {a->(0 until a.length()).map {a.getJSONObject(it).let {s->SharedJson.settlement(s.getString("id"),s.toString())}}}
            val result=SharedLedgerCalculator.calculate(members,expenses,settlements)
            val balances=f.getJSONObject("balances")
            assertEquals(f.getString("name"),balances.keys().asSequence().associateWith {balances.getLong(it)},result.balances)
            val debts=f.getJSONArray("debts")
            assertEquals(f.getString("name"),(0 until debts.length()).map {debts.getJSONObject(it).let {d->SharedDebt(d.getString("from"),d.getString("to"),d.getLong("amountPaise"))}},result.debts)
        }
    }
}
