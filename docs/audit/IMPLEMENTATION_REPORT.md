# Hardening implementation status

Continued 17 December 2026 on `security/comprehensive-project-hardening`. This is an engineering work report, not a completed MASVS certification. See COMPREHENSIVE_AUDIT.md for discovery, priorities and the baseline.

Implemented changes:

- Authentication/privacy: fail-closed preference I/O handling; opt-in SMS default; immediate background lock; modal secure lock window; deferred deep-link navigation; widget state recheck; private notification visibility; authenticated, transactional notification actions; attachment-path diagnostic removal.
- Ingestion: amount/direction-scoped reference claims preserve refunds; active-transaction direction checks; ambiguous missing-reference enrichment rejected; reconciliation exceptions propagate to roll back claims; strict notification package allowlist; bounded messages/MIME traversal; location detection respects the selected mode.
- Gmail: resumable bounded page scans, stable scan boundary, cancellation propagation, account/session checks, sanitized errors, quota/auth retry distinction and aligned sender authentication before automatic reconciliation. Google retains token management. Local disconnect does not revoke the Google account grant; users can revoke it in their Google account connection settings.
- Payment: exact link origin/path validation, duplicate/encoded parameter rejection, bounded fields and strict amounts/expiry; no second URL decode; explicit sender-identity warning; exact BigInt currency handling on the hosted page. Receiver VPA alone cannot identify the payer of a request. Standalone request tracking no longer consumes incoming income.
- Recovery: complete schema-20 table snapshots (backup format 6), legacy format 1–5 import, schema/version validation, unique staged attachments published before database references, rollback cleanup, no arbitrary attachment-path import, scoped relationship replacement, and parent upserts avoiding cascading deletion. All historical Room schemas and migration code remain unchanged.
- Savings: mutations use one Room transaction, deposits detect overflow, and edited/deleted entries validate goal ownership.
- CI/dependencies: verified action commit pins, signing secrets passed through environment variables, temporary keystore cleanup, APK verification through apksigner, resolved Maven dependency inventory and OSV scan, hosted-page tests. Targeted dependency versions were selected from OSV advisory fixes, not general upgrades.

Verification is recorded below after the final commands finish. Baseline was 1,656 tests passing, debug build passing, and lint with zero errors. Intermediate runs caught and corrected a new test setup return type, missing legacy image handling, invalid legacy fixtures using database versions as backup versions, and an encoded duplicate-query bypass. No test was disabled.

## Remaining work / release limitations

- Application-managed database/attachment encryption is not implemented. Private SQLite remains unencrypted at the application layer. Real-device migration/recovery verification is required before introducing SQLCipher/Keystore conversion.
- Preferences, OAuth grants and app-lock settings are not restored by the table snapshot. Preference backup/recovery remains unfinished; security consent must not be silently copied between devices.
- Notification evidence relies on installed package provenance; Gmail Authentication-Results checking is defense in depth, not a bank-signed transaction feed. Preview-first reference claims can still delay subsequent automatic reconciliation and need further coverage.
- Static payment links have no trusted issuer signature or server replay ledger. Domain ownership, real certificate assetlinks deployment and OAuth/Play approvals remain external requirements.
- Full-resolution image loading, broad UI/performance review, durable SMS work across forced process termination, secret-history scanning and device instrumentation remain unfinished. Automated traversal of all files is not a manual review of every line.
- Filesystem power-loss guarantees and orphan attachment recovery still require physical-device testing. Restore failures are covered by database rollback tests; this does not prove arbitrary power-loss recovery.
- No code has been pushed. Pre-existing user modifications are excluded from hardening staging/commits.

## Final executed checks for this implementation batch

- Unit tests: **1,674 passed**, zero failures/errors/skips, including 18 new hardening tests. Final command used `--max-workers=2` after an earlier executor SIGABRT.
- `lintDebug`: passed, zero errors; 88 warnings and 31 informational findings remain.
- `assembleDebug`, `assembleRelease`, `bundleRelease`: completed successfully with the updated dependencies. The combined invocation failed overall due to the test-executor abort; the subsequent test-only run succeeded.
- Hosted payment page: Node test file passed, covering exact integer amounts and invalid/duplicate parameters.
- OSV: 231 resolved coordinates, zero returned advisories after targeted updates to Guava 33.7.2-android, Bouncy Castle 1.85 (tests), and JSON-java 20260719 (tests). This does not prove absence of unknown vulnerabilities.
- `git diff --check`: passed. No Room schema/migration changes. No push performed.
- Removed code: the incomplete handwritten export serializer was replaced by a complete allowlisted table serializer; unsafe package-name substring trust and swallowed reconciliation errors were removed. Features were not deleted.

## Changed and created files in this batch

Pre-existing user changes in 12 source files and two UPI tests are excluded.

- `.github/workflows/ci.yml`
- `app/build.gradle.kts`
- `app/src/main/java/com/naman/rupeeflow/MainActivity.kt`
- `app/src/main/java/com/naman/rupeeflow/attachment/PendingAttachmentManager.kt`
- `app/src/main/java/com/naman/rupeeflow/data/email/BankEmailParser.kt`
- `app/src/main/java/com/naman/rupeeflow/data/email/GmailConnectActivity.kt`
- `app/src/main/java/com/naman/rupeeflow/data/email/GmailEvidenceVerifier.kt`
- `app/src/main/java/com/naman/rupeeflow/data/email/GmailSyncPolicy.kt`
- `app/src/main/java/com/naman/rupeeflow/data/email/GmailSyncScheduler.kt`
- `app/src/main/java/com/naman/rupeeflow/data/email/HdfcGmailSyncWorker.kt`
- `app/src/main/java/com/naman/rupeeflow/data/email/TransactionIngestionCoordinator.kt`
- `app/src/main/java/com/naman/rupeeflow/data/local/dao/CategoryDao.kt`
- `app/src/main/java/com/naman/rupeeflow/data/local/dao/ExpenseGroupDao.kt`
- `app/src/main/java/com/naman/rupeeflow/data/local/dao/FriendDao.kt`
- `app/src/main/java/com/naman/rupeeflow/data/local/dao/FriendGroupDao.kt`
- `app/src/main/java/com/naman/rupeeflow/data/local/dao/SavingsGoalDao.kt`
- `app/src/main/java/com/naman/rupeeflow/data/local/dao/SettlementDao.kt`
- `app/src/main/java/com/naman/rupeeflow/data/repository/BackupRestoreRepository.kt`
- `app/src/main/java/com/naman/rupeeflow/data/repository/DatabaseBackupCodec.kt`
- `app/src/main/java/com/naman/rupeeflow/data/repository/SavingsGoalRepository.kt`
- `app/src/main/java/com/naman/rupeeflow/data/repository/UserPreferencesRepository.kt`
- `app/src/main/java/com/naman/rupeeflow/data/sms/RupeeFlowNotificationListener.kt`
- `app/src/main/java/com/naman/rupeeflow/data/sms/SmsParser.kt`
- `app/src/main/java/com/naman/rupeeflow/data/sms/SmsReceiver.kt`
- `app/src/main/java/com/naman/rupeeflow/data/sms/TransactionNotificationActionReceiver.kt`
- `app/src/main/java/com/naman/rupeeflow/data/sms/TransactionNotificationHelper.kt`
- `app/src/main/java/com/naman/rupeeflow/di/AppContainer.kt`
- `app/src/main/java/com/naman/rupeeflow/security/AppLockManager.kt`
- `app/src/main/java/com/naman/rupeeflow/ui/screens/upi/PaymentLinkScreen.kt`
- `app/src/main/java/com/naman/rupeeflow/upi/PaymentLinkManager.kt`
- `app/src/main/java/com/naman/rupeeflow/widget/RupeeFlowWidgetManager.kt`
- `app/src/test/java/com/naman/rupeeflow/data/BackupSerializationTest.kt`
- `app/src/test/java/com/naman/rupeeflow/groups/TripCreationAndCollaborationTest.kt`
- `app/src/test/java/com/naman/rupeeflow/qa/MerchantExtractionPersistenceAndLearningQATest.kt`
- `app/src/test/java/com/naman/rupeeflow/qa/SavingsGoalsComprehensiveQATest.kt`
- `app/src/test/java/com/naman/rupeeflow/security/ComprehensiveHardeningTest.kt`
- `app/src/test/java/com/naman/rupeeflow/upi/PaymentLinkManagerTest.kt`
- `docs/HDFC_GMAIL_TRANSACTION_SYNC.md`
- `docs/PAYMENT_LINKS_HOSTING.md`
- `docs/audit/COMPREHENSIVE_AUDIT.md`
- `docs/audit/IMPLEMENTATION_REPORT.md`
- `docs/audit/REPOSITORY_INVENTORY.md`
- `docs/playstore/PRIVACY_POLICY.md`
- `docs/playstore/SMS_PERMISSION_DECLARATION.md`
- `docs/playstore/STORE_LISTING.md`
- `hosting/payment-page/index.html`
- `scripts/payment_page.test.cjs`
- `scripts/scan_dependencies.py`
