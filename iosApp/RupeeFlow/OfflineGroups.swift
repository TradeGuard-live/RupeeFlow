import SwiftUI
import Foundation
import RupeeFlowCore
import FirebaseFirestore

/** Independent local ledger. It never calls Firebase or exposes an upload method. */
@MainActor final class OfflineGroups: ObservableObject {
    @Published var rows: [CloudRow] = []
    @Published var error: String?
    private let url: URL
    init() {
        url = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("offline-groups.json")
        do { if FileManager.default.fileExists(atPath: url.path) { rows = try JSONDecoder().decode([CloudRow].self, from: Data(contentsOf: url)) } }
        catch { self.error = "Unable to read offline data. The original file has been retained." }
    }
    func save(_ row: CloudRow) throws {
        // Fail closed if existing data could not be loaded; do not overwrite a damaged file.
        guard error == nil else { throw NSError(domain: "Restore offline data before editing", code: 1) }
        if row.kind != "group", rows.first(where: { $0.groupId == row.groupId && $0.kind == "group" })?.fields["syncMode"] as? String == "SHARED" {
            throw NSError(domain: "This snapshot is shared. Edit it from Shared groups.", code: 1)
        }
        var updated = rows.filter { $0.id != row.id }; updated.append(row)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(updated).write(to: url, options: [.atomic, .completeFileProtection]); rows = updated
    }
    func row(_ gid: String, kind: String, id: String, fields: [String: Any]) throws -> CloudRow {
        CloudRow(groupId: gid, kind: kind, recordId: id, json: try JSONSerialization.data(withJSONObject: fields))
    }
    func create(_ name: String) throws {
        let gid = UUID().uuidString, me = UUID().uuidString
        // Group metadata includes its permanent local member, so creation is one atomic file replacement.
        try save(row(gid, kind: "group", id: gid, fields: ["name": name, "syncMode": "OFFLINE", "self": me, "memberNames": [me: "You"]]))
    }
    func members(_ gid: String) throws -> [Member] {
        let names = rows.first { $0.groupId == gid && $0.kind == "group" }?.fields["memberNames"] as? [String: String] ?? [:]
        return try names.keys.sorted().map { id in
            try JSONDecoder().decode(Member.self, from: JSONSerialization.data(withJSONObject: ["id": id, "name": names[id]!, "uid": NSNull(), "active": true]))
        }
    }
    func ledger(_ gid: String) throws -> Ledger {
        let records = rows.filter { $0.groupId == gid }
        return try SharedLedger.calculate(members: members(gid), expenses: records.filter { $0.kind == "expenses" }.map { try JSONDecoder().decode(Expense.self, from: $0.json) }, settlements: records.filter { $0.kind == "settlements" }.map { try JSONDecoder().decode(Settlement.self, from: $0.json) })
    }
}
struct OfflineGroupsView: View {
    @EnvironmentObject var cloud: CloudStore
    @StateObject private var local = OfflineGroups()
    @State private var name = ""
    @State private var message: String?
    var body: some View {
        NavigationStack {
            Form {
                Section("On this device") {
                    Text("Offline groups need no account or internet. They stay on this device.")
                    ForEach(local.rows.filter { $0.kind == "group" && $0.fields["syncMode"] as? String == "OFFLINE" }) { row in NavigationLink(row.fields["name"] as? String ?? "Group") { OfflineGroupDetail(gid: row.groupId, local: local) } }
                    TextField("Group name", text: $name)
                    Button("Create offline group") { do { try local.create(name); name = "" } catch { message = error.localizedDescription } }.disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
                if let error = local.error ?? message { Text(error).foregroundStyle(.red) }
            }.navigationTitle("Offline groups")
        }
    }
}
struct OfflineGroupDetail: View {
    let gid: String
    @ObservedObject var local: OfflineGroups
    @EnvironmentObject var cloud: CloudStore
    @State private var sharing = false
    @State private var confirmShare = false
    @State private var guest = ""
    @State private var title = ""
    @State private var amount = ""
    @State private var payer = ""
    @State private var receiver = ""
    @State private var settlement = false
    @State private var message: String?
    var members: [Member] { (try? local.members(gid)) ?? [] }
    var group: CloudRow? { local.rows.first { $0.groupId == gid && $0.kind == "group" } }
    var body: some View {
        Form {
            Section("Cloud sharing") {
                Button("Enable cloud sharing") { confirmShare = true }.disabled(sharing)
                if sharing { ProgressView() }
            }
            if let ledger = try? local.ledger(gid) {
                Section("Balances in paise") { ForEach(members) { Text("\($0.name): \(ledger.balances[$0.id] ?? 0)") } }
            }
            Section("Members") {
                TextField("Member name", text: $guest)
                Button("Add member") { do {
                    guard let group else { return }; var fields = group.fields; var names = fields["memberNames"] as? [String: String] ?? [:]
                    guard names.count < 10 else { throw NSError(domain: "Offline equal-split groups currently support 10 members", code: 1) }
                    names[UUID().uuidString] = guest; fields["memberNames"] = names
                    try local.save(local.row(gid, kind: "group", id: gid, fields: fields)); guest = ""
                } catch { message = error.localizedDescription } }.disabled(guest.isEmpty)
            }
            Section("Add record") {
                Toggle("Settlement", isOn: $settlement)
                if !settlement { TextField("Expense title", text: $title); Text("Split equally among all members, preserving every paise.") }
                TextField("Amount in paise", text: $amount).keyboardType(.numberPad)
                Picker("Payer", selection: $payer) { ForEach(members) { Text($0.name).tag($0.id) } }
                if settlement { Picker("Receiver", selection: $receiver) { ForEach(members) { Text($0.name).tag($0.id) } } }
                Button("Save locally") { save() }
            }
            Section("History") {
                ForEach(local.rows.filter { $0.groupId == gid && ["expenses", "settlements"].contains($0.kind) }) { row in
                    Text("\(row.fields["title"] as? String ?? "Settlement"): \((row.fields["amountPaise"] as? NSNumber)?.stringValue ?? "0") paise\(row.fields["deleted"] as? Bool == true ? " • Deleted" : "")")
                    Button(row.fields["deleted"] as? Bool == true ? "Restore" : "Delete") { do { var data = row.fields; data["deleted"] = data["deleted"] as? Bool != true; try local.save(local.row(gid, kind: row.kind, id: row.recordId, fields: data)) } catch { message = error.localizedDescription } }
                }
            }
            if let message { Text(message).foregroundStyle(.red) }
        }.navigationTitle(group?.fields["name"] as? String ?? "Group")
            .disabled(sharing || group?.fields["syncMode"] as? String == "SHARED")
            .alert("Share this group's data?", isPresented: $confirmShare) {
                Button("Share") {
                    sharing = true
                    Task { do { try await cloud.shareOffline(gid, local: local); message = "Shared copy verified. Continue editing in Shared groups." } catch { message = error.localizedDescription }; sharing = false }
                }
                Button("Cancel", role: .cancel) {}
            } message: { Text("Sign in from the Shared tab first. Only this group's members, expenses and settlements will be uploaded. The original remains a read-only local snapshot after verification.") }
            .onAppear { payer = group?.fields["self"] as? String ?? ""; receiver = members.first { $0.id != payer }?.id ?? "" }
    }
    func save() {
        do {
            guard let total = Int64(amount), total > 0 else { throw NSError(domain: "Enter positive whole paise", code: 1) }
            let id = UUID().uuidString
            var fields: [String: Any] = ["id": id, "creatorUid": "offline", "payerId": payer, "amountPaise": total, "occurredAt": Int64(Date().timeIntervalSince1970 * 1000), "version": 0, "deleted": false]
            if settlement { fields.merge(["receiverId": receiver, "reversed": false, "affectsLedger": true]) { _, b in b } }
            else { fields.merge(["title": title, "participantIds": members.map(\.id), "sharesPaise": SharedLedger.equalSplit(total, count: members.count), "kind": "EXPENSE", "state": "ACTIVE"]) { _, b in b } }
            let row = try local.row(gid, kind: settlement ? "settlements" : "expenses", id: id, fields: fields)
            if settlement { _ = try SharedLedger.calculate(members: members, expenses: [], settlements: [JSONDecoder().decode(Settlement.self, from: row.json)]) }
            else { _ = try SharedLedger.calculate(members: members, expenses: [JSONDecoder().decode(Expense.self, from: row.json)], settlements: []) }
            try local.save(row); amount = ""; title = ""
        } catch { message = error.localizedDescription }
    }
}


extension CloudStore {
    func shareOffline(_ gid: String, local: OfflineGroups) async throws {
        guard configured else { throw failure("Configure Firebase and sign in from Shared groups first") }
        let owner = try requiredUID()
        let snapshot = local.rows.filter { $0.groupId == gid }.sorted { $0.id < $1.id }
        let encoder = JSONEncoder(); encoder.outputFormatting = [.sortedKeys]
        let signature = try encoder.encode(snapshot)
        guard let group = snapshot.first(where: { $0.kind == "group" }), let name = group.fields["name"] as? String,
              let me = group.fields["self"] as? String else { throw failure("Offline group missing") }
        let members = try local.members(gid), expected = try local.ledger(gid)
        _ = try await createGroup(name: name, gid: gid, member: me)
        for m in members where m.id != me { try await addGuest(gid, name: m.name, member: m.id) }
        let groupDoc = try await db.document("groups/\(gid)").getDocument(source: .server)
        guard try requiredUID() == owner else { throw failure("Account changed") }
        receive(gid, kind: "group", id: gid, data: groupDoc.data()!)
        for member in try await db.collection("groups/\(gid)/members").getDocuments(source: .server).documents { receive(gid, kind: "members", id: member.documentID, data: member.data()) }
        for row in snapshot where ["expenses", "settlements"].contains(row.kind) {
            var fields = row.fields; fields.removeValue(forKey: "id"); fields.removeValue(forKey: "version"); fields["schemaVersion"] = 1; fields["creatorUid"] = owner
            let remote = try await db.document("groups/\(gid)/\(row.kind)/\(row.recordId)").getDocument(source: .server)
            if !remote.exists && !drafts.contains(where: { $0.groupId == gid && $0.recordId == row.recordId }) { try enqueue(gid: gid, kind: row.kind, id: row.recordId, fields: fields, version: 0) }
        }
        await flush()
        for kind in ["expenses", "settlements"] {
            let records = try await db.collection("groups/\(gid)/\(kind)").getDocuments(source: .server)
            guard records.count == snapshot.filter({ $0.kind == kind }).count else { throw failure("Migration pending; retry when online") }
            for remote in records.documents {
                guard let source = snapshot.first(where: { $0.kind == kind && $0.recordId == remote.documentID }) else { throw failure("Unexpected cloud record") }
                var original = source.fields; original.removeValue(forKey: "id"); original.removeValue(forKey: "version"); original["schemaVersion"] = 1; original["creatorUid"] = owner
                let subset = remote.data().filter { original.keys.contains($0.key) }
                guard try json(original) == json(subset) else { throw failure("Migration record differs; original data is safe") }
                receive(gid, kind: kind, id: remote.documentID, data: remote.data())
            }
        }
        guard try requiredUID() == owner, try ledger(gid).balances == expected.balances else { throw failure("Cloud balance verification failed") }
        guard try encoder.encode(local.rows.filter { $0.groupId == gid }.sorted { $0.id < $1.id }) == signature else { throw failure("Offline source changed during migration; reconcile before retrying") }
        var fields = group.fields; fields["syncMode"] = "SHARED"
        try local.save(local.row(gid, kind: "group", id: gid, fields: fields))
    }
}
