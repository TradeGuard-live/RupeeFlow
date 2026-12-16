# RupeeFlow engineering audit and hardening

Audit date: 16 December 2026. Starting revision: `d16fd27`. Branch: `security/comprehensive-project-hardening`.

## Scope and evidence

One Android application module, Kotlin/Compose, Room schema 20 with exports 1–20, DataStore, Google account OAuth/Gmail, WorkManager, platform SMS/notification ingestion, ZXing QR generation and Google code scanning. Discovery traversed 353 files (including two untracked user tests), approximately 145,234 lines including schemas/tests. See [repository inventory](REPOSITORY_INVENTORY.md). All reachable Git commit metadata and changed-file history were inventoried. No history rewrite, schema removal, database reset, or feature removal is authorized by this audit.

The working tree started with 12 modified source files and two untracked UPI tests. Original bytes and the patch were saved outside the repository. Those changes are the user's work and must not be included in hardening commits. Findings below are based on actual code paths, not feature names. Static traversal and automated tests do not constitute an exhaustive manual device audit or MASVS certification.

## Baseline

`./gradlew clean testDebugUnitTest lintDebug assembleDebug --continue --no-daemon`: successful. 1,656 tests, zero failures/errors/skips. Lint: 88 warnings, 31 informational findings, zero errors. Reports preserved before implementation. Initial sandbox attempt failed because the shared Gradle cache was read-only; the authorized retry succeeded. Release signing checks recorded separately.

## Feature and dependency map

| Feature | Actual flow | Persistence / important boundaries |
|---|---|---|
| App lock | Application lifecycle → AppLockManager → AppLockViewModel → MainActivity/AppLockScreen | DataStore preference; in-memory session; OS BiometricPrompt/device credential (no custom PIN database) |
| SMS | Permission-protected SmsReceiver → SmsParser/bank parsers → TransactionIngestionCoordinator | Room transaction, ingestion keys, pending rows, UPI/settlement repositories |
| Notifications | NotificationListenerService → package selection → classification/parsers → coordinator | System permission; package provenance; in-memory cache plus durable keys |
| Gmail | GmailConnectActivity → GoogleAccountCredential → scheduler → worker → MIME/bank parsers → coordinator | Google manages tokens; locally stored account address/checkpoint; network and OAuth failures |
| Pending review | PendingTransactionsViewModel / notification action receiver → transaction and pending repositories | Approval must atomically create a transaction and resolve the detection |
| UPI | Payment/settlement screen → validated intent → external app → response parser → independent evidence matching | Callback success remains pending; bank matching and explicit manual correction affect ledger |
| Payment requests | PaymentLinkManager → HTTPS/custom link → PaymentLinkScreen/static landing page | Local request records; external links have no cryptographic issuer identity |
| Finance | Transaction/settlement repositories → LedgerCalculator/PersonalFinancialAggregator → Overview, Analytics, Calendar, Report | Integer paise; personal share vs gross bill; refunds; status and local dates |
| Tags | TagRepository → tags + transaction_tags → transaction filters/reporting | User currently has uncommitted improvements in this path |
| Savings | SavingsGoalRepository → goal + dated entry DAOs → savings screens | Coupled balance/history writes need atomicity |
| SplitPro/groups/friends | Group/friend/settlement repositories → participant/item allocations and activity history | Foreign keys, reversals, manual/automatic verification |
| Backup | Settings → BackupRestoreRepository → AES-GCM envelope / JSON → Room + attachment files | Password-derived portable encryption; legacy formats; filesystem/DB commit ordering |
| Attachments/location | PendingAttachmentManager/ImageStorageManager; OfflineLocationManager | Private files/FileProvider; explicit optional location modes; lifecycle/picker continuation |
| Widgets/voice | Widget manager → finance aggregators; speech recognizer → NLP → validator/executor | Lock redaction; system speech service may use network; input confirmation |
| Build/release | Gradle → Kotlin/KSP/Room → tests/lint → APK/AAB; GitHub Actions | Signing gate, dependency graph, action/download provenance |

## Initial findings, before implementation

| ID | Severity | Verified code issue | Consequence / required correction |
|---|---|---|---|
| AUTH-01 | High | Preference I/O failure emits empty preferences; disabled biometric preference implies unlocked | Fail closed on storage errors |
| AUTH-02 | High | Notification actions do not check session and approval uses separate writes | Locked mutation and concurrent duplicate approval; authenticate and transact |
| AUTH-03 | High | Background widget refresh happens before lock state changes; lock is only a composable overlay | Stale private widget values and separate dialog-window exposure; immediate lock and modal protection |
| ING-01 | High | Global reference key ignores direction; legacy and active checks can match debit/refund | Legitimate refunds can be dropped |
| ING-02 | High | Reconciliation exceptions are swallowed inside the ingestion transaction | Partial reconciliation can commit; propagate failure/cancellation for rollback |
| ING-03 | High | Notification packages containing bank/pay/upi are accepted | Arbitrary similarly named app can manufacture financial evidence |
| ING-04 | High | Standalone payment-request match resolves incoming credit without adding income | Missing income; request tracking must not consume a financial posting |
| SYNC-01 | High | Gmail stops after 500 newest messages and records current time | Older eligible messages lost; persist resumable bounded scan and checkpoint only on completion |
| SYNC-02 | Medium | Worker catches cancellation; disconnect lacks in-flight account checks; raw exception saved | Stale sync/data writes and diagnostic privacy risk |
| LINK-01 | High | HTTPS path prefix, duplicate parameters, user-info/port and malformed expiry not rejected | Conflicting or deceptive external payment instruction |
| LINK-02 | Medium | Static landing page uses Number/toFixed and accepts malformed amounts | Rounding or parameter interpretation mismatch |
| BACKUP-01 | High | Version-5 export omits tags, requests, items, dedup keys, report drafts and preferences | Incomplete recovery |
| BACKUP-02 | High | Database commits before attachment finalization; unresolved paths are retained | Partial restore and arbitrary private-file reference |
| BACKUP-03 | High | Restore clears all allocations and REPLACE parent writes can cascade | Unrelated relationships can be deleted in a merge restore |
| SAVE-01 | High | Savings entry and cached balance updates are separate operations | Lost updates, double withdrawals, inconsistent interrupted writes |
| PRIV-01 | Medium | SMS defaults on despite documentation; notification financial content is not explicitly private | Consent/default and lock-screen disclosure gaps |
| PRIV-02 | Medium | Attachment diagnostics include paths/URIs; documents claim entirely offline/encrypted SQLite | Privacy disclosures do not match implementation |
| STORAGE-01 | High (residual) | SQLite and attachments are app-private but not application-encrypted | Device compromise/privileged extraction risk; encryption requires proven migration/recovery first |
| BUILD-01 | Medium | CI interpolates signing secrets in shell code, downloads scanner without integrity verification | Secret handling and supply-chain risks |
| PERF-01 | Medium | Images decode at full resolution before scaling | Large image memory pressure |

## External requirements and limitations

Verified App Links require ownership of the configured host and a deployed `/.well-known/assetlinks.json` containing the real release certificate. A static URL has no trusted signing service: syntax validation cannot authenticate its sender or prevent an issuer from changing parameters. Payment review must clearly display recipient/amount; no link-open or app-return may prove settlement. Google OAuth production verification and Play SMS permission approval remain publisher responsibilities.

Database encryption is deliberately gated on recovery verification; no destructive conversion or hardcoded key will be introduced. OS application isolation and file-based encryption are useful but are not SQLCipher/Keystore database encryption. Real-device biometrics, SMS delivery, actual bank messages, PSP callbacks, process death, and power-loss behavior require device QA in addition to JVM tests.

References: [Android deep-link security](https://developer.android.com/privacy-and-security/risks/unsafe-use-of-deeplinks), [OWASP MASVS storage](https://mas.owasp.org/MASVS/05-MASVS-STORAGE/), [Play SMS policy](https://support.google.com/googleplay/android-developer/answer/10208820), [permission declaration](https://support.google.com/googleplay/android-developer/answer/9214102). These inform the checks; this report does not claim external compliance approval.

Implementation and final verification are recorded in IMPLEMENTATION_REPORT.md when available.
