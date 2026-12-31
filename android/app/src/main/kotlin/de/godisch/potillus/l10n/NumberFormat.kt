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
package de.godisch.potillus.l10n

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

// =============================================================================
// NumberFormat.kt — locale-aware decimal formatting for user-visible numbers
// =============================================================================
//
// THE PROBLEM THIS SOLVES (the numeric twin of LocaleSupport.kt)
//   Kotlin's `"%.1f".format(x)` (and `String.format("%.1f", x)`) formats with
//   Locale.getDefault() — the process-wide *system* locale. It does NOT follow
//   the *per-app* locale chosen in Settings via
//   AppCompatDelegate.setApplicationLocales.
//
//   Dates and month/weekday names in this app follow the per-app locale (see
//   [formattingLocale]), and numbers have to follow it too. With the system
//   default, a user who picks "Deutsch" in-app on an English-system phone would
//   see "Juni 2026" (per-app locale) next to "19.6 g" (system locale) — a point
//   where a comma is expected.
//
// THE FIX
//   These helpers take the [Locale] explicitly, so the caller can pass the same
//   per-app locale the labels are resolved in (from [Context.formattingLocale]
//   for composables / Context-bound code, or the BCP-47 locale a ViewModel
//   already holds). The number's decimal separator then always matches the
//   language the surrounding labels are rendered in.
//
//   They are pure, Android-free functions and therefore unit-testable on the JVM
//   without a device or a Context (see NumberFormatTest).
//
// THOUSANDS (a rule for the whole app, not a choice of the single screen)
//   Every figure of four digits or more carries the locale's grouping mark:
//   "3.650,3" for de, "3,650.3" for en. That holds for grams, volumes and counts,
//   on the screens and in the PDF report, and iOS does the same
//   (`ReportFormatting`, pinned by test-vectors/report-format.json). Whole numbers
//   go through [fmtCount]; a bare `toString()` or a `%d` would leave the mark out.
//
// WHAT DELIBERATELY DOES NOT USE THESE
//   - CSV export keeps Locale.ROOT (a '.' separator) because CSV is a
//     machine-readable interchange format (see CsvExporter).
//   - Numeric INPUT fields hold a value as String.toDouble() reads it back (see
//     GramsInputDialog in SettingsScreen). A field filled in the convention of a
//     locale would open with a text its own parser rejects.
// =============================================================================

/**
 * Whether [locale] writes a number of exactly four digits without the grouping
 * mark: Spanish has "3650" but "13.650".
 *
 * CLDR calls this `minimumGroupingDigits` and iOS applies it. `java.util.Formatter`
 * does not know it and groups from four digits on in every locale, so the locales
 * concerned are listed here (CLDR 48, among the languages the app ships). Latin
 * America and Brazil do group four digits, hence the look at the country.
 */
private fun keepsFourDigitsTogether(locale: Locale): Boolean = when (locale.language) {
    "it", "pl" -> true
    "es" -> locale.country.isEmpty() || locale.country == "ES"
    "pt" -> locale.country == "PT"
    else -> false
}

/**
 * Formats [this] with [decimals] decimal places and the grouping mark of [locale].
 *
 * The digits are counted in the finished text rather than in the value, because
 * rounding can add one: 9999.96 is a four-digit number that prints as 10000.0.
 */
private fun Double.grouped(decimals: Int, locale: Locale): String {
    val plain = String.format(locale, "%.${decimals}f", this)
    val wholeDigits = plain.dropWhile { !it.isDigit() }.takeWhile { it.isDigit() }.length
    if (wholeDigits == 4 && keepsFourDigitsTogether(locale)) return plain
    return String.format(locale, "%,.${decimals}f", this)
}

/**
 * Formats [this] with exactly one decimal place using [locale]'s decimal
 * separator and grouping mark (e.g. `"19.6"` for en, `"3.650,3"` for de). Used for
 * gram values shown to the user.
 *
 * @param locale The locale whose decimal separator to use — normally the per-app
 *               locale from [Context.formattingLocale], never [Locale.getDefault].
 */
fun Double.fmt1(locale: Locale): String = grouped(1, locale)

/**
 * Formats [this] with no decimal places using [locale] (e.g. a whole-gram limit
 * `"20"`). HALF_UP rounding via `%.0f`; the app's inputs are non-negative.
 *
 * @param locale The per-app locale (see [fmt1]).
 */
fun Double.fmt0(locale: Locale): String = grouped(0, locale)

/**
 * Formats [this] with two significant places: one decimal below 10, none from 10
 * on — `"9,4"`, `"0,3"`, `"12"` and `"-0,3"` for de. The sign does not count.
 *
 * For a figure whose size varies widely and whose place is small: the trend in
 * percent and the values above the bars of the consumption chart. A whole number
 * alone would print a change of 0.3 % as 0, beside an arrow that says it is not.
 *
 * The limit is asked of the ROUNDED value: 9.96 prints as `"10"`, not as `"10,0"`.
 * iOS has the same rule in `Loc.twoPlaces`; `report-format.json` pins both.
 *
 * @param locale The per-app locale (see [fmt1]).
 */
fun Double.fmtTwoPlaces(locale: Locale): String {
    // Through BigDecimal, because that is the decimal `%.1f` rounds: the shortest one
    // that reads back as this Double.
    val rounded = BigDecimal.valueOf(kotlin.math.abs(this)).setScale(1, RoundingMode.HALF_UP)
    return if (rounded < BigDecimal.TEN) fmt1(locale) else fmt0(locale)
}

/**
 * A whole number for display — millilitres, days, entries: `"1.500"` for de.
 *
 * NOT for a year, and not for the text of an input field, which is parsed back.
 *
 * @param locale The per-app locale (see [fmt1]).
 */
fun Int.fmtCount(locale: Locale): String = toDouble().fmt0(locale)

/**
 * Formats [this] with two decimal places using [locale] — `"1.25"` for en,
 * `"1,25"` for de.
 *
 * No production call site since the blood-alcohol readout moved to one decimal
 * (a second decimal would claim an accuracy the Widmark model does not have; see
 * `AlcoholCalculator.roundTo1Decimal`). Kept as the counterpart of [fmt0] and
 * [fmt1] so the family stays complete, and exercised by `NumberFormatTest`.
 *
 * @param locale The per-app locale (see [fmt1]).
 */
fun Double.fmt2(locale: Locale): String = grouped(2, locale)

/**
 * Formats [this] with ONE decimal place, or two when the second is not a zero —
 * `"5.0"` and `"9.25"` for en, `"5,0"` and `"9,25"` for de.
 *
 * For a figure the USER typed, where the trailing digit carries their input and
 * a fixed width would either drop it or pad it: a drink's alcohol percentage is
 * the case this exists for. A fixed [fmt1] would round 9.25 % to 9.2 % and
 * silently disagree with what the editor accepted; a fixed [fmt2] would spell
 * every beer as 5.00 %.
 *
 * Trailing-zero suppression stops at the second decimal, so the result never
 * grows past two — the editor's own validation bounds the input there.
 *
 * @param locale The per-app locale (see [fmt1]).
 */
fun Double.fmtPercent(locale: Locale): String {
    val two = String.format(locale, "%.2f", this)
    return if (two.endsWith("0")) String.format(locale, "%.1f", this) else two
}
