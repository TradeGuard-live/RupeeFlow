# Shared group implementation

## Audit (2026-12-22)

The starting branch was `quality/post-hardening-audit`; implementation is on
`feature/cloud-shared-groups`. No working-tree changes existed before this work.

- Room is schema 20, with exported schemas 1–20, explicit migrations, and no destructive fallback. Expense groups use local Long IDs; friends are linked through friend groups. Transactions, participants, item allocations, settlements and activities have independent local tables.
- SplitProViewModel aggregates repositories and LedgerCalculator. Both SplitPro screens and ordinary group screens operate on local IDs. `null` payer/participant means this installation's user, not a global identity.
- LedgerCalculator uses integer paise, deterministic remainder distribution and greedy debt matching. It includes refunds, ignores inactive expenses and reversed/non-ledger settlements. SafeMath saturates on overflow. Shared code must retain normal ledger semantics and reject invalid or overflowing input.
- SettlementRepository and UPI reconciliation distinguish initiation, evidence and manual records. Opening a UPI app/link is not payment confirmation. Shared settlement records must not assert bank verification.
- Existing Google authorization is Gmail OAuth only. There is no Firebase Authentication, Firestore, App Check or cloud group backend. Gmail grants must remain independent from shared-group sign-in.
- Group activities are local mutable records with actor names, not authenticated audit identities.
- Hosting currently contains a UPI landing page and placeholder Android association. No Firebase deployment configuration is checked in. Existing release signing, app lock, private attachments and backup protections must remain intact.
- Portable backups use a schema-specific allowlist. Account-scoped cloud cache/outbox must stay out of portable backups; old schema-20 snapshots must remain importable after migration.
- Existing tests cover ledger math, Room migrations, repository operations, UPI evidence, backups, app lock and ingestion. JVM/Android SDK availability, emulator downloads and macOS/Xcode verification will be recorded below.

## Architecture decisions

Offline groups retain their existing repositories and GroupType. `syncMode` is independent.
Shared records use UUID member IDs; creator UID, payer member ID and split member IDs
are distinct. Shared cache/outbox/mapping/conflict records are partitioned by Firebase UID.
No general transaction, SMS, Gmail, contact, attachment or credential upload path is added.

Firestore schema v1 uses `groups`, nested `members`, `expenses`, `settlements`, `activity`,
`users`, account-scoped `memberships`, and `invitations` with nested `claims`.
Exactly one `leaderUid` belongs to an active membership. Membership/guest-link approval
is a transaction; invitations do not confer read access. Records have monotonic versions,
immutable creators, operation IDs, server timestamps and tombstones. Financial writes use
optimistic concurrency; conflicting drafts remain local until explicitly resolved.

Initial limits: INR only, 10 split participants per expense, 50 permanent members per group.
Removed members retain historical identity. Membership administration requires connectivity;
financial drafts use a persistent Room outbox. A normal member may record a settlement only
when they are its payer, and edit/reverse only their own settlement; the leader may manage all.
All settlements are user assertions, not bank confirmations.

## Implementation checklist

- [x] Repository audit and feature branch.
- [x] Stable shared identities, validated models and ledger adapter.
- [x] Non-destructive Room migration and account-scoped durable state.
- [x] Firebase configuration, authentication and emulator setup.
- [x] Default-deny rules and executable permission tests.
- [x] Shared repositories and real-time listeners.
- [x] Outbox, operation receipts, retries and conflict handling.
- [x] Guests, invitations and atomic leader approval.
- [x] Explicit, resumable offline migration with balance verification.
- [x] Android integration, permissions and sync feedback.
- [ ] Native SwiftUI client and shared ledger fixtures.
- [ ] Integration verification and configuration documentation.

## Validation log

Initial baseline invocation could not write to the sandboxed Gradle cache; retried with
approved cache access. No production deployment, push or billing change is authorized.

## Release gates

This file records implementation evidence, not a production certification. Firebase project,
provider configuration, domain associations, App Check enforcement, real-device Android QA,
and macOS/Xcode iOS builds must be verified before release. Incomplete work is listed here
explicitly as implementation progresses.

## Implemented phases and evidence

| Phase | Main files | Implemented behavior | Verification / remaining work |
|---|---|---|---|
| Domain identities | `domain/shared/SharedModels.kt`, `shared/fixtures/ledger-v1.json` | Permanent IDs, creator/payer separation, bounded paise validation, existing Kotlin ledger adapter, deterministic debts | Domain and six JSON fixture cases pass on Kotlin; Swift execution pending |
| Room 20 → 21 | `data/shared/SharedStorage.kt`, `RupeeFlowDatabase.kt`, schema `21.json`, `DatabaseBackupCodec.kt` | UID-scoped cache/outbox/conflicts, immutable ID mappings, resumable migration plans, source snapshot guards, schema-20 backup compatibility | Room opens a migrated schema-20 database; original rows and ingestion key survive; duplicate drafts rejected; account partitions and restart persistence tested |
| Authentication | `SharedFirebase.kt`, Gradle configuration, debug network XML | Email/password, verification, recovery, Google Credential Manager, Apple OAuth, linking, sign-out, deletion and Apple revocation | Android compilation verified; real provider flows require publisher configuration and device testing |
| Backend | `firebase/firestore.rules`, indexes, tests, root `firebase.json` | Default deny, verified accounts, active membership, one leader, creator immutability, exact split totals, bounded roster, atomic receipts, guest linking, invitation approval | 18 emulator tests passed; App Check enforcement requires console setup |
| Repository/sync | `SharedRepository.kt`, `SharedSyncWorker.kt` | Room outbox, server transactions, real-time listeners, durable operation IDs/receipts, version checks, conflict drafts, backoff and quota retention | Compiles; storage and server invariants tested; two-device Android/iOS transport acceptance testing pending |
| Invitations | repository, shared screen, Hosting join page, manifest, Apple association | 256-bit random tokens, 24-hour client expiry / 7-day maximum rules expiry, authenticated claims, leader approval, atomic single-use linking, QR and HTTPS links | Emulator approval/replay/expiry/duplicate-account tests pass; real domain associations remain placeholders |
| Offline migration | `SharedGroupMigration.kt` | Explicit consent, stable mapping, saved source snapshot, idempotent uploads, split/item metadata archive, financial-field and balance comparison, local source-change check, verified read-only source handoff | No source deletion; resumable state persistence tested. Device-level interruption testing and large real migrations remain release gates |
| Android UI | `ui/screens/shared/SharedGroupsScreen.kt`, SplitPro navigation/screens | Offline/shared entry, auth, group types, guests, claims, leader transfer, leave/archive/delete, expense drafts, settlements, conflict review, sync statuses, QR | Compiles within existing app-lock navigation; physical-device accessibility/layout and provider UX testing pending |
| iOS | `iosApp/` | SwiftUI offline and shared groups, file-backed account cache/outbox, Auth/App Check, listeners, transactions, guest/invite management, financial editors, conflict review, local migration, Swift ledger | Source written only. No Swift compiler, macOS or Xcode was available; no successful iOS build or parity claim |

### Security and synchronization details

- The single group `leaderUid` is authoritative. There is no client-writable admin flag on users. Live leader changes require the replacement's active membership. Removing the live leader fails. Deleted group tombstones may release the former leader's membership to permit account deletion.
- Membership documents are `/memberships/{uid}/groups/{groupId}`; permanent identities are `/groups/{groupId}/members/{memberId}`. Guests have `uid: null`. Approval writes the invitation, claim, member link and membership together. Existing membership IDs cannot change. Historical payer/participant IDs never change during linking.
- An expense contains `participantIds` and matching `sharesPaise`, with 1–10 unique IDs, nonnegative integer shares and an exact total. The amount limit is 9,000,000,000,000 paise. The leader can edit all expenses; members can edit only records whose immutable `creatorUid` matches their account. All financial changes, including tombstones and reversal flags, require an immutable activity receipt.
- Normal members can create/update settlements only as their own payer and only edit their own records. Leaders can manage any settlement. These are explicit user assertions; shared records do not claim bank verification or consume UPI callbacks as payment evidence. Existing Android UPI evidence workflows remain separate.
- Version mismatch creates a conflict, not an overwrite. A user can adopt the cloud version or submit the retained draft against the observed cloud version. A further intervening change creates another conflict. The receipt makes a retry identifiable even if the first acknowledgement was lost and the record subsequently changed.
- At most one outstanding draft per account/group/record is accepted. Financial changes can be queued offline after the group was opened online. Group creation, roster changes, invitations, leadership and archive/deletion require connectivity. WorkManager retries Android drafts with network constraints; a periodic recovery job catches future retry times. iOS retries while foregrounded/on connectivity changes; background execution is not guaranteed.
- Firestore SDK disk persistence is disabled: Room on Android and protected application-support files on iOS hold account-scoped data. Changing accounts immediately clears the visible account state and cancels old listeners. Callbacks retain their original UID. A confirmed server membership snapshot evicts revoked groups, including caches restored after restart. Revocation cannot erase already-downloaded data on a device that stays offline.
- Quota exhaustion keeps drafts in Pending with bounded exponential retry. Permanent permission/schema errors remain Failed for explicit retry. Conflicts are never discarded automatically.
- Portable Android backups contain offline tables and retained source snapshots, not cloud cache, memberships, outbox, conflict or migration journals. A retained source is restored as a standalone offline group, without authenticating to or editing its former cloud group.
- Migration imports only the explicitly selected group's members, expenses, split/item details, settlements and relevant activity. Bank messages, Gmail content, contact fields, device paths, payment evidence and attachments are excluded. Historical local actor names are archival labels, not authenticated authors. Imported financial creator UID is the uploader because the old database has no authenticated creator identity.
- Original data physically deleted before this feature cannot be reconstructed. Stored ignored/failed/pending/refund states and reversed/non-ledger settlements are preserved. An unsupported or invalid source record stops migration without deleting originals. A source changed during migration requires reconciliation; it is never silently rebased or overwritten.
- Shared source snapshots are retained in Room for reports and backups. Only after cloud verification and a transactional source-signature check is the source marked `SHARED` and removed from offline group selectors. SQL guards reject subsequent local financial edits. New cloud changes do not enter the personal transaction ledger.

## Firebase configuration (publisher-owned)

No project is selected for deployment and no production credentials are checked in.
Use a Firebase Spark project with **Firestore Standard edition**, Authentication, Hosting
and App Check. Do not enable Functions, SMS auth or paid billing for this feature.

1. Create/register Android `com.naman.rupeeflow` and iOS `com.naman.rupeeflow` apps.
2. Enable Email/Password, Google and Apple providers. Configure OAuth client IDs, package
   signing certificate fingerprints, Apple Services ID/key/redirect URL and Apple private
   email relay as required by those providers. Apple setup requires an Apple developer account.
3. Provide the public Android client configuration as Gradle properties in your private
   user Gradle properties file or through `-P` options:

   ```properties
   RUPEEFLOW_FIREBASE_API_KEY=YOUR_PUBLIC_CLIENT_API_KEY
   RUPEEFLOW_FIREBASE_APP_ID=YOUR_ANDROID_FIREBASE_APP_ID
   RUPEEFLOW_FIREBASE_PROJECT_ID=YOUR_PROJECT_ID
   RUPEEFLOW_GOOGLE_WEB_CLIENT_ID=YOUR_WEB_OAUTH_CLIENT_ID
   RUPEEFLOW_SHARED_LINK_HOST=YOUR_PROJECT.web.app
   ```

   These are client identifiers, not Admin SDK credentials. Never place service-account
   private keys, provider signing keys, access tokens or App Check debug tokens in source.
   Missing values leave the shared screen disabled while offline groups continue working.
   The pinned Android BoM is 33.7.0, compatible with this repository's Kotlin 2.0 compiler;
   the current 35.3.0 Auth library failed Kotlin metadata compatibility during development.
   Upgrade compiler/SDK dependencies together and review their security status before release.
4. Register Play Integrity for Android and App Attest for iOS. After validating legitimate
   devices, enable App Check enforcement for the relevant Firebase services in the console.
   Installing a provider in the client alone does **not** enforce App Check. Emulator tests
   validate Rules, not real attestation.
5. Configure email templates, verification/recovery domains and enumeration protection.
   Real provider reauthentication, denied consent and revoked-login scenarios need device QA.
6. Replace `hosting/payment-page/.well-known/assetlinks.json`'s certificate placeholder with
   the production release SHA-256 certificate; replace the Apple Team ID in
   `apple-app-site-association`. Configure the same host in both clients. `/join/<token>` is
   separate from the existing `/pay` route. There are no Dynamic Links.
7. After separate release approval, deploy the exact tested rules/indexes and Hosting files
   to the selected project. **No deployment was performed by this implementation.**

Official references used: [atomic rule validation](https://firebase.google.com/docs/firestore/security/rules-conditions),
[Android Google auth](https://firebase.google.com/docs/auth/android/google-signin),
[Android Apple auth and token revocation](https://firebase.google.com/docs/auth/android/apple),
[Apple auth and deletion](https://firebase.google.com/docs/auth/ios/apple),
[Play Integrity setup](https://firebase.google.com/docs/app-check/android/play-integrity-provider),
[App Attest setup](https://firebase.google.com/docs/app-check/ios/app-attest-provider).

## Local emulator workflow

Use Node 24 and Java 21 or newer for the pinned emulator tooling. The machine's global `firebase` binary
failed during this implementation; use the locked project-local CLI instead.

```sh
cd firebase
npm ci
npm test
```

The test command starts Auth/Firestore against `demo-rupeeflow`, uses no production project,
runs the Node Rules tests and shuts down. To use clients interactively, from the repository root:

```sh
./firebase/node_modules/.bin/firebase emulators:start --project demo-rupeeflow --only auth,firestore,hosting
```

For an Android emulator, build with the public demo identifiers and emulator host:

```sh
./gradlew assembleDebug \
  -PRUPEEFLOW_FIREBASE_PROJECT_ID=demo-rupeeflow \
  -PRUPEEFLOW_FIREBASE_APP_ID=1:123456789:android:demo \
  -PRUPEEFLOW_FIREBASE_API_KEY=demo-api-key \
  -PRUPEEFLOW_FIREBASE_EMULATOR_HOST=10.0.2.2
```

Only debug builds honor the emulator host. Debug cleartext exceptions are limited to
`10.0.2.2`, `localhost` and `127.0.0.1`; release transport policy stays encrypted-only.
Use the Auth Emulator UI to create/verify email accounts. Google/Apple provider device
flows cannot be validated just by passing Rules emulator tests.

## iOS build and validation instructions

`iosApp/project.yml` is an XcodeGen project specification, and `iosApp/Package.swift` is a
standalone Foundation ledger package. On a macOS/Xcode machine:

```sh
cd iosApp
swift test
xcodegen generate
xcodebuild -project RupeeFlow.xcodeproj -scheme RupeeFlow \
  -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

Add the ignored `GoogleService-Info.plist` under `iosApp/RupeeFlow/`, set your signing team,
`GOOGLE_REVERSED_CLIENT_ID`, `SHARED_LINK_HOST`, Sign in with Apple capability and associated
domains. The project spec includes FirebaseAuth, Firestore, App Check and GoogleSignIn packages.
For simulator emulator testing, set `FIREBASE_EMULATOR_HOST=127.0.0.1` in the debug run scheme.
Production App Attest needs a real registered device and publisher setup. If testing against
a real Firebase project on a simulator, configure a debug App Check factory in a private debug
build; never ship or commit a registered debug token.

The native iOS app is a new client, not a port of all Android features. Its offline editor
currently supports equal splits for up to 10 members; shared editors support exact/equal
splits. Android-specific bank ingestion, Gmail, UPI reconciliation and personal-finance screens
are not implemented on iOS. No macOS compilation, Swift fixture execution, signing or device
acceptance results are claimed here.

## Remaining release gates and known limits

- Complete the macOS build and Swift tests, then resolve any Swift/Firebase SDK integration
  errors revealed there. Verify iOS background/foreground behavior and data protection on a device.
- Configure and test actual Google/Apple providers, linking, email verification/recovery,
  recent-login deletion and Apple token revocation on both platforms.
- Exercise two devices through offline creation/editing, process termination at every migration
  checkpoint, lost acknowledgements, membership revocation, quota errors and account switching.
- Device QA for QR scanning/opening, App Links/Universal Links, accessible forms, long member names,
  large histories, and conflict review. The current conflict viewer displays the retained document
  fields; a richer field-by-field diff is a UX improvement, not automatic conflict merging.
- The installation landing page has no fabricated store listing URLs. Add verified Android/iOS
  store links when those listings exist. Expired/used invitation availability is decided by Rules,
  not trusted from the static page.
- There is no paid server cleanup job. Group deletion is a tombstone; historical members and
  activity remain to preserve financial attribution. Define publisher retention/export/deletion
  operations before public launch. Account deletion removes Auth and the user profile after
  leaving groups; historical group attribution is retained.
- Invitations are bearer secrets plus leader approval. Share them privately; inspect the claimant's
  UID before approval. A Firebase UID alone is not a real-world identity check.
- Imported split details and old activity are retained under `imports`/`history`; they are not
  rewritten as authenticated historical events. Their display is currently basic. Attachments
  and private bank evidence intentionally remain on the original device.
- No production-readiness or full cross-platform parity claim is justified until these gates pass.

### Validation commands and logs

The implementation has exercised these commands locally (final counts below are updated after
completion). Generated logs are under `build/reports/shared-groups/` and are not committed.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug :app:writeDependencyInventory --max-workers=2
python3 scripts/scan_dependencies.py
node --test scripts/payment_page.test.cjs
cd firebase && npm test
```

The first Maven scan identified `protobuf-javalite:3.25.1` through Firebase and
GHSA-735f-pc8j-v9w8. A Gradle constraint selects patched `3.25.5`, following the
[upstream protobuf advisory](https://github.com/protocolbuffers/protobuf/security/advisories/GHSA-735f-pc8j-v9w8).
The dependency graph is rescanned after the change; this is dependency maintenance, not a
claim that an automated scan establishes complete application security.

Backup restore invalidates migration plans/ID mappings only for restored offline source IDs;
it does not discard pending shared drafts or mutate remote groups. This prevents a restored
local group from accidentally reusing a previously verified migration checkpoint.

## Final local validation — 2026-12-22

- Android: **1,701 tests passed**, zero failures/errors/skips.
- `lintDebug`: passed with **0 errors and 94 warnings**; warnings were not suppressed.
- `assembleDebug`: passed. Artifact: `app/build/outputs/apk/debug/app-debug.apk`.
- Firestore: **18/18 permission tests passed**, including a rerun using Firebase CLI
  16.0.1 / Firestore emulator 1.23.0, Firebase JS 13.5.1 and Rules Unit Testing 6.0.0.
- Existing hosted payment-page test: **1/1 passed**.
- Resolved Maven OSV scan: **261 coordinates, zero findings** after the protobuf patch.
- npm audit of development-only emulator tooling: **7 moderate findings**, zero high or
  critical findings after updating the initially added tooling. Remaining findings involve
  glob/minimatch and dependent CLI packages. They are not bundled into the Android/iOS app.
  Do not downgrade the CLI to the old version suggested by audit's breaking-change fallback.
  Further patched-version checks were blocked by automatic approval review because workspace
  credits were exhausted; this was a review-system failure, not a safety rejection.
- Association configuration checker correctly fails on the existing Android certificate and
  Apple Team ID placeholders. Publisher values and device verification are still required.
- Swift/Xcode build and Swift fixture execution: **not run; environment unavailable**.
- No Firebase deployment, remote push, production authentication or billing change occurred.

Implementation commits, including final documentation, dependency hardening and expanded
backend tests, are saved on `feature/cloud-shared-groups`. The final commit approval succeeded
after the earlier package-query review failure. The feature is not certified production-ready: the
remaining release gates above, including native iOS validation and cross-device acceptance,
are still open.
