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
// TodayModelTests.swift – the arithmetic behind the Today screen
// =============================================================================
//
// A real in-memory database and a real preferences store, with only the CLOCK
// frozen. That is what makes "the logical day flips at 04:00" testable at all.
// =============================================================================

/// A clock the test can advance while a model observes it. `Clock` is
/// `Sendable`, so the mutable instant lives in a reference box the model's
/// ticker reads on each call — the same shape as `TestClock` in
/// AppLockModelTests, and `@unchecked Sendable` for the same reason: the test
/// drives it serially on the main actor.
private final class SteppingClock: Clock, @unchecked Sendable {
    var millis: Int64
    init(millis: Int64) { self.millis = millis }
    func now() -> Date { Date(timeIntervalSince1970: Double(millis) / 1000.0) }
}

@MainActor
final class TodayModelTests: XCTestCase {

    private var environment: AppEnvironment!

    /// 2026-01-02, 20:14:00 UTC.
    private let evening: Int64 = 1_767_384_840_000

    /// 2026-01-15, 12:00:00 UTC — a mid-month "today" for the monthly-average tests.
    private let midJanuary: Int64 = 1_768_478_400_000

    /// 2026-01-01, 12:00:00 UTC.
    private let newYear: Int64 = 1_767_268_800_000

    override func setUpWithError() throws {
        try super.setUpWithError()
        environment = try AppEnvironment.makeEphemeral()
    }

    // ── The logical day ──────────────────────────────────────────────────────

    /// A drink at 02:00 belongs to the previous evening. The screen must show
    /// that evening, not the calendar date the phone displays.
    func testTheLogicalDayDoesNotFlipUntilTheChangeHour() async throws {
        // 2026-01-03 at 02:00 UTC, before the default change hour of 04:00.
        let afterMidnight: Int64 = 1_767_405_600_000
        let model = makeModel(at: afterMidnight)
        await model.load()

        XCTAssertEqual(model.state.logicalDate, "2026-01-02", "02:00 still belongs to the 2nd")

        // 2026-01-03 at 05:00 UTC: past the change hour.
        let afterChange = makeModel(at: 1_767_416_400_000)
        await afterChange.load()
        XCTAssertEqual(afterChange.state.logicalDate, "2026-01-03")
    }

    /// The entry's logical date is derived, not supplied. A drink logged at 02:00
    /// must land on the previous day's total.
    func testAnEntryLoggedAfterMidnightCountsTowardsTheEveningBefore() async throws {
        let pils = try addDrink("Pils")
        let model = makeModel(at: 1_767_405_600_000)  // 2026-01-03, 02:00
        await model.load()

        await model.addEntry(drink: pils, volumeMl: 500)

        XCTAssertNil(model.failure)
        XCTAssertEqual(model.state.logicalDate, "2026-01-02")
        XCTAssertEqual(model.state.entries.count, 1)
        XCTAssertEqual(model.state.entries[0].logicalDate, "2026-01-02")
    }

    // ── Totals ───────────────────────────────────────────────────────────────

    func testTotalGramsSumsTodaysEntriesOnly() async throws {
        let pils = try addDrink("Pils")
        // Yesterday: must not count. Seeded through the repository, because logging
        // it through the model would file it on today (see `addEntry`).
        try seed(pils, at: evening - 86_400_000, on: "2026-01-01")
        let model = makeModel(at: evening)
        await model.load()

        await model.addEntry(drink: pils, volumeMl: 500)
        await model.addEntry(drink: pils, volumeMl: 500)

        XCTAssertEqual(model.state.entries.count, 2)
        XCTAssertEqual(
            model.state.totalGrams,
            2 * AlcoholCalculator.calculateGrams(volumeMl: 500, alcoholPercent: 4.9),
            accuracy: 1e-9
        )
    }

    /// The window glides: today plus the six days before it, not a calendar week.
    func testTheWeeklyWindowCoversSevenDaysEndingToday() async throws {
        let pils = try addDrink("Pils")
        let day: Int64 = 86_400_000
        // The past days are seeded through the repository: logging them through the
        // model would file them on today, which is the rule this window is tested against.
        try seed(pils, at: evening - 6 * day, on: "2025-12-27")
        // Seven days back: outside the window.
        try seed(pils, at: evening - 7 * day, on: "2025-12-26")
        let model = makeModel(at: evening)
        await model.load()

        await model.addEntry(drink: pils, volumeMl: 500)  // today

        XCTAssertEqual(model.state.drinkDaysThisWeek, 2, "the 7-day-old entry is outside")
        XCTAssertEqual(
            model.state.weeklyTotalGrams,
            2 * AlcoholCalculator.calculateGrams(volumeMl: 500, alcoholPercent: 4.9),
            accuracy: 1e-9
        )
    }

    /// A day with only alcohol-free entries is not a drink day.
    func testAnAlcoholFreeDayIsNotADrinkDay() async throws {
        let alcoholFree = try addDrink("Alkoholfrei", percent: 0.0)
        let model = makeModel(at: evening)
        await model.load()

        await model.addEntry(drink: alcoholFree, volumeMl: 500)

        XCTAssertEqual(model.state.entries.count, 1)
        XCTAssertEqual(model.state.totalGrams, 0.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.drinkDaysThisWeek, 0)
    }

    // ── Current abstinence ───────────────────────────────────────────────────

    /// The card's abstinence figure counts the COMPLETED dry days since the last
    /// drink, and an alcohol-free entry is not a drink.
    ///
    /// Today is 15 January. Alcohol on the 10th, a 0.0 g drink on the 12th: the
    /// 11th to the 14th are four completed dry days, and the alcohol-free one is
    /// among them. The Statistics screen shows the same figure.
    func testAnAlcoholFreeDayDoesNotInterruptTheCurrentAbstinence() async throws {
        let pils = try addDrink("Pils")
        let alcoholFree = try addDrink("Alkoholfrei", percent: 0.0)
        try logDay(pils, "2026-01-10", grams: 30.0)
        try logDay(alcoholFree, "2026-01-12", grams: 0.0)

        let model = makeModel(at: midJanuary)
        await model.load()

        XCTAssertEqual(model.state.currentAbstinence, 4)
    }

    /// Alcohol today puts the figure at zero, whatever ran before it — which is
    /// what lets the screen switch on that one value.
    func testAlcoholTodayEndsTheCurrentAbstinence() async throws {
        let pils = try addDrink("Pils")
        try logDay(pils, "2026-01-05", grams: 30.0)
        try logDay(pils, "2026-01-15", grams: 12.0)

        let model = makeModel(at: midJanuary)
        await model.load()

        XCTAssertEqual(model.state.currentAbstinence, 0)
    }

    // ── Favourites and settings ──────────────────────────────────────────────

    func testOnlyFavouritesAppearAsFavourites() async throws {
        _ = try addDrink("Whisky")
        _ = try addDrink("Pils", favorite: true)

        let model = makeModel(at: evening)
        await model.load()

        XCTAssertEqual(model.state.favorites.map(\.name), ["Pils"])
    }

    /// The limits come from the settings, already clamped by `getLimitInfo`.
    func testLimitsFollowTheStoredSettings() async throws {
        try await environment.preferences.update {
            $0.dailyLimitGrams = 24.0
            $0.maxDrinkDaysPerWeek = 99  // clamped to 7 by getLimitInfo
        }
        let model = makeModel(at: evening)
        await model.load()

        XCTAssertEqual(model.state.limitInfo.limitGrams, 24.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.limitInfo.maxDrinkDaysPerWeek, 7)
    }

    // ── Failures are surfaced ────────────────────────────────────────────────

    func testDeletingAnEntryRemovesItAndReloads() async throws {
        let pils = try addDrink("Pils")
        let model = makeModel(at: evening)
        await model.load()
        await model.addEntry(drink: pils, volumeMl: 500)

        let stored = try XCTUnwrap(model.state.entries.first)
        await model.deleteEntry(stored)

        XCTAssertTrue(model.state.entries.isEmpty)
        XCTAssertEqual(model.state.totalGrams, 0.0, accuracy: 1e-9)
        XCTAssertNil(model.failure)
    }

    func testAnEmptyDayHasNoEntries() async throws {
        let model = makeModel(at: evening)
        await model.load()

        XCTAssertTrue(model.state.entries.isEmpty)
        XCTAssertEqual(model.state.totalGrams, 0.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.drinkDaysThisWeek, 0)
        XCTAssertNil(model.failure)
    }

    /// A failed write surfaces its reason, and the error alert's OK button can
    /// actually CLEAR it. `failure` is `private(set)`, so without
    /// `clearFailure()` the alert would acknowledge nothing: the flag — and with
    /// it the alert's `isPresented` binding — would stay set until the next
    /// successful load. The failing write is a real one: a drink that was never
    /// stored violates the entries → drinks foreign key (ON DELETE RESTRICT, see
    /// `test-vectors/db-schema.json`), which GRDB enforces, so the insert throws.
    func testAFailureCanBeAcknowledgedAndCleared() async throws {
        let model = makeModel(at: evening)
        await model.load()

        let ghost = DrinkDefinition(id: 9_999, name: "Ghost", volumeMl: 500, alcoholPercent: 4.9)
        await model.addEntry(drink: ghost, volumeMl: 500)

        XCTAssertNotNil(model.failure, "a foreign-key violation must be surfaced, not swallowed")
        XCTAssertTrue(model.state.entries.isEmpty, "the failed write must not leave a row behind")

        model.clearFailure()
        XCTAssertNil(model.failure, "OK on the error alert clears the surfaced failure")
    }

    // ── Observation ──────────────────────────────────────────────────────────
    //
    // The Today screen observes. These prove that it reacts to a change made
    // ELSEWHERE — a repository write not routed through this model — the way an
    // import or an edit in another tab would arrive.

    /// `start()` alone loads the screen; the first stream emission is the load, so
    /// the view needs no separate `load()` on appear.
    func testStartLoadsWithoutAnExplicitLoad() async throws {
        let pils = try addDrink("Pils", favorite: true)
        try seed(pils, at: evening, on: "2026-01-02")

        let model = makeModel(at: evening)
        model.start()
        defer { model.stop() }

        try await waitUntil { model.state.entries.count == 1 }
        XCTAssertEqual(model.state.favorites.count, 1)
    }

    /// An entry written straight to the repository — as another tab or an import
    /// would — reaches the running model without anyone calling `load()`.
    func testAnEntryLoggedElsewhereIsNoticed() async throws {
        let pils = try addDrink("Pils")
        let model = makeModel(at: evening)
        model.start()
        defer { model.stop() }

        try await waitUntil { model.state.entries.isEmpty }

        try seed(pils, at: evening, on: "2026-01-02")
        try await waitUntil { model.state.entries.count == 1 }
    }

    /// A drink added elsewhere (a backup import in another tab) reaches the model,
    /// since the Today screen shows the favourites and the catalogue.
    func testADrinkAddedElsewhereIsNoticed() async throws {
        let model = makeModel(at: evening)
        model.start()
        defer { model.stop() }

        try await waitUntil { model.state.favorites.isEmpty }

        _ = try addDrink("Weizen", favorite: true)
        try await waitUntil { model.state.favorites.count == 1 }
    }

    /// A changed day-change hour moves what "today" is, so the settings stream must
    /// reload as much as the entry stream.
    func testAChangedDayChangeHourReloads() async throws {
        let pils = try addDrink("Pils")
        // One entry today, so the model has state; the point of this test is that a
        // settings write alone — not an entry change — triggers a reload.
        try seed(pils, at: evening, on: "2026-01-02")

        let model = makeModel(at: evening)
        model.start()
        defer { model.stop() }

        try await waitUntil { model.state.entries.count == 1 }

        try await environment.preferences.update { $0.maxDrinkDaysPerWeek = 3 }
        try await waitUntil { model.state.settings.maxDrinkDaysPerWeek == 3 }
    }

    // ── The monthly average ──────────────────────────────────────────────────

    /// The month's grams divided by the days elapsed, 1st through today inclusive.
    func testTheMonthlyAverageDividesThisMonthByItsElapsedDays() async throws {
        let pils = try addDrink("Pils")
        for day in 1...15 { try logDay(pils, String(format: "2026-01-%02d", day), grams: 2.0) }

        let model = makeModel(at: midJanuary)
        await model.load()

        XCTAssertEqual(model.state.logicalDate, "2026-01-15")
        XCTAssertEqual(model.state.monthlyAvgPerDay, 2.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.monthTrend, .flat, "no statistics start, so no baseline")
    }

    /// A month above the pre-month baseline trends up; the baseline is the per-day
    /// average over the whole earlier period, divided by its own full day count.
    func testTheMonthlyTrendComparesGramsPerDayAgainstThePreMonthBaseline() async throws {
        let pils = try addDrink("Pils")
        // December: 1.0 g/day over all 31 days.
        for day in 1...31 { try logDay(pils, String(format: "2025-12-%02d", day), grams: 1.0) }
        // January so far: 2.0 g/day over 15 days.
        for day in 1...15 { try logDay(pils, String(format: "2026-01-%02d", day), grams: 2.0) }
        try await environment.preferences.update { $0.statsFromDate = "2025-12-01" }

        let model = makeModel(at: midJanuary)
        await model.load()

        XCTAssertEqual(model.state.monthlyAvgPerDay, 2.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.monthTrend, .up, "2.0 g/day against the 1.0 December baseline")
    }

    /// On the first of the month no day counts until a drink is logged, so there is no
    /// average to compare and no arrow. The drink makes the running day count.
    func testTheMonthTrendStartsWithTheFirstDayThatCounts() async throws {
        let pils = try addDrink("Pils")
        try logDay(pils, "2025-12-10", grams: 31.0)
        try await environment.preferences.update { $0.statsFromDate = "2025-12-01" }

        let model = makeModel(at: newYear)
        await model.load()
        XCTAssertEqual(model.state.logicalDate, "2026-01-01")
        XCTAssertEqual(model.state.monthTrend, .flat, "the dry running day is no average of zero")

        try logDay(pils, "2026-01-01", grams: 20.0)
        await model.load()
        XCTAssertEqual(model.state.monthTrend, .up)
    }

    /// A statistics start date inside the running month clips the average to the
    /// days from the floor onward, and leaves no baseline to compare against.
    func testAStatsFloorInsideTheMonthClipsTheAverageAndLeavesNoBaseline() async throws {
        let pils = try addDrink("Pils")
        // Heavy days the floor must exclude, then a light stretch that survives it.
        for day in 1...9 { try logDay(pils, String(format: "2026-01-%02d", day), grams: 10.0) }
        for day in 10...15 { try logDay(pils, String(format: "2026-01-%02d", day), grams: 2.0) }
        try await environment.preferences.update { $0.statsFromDate = "2026-01-10" }

        let model = makeModel(at: midJanuary)
        await model.load()

        // Only 2026-01-10…15 count: 12 g over 6 days = 2.0, not (90 + 12) / 15 = 6.8.
        XCTAssertEqual(model.state.monthlyAvgPerDay, 2.0, accuracy: 1e-9)
        XCTAssertEqual(model.state.monthTrend, .flat, "a floor inside the month leaves no baseline")
    }
}

// Fixtures live in an extension: SwiftLint's `type_body_length` counts only the
// class body, and a test class should earn its length from tests, not fixtures.
extension TodayModelTests {

    private func makeModel(at millis: Int64) -> TodayModel {
        TodayModel(
            entries: environment.entries,
            drinks: environment.drinks,
            preferences: environment.preferences,
            clock: FixedClock(millis: millis),
            timeZone: { TimeZone(identifier: "UTC")! }
        )
    }

    @discardableResult
    private func addDrink(
        _ name: String, percent: Double = 4.9, favorite: Bool = false
    ) throws -> DrinkDefinition {
        let id = try environment.drinks.add(
            DrinkDefinition(
                name: name, volumeMl: 500, alcoholPercent: percent, isFavorite: favorite
            )
        )
        return try XCTUnwrap(try environment.drinks.allOnce().first { $0.id == id })
    }

    /// Builds a consumption entry for a drink at a moment, so a test can write one
    /// straight to the repository. `evening` (2026-01-02 20:14 UTC) resolves to the
    /// logical date "2026-01-02" under the default 04:00 change hour, which is the
    /// default here; a test seeding an EARLIER day passes its own `on:`. Seeding a
    /// past day through `TodayModel.addEntry` is not possible by design: that
    /// method files on the day the screen shows (see its documentation).
    /// Writes an entry straight to the repository, past the model.
    ///
    /// The settings are the defaults, so the repository derives the same day the
    /// seeded reading falls on under a 04:00 boundary.
    private func seed(_ drink: DrinkDefinition, at millis: Int64, on day: String) throws {
        _ = try environment.entries.add(entry(drink, at: millis, on: day), settings: AppSettings())
    }

    private func entry(
        _ drink: DrinkDefinition, at millis: Int64, on logicalDate: String = "2026-01-02"
    ) -> ConsumptionEntry {
        ConsumptionEntry(
            drinkId: drink.id, drinkName: drink.name, volumeMl: drink.volumeMl,
            alcoholPercent: drink.alcoholPercent,
            gramsAlcohol: AlcoholCalculator.calculateGrams(
                volumeMl: drink.volumeMl, alcoholPercent: drink.alcoholPercent
            ),
            timestampMillis: millis, logicalDate: logicalDate, utcOffsetSeconds: 0
        )
    }

    // ── The ticker ───────────────────────────────────────────────────────────

    /// Nothing in the database changes overnight, yet the screen must not keep
    /// showing yesterday. ONLY time passes here — no entry, no settings write —
    /// and the model has to notice the new day by itself.
    func testTheTickerRollsTheLogicalDayOverWithoutADatabaseEvent() async throws {
        // 2026-01-03 at 03:59 UTC: one minute before the default change hour.
        let clock = SteppingClock(millis: 1_767_412_740_000)
        let model = TodayModel(
            entries: environment.entries,
            drinks: environment.drinks,
            preferences: environment.preferences,
            clock: clock,
            timeZone: { TimeZone(identifier: "UTC")! },
            tickInterval: .milliseconds(10)
        )
        model.start()
        defer { model.stop() }
        try await waitUntil { model.state.logicalDate == "2026-01-02" }

        // Cross the day boundary by advancing the clock alone.
        clock.millis = 1_767_416_400_000  // 2026-01-03, 05:00 UTC
        try await waitUntil { model.state.logicalDate == "2026-01-03" }
    }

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

    /// Writes one entry straight to the repository on a chosen logical day, so a
    /// test can lay down a month of history.
    ///
    /// The instant is NOON on that day, read at +00:00, which is what makes the
    /// day the repository derives equal the day asked for: noon is on the far
    /// side of every plausible day-change boundary.
    @discardableResult
    private func logDay(_ drink: DrinkDefinition, _ date: String, grams: Double) throws -> Int64 {
        let noon = try XCTUnwrap(DayResolver.parseDate(date)).addingTimeInterval(12 * 3_600)
        var record = entry(drink, at: Int64(noon.timeIntervalSince1970 * 1000), on: date)
        record.gramsAlcohol = grams
        return try environment.entries.add(record, settings: AppSettings())
    }
}

// =============================================================================
// The list at the day boundary
// =============================================================================
//
// In an extension so `type_body_length` stays inside SwiftLint's limit; it
// belongs to the same suite and runs with it.

extension TodayModelTests {

    /// Past the day-change time the screen starts afresh: yesterday's drinks leave
    /// the list and the gram total, however recent they are.
    ///
    /// The clock runs in UTC here, as everywhere in this file, so the boundary is
    /// exact: three drinks at 02:00 belong to the 2nd, and 04:30 is the 3rd.
    func testYesterdaysDrinksLeaveTheListAtTheDayBoundary() async throws {
        let pils = try addDrink("Pils")

        let beforeMidnightBoundary: Int64 = 1_767_405_600_000  // 2026-01-03, 02:00 UTC
        let lateNight = makeModel(at: beforeMidnightBoundary)
        await lateNight.load()
        for _ in 0..<3 {
            await lateNight.addEntry(drink: pils, volumeMl: 500)
        }
        XCTAssertEqual(lateNight.state.logicalDate, "2026-01-02")

        // 04:30 UTC, half an hour past the 04:00 change hour.
        let afterBoundary = makeModel(at: 1_767_414_600_000)
        await afterBoundary.load()

        XCTAssertEqual(afterBoundary.state.logicalDate, "2026-01-03")
        XCTAssertTrue(
            afterBoundary.state.entries.isEmpty,
            "yesterday's drinks must not appear in today's list"
        )
        XCTAssertEqual(
            afterBoundary.state.totalGrams, 0.0, accuracy: 0.0,
            "today's total must stay at zero"
        )
    }
}

// The day-placement cases sit in an extension rather than in the class body:
// SwiftLint counts only the body against `type_body_length`.
extension TodayModelTests {

    /// THE READING IS PASSED THROUGH, NOT PLACED. The sheet composes an instant
    /// from its own date and time fields and the model stores it as given; the day
    /// follows from it.
    func testTheStoredReadingIsTheOneTheSheetComposed() async throws {
        let pils = try addDrink("Pils")
        let model = makeModel(at: evening)  // 2026-01-02, 20:14 UTC
        await model.load()

        // 02:00 on the calendar 3rd — what the sheet composes when the user turns
        // the time wheel back past the 04:00 boundary while the date follows.
        let earlyHoursOnTheThird: Int64 = 1_767_405_600_000
        await model.addEntry(drink: pils, volumeMl: 500, timestampMillis: earlyHoursOnTheThird)

        let stored = try XCTUnwrap(model.state.entries.first)
        XCTAssertEqual(stored.timestampMillis, earlyHoursOnTheThird, "stored untouched")
        XCTAssertEqual(stored.logicalDate, "2026-01-02", "and it still counts toward today")
    }

    /// An edit that crosses the boundary MOVES the entry, and the sheet named the
    /// day it is going to.
    func testEditingATimeAcrossTheDayChangeMovesTheEntry() async throws {
        let pils = try addDrink("Pils")
        let model = makeModel(at: evening)
        await model.load()
        await model.addEntry(drink: pils, volumeMl: 500, timestampMillis: 1_767_330_000_000)  // 05:00 on the 2nd
        var stored = try XCTUnwrap(model.state.entries.first)
        XCTAssertEqual(stored.logicalDate, "2026-01-02")

        stored.timestampMillis = 1_767_319_200_000  // 02:00 on the calendar 2nd
        await model.updateEntry(stored)

        let all = try environment.entries.all()
        XCTAssertEqual(all.count, 1)
        XCTAssertEqual(all[0].timestampMillis, 1_767_319_200_000)
        XCTAssertEqual(all[0].logicalDate, "2026-01-01", "02:00 is before the boundary")
        XCTAssertTrue(
            model.state.entries.isEmpty,
            "and the entry leaves the screen it was edited on, as the sheet said it would"
        )
    }
}
