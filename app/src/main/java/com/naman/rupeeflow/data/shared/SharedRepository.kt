package com.naman.rupeeflow.data.shared

import androidx.room.withTransaction
import com.google.firebase.Timestamp
import com.google.firebase.firestore.*
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.domain.shared.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date

object SharedJson {
    fun encode(map: Map<String, Any?>): String = JSONObject(map.mapValues { (_, v) -> if (v is Timestamp) v.toDate().time else v }).toString()
    fun decode(json: String): Map<String, Any?> {
        fun value(v: Any?): Any? = when(v) {
            JSONObject.NULL -> null
            is JSONObject -> v.keys().asSequence().associateWith { value(v.get(it)) }
            is JSONArray -> (0 until v.length()).map { value(v.get(it)) }
            else -> v
        }
        @Suppress("UNCHECKED_CAST") return value(JSONObject(json)) as Map<String, Any?>
    }
    fun expense(e: SharedExpense): Map<String, Any?> = mapOf("schemaVersion" to 1, "creatorUid" to e.creatorUid, "payerId" to e.payerId,
        "title" to e.title, "amountPaise" to e.amountPaise, "participantIds" to e.participantIds, "sharesPaise" to e.sharesPaise,
        "kind" to e.kind, "state" to e.state, "occurredAt" to e.occurredAt, "deleted" to e.deleted)
    fun settlement(s: SharedSettlement): Map<String, Any?> = mapOf("schemaVersion" to 1, "creatorUid" to s.creatorUid, "payerId" to s.payerId,
        "receiverId" to s.receiverId, "amountPaise" to s.amountPaise, "reversed" to s.reversed,
        "affectsLedger" to s.affectsLedger, "occurredAt" to s.occurredAt, "deleted" to s.deleted)
    fun expense(id: String, json: String): SharedExpense {
        val j = JSONObject(json)
        return SharedExpense(id,j.getString("creatorUid"),j.getString("payerId"),j.getString("title"),j.getLong("amountPaise"),
            j.getJSONArray("participantIds").let { a -> (0 until a.length()).map { a.getString(it) } },
            j.getJSONArray("sharesPaise").let { a -> (0 until a.length()).map { a.getLong(it) } },
            j.getString("kind"),j.getString("state"),j.getLong("occurredAt"),j.optLong("version"),j.getBoolean("deleted"))
    }
    fun settlement(id: String, json: String): SharedSettlement {
        val j = JSONObject(json)
        return SharedSettlement(id,j.getString("creatorUid"),j.getString("payerId"),j.getString("receiverId"),j.getLong("amountPaise"),
            j.getBoolean("reversed"),j.getBoolean("affectsLedger"),j.getLong("occurredAt"),j.optLong("version"),j.getBoolean("deleted"))
    }
}

class SharedRepository(val firebase: SharedFirebase, private val db: RupeeFlowDatabase) {
    val dao = db.sharedDao()
    private val fs = firebase.firestore
    private val lock = Mutex()
    val records = firebase.user.flatMapLatest { user -> if(user == null) flowOf(emptyList()) else dao.observeRecords(user.uid) }
    val outbox = firebase.user.flatMapLatest { user -> if(user == null) flowOf(emptyList()) else dao.observeOutbox(user.uid) }
    val conflicts = firebase.user.flatMapLatest { user -> if(user == null) flowOf(emptyList()) else dao.observeConflicts(user.uid) }
    val listenerError = MutableStateFlow<String?>(null)

    /** Owner-bound listeners are cancelled before another account's observers are installed. */
    suspend fun listen() = coroutineScope {
        firebase.user.collectLatest { user ->
            if (user == null || !user.isEmailVerified) return@collectLatest
            val uid = user.uid
            val subscriptions = mutableMapOf<String,List<ListenerRegistration>>()
            fun current() = firebase.auth.currentUser?.uid == uid
            val root = fs.collection("memberships/$uid/groups").addSnapshotListener { snapshot, error ->
                if (!current()) return@addSnapshotListener
                if (error != null) { listenerError.value = "Cloud updates unavailable: ${error.code}"; return@addSnapshotListener }
                val active = snapshot!!.documents.filter { it.getBoolean("active") == true }.map { it.id }.toSet()
                if (!snapshot.metadata.isFromCache) launch {
                    val cached = dao.observeRecords(uid).first().map { it.groupId }.toSet()
                    for (gid in cached - active) dao.evictGroup(uid,gid)
                }
                for (gid in subscriptions.keys.toList() - active) {
                    subscriptions.remove(gid)?.forEach { it.remove() }
                    launch { dao.evictGroup(uid,gid) }
                }
                for (gid in active - subscriptions.keys) {
                    val registrations = mutableListOf<ListenerRegistration>()
                    registrations += fs.document("groups/$gid").addSnapshotListener { doc, err ->
                        if (current() && err == null && doc?.exists() == true) launch {
                            if (doc.getBoolean("deleted") == true) dao.evictGroup(uid,gid)
                            else dao.cache(SharedRecordEntity(uid,gid,"group",gid,SharedJson.encode(doc.data!!),doc.getLong("version") ?: 0))
                        }
                        if (current() && err?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) launch { dao.evictGroup(uid,gid) }
                    }
                    for (kind in listOf("members","expenses","settlements","activity","history","imports")) {
                        registrations += fs.collection("groups/$gid/$kind").addSnapshotListener { snap, err ->
                            if (!current()) return@addSnapshotListener
                            if(err != null) { listenerError.value = "Cloud updates unavailable: ${err.code}"; return@addSnapshotListener }
                            launch { for (doc in snap!!.documents) dao.cache(SharedRecordEntity(uid,gid,kind,doc.id,SharedJson.encode(doc.data!!),doc.getLong("version") ?: 0)) }
                        }
                    }
                    subscriptions[gid] = registrations
                }
            }
            try { awaitCancellation() } finally { root.remove(); subscriptions.values.flatten().forEach { it.remove() } }
        }
    }
    suspend fun createGroup(name: String, type: String, gid: String = SharedIds.newId(), memberId: String = SharedIds.newId()): String {
        val uid = firebase.requireUid()
        require(name.isNotBlank() && name.length <= 100)
        fs.runTransaction { tx ->
            val ref = fs.document("groups/$gid")
            val old = tx.get(ref)
            if (old.exists()) { check(old.getString("leaderUid") == uid); return@runTransaction }
            tx.set(ref,mapOf("schemaVersion" to 1,"name" to name,"groupType" to type,"syncMode" to "SHARED","leaderUid" to uid,
                "memberIds" to listOf(memberId),"archived" to false,"deleted" to false,"version" to 1,"operationId" to SharedIds.newId(),"updatedAt" to FieldValue.serverTimestamp()))
            tx.set(fs.document("groups/$gid/members/$memberId"),mapOf("schemaVersion" to 1,"name" to (firebase.auth.currentUser?.displayName?.take(100) ?: "You"),"uid" to uid,"active" to true,"inviteToken" to null))
            tx.set(fs.document("memberships/$uid/groups/$gid"),mapOf("schemaVersion" to 1,"memberId" to memberId,"active" to true,"inviteToken" to null))
        }.await()
        return gid
    }
    suspend fun saveExpense(gid: String, e: SharedExpense) {
        val rows = dao.records(firebase.requireUid(),gid)
        val members = rows.filter { it.kind == "members" }.map { it.recordId }.toSet()
        e.validate(members)
        enqueue(gid,"expenses",e.id,e.version,SharedJson.expense(e))
    }
    suspend fun saveSettlement(gid: String, s: SharedSettlement) {
        s.validate(dao.records(firebase.requireUid(),gid).filter { it.kind == "members" }.map { it.recordId }.toSet())
        enqueue(gid,"settlements",s.id,s.version,SharedJson.settlement(s))
    }
    suspend fun enqueue(gid: String, kind: String, id: String, baseVersion: Long, payload: Map<String, Any?>) {
        require(kind in listOf("expenses","settlements") && SharedIds.valid(gid) && SharedIds.valid(id))
        val uid = firebase.requireUid()
        db.withTransaction {
            check(dao.pending(uid,gid,kind,id) == null) { "Resolve or synchronize the existing draft first" }
            val rows = dao.records(uid,gid)
            val group = rows.firstOrNull { it.kind == "group" }?.let { JSONObject(it.json) } ?: error("Open the group online first")
            check(!group.getBoolean("archived") && !group.getBoolean("deleted")) { "Group is archived" }
            val me = rows.firstOrNull { it.kind == "members" && JSONObject(it.json).optString("uid") == uid && JSONObject(it.json).getBoolean("active") } ?: error("Membership is inactive")
            val creator = payload["creatorUid"] as String
            check(if(baseVersion == 0L) creator == uid else SharedPermissions.editExpense(uid,group.getString("leaderUid"),creator)) { "You cannot edit another member's record" }
            if(kind == "settlements") check(SharedPermissions.recordSettlement(uid,group.getString("leaderUid"),me.recordId,payload["payerId"] as String))
            dao.enqueue(SharedOutboxEntity(SharedIds.newId(),uid,gid,kind,id,SharedJson.encode(payload),baseVersion))
        }
    }
    suspend fun synchronize(): Boolean = lock.withLock {
        val uid = firebase.requireUid()
        var retry = false
        for (op in dao.due(uid,System.currentTimeMillis())) {
            if(firebase.auth.currentUser?.uid != uid) break
            dao.update(op.copy(status="SYNCING"))
            try {
                val remote = fs.runTransaction { tx ->
                    check(firebase.auth.currentUser?.uid == uid) { "Account changed" }
                    val receipt = fs.document("groups/${op.groupId}/activity/${op.operationId}")
                    if(tx.get(receipt).exists()) return@runTransaction null
                    val ref = fs.document("groups/${op.groupId}/${op.kind}/${op.recordId}")
                    val current = tx.get(ref)
                    if((current.getLong("version") ?: 0L) != op.baseVersion) return@runTransaction current.data ?: emptyMap<String, Any>()
                    val data = SharedJson.decode(op.json).toMutableMap().apply {
                        put("version",op.baseVersion+1); put("operationId",op.operationId); put("updatedAt",FieldValue.serverTimestamp())
                    }
                    tx.set(ref,data)
                    tx.set(receipt,mapOf("schemaVersion" to 1,"actorUid" to uid,"kind" to op.kind,"recordId" to op.recordId,"version" to op.baseVersion+1,"createdAt" to FieldValue.serverTimestamp()))
                    null
                }.await()
                db.withTransaction {
                    if(remote == null) dao.acknowledge(uid,op.operationId)
                    else {
                        dao.conflict(SharedConflictEntity(op.operationId,uid,op.groupId,op.kind,op.recordId,op.json,SharedJson.encode(remote),(remote["version"] as? Number)?.toLong() ?: 0))
                        dao.update(op.copy(status="CONFLICT",error="Another device changed this record"))
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                val code = (e as? FirebaseFirestoreException)?.code
                val transient = code in listOf(FirebaseFirestoreException.Code.UNAVAILABLE,FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED,FirebaseFirestoreException.Code.ABORTED,FirebaseFirestoreException.Code.DEADLINE_EXCEEDED)
                retry = retry || transient
                dao.update(op.copy(status=if(transient) "PENDING" else "FAILED",attempts=op.attempts+1,
                    nextAttemptAt=System.currentTimeMillis()+RetryPolicy.delayMillis(op.attempts),error=code?.name ?: "Sync failed; sign in again and retry"))
            }
        }
        retry
    }
    suspend fun resolve(c: SharedConflictEntity, keepLocal: Boolean) {
        val uid = firebase.requireUid(); check(c.ownerUid == uid)
        db.withTransaction {
            val op = dao.pending(uid,c.groupId,c.kind,c.recordId) ?: error("Draft no longer exists")
            check(op.status == "CONFLICT")
            dao.acknowledge(uid,c.operationId); dao.clearConflict(uid,c.operationId)
            if(keepLocal) dao.enqueue(op.copy(operationId=SharedIds.newId(),baseVersion=c.remoteVersion,status="PENDING",attempts=0,nextAttemptAt=0,error=null))
        }
    }
    suspend fun retry(op: SharedOutboxEntity) {
        check(op.ownerUid == firebase.requireUid() && op.status == "FAILED")
        dao.update(op.copy(status="PENDING",nextAttemptAt=0,error=null))
    }
    suspend fun addGuest(gid: String, name: String, id: String = SharedIds.newId()): String {
        fs.runTransaction { tx ->
            val ref = fs.document("groups/$gid"); val group = tx.get(ref)
            val member = fs.document("groups/$gid/members/$id")
            if(tx.get(member).exists()) return@runTransaction
            check(group.getString("leaderUid") == firebase.requireUid())
            val ids = (group.get("memberIds") as List<*>).map { it as String }
            check(ids.size < 50)
            tx.update(ref,mapOf("memberIds" to ids+id,"version" to group.getLong("version")!!+1,"operationId" to SharedIds.newId(),"updatedAt" to FieldValue.serverTimestamp()))
            tx.set(member,mapOf("schemaVersion" to 1,"name" to name,"uid" to null,"active" to true,"inviteToken" to null))
        }.await(); return id
    }
    suspend fun updateGroup(gid: String, name: String? = null, leaderUid: String? = null, archived: Boolean? = null, deleted: Boolean? = null) {
        fs.runTransaction { tx ->
            val ref = fs.document("groups/$gid"); val old = tx.get(ref)
            check(old.getString("leaderUid") == firebase.requireUid())
            val changes = mutableMapOf<String,Any>("version" to old.getLong("version")!!+1,"operationId" to SharedIds.newId(),"updatedAt" to FieldValue.serverTimestamp())
            name?.let { changes["name"]=it }; leaderUid?.let { changes["leaderUid"]=it }; archived?.let { changes["archived"]=it }; deleted?.let { changes["deleted"]=it }
            tx.update(ref,changes)
        }.await()
    }
    suspend fun leave(gid: String) {
        val uid=firebase.requireUid()
        val membership=fs.document("memberships/$uid/groups/$gid").get(Source.SERVER).await()
        val mid=membership.getString("memberId") ?: return
        fs.runBatch { batch ->
            batch.update(fs.document("memberships/$uid/groups/$gid"),"active",false)
            batch.update(fs.document("groups/$gid/members/$mid"),"active",false)
        }.await()
        dao.evictGroup(uid,gid)
    }
    suspend fun leaveAllEligibleGroups() {
        val uid=firebase.requireUid()
        for(m in fs.collection("memberships/$uid/groups").whereEqualTo("active",true).get(Source.SERVER).await()) {
            try { leave(m.id) } catch(e: FirebaseFirestoreException) { if(e.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw e }
        }
    }
    suspend fun removeMember(gid: String, memberId: String) {
        fs.runTransaction { tx ->
            val ref = fs.document("groups/$gid/members/$memberId"); val member=tx.get(ref)
            tx.update(ref,"active",false)
            member.getString("uid")?.let { tx.update(fs.document("memberships/$it/groups/$gid"),"active",false) }
        }.await()
    }
    suspend fun invite(gid: String, memberId: String): String {
        val token = SharedIds.invitationToken()
        fs.document("invitations/$token").set(mapOf("schemaVersion" to 1,"groupId" to gid,"memberId" to memberId,"createdByUid" to firebase.requireUid(),
            "expiresAt" to Timestamp(Date(System.currentTimeMillis()+24*60*60*1000)),"usedByUid" to null,"usedAt" to null)).await()
        return token
    }
    suspend fun claim(token: String) {
        require(token.matches(Regex("[a-f0-9]{64}")))
        val uid=firebase.requireUid()
        val ref=fs.document("invitations/$token/claims/$uid")
        fs.runTransaction { tx -> if(!tx.get(ref).exists()) tx.set(ref,mapOf("schemaVersion" to 1,"uid" to uid,"status" to "PENDING","createdAt" to FieldValue.serverTimestamp())) }.await()
    }
    suspend fun claims(token: String) = fs.collection("invitations/$token/claims").get(Source.SERVER).await().documents
    suspend fun approve(token: String, uid: String) {
        fs.runTransaction { tx ->
            val ref=fs.document("invitations/$token"); val invitation=tx.get(ref)
            check(invitation.getString("usedByUid") == null) { "Invitation already redeemed" }
            val gid=invitation.getString("groupId")!!; val mid=invitation.getString("memberId")!!
            val membership=fs.document("memberships/$uid/groups/$gid")
            check(!tx.get(membership).exists()) { "This account already has a permanent member identity" }
            tx.update(ref,mapOf("usedByUid" to uid,"usedAt" to FieldValue.serverTimestamp()))
            tx.update(fs.document("invitations/$token/claims/$uid"),"status","APPROVED")
            tx.update(fs.document("groups/$gid/members/$mid"),mapOf("uid" to uid,"inviteToken" to token))
            tx.set(membership,mapOf("schemaVersion" to 1,"memberId" to mid,"active" to true,"inviteToken" to token))
        }.await()
    }
}
