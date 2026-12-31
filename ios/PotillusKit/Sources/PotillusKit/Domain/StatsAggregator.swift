// vim: set et ts=4:
// =============================================================================
// Libellus Potionis - Privacy-Friendly Alcohol Tracker
// Copyright (c) 2026-2027 Martin A. Godisch <martin@godisch.de>
// =============================================================================
//
// This program is free software: you can redistribute it and/or modify it under
// the terms of the GNU General Public License as published by the Free Software
// Foundation, either version 3 of the License, or (at your option) any later
// version.
//
// This program is distributed in the hope that it will be useful, but WITHOUT
// ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
// FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
// details.
//
// You should have received a copy of the GNU General Public License along with
// this program.  If not, see <https://www.gnu.org/licenses/>.
//
// In addition, as permitted by section 7 of the GNU General Public License,
// this program may carry additional permissions; any such permissions that
// apply to it are stated in the accompanying COPYING.md file.
//
// =============================================================================

import Foundation

// =============================================================================
// StatsAggregator.swift – the arithmetic behind the Statistics screen
// =============================================================================
//
// On Android the weekday profile lives in `domain/WeekdayProfile.kt`, the other
// three in `domain/StatsAggregator.kt`; the two are pinned to this file by
// `test-vectors/weekday-profile.json` and `test-vectors/stats-aggregator.json`.
// Everything is a pure function here: an unnamed calculation buried in a view
// model is a calculation nobody can check and everybody will copy.
//
// TWO CLOCKS, ON PURPOSE
//   A drink at 01:00 belongs to the previous LOGICAL day — that is how the totals
//   are grouped. But it happened at one in the morning, and the time-of-day
//   histogram must say so. So the histogram buckets by WALL-CLOCK hour while the
//   day totals follow the logical date. The question the histogram answers is
//   "when do I drink", not "on which day does it count".
// =============================================================================

/// Pure aggregations over a period's entries and daily summaries.
public enum StatsAggregator {

    // ── Category breakdown ───────────────────────────────────────────────────

    /// Grams of alcohol per drink category.
    ///
    /// The category comes from the CURRENT catalogue, looked up by `drinkId`, so
    /// re-categorising a drink re-colours its history. Entries whose drink no
    /// longer exists fall to `.other` rather than vanishing — the alcohol was
    /// still drunk.
    ///
    /// Categories totalling zero are omitted: a slice of nothing is not a slice.
    public static func categoryBreakdown(
        entries: [ConsumptionEntry], drinks: [DrinkDefinition]
    ) -> [DrinkCategory: Double] {
        let categoryOf = Dictionary(
            drinks.map { ($0.id, $0.category) }, uniquingKeysWith: { first, _ in first }
        )

        var totals: [DrinkCategory: Double] = [:]
        for entry in entries {
            let category = categoryOf[entry.drinkId] ?? .other
            totals[category, default: 0.0] += entry.gramsAlcohol
        }
        return totals.filter { $0.value > 0.0 }
    }

    /// The shares of `grams` in whole percent, summing to exactly 100.
    ///
    /// Rounding each share on its own does not add up: three equal categories read
    /// 33 + 33 + 33 = 99, and 50.6 + 34.7 + 14.7 reads 101. The largest-remainder
    /// method rounds every share DOWN and hands the points still missing to the
    /// categories that lost most by it. The price is that three equal categories read
    /// 34, 33 and 33, a deviation `docs/ROADMAP.md` lists.
    ///
    /// Equal remainders go to the larger category, then to the one `DrinkCategory`
    /// declares first. The result depends on the grams alone and not on the order of
    /// the dictionary, which Swift does not define, so the Statistics screen and the
    /// report show the same shares.
    ///
    /// - Returns: One entry per key of `grams`; all zero where there are no grams to
    ///   share.
    public static func wholePercents(_ grams: [DrinkCategory: Double]) -> [DrinkCategory: Int] {
        /// One category on its way from a share to a whole number.
        struct Share {
            let category: DrinkCategory
            let grams: Double
            let floor: Int
            /// In millionths of a percentage point, so two remainders that differ by
            /// binary drift alone compare as equal.
            let remainder: Int
            /// Position in `DrinkCategory.allCases`; settles the last tie.
            let position: Int
        }

        // Added up in one fixed order: a different order may change the last binary
        // digit of the sum.
        let present = DrinkCategory.allCases.filter { grams[$0] != nil }
        let total = present.reduce(0.0) { $0 + (grams[$1] ?? 0.0) }
        guard total > 0.0 else { return grams.mapValues { _ in 0 } }

        let shares = present.enumerated().map { position, category -> Share in
            let value = grams[category] ?? 0.0
            let share = value / total * 100.0
            // A share that is a whole number but for binary drift, such as
            // 28.999999999, counts as that number.
            let floor = Int((share + 1e-9).rounded(.down))
            return Share(
                category: category, grams: value, floor: floor,
                remainder: Int(((share - Double(floor)) * 1e6).rounded()), position: position
            )
        }

        let missing = max(100 - shares.reduce(0) { $0 + $1.floor }, 0)
        let ranked = shares.sorted { left, right in
            if left.remainder != right.remainder { return left.remainder > right.remainder }
            if left.grams != right.grams { return left.grams > right.grams }
            return left.position < right.position
        }

        var result: [DrinkCategory: Int] = [:]
        for (rank, share) in ranked.enumerated() {
            result[share.category] = share.floor + (rank < missing ? 1 : 0)
        }
        return result
    }

    // ── Time of day ──────────────────────────────────────────────────────────

    /// Grams per clock hour, 0…23, each entry read in the frame it was logged in.
    ///
    /// NO ZONE PARAMETER. Every entry records its own frame. Reading entries in
    /// the CURRENT frame instead would move every bar of a travelled or
    /// daylight-saving-crossed history by an hour, which is the whole reason an
    /// entry carries its own offset. Kotlin's twin takes no zone either.
    public static func hourlyGrams(entries: [ConsumptionEntry]) -> [Double] {
        var calendar = Calendar(identifier: .gregorian)

        var hours = [Double](repeating: 0.0, count: 24)
        for entry in entries {
            calendar.timeZone = DayResolver.displayTimeZone(utcOffsetSeconds: entry.utcOffsetSeconds)
            let instant = Date(timeIntervalSince1970: Double(entry.timestampMillis) / 1000.0)
            let hour = calendar.component(.hour, from: instant)
            hours[hour] += entry.gramsAlcohol
        }
        return hours
    }

    /// The 24 hours collapsed into eight three-hour buckets (0–3, 3–6 … 21–24),
    /// each expressed as AVERAGE grams per day of the period.
    ///
    /// Averaging by the period's length — not by the number of days that fall in
    /// the bucket — is what makes the eight bars sum to the overall average grams
    /// per day. A bucket that is empty on most days should look small.
    ///
    /// - Parameter effectivePeriodDays: Days the period actually covers, from
    ///   `DayResolver.effectivePeriodDays`. Clamped to at least 1, so an empty
    ///   period yields zeros rather than a division by zero.
    public static func hourBucketAverages(
        entries: [ConsumptionEntry], effectivePeriodDays: Int
    ) -> [Double] {
        let hours = hourlyGrams(entries: entries)
        let divisor = Double(max(effectivePeriodDays, 1))

        return (0..<8).map { bucket in
            let sum = (bucket * 3..<bucket * 3 + 3).reduce(0.0) { $0 + hours[$1] }
            return sum / divisor
        }
    }

    // ── Weekday profile ──────────────────────────────────────────────────────

    /// The seven ISO weekday numbers, starting at the locale's first day.
    ///
    /// The same rotation `MonthGrid` performs for its headers, stated once more
    /// here because the weekday profile is indexed by it and the two must agree.
    public static func weekdayOrder(firstDayOfWeekIso: Int) -> [Int] {
        (0..<7).map { (firstDayOfWeekIso - 1 + $0) % 7 + 1 }
    }

    /// Average grams for each weekday column, in `weekdayOrder`.
    ///
    /// EVERY MONDAY IN THE PERIOD IS A MONDAY, including the dry ones. The
    /// divisor is how often the weekday OCCURS between `from` and `to`, not how
    /// many of those days happen to carry an entry, so the bar answers "how much
    /// do I drink on a Monday" rather than "when I drink on a Monday, how much".
    /// Four Mondays with one 40 g evening read 10 g here, not 40.
    ///
    /// The report already states the two forms separately elsewhere — average per
    /// day beside average per drink day — and the neighbouring hour chart divides
    /// by the period's length for the same reason: only then do the bars sum to
    /// something, seven weekday averages to a week's consumption.
    ///
    /// Computed from the DAILY SUMMARIES — one total per day — not from
    /// individual entries, so a day with six beers counts once, as a day. A day
    /// with only alcohol-free drinks has a summary of 0.0 g and now counts as
    /// what it is: a dry day, like any other.
    ///
    /// A column is `nil` only when the weekday does not occur in the period at
    /// all — a range shorter than a week. An average of nothing is not zero, and
    /// a bar chart must be able to draw the difference between "no Tuesday in
    /// this period" and "Tuesdays were dry".
    ///
    /// THE RUNNING DAY. A day is only a dry day once it is over, so the running
    /// day counts towards its weekday's divisor only if it has already seen
    /// alcohol — the superposition rule `DayResolver.windowDays` and
    /// `ChartBucketing.bucketize` apply. Counting it always would show a 0 g
    /// Monday bar on Monday morning that the rest of the screen still calls
    /// undecided.
    ///
    /// - Parameters:
    ///   - summaries: Daily totals; days absent from the list count as 0 g.
    ///   - from: First day of the period, inclusive (`yyyy-MM-dd`).
    ///   - to: Last day of the period, inclusive.
    ///   - firstDayOfWeekIso: The locale's first weekday, 1 = Monday.
    ///   - inProgressDay: The logical day still running, when it lies in the
    ///     range (the Statistics screen passes today for a window ending today;
    ///     a past window and the report pass nothing). Without alcohol it is
    ///     not counted; with alcohol it is.
    public static func weekdayAverages(
        summaries: [DaySummary], from: String, to: String, firstDayOfWeekIso: Int,
        inProgressDay: String? = nil
    ) -> [Double?] {
        guard let start = DayResolver.parseDate(from),
              let end = DayResolver.parseDate(to),
              start <= end else { return [Double?](repeating: nil, count: 7) }

        let totalsByDate = Dictionary(
            summaries.map { ($0.date, $0.totalGrams) }, uniquingKeysWith: +
        )

        var sums = [Double](repeating: 0.0, count: 7)
        var counts = [Int](repeating: 0, count: 7)
        var day = start
        while day <= end {
            let column = (isoWeekday(of: day) - firstDayOfWeekIso + 7) % 7
            let date = DayResolver.formatDate(day)
            let grams = totalsByDate[date] ?? 0.0
            sums[column] += grams
            // The running day is undecided until it is over or has seen alcohol.
            if date != inProgressDay || AlcoholCalculator.isDrinkDay(totalGrams: grams) {
                counts[column] += 1
            }
            day = DayResolver.addingDays(1, to: day)
        }

        return (0..<7).map { counts[$0] == 0 ? nil : sums[$0] / Double(counts[$0]) }
    }

    /// The ISO weekday (1 = Monday … 7 = Sunday) of a date, read in UTC because
    /// `DayResolver` anchors its logical days there. Internal, because
    /// `ReportChart.sundayIndices` asks it as well.
    static func isoWeekday(of date: Date) -> Int {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        let sundayBased = calendar.component(.weekday, from: date)
        return sundayBased == 1 ? 7 : sundayBased - 1
    }

    // ── Averages and trend ───────────────────────────────────────────────────

    /// Grams per day across the period, or zero when it has no days.
    public static func averagePerDay(totalGrams: Double, effectivePeriodDays: Int) -> Double {
        effectivePeriodDays > 0 ? totalGrams / Double(effectivePeriodDays) : 0.0
    }

    /// Grams per DRINK day — days on which anything was drunk.
    ///
    /// A different question from `averagePerDay`, and usually a larger number:
    /// "how much when I drink" rather than "how much per calendar day".
    public static func averagePerDrinkDay(totalGrams: Double, drinkDays: Int) -> Double {
        drinkDays > 0 ? totalGrams / Double(drinkDays) : 0.0
    }

    /// The change against the previous period, in percent.
    ///
    /// `nil` when only the previous period had no drinking: a rise from nothing has
    /// a direction but no percentage, and "0 %" beside an upward arrow would
    /// contradict it. From nothing to nothing is no change, so zero.
    ///
    /// NOTE — this uses the RAW averages, while `Trend.of` rounds both to one
    /// decimal before comparing. The two can therefore disagree at the margin: a
    /// rise from 10.00 to 10.04 g/day returns +0.4 while the trend is FLAT. Android
    /// behaves identically, and the vectors pin it. The screens show the percentage
    /// only beside an arrow, and a dash for a flat trend.
    public static func trendPercent(
        currentAveragePerDay: Double, previousAveragePerDay: Double
    ) -> Double? {
        guard previousAveragePerDay > 0 else { return currentAveragePerDay > 0 ? nil : 0.0 }
        return ((currentAveragePerDay - previousAveragePerDay) / previousAveragePerDay) * 100.0
    }
}
