import Foundation

/// Which holiday look (by its key) belongs to a date, or nil for none, as on Android (BigPictureHolidays.kt). Fixed-date
/// holidays are by calendar; Easter is calculated; Lunar New Year and Diwali follow other calendars, so their dates come
/// from a table (through 2035; after that those two simply don't switch on). Where two overlap, the shorter, more
/// specific one wins.
enum BigPictureHolidays {
    struct Day: Equatable {
        let year, month, day: Int
        init(_ year: Int, _ month: Int, _ day: Int) { self.year = year; self.month = month; self.day = day }
        static var today: Day {
            let parts = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day], from: Date())
            return Day(parts.year ?? 2000, parts.month ?? 1, parts.day ?? 1)
        }
        init?(_ text: String) {
            let parts = text.split(separator: "-").compactMap { Int($0) }
            guard parts.count == 3 else { return nil }
            self.init(parts[0], parts[1], parts[2])
        }
        var text: String { String(format: "%04d-%02d-%02d", year, month, day) }
        /// Days since 1 January 1970.
        var number: Int {
            let y = month <= 2 ? year - 1 : year
            let era = (y >= 0 ? y : y - 399) / 400
            let yearOfEra = y - era * 400
            let dayOfYear = (153 * (month + (month > 2 ? -3 : 9)) + 2) / 5 + day - 1
            return era * 146_097 + yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear - 719_468
        }
    }

    static func look(for date: Day) -> String? {
        let md = date.month * 100 + date.day
        func near(_ start: Day?, before: Int, after: Int) -> Bool {
            guard let start else { return false }
            return (-before...after).contains(date.number - start.number)
        }
        if md >= 1231 || md <= 102 { return "newyear" }
        if (1224...1226).contains(md) { return "christmas" }
        if (210...214).contains(md) { return "valentine" }
        if (314...317).contains(md) { return "stpatrick" }
        if near(easter(date.year), before: 4, after: 1) { return "easter" }
        if near(diwali[date.year], before: 2, after: 2) { return "diwali" }
        if near(lunarNewYear[date.year], before: 3, after: 7) { return "lunar" }
        if (1024...1031).contains(md) { return "halloween" }
        if near(thanksgiving(date.year), before: 3, after: 1) { return "harvest" }
        if (1201...1223).contains(md) { return "christmas" }
        if (920...1015).contains(md) { return "harvest" }
        return nil
    }

    /// Western Easter Sunday (the anonymous Gregorian computus).
    static func easter(_ year: Int) -> Day {
        let a = year % 19, b = year / 100, c = year % 100
        let d = b / 4, e = b % 4, f = (b + 8) / 25
        let g = (b - f + 1) / 3
        let h = (19 * a + b - d - g + 15) % 30
        let i = c / 4, k = c % 4
        let l = (32 + 2 * e + 2 * i - h - k) % 7
        let m = (a + 11 * h + 22 * l) / 451
        let n = h + l - 7 * m + 114
        return Day(year, n / 31, n % 31 + 1)
    }

    /// US Thanksgiving: the fourth Thursday of November.
    static func thanksgiving(_ year: Int) -> Day {
        let first = Day(year, 11, 1).number   // 1 January 1970 was a Thursday
        return Day(year, 11, 1 + (7 - first % 7) % 7 + 21)
    }

    private static func dates(_ days: String...) -> [Int: Day] {
        Dictionary(uniqueKeysWithValues: days.compactMap { Day($0) }.map { ($0.year, $0) })
    }
    private static let lunarNewYear = dates(
        "2025-01-29", "2026-02-17", "2027-02-06", "2028-01-26", "2029-02-13", "2030-02-03",
        "2031-01-23", "2032-02-11", "2033-01-31", "2034-02-19", "2035-02-08")
    private static let diwali = dates(
        "2025-10-20", "2026-11-08", "2027-10-29", "2028-10-17", "2029-11-05", "2030-10-26",
        "2031-11-14", "2032-11-02", "2033-10-22", "2034-11-10", "2035-10-30")
}
