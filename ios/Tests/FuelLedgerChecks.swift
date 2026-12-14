import Foundation

@main
enum FuelLedgerChecks {
    static func main() throws {
        func d(_ text: String) -> Decimal { Decimal(string: text, locale: Locale(identifier: "en_US_POSIX"))! }
        let date = Date(timeIntervalSince1970: 1_700_000_000)
        func fill(_ day: Int, _ odometer: Decimal, _ liters: String, _ amount: String,
                  full: Bool) -> FuelLedgerEntry {
            FuelLedgerEntry(date: date.addingTimeInterval(TimeInterval(day * 86400)),
                            odometerKm: odometer, liters: d(liters),
                            amountYuan: d(amount), isFullTank: full)
        }

        let first = fill(0, 1000, "42.18", "368.96", full: true)
        let mid = fill(1, 1150, "10.25", "80.12", full: false)
        let last = fill(2, 1450, "28.75", "200.20", full: true)
        let later = fill(3, 1600, "12.50", "93.00", full: false)
        let summary = FuelLedgerSummary(entries: [later, last, mid, first])
        precondition(summary.count == 4)
        precondition(summary.totalLiters == d("93.68"))
        precondition(summary.totalAmountYuan == d("742.28"))
        let interval = summary.lastInterval!
        precondition(interval.start == first.date && interval.end == last.date)
        precondition(interval.distanceKm == 450)
        precondition(interval.liters == 39)
        precondition(interval.amountYuan == d("280.32"))
        precondition(abs(NSDecimalNumber(decimal: interval.litersPer100Km).doubleValue - 8.6666667) < 0.00001)
        precondition(abs(NSDecimalNumber(decimal: interval.yuanPerKm).doubleValue - 0.6229333) < 0.00001)

        precondition(FuelLedgerSummary(entries: [first, mid]).lastInterval == nil)
        precondition(FuelLedgerSummary(entries: [mid, last]).lastInterval == nil)
        precondition(FuelLedgerSummary(entries: [first, fill(1, 1020, "12", "90", full: true)]).lastInterval == nil)
        precondition(FuelLedgerSummary(entries: [first, fill(1, 1000, "12", "90", full: true)]).lastInterval == nil)
        precondition(FuelLedgerSummary(entries: [first, fill(1, 1100, "4", "31", full: false),
                                                fill(2, 1050, "12", "90", full: true)]).lastInterval == nil)
        precondition(FuelLedgerSummary(entries: [first, mid, last, fill(4, 1460, "4", "31", full: true)]).lastInterval == interval)
        precondition(FuelLedgerInput.decimal(" 25.125 ", fractionDigits: 3) == d("25.125"))
        precondition(FuelLedgerInput.decimal(".5", fractionDigits: 2) == d("0.5"))
        precondition(FuelLedgerInput.decimal("25.125", fractionDigits: 2) == nil)
        precondition(FuelLedgerInput.decimal("10 元", fractionDigits: 2) == nil)
        precondition(FuelLedgerInput.decimal("-1", fractionDigits: 2) == nil)
        precondition(FuelLedgerInput.decimal("", fractionDigits: 2) == nil)

        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("FuelLedgerChecks-\(UUID())", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = folder.appendingPathComponent("entries.json")
        let store = FuelLedgerStore(fileURL: file)
        let empty = try store.load()
        precondition(empty.isEmpty)
        try store.save([first, mid, last])
        let restored = try store.load()
        precondition(restored == [first, mid, last])
        let corrupted = Data("not a ledger".utf8)
        try corrupted.write(to: file)
        do {
            _ = try store.load()
            preconditionFailure("Corrupt data must not be treated as an empty ledger")
        } catch let error as DecodingError {
            switch error {
            case .dataCorrupted: break
            default: throw error
            }
        }
        let stillCorrupted = try Data(contentsOf: file)
        precondition(stillCorrupted == corrupted)
        print("Fuel ledger arithmetic, interval validation, and persistence checks passed")
    }
}
