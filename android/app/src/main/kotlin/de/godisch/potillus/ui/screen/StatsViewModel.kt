/* vim: set et ts=4:
 * =============================================================================
 * Libellus Potionis - Privacy-Friendly Alcohol Tracker
 * Copyright (c) 2026-2027 Martin A. Godisch <martin@godisch.de>
 * =============================================================================
 *
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
 * details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * In addition, as permitted by section 7 of the GNU General Public License,
 * this program may carry additional permissions; any such permissions that
 * apply to it are stated in the accompanying COPYING.md file.
 *
 * =============================================================================
 */
package de.godisch.potillus.ui.screen

// =============================================================================
// StatsViewModel.kt – ViewModel for the Stats screen
// =============================================================================
//
// RESPONSIBILITIES:
//   - Exposes [StatsUiState] with aggregated statistics for the selected
//     period (WEEK / MONTH / YEAR): totals, averages, streaks, trend, and
//     per-category breakdown.
//   - Combines three upstream Flows (period selector, settings, all dates)
//     via a named intermediate [StatsParams] value, then switches to four
//     inner DB Flows with flatMapLatest.
//
// See ViewModels.kt (package overview) for the shared Flow → StateFlow
// pattern, @Immutable contract, and manual-DI rationale.
// =============================================================================

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.godisch.potillus.R
import de.godisch.potillus.data.prefs.IAppPreferences
import de.godisch.potillus.data.repository.IDrinkRepository
import de.godisch.potillus.data.repository.IEntryRepository
import de.godisch.potillus.domain.AlcoholCalculator
import de.godisch.potillus.domain.ChartBucket
import de.godisch.potillus.domain.ChartBucketing
import de.godisch.potillus.domain.ChartGranularity
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.StatsAggregator
import de.godisch.potillus.domain.StatsPeriod
import de.godisch.potillus.domain.StatsWindows
import de.godisch.potillus.domain.Trend
import de.godisch.potillus.domain.WeekdayProfile
import de.godisch.potillus.domain.model.*
import de.godisch.potillus.l10n.perAppLocalizedContext
import de.godisch.potillus.util.AndroidIoBound
import de.godisch.potillus.util.CsvExporter
import de.godisch.potillus.util.ExportResult
import de.godisch.potillus.util.PdfReportBuilder
import de.godisch.potillus.util.PdfReportData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

// ════════════════════════════════════════════════════════════════════════════
// STATS
// ════════════════════════════════════════════════════════════════════════════

// StatsPeriod is in de.godisch.potillus.domain: the window arithmetic in
// StatsWindows is what gives the three values meaning, and a domain object may
// not depend on the UI layer. Imported above.

@Immutable
data class StatsUiState(
    // Default = MONTH: MUST match the ViewModel's initial `_period` value and
    // the stateIn seed below, so that `StatsUiState()` IS the seed state. Tests
    // (StatsViewModelTest.awaitComputed) rely on `state == StatsUiState()`
    // identifying the not-yet-computed seed; a diverging default here would make
    // the seed look like a computed value.
    val period: StatsPeriod = StatsPeriod.MONTH,
    /** Gap-free, time-axis bucket series for the consumption chart (incl. abstinent buckets). */
    val chartBuckets: List<ChartBucket> = emptyList(),
    /** Bucket width of [chartBuckets]: DAILY for WEEK/MONTH, MONTHLY for YEAR. */
    val chartGranularity: ChartGranularity = ChartGranularity.DAILY,
    val totalGrams: Double = 0.0,
    val avgPerDay: Double = 0.0,
    val avgPerDrinkDay: Double = 0.0,
    /**
     * Whether the period holds a drink day. Without one [avgPerDrinkDay] has nothing
     * to divide by, and the screen shows a dash. iOS decides the same way.
     */
    val hasDrinkDays: Boolean = false,
    /** Days whose own total exceeds the daily gram limit. */
    val daysOverDailyLimit: Int = 0,
    /** Consumption days whose trailing-7-day gram total exceeded the limit. */
    val daysOverWeeklyLimit: Int = 0,
    /** Consumption days exceeding the allowed drink days within their trailing 7-day window. */
    val daysOverDrinkDayLimit: Int = 0,
    val abstinentDays: Int = 0,
    val currentStreak: Int = 0,
    val longestStreak: Int = 0,
    /**
     * Change of [avgPerDay] against the previous period in percent, or `null` when
     * that period was dry: a rise from zero has a direction but no percentage. Also
     * `null` while [hasCountedDays] is false.
     */
    val trendPercent: Double? = 0.0,
    /**
     * Whether a comparable previous period exists at all. `false` when the
     * statistics floor cuts it off; the trend row is then left out, because "no
     * change" would claim a comparison nobody made. iOS decides the same way.
     */
    val hasBaseline: Boolean = true,
    /**
     * Whether the period on screen holds a day that counts. `false` on the first day
     * of a month or year until something with alcohol is logged, and while the
     * statistics start lies ahead; the daily average and the trend row then show a
     * dash, because there is no average yet. iOS decides the same way.
     */
    val hasCountedDays: Boolean = true,
    /**
     * Direction of [avgPerDay] versus the previous period's per-day average
     * (FLAT when equal at 0.1 g or there is nothing to compare). Drives the trend
     * arrow/colour; see [Trend].
     */
    val trend: Trend = Trend.FLAT,
    // Derived from AppSettings, not restated: this seed is what the screen shows
    // for the instant before the first real emission, and a literal here would
    // drift from the shipped defaults unnoticed.
    val limitInfo: LimitInfo = AlcoholCalculator.getLimitInfo(AppSettings()),
    /** Grams of alcohol consumed per category in the selected period. */
    val categoryBreakdown: Map<DrinkCategory, Double> = emptyMap(),
    /** Average grams per day in each of eight 3-hour buckets (0–3, 3–6 … 21–24). */
    val hourBucketAverages: List<Double> = List(8) { 0.0 },
    /** ISO weekday numbers (1=Mon..7=Sun) in display order (locale's first weekday first). */
    val weekdayOrder: List<Int> = emptyList(),
    /** Average grams per weekday in [weekdayOrder] order; null = weekday never a drink day. */
    val weekdayAverages: List<Double?> = emptyList(),
    // Defaults for the export date-range dialog (CSV/PDF export lives on this
    // screen). `today` is the logical current day; `statsFromDate`
    // is the configured statistics-start floor (empty when unset); `periodFrom`
    // is the first day the visible period actually covers (after that floor) —
    // the dialog's fallback start when no floor is configured, so the offered
    // range is the period on screen rather than a single day. iOS pre-fills
    // from `StatsModel.state.from` the same way.
    val today: String = "",
    val statsFromDate: String = "",
    val periodFrom: String = "",
    /**
     * The last day the visible period covers. The current period ends today; a
     * past one ends on its own last day (see StatsWindows.window). Together with
     * [periodFrom] this is what the screen's period label spells out — without it
     * an offset screen shows figures without saying what they are about.
     */
    val periodTo: String = "",
    /** Whole periods back from the current one; 0 while the screen shows today. */
    val periodOffset: Int = 0,
    /**
     * Whether a step further into the past has anything to show, and whether a
     * step towards today is possible at all.
     *
     * Computed here, not in the view: the answer needs the statistics floor, the
     * logged days and the period, all of which meet in this flow. The view only
     * asks, so the two arrows cannot disagree with the model about the edges.
     */
    val canGoEarlier: Boolean = false,
    val canGoLater: Boolean = false,
)

/**
 * One-shot request to print a PDF report, emitted by [StatsViewModel.exportPdf].
 *
 * Carries the fully rendered report [html] (see [de.godisch.potillus.util.PdfReportBuilder])
 * and the [jobName] used for the print job. The screen consumes it once, opens the
 * system print dialog via [de.godisch.potillus.util.WebViewPdfPrinter], then calls
 * [StatsViewModel.clearPrintRequest].
 */
@AndroidIoBound
data class PdfPrintRequest(
    val html: String,
    val jobName: String,
)

@OptIn(ExperimentalCoroutinesApi::class)
class StatsViewModel(
    private val entryRepo: IEntryRepository,
    private val drinkRepo: IDrinkRepository,
    private val prefs: IAppPreferences,
    // Injected for CSV/PDF export (data export lives with the statistics view).
    // appContext is the Application context (safe to hold in a ViewModel — see the
    // SettingsViewModel KDoc); getString localises export status messages.
    private val appContext: Context,
    private val getString: StringProvider,
) : ViewModel() {

    // MONTH is the default: on first open it gives a meaningful overview without
    // the user having to switch away from a too-narrow week view. WEEK and YEAR
    // remain available via the period selector in the statistics screen.
    private val _period = MutableStateFlow(StatsPeriod.MONTH)

    /**
     * How many whole periods back the screen is showing; 0 is the current one.
     *
     * A second dimension beside [_period], not a replacement: the period says how
     * long a window is, the offset says which one. Both feed [StatsWindows.window],
     * and everything the screen shows follows from what comes back — the figures,
     * the streaks, the trend baseline, the categories and the chart. A chart over
     * March beside figures over July would be a defect, not a feature.
     */
    private val _offset = MutableStateFlow(0)

    // ── Export (CSV / PDF) ────────────────────────────────────────────────
    // Data export belongs with the
    // statistics it exports. Backup (JSON) import/export stays in Settings.
    // Exposed as independent flows (not folded into StatsUiState) so the heavy
    // stats combine/flatMapLatest pipeline below is left untouched.
    private val _exportStatus = MutableStateFlow<ExportStatus?>(null)
    val exportStatus: StateFlow<ExportStatus?> = _exportStatus.asStateFlow()

    /** Set after a successful export so the screen can open a share sheet once. */
    private val _shareTarget = MutableStateFlow<ExportResult?>(null)
    val shareTarget: StateFlow<ExportResult?> = _shareTarget.asStateFlow()

    /** Clears the outcome of an export after the screen has dealt with it. */
    fun clearExportStatus() {
        _exportStatus.value = null
    }

    /** Clears the pending share target after the chooser has been shown. */
    fun clearShareTarget() {
        _shareTarget.value = null
    }

    // ── PDF print request (one-shot) ──────────────────────────────────────
    // The PDF report is rendered to HTML here and then handed to the screen,
    // which loads it into a WebView and opens the system print dialog. Unlike CSV/JSON,
    // the PDF path does NOT write a file itself and therefore sets no [shareTarget]:
    // the system print UI owns saving/sharing.
    private val _printRequest = MutableStateFlow<PdfPrintRequest?>(null)
    val printRequest: StateFlow<PdfPrintRequest?> = _printRequest.asStateFlow()

    /** Clears the pending print request after the screen has opened the print dialog. */
    fun clearPrintRequest() {
        _printRequest.value = null
    }

    /**
     * Reports via [exportStatus] that the device opened no print dialog.
     *
     * The dialog is opened by the screen, after [exportPdf] has done its part, so the
     * failure comes back through this function. [cause] is shown inside the localized
     * `export_error` frame, technical and in English like every other export failure.
     */
    fun printFailed(cause: Exception) {
        _exportStatus.value = ExportStatus.Err(str(R.string.export_error, "$cause"))
    }

    /**
     * Exports entries within the given inclusive date range as a CSV file in
     * shared storage and, on success, sets [shareTarget] so the screen can offer
     * a share sheet. Errors and the result file name are reported via
     * [exportStatus].
     *
     * @param from Start date inclusive ("YYYY-MM-DD").
     * @param to   End date inclusive ("YYYY-MM-DD").
     */
    @AndroidIoBound
    fun exportCsv(from: String, to: String) {
        viewModelScope.launch {
            // Delegate the date filter to SQLite via getInRange() so the
            // index on logicalDate is used instead of loading all rows into memory.
            val entries = entryRepo.getInRange(from, to)
            if (entries.isEmpty()) {
                _exportStatus.value = ExportStatus.Err(str(R.string.export_no_entries))
                return@launch
            }
            val drinks = drinkRepo.drinks.first()
            // Wrap the Application context so the CSV column headers resolve in
            // the per-app language on ALL supported API levels: on API 30–32 the
            // raw appContext keeps the SYSTEM locale (see perAppLocalizedContext).
            // Captured before withContext because AppCompatDelegate's stored
            // locale list is conventionally accessed from the main thread.
            val exportContext = appContext.perAppLocalizedContext()
            // CSV building + MediaStore writes are blocking I/O, so they
            // must not run on the Main dispatcher.
            val outcome = withContext(Dispatchers.IO) {
                CsvExporter.export(exportContext, entries, drinks)
            }
            val written = outcome.getOrNull()
            _exportStatus.value = if (written != null) {
                _shareTarget.value = written
                ExportStatus.Done(written.fileName)
            } else {
                // The reason, not just the fact: `export` carries WHY it failed.
                // The detail stays technical and English by design — it exists to
                // be quoted into a bug report — while the sentence around it
                // follows the in-app language.
                ExportStatus.Err(str(R.string.export_error, "${outcome.exceptionOrNull()}"))
            }
        }
    }

    /**
     * Renders entries within the given inclusive date range into the HTML report
     * and emits a [printRequest] so the screen can open the system print dialog
     * ("Save as PDF" or a real printer). Errors are reported via [exportStatus].
     *
     * @param from Start date inclusive ("YYYY-MM-DD").
     * @param to   End date inclusive ("YYYY-MM-DD").
     */
    @AndroidIoBound
    fun exportPdf(from: String, to: String) {
        viewModelScope.launch {
            val settings = prefs.settingsFlow.first()
            // Read from the lead-in on: the report counts the rolling limits like the
            // Statistics screen, and its first days' windows reach back that far.
            val (leadIn, entries) = entryRepo
                .getInRange(StatsWindows.leadInFrom(from, settings.statsFromDate), to)
                .partition { it.logicalDate < from }
            if (entries.isEmpty()) {
                _exportStatus.value = ExportStatus.Err(str(R.string.export_no_entries))
                return@launch
            }
            // Today alone, before the first alcohol of the day: no day is over yet,
            // and a report has nothing to state.
            val today = DayResolver.today(settings.dayChangeHour, settings.dayChangeMinute)
            if (PdfReportData.reportingWindow(entries, from, to, today) == null) {
                _exportStatus.value = ExportStatus.Err(str(R.string.no_data))
                return@launch
            }
            val drinks = drinkRepo.drinks.first()
            val jobName = PdfReportBuilder.jobName(Instant.now())
            // Same per-app-locale wrapping as in exportCsv: every label, date and
            // number format of the report is resolved from this context.
            val reportContext = appContext.perAppLocalizedContext()
            // HTML assembly (template fill) is CPU work, not UI work → off the main thread.
            // BOTH range bounds are forwarded. `to` anchors the abstinence streaks
            // of a HISTORICAL report at the period end instead of the real today, and
            // the pair makes the report's denominators the window the user picked here
            // rather than the span of the entries the query happened to return (see the
            // reporting-window block in PdfReportData).
            val rendered = withContext(Dispatchers.Default) {
                runCatching {
                    PdfReportBuilder.buildHtml(
                        reportContext,
                        entries,
                        drinks,
                        settings,
                        periodStart = from,
                        periodEnd = to,
                        leadIn = leadIn,
                    )
                }
            }
            val html = rendered.getOrNull()
            if (html != null) {
                _printRequest.value = PdfPrintRequest(html, jobName)
            } else {
                // The throwable is kept and shown inside the localized
                // `export_error` frame, technical detail and all: without it the
                // screen could only say THAT the report failed.
                _exportStatus.value =
                    ExportStatus.Err(str(R.string.export_error, "${rendered.exceptionOrNull()}"))
            }
        }
    }

    /** Localises a string resource via the injected [StringProvider]. */
    private fun str(@StringRes id: Int, vararg args: Any): String = getString(id, *args)

    /**
     * Intermediate value that bridges the outer `combine` and the downstream `flatMapLatest`
     * in [uiState].
     *
     * WHY a named data class instead of [Triple]?
     *   Named properties are more readable and refactoring-safe: positional
     *   `.first`/`.second`/`.third` give no hint about which value is which, and
     *   a fourth value would not fit. The same rationale that motivated
     *   [CalendarParams] applies here.
     *
     * WHY a private nested class (not file-level)?
     *   [StatsParams] is an implementation detail of [StatsViewModel] and has no meaning
     *   outside it. Nesting it keeps the declaration close to the only site that uses it.
     */
    private data class StatsParams(
        val period: StatsPeriod,
        /** Whole periods back from the current one; see [_offset]. */
        val offset: Int,
        val settings: AppSettings,
        /**
         * Every logical date with an entry, alcohol-free days included. Answers
         * how far the period navigation may page back: a day the user logged a
         * 0.0 % beer on is a day worth reaching.
         */
        val allDates: List<String>,
        /**
         * The subset of [allDates] on which alcohol was consumed (see
         * [AlcoholCalculator.isDrinkDay]). The abstinence streaks read this one:
         * an alcohol-free day does not interrupt them.
         */
        val drinkDates: List<String>,
        /**
         * The logical day the period bounds are anchored to. Carried INSIDE the
         * params — and therefore part of their equality — so the pipeline
         * restarts when the day rolls over while the screen stays subscribed:
         * the [ticker] below re-emits the params once per minute and
         * `distinctUntilChanged` drops every tick on which nothing (including
         * this day string) actually changed. Without it, the WEEK/MONTH/YEAR
         * windows would stay pinned to the previous day across the configured
         * day-change time until a new entry or settings edit happens to restart
         * the chain.
         */
        val today: String,
    )

    /**
     * Emits [Unit] immediately, then once per minute — the impulse that lets
     * [uiState] notice the logical-day rollover (see [StatsParams.today]). The
     * interval matches the one-minute resolution of the day-change setting.
     */
    private val ticker: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(60_000L)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<StatsUiState> = combine(
        _period,
        _offset,
        prefs.settingsFlow,
        // Paired before the outer combine because the typed `combine` overloads
        // stop at five sources and the ticker holds the fifth slot. Both queries
        // are cheap date-only reads over the same table and change together, so
        // pairing them costs nothing and keeps the two lists in one emission.
        combine(entryRepo.getAllDatesFlow(), entryRepo.getDrinkDatesFlow()) { all, drink -> all to drink },
        ticker,
    ) { period, offset, settings, dates, _ ->
        StatsParams(
            period,
            offset,
            settings,
            allDates = dates.first,
            drinkDates = dates.second,
            today = DayResolver.today(settings.dayChangeHour, settings.dayChangeMinute),
        )
    }.distinctUntilChanged().flatMapLatest { params ->
        val (period, offset, settings, allDates, drinkDates, today) = params
        val limitInfo = AlcoholCalculator.getLimitInfo(settings)
        val fmt = DayResolver.DATE_FORMATTER

        // The period's days, the adjacent baseline, and the user's statistics-start
        // floor raised over both. All of it lives in StatsWindows — see
        // domain/StatsWindow.kt for the three periods, the equal-length rule and
        // what the floor does — and is pinned against the iOS port by
        // test-vectors/stats-window.json.
        //
        // The null branch is unreachable in practice: `today` comes from
        // DayResolver.today(), which formats a LocalDate. Seeding the not-yet-
        // computed state rather than throwing keeps an impossible input from
        // taking the screen down.
        val statsFloor = settings.statsFromDate
        // How far back the user may go: the period holding the earliest day that
        // counts. That is the floor when one is set, and otherwise the oldest
        // entry — going further would only produce empty windows. With no history
        // and no floor the ceiling is 0, so the screen cannot leave today.
        val earliestDay = statsFloor.ifEmpty { allDates.minOrNull() ?: today }
        val maxOffset = StatsWindows.offsetOf(period, today, earliestDay)
        // Clamped here rather than trusted: the ceiling moves when the floor, the
        // period or the set of logged days changes, and the offset held in _offset
        // may predate that move.
        val effectiveOffset = offset.coerceIn(0, maxOffset)
        val window = StatsWindows.window(period, today, effectiveOffset)?.let {
            StatsWindows.applyingFloor(it, statsFloor)
        } ?: return@flatMapLatest flowOf(StatsUiState(period = period))

        val to = window.to
        val prevTo = window.previousTo
        val effectiveFrom = window.from
        // Drink days only: a day spent on alcohol-free drinks leaves an abstinence
        // streak running (AlcoholCalculator.isDrinkDay). `allDates` above answers a
        // different question and stays with the navigation ceiling. The floor is
        // applied by DayResolver itself (it takes `statsFloor`), not here.
        val streakDates = drinkDates

        // The clipped baseline start. With only the current period clipped, the trend
        // would compare against days the user has excluded — contradicting the
        // setting's documented contract ("Entries before this date are ignored in all
        // statistics", R.string.stats_from_desc). When the floor lies past prevTo the
        // range is inverted, Room returns no rows, prevDays computes ≤ 0, and the
        // trend degrades to FLAT / 0 % exactly like the no-history case.
        // `window.hasBaseline` names that condition.
        val effectivePrevFrom = window.previousFrom
        // The first days' trailing 7-day windows reach back past the period. The
        // query starts there; only the limit counts below look at the extra days.
        val leadInFrom = StatsWindows.leadInFrom(effectiveFrom, statsFloor)

        combine(
            entryRepo.getDailySummaries(leadInFrom, to),
            entryRepo.getDailySummaries(effectivePrevFrom, prevTo),
            entryRepo.getEntriesForPeriod(effectiveFrom, to),
            drinkRepo.drinks,
        ) { currentWithLeadIn, previous, periodEntries, drinks ->
            // The period itself. Every figure but the limit counts reads this list.
            val current = currentWithLeadIn.filter { it.date >= effectiveFrom }
            val totalGrams = current.sumOf { it.totalGrams }
            // Drink days in the period, INCLUDING today if a drink was logged today
            // (the daily-summary query is inclusive of `to`, which equals today).
            // Counted through AlcoholCalculator.isDrinkDay, not through the presence
            // of a summary row: the query returns a row for every day that holds an
            // entry, and a day of alcohol-free drinks holds entries worth 0.0 g.
            val drinkDays = AlcoholCalculator.drinkDates(current).size

            // Effective period length for the per-day rate and the abstinent-day count.
            //
            // Today is in superposition until it resolves: logging a drink today makes
            // it a confirmed DRINK day, so it joins the period immediately (with the
            // amount consumed so far). With no drink yet, today stays out until it
            // finishes. This is the app-wide per-day rule, centralised in
            // DayResolver and shared with the Today card and the chart's current
            // bucket so all three agree. It also returns 0 for an empty/inverted
            // range (effectiveFrom > to), avoiding a divide-by-zero.
            //
            // THE RULE IS ABOUT TODAY, NOT ABOUT THE WINDOW'S LAST DAY. `to` is the
            // end of the window ON SCREEN, which equals today only at offset 0;
            // stepping back a period makes it the last day of a finished month, and
            // handing THAT to the superposition rule dropped it from the count.
            // `windowDays` takes both and decides (see DayResolver.windowDays).
            val windowEndsToday = to == today
            val todayIsDrinkDay = windowEndsToday &&
                current.any { it.date == to && AlcoholCalculator.isDrinkDay(it.totalGrams) }
            val effectivePeriodDays = DayResolver.windowDays(effectiveFrom, to, today, todayIsDrinkDay)

            // Both aggregations below come from the domain (StatsAggregator, the
            // twin of the iOS kit's, pinned by test-vectors/stats-aggregator.json).
            val categoryBreakdown = StatsAggregator.categoryBreakdown(periodEntries, drinks)

            // Eight 3-hour buckets as average grams per day, so the bars sum to the
            // period's average grams/day. The clock hour is the one the drink was
            // logged at, in its own frame (see StatsAggregator).
            val hourBucketAverages = StatsAggregator.hourBucketAverages(periodEntries, effectivePeriodDays)

            // Weekday profile: average grams on each weekday, rotated so the first
            // column is the DEVICE locale's first weekday; the PDF report orders its
            // columns by the report's locale instead (see PdfReportData). Computed
            // from the daily summaries (one total per day).
            val weekStartIso = DayResolver.firstDayOfWeekIso()
            val weekdayOrder = WeekdayProfile.order(weekStartIso)
            val weekdayAverages = WeekdayProfile.averages(
                current,
                effectiveFrom,
                to,
                weekStartIso,
                inProgressDay = today.takeIf { windowEndsToday },
            )

            // All three limits are evaluated together over the period's days.
            // Daily is a per-day check; the gram and drink-day limits use a gliding
            // 7-day window (see AlcoholCalculator.countLimitViolations), hence the
            // lead-in: its days fill the windows and are not counted.
            val violations = AlcoholCalculator.countLimitViolations(
                summaries = currentWithLeadIn,
                dailyLimitGrams = limitInfo.limitGrams,
                weeklyLimitGrams = limitInfo.weeklyLimitGrams,
                maxDrinkDaysPerWeek = limitInfo.maxDrinkDaysPerWeek,
                countFrom = effectiveFrom,
            )

            // Consumption-over-time chart series. WEEK/MONTH show one bar per day;
            // YEAR aggregates into monthly buckets (≤ 12 bars), so a year reads as
            // one bar per calendar month rather than ~52 weekly bars. The series
            // spans the full period [effectiveFrom, to], so abstinent days appear as
            // zero buckets (rendered as a green tick) on a real time axis.
            //
            // NOTE: this is the ON-SCREEN granularity only. The PDF export picks its
            // own granularity from the chosen span via
            // ChartBucketing.granularityForSpan() (a one-year span there stays
            // WEEKLY, i.e. ~52 bars); the two are intentionally independent.
            val chartGranularity =
                if (period == StatsPeriod.YEAR) ChartGranularity.MONTHLY else ChartGranularity.DAILY
            // inProgressDay is the REAL logical day or nothing: a window that ends
            // in the past holds no running day, and naming its last day here left
            // that day without its abstinence tick and out of its bucket's divisor.
            val chartBuckets = ChartBucketing.bucketize(
                current,
                effectiveFrom,
                to,
                chartGranularity,
                inProgressDay = today.takeIf { windowEndsToday },
            )

            // Trend vs the previous period, on a PER-DAY-AVERAGE basis (never totals)
            // so an in-progress period compares fairly against a full previous one.
            // The current average already uses the superposition rule (effective
            // days); the previous period is complete, so it is divided by its full
            // CLIPPED day count [effectivePrevFrom, prevTo] — the same statistics-
            // start clipping its query uses above, so sum and divisor always cover
            // the identical span. When the floor lies after prevTo the range is
            // inverted, prevDays comes out ≤ 0, and the trend degrades to FLAT
            // (see the effectivePrevFrom derivation above). The other way to FLAT
            // besides equality is a current period without a day that counts. A
            // previous period that exists but was dry is a baseline, and a rise
            // from it is UP.
            val avgPerDay = if (effectivePeriodDays > 0) totalGrams / effectivePeriodDays else 0.0
            val prevSum = previous.sumOf { it.totalGrams }
            val prevDays = (
                DayResolver.parseDate(prevTo).toEpochDay() -
                    DayResolver.parseDate(effectivePrevFrom).toEpochDay() + 1
                ).toInt()
            val prevAvgPerDay = if (prevDays > 0) prevSum / prevDays else 0.0
            val hasBaseline = prevDays > 0
            val hasCountedDays = effectivePeriodDays > 0
            val trend = Trend.of(
                currentAvg = avgPerDay,
                currentDays = effectivePeriodDays,
                prevAvg = prevAvgPerDay,
                hasBaseline = hasBaseline,
            )

            StatsUiState(
                period = period,
                chartBuckets = chartBuckets,
                chartGranularity = chartGranularity,
                totalGrams = totalGrams,
                avgPerDay = avgPerDay,
                avgPerDrinkDay = if (drinkDays > 0) totalGrams / drinkDays else 0.0,
                hasDrinkDays = drinkDays > 0,
                daysOverDailyLimit = violations.daysOverDailyLimit,
                daysOverWeeklyLimit = violations.daysOverWeeklyLimit,
                daysOverDrinkDayLimit = violations.daysOverDrinkDayLimit,
                abstinentDays = (effectivePeriodDays - drinkDays).coerceAtLeast(0),
                // Pass statsFloor so the streak starts at the recording-start date
                // when there are no drink entries yet (implicit abstinence assumption).
                currentStreak = DayResolver.computeCurrentAbstinence(streakDates, today, statsFloor),
                longestStreak = DayResolver.computeLongestAbstinence(streakDates, today, statsFloor),
                trendPercent = if (hasCountedDays) computeTrend(avgPerDay, prevAvgPerDay) else null,
                hasBaseline = hasBaseline,
                hasCountedDays = hasCountedDays,
                trend = trend,
                limitInfo = limitInfo,
                categoryBreakdown = categoryBreakdown,
                hourBucketAverages = hourBucketAverages,
                weekdayOrder = weekdayOrder,
                weekdayAverages = weekdayAverages,
                today = today,
                statsFromDate = statsFloor,
                periodFrom = effectiveFrom,
                periodTo = to,
                periodOffset = effectiveOffset,
                // The clamped offset decides both edges, so the arrows cannot offer
                // a step the window would refuse.
                canGoEarlier = effectiveOffset < maxOffset,
                canGoLater = effectiveOffset > 0,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StatsUiState())

    /**
     * Selects the statistics aggregation period [p] (week / month / year …).
     *
     * The offset returns to the current period. "Three periods back" means
     * something else for weeks than for years, so carrying the number across a
     * change of period would land the user somewhere they did not ask for.
     */
    fun setPeriod(p: StatsPeriod) {
        _period.value = p
        _offset.value = 0
    }

    /**
     * Moves the shown period by [delta] steps: positive into the past, negative
     * towards today.
     *
     * The lower bound is enforced here, the upper one downstream where the
     * earliest countable day is known (see `maxOffset` in [uiState]) — that value
     * depends on the settings and the logged days, neither of which this function
     * has in hand. Overshooting therefore lands on the boundary rather than out
     * of range, and the screen shows the edge period.
     */
    fun shiftPeriod(delta: Int) {
        _offset.value = (_offset.value + delta).coerceAtLeast(0)
    }

    /**
     * Returns to the current period.
     *
     * Called when the screen is entered anew, so returning to Statistics from
     * another screen starts at today. A rotation must NOT call this: it is the
     * same screen, and the user's place in it should survive (the caller tells the
     * two apart with a saved marker; see StatsScreen).
     */
    fun resetToCurrentPeriod() {
        _offset.value = 0
    }

    /**
     * Returns the percentage change from [previous] to [current].
     *
     * Guards against division by zero. From nothing to nothing is no change, 0 %;
     * from nothing to something has no percentage, and 0 % beside an upward arrow
     * would contradict it.
     *
     * @param current  The current period's value.
     * @param previous The preceding period's value (the baseline).
     * @return Signed percentage change, or `null` when there is none to state.
     */
    private fun computeTrend(current: Double, previous: Double): Double? {
        if (previous <= 0) return if (current > 0) null else 0.0
        return ((current - previous) / previous) * 100.0
    }
}
