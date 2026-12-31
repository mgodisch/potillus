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
package de.godisch.potillus.util

import de.godisch.potillus.domain.AlcoholCalculator
import de.godisch.potillus.domain.ChartBucket
import de.godisch.potillus.domain.ChartBucketing
import de.godisch.potillus.domain.ChartGranularity
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.StatsAggregator
import de.godisch.potillus.domain.WeekdayProfile
import de.godisch.potillus.domain.model.AppSettings
import de.godisch.potillus.domain.model.ConsumptionEntry
import de.godisch.potillus.domain.model.DaySummary
import de.godisch.potillus.domain.model.DrinkCategory
import de.godisch.potillus.domain.model.DrinkDefinition
import de.godisch.potillus.domain.model.LimitInfo
import de.godisch.potillus.domain.model.LimitViolations
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale

// =============================================================================
// PdfReportData – the report's numbers, computed with NO Android dependencies
// =============================================================================
//
// SEPARATION OF CONCERNS:
//   • PdfReportData (this file) computes WHAT the report says — every KPI,
//     monthly aggregate, category share, time-of-day figure and streak. It is a
//     plain Kotlin object with no Context, no Canvas, no WebView, and no string
//     resources, so it can be unit-tested on the JVM (see PdfReportDataTest).
//   • PdfReportBuilder turns this data into HOW the report looks by resolving
//     localised labels, formatting numbers, and filling the HTML/CSS template.
//   • WebViewPdfPrinter turns that HTML into a PDF via the system print dialog.
//
//   The arithmetic here is intentionally identical to the figures the on-screen
//   Statistics view shows (it reuses AlcoholCalculator and DayResolver), so the
//   PDF and the app never disagree.
// =============================================================================

/**
 * Per-month aggregate for the monthly table and the trend chart.
 *
 * @param monthKey  "YYYY-MM" sort key (e.g. "2026-01").
 * @param drinkDays Number of distinct drink days in the month (within the period).
 * @param totalGrams Sum of pure-alcohol grams for the month.
 * @param avgPerCalendarDay Total grams divided by [effectiveDays] (NOT by drink
 *                  days), matching the on-screen monthly average.
 * @param daysOverDailyLimit Count of drink days whose own total exceeds the daily limit.
 */
data class MonthStat(
    val monthKey: String,
    val drinkDays: Int,
    val totalGrams: Double,
    val avgPerCalendarDay: Double,
    val daysOverDailyLimit: Int,
    /**
     * This month's calendar days INSIDE the reporting period — the divisor behind
     * [avgPerCalendarDay]. Carried rather than recomputed because [MonthRollup]
     * needs it: a summary row's average is the summed grams over the summed days,
     * and averaging the averages of a 31-day and a 3-day month is not that.
     */
    val effectiveDays: Int,
    /**
     * For a summary row, the FIRST month it stands for; `null` for a single month.
     *
     * The report prints the row as a span, `"Jan 2025 – Jun 2025"`, from this and
     * [monthKey]. No new label: both ends go through the month formatter the
     * report already carries.
     */
    val rollupFromKey: String? = null,
)

/**
 * Caps the monthly table, so a report over a long period still fits its sheet.
 *
 * WHY A CAP AT ALL
 *   Sheet one holds the header, the key figures, the trend chart and this table,
 *   and the table is the only part that would have no upper bound: one row per
 *   calendar month, for however long the period runs. Sheet one has room for
 *   roughly eight more rows than the six a half-year report shows, so a two-year
 *   report would run off the page — and on iOS a report that outgrows its sheets
 *   loses the last one entirely (see ReportPdfPrinter's completeness check).
 *
 * WHAT IT DOES
 *   Keeps the most recent [keeping] months in full and folds everything older
 *   into one summary row at the top. Nothing is dropped: the summary carries the
 *   summed drink days, grams and over-limit days, and an average weighted by the
 *   days each month contributed.
 *
 * WHY NOT WHEN IT WOULD SAVE NOTHING
 *   Folding a single month into a summary row costs a row and buys none, and it
 *   turns a real month into a span of one. With [keeping] + 1 months or fewer the
 *   table is returned unchanged.
 */
object MonthRollup {

    /** Months shown in full. Six is a half year, which is what a reader scans. */
    const val KEEP = 6

    /**
     * Returns [months] with everything older than the last [keeping] folded into a
     * single leading summary row.
     *
     * @param months Ascending by month, as [PdfReportData.from] produces them.
     * @param keeping How many months stay in full. Returned unchanged when there
     *        are [keeping] + 1 or fewer, where a summary would fold one month into
     *        a span of one and cost a row to do it.
     * @return At most [keeping] + 1 rows, still ascending, the summary first.
     */
    fun capped(months: List<MonthStat>, keeping: Int = KEEP): List<MonthStat> {
        if (months.size <= keeping + 1) return months
        val rolled = months.dropLast(keeping)
        val grams = rolled.sumOf { it.totalGrams }
        val days = rolled.sumOf { it.effectiveDays }
        val summary = MonthStat(
            monthKey = rolled.last().monthKey,
            drinkDays = rolled.sumOf { it.drinkDays },
            totalGrams = grams,
            avgPerCalendarDay = if (days > 0) grams / days else 0.0,
            daysOverDailyLimit = rolled.sumOf { it.daysOverDailyLimit },
            effectiveDays = days,
            rollupFromKey = rolled.first().monthKey,
        )
        return listOf(summary) + months.takeLast(keeping)
    }
}

/**
 * One category's contribution to total consumption.
 *
 * @param categoryName The [de.godisch.potillus.domain.model.DrinkCategory] enum
 *                     name ("BEER", "WINE", …); the display label is resolved later.
 * @param grams        Pure-alcohol grams attributed to this category.
 * @param percent      Share of the period total in whole percent, by
 *                     [StatsAggregator.wholePercents]: the shares sum to 100.
 */
data class CategoryStat(
    val categoryName: String,
    val grams: Double,
    val percent: Int,
)

/**
 * The complete, presentation-free dataset for one PDF report.
 *
 * Every field is a primitive, a domain value object, or a list thereof — never a
 * formatted string and never a localised label. Formatting and localisation are
 * the [PdfReportBuilder]'s job.
 */
data class PdfReportData(
    // ── Period & configuration ───────────────────────────────────────────────
    /**
     * Inclusive first day of the reported period, and the one the header prints.
     *
     * The window the caller asked for when it passed both bounds to [from];
     * otherwise the first day that carries an entry. It is not necessarily a day
     * with entries: a period may open on dry days, and they belong in it.
     */
    val firstDate: String,
    /**
     * Inclusive last day of the reported period. Set like [firstDate], except
     * that a window ending on the running day ends on the day before it until
     * that day has seen alcohol — see the reporting-window block in [from].
     */
    val lastDate: String,
    /** Calendar days in `[firstDate, lastDate]`, inclusive. The denominator. */
    val totalDays: Int,
    val limitInfo: LimitInfo,
    val weightKg: Double,

    // ── Headline KPIs ─────────────────────────────────────────────────────────
    val totalGrams: Double,
    val avgPerDay: Double,
    val avgPerDrinkDay: Double,
    val drinkDays: Int,
    val abstinentDays: Int,
    val violations: LimitViolations,
    val bingeDays: Int,

    // ── Medians (robust companions to the headline mean KPIs) ───────────────────
    /** Median of the per-calendar-day grams over the whole period (abstinent days count as 0 g). */
    val medianPerDay: Double,
    /** Median of the per-drink-day grams over the drink days only. */
    val medianPerDrinkDay: Double,
    /**
     * Mean number of drink days per calendar month. A month the period covers only in
     * part counts by the part it covers: 3 of 30 days are a tenth of a month. Taken
     * over every single month, not over the rows of [months]: the leading row there
     * can stand for several months at once (see [MonthRollup]).
     */
    val avgDrinkDaysPerMonth: Double,
    /**
     * Median number of drink days per calendar month, over the same months as the mean.
     * A partial month enters with its drink days projected onto its full length, and
     * weighs as much as the part the period covers.
     */
    val medianDrinkDaysPerMonth: Double,
    /** Highest single-day pure-alcohol total (g) over the period. */
    val maxPerDay: Double,
    /**
     * Highest pure-alcohol total (g) in any 7 consecutive calendar days that end on a
     * drink day of the period. The first windows reach back before it, as they do for
     * the days over the 7-day limit: the figure exceeds that limit exactly when such
     * days exist.
     */
    val maxPer7Days: Double,

    // ── Monthly breakdown & trend ──────────────────────────────────────────────
    /**
     * The rows of the monthly table, ascending by [MonthStat.monthKey] and capped by
     * [MonthRollup]. A figure about single months must not be derived from it. The
     * trend chart is shown only when ≥ 2.
     */
    val months: List<MonthStat>,

    /**
     * Continuous, gap-free consumption series over [firstDate]..[lastDate] for the
     * report's time-axis chart. Abstinent days appear as zero buckets. Granularity
     * is chosen by [ChartBucketing.granularityForSpan] from the span length.
     */
    val chartBuckets: List<ChartBucket>,

    /** Bucket width of [chartBuckets]; drives the chart's axis-label format. */
    val chartGranularity: ChartGranularity,

    // ── Category breakdown ──────────────────────────────────────────────────────
    /** Descending by grams. */
    val categories: List<CategoryStat>,

    // ── Time-of-day pattern ─────────────────────────────────────────────────────
    /**
     * Pure-alcohol grams consumed in each hour-of-day bucket, indexed 0..23
     * (the list always has exactly 24 entries). This drives the report's 24-bar
     * time-of-day chart. Hours with no consumption are 0.0.
     */
    val hourlyGrams: List<Double>,

    // ── Weekday profile ────────────────────────────────────────────────────────
    /**
     * ISO weekday numbers (1 = Mon … 7 = Sun) in display order, rotated so the
     * first entry is the locale's first weekday (see [de.godisch.potillus.domain.DayResolver.firstDayOfWeekIso]).
     * Pairs index-for-index with
     * [weekdayAverages].
     */
    val weekdayOrder: List<Int>,
    /**
     * Average grams on each weekday in [weekdayOrder] order. `null` means the
     * weekday never occurred as a drink day in the period (rendered as "–").
     */
    val weekdayAverages: List<Double?>,

    // ── Abstinence streaks ──────────────────────────────────────────────────────
    val longestAbstinence: Int,
    val currentAbstinence: Int,
) {
    companion object {

        /** Daily-life convenience: the binge threshold lives on AlcoholCalculator. */
        val bingeThreshold: Double get() = AlcoholCalculator.BINGE_THRESHOLD

        /**
         * The inclusive period the report covers as (first, last), or `null` when no
         * day of the chosen range is over yet.
         *
         * WHAT THE TWO DATES MEAN, AND WHY THEY ARE NOT THE ENTRY SPAN.
         *   Every denominator in this file — totalDays, abstinentDays, the
         *   per-day series behind the medians and the rolling peak, the clipped
         *   first/last month, the chart's time axis — is derived from these two
         *   dates, and the report prints them as its period. Deriving them from
         *   the entries would answer a question nobody asked: someone who
         *   exports July and drank from the 10th to the 20th would get a report
         *   over 11 days, with no abstinent days and a g/day figure divided by
         *   11, while the Statistics screen divides the same July by 31.
         *
         *   The window therefore applies when the caller passes BOTH bounds.
         *   A caller that passes neither (or only periodEnd, as a historical
         *   streak anchor) gets the entry span, which is what the shared
         *   vectors pin.
         *
         * THE LAST DAY. A window ending today ends on a day that is still
         *   running, and an unfinished day must not be divided by: it would
         *   deflate the average and be counted as abstinent before it has had
         *   the chance to become anything. This is the same rule
         *   [DayResolver.windowDays] applies for the Statistics screen — a day
         *   that has already seen alcohol counts, an empty one waits — so the
         *   report and the screen agree about today. Expressed here as a date
         *   rather than a count, because the aggregates need a bound, not a
         *   length; the two are pinned against each other in PdfReportDataTest.
         *
         * `null` is the range "today only" before the first alcohol of the day.
         *   Nothing in it can be counted, and the caller offers no report.
         *
         * @param entries     The report's entries, non-empty.
         * @param periodStart Inclusive window start, or `null`.
         * @param periodEnd   Inclusive window end, or `null`.
         * @param today       The current logical day.
         */
        fun reportingWindow(
            entries: List<ConsumptionEntry>,
            periodStart: String?,
            periodEnd: String?,
            today: String,
        ): Pair<String, String>? {
            if (periodStart == null || periodEnd == null) {
                return entries.minOf { it.logicalDate } to entries.maxOf { it.logicalDate }
            }
            val lastDayGrams = entries.filter { it.logicalDate == periodEnd }.sumOf { it.gramsAlcohol }
            val stillRunning = periodEnd == today && !AlcoholCalculator.isDrinkDay(lastDayGrams)
            val windowEnd = if (stillRunning) {
                DayResolver.formatDate(DayResolver.parseDate(periodEnd).minusDays(1))
            } else {
                periodEnd
            }
            return if (windowEnd < periodStart) null else periodStart to windowEnd
        }

        /**
         * Computes the full report dataset for [entries] in the chosen period.
         *
         * @param entries     Consumption entries for the (inclusive) date range. Must be
         *                    non-empty; the caller checks this before calling.
         * @param drinks      Drink catalogue, used to map each entry to its category.
         * @param settings    Current limits, weight and day-change configuration.
         * @param periodStart The user-chosen INCLUSIVE start of the export range
         *                    ("YYYY-MM-DD"), or `null` when the caller has no explicit
         *                    range. Together with [periodEnd] it makes the REPORTED
         *                    PERIOD the window the user asked for instead of the span
         *                    of the entries in it — see the reporting-window block
         *                    below.
         * @param periodEnd   The user-chosen INCLUSIVE end of the export range
         *                    ("YYYY-MM-DD"), or `null` when the caller has no explicit
         *                    range (the streaks then anchor at the real logical
         *                    today). Anchors the abstinence streaks — see the streak
         *                    block below for why a HISTORICAL range must not anchor at
         *                    today — and, with [periodStart], bounds the reporting
         *                    window.
         * @param leadIn      Entries of the six days before [periodStart], for the
         *                    trailing 7-day windows of the period's first days; see
         *                    [de.godisch.potillus.domain.StatsWindows.leadInFrom].
         *                    They enter the limit counts and [maxPer7Days] and no
         *                    other figure. Empty when the caller has no explicit range.
         * @return A fully computed [PdfReportData].
         * @throws IllegalArgumentException if no day of the range is over yet; ask
         *                    [reportingWindow] first.
         */
        fun from(
            entries: List<ConsumptionEntry>,
            drinks: List<DrinkDefinition>,
            settings: AppSettings,
            periodStart: String? = null,
            periodEnd: String? = null,
            locale: Locale = Locale.getDefault(),
            leadIn: List<ConsumptionEntry> = emptyList(),
        ): PdfReportData {
            val drinkMap = drinks.associateBy { it.id }

            // Group once; reused for every per-day / per-month aggregate below.
            val byDate = entries.groupBy { it.logicalDate }

            // The real logical day. Needed twice: once by the reporting window
            // immediately below, once by the streak anchor further down.
            val today = DayResolver.today(settings.dayChangeHour, settings.dayChangeMinute)

            // The period every denominator below rests on; see [reportingWindow].
            val (firstDate, lastDate) = requireNotNull(reportingWindow(entries, periodStart, periodEnd, today)) {
                "no day of $periodStart..$periodEnd is over yet"
            }
            val limitInfo = AlcoholCalculator.getLimitInfo(settings)

            // Calendar span of the period (inclusive), used for averages and abstinent days.
            val totalDays = LocalDate.parse(firstDate)
                .datesUntil(LocalDate.parse(lastDate).plusDays(1))
                .count().toInt()

            // One summary per recorded day, built before every figure that rests on
            // it. Shared with the limit-violation counter → identical figures to the
            // Statistics screen.
            val daySummaries = byDate.map { (date, es) ->
                DaySummary(date, es.sumOf { it.gramsAlcohol }, es.size)
            }
            // The days that saw alcohol. A day of alcohol-free drinks has a summary
            // row and belongs to the reporting period, but it is not a drink day:
            // it counts as abstinent, it is not in the drink-day divisor, and it
            // does not interrupt a streak (AlcoholCalculator.isDrinkDay).
            val drinkDates = AlcoholCalculator.drinkDates(daySummaries)

            val drinkDays = drinkDates.size
            val abstinentDays = (totalDays - drinkDays).coerceAtLeast(0)
            val totalGrams = entries.sumOf { it.gramsAlcohol }
            val avgPerDay = if (totalDays > 0) totalGrams / totalDays else 0.0
            val avgPerDrink = if (drinkDays > 0) totalGrams / drinkDays else 0.0
            val leadInTotals = leadIn.groupBy { it.logicalDate }
                .mapValues { (_, es) -> es.sumOf { it.gramsAlcohol } }
            val violations = AlcoholCalculator.countLimitViolations(
                summaries = leadInTotals.map { (date, grams) -> DaySummary(date, grams, 0) } + daySummaries,
                dailyLimitGrams = limitInfo.limitGrams,
                weeklyLimitGrams = limitInfo.weeklyLimitGrams,
                maxDrinkDaysPerWeek = limitInfo.maxDrinkDaysPerWeek,
                countFrom = firstDate,
            )
            val binge = AlcoholCalculator.BINGE_THRESHOLD
            val bingeDays = byDate.count { (_, es) -> AlcoholCalculator.isOverLimit(es.sumOf { it.gramsAlcohol }, binge) }

            // ── Monthly aggregates (ascending), one per calendar month. The figures per
            //    month further down read this list; the table prints the capped one, and
            //    MonthRollup explains the cap.
            //
            //    EVERY month the period touches gets a row, including the ones that
            //    saw no drinking. Listing only the months with entries would leave a
            //    table whose rows do not add up to the period above it — a reader of a
            //    January-to-June report that skips April cannot tell an abstinent month
            //    from a missing one, while the abstinent days in the KPIs count April
            //    all along. A dry month is a statement in its own right, and in a
            //    report meant for a conversation it is often the statement that
            //    matters.
            //
            //    Period bounds as LocalDate, reused to clip partial first/last months.
            val periodStartDate = LocalDate.parse(firstDate)
            val periodEndExclusive = LocalDate.parse(lastDate).plusDays(1)
            val byMonth = byDate.entries.groupBy { it.key.substring(0, 7) } // "YYYY-MM"
            val monthKeys = generateSequence(periodStartDate.withDayOfMonth(1)) { month ->
                month.plusMonths(1).takeIf { it.isBefore(periodEndExclusive) }
            }.map { it.toString().substring(0, 7) }.toList()
            val singleMonths = monthKeys
                .map { monthKey ->
                    val days = byMonth[monthKey].orEmpty()
                    val monthStart = LocalDate.parse("$monthKey-01")
                    val monthEndExclusive = monthStart.plusMonths(1)
                    // Number of THIS month's calendar days that actually fall inside the
                    // reporting period [firstDate, lastDate]. For a partial first or last
                    // month (a "started" month) this is fewer than lengthOfMonth(); for a
                    // fully contained month it equals lengthOfMonth(). Dividing by this —
                    // rather than by the full calendar-month length — stops the not-yet-
                    // recorded tail of a started month from being silently treated as
                    // abstinent, which would deflate the g/day figure.
                    val effStart = maxOf(monthStart, periodStartDate)
                    val effEndExclusive = minOf(monthEndExclusive, periodEndExclusive)
                    val effDays = ChronoUnit.DAYS.between(effStart, effEndExclusive)
                        .toInt().coerceAtLeast(1)
                    val mGrams = days.sumOf { it.value.sumOf { e -> e.gramsAlcohol } }
                    val mOver = days.count { AlcoholCalculator.isOverLimit(it.value.sumOf { e -> e.gramsAlcohol }, limitInfo.limitGrams) }
                    MonthStat(
                        monthKey = monthKey,
                        drinkDays = days.count { (_, es) ->
                            AlcoholCalculator.isDrinkDay(es.sumOf { e -> e.gramsAlcohol })
                        },
                        totalGrams = mGrams,
                        avgPerCalendarDay = mGrams / effDays,
                        daysOverDailyLimit = mOver,
                        effectiveDays = effDays,
                    )
                }
            val months = MonthRollup.capped(singleMonths)

            // ── Category breakdown (descending by grams). Grouped by enum name; an
            //    unknown / missing drink falls back to OTHER. A category of
            //    alcohol-free drinks alone is left out, as on the Statistics screen.
            val catGrams = linkedMapOf<DrinkCategory, Double>()
            entries.forEach { e ->
                val cat = drinkMap[e.drinkId]?.category ?: DrinkCategory.OTHER
                catGrams[cat] = (catGrams[cat] ?: 0.0) + e.gramsAlcohol
            }
            val categoryPercents = StatsAggregator.wholePercents(catGrams)
            val categories = catGrams.entries
                .filter { AlcoholCalculator.isDrinkDay(it.value) }
                .sortedByDescending { it.value }
                .map { (category, g) ->
                    CategoryStat(category.name, g, categoryPercents.getValue(category))
                }

            // ── Time-of-day pattern: grams of pure alcohol per hour-of-day bucket.
            //    24 fixed buckets (0..23). Each entry's full gram amount is attributed
            //    to the local clock hour at which it was logged. This drives the report's
            //    24-bar chart, which replaced the older "share before / after 17:00" split.
            //    The hour is the one the drink was logged at, in its own frame;
            //    StatsAggregator holds the rule, shared with the Statistics screen
            //    and pinned by test-vectors/stats-aggregator.json.
            val hourlyGrams = StatsAggregator.hourlyGrams(entries)

            // ── Medians (robust companions to the mean KPIs).
            //    medianPerDay spans EVERY calendar day in the period (abstinent days
            //    contribute 0 g), mirroring avgPerDay's denominator; medianPerDrinkDay
            //    spans only the days that had entries, mirroring avgPerDrinkDay.
            val perDayTotals = buildList {
                var day = periodStartDate
                while (day.isBefore(periodEndExclusive)) {
                    add(byDate[day.toString()]?.sumOf { it.gramsAlcohol } ?: 0.0)
                    day = day.plusDays(1)
                }
            }
            // Drink days only: a 0.0 g day in this list would pull the median of the
            // drinking down to a figure no drinking day produced.
            val perDrinkDayTotals = daySummaries
                .filter { AlcoholCalculator.isDrinkDay(it.totalGrams) }
                .map { it.totalGrams }
            val medianPerDay = median(perDayTotals)
            val medianPerDrinkDay = median(perDrinkDayTotals)
            // Drink-days-per-month distribution across the calendar months in the period.
            // From `singleMonths`: the capped table's first row sums up all older months,
            // and counting it as one month would inflate both figures.
            //
            // A PARTIAL MONTH IS NOT A WHOLE ONE
            //   From 28 November to 2 January the period touches three months and covers
            //   3/30 + 1 + 2/31 = 1.16 of them. Someone who drank on each of the 36 days
            //   drank on 31 days a month; dividing by three months would claim 12.
            //   The mean therefore divides by the months covered. The median projects
            //   each month onto its full length (3 days of 3 become 30 of 30) and
            //   weighs it by the part covered, so two days in January cannot outvote
            //   the whole of December.
            val monthShares = singleMonths.map { month ->
                month.effectiveDays.toDouble() / YearMonth.parse(month.monthKey).lengthOfMonth()
            }
            val avgDrinkDaysPerMonth = if (singleMonths.isNotEmpty()) drinkDays / monthShares.sum() else 0.0
            val medianDrinkDaysPerMonth = weightedMedian(
                values = singleMonths.zip(monthShares) { month, share -> month.drinkDays / share },
                weights = monthShares,
            )

            // Peaks. maxPerDay is the single worst day; maxPer7Days is the worst
            // *rolling* window of 7 consecutive calendar days (mirrors the app's
            // 7-day limit horizon). The windows are those of the limit count above:
            // one ends on each DRINK day of the period, and the six days before the
            // period lead the series, at 0 g where nothing is recorded. A window that
            // ends on a dry day never holds more than the one that ended on the last
            // drink day before it. That one can lie before the period, and its sum
            // would then stand in red here beside a count of 0 days.
            val maxPerDay = perDayTotals.maxOrNull() ?: 0.0
            val leadDays = (1..AlcoholCalculator.WINDOW_DAYS - 1).reversed()
                .map { leadInTotals[periodStartDate.minusDays(it.toLong()).toString()] ?: 0.0 }
            val maxPer7Days = (leadDays + perDayTotals)
                .windowed(AlcoholCalculator.WINDOW_DAYS) { if (AlcoholCalculator.isDrinkDay(it.last())) it.sum() else 0.0 }
                .maxOrNull() ?: 0.0

            // ── Weekday profile, rotated to start at the locale's first weekday.
            //    The app has no configurable week start, so the column order follows
            //    the REPORT's locale (Mon-first in most of Europe, Sun-first in the
            //    US) — the same locale PdfReportBuilder uses for the column NAMES.
            //    Reading the device default here instead would put Sunday-first
            //    columns under, say, Greek headings for anyone whose device language
            //    differs from the language they picked in the app. iOS passes its
            //    report locale the same way (StatsScreenExport.swift hands
            //    `ReportData.make` the locale it also gives the renderer). The
            //    SCREENS keep the device locale on both sides.
            val ws = DayResolver.firstDayOfWeekIso(locale)
            val weekdayOrder = WeekdayProfile.order(ws)
            val weekdayAverages = WeekdayProfile.averages(daySummaries, firstDate, lastDate, ws)

            // ── Abstinence streaks (shared DayResolver logic).
            //    The anchor is passed to BOTH computations so the tail gap — the
            //    completed dry days since the last recorded drink — is included in
            //    the longest streak exactly as it is in the current streak. Without
            //    it "current abstinence" could EXCEED "longest abstinence"
            //    (impossible by definition) whenever the ongoing run is the longest
            //    one — precisely the improving-user case this report is for — and
            //    the report would disagree with the Statistics screen, against this
            //    file's "identical figures" contract (PdfReportDataTest pins it).
            //
            //    STREAK START. The start of the period the user picked is the floor
            //    for both computations, as "Statistics from" is on the Statistics
            //    screen. The dry days before the first drink are abstinent days of
            //    the report like any others — [abstinentDays] above counts them —
            //    and a period without a single drink is one run from end to end.
            //    A caller that names no period has declared no start: there
            //    [firstDate] is merely the first entry, and no run is measured
            //    from it.
            //
            //    STREAK ANCHOR for historical ranges: the export dialog lets the
            //    user pick a range that ended in the past. Anchoring such a report's
            //    streaks at the REAL today would count every day from the last
            //    in-range drink up to now as abstinent — including days outside the
            //    report on which the user did drink — so "current abstinence" would
            //    be arbitrarily inflated and "longest abstinence" could overrun the
            //    report period. The anchor is therefore clamped to the report range:
            //    for a range ending before today it is periodEnd + 1 day, which
            //    makes computeCurrentAbstinence count the completed dry days up to
            //    AND INCLUDING the (finished) last report day — i.e. "abstinence as
            //    of the period end". For a range ending today (the default export)
            //    the anchor stays the real logical today, preserving the
            //    in-progress-day semantics and the screen parity. A null periodEnd
            //    means the today anchor as well.
            //
            //    The anchor and the reporting window read the same periodEnd but
            //    ask different things of it. The window asks whether the last day
            //    is FINISHED, and drops it while it is not. The anchor asks whether
            //    the report ends in the PAST, and clamps the streaks to the period
            //    when it does. A range ending today therefore keeps the real-today
            //    anchor while the window may already have dropped that day: the
            //    streaks still count only completed dry days, so both readings
            //    agree on what a finished day is.
            val streakAnchor = if (periodEnd != null && periodEnd < today) {
                DayResolver.formatDate(DayResolver.parseDate(periodEnd).plusDays(1))
            } else {
                today
            }
            val streakStart = if (periodStart != null && periodEnd != null) periodStart else ""
            val longest = DayResolver.computeLongestAbstinence(drinkDates, streakAnchor, streakStart)
            val current = DayResolver.computeCurrentAbstinence(drinkDates, streakAnchor, streakStart)

            // Time-axis consumption series for the report chart. The span is the
            // recorded range [firstDate, lastDate]; granularity scales with its
            // length (daily → weekly → monthly) so the bar count stays readable.
            val chartGranularity = ChartBucketing.granularityForSpan(totalDays)
            val chartBuckets = ChartBucketing.bucketize(daySummaries, firstDate, lastDate, chartGranularity)

            return PdfReportData(
                firstDate = firstDate,
                lastDate = lastDate,
                totalDays = totalDays,
                limitInfo = limitInfo,
                weightKg = settings.weightKg,
                totalGrams = totalGrams,
                avgPerDay = avgPerDay,
                avgPerDrinkDay = avgPerDrink,
                drinkDays = drinkDays,
                abstinentDays = abstinentDays,
                violations = violations,
                bingeDays = bingeDays,
                medianPerDay = medianPerDay,
                medianPerDrinkDay = medianPerDrinkDay,
                avgDrinkDaysPerMonth = avgDrinkDaysPerMonth,
                medianDrinkDaysPerMonth = medianDrinkDaysPerMonth,
                maxPerDay = maxPerDay,
                maxPer7Days = maxPer7Days,
                months = months,
                chartBuckets = chartBuckets,
                chartGranularity = chartGranularity,
                categories = categories,
                hourlyGrams = hourlyGrams,
                weekdayOrder = weekdayOrder,
                weekdayAverages = weekdayAverages,
                longestAbstinence = longest,
                currentAbstinence = current,
            )
        }

        /**
         * Median (50th percentile) of [values]; 0.0 for an empty list. For an even
         * count it is the mean of the two central values. The input list is copied
         * and sorted, so the caller's list is left untouched.
         */
        private fun median(values: List<Double>): Double {
            if (values.isEmpty()) return 0.0
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) {
                sorted[mid]
            } else {
                (sorted[mid - 1] + sorted[mid]) / 2.0
            }
        }

        /**
         * The median of [values] when value `i` counts [weights]`[i]` times; 0.0 for an
         * empty list. The values are walked in ascending order while their weights add
         * up, and the median is the one at which half of the total weight is passed.
         * Where a value ends exactly on the half, it is the mean of that value and the
         * next, so equal weights give the ordinary [median].
         *
         * The weights are fractions such as 3/30 and their sums carry binary rounding,
         * hence the tolerance around the half.
         */
        private fun weightedMedian(values: List<Double>, weights: List<Double>): Double {
            val sorted = values.zip(weights).sortedBy { it.first }
            val half = weights.sum() / 2.0
            var passed = 0.0
            sorted.forEachIndexed { index, (value, weight) ->
                passed += weight
                if (passed > half + WEIGHT_EPSILON) return value
                if (passed > half - WEIGHT_EPSILON && index < sorted.lastIndex) {
                    return (value + sorted[index + 1].first) / 2.0
                }
            }
            return 0.0
        }

        /** Below any real difference: the smallest weight is one day of 31, about 0.03. */
        private const val WEIGHT_EPSILON = 1e-9
    }
}
