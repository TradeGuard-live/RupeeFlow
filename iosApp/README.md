# RupeeFlow iOS

Native SwiftUI source for offline and shared group expenses, using the same Firestore v1
schema and integer-paise ledger fixtures as Android.

**Unverified on macOS/Xcode.** This repository change was developed in Linux without Swift
or Xcode. A successful iOS build and feature parity are not claimed.

See [configuration, architecture and validation gates](../docs/SHARED_GROUP_IMPLEMENTATION.md).

```sh
swift test
xcodegen generate
xcodebuild -project RupeeFlow.xcodeproj -scheme RupeeFlow \
  -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

Add your ignored `RupeeFlow/GoogleService-Info.plist`, signing team,
`GOOGLE_REVERSED_CLIENT_ID`, `SHARED_LINK_HOST`, Apple sign-in capability and associated domains.
Offline groups work without Firebase configuration or authentication. Cloud data is held in
UID-scoped, file-protected application-support files excluded from device backups.
