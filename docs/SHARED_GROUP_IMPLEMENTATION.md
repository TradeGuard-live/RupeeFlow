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
- [ ] Stable shared identities, validated models and ledger adapter.
- [ ] Non-destructive Room migration and account-scoped durable state.
- [ ] Firebase configuration, authentication and emulator setup.
- [ ] Default-deny rules and executable permission tests.
- [ ] Shared repositories and real-time listeners.
- [ ] Outbox, operation receipts, retries and conflict handling.
- [ ] Guests, invitations and atomic leader approval.
- [ ] Explicit, resumable offline migration with balance verification.
- [ ] Android integration, permissions and sync feedback.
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
