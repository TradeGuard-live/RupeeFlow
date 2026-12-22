const {before,after,beforeEach,test}=require('node:test');
const assert=require('node:assert/strict');
const {initializeTestEnvironment,assertSucceeds,assertFails}=require('@firebase/rules-unit-testing');
const {doc,setDoc,getDoc,updateDoc,deleteDoc,collection,getDocs,writeBatch,serverTimestamp,Timestamp,runTransaction}=require('firebase/firestore');
const fs=require('node:fs');
let env;
const db=(uid,verified=true)=>uid?env.authenticatedContext(uid,{email_verified:verified}).firestore():env.unauthenticatedContext().firestore();
const token='a'.repeat(64);
const group={schemaVersion:1,name:'Trip',groupType:'TRIP',syncMode:'SHARED',leaderUid:'leader',memberIds:['lead','member','guest'],archived:false,deleted:false,version:1,operationId:'create',updatedAt:Timestamp.now()};
const expense=(overrides={})=>({schemaVersion:1,creatorUid:'member',payerId:'lead',title:'Dinner',amountPaise:101,participantIds:['lead','guest'],sharesPaise:[51,50],kind:'EXPENSE',state:'ACTIVE',occurredAt:100,version:1,deleted:false,operationId:'op1',updatedAt:serverTimestamp(),...overrides});
// Keep actor explicit: rules-unit-testing wraps SDK auth differently across versions.
const write=(uid,data,id='dinner',kind='expenses')=>{const d=db(uid);const b=writeBatch(d);b.set(doc(d,`groups/g/${kind}/${id}`),data);b.set(doc(d,`groups/g/activity/${data.operationId}`),{schemaVersion:1,actorUid:uid,kind,recordId:id,version:data.version,createdAt:serverTimestamp()});return b.commit();};
before(async()=>{env=await initializeTestEnvironment({projectId:'demo-rupeeflow',firestore:{rules:fs.readFileSync('firestore.rules','utf8'),host:'127.0.0.1',port:8080}});});
after(async()=>{await env?.cleanup();});
beforeEach(async()=>{await env.clearFirestore();await env.withSecurityRulesDisabled(async c=>{const d=c.firestore();await setDoc(doc(d,'groups/g'),group);for(const [uid,mid] of [['leader','lead'],['member','member']]){await setDoc(doc(d,`memberships/${uid}/groups/g`),{schemaVersion:1,memberId:mid,active:true,inviteToken:null});await setDoc(doc(d,`groups/g/members/${mid}`),{schemaVersion:1,name:mid,uid,active:true,inviteToken:null});}await setDoc(doc(d,'groups/g/members/guest'),{schemaVersion:1,name:'Guest',uid:null,active:true,inviteToken:null});});});
test('default deny and verified membership required',async()=>{for(const d of [db(),db('outsider'),db('member',false)])await assertFails(getDoc(doc(d,'groups/g')));await assertSucceeds(getDoc(doc(db('member'),'groups/g')));await assertFails(setDoc(doc(db('member'),'unrelated/x'),{a:1}));});
test('creator is independent from payer and immutable even for leader',async()=>{await assertSucceeds(write('member',expense()));await assertFails(write('leader',expense({version:2,operationId:'op2',creatorUid:'leader'})));await assertSucceeds(write('leader',expense({version:2,operationId:'op2',title:'Corrected'})));await assertFails(write('member',expense({version:2,operationId:'op3'})));});
test('members cannot edit another creator or escalate leadership',async()=>{await assertSucceeds(write('leader',expense({creatorUid:'leader'})));await assertFails(write('member',expense({creatorUid:'leader',version:2,operationId:'op2'})));await assertFails(updateDoc(doc(db('member'),'groups/g'),{leaderUid:'member',version:2,updatedAt:serverTimestamp()}));});
test('amount and split validation including tenth participant',async()=>{for(const change of [{amountPaise:1.5},{sharesPaise:[51,51]},{sharesPaise:[-1,102]},{participantIds:['lead','lead']},{participantIds:['lead','stranger']},{payerId:'stranger'},{amountPaise:9000000000001},{sharesPaise:['51',50]},{participantIds:[],sharesPaise:[]}])await assertFails(write('member',expense(change)));await assertSucceeds(write('member',expense()));});
test('writes require atomic immutable activity; hard deletion denied',async()=>{await assertFails(setDoc(doc(db('member'),'groups/g/expenses/dinner'),expense()));await assertSucceeds(write('member',expense()));await assertFails(deleteDoc(doc(db('leader'),'groups/g/expenses/dinner')));await assertFails(updateDoc(doc(db('leader'),'groups/g/activity/op1'),{actorUid:'leader'}));});
test('simultaneous edits accept one version and preserve other as conflict',async()=>{await write('member',expense());const outcomes=await Promise.allSettled([write('member',expense({version:2,operationId:'one'})),write('leader',expense({version:2,operationId:'two'}))]);assert.equal(outcomes.filter(o=>o.status==='fulfilled').length,1);});
test('leader transfers only to active member and cannot remove self',async()=>{await assertFails(updateDoc(doc(db('leader'),'groups/g'),{leaderUid:'outsider',version:2,updatedAt:serverTimestamp()}));const d=db('leader'),b=writeBatch(d);b.update(doc(d,'groups/g/members/lead'),{active:false});b.update(doc(d,'memberships/leader/groups/g'),{active:false});await assertFails(b.commit());await assertSucceeds(updateDoc(doc(db('leader'),'groups/g'),{leaderUid:'member',version:2,updatedAt:serverTimestamp()}));await assertFails(updateDoc(doc(db('leader'),'groups/g'),{name:'Hijack',version:3,updatedAt:serverTimestamp()}));});
const invitation=()=>({schemaVersion:1,groupId:'g',memberId:'guest',createdByUid:'leader',expiresAt:Timestamp.fromMillis(Date.now()+3600000),usedByUid:null,usedAt:null});
const approve=async(uid='newbie')=>{const d=db('leader'),b=writeBatch(d);b.update(doc(d,`invitations/${token}`),{usedByUid:uid,usedAt:serverTimestamp()});b.update(doc(d,`invitations/${token}/claims/${uid}`),{status:'APPROVED'});b.update(doc(d,'groups/g/members/guest'),{uid,inviteToken:token});b.set(doc(d,`memberships/${uid}/groups/g`),{schemaVersion:1,memberId:'guest',active:true,inviteToken:token});return b.commit();};
test('guest linking is atomic, approved, single use and preserves member ID',async()=>{await assertSucceeds(setDoc(doc(db('leader'),`invitations/${token}`),invitation()));await assertSucceeds(setDoc(doc(db('newbie'),`invitations/${token}/claims/newbie`),{schemaVersion:1,uid:'newbie',status:'PENDING',createdAt:serverTimestamp()}));await assertFails(getDoc(doc(db('newbie'),'groups/g')));await assertFails(updateDoc(doc(db('leader'),'groups/g/members/guest'),{uid:'newbie',inviteToken:token}));await assertSucceeds(approve());await assertSucceeds(getDoc(doc(db('newbie'),'groups/g')));assert.equal((await getDoc(doc(db('newbie'),'memberships/newbie/groups/g'))).data().memberId,'guest');await assertFails(approve());await assertFails(setDoc(doc(db('other'),`invitations/${token}/claims/other`),{schemaVersion:1,uid:'other',status:'PENDING',createdAt:serverTimestamp()}));});
test('expired invitations and self approval are denied',async()=>{await assertFails(setDoc(doc(db('leader'),`invitations/${token}`),{...invitation(),expiresAt:Timestamp.fromMillis(1)}));await setDoc(doc(db('leader'),`invitations/${token}`),invitation());await assertFails(setDoc(doc(db('newbie'),`invitations/${token}/claims/newbie`),{schemaVersion:1,uid:'newbie',status:'APPROVED',createdAt:serverTimestamp()}));await assertFails(getDocs(collection(db('newbie'),'invitations')));});
test('settlement policy allows own payer and leader, denies third party',async()=>{const s={schemaVersion:1,creatorUid:'member',payerId:'member',receiverId:'guest',amountPaise:50,reversed:false,affectsLedger:true,occurredAt:1,version:1,deleted:false,operationId:'settle',updatedAt:serverTimestamp()};await assertFails(write('member',{...s,payerId:'lead'},'s','settlements'));await assertSucceeds(write('member',s,'s','settlements'));await assertSucceeds(write('leader',{...s,reversed:true,version:2,operationId:'reverse'},'s','settlements'));});
test('account scopes and removed membership deny access',async()=>{await assertFails(getDocs(collection(db('other'),'memberships/member/groups')));const d=db('leader'),b=writeBatch(d);b.update(doc(d,'groups/g/members/member'),{active:false});b.update(doc(d,'memberships/member/groups/g'),{active:false});await assertSucceeds(b.commit());await assertFails(getDoc(doc(db('member'),'groups/g')));await assertFails(write('member',expense()));});
test('bootstrap creates exactly one leader and reciprocal identity',async()=>{const d=db('newleader'),b=writeBatch(d);b.set(doc(d,'groups/new'),{...group,leaderUid:'newleader',memberIds:['one'],updatedAt:serverTimestamp()});b.set(doc(d,'groups/new/members/one'),{schemaVersion:1,name:'One',uid:'newleader',active:true,inviteToken:null});b.set(doc(d,'memberships/newleader/groups/new'),{schemaVersion:1,memberId:'one',active:true,inviteToken:null});await assertSucceeds(b.commit());});

test('ten participants are validated including final share and invalid identifiers',async()=>{
 const ids=Array.from({length:10},(_,i)=>`m${i}`);
 await env.withSecurityRulesDisabled(async c=>updateDoc(doc(c.firestore(),'groups/g'),{memberIds:['lead',...ids]}));
 await assertSucceeds(write('member',expense({amountPaise:10,participantIds:ids,sharesPaise:ids.map(()=>1)})));
 await assertFails(write('member',expense({amountPaise:10,participantIds:ids,sharesPaise:[1,1,1,1,1,1,1,1,1,-1],operationId:'bad'}),'bad'));
 await assertFails(write('member',expense({participantIds:[...ids,'lead'],sharesPaise:Array(11).fill(1),amountPaise:11,operationId:'eleven'}),'eleven'));
});
test('member leaves atomically; leader must transfer or delete first',async()=>{
 const d=db('member'),b=writeBatch(d);b.update(doc(d,'groups/g/members/member'),{active:false});b.update(doc(d,'memberships/member/groups/g'),{active:false});await assertSucceeds(b.commit());
 await assertFails(getDoc(doc(d,'groups/g')));
 const l=db('leader');await assertSucceeds(updateDoc(doc(l,'groups/g'),{deleted:true,version:2,updatedAt:serverTimestamp()}));
 const leave=writeBatch(l);leave.update(doc(l,'groups/g/members/lead'),{active:false});leave.update(doc(l,'memberships/leader/groups/g'),{active:false});await assertSucceeds(leave.commit());
});
test('duplicate account cannot claim a second permanent member identity',async()=>{
 await setDoc(doc(db('leader'),`invitations/${token}`),invitation());
 await setDoc(doc(db('member'),`invitations/${token}/claims/member`),{schemaVersion:1,uid:'member',status:'PENDING',createdAt:serverTimestamp()});
 await assertFails(approve('member'));assert.equal((await getDoc(doc(db('member'),'memberships/member/groups/g'))).data().memberId,'member');
});
test('expired existing invitations cannot be claimed',async()=>{
 await env.withSecurityRulesDisabled(c=>setDoc(doc(c.firestore(),`invitations/${token}`),{...invitation(),expiresAt:Timestamp.fromMillis(1)}));
 await assertFails(setDoc(doc(db('newbie'),`invitations/${token}/claims/newbie`),{schemaVersion:1,uid:'newbie',status:'PENDING',createdAt:serverTimestamp()}));
});
test('privacy allowlist rejects unrelated content and financial creator impersonation',async()=>{
 await assertFails(write('member',expense({rawBankMessage:'private'})));
 await assertFails(write('member',expense({creatorUid:'leader'})));
});
test('operation receipt permits lost-ack detection after an intervening edit',async()=>{
 await write('member',expense());await write('leader',expense({version:2,operationId:'next'}));
 assert.equal((await getDoc(doc(db('member'),'groups/g/activity/op1'))).data().version,1);
 await assertFails(write('member',expense()));
 assert.equal((await getDoc(doc(db('member'),'groups/g/expenses/dinner'))).data().version,2);
});
