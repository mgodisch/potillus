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
package de.godisch.potillus.domain.model

import de.godisch.potillus.domain.AlcoholCalculator

// =============================================================================
// Models.kt – Domain model types for Libellus Potionis
// =============================================================================
//
// These are pure Kotlin data classes and enums with no Android or Room
// dependencies. They live in the domain layer, which means:
//   - ViewModels accept and return these types.
//   - Room entities (DrinkEntity, EntryEntity) are converted to/from these
//     types in the repository layer and never escape into the UI.
//   - Unit tests can instantiate these types without an Android runtime.
//
// NAMING CONVENTION:
//   Types that describe "what something is" (DrinkDefinition, ConsumptionEntry)
//   use nouns. Types that describe "a computed result" (LimitInfo, DrinkCapacity)
//   use the result noun. Enums use singular form (ThemeMode, TrafficLight).
// =============================================================================

/**
 * Beverage category used for statistics breakdowns and PDF export grouping.
 *
 * Stored in the database as the enum [name] string (e.g. "BEER") rather than
 * the ordinal integer so that reordering constants in a future version does
 * not corrupt existing data. Unknown strings are parsed defensively with
 * `runCatching { DrinkCategory.valueOf(name) }.getOrDefault(OTHER)`.
 */
enum class DrinkCategory { BEER, WINE, SPIRITS, LONGDRINK, LIQUEUR, OTHER }

/**
 * A drink template from the user's catalogue.
 *
 * Immutable value type used throughout the domain and UI layers.
 * Persisted as [de.godisch.potillus.data.db.entity.DrinkEntity]; the repository
 * layer converts between the two representations via the `internal` `toDomain` /
 * `toEntity` extension functions defined in `EntityMapping.kt`.
 *
 * @param id             Database primary key (0 = not yet persisted).
 * @param name           User-visible display name.
 * @param volumeMl       Default serving size in millilitres.
 * @param alcoholPercent Alcohol by volume (ABV) as a percentage, e.g. 5.0 for 5 %.
 * @param isPreset       `true` for built-in drinks that the user cannot delete.
 * @param isFavorite     `true` when the user has starred the drink for quick access.
 * @param category       Beverage category used for statistics breakdowns.
 */
data class DrinkDefinition(
    val id: Long = 0,
    val name: String,
    val volumeMl: Int,
    val alcoholPercent: Double,
    val isPreset: Boolean = false,
    val isFavorite: Boolean = false,
    val category: DrinkCategory = DrinkCategory.OTHER,
)

/**
 * A single recorded consumption event (denormalised for historical stability).
 *
 * WHY DENORMALISED?
 *   Fields like [drinkName], [volumeMl], and [alcoholPercent] are copied from
 *   the [DrinkDefinition] at log time. If the user later edits the drink
 *   definition, historical records are unaffected. This is the same principle
 *   as a paper receipt: it captures the facts at the time of purchase, not a
 *   live reference to a product catalogue that may change.
 *
 * Persisted as [de.godisch.potillus.data.db.entity.EntryEntity].
 *
 * @param id              Database primary key (0 = not yet persisted).
 * @param drinkId         Foreign key → [DrinkDefinition.id] (RESTRICT on delete).
 * @param drinkName       Snapshot of the drink's name at log time.
 * @param volumeMl        Actual volume consumed in ml (may differ from the
 *                        drink template's default if the user adjusted it).
 * @param alcoholPercent  ABV snapshot at log time, as a percentage.
 * @param gramsAlcohol    Pre-calculated pure-alcohol mass in grams. Stored so
 *                        that SQL SUM() queries are numerically stable without
 *                        re-deriving the value from volume × ABV on every read.
 * @param timestampMillis Unix epoch milliseconds (UTC) of the consumption event.
 * @param utcOffsetSeconds UTC offset in force where and when the drink was
 *                        logged. Together with [timestampMillis] it is the
 *                        WALL-CLOCK READING the user made, and it is the frame
 *                        both the displayed time and [logicalDate] are derived
 *                        in. Every row carries one: schema 4 backfilled the
 *                        entries written before the column existed and made it
 *                        NOT NULL (see `MIGRATION_3_4`), and an import fills it
 *                        from the device zone for a backup that predates the
 *                        field.
 * @param logicalDate     ISO-8601 "YYYY-MM-DD" DERIVED from [timestampMillis],
 *                        [utcOffsetSeconds] and the day-change time by
 *                        [de.godisch.potillus.domain.DayResolver.resolve], which
 *                        attributes a reading before the boundary to the previous
 *                        calendar day. Stored rather than recomputed on read, and
 *                        rewritten from the timestamp whenever the day-change
 *                        time moves — see the key table `logical_day_key` and
 *                        [de.godisch.potillus.data.repository.IEntryRepository.realignDays].
 * @param note            Optional free-text annotation (empty string if absent).
 */
data class ConsumptionEntry(
    val id: Long = 0,
    val drinkId: Long,
    val drinkName: String,
    val volumeMl: Int,
    val alcoholPercent: Double,
    val gramsAlcohol: Double,
    val timestampMillis: Long,
    val logicalDate: String,
    val note: String = "",
    // LAST, and without a default: the order matches `ConsumptionEntry` on the
    // Swift side, whose call sites `check-swift-argument-order.py` holds to the
    // declaration, and dropping the default is what makes the compiler point at
    // every place that leaves the frame unrecorded.
    val utcOffsetSeconds: Int,
)

/**
 * One dose of alcohol at one instant: everything the Widmark estimate needs.
 *
 * WHY NOT PASS [ConsumptionEntry] DIRECTLY?
 *   [de.godisch.potillus.domain.AlcoholCalculator.calculateBAC] reads two of its
 *   nine fields. Taking the narrow type keeps the pharmacokinetics free of the
 *   logging model — no drink name, no logical date, nothing that could tempt a
 *   later reader into resolving the estimate by day again — and it lets the
 *   shared golden vectors state a case as two numbers instead of a whole entry.
 *
 * @param timestampMillis Unix epoch milliseconds (UTC) at which it was drunk.
 * @param gramsAlcohol    Pure alcohol in grams; zero for an alcohol-free drink.
 */
data class AlcoholDose(
    val timestampMillis: Long,
    val gramsAlcohol: Double,
)

/**
 * Aggregated per-day drinking summary produced by a SQL GROUP BY query.
 *
 * Only days with at least one entry appear. A day that holds nothing but
 * alcohol-free entries is one of them and totals 0 g.
 *
 * @param date        ISO-8601 logical date ("YYYY-MM-DD").
 * @param totalGrams  SUM of [ConsumptionEntry.gramsAlcohol] for this date.
 * @param entryCount  Number of individual [ConsumptionEntry] records for this date.
 */
data class DaySummary(
    val date: String,
    val totalGrams: Double,
    val entryCount: Int,
)

/**
 * The three limit-violation day counts for a statistics period, produced by
 * [de.godisch.potillus.domain.AlcoholCalculator.countLimitViolations].
 *
 * @param daysOverDailyLimit     Days whose own total exceeds the daily gram limit.
 * @param daysOverWeeklyLimit    Consumption days whose trailing 7-day gram total
 *                               (the day itself plus the six before it) exceeds
 *                               the 7-day gram limit.
 * @param daysOverDrinkDayLimit  Consumption days whose trailing 7-day window holds
 *                               more drink days than allowed (e.g. the 6th drink
 *                               day within seven days when the limit is 5).
 */
data class LimitViolations(
    val daysOverDailyLimit: Int,
    val daysOverWeeklyLimit: Int,
    val daysOverDrinkDayLimit: Int,
)

/**
 * Application colour-scheme preference.
 *
 * - [SYSTEM] – follow the OS dark-mode toggle.
 * - [DAY]    – always use the light theme.
 * - [NIGHT]  – always use the dark theme.
 */
enum class ThemeMode { SYSTEM, DAY, NIGHT }

/**
 * The resolved set of active drinking limits.
 *
 * All three limits are always in force simultaneously: a day or a week is "within
 * limits" only when none of the three thresholds is exceeded.
 *
 * @param limitGrams           Daily pure-alcohol limit in grams.
 * @param weeklyLimitGrams     Pure-alcohol limit in grams for a gliding 7-day
 *                             window (today plus the previous six days), evaluated
 *                             continuously rather than reset on a fixed weekday.
 *                             Independent of [limitGrams] rather than derived from it.
 * @param maxDrinkDaysPerWeek  Maximum number of distinct drink days within any
 *                             7-day window (a drink day is any day with > 0 g consumed).
 */
data class LimitInfo(
    val limitGrams: Double,
    val weeklyLimitGrams: Double,
    /** Defaults to what a fresh install carries, so the value lives in one place. */
    val maxDrinkDaysPerWeek: Int = AppSettings().maxDrinkDaysPerWeek,
)

/**
 * Traffic-light capacity status for a single drink serving.
 * - [GREEN]  two or more servings still fit within the active limit.
 * - [YELLOW] exactly one serving fits (today or this week, depending on mode).
 * - [RED]    no serving fits; the limit is already reached or exceeded.
 */
enum class TrafficLight { GREEN, YELLOW, RED }

/**
 * Today's consumption snapshot used for traffic-light calculation.
 *
 * All three limits ([dailyLimitGrams], [weeklyLimitGrams], [maxDrinkDaysPerWeek])
 * are evaluated together; see [AlcoholCalculator.trafficLight].
 *
 * @param todayGrams           Grams consumed today. Used for the daily gram check
 *                             and to decide whether today already counts as a drink day.
 * @param dailyLimitGrams      Daily gram limit.
 * @param weeklyTotalGrams     Grams consumed in the trailing 7-day window (including today).
 * @param weeklyLimitGrams     Gram limit for the trailing 7-day window.
 * @param drinkDaysThisWeek    Distinct days with > 0 g in the trailing 7-day window (today
 *                             included when today already has alcohol entries).
 * @param maxDrinkDaysPerWeek  Maximum allowed drink days within the 7-day window.
 *
 * COMPUTED HELPER:
 *   [todayIsDrinkDay] – whether today already counts as a drink day, derived from
 *   [todayGrams]. The traffic-light drink-day check uses this so that a day which
 *   is already "spent" does not get blocked for further drinks, while still blocking
 *   a brand-new drink day once the weekly drink-day budget is exhausted.
 */
data class DrinkCapacity(
    val todayGrams: Double,
    val dailyLimitGrams: Double,
    val weeklyTotalGrams: Double,
    val weeklyLimitGrams: Double,
    val drinkDaysThisWeek: Int,
    val maxDrinkDaysPerWeek: Int,
) {
    /** True when today already has > 0 g of alcohol logged, i.e. it is already a drink day. */
    val todayIsDrinkDay: Boolean
        get() = AlcoholCalculator.isDrinkDay(todayGrams)
}

/**
 * A snapshot of all user preferences.
 *
 * Default values match the first-launch state before any key is written to
 * DataStore, so the UI always has a consistent initial state.
 *
 * LIMITS:
 *   Three independent limits are always active at the same time:
 *     - [dailyLimitGrams]     pure-alcohol grams allowed per day (default 20).
 *     - [weeklyLimitGrams]    pure-alcohol grams allowed per gliding 7-day window (default 80).
 *     - [maxDrinkDaysPerWeek] distinct drink days allowed per gliding 7-day window (default 4).
 *
 * @param dailyLimitGrams     Daily pure-alcohol limit in grams.
 * @param weeklyLimitGrams    Pure-alcohol limit in grams for a gliding 7-day window.
 * @param maxDrinkDaysPerWeek Maximum number of drink days within any 7-day window (1–7).
 * @param statsFromDate       The statistics floor, `"yyyy-MM-dd"`, or empty for
 *                            none. A LOGICAL day, like every other date the app
 *                            compares it against — an entry is in or out of the
 *                            evaluations by the day it counts toward, not by the
 *                            calendar day its reading falls on.
 *
 *                            MOVING [dayChangeHour] THEREFORE MOVES ENTRIES
 *                            ACROSS THIS FLOOR, and can lengthen or shorten a
 *                            past abstinence streak. That is intended: the
 *                            figures answer under the boundary the user has set,
 *                            not under the one they had when they logged.
 */
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dayChangeHour: Int = 4,
    val dayChangeMinute: Int = 0,
    val dailyLimitGrams: Double = 20.0,
    val weeklyLimitGrams: Double = 80.0,
    val maxDrinkDaysPerWeek: Int = 4,
    val statsFromDate: String = "",
    val biometricEnabled: Boolean = false,
    /**
     * When `true`, [WindowManager.LayoutParams.FLAG_SECURE] is cleared so the
     * OS permits screenshots and screen recordings of the app window.
     *
     * Default is `false` (flag active, screenshots blocked) to protect
     * health-sensitive data. The user must consciously opt in via Settings.
     */
    val allowScreenshots: Boolean = false,
    /**
     * Selected UI language as a BCP-47 tag, or `""` when the user has not chosen
     * one yet.
     *
     * The empty string is the deliberate "follow the system" state and the
     * normal one on both platforms: it matches the `?:` fallback in
     * [de.godisch.potillus.data.prefs.AppPreferences.settingsFlow] and is what
     * [de.godisch.potillus.domain.AppLanguage] reads as "the platform decides".
     * A non-empty default such as `"en"` would contradict the flow fallback and
     * that reading, so it stays empty.
     */
    val language: String = "",
    val weightKg: Double = 0.0,
    /**
     * When `true`, the traffic-light capacity indicator draws a distinct glyph
     * inside its coloured dot — a cross (limit reached), a "1" (one serving
     * left) or an up-arrow (room for more) — in addition to the colour.
     *
     * This is an accessibility aid for red–green colour-vision deficiency: the
     * three-state indicator otherwise relies on hue alone (WCAG 1.4.1 "Use of
     * Color"). Default is `false` (colour only); the user opts in under
     * Settings → Appearance. See [de.godisch.potillus.ui.component.TrafficLightDot].
     */
    val alternativeStatusSymbols: Boolean = false,
) {
    companion object {
        /** Highest daily limit the settings accept, in grams of pure alcohol. */
        const val MAX_DAILY_LIMIT = 500.0

        /** Highest limit for seven days, in grams of pure alcohol. */
        const val MAX_WEEKLY_LIMIT = 3500.0

        /** Highest body weight, in kilograms. */
        const val MAX_WEIGHT_KG = 500.0

        /**
         * [value] as this app holds a limit or the body weight: a whole number from
         * 1 to [max].
         *
         * The dialogs take whole numbers only, but a backup is a file anyone can
         * write, and a stored value can stem from one. A limit of 12.5 g would read
         * "13 g" in the settings and count days over 12.5 g. Whoever takes such a
         * value in passes it through here, and every reader finds the figure that is
         * on screen. Halves round up, as on iOS (`SettingsSanitizer`).
         *
         * @param value A finite number.
         */
        fun wholeNumber(value: Double, max: Double): Double = Math.round(value.coerceIn(1.0, max)).toDouble()
    }
}
