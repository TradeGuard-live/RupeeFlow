import XCTest
@testable import RupeeFlowCore
final class SharedLedgerTests: XCTestCase {
    struct Fixture: Decodable { let name: String; let members: [Member]; let expenses: [Expense]; let settlements: [Settlement]; let balances: [String: Int64]; let debts: [Debt] }
    func testCrossPlatformFixtures() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let fixtures = try JSONDecoder().decode([Fixture].self, from: Data(contentsOf: root.appendingPathComponent("shared/fixtures/ledger-v1.json")))
        for f in fixtures {
            let result = try SharedLedger.calculate(members: f.members, expenses: f.expenses, settlements: f.settlements)
            XCTAssertEqual(result.balances, f.balances, f.name); XCTAssertEqual(result.debts, f.debts, f.name)
        }
        XCTAssertEqual(SharedLedger.equalSplit(101, count: 2), [51, 50])
    }
}
