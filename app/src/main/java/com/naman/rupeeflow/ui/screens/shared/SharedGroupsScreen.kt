package com.naman.rupeeflow.ui.screens.shared

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.naman.rupeeflow.BuildConfig
import com.naman.rupeeflow.RupeeFlowApplication
import com.naman.rupeeflow.data.shared.*
import com.naman.rupeeflow.domain.shared.*
import com.naman.rupeeflow.domain.ledger.LedgerCalculator
import com.naman.rupeeflow.domain.util.CurrencyUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
fun SharedGroupsScreen(initialToken: String = "", initialLocalGroupId: Long? = null, onBack: ()->Unit) {
    val context=LocalContext.current
    val container=(context.applicationContext as RupeeFlowApplication).appContainer
    if(!SharedFirebase.configured()) {
        Column(Modifier.padding(24.dp)) {
            Text("Shared groups",style=MaterialTheme.typography.headlineMedium)
            Text("Cloud sharing is not configured in this build. Your offline groups remain available.")
            TextButton(onClick=onBack) { Text("Back to offline groups") }
        }
        return
    }
    val firebase=remember { SharedFirebase.get(context) }
    val repo=remember { SharedRepository(firebase,container.database) }
    val user by firebase.user.collectAsState()
    val scope=rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun perform(action: suspend ()->Unit) {
        if(busy) return
        scope.launch { busy=true; message=""; try { action() } catch(e:CancellationException) { throw e } catch(e:Exception) { message=e.message ?: "Operation failed" } finally { busy=false } }
    }
    LaunchedEffect(repo) { repo.listen() }
    LaunchedEffect(user?.uid) { if(user?.isEmailVerified==true) SharedSyncWorker.schedule(context) }
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Shared groups",style=MaterialTheme.typography.headlineMedium)
        TextButton(onClick=onBack) { Text("Offline groups") }
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(message.isNotBlank()) Text(message,color=MaterialTheme.colorScheme.error)
        if(user==null) {
            var email by remember { mutableStateOf("") }; var password by remember { mutableStateOf("") }
            OutlinedTextField(email,{email=it},label={Text("Email")},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(password,{password=it},label={Text("Password")},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
            Row { Button(onClick={perform { firebase.signIn(email,password) }},enabled=!busy) {Text("Sign in")}; TextButton(onClick={perform { firebase.register(email,password); message="Verification email sent" }},enabled=!busy) {Text("Register")} }
            TextButton(onClick={perform { firebase.resetPassword(email); message="If the account exists, a recovery email has been sent" }}) {Text("Forgot password")}
            Button(onClick={perform { firebase.google(context as Activity) }},enabled=!busy) {Text("Continue with Google")}
            Button(onClick={perform { firebase.apple(context as Activity) }},enabled=!busy) {Text("Sign in with Apple")}
            return@Column
        }
        // Re-key all account-specific Compose state; no old account's records, forms or tokens survive switching.
        key(user!!.uid) {
            Text(user!!.email ?: "Signed in")
            TextButton(onClick={firebase.signOut()}) { Text("Sign out") }
            if(!user!!.isEmailVerified) {
                Text("Verify your email before opening shared groups.")
                TextButton(onClick={perform { firebase.verifyEmail() }}) {Text("Send verification email")}
                TextButton(onClick={perform { firebase.refreshVerification() }}) {Text("I've verified my email")}
            } else {
                SharedAccountContent(repo,initialToken,initialLocalGroupId,busy,::perform,{message=it})
            }
        }
    }
}

@Composable
private fun SharedAccountContent(repo:SharedRepository,initialToken:String,initialLocalGroupId:Long?,busy:Boolean,perform:(suspend ()->Unit)->Unit,notice:(String)->Unit) {
    val context=LocalContext.current
    val container=(context.applicationContext as RupeeFlowApplication).appContainer
    val uid=repo.firebase.requireUid()
    val allRows by repo.records.collectAsState(initial=emptyList())
    val allPending by repo.outbox.collectAsState(initial=emptyList())
    val allConflicts by repo.conflicts.collectAsState(initial=emptyList())
    val listenerError by repo.listenerError.collectAsState()
    // Defensive filtering also covers the first frame before a restarted Flow emits.
    val rows=allRows.filter {it.ownerUid==uid}; val pending=allPending.filter {it.ownerUid==uid}; val conflicts=allConflicts.filter {it.ownerUid==uid}
    var selected by remember {mutableStateOf<String?>(null)}
    var groupName by remember {mutableStateOf("")}
    var groupType by remember {mutableStateOf(com.naman.rupeeflow.domain.model.GroupType.CUSTOM)}
    var showTypes by remember {mutableStateOf(false)}
    var token by remember {mutableStateOf(initialToken)}
    var invitation by remember {mutableStateOf<String?>(null)}
    var claims by remember {mutableStateOf<List<String>>(emptyList())}
    var confirmDelete by remember {mutableStateOf(false)}
    var showAccount by remember {mutableStateOf(false)}
    var showMigration by remember {mutableStateOf(false)}
    var migrateId by remember {mutableStateOf(initialLocalGroupId)}
    listenerError?.let {Text(it,color=MaterialTheme.colorScheme.error)}
    TextButton(onClick={perform { repo.synchronize() }; SharedSyncWorker.schedule(context)}) {Text("Sync now")}
    TextButton(onClick={showAccount=!showAccount}) {Text("Account and linked sign-ins")}
    if(showAccount) {
        TextButton(onClick={perform {repo.firebase.google(context as Activity,true)}}) {Text("Link Google")}
        TextButton(onClick={perform {repo.firebase.apple(context as Activity,true)}}) {Text("Link Apple")}
        var email by remember {mutableStateOf("")};var password by remember {mutableStateOf("")}
        OutlinedTextField(email,{email=it},label={Text("Email to link")})
        OutlinedTextField(password,{password=it},label={Text("Password")},visualTransformation=PasswordVisualTransformation())
        TextButton(onClick={perform {repo.firebase.linkEmail(email,password)}}) {Text("Link email and password")}
        TextButton(onClick={perform {repo.leaveAllEligibleGroups();notice("Left eligible groups. Transfer leadership of remaining groups before deleting your account.")}}) {Text("Leave groups I do not lead")}
        TextButton(onClick={confirmDelete=true}) {Text("Delete account")}
    }
    if(confirmDelete) AlertDialog(onDismissRequest={confirmDelete=false},title={Text("Delete account?")},text={Text("Leave all shared groups first. Shared financial history stays with its group. Recent sign-in is required.")},confirmButton={TextButton(onClick={confirmDelete=false;perform {repo.firebase.deleteAccount(context as Activity)}}){Text("Delete account")}},dismissButton={TextButton(onClick={confirmDelete=false}){Text("Cancel")}})
    OutlinedTextField(token,{token=it.trim().substringAfterLast('/')},label={Text("Invitation link or token")},modifier=Modifier.fillMaxWidth())
    Row {
        TextButton(onClick={perform {repo.claim(token);notice("Request sent. The leader must approve it.")}},enabled=token.matches(Regex("[a-f0-9]{64}"))) {Text("Request to join")}
        TextButton(onClick={perform {claims=repo.claims(token).filter {it.getString("status")=="PENDING"}.map {it.id}}},enabled=token.matches(Regex("[a-f0-9]{64}"))) {Text("Review claims")}
    }
    for(claim in claims) Row {Text(claim,Modifier.weight(1f));TextButton(onClick={perform {repo.approve(token,claim);claims=claims-claim}}) {Text("Approve")}}
    if(selected==null) {
        OutlinedTextField(groupName,{groupName=it},label={Text("New group name")})
        Box {TextButton(onClick={showTypes=true}) {Text("Group type: ${groupType.name}")}; DropdownMenu(showTypes,{showTypes=false}) {for(type in com.naman.rupeeflow.domain.model.GroupType.entries) DropdownMenuItem(text={Text(type.name)},onClick={groupType=type;showTypes=false})}}
        Button(onClick={perform {selected=repo.createGroup(groupName,groupType.name);groupName=""}},enabled=!busy&&groupName.isNotBlank()) {Text("Create shared group")}
        TextButton(onClick={showMigration=!showMigration}) {Text("Enable cloud sharing for an offline group")}
        if(showMigration) {
            val offline by container.expenseGroupRepository.getAllExpenseGroups().collectAsState(initial=emptyList())
            for(g in offline) TextButton(onClick={migrateId=g.id}) {Text(g.name)}
        }
        for(g in rows.filter {it.kind=="group" && !JSONObject(it.json).optBoolean("deleted")}) {
            OutlinedButton(onClick={selected=g.groupId},modifier=Modifier.fillMaxWidth()) {Text(JSONObject(g.json).getString("name"))}
        }
    } else {
        val gid=selected!!;val groupRows=rows.filter {it.groupId==gid}
        val group=groupRows.firstOrNull {it.kind=="group"}?.let {JSONObject(it.json)}
        TextButton(onClick={selected=null}) {Text("All shared groups")}
        if(group!=null) {
            val leader=group.getString("leaderUid"); val isLeader=leader==uid;val archived=group.getBoolean("archived")
            Text(group.getString("name"),style=MaterialTheme.typography.titleLarge)
            Text(if(isLeader) "Leader" else "Member")
            if(archived) Text("Archived — financial editing is disabled")
            val members=groupRows.filter {it.kind=="members"}.map {r->val j=JSONObject(r.json);SharedMember(r.recordId,j.getString("name"),if(j.isNull("uid"))null else j.getString("uid"),j.getBoolean("active"))}
            val me=members.firstOrNull {it.uid==uid}
            val expenses=groupRows.filter {it.kind=="expenses"}.associate {it.recordId to SharedJson.expense(it.recordId,it.json)}.toMutableMap()
            val settlements=groupRows.filter {it.kind=="settlements"}.associate {it.recordId to SharedJson.settlement(it.recordId,it.json)}.toMutableMap()
            for(op in pending.filter {it.groupId==gid}) {if(op.kind=="expenses") expenses[op.recordId]=SharedJson.expense(op.recordId,op.json).copy(version=op.baseVersion) else if(op.kind=="settlements") settlements[op.recordId]=SharedJson.settlement(op.recordId,op.json).copy(version=op.baseVersion)}
            val ledger=runCatching {SharedLedgerCalculator.calculate(members,expenses.values.toList(),settlements.values.toList())}.getOrNull()
            Text(if(pending.any {it.groupId==gid}) "Balances include local drafts" else "Synced balances")
            for(m in members) Text("${m.name}: ${CurrencyUtils.formatPaiseToRupees(ledger?.balances?.get(m.id) ?: 0)} • ${if(m.uid==null) "Guest" else if(m.uid==leader) "Leader" else "Connected"}${if(!m.active) " • Removed" else ""}")
            ledger?.debts?.forEach {d->Text("${members.find {it.id==d.from}?.name} → ${members.find {it.id==d.to}?.name}: ${CurrencyUtils.formatPaiseToRupees(d.amountPaise)}")}
            var edit by remember(gid) {mutableStateOf<SharedExpense?>(null)};var newExpense by remember(gid) {mutableStateOf(false)};var newSettlement by remember(gid) {mutableStateOf(false)}
            if(!archived && me?.active==true) Row {Button(onClick={newExpense=true}){Text("Add expense")};TextButton(onClick={newSettlement=true}){Text("Record settlement")}}
            if(newExpense||edit!=null) ExpenseEditor(members,edit,uid,{newExpense=false;edit=null}) {e->perform {repo.saveExpense(gid,e);SharedSyncWorker.schedule(context);newExpense=false;edit=null}}
            if(newSettlement && me!=null) SettlementEditor(members,uid,me.id,isLeader,{newSettlement=false}) {s->perform {repo.saveSettlement(gid,s);SharedSyncWorker.schedule(context);newSettlement=false}}
            for(e in expenses.values.filterNot {it.deleted}) {
                val op=pending.find {it.groupId==gid&&it.recordId==e.id}
                Text("${e.title} • ${CurrencyUtils.formatPaiseToRupees(e.amountPaise)} • ${op?.status?.replace('_',' ') ?: "SYNCED"}")
                if(!archived && op==null && SharedPermissions.editExpense(uid,leader,e.creatorUid)) Row {
                    TextButton(onClick={edit=e}) {Text("Edit")}
                    TextButton(onClick={perform {repo.saveExpense(gid,e.copy(deleted=true));SharedSyncWorker.schedule(context)}}) {Text("Delete")}
                }
            }
            for(s in settlements.values.filterNot {it.deleted}) {
                val op=pending.find {it.groupId==gid&&it.recordId==s.id}
                Text("Settlement ${CurrencyUtils.formatPaiseToRupees(s.amountPaise)}${if(s.reversed) " • Reversed" else " • Manually recorded"} • ${op?.status ?: "SYNCED"}")
                if(!archived && op==null && SharedPermissions.editExpense(uid,leader,s.creatorUid)) TextButton(onClick={perform {repo.saveSettlement(gid,s.copy(reversed=!s.reversed));SharedSyncWorker.schedule(context)}}) {Text(if(s.reversed) "Restore" else "Reverse")}
            }
            for(op in pending.filter {it.groupId==gid&&it.status=="PENDING"&&it.error!=null}) Text("${op.error}: your change is saved and will retry automatically.")
            for(op in pending.filter {it.groupId==gid&&it.status=="FAILED"}) {Text(op.error ?: "Sync failed");TextButton(onClick={perform {repo.retry(op);SharedSyncWorker.schedule(context)}}){Text("Retry failed change")}}
            for(c in conflicts.filter {it.groupId==gid}) {
                Text("Conflict: review both versions before choosing",style=MaterialTheme.typography.titleMedium)
                Text("Your draft: ${c.localJson}");Text("Cloud version: ${c.remoteJson}")
                Row {TextButton(onClick={perform {repo.resolve(c,false)}}){Text("Use cloud version")};TextButton(onClick={perform {repo.resolve(c,true);SharedSyncWorker.schedule(context)}}){Text("Submit my draft again")}}
            }
            if(!isLeader) TextButton(onClick={perform {repo.leave(gid);selected=null}}) {Text("Leave group")}
            if(isLeader) {
                var rename by remember(gid) {mutableStateOf(group.getString("name"))}
                var deleteGroup by remember(gid) {mutableStateOf(false)}
                OutlinedTextField(rename,{rename=it},label={Text("Group name")})
                TextButton(onClick={perform {repo.updateGroup(gid,name=rename)}}) {Text("Rename group")}
                TextButton(onClick={deleteGroup=true}) {Text("Delete shared group")}
                if(deleteGroup) AlertDialog(onDismissRequest={deleteGroup=false},title={Text("Delete shared group?")},text={Text("This hides the group for every member. Financial records are retained as tombstoned history.")},confirmButton={TextButton(onClick={deleteGroup=false;perform {repo.updateGroup(gid,deleted=true);repo.leave(gid);selected=null}}){Text("Delete group")}},dismissButton={TextButton(onClick={deleteGroup=false}){Text("Cancel")}})
                var guestName by remember {mutableStateOf("")}
                OutlinedTextField(guestName,{guestName=it},label={Text("Guest name")})
                TextButton(onClick={perform {repo.addGuest(gid,guestName);guestName=""}},enabled=guestName.isNotBlank()) {Text("Add guest")}
                for(m in members.filter {it.active&&it.uid!=uid}) Row {
                    Text(m.name,Modifier.weight(1f))
                    if(m.uid==null) TextButton(onClick={perform {val t=repo.invite(gid,m.id);token=t;invitation=t}}) {Text("Invite")}
                    else TextButton(onClick={perform {repo.updateGroup(gid,leaderUid=m.uid)}}) {Text("Make leader")}
                    TextButton(onClick={perform {repo.removeMember(gid,m.id)}}){Text("Remove")}
                }
                TextButton(onClick={perform {repo.updateGroup(gid,archived=!archived)}}){Text(if(archived) "Unarchive group" else "Archive group")}
            }
            Text("Activity",style=MaterialTheme.typography.titleMedium)
            for(a in groupRows.filter {it.kind=="activity"}.takeLast(20)) {val j=JSONObject(a.json);Text("${j.optString("kind")} • revision ${j.optLong("version")} • ${j.optString("actorUid")}")}
        } else Text("Waiting for group data…")
    }
    if(migrateId!=null) AlertDialog(onDismissRequest={migrateId=null},title={Text("Share this group's data?")},text={Text("Uploads this group's members, expenses, settlements and activity. Original local records are retained as a read-only snapshot after verification. Continue editing in Shared groups.")},confirmButton={TextButton(onClick={val id=migrateId!!;migrateId=null;perform {selected=SharedGroupMigration(container,repo).resume(id);notice("Cloud copy verified. Original offline records were retained as a read-only snapshot.")}}){Text("Enable cloud sharing")}},dismissButton={TextButton(onClick={migrateId=null}){Text("Cancel")}})
    invitation?.let { t->
        val url="https://${BuildConfig.SHARED_LINK_HOST}/join/$t"
        val bitmap=remember(url) {val matrix=MultiFormatWriter().encode(url,BarcodeFormat.QR_CODE,512,512);Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888).apply {for(x in 0 until 512)for(y in 0 until 512)setPixel(x,y,if(matrix[x,y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)}}
        AlertDialog(onDismissRequest={invitation=null},title={Text("Invite guest")},text={Column {Image(bitmap.asImageBitmap(),"Invitation QR",Modifier.size(220.dp));Text("Expires in 24 hours. Approve the correct account after they request access.")}},confirmButton={TextButton(onClick={context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,url),"Share invitation"))},enabled=BuildConfig.SHARED_LINK_HOST.isNotBlank()){Text("Share link")}},dismissButton={TextButton(onClick={invitation=null}){Text("Close")}})
    }
}

@Composable
private fun MemberPicker(label:String,members:List<SharedMember>,selected:String,onSelect:(String)->Unit) {
    var expanded by remember {mutableStateOf(false)}
    Box {OutlinedButton(onClick={expanded=true}) {Text("$label: ${members.find {it.id==selected}?.name ?: "Choose"}")};DropdownMenu(expanded,{expanded=false}) {for(m in members) DropdownMenuItem(text={Text(m.name)},onClick={onSelect(m.id);expanded=false})}}
}
@Composable
private fun ExpenseEditor(members:List<SharedMember>,old:SharedExpense?,uid:String,onClose:()->Unit,onSave:(SharedExpense)->Unit) {
    var title by remember {mutableStateOf(old?.title ?: "")};var amount by remember {mutableStateOf(old?.amountPaise?.toString() ?: "")}
    var payer by remember {mutableStateOf(old?.payerId ?: members.firstOrNull {it.uid==uid}?.id.orEmpty())}
    var ids by remember {mutableStateOf(old?.participantIds ?: members.filter {it.active}.take(10).map {it.id})}
    var exact by remember {mutableStateOf(old?.sharesPaise?.joinToString(",") ?: "")}
    AlertDialog(onDismissRequest=onClose,title={Text(if(old==null) "Add expense" else "Edit expense")},text={Column(Modifier.verticalScroll(rememberScrollState())) {
        OutlinedTextField(title,{title=it},label={Text("Title")});OutlinedTextField(amount,{amount=it},label={Text("Amount in paise (₹1 = 100)")})
        MemberPicker("Paid by",members,payer,{payer=it})
        Text("Split participants (up to 10)")
        for(m in members) Row {Checkbox(m.id in ids,{checked->ids=if(checked)(ids+m.id).distinct().take(10) else ids-m.id});Text(m.name)}
        OutlinedTextField(exact,{exact=it},label={Text("Exact paise shares, comma-separated; blank = equal")})
        Text(ids.joinToString {id->members.find {it.id==id}?.name ?: id})
    }},confirmButton={TextButton(onClick={val total=amount.toLongOrNull() ?: return@TextButton;val shares=if(exact.isBlank())LedgerCalculator.calculateEqualSplit(total,ids.size) else exact.split(',').map {it.trim().toLongOrNull() ?: return@TextButton};onSave(SharedExpense(old?.id ?: SharedIds.newId(),old?.creatorUid ?: uid,payer,title,total,ids,shares,old?.kind ?: "EXPENSE",old?.state ?: "ACTIVE",old?.occurredAt ?: System.currentTimeMillis(),old?.version ?: 0))},enabled=amount.toLongOrNull()?.let {it>0}==true&&title.isNotBlank()&&ids.isNotEmpty()){Text("Save draft")}},dismissButton={TextButton(onClick=onClose){Text("Cancel")}})
}
@Composable
private fun SettlementEditor(members:List<SharedMember>,uid:String,me:String,leader:Boolean,onClose:()->Unit,onSave:(SharedSettlement)->Unit) {
    var payer by remember {mutableStateOf(me)};var receiver by remember {mutableStateOf(members.firstOrNull {it.id!=me}?.id.orEmpty())};var amount by remember {mutableStateOf("")}
    AlertDialog(onDismissRequest=onClose,title={Text("Record settlement")},text={Column {
        Text("Record a payment you have independently confirmed. This does not initiate or verify a UPI payment.")
        MemberPicker("Payer",if(leader)members else members.filter {it.id==me},payer,{payer=it});MemberPicker("Receiver",members,receiver,{receiver=it})
        OutlinedTextField(amount,{amount=it},label={Text("Amount in paise")})
    }},confirmButton={TextButton(onClick={onSave(SharedSettlement(SharedIds.newId(),uid,payer,receiver,amount.toLong()))},enabled=payer!=receiver&&amount.toLongOrNull()?.let {it>0}==true){Text("Record payment")}},dismissButton={TextButton(onClick=onClose){Text("Cancel")}})
}
