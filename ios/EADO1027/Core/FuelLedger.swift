import Foundation

struct FuelLedgerEntry: Codable, Equatable, Identifiable {
    let id: UUID
    var date: Date
    var odometerKm: Decimal
    var liters: Decimal
    var amountYuan: Decimal
    var isFullTank: Bool

    init(id: UUID = UUID(), date: Date, odometerKm: Decimal, liters: Decimal,
         amountYuan: Decimal, isFullTank: Bool) {
        self.id = id
        self.date = date
        self.odometerKm = odometerKm
        self.liters = liters
        self.amountYuan = amountYuan
        self.isFullTank = isFullTank
    }

    var unitPrice: Decimal { amountYuan / liters }
}

struct FuelLedgerInterval: Equatable {
    let start: Date
    let end: Date
    let distanceKm: Decimal
    let liters: Decimal
    let amountYuan: Decimal

    var litersPer100Km: Decimal { liters * 100 / distanceKm }
    var yuanPerKm: Decimal { amountYuan / distanceKm }
}

struct FuelLedgerSummary {
    static let minimumIntervalDistanceKm: Decimal = 30

    let count: Int
    let totalLiters: Decimal
    let totalAmountYuan: Decimal
    let lastInterval: FuelLedgerInterval?

    init(entries: [FuelLedgerEntry]) {
        count = entries.count
        totalLiters = entries.reduce(Decimal.zero) { $0 + $1.liters }
        totalAmountYuan = entries.reduce(Decimal.zero) { $0 + $1.amountYuan }

        let ordered = Self.ordered(entries)
        var anchor: Int?
        var previous: Decimal?
        var hasIncreasingMileage = true
        var liters: Decimal = 0
        var amountYuan: Decimal = 0
        var lastValid: FuelLedgerInterval?

        for (index, entry) in ordered.enumerated() {
            if let firstFull = anchor, let previous {
                // A duplicate or reversed odometer makes this interval unreliable.
                hasIncreasingMileage = hasIncreasingMileage && entry.odometerKm > previous
                // Count every fill after the first full tank, including the closing full tank.
                liters += entry.liters
                amountYuan += entry.amountYuan
                if entry.isFullTank {
                    let distance = entry.odometerKm - ordered[firstFull].odometerKm
                    if hasIncreasingMileage && distance >= Self.minimumIntervalDistanceKm {
                        lastValid = FuelLedgerInterval(start: ordered[firstFull].date,
                                                       end: entry.date, distanceKm: distance,
                                                       liters: liters, amountYuan: amountYuan)
                    }
                }
            }
            if entry.isFullTank {
                anchor = index
                liters = 0
                amountYuan = 0
                hasIncreasingMileage = true
            }
            previous = entry.odometerKm
        }
        lastInterval = lastValid
    }

    static func ordered(_ entries: [FuelLedgerEntry]) -> [FuelLedgerEntry] {
        entries.sorted { lhs, rhs in
            if lhs.date != rhs.date { return lhs.date < rhs.date }
            // Preserve a deterministic order when entries share a timestamp.
            if lhs.odometerKm != rhs.odometerKm { return lhs.odometerKm < rhs.odometerKm }
            return lhs.id.uuidString < rhs.id.uuidString
        }
    }
}

enum FuelLedgerInput {
    static func decimal(_ text: String, fractionDigits: Int) -> Decimal? {
        var normalized = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if let separator = Locale.current.decimalSeparator, separator != "." {
            normalized = normalized.replacingOccurrences(of: separator, with: ".")
        }
        let parts = normalized.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count <= 2, parts.allSatisfy({ part in
            part.utf8.allSatisfy { (48...57).contains($0) }
        }), parts.contains(where: { !$0.isEmpty }), parts[0].count <= 8,
              parts.count < 2 || parts[1].count <= fractionDigits else { return nil }
        return Decimal(string: normalized, locale: Locale(identifier: "en_US_POSIX"))
    }
}

struct FuelLedgerStore {
    let fileURL: URL?

    init(fileURL: URL? = FileManager.default.urls(for: .applicationSupportDirectory,
                                                 in: .userDomainMask).first?
        .appendingPathComponent("FuelLedger", isDirectory: true)
        .appendingPathComponent("entries.json", isDirectory: false)) {
        self.fileURL = fileURL
    }

    func load() throws -> [FuelLedgerEntry] {
        guard let fileURL else { throw CocoaError(.fileReadInvalidFileName) }
        do {
            return try JSONDecoder().decode([FuelLedgerEntry].self, from: Data(contentsOf: fileURL))
        } catch let error as CocoaError where error.code == .fileReadNoSuchFile {
            return []
        }
    }

    func save(_ entries: [FuelLedgerEntry]) throws {
        guard let fileURL else { throw CocoaError(.fileWriteInvalidFileName) }
        try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(),
                                                withIntermediateDirectories: true)
        try JSONEncoder().encode(entries).write(to: fileURL, options: .atomic)
    }
}
