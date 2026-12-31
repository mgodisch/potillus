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

import XCTest

@testable import PotillusKit

// =============================================================================
// ReportConsistencyTests – the report's figures checked against each other
// =============================================================================
//
// The shared vectors state the expected value of a figure for one chosen set of
// entries. These tests state no expected values. They hold the figures of one
// report against each other, for periods from a few days to more than two years:
// the drinking days per month, times the months covered, have to give the drinking
// days.
//
// WHY BOTH
//   A vector finds an error only in the situation someone thought of. A relation
//   between two figures has to hold in every situation, so it also covers the
//   lengths at which the report changes its form, such as the one from which
//   MonthRollup folds the older months into one row.
//
// WHERE THE COMPARISON VALUES COME FROM
//   The months, their days and the drinking days in each are counted here, from the dates the
//   test itself produced. Taking them from ReportData would compare the report
//   with itself, and an error in its month list would cancel out.
//
// The Kotlin counterpart is ReportConsistencyTest.
// =============================================================================

final class ReportConsistencyTests: XCTestCase {

    /// Not the first of a month, so the first month of every period is a partial one.
    private static let start = "2024-01-10"

    /// Period lengths in days. They reach 27 calendar months in steps shorter than
    /// a month, so no number of months in between is left out.
    private static let lengths = Array(stride(from: 10, through: 790, by: 30))

    private static let epsilon = 1e-6

    /// One calendar month as the test counted it while producing the entries.
    private struct Month {
        let length: Int
        var days = 0
        var drinkDays = 0

        /// The part of the month the period covers.
        var share: Double { Double(days) / Double(length) }

        /// The drinking days projected onto the full month.
        var projected: Double { Double(drinkDays) / share }
    }

    /// A report and the calendar months its entries were built from.
    private struct Sample {
        let label: String
        let totalDays: Int
        let months: [Month]
        let data: ReportData
    }

    /// Builds the report over the first `length` days from `start`.
    ///
    /// The gap between two drinking days grows from two days to eight along the
    /// period. Old and recent months therefore differ, and a figure that weighs them
    /// wrongly cannot come out right by coincidence. The grams vary for the same
    /// reason. Months without an entry would be counted as well: the dictionary is
    /// filled from every day of the period, not from the drinking days.
    ///
    /// With `everyDay` each day of the period is a drinking day.
    private func sample(_ length: Int, everyDay: Bool = false) throws -> Sample {
        let firstDay = try XCTUnwrap(DayResolver.parseDate(Self.start))
        var months: [String: Month] = [:]
        var entries: [ConsumptionEntry] = []
        for day in 0..<length {
            let date = DayResolver.formatDate(DayResolver.addingDays(day, to: firstDay))
            let isDrinkDay = everyDay || day % (2 + day / 120) == 0
            let monthKey = String(date.prefix(7))
            var month = try months[monthKey] ?? Month(length: monthLength(monthKey))
            month.days += 1
            month.drinkDays += isDrinkDay ? 1 : 0
            months[monthKey] = month
            if isDrinkDay {
                entries.append(
                    ConsumptionEntry(
                        id: Int64(day) + 1, drinkId: 1, drinkName: "x", volumeMl: 500,
                        alcoholPercent: 5, gramsAlcohol: 5 + Double(day % 4 * 10),
                        timestampMillis: 0, logicalDate: date, utcOffsetSeconds: 0
                    )
                )
            }
        }
        let lastDay = DayResolver.addingDays(length - 1, to: firstDay)
        let data = try XCTUnwrap(
            ReportData.make(
                entries: entries, drinks: [], settings: AppSettings(),
                periodStart: Self.start, periodEnd: DayResolver.formatDate(lastDay),
                today: "2026-12-31"
            )
        )
        return Sample(
            label: "\(length) days, \(months.count) months",
            totalDays: length,
            months: Array(months.values),
            data: data
        )
    }

    /// The days of the calendar month `"YYYY-MM"`, from Foundation's own calendar.
    private func monthLength(_ monthKey: String) throws -> Int {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        let first = try XCTUnwrap(calendar.date(from: DateComponents(
            year: Int(monthKey.prefix(4)), month: Int(monthKey.suffix(2)), day: 1
        )))
        return try XCTUnwrap(calendar.range(of: .day, in: .month, for: first)).count
    }

    /// Without a period long enough to be folded, the tests below would prove little.
    func testTheSamplesIncludeReportsWithASummaryRow() throws {
        let samples = try Self.lengths.map { try sample($0) }
        XCTAssertTrue(samples.contains { $0.data.months.first?.rollupFromKey != nil })
    }

    func testTheMeanDrinkingDaysPerMonthAddUpToTheDrinkingDays() throws {
        for item in try Self.lengths.map({ try sample($0) }) {
            XCTAssertEqual(
                item.data.avgDrinkDaysPerMonth * covered(item.months),
                Double(item.data.drinkDays),
                accuracy: Self.epsilon, item.label
            )
        }
    }

    /// The time the period covers, in months.
    private func covered(_ months: [Month]) -> Double {
        months.reduce(0.0) { $0 + $1.share }
    }

    /// Checked against the definition rather than against a second computation: at
    /// least half of the time covered lies in months at or below the median, and at
    /// least half in months at or above it.
    func testTheMedianDrinkingDaysPerMonthSplitTheMonthsInHalf() throws {
        for item in try Self.lengths.map({ try sample($0) }) {
            let median = item.data.medianDrinkDaysPerMonth
            let half = covered(item.months) / 2
            XCTAssertGreaterThanOrEqual(
                covered(item.months.filter { $0.projected <= median + Self.epsilon }),
                half - Self.epsilon, item.label
            )
            XCTAssertGreaterThanOrEqual(
                covered(item.months.filter { $0.projected >= median - Self.epsilon }),
                half - Self.epsilon, item.label
            )
        }
    }

    func testNoFigurePerMonthExceedsTheDaysOfAMonth() throws {
        for item in try Self.lengths.map({ try sample($0) }) {
            XCTAssertLessThanOrEqual(item.data.avgDrinkDaysPerMonth, 31 + Self.epsilon, item.label)
            XCTAssertLessThanOrEqual(item.data.medianDrinkDaysPerMonth, 31 + Self.epsilon, item.label)
        }
    }

    /// A month the period covers only in part must not pull the figures down. Whoever
    /// drinks every day drinks on as many days as a month has, whatever part of the
    /// first and the last month the report covers.
    func testDrinkingEveryDayGivesTheDaysOfAMonth() throws {
        for item in try Self.lengths.map({ try sample($0, everyDay: true) }) {
            let lengths = item.months.map { Double($0.length) }
            let shortest = try XCTUnwrap(lengths.min()) - Self.epsilon
            let longest = try XCTUnwrap(lengths.max()) + Self.epsilon
            XCTAssertTrue((shortest...longest).contains(item.data.avgDrinkDaysPerMonth), item.label)
            XCTAssertTrue((shortest...longest).contains(item.data.medianDrinkDaysPerMonth), item.label)
        }
    }

    /// Holds with and without a summary row: folding months must not lose anything.
    func testTheRowsOfTheMonthlyTableAddUpToTheTotalsOfTheReport() throws {
        for item in try Self.lengths.map({ try sample($0) }) {
            let rows = item.data.months
            XCTAssertEqual(
                rows.reduce(0) { $0 + $1.drinkDays }, item.data.drinkDays, item.label
            )
            XCTAssertEqual(
                rows.reduce(0) { $0 + $1.totalGrams }, item.data.totalGrams,
                accuracy: Self.epsilon, item.label
            )
            XCTAssertEqual(
                rows.reduce(0) { $0 + $1.effectiveDays }, item.totalDays, item.label
            )
            XCTAssertEqual(
                rows.reduce(0) { $0 + $1.daysOverDailyLimit },
                item.data.violations.daysOverDailyLimit, item.label
            )
        }
    }
}
