# RupeeFlow

RupeeFlow is an Android personal-finance application for tracking income, expenses, savings and shared balances in Indian rupees. It can turn supported bank messages into reviewable transaction candidates and reconcile UPI activity against independent evidence.

## Features

- Manual income/expense tracking, categories, multiple tags, date filters, analytics and PDF reports.
- SMS, bank-email and supported app-notification detection with a shared ingestion gate.
- Gmail historical synchronization with resumable checkpoints.
- Friends, SplitPro groups, item allocations, manual settlements and UPI reconciliation.
- UPI QR generation/scanning, external payment-app launch and shareable payment requests.
- Savings goals with dated deposit/withdrawal history.
- Password-encrypted portable backups, private attachments, optional app lock and widgets.

## Architecture and storage

The single `app` module uses Kotlin, Jetpack Compose, ViewModels, coroutines/Flow, Room, DataStore and WorkManager. `AppContainer` wires repositories and services. Financial models and matching logic live under `domain`; Android integrations live under `data`, `upi`, `security` and `widget`.

Room schema 21 stores transactions, categories, tags and tag assignments; friends/groups, participants and item allocations; settlements/payment requests; pending detections and ingestion keys; savings goals/entries; report drafts and input history. Schema 21 adds account-scoped shared-group cache/outbox, conflict, identity-mapping and migration tables. Historical schema exports are in `app/schemas`; preserve them when adding migrations. Preferences are stored separately in DataStore. Monetary records use integer paise.

Detection follows receiver/worker → parser → `TransactionIngestionCoordinator` → pending review or evidence-based reconciliation → repository/Room → reactive UI. Amount/direction-scoped reference keys and message identifiers prevent repeated ingestion. Ambiguous detections require review. A UPI callback or opened payment link is not proof of payment. Trusted evidence can upgrade one unresolved preview; ambiguous, terminal or old matches remain subject to review. See the audit report for remaining limits.

## Build and test

Install Android SDK 36 and a JDK compatible with the checked-in Gradle wrapper. CI configures JDK 17; Kotlin/Java bytecode targets 17. Set `sdk.dir` in your untracked `local.properties` (see `local.properties.example`).

```sh
./gradlew clean
./gradlew testDebugUnitTest --max-workers=2
./gradlew lintDebug
./gradlew assembleDebug
node --test scripts/payment_page.test.cjs
./gradlew :app:writeDependencyInventory
python3 scripts/scan_dependencies.py
```

The dependency scan needs network access to OSV. Unit tests include Robolectric/Room integration tests; they do not replace emulator and physical-device QA. Reports are generated under `app/build/reports`, with XML test results under `app/build/test-results`.

## Gmail and SMS setup

Follow [Gmail setup and synchronization](docs/HDFC_GMAIL_TRANSACTION_SYNC.md). Configure the Android OAuth application for the correct package and signing certificate in your own Google project. The app requests Gmail read access; production OAuth verification is the publisher's responsibility. Google manages account tokens. Disconnecting locally stops app synchronization but does not revoke the grant in Google account settings.

SMS detection is opt-in and needs runtime permission. Notification detection requires explicit notification-listener access. Denied permissions should leave manual entry available. Review the [SMS declaration](docs/playstore/SMS_PERMISSION_DECLARATION.md) before distribution; this repository is not evidence of Play approval.

## UPI and payment links

Links use a static HTTPS landing page and the configured Android URL handler. Follow [hosting instructions](docs/PAYMENT_LINKS_HOSTING.md) to deploy `hosting/payment-page`, set `RUPEEFLOW_PAYMENT_LINK_BASE_URL`, and publish a real certificate association. The checked-in assetlinks certificate is a placeholder and Android verification is disabled. Link syntax checks do not authenticate an issuer; users must review the recipient and amount. Do not treat external app responses as bank-confirmed settlement.

## Backup and restore

Format 6 exports the schema-20 table snapshot plus supported attachments. Formats 1–5 remain importable. Portable encrypted backups use a password-derived key and authenticated AES-GCM encryption. Keep the password and a tested backup independently; an encrypted backup cannot be recovered without its password.

Restore validates supported versions, relationships and explicit enum states. Database writes are transactional; new attachment files are staged before their database references are committed. Merge restore updates matching identifiers; it is not a cross-device conflict-resolution service. Preferences, OAuth grants and app-lock settings are not included. Test recovery on a separate installation before relying on a backup. Backup size limits can reject large attachment collections.

## Security and privacy

App lock uses Android biometrics/device credentials, not a separately stored application PIN. Sensitive UI and widgets are gated by the lock state. SQLite and attachments are app-private but are **not encrypted at the application layer**. Portable backup encryption does not encrypt the live database. Adding live encryption requires a migration and key-loss recovery design.

Gmail, account authorization and optional system services can use the network. See the [privacy policy](docs/playstore/PRIVACY_POLICY.md). Avoid putting bank messages, personal data, OAuth credentials or keystores into commits, issues or logs.

## Release configuration

Provide `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` through a secure environment or the documented local signing properties. Never commit those values. CI reconstructs its temporary keystore from repository secrets and verifies signed artifacts. There is no debug-key fallback for a production signing configuration.

```sh
./gradlew assembleRelease bundleRelease --max-workers=2
```

Check that artifacts are signed with the intended certificate before distribution. R8 minification is currently disabled; enabling it requires testing reflective integrations and release behavior on devices, beyond a successful build. App Links, Google OAuth and store approvals require publisher-controlled external configuration.

## Troubleshooting

- SDK errors: check the installed SDK and `sdk.dir`; do not commit machine-specific paths.
- Gmail authorization errors: verify package/certificate/account configuration and reconnect; distinguish revoked access from quota retries.
- Missing detections: check consent/permissions, pending and unknown queues, supported sender formats and sync state before reimporting messages.
- UPI remains pending: an app callback alone is insufficient. Review matching bank evidence or use the explicit manual workflow.
- Restore rejected: confirm app/format compatibility, password, intact attachments and size limits. Preserve the original backup rather than editing financial states to bypass validation.
- Test executor aborts under memory pressure: retry a test-only invocation with `--max-workers=2`; an aborted run is not a passing run.

## Audit status

See [post-hardening audit](docs/audit/POST_HARDENING_AUDIT.md), [previous implementation evidence](docs/audit/IMPLEMENTATION_REPORT.md) and [prior findings](docs/audit/COMPREHENSIVE_AUDIT.md). Passing automated checks does not establish perfect security or completion of device acceptance testing.

## Cloud shared groups (feature implementation)

SplitPro now includes an optional shared-group flow backed by Firebase Auth and Firestore,
with persistent offline drafts, version conflicts, guest invitations and verified local migration.
Existing offline groups remain usable without sign-in. Cloud configuration is optional for builds.

See [the implementation record and release gates](docs/SHARED_GROUP_IMPLEMENTATION.md) for
Firebase Spark/emulator setup, permissions, data isolation, migration behavior and test evidence.
Native SwiftUI source is under [iosApp](iosApp/README.md); it has **not** been built or tested with
macOS/Xcode here. Production provider/domain configuration and cross-device acceptance testing
are still required. Nothing has been deployed to Firebase by this implementation.
