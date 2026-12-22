import Foundation
import SwiftUI
import FirebaseCore
import FirebaseAuth
import FirebaseFirestore
import FirebaseAppCheck
import GoogleSignIn
import Network
import RupeeFlowCore

struct CloudRow: Codable, Identifiable {
    var groupId: String
    var kind: String
    var recordId: String
    var json: Data
    var id: String { "\(groupId)/\(kind)/\(recordId)" }
    var fields: [String: Any] { (try? JSONSerialization.jsonObject(with: json) as? [String: Any]) ?? [:] }
}
struct Draft: Codable, Identifiable {
    var id: String = UUID().uuidString
    var ownerUid: String
    var groupId: String
    var kind: String
    var recordId: String
    var json: Data
    var baseVersion: Int64
    var status = "PENDING"
    var attempts = 0
    var nextAttempt = Date.distantPast
    var remoteJson: Data?
    var remoteVersion: Int64?
    var error: String?
}
private struct AccountCache: Codable { var rows: [CloudRow]; var drafts: [Draft] }

@MainActor final class CloudStore: ObservableObject {
    @Published var uid: String?
    @Published var verified = false
    @Published var rows: [CloudRow] = []
    @Published var drafts: [Draft] = []
    @Published var error: String?
    @Published var busy = false
    @Published var configured = false
    private var authHandle: AuthStateDidChangeListenerHandle?
    private var roots: ListenerRegistration?
    private var groupListeners: [String: [ListenerRegistration]] = [:]
    private var monitor = NWPathMonitor()
    private var retryTask: Task<Void, Never>?
    private var flushing = false
    private var generation = UUID()
    var db: Firestore { Firestore.firestore() }
    var auth: Auth { Auth.auth() }

    init() {
        guard let path = Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist"), let options = FirebaseOptions(contentsOfFile: path) else { return }
        AppCheck.setAppCheckProviderFactory(RupeeFlowAppCheckFactory())
        FirebaseApp.configure(options: options)
        let settings = db.settings
        settings.cacheSettings = MemoryCacheSettings()
        db.settings = settings
        #if DEBUG
        if let host = ProcessInfo.processInfo.environment["FIREBASE_EMULATOR_HOST"], !host.isEmpty {
            auth.useEmulator(withHost: host, port: 9099)
            db.useEmulator(withHost: host, port: 8080)
        }
        #endif
        configured = true
        authHandle = auth.addStateDidChangeListener { [weak self] _, user in
            Task { @MainActor in self?.switchAccount(user) }
        }
        monitor.pathUpdateHandler = { [weak self] path in
            if path.status == .satisfied { Task { @MainActor in await self?.flush() } }
        }
        monitor.start(queue: DispatchQueue(label: "RupeeFlow.connectivity"))
        retryTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 30_000_000_000)
                if Task.isCancelled { return }; await self?.flush()
            }
        }
    }
    func run(_ action: @escaping () async throws -> Void) {
        guard !busy else { return }; busy = true; error = nil
        Task { do { try await action() } catch { self.error = error.localizedDescription }; busy = false }
    }
    private func cacheURL(_ uid: String) throws -> URL {
        // Firebase-generated UID is encoded before use in a filesystem component.
        let component = Data(uid.utf8).base64EncodedString().replacingOccurrences(of: "/", with: "_")
        let root = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        var directory = root.appendingPathComponent("shared-groups", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var values = URLResourceValues(); values.isExcludedFromBackup = true; try directory.setResourceValues(values)
        return directory.appendingPathComponent(component + ".json")
    }
    private func persist() throws {
        guard let uid else { return }
        try JSONEncoder().encode(AccountCache(rows: rows, drafts: drafts)).write(to: cacheURL(uid), options: [.atomic, .completeFileProtection])
    }
    private func switchAccount(_ user: User?) {
        roots?.remove(); groupListeners.values.flatMap { $0 }.forEach { $0.remove() }; groupListeners = [:]
        generation = UUID(); rows = []; drafts = []; uid = user?.uid; verified = user?.isEmailVerified ?? false
        guard let uid, verified else { return }
        do {
            let url = try cacheURL(uid)
            if FileManager.default.fileExists(atPath: url.path) {
                let saved = try JSONDecoder().decode(AccountCache.self, from: Data(contentsOf: url))
                rows = saved.rows; drafts = saved.drafts.filter { $0.ownerUid == uid }
            }
        } catch { self.error = "Local cloud cache could not be read. Existing file was retained."; return }
        let session = generation
        roots = db.collection("memberships/\(uid)/groups").addSnapshotListener { [weak self] snapshot, error in
            Task { @MainActor in
                guard let self, self.generation == session, self.uid == uid else { return }
                if let error { self.error = error.localizedDescription; return }
                let active = Set(snapshot?.documents.filter { $0.get("active") as? Bool == true }.map(\.documentID) ?? [])
                if snapshot?.metadata.isFromCache == false { self.rows.removeAll { !active.contains($0.groupId) } }
                for gid in Set(self.groupListeners.keys).subtracting(active) {
                    self.groupListeners.removeValue(forKey: gid)?.forEach { $0.remove() }; self.rows.removeAll { $0.groupId == gid }
                }
                for gid in active.subtracting(self.groupListeners.keys) { self.watch(gid, uid: uid, session: session) }
                do { try self.persist() } catch { self.error = error.localizedDescription }
            }
        }
        Task { await flush() }
    }
    private func watch(_ gid: String, uid: String, session: UUID) {
        var listeners: [ListenerRegistration] = []
        listeners.append(db.document("groups/\(gid)").addSnapshotListener { [weak self] document, error in
            Task { @MainActor in
                guard let self, self.generation == session, self.uid == uid else { return }
                if let error {
                    self.error = error.localizedDescription
                    if (error as NSError).code == FirestoreErrorCode.permissionDenied.rawValue { self.rows.removeAll { $0.groupId == gid }; try? self.persist() }
                    return
                }
                if let document, let data = document.data() { self.receive(gid, kind: "group", id: gid, data: data) }
            }
        })
        for kind in ["members", "expenses", "settlements", "activity", "history"] {
            listeners.append(db.collection("groups/\(gid)/\(kind)").addSnapshotListener { [weak self] snapshot, error in
                Task { @MainActor in
                    guard let self, self.generation == session, self.uid == uid else { return }
                    if let error { self.error = error.localizedDescription; return }
                    for doc in snapshot?.documents ?? [] { self.receive(gid, kind: kind, id: doc.documentID, data: doc.data()) }
                }
            })
        }
        groupListeners[gid] = listeners
    }
    func receive(_ gid: String, kind: String, id: String, data: [String: Any]) {
        do {
            if kind == "group", data["deleted"] as? Bool == true { rows.removeAll { $0.groupId == gid }; try persist(); return }
            let row = CloudRow(groupId: gid, kind: kind, recordId: id, json: try json(data))
            rows.removeAll { $0.id == row.id }; rows.append(row); try persist()
        } catch { self.error = error.localizedDescription }
    }
    func json(_ fields: [String: Any]) throws -> Data {
        try JSONSerialization.data(withJSONObject: fields.mapValues { value in
            if let stamp = value as? Timestamp { return Int64(stamp.dateValue().timeIntervalSince1970 * 1000) as Any }; return value
        }, options: [.sortedKeys])
    }
    func requiredUID() throws -> String {
        guard let uid, auth.currentUser?.uid == uid, auth.currentUser?.isEmailVerified == true else { throw failure("Sign in and verify your email") }; return uid
    }
    func failure(_ text: String) -> NSError { NSError(domain: "RupeeFlow", code: 1, userInfo: [NSLocalizedDescriptionKey: text]) }
    func transaction(_ action: @escaping (Transaction, NSErrorPointer) -> Any?) async throws -> Any? {
        try await withCheckedThrowingContinuation { continuation in
            db.runTransaction(action) { result, error in
                if let error { continuation.resume(throwing: error) } else { continuation.resume(returning: result) }
            }
        }
    }
    func enqueue(gid: String, kind: String, id: String, fields: [String: Any], version: Int64) throws {
        let uid = try requiredUID()
        guard !drafts.contains(where: { $0.groupId == gid && $0.kind == kind && $0.recordId == id }) else { throw failure("Resolve or sync this record's current draft first") }
        let group = rows.first { $0.kind == "group" && $0.groupId == gid }?.fields
        guard group?["archived"] as? Bool == false, group?["deleted"] as? Bool == false else { throw failure("Group is unavailable or archived") }
        let members = try groupMembers(gid)
        guard let me = members.first(where: { $0.uid == uid && $0.active }) else { throw failure("Membership is inactive") }
        let leader = group?["leaderUid"] as? String == uid
        guard (version == 0 ? fields["creatorUid"] as? String == uid : leader || fields["creatorUid"] as? String == uid) else { throw failure("Only the creator or leader can edit this record") }
        if kind == "settlements", !leader, fields["payerId"] as? String != me.id { throw failure("Members may only record their own payments") }
        let projected = fields.merging(["id": id, "version": version]) { a, _ in a }
        if kind == "expenses" { _ = try SharedLedger.calculate(members: members, expenses: [JSONDecoder().decode(Expense.self, from: json(projected))], settlements: []) }
        else if kind == "settlements" { _ = try SharedLedger.calculate(members: members, expenses: [], settlements: [JSONDecoder().decode(Settlement.self, from: json(projected))]) }
        else { throw failure("Unsupported record") }
        drafts.append(Draft(ownerUid: uid, groupId: gid, kind: kind, recordId: id, json: try json(fields), baseVersion: version))
        do { try persist() } catch { drafts.removeLast(); throw error }
        Task { await flush() }
    }
    func groupMembers(_ gid: String) throws -> [Member] {
        try rows.filter { $0.groupId == gid && $0.kind == "members" }.map { row in
            try JSONDecoder().decode(Member.self, from: json(row.fields.merging(["id": row.recordId]) { a, _ in a }))
        }
    }
    func financialRows(_ gid: String, kind: String) -> [CloudRow] {
        var records = rows.filter { $0.groupId == gid && $0.kind == kind }
        for draft in drafts.filter({ $0.groupId == gid && $0.kind == kind }) {
            records.removeAll { $0.recordId == draft.recordId }
            var fields = (try? JSONSerialization.jsonObject(with: draft.json) as? [String: Any]) ?? [:]
            fields["version"] = draft.baseVersion
            if let data = try? json(fields) { records.append(CloudRow(groupId: gid, kind: kind, recordId: draft.recordId, json: data)) }
        }
        return records
    }
    func ledger(_ gid: String) throws -> Ledger {
        let expenses = try financialRows(gid, kind: "expenses").map { try JSONDecoder().decode(Expense.self, from: json($0.fields.merging(["id": $0.recordId]) { a, _ in a })) }
        let settlements = try financialRows(gid, kind: "settlements").map { try JSONDecoder().decode(Settlement.self, from: json($0.fields.merging(["id": $0.recordId]) { a, _ in a })) }
        return try SharedLedger.calculate(members: groupMembers(gid), expenses: expenses, settlements: settlements)
    }
    func flush() async {
        guard !flushing, let uid, verified else { return }; flushing = true; defer { flushing = false }
        let session = generation
        for original in drafts where original.ownerUid == uid && ["PENDING", "SYNCING"].contains(original.status) && original.nextAttempt <= Date() {
            guard generation == session, auth.currentUser?.uid == uid else { return }
            guard let index = drafts.firstIndex(where: { $0.id == original.id }) else { continue }
            drafts[index].status = "SYNCING"
            do {
                try persist()
                let remote = try await transaction { [db, auth] tx, errorPointer in
                    do {
                        guard auth.currentUser?.uid == uid else { throw NSError(domain: "Account changed", code: 1) }
                        let receipt = db.document("groups/\(original.groupId)/activity/\(original.id)")
                        if try tx.getDocument(receipt).exists { return nil }
                        let ref = db.document("groups/\(original.groupId)/\(original.kind)/\(original.recordId)")
                        let old = try tx.getDocument(ref)
                        if ((old.get("version") as? NSNumber)?.int64Value ?? 0) != original.baseVersion { return old.data() ?? [:] }
                        var data = try JSONSerialization.jsonObject(with: original.json) as! [String: Any]
                        data["version"] = original.baseVersion + 1; data["operationId"] = original.id; data["updatedAt"] = FieldValue.serverTimestamp()
                        tx.setData(data, forDocument: ref)
                        tx.setData(["schemaVersion": 1, "actorUid": uid, "kind": original.kind, "recordId": original.recordId, "version": original.baseVersion + 1, "createdAt": FieldValue.serverTimestamp()], forDocument: receipt)
                        return nil
                    } catch { errorPointer?.pointee = error as NSError; return nil }
                }
                guard generation == session, let current = drafts.firstIndex(where: { $0.id == original.id }) else { return }
                if let remote = remote as? [String: Any] {
                    drafts[current].status = "CONFLICT"; drafts[current].remoteJson = try json(remote); drafts[current].remoteVersion = (remote["version"] as? NSNumber)?.int64Value ?? 0
                } else { drafts.remove(at: current) }
                try persist()
            } catch {
                guard generation == session, let current = drafts.firstIndex(where: { $0.id == original.id }) else { return }
                let code = (error as NSError).code
                let transient = [FirestoreErrorCode.unavailable.rawValue, FirestoreErrorCode.resourceExhausted.rawValue, FirestoreErrorCode.aborted.rawValue, FirestoreErrorCode.deadlineExceeded.rawValue].contains(code)
                drafts[current].status = transient ? "PENDING" : "FAILED"; drafts[current].attempts += 1
                drafts[current].nextAttempt = Date().addingTimeInterval(min(21600, 30 * pow(2, Double(min(10, original.attempts)))))
                drafts[current].error = error.localizedDescription
                do { try persist() } catch { self.error = error.localizedDescription; return }
            }
        }
    }
    func resolve(_ draft: Draft, keepLocal: Bool) throws {
        guard draft.ownerUid == uid, let index = drafts.firstIndex(where: { $0.id == draft.id }) else { return }
        let old = drafts
        if keepLocal { drafts[index].id = UUID().uuidString; drafts[index].baseVersion = draft.remoteVersion ?? draft.baseVersion; drafts[index].status = "PENDING"; drafts[index].nextAttempt = .distantPast; drafts[index].remoteJson = nil; drafts[index].error = nil }
        else { drafts.remove(at: index) }
        do { try persist() } catch { drafts = old; throw error }; Task { await flush() }
    }
    func signOut() throws { try persist(); try auth.signOut(); switchAccount(nil) }
    func refresh() async throws { try await auth.currentUser?.reload(); _ = try await auth.currentUser?.getIDTokenResult(forcingRefresh: true); switchAccount(auth.currentUser) }
    func google(link: Bool = false) async throws {
        guard let clientID = FirebaseApp.app()?.options.clientID,
              let window = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first?.windows.first,
              let presenter = window.rootViewController else { throw failure("Google sign-in is not configured") }
        GIDSignIn.sharedInstance.configuration = GIDConfiguration(clientID: clientID)
        let result = try await GIDSignIn.sharedInstance.signIn(withPresenting: presenter)
        guard let token = result.user.idToken?.tokenString else { throw failure("Google ID token missing") }
        let credential = GoogleAuthProvider.credential(withIDToken: token, accessToken: result.user.accessToken.tokenString)
        if link { _ = try await auth.currentUser?.link(with: credential) } else { _ = try await auth.signIn(with: credential) }
    }
    func deleteAccount(appleAuthorizationCode: String? = nil) async throws {
        let uid = try requiredUID()
        guard try await db.collection("memberships/\(uid)/groups").whereField("active", isEqualTo: true).getDocuments(source: .server).isEmpty else { throw failure("Leave all groups first; transfer leadership before leaving") }
        if auth.currentUser?.providerData.contains(where: { $0.providerID == "apple.com" }) == true {
            guard let appleAuthorizationCode else { throw failure("Reauthenticate with Apple to revoke access before deletion") }
            try await auth.revokeToken(withAuthorizationCode: appleAuthorizationCode)
        }
        try await db.document("users/\(uid)").delete(); try await auth.currentUser?.delete(); switchAccount(nil)
    }
}

final class RupeeFlowAppCheckFactory: NSObject, AppCheckProviderFactory {
    func createProvider(with app: FirebaseApp) -> AppCheckProvider? { AppAttestProvider(app: app) }
}
