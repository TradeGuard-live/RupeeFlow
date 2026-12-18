# Post-hardening audit — 18 December 2026

Starting revision: `343af75980d7ab0ed0c7bffca635bc7b767066b6`, clean `main`.
PR #2 commits: fe63b15, 25d1617. PR #3 commits: 8d445c4, 41909b7, 69acc5d, fe127ae.
Latest main CI: https://github.com/TradeGuard-live/RupeeFlow/actions/runs/49927823558 (success).
Fresh local baseline is running; the earlier session's temporary evidence was unavailable.

## Prioritized findings before edits

1. **High, confirmed:** current and legacy restore accept unrecognized enum strings. Room defaults unknown transaction status to ACTIVE, settlement status to SUCCESS and savings direction to DEPOSIT. Validate explicit values before any restore mutation, preserve absent legacy defaults, and test atomic rejection.
2. **High, outstanding:** preview-first reference claims can prevent later authenticated evidence from reaching reconciliation. Requires careful handling of resolved/dismissed rows and duplicate ledger postings; do not simply move reconciliation before deduplication.
3. **High, residual:** app-private SQLite and attachments have no application-level encryption. A migration, key-loss recovery and device validation strategy is required before conversion, per the requested constraint.
4. **Medium, confirmed:** Gmail authentication header domain parsing accepts a prefix of malformed header.from values. Tighten token boundaries with regression tests; receiver header interpretation remains defense in depth rather than a bank signature.
5. **Medium, confirmed:** attachment import and display decode full-size images before scaling. Bound decoding and close streams deterministically.
6. **Medium, outstanding:** preferences recovery, durable SMS processing after forced termination, real-device lock and filesystem power-loss testing remain incomplete.
7. **Release configuration:** App Links verification is disabled and checked-in assetlinks contains a placeholder certificate; do not enable based on a placeholder. R8 disabled; a successful compilation alone would not verify reflective Gmail and device UI paths.
8. **Documentation:** README contains only the project name.

This is an in-progress evidence record, not a production approval or a claim of exhaustive manual coverage.

## Baseline and prior-work verification

Fresh clean-main execution: `clean testDebugUnitTest lintDebug assembleDebug --continue --no-daemon --max-workers=2` passed. XML totals: 1,674 tests, zero failures/errors/skips. Lint: 88 warnings, 31 informational findings, zero errors. The previous report's test count is reproducible on merged main, including fe127ae.

Code inspection confirmed the shared transactional ingestion gate, scoped reference keys, complete table snapshot, staged attachments, savings transaction wrapper, trusted Gmail transport, explicit notification package selection and lock/privacy gates. PR #3 did not implement live database encryption, preference recovery, verified hosting, or device acceptance testing. Main CI's Gitleaks, dependency, unit, lint and debug checks passed. Its release artifact upload steps were skipped, so that CI run alone is not proof of a signed production artifact.

## Changes and rationale

- **Backup domain validation:** reject explicit unknown enum values in current snapshots and legacy formats before staging attachments or touching Room. Missing legacy fields retain version-compatible defaults. Validate snapshot booleans as 0/1 and reject booleans masquerading as amounts/identities. Tests cover rejection and unchanged existing data.
- **Savings correctness:** recompute edited history using exact integer arithmetic; reject negative or non-Long balances inside the existing transaction. Deleting a spent deposit or overflowing an edited deposit now rolls back instead of silently clamping/saturating.
- **Preview reconciliation:** trusted incoming evidence may retry reconciliation for one matching unresolved preview within the existing bounded reference window. Reuse its audit identity, preserve terminal decisions, reject ambiguity and active-ledger duplicates, and retain transaction rollback on failure. The ordinary matching engine still decides whether payment evidence is sufficient.
- **Gmail header parsing:** compare complete authentication-result tokens, preventing malformed `header.from=hdfcbank.com@evil.test` from matching a trusted prefix. This is parser hardening, not a claim of cryptographic bank authentication.
- **Image allocation:** use a bounds pass and power-of-two sampling before pixel decode for imported/displayed images; close each stream with `use`. Extreme panoramas are bounded by the largest dimension. No runtime performance benchmark is claimed.
- **README:** document architecture, storage, detection, OAuth/SMS, payment links, backup/recovery, privacy, builds, tests, signing and troubleshooting.

No dependency changes, Room migrations or feature removals are included. Removed code consists of unsafe fallback acceptance at the import boundary, saturating savings recomputation and full-size image decode call sites; compatibility converters remain for existing databases.

## Feature review and evidence limits

| Area | Evidence in this audit | Remaining acceptance work |
|---|---|---|
| SMS and bank parsers | Receiver/permission and shared coordinator inspected; existing parser regression suite rerun | Forced process death and actual carrier delivery; `goAsync` is not durable scheduling |
| Gmail/HDFC/multi-bank/history | Worker transport, verifier, checkpoint architecture and merged changes inspected; auth token parser regressions added | Live OAuth revocation/quota and historical mailbox device runs |
| Notifications and cross-source deduplication | Shared gate traced; preview/trusted, terminal, retry and existing reference tests | Real notification provenance remains platform-dependent |
| UPI/manual/automatic settlements | Reconciler and shared gate traced; existing callback/UTR suite rerun | PSP device matrix, actual bank confirmation, standalone request preview upgrade |
| Payment links/QR | Existing parsing/redesign tests and two hosted-page tests executed | Hosted association endpoint returns 404; issuer authenticity is not provided |
| Tags/tag reports | fe127ae, repository atomic assignment and DAO changes inspected; existing suite rerun | Visual multi-select and large report device verification |
| Finance/daily averages | Aggregator/ledger paths inspected; existing financial regression suite rerun | Does not prove all combinations of corrupted historical data are recoverable |
| Savings | Exact recomputation and rollback regression fixes | Import still needs broader cached-balance/history invariant coverage |
| SplitPro/groups | Existing group, allocation and settlement suite rerun | No exhaustive visual review of every group screen |
| Backup/restore | Current and legacy domain checks, table codec and attachment publication inspected/tested | Preferences absent, merge-ID conflicts, filesystem power loss, 10MB backup versus 15MB attachment limits |
| Lock/PIN/biometrics/widgets | Prior lifecycle/privacy changes verified in source; OS credential design confirmed | No connected device for lifecycle/screenshots/biometric acceptance |
| PDF/settings/resources | Existing automated suite rerun; FileProvider paths scoped to receipts/reports/QR | Visual PDF, accessibility and settings restoration coverage incomplete |
| Build/dependencies/secrets | Main CI Gitleaks success; fresh OSV query for 231 coordinates returned no advisories | Unknown vulnerabilities are not excluded; no independent full-history local secret scan |

This table distinguishes code inspection and automated coverage from device validation. Recursive inventory is not a claim that every line, screen or possible workflow received exhaustive manual review.

## Release decisions and lint triage

On 18 December 2026 the configured host's public `/.well-known/assetlinks.json` returned HTTP 404. The checked-in file contains a placeholder certificate. Keep `autoVerify=false` until the owner deploys and verifies the correct Play signing-certificate association.

Minification has been disabled since the initial commit; Git history supplies no documented runtime justification. Existing rules broadly retain Room/domain models but do not establish that every reflective Gmail integration works after shrinking. R8 remains disabled pending a minified device test matrix. Enabling it on build success alone would not satisfy the requested safety condition.

Lint's two TrustAllX509TrustManager warnings point into google-http-client 1.45.0, not app-defined trust managers. App Gmail code uses `GoogleNetHttpTransport.newTrustedTransport`; no trust-all call was found in app source. StaticFieldLeak warnings concern a singleton created with applicationContext and a ViewModel supplied applicationContext by its factory. No suppression added. Other warnings include dependency-update notices, hardcoded text, small text, content descriptions, locale formatting and unused resources. They remain visible; dependencies/resources were not removed solely because of a lint label.

## Outstanding risks and release gates

The requested production acceptance criteria are **not all met**. There is no connected Android device (`adb devices` empty). Live DB/attachments remain unencrypted at the application layer; introducing encryption requires a tested migration, transactional rollback, Keystore invalidation/key-loss recovery, restore compatibility and physical-device validation. Do not erase the existing database to implement encryption.

Durable SMS processing, preference recovery, full accessibility/UI profiling, power-loss testing and minified release testing remain open. Ambiguous/old or terminal previews intentionally stay manual; standalone payment-request metadata can still require manual review after an earlier preview. Valid enum values do not prove all imported financial relationships are semantically correct. These limitations must not be represented as a clean production sign-off.

## File inventory for this change

Modified:

- `README.md`
- `app/src/main/java/com/naman/rupeeflow/data/email/GmailEvidenceVerifier.kt`
- `app/src/main/java/com/naman/rupeeflow/data/email/TransactionIngestionCoordinator.kt`
- `app/src/main/java/com/naman/rupeeflow/data/local/ImageStorageManager.kt`
- `app/src/main/java/com/naman/rupeeflow/data/repository/BackupRestoreRepository.kt`
- `app/src/main/java/com/naman/rupeeflow/data/repository/DatabaseBackupCodec.kt`
- `app/src/main/java/com/naman/rupeeflow/data/repository/SavingsGoalRepository.kt`
- `app/src/main/java/com/naman/rupeeflow/ui/components/AppImageComponents.kt`
- `app/src/test/java/com/naman/rupeeflow/security/ComprehensiveHardeningTest.kt`

Added:

- `app/src/main/java/com/naman/rupeeflow/data/local/BoundedImageDecoder.kt`
- `app/src/main/java/com/naman/rupeeflow/data/repository/BackupDomainValidation.kt`
- `app/src/test/java/com/naman/rupeeflow/data/BoundedImageDecoderTest.kt`
- `app/src/test/java/com/naman/rupeeflow/data/GmailEvidenceVerifierTest.kt`
- `docs/audit/POST_HARDENING_AUDIT.md`

Removed files: none. Dependencies upgraded or removed: none. Existing migrations and historical schemas preserved.

## Final executed validation

- Full final command: `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease bundleRelease --continue --no-daemon --max-workers=2`: **BUILD SUCCESSFUL**.
- XML totals: **1,692 tests, zero failures/errors/skips** (18 additional tests versus clean main).
- Lint: **zero errors, 88 warnings, 31 informational findings**, unchanged from baseline; no new suppression/baseline added.
- Release APK signature verified with Android build-tools `apksigner verify` (exit 0). AAB built successfully; `jarsigner -verify` reports “jar verified” plus self-signed/untrusted-chain, missing-timestamp and JarFile/JarInputStream archive-layout warnings. This is not Play upload or device acceptance verification.
- Hosted payment page: two tests passed.
- OSV: 231 resolved Maven coordinates, zero returned advisories. No dependency versions changed.
- `git diff --check`: passed.
- Intermediate failures were fixed, not suppressed: a missing InputStream import and lint's API-31-only BigInteger conversion. The final implementation checks the range explicitly before an API-29-compatible conversion.
- New regression coverage: invalid snapshot transaction/payment/boolean states; invalid legacy savings direction; savings overdraw/overflow rollback; trusted preview upgrade, repeated evidence, terminal/untrusted/ambiguous/active-ledger guards and retry rollback; authentication-result token boundaries; sampled image allocation, actual pixel decoding and stream closure.

Branch: `quality/post-hardening-audit`. A draft PR will carry these verified changes while the outstanding acceptance gates remain explicit.
