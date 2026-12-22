package com.naman.rupeeflow.data.shared

import androidx.room.withTransaction
import com.google.firebase.firestore.Source
import com.naman.rupeeflow.di.AppContainer
import com.naman.rupeeflow.domain.ledger.LedgerCalculator
import com.naman.rupeeflow.domain.model.*
import com.naman.rupeeflow.domain.shared.*
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject

/** Explicit snapshot import. Never deletes or rewrites a source transaction, settlement or friend. */
class SharedGroupMigration(private val container: AppContainer, private val shared: SharedRepository) {
    private val db=container.database
    suspend fun prepare(localId: Long): SharedMigrationEntity = db.withTransaction {
        val uid=shared.firebase.requireUid(); val dao=db.sharedDao()
        dao.migration(uid,localId)?.let { return@withTransaction it }
        val group=container.expenseGroupRepository.getExpenseGroupById(localId) ?: error("Group missing")
        val txns=container.transactionRepository.getTransactionsForExpenseGroupList(localId)
        val settlements=container.settlementRepository.getSettlementsForGroupList(localId)
        val friends=container.friendRepository.getAllFriendsList()
        val ids=(group.memberFriendIds.map { it as Long? } + listOf(null) + txns.flatMap { listOf(it.paidByFriendId)+it.participants.map { p->p.friendId }+it.items.flatMap { item->item.allocations.map { a->a.friendId } } } + settlements.flatMap { listOf(it.payerId,it.receiverId) }).distinct()
        require(ids.size<=50) { "Shared groups support up to 50 permanent members" }
        suspend fun map(kind:String,id:String):String {
            dao.mapIdentity(SharedIdMappingEntity(uid,localId,kind,id,SharedIds.newId()))
            return dao.mappings(uid,localId).first { it.kind==kind && it.localId==id }.remoteId
        }
        val gid=map("group",localId.toString()); val memberMap=ids.associateWith { map("member",it?.toString() ?: "SELF") }
        val members=ids.map { SharedMember(memberMap.getValue(it),if(it==null) "You" else friends.firstOrNull { f->f.id==it }?.name ?: "Former member",if(it==null) uid else null) }
        val expenses=txns.map { t->
            require(t.transactionType in listOf(TransactionType.EXPENSE,TransactionType.REFUND,TransactionType.UPI_LITE_PAYMENT,TransactionType.UPI_LITE_REFUND)) { "Unsupported transaction type; source remains unchanged" }
            val participants=t.participants.ifEmpty { listOf(TransactionParticipant(friendId=t.paidByFriendId,shareAmountPaise=t.amountPaise)) }
            SharedExpense(map("expense",t.id.toString()),uid,memberMap.getValue(t.paidByFriendId),t.title,t.amountPaise,
                participants.map { memberMap.getValue(it.friendId) },participants.map { it.shareAmountPaise },
                if(t.transactionType in listOf(TransactionType.REFUND,TransactionType.UPI_LITE_REFUND)) "REFUND" else "EXPENSE",t.transactionStatus.name,t.transactionDate)
        }
        val payments=settlements.map { s->SharedSettlement(map("settlement",s.id.toString()),uid,memberMap.getValue(s.payerId),memberMap.getValue(s.receiverId),s.amountPaise,s.isReversed,s.affectsLedger,s.settlementDate) }
        val ledger=SharedLedgerCalculator.calculate(members,expenses,payments)
        val old=LedgerCalculator.computeGroupBalances(localId,txns,settlements,friends.filter { it.id in ids },friends)
        check(old.memberBalances.all { ledger.balances[memberMap.getValue(it.memberId)]==it.netBalancePaise }) { "Balance verification failed; no data uploaded" }
        val activities=container.groupActivityRepository.getActivitiesForGroupList(localId)
        // Archive original split method, percentages, items and settlement states without importing
        // bank evidence, device-local attachments, phone/contact fields or unrelated transactions.
        require(activities.all { it.description.length<=1000 && it.actorName.length<=100 }) { "Activity is too large; source remains unchanged" }
        val details=JSONArray()
        for(t in txns) {
            val payload=JSONObject().put("splitMethod",t.splitMethod.name).put("transactionType",t.transactionType.name)
                .put("transactionStatus",t.transactionStatus.name).put("description",t.description)
                .put("participants",JSONArray(t.participants.map { p->JSONObject().put("memberId",memberMap.getValue(p.friendId)).put("shareAmountPaise",p.shareAmountPaise).put("percentage",p.percentage).put("splitMethod",p.splitMethod.name) }))
                .put("items",JSONArray(t.items.map { item->JSONObject().put("name",item.name).put("quantity",item.quantity).put("unitPricePaise",item.unitPricePaise).put("totalAmountPaise",item.totalAmountPaise)
                    .put("allocations",JSONArray(item.allocations.map { a->JSONObject().put("memberId",memberMap.getValue(a.friendId)).put("amountPaise",a.allocatedAmountPaise) })) }))
            require(payload.toString().length<=100000) { "Item history is too large for this migration; source remains unchanged" }
            details.put(JSONObject().put("id","expense-${t.id}").put("schemaVersion",1).put("sourceId",t.id.toString()).put("sourceKind","expense").put("payload",payload.toString()))
        }
        for(s in settlements) {
            val payload=JSONObject().put("paymentMethod",s.paymentMethod.name).put("paymentStatus",s.upiPaymentStatus.name).put("verificationStatus",s.upiVerificationStatus.name)
                .put("reversed",s.isReversed).put("notes",s.notes ?: JSONObject.NULL).put("createdAt",s.createdAt)
            require(payload.toString().length<=100000)
            details.put(JSONObject().put("id","settlement-${s.id}").put("schemaVersion",1).put("sourceId",s.id.toString()).put("sourceKind","settlement").put("payload",payload.toString()))
        }
        val plan=JSONObject().put("sourceSignature",sourceSignature(localId)).put("name",group.name).put("type",group.groupType.name).put("self",memberMap.getValue(null))
            .put("members",JSONArray(members.map { JSONObject().put("id",it.id).put("name",it.name).put("self",it.uid==uid) }))
            .put("expenses",JSONArray(expenses.map { JSONObject(SharedJson.expense(it)).put("id",it.id) }))
            .put("settlements",JSONArray(payments.map { JSONObject(SharedJson.settlement(it)).put("id",it.id) }))
            .put("details",details)
            .put("history",JSONArray(activities.map { JSONObject().put("sourceId",it.id.toString()).put("kind",it.activityType.name).put("description",it.description).put("actorName",it.actorName).put("occurredAt",it.timestamp) }))
        SharedMigrationEntity(uid,localId,gid,"PREPARED",plan.toString(),JSONObject(ledger.balances).toString()).also { dao.migration(it) }
    }
    suspend fun resume(localId: Long): String {
        var migration=prepare(localId); val uid=shared.firebase.requireUid(); check(migration.ownerUid==uid)
        if(migration.stage=="VERIFIED") return migration.groupId
        val plan=JSONObject(migration.planJson); val gid=migration.groupId; val fs=shared.firebase.firestore
        shared.createGroup(plan.getString("name"),plan.getString("type"),gid,plan.getString("self"))
        val members=plan.getJSONArray("members")
        for(i in 0 until members.length()) { val m=members.getJSONObject(i); if(!m.getBoolean("self")) shared.addGuest(gid,m.getString("name"),m.getString("id")) }
        val group=fs.document("groups/$gid").get(Source.SERVER).await()
        shared.dao.cache(SharedRecordEntity(uid,gid,"group",gid,SharedJson.encode(group.data!!),group.getLong("version")!!))
        for(m in fs.collection("groups/$gid/members").get(Source.SERVER).await()) shared.dao.cache(SharedRecordEntity(uid,gid,"members",m.id,SharedJson.encode(m.data),0))
        shared.dao.migration(migration.copy(stage="UPLOADING"))
        for(kind in listOf("expenses","settlements")) {
            val records=plan.getJSONArray(kind)
            for(i in 0 until records.length()) {
                val payload=records.getJSONObject(i); val id=payload.getString("id"); val data=SharedJson.decode(payload.toString())-"id"
                val remote=fs.document("groups/$gid/$kind/$id").get(Source.SERVER).await()
                if(!remote.exists() && shared.dao.pending(uid,gid,kind,id)==null) shared.enqueue(gid,kind,id,0,data)
            }
        }
        shared.synchronize()
        val details=plan.optJSONArray("details") ?: JSONArray()
        for(i in 0 until details.length()) {
            val d=details.getJSONObject(i); val ref=fs.document("groups/$gid/imports/${d.getString("id")}")
            val payload=SharedJson.decode(d.toString())-"id"
            val remote=ref.get(Source.SERVER).await()
            if(!remote.exists()) ref.set(payload).await()
            else check(payload.all { (k,v)->remote.data!![k].toString()==v.toString() }) { "Imported detail changed remotely" }
        }
        val history=plan.getJSONArray("history")
        for(i in 0 until history.length()) {
            val h=history.getJSONObject(i); val ref=fs.document("groups/$gid/history/${h.getString("sourceId")}")
            if(!ref.get(Source.SERVER).await().exists()) ref.set(SharedJson.decode(h.toString())+mapOf("schemaVersion" to 1)).await()
        }
        val remoteExpenses=fs.collection("groups/$gid/expenses").get(Source.SERVER).await().map { SharedJson.expense(it.id,SharedJson.encode(it.data)) }
        val remoteSettlements=fs.collection("groups/$gid/settlements").get(Source.SERVER).await().map { SharedJson.settlement(it.id,SharedJson.encode(it.data)) }
        check(remoteExpenses.size==plan.getJSONArray("expenses").length() && remoteSettlements.size==plan.getJSONArray("settlements").length()) { "Migration pending; retry when online" }
        val balances=SharedLedgerCalculator.calculate((0 until members.length()).map { members.getJSONObject(it).let { m->SharedMember(m.getString("id"),m.getString("name")) } },remoteExpenses,remoteSettlements).balances
        val expected=JSONObject(migration.expectedBalancesJson)
        check(balances.all { expected.getLong(it.key)==it.value }) { "Cloud balances differ; original local data is safe" }
        // Also compare every financial field: equal balances alone are insufficient evidence of a faithful import.
        for(kind in listOf("expenses","settlements")) {
            val records=plan.getJSONArray(kind)
            for(i in 0 until records.length()) {
                val payload=records.getJSONObject(i); val id=payload.getString("id")
                val remote=fs.document("groups/$gid/$kind/$id").get(Source.SERVER).await().data!!
                val normalized=JSONObject(SharedJson.encode(remote))
                check((payload.keys().asSequence().toSet()-"id").all { payload.get(it).toString()==normalized.get(it).toString() }) { "Migration record changed remotely; review required" }
            }
        }
        db.withTransaction {
            check(plan.getString("sourceSignature") == sourceSignature(localId)) {
                "The offline source changed during migration. Original data is safe; reconcile the cloud copy before retrying."
            }
            val source=db.expenseGroupDao().getExpenseGroupById(localId) ?: error("Original group missing")
            db.expenseGroupDao().updateExpenseGroup(source.copy(syncMode="SHARED"))
            shared.dao.migration(migration.copy(stage="VERIFIED"))
        }
        return gid
    }
    private suspend fun sourceSignature(localId: Long): String {
        // Local-only snapshot fingerprint. This string is never sent to Firestore.
        return listOf(
            db.expenseGroupDao().getExpenseGroupById(localId).toString(),
            container.transactionRepository.getTransactionsForExpenseGroupList(localId).sortedBy { it.id }.toString(),
            container.settlementRepository.getSettlementsForGroupList(localId).sortedBy { it.id }.toString(),
            container.groupActivityRepository.getActivitiesForGroupList(localId).sortedBy { it.id }.toString()
        ).joinToString("\n")
    }

}
