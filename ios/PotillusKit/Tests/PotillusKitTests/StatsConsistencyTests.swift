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
// StatsConsistencyTests – the figures of the screens held against each other
// =============================================================================
//
// The counterpart of ReportConsistencyTests for Today and Statistics. Almost no test
// here states an expected value. Each holds two figures against each other that say
// the same thing in two places: the months of a year against the year, Today
// against Statistics, Statistics against the report.
//
// WHY
//   A figure can be computed exactly as intended and still contradict the one beside
//   it, when the two rest on different days. A test with an expected value does not
//   notice that, because it looks at one figure at a time.
//
// WHERE THE COMPARISON VALUES COME FROM
//   Where a figure is compared with something the screens do not show, the test
//   counts it from its own days (`grams(on:)`), never through production code.
//
// THE DIARY GROWS
//   Every test walks its days in ascending order and writes only what is new. The
//   entries go into a real database, and a fresh one for each of 366 days would take
//   far longer than the figures under test.
//
// The Kotlin counterpart is StatsConsistencyTest.
// =============================================================================

@MainActor
final class StatsConsistencyTests: XCTestCase {

    /// The first day of the diary and the statistics start. Not the first of a month.
    private static let start = "2025-11-10"
    private static let epsilon = 1e-6

    private var environment: AppEnvironment!
    private var settings = AppSettings()
    private var drinkId: Int64 = 0

    /// The next day to be written, as an index from `start`.
    private var nextIndex = 0

    override func setUp() async throws {
        try await super.setUp()
        environment = try AppEnvironment.makeEphemeral()
        drinkId = try environment.drinks.add(
            DrinkDefinition(name: "x", volumeMl: 500, alcoholPercent: 5.0)
        )
        settings.statsFromDate = Self.start
        let wanted = settings
        try await environment.preferences.replace(with: wanted)
    }

    // ── The diary ────────────────────────────────────────────────────────────

    /// The grams of the day `index` days after `start`: 0 for a day of alcohol-free
    /// drinks, `nil` for a day without an entry.
    ///
    /// The density changes every 45 days from a drink a day to one in four days, so
    /// that windows over and within both 7-day limits occur, also across the first of
    /// a month and of a year. The amounts vary around the daily limit.
    private static func grams(index: Int) -> Double? {
        if index < 0 { return nil }
        if index % (1 + index / 45 % 4) == 0 { return 6.0 + Double(index % 5 * 7) }
        return index % 13 == 0 ? 0.0 : nil
    }

    private func date(_ iso: String) throws -> Date {
        try XCTUnwrap(DayResolver.parseDate(iso))
    }

    private func index(of iso: String) throws -> Int {
        let seconds = try date(iso).timeIntervalSince(try date(Self.start))
        return Int((seconds / 86_400).rounded())
    }

    private func grams(on iso: String) throws -> Double {
        Self.grams(index: try index(of: iso)) ?? 0.0
    }

    private func days(_ from: String, _ to: String) -> [String] {
        DayResolver.inclusiveDates(from: from, to: to)
    }

    /// Writes every day up to and including `today`.
    private func fill(to today: String) throws {
        let last = try index(of: today)
        let first = try date(Self.start)
        while nextIndex <= last {
            defer { nextIndex += 1 }
            guard let grams = Self.grams(index: nextIndex) else { continue }
            // `parseDate` anchors at noon. The hours are spread up to 23:00 for the
            // time-of-day chart.
            let day = DayResolver.addingDays(nextIndex, to: first)
            let instant = day.addingTimeInterval(Double(nextIndex % 12) * 3600)
            _ = try environment.entries.add(
                ConsumptionEntry(
                    drinkId: drinkId, drinkName: "x", volumeMl: 500, alcoholPercent: 5.0,
                    gramsAlcohol: grams, timestampMillis: Int64(instant.timeIntervalSince1970 * 1000),
                    logicalDate: DayResolver.formatDate(day), utcOffsetSeconds: 0
                ),
                settings: settings
            )
        }
    }

    // ── The screens ──────────────────────────────────────────────────────────

    /// The Statistics screen at noon on `today`, `offset` periods back.
    private func stats(_ today: String, _ period: StatsPeriod, offset: Int = 0) async throws -> StatsState {
        let model = StatsModel(
            entries: environment.entries, drinks: environment.drinks,
            preferences: environment.preferences, clock: FixedClock(try date(today)),
            timeZone: { TimeZone(identifier: "UTC")! }
        )
        await model.setPeriod(period)
        if offset > 0 { await model.shiftPeriod(by: offset) }
        XCTAssertEqual(model.state.periodOffset, offset)
        return model.state
    }

    /// The Today screen at noon on `today`.
    private func todayScreen(_ today: String) async throws -> TodayState {
        let model = TodayModel(
            entries: environment.entries, drinks: environment.drinks,
            preferences: environment.preferences, clock: FixedClock(try date(today)),
            timeZone: { TimeZone(identifier: "UTC")! }
        )
        await model.load()
        return model.state
    }

    /// The days of the period on screen that count: an unfinished dry day does not.
    private func countedDays(_ state: StatsState) throws -> [String] {
        try days(state.from, state.to).filter { try $0 < state.today || grams(on: $0) > 0 }
    }

    private func drinkDays(_ state: StatsState) throws -> Int {
        try countedDays(state).count - state.abstinentDays
    }

    // ── The relations ────────────────────────────────────────────────────────

    /// A day over a limit belongs to its month and to its year, whichever of the two
    /// is on screen. A month that forgot the six days before it would lose the ones at
    /// its beginning, and the twelve would not add up.
    func testTheMonthsOfAYearAddUpToTheYear() async throws {
        let today = "2027-01-20"
        try fill(to: today)
        let year = try await stats(today, .year, offset: 1)
        var months: [StatsState] = []
        for offset in 1...12 { months.append(try await stats(today, .month, offset: offset)) }
        XCTAssertEqual(year.from, "2026-01-01")
        XCTAssertEqual(Set(months.map { String($0.from.prefix(4)) }), ["2026"])

        func sum(_ value: (StatsState) throws -> Int) rethrows -> Int {
            try months.reduce(0) { try $0 + value($1) }
        }
        XCTAssertEqual(year.daysOverDailyLimit, sum { $0.daysOverDailyLimit })
        XCTAssertEqual(year.daysOverWeeklyLimit, sum { $0.daysOverWeeklyLimit })
        XCTAssertEqual(year.daysOverDrinkDayLimit, sum { $0.daysOverDrinkDayLimit })
        XCTAssertEqual(
            year.totalGrams, months.reduce(0.0) { $0 + $1.totalGrams }, accuracy: Self.epsilon
        )
        let drinkDaysOfTheYear = try drinkDays(year)
        XCTAssertEqual(drinkDaysOfTheYear, try sum { try drinkDays($0) })
        XCTAssertEqual(try sum { try countedDays($0).count }, 365)

        // With no day over a limit, or none within it, the sums would prove little.
        XCTAssertTrue((1..<drinkDaysOfTheYear).contains(year.daysOverWeeklyLimit))
        XCTAssertTrue((1..<drinkDaysOfTheYear).contains(year.daysOverDrinkDayLimit))
    }

    /// Whoever sees a 7-day bar in red on a day with alcohol finds that day among the
    /// days over the limit, in all three periods. The days walk across New Year and
    /// across the beginning of a month, where a period is shorter than a window.
    func testALimitExceededOnTodayIsCountedInEveryPeriod() async throws {
        var weekly = 0
        var drinkDays = 0
        for day in days("2025-12-28", "2026-01-08") + days("2026-05-28", "2026-06-08") {
            guard try grams(on: day) > 0 else { continue }
            try fill(to: day)
            let screen = try await todayScreen(day)
            let overWeekly = AlcoholCalculator.isOverLimit(
                totalGrams: screen.weeklyTotalGrams, limitGrams: screen.limitInfo.weeklyLimitGrams
            )
            let overDrinkDays = screen.drinkDaysThisWeek > screen.limitInfo.maxDrinkDaysPerWeek
            weekly += overWeekly ? 1 : 0
            drinkDays += overDrinkDays ? 1 : 0
            for period in StatsPeriod.allCases {
                let state = try await stats(day, period)
                if overWeekly {
                    XCTAssertGreaterThanOrEqual(state.daysOverWeeklyLimit, 1, "\(day) \(period)")
                }
                if overDrinkDays {
                    XCTAssertGreaterThanOrEqual(state.daysOverDrinkDayLimit, 1, "\(day) \(period)")
                }
            }
        }
        XCTAssertGreaterThan(weekly, 0, "the days must include an exceeded limit")
        XCTAssertGreaterThan(drinkDays, 0, "the days must include an exceeded limit")
    }

    /// The report over the period on screen states what the screen states.
    func testStatisticsAndTheReportAgree() async throws {
        // Drink days and dry days, the first of a month and of a year.
        for today in ["2026-01-01", "2026-01-15", "2026-03-31", "2026-06-01", "2026-06-02", "2026-12-31"] {
            try fill(to: today)
            for period in StatsPeriod.allCases {
                for offset in 0...1 {
                    let screen = try await stats(today, period, offset: offset)
                    try assertTheReportAgrees(with: screen, "\(today) \(period) -\(offset)")
                }
            }
        }
    }

    private func assertTheReportAgrees(with screen: StatsState, _ label: String) throws {
        let loaded = try environment.entries.inRange(
            from: StatsWindows.leadInFrom(screen.from, floor: settings.statsFromDate), to: screen.to
        )
        let entries = loaded.filter { $0.logicalDate >= screen.from }
        let made = ReportData.make(
            entries: entries, drinks: [], settings: settings,
            periodStart: screen.from, periodEnd: screen.to,
            leadIn: loaded.filter { $0.logicalDate < screen.from }, today: screen.today
        )
        guard !entries.isEmpty, screen.hasCountedDays else {
            XCTAssertNil(made, label)
            return
        }
        let report = try XCTUnwrap(made, label)
        XCTAssertEqual(screen.totalGrams, report.totalGrams, accuracy: Self.epsilon, label)
        XCTAssertEqual(screen.averagePerDay, report.avgPerDay, accuracy: Self.epsilon, label)
        XCTAssertEqual(screen.averagePerDrinkDay, report.avgPerDrinkDay, accuracy: Self.epsilon, label)
        XCTAssertEqual(try countedDays(screen).count, report.totalDays, label)
        XCTAssertEqual(try drinkDays(screen), report.drinkDays, label)
        XCTAssertEqual(screen.abstinentDays, report.abstinentDays, label)
        XCTAssertEqual(screen.daysOverDailyLimit, report.violations.daysOverDailyLimit, label)
        XCTAssertEqual(screen.daysOverWeeklyLimit, report.violations.daysOverWeeklyLimit, label)
        XCTAssertEqual(screen.daysOverDrinkDayLimit, report.violations.daysOverDrinkDayLimit, label)
        // The peak and the days over the limit rest on the same windows.
        XCTAssertEqual(
            report.violations.daysOverWeeklyLimit > 0,
            AlcoholCalculator.isOverLimit(
                totalGrams: report.maxPer7Days, limitGrams: report.limitInfo.weeklyLimitGrams
            ),
            label
        )
    }

    /// Three charts divide the same grams by three different denominators.
    func testEveryChartAddsUpToTheTotal() async throws {
        for today in ["2026-02-10", "2026-02-11", "2026-08-09"] {
            try fill(to: today)
            for period in StatsPeriod.allCases {
                let screen = try await stats(today, period)
                let label = "\(today) \(period)"
                let counted = try countedDays(screen)

                // A bar covers its label's day, or the month its label begins.
                let prefix = period == .year ? 7 : 10
                let overTime = screen.chartBuckets.reduce(0.0) { sum, bucket in
                    let covered = counted.filter { $0.prefix(prefix) == bucket.labelDate.prefix(prefix) }
                    return sum + bucket.avgPerDay * Double(covered.count)
                }
                XCTAssertEqual(overTime, screen.totalGrams, accuracy: Self.epsilon, label)

                let overTheDay = screen.hourBucketAverages.reduce(0.0, +) * Double(counted.count)
                XCTAssertEqual(overTheDay, screen.totalGrams, accuracy: Self.epsilon, label)

                let overTheWeek = try zip(screen.weekdayOrder, screen.weekdayAverages).reduce(0.0) { sum, column in
                    let days = try counted.filter { try weekday(of: $0) == column.0 }
                    return sum + (column.1 ?? 0.0) * Double(days.count)
                }
                XCTAssertEqual(overTheWeek, screen.totalGrams, accuracy: Self.epsilon, label)
            }
        }
    }

    /// 1 for Monday … 7 for Sunday, counted from `start`, which is a Monday.
    private func weekday(of iso: String) throws -> Int {
        let offset = try index(of: iso) % 7
        return (offset + 7) % 7 + 1
    }

    /// Both screens print the month's average. Every day of a leap year, so that each
    /// first of a month and 29 February are among them, dry and with alcohol.
    func testTodayAndStatisticsPrintTheSameAverageOfTheMonth() async throws {
        for day in days("2028-01-01", "2028-12-31") {
            try fill(to: day)
            let screen = try await todayScreen(day)
            let month = try await stats(day, .month)
            XCTAssertEqual(screen.monthlyAvgPerDay, month.averagePerDay, accuracy: Self.epsilon, day)
            XCTAssertEqual(screen.monthHasCountedDays, month.hasCountedDays, day)
        }
    }

    /// The current run is one of the runs the longest is chosen from.
    func testTheCurrentAbstinenceIsTheSameOnBothScreensAndWithinTheLongest() async throws {
        for day in days("2026-04-01", "2026-06-30") {
            try fill(to: day)
            let screen = try await stats(day, .week)
            let today = try await todayScreen(day)
            XCTAssertEqual(screen.currentStreak, today.currentAbstinence, day)
            XCTAssertLessThanOrEqual(screen.currentStreak, screen.longestStreak, day)
        }
    }
}
