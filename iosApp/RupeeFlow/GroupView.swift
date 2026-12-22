import SwiftUI
import RupeeFlowCore
import CoreImage.CIFilterBuiltins

struct GroupView: View {
    @EnvironmentObject var store: CloudStore
    let gid: String
    @State private var guest = ""
    @State private var rename = ""
    @State private var editor: CloudRow?
    @State private var creatingExpense = false
    @State private var creatingSettlement = false
    @State private var invitation: String?
    @State private var deleting = false
    var group: [String: Any] { store.rows.first { $0.kind == "group" && $0.groupId == gid }?.fields ?? [:] }
    var isLeader: Bool { group["leaderUid"] as? String == store.uid && store.uid != nil }
    var archived: Bool { group["archived"] as? Bool ?? true }
    var members: [Member] { (try? store.groupMembers(gid)) ?? [] }
    func name(_ id: String) -> String { members.first { $0.id == id }?.name ?? "Former member" }
    func money(_ paise: Int64) -> String { NSDecimalNumber(value: paise).dividing(by: 100).stringValue }
    var body: some View {
        Form {
            Section("Balances") {
                Text(isLeader ? "Leader" : "Member")
                if archived { Text("Archived — financial editing is disabled") }
                if let ledger = try? store.ledger(gid) {
                    ForEach(members) { m in Text("\(m.name): ₹\(money(ledger.balances[m.id] ?? 0)) • \(m.uid == nil ? "Guest" : "Connected")\(m.active ? "" : " • Removed")") }
                    ForEach(Array(ledger.debts.enumerated()), id: \.offset) { _, d in Text("\(name(d.from)) → \(name(d.to)): ₹\(money(d.amountPaise))") }
                }
                Text(store.drafts.contains { $0.groupId == gid } ? "Balances include pending local drafts" : "Synced")
                Button("Sync now") { Task { await store.flush() } }
            }
            Section("Expenses") {
                if !archived { Button("Add expense") { creatingExpense = true } }
                ForEach(store.financialRows(gid, kind: "expenses").filter { $0.fields["deleted"] as? Bool != true }) { row in
                    VStack(alignment: .leading) {
                        Text("\(row.fields["title"] as? String ?? "Expense") • ₹\(money((row.fields["amountPaise"] as? NSNumber)?.int64Value ?? 0))")
                        status(row)
                        if canEdit(row) {
                            Button("Edit") { editor = row }
                            Button("Delete", role: .destructive) { store.run { try mutate(row, changes: ["deleted": true]) } }
                        }
                    }
                }
            }
            Section("Settlements") {
                if !archived { Button("Record settlement") { creatingSettlement = true } }
                Text("Manual payment records are not bank verification.")
                ForEach(store.financialRows(gid, kind: "settlements").filter { $0.fields["deleted"] as? Bool != true }) { row in
                    Text("\(name(row.fields["payerId"] as? String ?? "")) → \(name(row.fields["receiverId"] as? String ?? "")): ₹\(money((row.fields["amountPaise"] as? NSNumber)?.int64Value ?? 0))")
                    status(row)
                    if canEdit(row) { Button(row.fields["reversed"] as? Bool == true ? "Restore" : "Reverse") { store.run { try mutate(row, changes: ["reversed": row.fields["reversed"] as? Bool != true]) } } }
                }
            }
            Section("Pending changes") {
                ForEach(store.drafts.filter { $0.groupId == gid }) { draft in
                    Text("\(draft.kind): \(draft.status)")
                    if let error = draft.error { Text(error).foregroundStyle(.red) }
                    if draft.status == "CONFLICT" {
                        Text("Your draft: \(String(data: draft.json, encoding: .utf8) ?? "")")
                        Text("Cloud version: \(String(data: draft.remoteJson ?? Data(), encoding: .utf8) ?? "")")
                        Button("Use cloud version") { store.run { try store.resolve(draft, keepLocal: false) } }
                        Button("Submit my draft again") { store.run { try store.resolve(draft, keepLocal: true) } }
                    } else if draft.status == "FAILED" { Button("Retry") { store.run { try store.resolve(draft, keepLocal: true) } } }
                }
            }
            if isLeader {
                Section("Members") {
                    TextField("Guest name", text: $guest)
                    Button("Add guest") { store.run { try await store.addGuest(gid, name: guest); guest = "" } }.disabled(guest.isEmpty)
                    ForEach(members.filter { $0.active && $0.uid != store.uid }) { m in
                        Text(m.name)
                        if let uid = m.uid { Button("Transfer leadership to \(m.name)") { store.run { try await store.updateGroup(gid, changes: ["leaderUid": uid]) } } }
                        else { Button("Invite \(m.name)") { store.run { invitation = try await store.invite(gid, memberId: m.id) } } }
                        Button("Remove \(m.name)", role: .destructive) { store.run { try await store.removeMember(gid, memberId: m.id) } }
                    }
                }
                Section("Group settings") {
                    TextField("Group name", text: $rename)
                    Button("Rename") { store.run { try await store.updateGroup(gid, changes: ["name": rename]) } }.disabled(rename.isEmpty)
                    Button(archived ? "Unarchive" : "Archive") { store.run { try await store.updateGroup(gid, changes: ["archived": !archived]) } }
                    Button("Delete group", role: .destructive) { deleting = true }
                }
            } else { Button("Leave group") { store.run { try await store.leave(gid) } } }
            Section("Activity") {
                ForEach(store.rows.filter { $0.groupId == gid && $0.kind == "activity" }.suffix(20)) { row in Text("\(row.fields["kind"] as? String ?? "") • revision \((row.fields["version"] as? NSNumber)?.int64Value ?? 0)") }
            }
            if let error = store.error { Text(error).foregroundStyle(.red) }
        }
        .navigationTitle(group["name"] as? String ?? "Group")
        .sheet(isPresented: $creatingExpense) { FinancialEditor(gid: gid, kind: "expenses", old: nil).environmentObject(store) }
        .sheet(isPresented: $creatingSettlement) { FinancialEditor(gid: gid, kind: "settlements", old: nil).environmentObject(store) }
        .sheet(item: $editor) { row in FinancialEditor(gid: gid, kind: row.kind, old: row).environmentObject(store) }
        .sheet(isPresented: Binding(get: { invitation != nil }, set: { if !$0 { invitation = nil } })) {
            if let invitation, let host = Bundle.main.object(forInfoDictionaryKey: "SharedLinkHost") as? String, !host.isEmpty,
               let url = URL(string: "https://\(host)/join/\(invitation)") {
                VStack(spacing: 20) { Text("Invitation expires in 24 hours"); QRView(text: url.absoluteString); ShareLink(item: url); Text("Review and approve the correct account from the invitation section."); Text(invitation).font(.caption).textSelection(.enabled) }.padding()
            } else { Text("Configure SHARED_LINK_HOST before sharing links.") }
        }
        .alert("Delete group for everyone?", isPresented: $deleting) {
            Button("Delete", role: .destructive) { store.run { try await store.updateGroup(gid, changes: ["deleted": true]); try await store.leave(gid) } }; Button("Cancel", role: .cancel) {}
        } message: { Text("The group will be hidden. Financial records remain as tombstoned history.") }
    }
    @ViewBuilder func status(_ row: CloudRow) -> some View { Text(store.drafts.first { $0.groupId == gid && $0.recordId == row.recordId }?.status ?? "SYNCED").font(.caption) }
    func canEdit(_ row: CloudRow) -> Bool { !archived && (isLeader || row.fields["creatorUid"] as? String == store.uid) && !store.drafts.contains { $0.groupId == gid && $0.recordId == row.recordId } }
    func mutate(_ row: CloudRow, changes: [String: Any]) throws {
        var fields = row.fields; let version = (fields.removeValue(forKey: "version") as? NSNumber)?.int64Value ?? 0
        fields.removeValue(forKey: "updatedAt"); fields.removeValue(forKey: "operationId"); fields.merge(changes) { _, new in new }
        try store.enqueue(gid: gid, kind: row.kind, id: row.recordId, fields: fields, version: version)
    }
}

struct FinancialEditor: View {
    @EnvironmentObject var store: CloudStore
    @Environment(\.dismiss) var dismiss
    let gid: String
    let kind: String
    let old: CloudRow?
    @State private var title = ""
    @State private var amount = ""
    @State private var payer = ""
    @State private var receiver = ""
    @State private var participants: Set<String> = []
    @State private var exact = ""
    @State private var message: String?
    var members: [Member] { (try? store.groupMembers(gid)) ?? [] }
    var me: Member? { members.first { $0.uid == store.uid } }
    var leader: Bool { store.rows.first { $0.kind == "group" && $0.groupId == gid }?.fields["leaderUid"] as? String == store.uid }
    var ordered: [String] { participants.sorted() }
    var body: some View {
        NavigationStack {
            Form {
                if kind == "expenses" { TextField("Title", text: $title) }
                TextField("Amount in paise (₹1 = 100)", text: $amount).keyboardType(.numberPad)
                Picker("Payer", selection: $payer) { ForEach(members.filter { kind == "expenses" || leader || $0.id == me?.id }) { Text($0.name).tag($0.id) } }
                if kind == "expenses" {
                    ForEach(members) { m in Toggle(m.name, isOn: Binding(get: { participants.contains(m.id) }, set: { if $0 { if participants.count < 10 { participants.insert(m.id) } } else { participants.remove(m.id) } })) }
                    Text("Split order: " + ordered.map { id in members.first { $0.id == id }?.name ?? id }.joined(separator: ", "))
                    TextField("Exact paise shares, comma-separated; blank = equal", text: $exact)
                } else {
                    Picker("Receiver", selection: $receiver) { ForEach(members) { Text($0.name).tag($0.id) } }
                    Text("Record a payment you have confirmed independently. This does not initiate or verify UPI payment.")
                }
                if let message { Text(message).foregroundStyle(.red) }
            }
            .navigationTitle(kind == "expenses" ? "Expense" : "Settlement")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }; ToolbarItem(placement: .confirmationAction) { Button("Save draft", action: save) } }
            .onAppear {
                payer = old?.fields["payerId"] as? String ?? me?.id ?? ""
                receiver = members.first { $0.id != payer }?.id ?? ""
                title = old?.fields["title"] as? String ?? ""
                amount = (old?.fields["amountPaise"] as? NSNumber)?.stringValue ?? ""
                participants = Set(old?.fields["participantIds"] as? [String] ?? members.filter(\.active).prefix(10).map(\.id))
                if let ids = old?.fields["participantIds"] as? [String], let shares = old?.fields["sharesPaise"] as? [NSNumber] {
                    let lookup = Dictionary(uniqueKeysWithValues: zip(ids, shares)); exact = ordered.map { lookup[$0]?.stringValue ?? "0" }.joined(separator: ",")
                }
            }
        }
    }
    func save() {
        do {
            guard let total = Int64(amount) else { throw store.failure("Enter whole paise") }
            let uid = try store.requiredUID()
            var data: [String: Any] = ["schemaVersion": 1, "creatorUid": old?.fields["creatorUid"] as? String ?? uid, "payerId": payer, "amountPaise": total,
                "occurredAt": old?.fields["occurredAt"] ?? Int64(Date().timeIntervalSince1970 * 1000), "deleted": false]
            if kind == "expenses" {
                let shares: [Int64]
                if exact.isEmpty { shares = SharedLedger.equalSplit(total, count: ordered.count) }
                else { shares = try exact.split(separator: ",", omittingEmptySubsequences: false).map { guard let value = Int64($0.trimmingCharacters(in: .whitespaces)) else { throw store.failure("Invalid exact share") }; return value } }
                data.merge(["title": title, "participantIds": ordered, "sharesPaise": shares, "kind": old?.fields["kind"] ?? "EXPENSE", "state": old?.fields["state"] ?? "ACTIVE"]) { _, b in b }
            } else { data.merge(["receiverId": receiver, "reversed": false, "affectsLedger": true]) { _, b in b } }
            try store.enqueue(gid: gid, kind: kind, id: old?.recordId ?? UUID().uuidString, fields: data, version: (old?.fields["version"] as? NSNumber)?.int64Value ?? 0)
            dismiss()
        } catch { message = error.localizedDescription }
    }
}
struct QRView: View {
    let text: String
    var image: UIImage? {
        let filter = CIFilter.qrCodeGenerator(); filter.message = Data(text.utf8)
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 8, y: 8)), let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }; return UIImage(cgImage: cg)
    }
    var body: some View { if let image { Image(uiImage: image).interpolation(.none).resizable().scaledToFit().frame(width: 240, height: 240).accessibilityLabel("Invitation QR code") } }
}
