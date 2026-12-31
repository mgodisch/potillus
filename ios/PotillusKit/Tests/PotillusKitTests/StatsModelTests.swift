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
// StatsModelTests.swift – the assembly, not the arithmetic
// =============================================================================
//
// The pieces are tested elsewhere. What must be shown here is that the model
// hands them the right inputs: the floored window, the effective period length,
// the baseline that may not exist.
// =============================================================================

@MainActor
final class StatsModelTests: XCTestCase {

    private var environment: AppEnvironment!
    private var drinkId: Int64 = 0

    /// 2026-01-15, 12:00 UTC.
    private let midJanuary: Int64 = 1_768_478_400_000
    /// 2026-01-01, 12:00 UTC.
    private let newYear: Int64 = 1_767_268_800_000
    private let utc = TimeZone(identifier: "UTC")!

    override func setUpWithError() throws {
        try super.setUpWithError()
        environment = try AppEnvironment.makeEphemeral()
        drinkId = try environment.drinks.add(
            DrinkDefinition(name: "Pils", volumeMl: 500, alcoholPercent: 4.9, category: .beer)
        )
    }

    private func makeModel(at millis: Int64? = nil) -> StatsModel {
        StatsModel(
            entries: environment.entries, drinks: environment.drinks,
            preferences: environment.preferences,
            clock: FixedClock(millis: millis ?? midJanuary), timeZone: { [utc] in utc }, firstDayOfWeekIso: 1
        )
    }

    /// Noon on `date`, so the wall-clock hour is unambiguous.
    @discardableResult
    /// Logs an entry at `hour` o'clock UTC on the given logical day.
    ///
    /// `DayResolver.parseDate` anchors a day at NOON, not midnight — deliberately,
    /// so that adding whole days cannot be derailed by a DST transition. Adding
    /// `hour` to that would place a "20:00" entry at 08:00 the next morning.
    private func log(_ date: String, grams: Double, hour: Int = 12) throws -> Int64 {
        let noon = try XCTUnwrap(DayResolver.parseDate(date))
        let midnight = noon.addingTimeInterval(-12 * 3_600)
        let millis = Int64(midnight.timeIntervalSince1970 * 1000) + Int64(hour) * 3_600_000
        return try environment.entries.add(
            ConsumptionEntry(
                drinkId: drinkId, drinkName: "Pils", volumeMl: 500, alcoholPercent: 4.9,
                gramsAlcohol: grams, timestampMillis: millis, logicalDate: date,
                utcOffsetSeconds: 0
            ),
            settings: AppSettings()
        )
    }

    // ── The screen is live ───────────────────────────────────────────────────
    //
    // Android's statistics screen hangs off Room flows, and this one observes as
    // well. A snapshot loaded on appear and on pull-to-refresh would keep showing
    // yesterday's numbers after a backup was imported in another tab, with no hint
    // that it does.

    /// `start()` is enough; the first emission of the stream loads the screen.
    func testStartLoadsWithoutAnExplicitLoad() async throws {
        try log("2026-01-15", grams: 20.0)

        let model = makeModel()
        model.start()
        defer { model.stop() }

        try await waitUntil { model.state.totalGrams == 20.0 }
    }

    /// The case that decides the design: a second entry on a day that already has
    /// one. `SELECT DISTINCT logicalDate` returns the SAME list, and the observation
    /// must fire anyway. GRDB notifies every transaction on the tracked region and
    /// "may notify consecutive identical values" — duplicates are dropped only when
    /// `removeDuplicates()` is asked for, and it is not.
    func testASecondEntryOnAnExistingDayIsNoticed() async throws {
        try log("2026-01-15", grams: 20.0)

        let model = makeModel()
        model.start()
        defer { model.stop() }

        try await waitUntil { model.state.totalGrams == 20.0 }

        try log("2026-01-15", grams: 5.0, hour: 20)
        try await waitUntil { model.state.totalGrams == 25.0 }
    }

    /// A new day changes the date list, which is the easy half.
    func testAnEntryOnANewDayIsNoticed() async throws {
        let model = makeModel()
        model.start()
        defer { model.stop() }

        try await waitUntil { model.state.totalGrams == 0.0 }

        try log("2026-01-14", grams: 12.0)
        try await waitUntil { model.state.totalGrams == 12.0 }
    }

    /// `statsFromDate` moves the floor of every window, so the settings stream
    /// matters as much as the entry stream.
    func testAChangedStatsFloorReloads() async throws {
        try log("2026-01-02", grams: 10.0)
        try log("2026-01-15", grams: 20.0)

        let model = makeModel()
        model.start()
        defer { model.stop() }

        try await waitUntil { model.state.totalGrams == 30.0 }

        try await environment.preferences.update { $0.statsFromDate = "2026-01-10" }
        try await waitUntil { model.state.totalGrams == 20.0 }
    }

    /// A stopped model is a dead model. A view that has disappeared must not keep a
    /// database observation alive behind it.
    func testStopEndsTheSubscription() async throws {
        let model = makeModel()
        model.start()
        try await waitUntil { model.state.totalGrams == 0.0 }
        model.stop()

        try log("2026-01-15", grams: 42.0)
        try await Task.sleep(nanoseconds: 100_000_000)

        XCTAssertEqual(model.state.totalGrams, 0.0, "a stopped observation still fired")
    }

    /// Polls the main actor until `condition` holds. The observation is a stream, so
    /// there is no completion to await; a fixed sleep would be flaky.
    private func waitUntil(
        timeout: TimeInterval = 2.0, _ condition: @MainActor () -> Bool
    ) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return }
            try await Task.sleep(nanoseconds: 5_000_000)
        }
        XCTFail("condition not met within \(timeout) s")
    }

    // ── The window reaches the repositories ──────────────────────────────────

    func testTheMonthPeriodCoversTheMonthSoFar() async throws {
        try log("2025-12-31", grams: 99.0)   // before the period
        try log("2026-01-02", grams: 10.0)
        try log("2026-01-15", grams: 20.0)   // today

        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertEqual(model.state.from, "2026-01-01")
        XCTAssertEqual(model.state.to, "2026-01-15")
        XCTAssertEqual(model.state.totalGrams, 30.0, accuracy: 1e-9)
        XCTAssertNil(model.failure)
    }

    func testTheWeekPeriodCoversTheSevenDaysEndingToday() async throws {
        try log("2026-01-08", grams: 50.0)   // eight days back: outside
        try log("2026-01-09", grams: 10.0)   // seven days back: inside
        try log("2026-01-15", grams: 5.0)

        let model = makeModel()
        await model.setPeriod(.week)

        XCTAssertEqual(model.state.from, "2026-01-09")
        XCTAssertEqual(model.state.totalGrams, 15.0, accuracy: 1e-9)
    }

    // ── The averages ─────────────────────────────────────────────────────────

    /// Fifteen days into January, two of them drink days. Per day and per drink
    /// day answer different questions.
    func testTheTwoAveragesUseDifferentDivisors() async throws {
        try log("2026-01-02", grams: 30.0)
        try log("2026-01-03", grams: 30.0)

        let model = makeModel()
        await model.setPeriod(.month)

        // Today is dry and unfinished, so it does not count: 14 days.
        XCTAssertEqual(model.state.averagePerDay, 60.0 / 14.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.averagePerDrinkDay, 30.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.abstinentDays, 12)
    }

    /// Once today has a drink, it joins the period, and the divisor grows.
    func testTodayCountsOnceItIsADrinkDay() async throws {
        try log("2026-01-02", grams: 30.0)
        try log("2026-01-15", grams: 30.0)

        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertEqual(model.state.averagePerDay, 60.0 / 15.0, accuracy: 1e-9)
    }

    // ── The baseline ─────────────────────────────────────────────────────────

    /// December is the whole previous month; the comparison is per day, so a
    /// half-finished January is still comparable.
    func testTheTrendComparesGramsPerDayAgainstThePreviousMonth() async throws {
        // December: 31 g over 31 days = 1.0 g/day.
        for day in 1...31 {
            try log(String(format: "2025-12-%02d", day), grams: 1.0)
        }
        // January so far: 2 g/day on each of 15 days.
        for day in 1...15 {
            try log(String(format: "2026-01-%02d", day), grams: 2.0)
        }

        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertTrue(model.state.hasBaseline)
        XCTAssertEqual(model.state.averagePerDay, 2.0, accuracy: 1e-9)
        XCTAssertEqual(try XCTUnwrap(model.state.trendPercent), 100.0, accuracy: 1e-9, "doubled")
        XCTAssertEqual(model.state.trend, .up)
    }

    /// A dry previous period is a baseline, but a rise from zero has no percentage.
    func testARiseFromADryPeriodHasADirectionAndNoPercentage() async throws {
        try log("2026-01-12", grams: 10.0)

        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertTrue(model.state.hasBaseline)
        XCTAssertEqual(model.state.trend, .up)
        XCTAssertNil(model.state.trendPercent)
    }

    /// On the first of the month nothing can be compared until a drink is logged: the
    /// running day does not count yet, and the average of 0.0 is no fall to zero.
    func testTheFirstDayOfAMonthShowsNoTrendWhileItIsDry() async throws {
        try log("2025-12-10", grams: 31.0)

        let model = makeModel(at: newYear)
        await model.setPeriod(.month)

        XCTAssertEqual(model.state.today, "2026-01-01")
        XCTAssertTrue(model.state.hasBaseline)
        XCTAssertFalse(model.state.hasCountedDays)
        XCTAssertEqual(model.state.trend, .flat)
        XCTAssertNil(model.state.trendPercent)
    }

    /// A drink makes the running day count: 20 g/day against December's 1 g/day.
    func testADrinkOnTheFirstDayOfAMonthStartsTheTrend() async throws {
        try log("2025-12-10", grams: 31.0)
        try log("2026-01-01", grams: 20.0)

        let model = makeModel(at: newYear)
        await model.setPeriod(.month)

        XCTAssertTrue(model.state.hasCountedDays)
        XCTAssertEqual(model.state.trend, .up)
        XCTAssertEqual(try XCTUnwrap(model.state.trendPercent), 1900.0, accuracy: 1e-9)
    }

    /// A floor inside the current period removes the baseline entirely: there is
    /// no comparison, which is not the same as "no change".
    func testAFloorInsideTheCurrentPeriodLeavesNoBaseline() async throws {
        try log("2025-12-10", grams: 100.0)
        try log("2026-01-12", grams: 10.0)
        try await environment.preferences.update { $0.statsFromDate = "2026-01-10" }

        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertEqual(model.state.from, "2026-01-10", "the floor raised the start")
        XCTAssertFalse(model.state.hasBaseline)
        XCTAssertNil(model.state.trendPercent)
        XCTAssertEqual(model.state.trend, .flat)
        XCTAssertEqual(model.state.totalGrams, 10.0, accuracy: 1e-9, "December is excluded")
    }

    /// A floor before everything changes nothing.
    func testAFloorBeforeTheHistoryIsInert() async throws {
        try log("2026-01-02", grams: 10.0)
        try await environment.preferences.update { $0.statsFromDate = "2020-01-01" }

        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertEqual(model.state.from, "2026-01-01")
        XCTAssertTrue(model.state.hasBaseline)
    }

    // ── Streaks span the history, not the period ─────────────────────────────

    /// A dry streak that began in December is still a streak in January.
    func testStreaksLookBeyondThePeriod() async throws {
        try log("2025-12-20", grams: 10.0)   // the last drink

        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertGreaterThan(model.state.currentStreak, 15, "dry since 20 December")
    }

    /// The floor also cuts the streak history: drinking before it never happened.
    func testTheFloorAlsoAppliesToStreaks() async throws {
        try log("2025-12-20", grams: 10.0)
        try await environment.preferences.update { $0.statsFromDate = "2026-01-01" }

        let model = makeModel()
        await model.setPeriod(.month)

        // 1 to 15 January is fifteen dates, but `computeCurrentAbstinence` excludes
        // TODAY: the day is not over, and a drink may still be logged. Fourteen
        // completed dry days.
        XCTAssertEqual(model.state.currentStreak, 14, "today is unfinished and does not count")
    }

    // ── Alcohol-free days ────────────────────────────────────────────────────

    /// A day of alcohol-free drinks is not a drink day and leaves a streak
    /// running. The database returns a summary row for it — an entry was logged —
    /// so counting rows would read it as drinking.
    ///
    /// Today is 15 January. Alcohol on the 10th, a 0.0 g drink on the 12th: the
    /// completed dry days since the last DRINK day are the 11th to the 14th.
    func testAnAlcoholFreeDayIsNotADrinkDay() async throws {
        try log("2026-01-10", grams: 30.0)
        try log("2026-01-12", grams: 0.0)

        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertEqual(model.state.currentStreak, 4, "the 0.0 g day leaves the streak running")
        // averagePerDrinkDay = totalGrams / drinkDays. Counting the dry day would
        // halve this to 15 g.
        XCTAssertEqual(model.state.averagePerDrinkDay, 30.0, accuracy: 0.001)
    }

    // ── The chart and the aggregations are wired through ─────────────────────

    func testTheYearPeriodBucketsByMonth() async throws {
        try log("2026-01-05", grams: 10.0)

        let model = makeModel()
        await model.setPeriod(.year)

        XCTAssertEqual(model.state.chartGranularity, .monthly)
        XCTAssertFalse(model.state.chartBuckets.isEmpty)
    }

    func testTheMonthPeriodBucketsByDay() async throws {
        try log("2026-01-05", grams: 10.0)

        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertEqual(model.state.chartGranularity, .daily)
        XCTAssertEqual(model.state.chartBuckets.count, 15, "one per day of the period")
    }

    func testTheAggregationsReachTheState() async throws {
        try log("2026-01-05", grams: 12.0, hour: 20)

        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertEqual(model.state.categoryBreakdown[.beer] ?? 0, 12.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.hourBucketAverages.count, 8)
        XCTAssertGreaterThan(model.state.hourBucketAverages[6], 0.0, "20:00 is bucket 6")
        XCTAssertEqual(model.state.weekdayOrder, [1, 2, 3, 4, 5, 6, 7])
        XCTAssertEqual(model.state.weekdayAverages.count, 7)
    }

    func testAnEmptyLogProducesZerosAndNoFailure() async {
        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertEqual(model.state.totalGrams, 0.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.averagePerDay, 0.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.averagePerDrinkDay, 0.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.trend, .flat)
        XCTAssertNil(model.failure)
    }
}

// =============================================================================
// Paging
// =============================================================================
//
// An extension because SwiftLint caps a type body at 250 lines and does not
// count extensions.
//
// These cover the seam between the arithmetic and the published state:
// `offsetOf`, the window and the figures can all be right while the two flags
// the paging arrows read are computed and then dropped by the single `state =
// next` that publishes everything else. A test that asks about a figure does
// not see that.

extension StatsModelTests {

    /// A floor two months back leaves the month view somewhere to go.
    func testAFloorInThePastLeavesTheEarlierArrowLive() async throws {
        try await environment.preferences.update { $0.statsFromDate = "2025-11-01" }
        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertTrue(model.state.canGoEarlier, "November is two months before January")
        XCTAssertFalse(model.state.canGoLater, "the current period is the latest one")
    }

    /// A floor inside the current period leaves nowhere to go, in either direction.
    func testAFloorInsideTheCurrentPeriodPinsBothArrows() async throws {
        try await environment.preferences.update { $0.statsFromDate = "2026-01-05" }
        let model = makeModel()
        await model.setPeriod(.month)

        XCTAssertFalse(model.state.canGoEarlier)
        XCTAssertFalse(model.state.canGoLater)
    }

    /// Stepping back survives the load it triggers, and turns the other arrow on.
    func testSteppingBackSurvivesTheReload() async throws {
        try await environment.preferences.update { $0.statsFromDate = "2025-11-01" }
        let model = makeModel()
        await model.setPeriod(.month)

        await model.shiftPeriod(by: 1)
        XCTAssertEqual(model.state.periodOffset, 1, "the step is published, not discarded")
        XCTAssertEqual(model.state.from, "2025-12-01")
        XCTAssertTrue(model.state.canGoLater, "there is a period between this one and today")
        XCTAssertTrue(model.state.canGoEarlier, "November is still further back")

        await model.shiftPeriod(by: 1)
        XCTAssertEqual(model.state.periodOffset, 2)
        XCTAssertFalse(model.state.canGoEarlier, "November is the floor's own month")
    }

    /// Overshooting lands on the boundary rather than out of range, and the
    /// clamped value is the one that gets published.
    func testOvershootingIsClampedToTheOldestPeriod() async throws {
        try await environment.preferences.update { $0.statsFromDate = "2025-11-01" }
        let model = makeModel()
        await model.setPeriod(.month)

        await model.shiftPeriod(by: 99)
        XCTAssertEqual(model.state.periodOffset, 2)
        XCTAssertEqual(model.state.from, "2025-11-01")
        XCTAssertFalse(model.state.canGoEarlier)
        XCTAssertTrue(model.state.canGoLater)
    }

    /// Returning to the present clears the offset and flips the pair back.
    func testResetReturnsToTheCurrentPeriod() async throws {
        try await environment.preferences.update { $0.statsFromDate = "2025-11-01" }
        let model = makeModel()
        await model.setPeriod(.month)
        await model.shiftPeriod(by: 2)

        await model.resetToCurrentPeriod()
        XCTAssertEqual(model.state.periodOffset, 0)
        XCTAssertTrue(model.state.canGoEarlier)
        XCTAssertFalse(model.state.canGoLater)
    }
}

// ── A statistics start still to come ─────────────────────────────────────────

extension StatsModelTests {

    /// A statistics start still to come: possible between midnight and the day-change
    /// time, when the calendar day is one past the logical today. Nothing counts yet,
    /// and no figure may pretend otherwise.
    func testAStartStillToComeLeavesThePeriodEmpty() async throws {
        try await environment.preferences.update { $0.statsFromDate = "2026-01-02" }
        try log("2026-01-01", grams: 20.0)

        let model = makeModel(at: newYear)
        await model.setPeriod(.month)

        XCTAssertEqual(model.state.from, "2026-01-02")
        XCTAssertEqual(model.state.to, "2026-01-01")
        XCTAssertEqual(model.state.totalGrams, 0.0)
        XCTAssertFalse(model.state.hasCountedDays)
        XCTAssertFalse(model.state.hasDrinkDays)
        XCTAssertFalse(model.state.hasBaseline)
        XCTAssertEqual(model.state.abstinentDays, 0)
        XCTAssertTrue(model.state.chartBuckets.isEmpty)
        XCTAssertTrue(model.state.weekdayAverages.allSatisfy { $0 == nil })
    }
}
