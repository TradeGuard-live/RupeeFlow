import Foundation

public struct Member: Codable, Equatable, Identifiable {
    public let id: String
    public let name: String
    public var uid: String?
    public var active: Bool
}
public struct Expense: Codable, Identifiable {
    public let id: String
    public let creatorUid: String
    public let payerId: String
    public let title: String
    public let amountPaise: Int64
    public let participantIds: [String]
    public let sharesPaise: [Int64]
    public let kind: String
    public let state: String
    public let occurredAt: Int64
    public let version: Int64
    public let deleted: Bool
}
public struct Settlement: Codable, Identifiable {
    public let id: String
    public let creatorUid: String
    public let payerId: String
    public let receiverId: String
    public let amountPaise: Int64
    public let reversed: Bool
    public let affectsLedger: Bool
    public let occurredAt: Int64
    public let version: Int64
    public let deleted: Bool
}
public struct Debt: Codable, Equatable {
    public let from: String
    public let to: String
    public let amountPaise: Int64
}
public struct Ledger: Equatable {
    public let balances: [String: Int64]
    public let debts: [Debt]
}
public enum LedgerError: Error { case invalidRecord, overflow }
public enum SharedLedger {
    public static let maximum: Int64 = 9_000_000_000_000
    private static func validID(_ value: String) -> Bool { value.range(of: "^[A-Za-z0-9_-]{1,128}$", options: .regularExpression) != nil }
    private static func add(_ a: Int64, _ b: Int64) throws -> Int64 {
        let (value, overflow) = a.addingReportingOverflow(b)
        guard !overflow else { throw LedgerError.overflow }; return value
    }
    public static func equalSplit(_ total: Int64, count: Int) -> [Int64] {
        guard count > 0, total > 0 else { return [] }
        return (0..<count).map { total / Int64(count) + ($0 < Int(total % Int64(count)) ? 1 : 0) }
    }
    public static func calculate(members: [Member], expenses: [Expense], settlements: [Settlement]) throws -> Ledger {
        let ids = Set(members.map(\.id))
        guard (1...50).contains(members.count), ids.count == members.count, ids.allSatisfy(validID) else { throw LedgerError.invalidRecord }
        var balances = Dictionary(uniqueKeysWithValues: ids.map { ($0, Int64(0)) })
        var gross: Int64 = 0
        for e in expenses {
            guard validID(e.id), e.amountPaise > 0, e.amountPaise <= maximum, !e.creatorUid.isEmpty, !e.title.isEmpty, e.title.count <= 200,
                  ids.contains(e.payerId), (1...10).contains(e.participantIds.count), Set(e.participantIds).count == e.participantIds.count,
                  ids.isSuperset(of: e.participantIds), e.sharesPaise.count == e.participantIds.count,
                  e.sharesPaise.allSatisfy({ $0 >= 0 && $0 <= maximum }),
                  try e.sharesPaise.reduce(0, add) == e.amountPaise,
                  ["EXPENSE", "REFUND"].contains(e.kind), ["ACTIVE", "IGNORED", "PENDING", "FAILED", "CANCELLED"].contains(e.state),
                  e.version >= 0, e.occurredAt >= 0 else { throw LedgerError.invalidRecord }
            gross = try add(gross, e.amountPaise)
            if e.deleted || e.state != "ACTIVE" { continue }
            let sign: Int64 = e.kind == "REFUND" ? -1 : 1
            balances[e.payerId] = try add(balances[e.payerId]!, e.amountPaise * sign)
            for (id, amount) in zip(e.participantIds, e.sharesPaise) { balances[id] = try add(balances[id]!, -amount * sign) }
        }
        for s in settlements {
            guard validID(s.id), s.amountPaise > 0, s.amountPaise <= maximum, !s.creatorUid.isEmpty, ids.contains(s.payerId), ids.contains(s.receiverId),
                  s.payerId != s.receiverId, s.version >= 0, s.occurredAt >= 0 else { throw LedgerError.invalidRecord }
            gross = try add(gross, s.amountPaise)
            if s.deleted || s.reversed || !s.affectsLedger { continue }
            balances[s.payerId] = try add(balances[s.payerId]!, s.amountPaise)
            balances[s.receiverId] = try add(balances[s.receiverId]!, -s.amountPaise)
        }
        var remaining = balances
        var debts: [Debt] = []
        while true {
            let debtors = remaining.filter { $0.value < 0 }.sorted { $0.value == $1.value ? $0.key < $1.key : $0.value < $1.value }
            let creditors = remaining.filter { $0.value > 0 }.sorted { $0.value == $1.value ? $0.key < $1.key : $0.value > $1.value }
            guard let debtor = debtors.first, let creditor = creditors.first else { break }
            let amount = min(-debtor.value, creditor.value)
            debts.append(Debt(from: debtor.key, to: creditor.key, amountPaise: amount))
            remaining[debtor.key]! += amount; remaining[creditor.key]! -= amount
        }
        // Match Kotlin's stable descending amount ordering, including tie order.
        debts = debts.enumerated().sorted { $0.element.amountPaise == $1.element.amountPaise ? $0.offset < $1.offset : $0.element.amountPaise > $1.element.amountPaise }.map(\.element)
        return Ledger(balances: balances, debts: debts)
    }
}
