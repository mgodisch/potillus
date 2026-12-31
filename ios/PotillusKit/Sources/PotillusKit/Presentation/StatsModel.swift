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
import Observation

// =============================================================================
// StatsModel.swift – assembling the Statistics screen
// =============================================================================
//
// Nothing is computed here. The window comes from `StatsWindows`, the four
// aggregations from `StatsAggregator`, the violations from `AlcoholCalculator`,
// the streaks from `DayResolver`, the chart from `ChartBucketing`. This file
// fetches, delegates, and puts the results in one struct — which is all a view
// model should ever do, and is exactly what Android's `StatsViewModel` does not.
//
// Exports (CSV, PDF) are deliberately absent; they arrive with their own patches.
// =============================================================================

/// Everything the statistics screen shows.
public struct StatsState: Sendable, Equatable {

    public var period: StatsPeriod = .month

    /// Whole periods back from the current one; 0 while the screen shows today.
    ///
    /// A second dimension beside `period`, not a replacement: the period says how
    /// long a window is, the offset says which one. Everything below follows from
    /// what `StatsWindows.window` returns for the pair, so a chart over March
    /// beside figures over July cannot happen.
    public var periodOffset: Int = 0

    /// Whether a step further into the past has anything to show, and whether a
    /// step towards today is possible at all.
    ///
    /// Answered here rather than in the view: it takes the floor, the logged days
    /// and the period, which meet in `reload()`. The view only asks, so the swipe
    /// and the two arrows cannot disagree about the edges. Android's
    /// `StatsUiState` carries the same pair.
    public var canGoEarlier: Bool = false
    public var canGoLater: Bool = false

    /// The days actually covered, after the user's floor.
    public var from: String = ""
    public var to: String = ""

    /// The chart's bars, already bucketed.
    public var chartBuckets: [ChartBucket] = []
    public var chartGranularity: ChartGranularity = .daily

    public var totalGrams: Double = 0.0
    public var averagePerDay: Double = 0.0
    public var averagePerDrinkDay: Double = 0.0

    /// Whether the period holds a drink day. Without one `averagePerDrinkDay` has
    /// nothing to divide by, and the screen shows a dash. Android decides the same
    /// way.
    public var hasDrinkDays: Bool = false

    public var daysOverDailyLimit: Int = 0
    public var daysOverWeeklyLimit: Int = 0
    public var daysOverDrinkDayLimit: Int = 0

    public var abstinentDays: Int = 0
    public var currentStreak: Int = 0
    public var longestStreak: Int = 0

    /// Change against the previous period, in percent, or `nil` when that period
    /// was dry and there is no percentage to state (`StatsAggregator.trendPercent`).
    /// Also `nil` while `hasCountedDays` is false.
    /// Without a baseline it means nothing at all; ask `hasBaseline` first.
    public var trendPercent: Double? = 0.0
    public var trend: Trend = .flat

    /// Whether a comparable previous period exists at all. False when the user's
    /// `statsFromDate` cuts into the current period.
    public var hasBaseline: Bool = true

    /// Whether the period on screen holds a day that counts. False on the first day
    /// of a month or year until something with alcohol is logged, and while the
    /// statistics start lies ahead; the daily average and the trend row then show a
    /// dash, because there is no average yet. Android's `StatsUiState` carries the
    /// same flag.
    public var hasCountedDays: Bool = true

    public var categoryBreakdown: [DrinkCategory: Double] = [:]

    /// Average grams per day in each three-hour bucket, 0–3 … 21–24.
    public var hourBucketAverages: [Double] = Array(repeating: 0.0, count: 8)

    /// ISO weekday numbers in display order, and their averages. `nil` marks a
    /// weekday the period does not contain.
    public var weekdayOrder: [Int] = []
    public var weekdayAverages: [Double?] = []

    public var limitInfo: LimitInfo = AlcoholCalculator.getLimitInfo(AppSettings())
    public var today: String = ""

    public init() {}

    /// Fills the three trend fields from the averages, once `averagePerDay` and
    /// `hasBaseline` are set.
    ///
    /// - Parameters:
    ///   - currentDays: The effective days behind `averagePerDay`. With none there is
    ///     no average to compare, hence no percentage either.
    ///   - previousAverage: The previous period's grams per day.
    fileprivate mutating func setTrend(currentDays: Int, previousAverage: Double) {
        hasCountedDays = currentDays > 0
        trendPercent = hasCountedDays
            ? StatsAggregator.trendPercent(
                currentAveragePerDay: averagePerDay, previousAveragePerDay: previousAverage
            )
            : nil
        trend = Trend.of(
            currentAvg: averagePerDay, currentDays: currentDays,
            prevAvg: previousAverage, hasBaseline: hasBaseline
        )
    }
}

@MainActor
@Observable
public final class StatsModel {

    public private(set) var state = StatsState()
    /// Set when a load failed. Recorded, but NOT PRESENTED: no view renders it,
    /// so a failed load leaves the statistics on their last good snapshot without
    /// telling the user. `StatsScreen`'s own `exportFailure` is a separate,
    /// view-local value and IS shown. See `CalendarModel.failure` for the full
    /// note on the three unpresented surfaces.
    public private(set) var failure: String?

    private let entries: any EntryRepositoryProtocol
    private let drinks: any DrinkRepositoryProtocol
    private let preferences: any PreferencesStoring
    private let clock: any Clock
    /// Asks for the device's time zone; see `TodayModel.timeZone` for why it is asked
    /// each time and not held.
    private let timeZone: @Sendable () -> TimeZone
    private let firstDayOfWeekIso: Int

    /// How long the ticker in `start()` sleeps between day checks. 60 seconds,
    /// Android's `TICK_INTERVAL_MS`; see `TodayModel.tickInterval` for the full
    /// rationale. Injectable so a test can tick in milliseconds.
    private let tickInterval: Duration

    /// The live subscriptions, torn down by `stop()`.
    private var observations: [Task<Void, Never>] = []

    public init(
        entries: any EntryRepositoryProtocol,
        drinks: any DrinkRepositoryProtocol,
        preferences: any PreferencesStoring,
        clock: any Clock = SystemClock(),
        timeZone: @escaping @Sendable () -> TimeZone = { .current },
        firstDayOfWeekIso: Int = DayResolver.firstDayOfWeekIso(),
        tickInterval: Duration = .seconds(60)
    ) {
        self.entries = entries
        self.drinks = drinks
        self.preferences = preferences
        self.clock = clock
        self.timeZone = timeZone
        self.firstDayOfWeekIso = firstDayOfWeekIso
        self.tickInterval = tickInterval
    }

    /// Selects the aggregation period, back at the current one.
    ///
    /// "Three periods back" means something else for weeks than for years, so
    /// carrying the offset across a change of period would land the user somewhere
    /// they did not ask for.
    public func setPeriod(_ period: StatsPeriod) async {
        state.period = period
        state.periodOffset = 0
        await load()
    }

    /// Moves the shown period by `delta` steps: positive into the past, negative
    /// towards today.
    ///
    /// The lower bound is enforced here; the upper one in `reload()`, where the
    /// earliest countable day is known. Overshooting therefore lands on the
    /// boundary rather than out of range.
    public func shiftPeriod(by delta: Int) async {
        state.periodOffset = max(0, state.periodOffset + delta)
        await load()
    }

    /// Returns to the current period.
    ///
    /// Called when the screen is entered anew, so arriving at Statistics from
    /// another tab starts at today. On iOS `onAppear` already tells that apart from
    /// a rotation, which does not rebuild the screen; Android needs a saved marker
    /// for the same distinction.
    public func resetToCurrentPeriod() async {
        guard state.periodOffset != 0 else { return }
        state.periodOffset = 0
        await load()
    }

    // ── Observation ──────────────────────────────────────────────────────────
    //
    // Android's StatsViewModel combines the period selector, the settings, and the
    // set of logged dates into one Flow, and re-runs the inner database queries with
    // `flatMapLatest`. The screen is live: log a drink, and the statistics behind it
    // have already changed.
    //
    // A SNAPSHOT loaded on `.task` and on pull-to-refresh would not do. Import a
    // backup while the statistics screen sits in another tab, come back, and it
    // would show the numbers from before the import. Add an entry on the Today
    // screen, and the totals here would be a drink behind. Neither would say so.
    //
    // WHY THE TICKERS ARE `_` AND THE WORK IS `reload()`
    //   `reload()` recomputes the window from the period and the settings, and then
    //   fetches. It is the only thing that knows which days matter, so the streams
    //   do not carry data — they carry the fact that something changed.
    //
    //   `observeAllDates()` fetches `SELECT DISTINCT logicalDate`, whose value does
    //   NOT change when the grams on an existing day are edited. It still fires:
    //   GRDB's `ValueObservation` notifies on every transaction that touches the
    //   tracked region and, by its own documentation, "may notify consecutive
    //   identical values". Duplicates are removed only by asking for
    //   `removeDuplicates()`, which this deliberately does not.
    //
    //   The settings stream matters as much: `dayChangeHour` moves what "today" is,
    //   and `statsFromDate` moves the floor of every window.

    /// Subscribes to the database and to the settings.
    ///
    /// Safe to call again; the previous subscriptions are cancelled first, so a
    /// re-appearing view does not accumulate them. The first emission of each stream
    /// arrives immediately, which is what loads the screen — no separate `load()`
    /// call is needed on appear.
    public func start() {
        stop()

        observations = [
            Task { [weak self] in
                guard let self else { return }
                do {
                    for try await _ in self.entries.observeAllDates() {
                        // See CalendarModel.start(): a late element delivered
                        // between stop() and teardown would otherwise still write
                        // state ("a stopped observation still fired").
                        if Task.isCancelled { break }
                        await self.load()
                    }
                } catch {
                    self.failure = String(describing: error)
                }
            },
            Task { [weak self] in
                guard let self else { return }
                for await _ in await self.preferences.observe() {
                    if Task.isCancelled { break }
                    await self.load()
                }
            },
            // The ticker. The streams above fire on data events only, so a
            // screen left open across the day-change time would keep
            // yesterday's window: every aggregate would stay pinned until the
            // next database write. Android's StatsViewModel runs the same
            // 60-second ticker. It is DAY-KEYED, as in TodayModel: it
            // re-derives the logical day each tick and reloads only when it
            // moved, so the database queries do not rerun once a minute for
            // nothing.
            Task { [weak self] in
                guard let self else { return }
                while !Task.isCancelled {
                    // A cancelled sleep throws `CancellationError`; catching it to
                    // break ends the task at once. The reload it guards is backed
                    // by a second check: `reload()` re-checks cancellation before
                    // it writes, since a tick cancelled after the sleep returned
                    // would otherwise run to completion and write after teardown.
                    do { try await Task.sleep(for: self.tickInterval) } catch { break }
                    let settings = await self.preferences.load()
                    let nowMillis = Int64((self.clock.now().timeIntervalSince1970 * 1000).rounded())
                    let today = DayResolver.today(
                        now: nowMillis,
                        changeHour: settings.dayChangeHour,
                        changeMinute: settings.dayChangeMinute,
                        timeZone: self.timeZone()
                    )
                    if today != self.state.today { await self.load() }
                }
            }
        ]
    }

    public func stop() {
        observations.forEach { $0.cancel() }
        observations = []
    }

    /// Recomputes the whole state.
    public func load() async {
        do {
            try await reload()
            failure = nil
        } catch {
            failure = String(describing: error)
        }
    }

    /// Fetches, delegates, and assembles. Every number it stores was computed by a
    /// tested function elsewhere.
    private func reload() async throws {
        let settings = await preferences.load()
        let nowMillis = Int64((clock.now().timeIntervalSince1970 * 1000).rounded())
        let today = DayResolver.today(
            now: nowMillis,
            changeHour: settings.dayChangeHour,
            changeMinute: settings.dayChangeMinute,
            timeZone: timeZone()
        )

        let floor = settings.statsFromDate
        // How far back the user may go: the period holding the earliest day that
        // counts — the floor when one is set, otherwise the oldest logged day.
        // Further back lie only empty windows. With no history and no floor the
        // ceiling is 0 and the screen cannot leave today. Every logged day counts
        // here, alcohol-free ones included: the user may page back to a day they
        // recorded, whatever was in the glass. The streaks further down ask the
        // narrower question and read their own list.
        let allDates = try entries.allDates()
        let earliestDay = floor.isEmpty ? (allDates.min() ?? today) : floor
        let maxOffset = StatsWindows.offsetOf(period: state.period, today: today, day: earliestDay)
        // Clamped rather than trusted: the ceiling moves when the floor, the period
        // or the set of logged days changes, and the stored offset may predate it.
        //
        // HELD LOCALLY, NOT WRITTEN TO `state` HERE. Everything this function
        // computes is published in ONE assignment at the end, `state = next`.
        // Written straight onto `state` up here, these three would be replaced by
        // that assignment with a fresh `StatsState`'s defaults: 0, false, false.
        // The screen would draw two dead arrows whatever the floor is, while every
        // other figure is right.
        let offset = min(max(0, state.periodOffset), maxOffset)
        let canGoEarlier = offset < maxOffset
        let canGoLater = offset > 0

        guard let raw = StatsWindows.window(period: state.period, today: today, offset: offset)
        else { return }
        let window = StatsWindows.applyingFloor(raw, floor: floor)

        // The current period.
        // The first days' trailing 7-day windows reach back past the period. The query
        // starts there; only the limit counts below look at the extra days.
        let summariesWithLeadIn = try entries.dailySummaries(
            from: StatsWindows.leadInFrom(window.from, floor: floor), to: window.to
        )
        let summaries = summariesWithLeadIn.filter { $0.date >= window.from }
        let periodEntries = try entries.inRange(from: window.from, to: window.to)
        let catalogue = try drinks.allOnce()

        // The baseline. An inverted range is not an error: the floor cut it away.
        let previous = window.hasBaseline
            ? try entries.dailySummaries(from: window.previousFrom, to: window.previousTo)
            : []

        let totalGrams = summaries.reduce(0.0) { $0 + $1.totalGrams }
        let drinkDays = AlcoholCalculator.drinkDates(summaries: summaries).count

        // An unfinished dry day is excluded, so today's absence of drinking does not
        // dilute the average until the day is over. THE RULE IS ABOUT TODAY, NOT
        // ABOUT THE WINDOW'S LAST DAY: `window.to` equals today only at offset 0,
        // and handing the last day of a finished month to the superposition rule
        // would drop it from the count. `windowDays` takes both and decides.
        let windowEndsToday = window.to == today
        let todayIsDrinkDay = windowEndsToday
            && summaries.contains {
                $0.date == window.to && AlcoholCalculator.isDrinkDay(totalGrams: $0.totalGrams)
            }
        let periodDays = DayResolver.windowDays(
            from: window.from, to: window.to, today: today, todayIsDrinkDay: todayIsDrinkDay
        )

        let limitInfo = AlcoholCalculator.getLimitInfo(settings)
        let violations = AlcoholCalculator.countLimitViolations(
            summaries: summariesWithLeadIn,
            dailyLimitGrams: limitInfo.limitGrams,
            weeklyLimitGrams: limitInfo.weeklyLimitGrams,
            maxDrinkDaysPerWeek: limitInfo.maxDrinkDaysPerWeek,
            countFrom: window.from
        )

        let averagePerDay = StatsAggregator.averagePerDay(
            totalGrams: totalGrams, effectivePeriodDays: periodDays
        )

        // The baseline's average is over its OWN length, whole days, since it is a
        // finished period. Comparing per-day is what keeps a partial month fair.
        let previousDays = Self.dayCount(from: window.previousFrom, to: window.previousTo)
        let previousTotal = previous.reduce(0.0) { $0 + $1.totalGrams }
        let previousAverage = previousDays > 0 ? previousTotal / Double(previousDays) : 0.0

        // Streaks look at the whole history above the floor, not just this period:
        // a dry streak began before the month did. Drink days only — a day spent
        // on alcohol-free drinks leaves the run intact — so this reads its own
        // query rather than `allDates`, which answers the navigation question.
        // The floor is applied by DayResolver itself (it takes `statsFrom`).
        let streakDates = try entries.drinkDates()

        let granularity: ChartGranularity = state.period == .year ? .monthly : .daily

        var next = StatsState()
        next.period = state.period
        // The navigation triple, carried over deliberately: see the note above.
        next.periodOffset = offset
        next.canGoEarlier = canGoEarlier
        next.canGoLater = canGoLater
        next.from = window.from
        next.to = window.to
        next.today = today
        next.chartGranularity = granularity
        // inProgressDay is the REAL logical day or nothing: a window that ends in the
        // past holds no running day, and naming its last day here left that day
        // without its abstinence tick and out of its bucket's divisor.
        next.chartBuckets = ChartBucketing.bucketize(
            summaries: summaries, from: window.from, to: window.to,
            granularity: granularity, inProgressDay: windowEndsToday ? today : nil
        )
        next.totalGrams = totalGrams
        next.averagePerDay = averagePerDay
        next.averagePerDrinkDay = StatsAggregator.averagePerDrinkDay(
            totalGrams: totalGrams, drinkDays: drinkDays
        )
        next.hasDrinkDays = drinkDays > 0
        next.daysOverDailyLimit = violations.daysOverDailyLimit
        next.daysOverWeeklyLimit = violations.daysOverWeeklyLimit
        next.daysOverDrinkDayLimit = violations.daysOverDrinkDayLimit
        next.abstinentDays = max(periodDays - drinkDays, 0)
        next.currentStreak = DayResolver.computeCurrentAbstinence(
            sortedDates: streakDates, today: today, statsFrom: floor
        )
        next.longestStreak = DayResolver.computeLongestAbstinence(
            sortedDates: streakDates, today: today, statsFrom: floor
        )
        next.hasBaseline = window.hasBaseline
        next.setTrend(currentDays: periodDays, previousAverage: previousAverage)
        next.categoryBreakdown = StatsAggregator.categoryBreakdown(
            entries: periodEntries, drinks: catalogue
        )
        next.hourBucketAverages = StatsAggregator.hourBucketAverages(
            entries: periodEntries, effectivePeriodDays: periodDays
        )
        next.weekdayOrder = StatsAggregator.weekdayOrder(firstDayOfWeekIso: firstDayOfWeekIso)
        next.weekdayAverages = StatsAggregator.weekdayAverages(
            summaries: summaries, from: window.from, to: window.to,
            firstDayOfWeekIso: firstDayOfWeekIso,
            inProgressDay: windowEndsToday ? today : nil
        )
        next.limitInfo = limitInfo

        // Bail out before publishing if the task was cancelled during the awaits
        // above. `stop()` cancels the ticker, but cancellation is cooperative: a
        // reload already suspended past its last check runs to completion unless
        // it re-checks here, and would publish state for a screen that is gone
        // (see `stop()` and the ticker).
        if Task.isCancelled { return }
        state = next
    }

    /// Inclusive day count between two logical dates, or zero for an inverted range.
    nonisolated private static func dayCount(from: String, to: String) -> Int {
        guard let start = DayResolver.parseDate(from),
              let end = DayResolver.parseDate(to),
              start <= end
        else { return 0 }
        return Int(end.timeIntervalSince(start) / 86_400) + 1
    }
}
