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
// SettingsSanitizer.swift – turning a backup's settings into trustworthy ones
// =============================================================================
//
// A faithful Swift port of the clamping in Android's
// `BackupManager.parseSettings`.
//
// WHY CLAMP AT ALL
//   A backup file is plain JSON in the user's Files app. It can be hand-edited,
//   truncated, or written by a newer version of the app. Its numbers then flow
//   straight into the alcohol maths: a `weeklyLimitGrams` of 1e9 makes every
//   limit unreachable, a `dayChangeHour` of 25 makes `DayResolver` produce a
//   date that does not exist. Validating at the boundary means every screen
//   downstream can treat `AppSettings` as sound.
//
// A RULE THAT LOOKS LIKE A BUG AND IS NOT
//
//   `statsFromDate` is kept only when it round-trips through the canonical
//   `yyyy-MM-dd` formatter. "2026-1-1" parses in some formatters but is not
//   canonical, and "2026-02-30" does not exist at all. Either would silently
//   mis-bucket every statistic, so both become "" — "from the first entry".
//
// ONE KEY IS NOT READ
//   Android's settings block carries a `weightKg`. This app has no use for a body
//   weight, so the reader passes over it like any key it does not know, and the
//   writer does not emit it. Android's importer reads its absence as "not set"
//   and leaves the weight on that device alone.
// =============================================================================

public enum SettingsSanitizer {

    // The ranges. Named, because a bare `1...500` in two places is two chances
    // to disagree with Android.
    // PUBLIC, because the settings screen must offer exactly the values this type
    // will accept. A view that carried its own copy of "1...500" would eventually
    // offer a value the sanitizer then silently clamps. That reasoning covers
    // `drinkDaysRange`, `dailyLimitRange` and `weeklyLimitRange`, which
    // `SettingsScreen` reads. It does NOT cover `hourRange` and `minuteRange`: the
    // day-change time comes from a `DatePicker(displayedComponents:
    // .hourAndMinute)`, which cannot produce an hour outside 0…23 or a minute
    // outside 0…59 in the first place. Those two are public for symmetry within
    // this block and are used by `sanitize` alone.

    /// Hour of the day the logical day rolls over.
    public static let hourRange = 0...23

    /// Minute of that hour.
    public static let minuteRange = 0...59

    /// Permitted drink days per week.
    public static let drinkDaysRange = 1...7

    /// Grams of pure alcohol per day.
    public static let dailyLimitRange = 1.0...500.0

    /// Grams of pure alcohol per week.
    public static let weeklyLimitRange = 1.0...3500.0

    /// Converts the raw `settings` block of a backup into `AppSettings`, forcing
    /// every value into a range the rest of the app can rely on.
    ///
    /// Anything unusable falls back to the canonical default rather than raising:
    /// a single bad field must not cost the user the whole restore.
    ///
    /// For `statsFromDate` and `language` that default is "", which is also a value
    /// the user can choose. Whether the file states it or this function fell back
    /// to it is for the caller to ask of `raw`; see `BackupImporter.applySettings`.
    public static func sanitize(_ raw: BackupSettings) -> AppSettings {
        let defaults = AppSettings()

        return AppSettings(
            // An unknown theme (a future "AMOLED", say) decays to `.system`.
            themeMode: ThemeMode.from(stored: raw.themeMode),
            dayChangeHour: clamp(raw.dayChangeHour, to: hourRange),
            dayChangeMinute: clamp(raw.dayChangeMinute, to: minuteRange),
            dailyLimitGrams: whole(raw.dailyLimitGrams, in: dailyLimitRange, default: defaults.dailyLimitGrams),
            weeklyLimitGrams: whole(raw.weeklyLimitGrams, in: weeklyLimitRange, default: defaults.weeklyLimitGrams),
            maxDrinkDaysPerWeek: clamp(raw.maxDrinkDaysPerWeek, to: drinkDaysRange),
            statsFromDate: canonicalDate(raw.statsFromDate ?? defaults.statsFromDate),
            biometricEnabled: raw.biometricEnabled,
            allowScreenshots: raw.allowScreenshots,
            alternativeStatusSymbols: raw.alternativeStatusSymbols,
            language: SupportedLocales.canonicalTag(raw.language ?? defaults.language)
        )
    }

    /// The same rules applied to a value that is already an `AppSettings`.
    ///
    /// `BackupSettings` is what a FILE contains: strings where the app has enums,
    /// and any number a writer felt like. `AppSettings` is what the app holds. Both
    /// need clamping — a settings screen can hand over an out-of-range number as
    /// easily as a backup can — so both go through the same helpers below. Only
    /// the field list is repeated; not one rule.
    ///
    /// A test asserts that the two overloads agree on every field.
    public static func sanitize(_ raw: AppSettings) -> AppSettings {
        let defaults = AppSettings()

        return AppSettings(
            themeMode: raw.themeMode,
            dayChangeHour: clamp(raw.dayChangeHour, to: hourRange),
            dayChangeMinute: clamp(raw.dayChangeMinute, to: minuteRange),
            dailyLimitGrams: whole(
                raw.dailyLimitGrams, in: dailyLimitRange, default: defaults.dailyLimitGrams
            ),
            weeklyLimitGrams: whole(
                raw.weeklyLimitGrams, in: weeklyLimitRange, default: defaults.weeklyLimitGrams
            ),
            maxDrinkDaysPerWeek: clamp(raw.maxDrinkDaysPerWeek, to: drinkDaysRange),
            statsFromDate: canonicalDate(raw.statsFromDate),
            biometricEnabled: raw.biometricEnabled,
            allowScreenshots: raw.allowScreenshots,
            alternativeStatusSymbols: raw.alternativeStatusSymbols,
            language: SupportedLocales.canonicalTag(raw.language)
        )
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /// Integers need no fallback: `BackupReader` has already substituted the
    /// default for a missing or wrongly-typed key, so there is always a number.
    private static func clamp(_ value: Int, to range: ClosedRange<Int>) -> Int {
        min(max(value, range.lowerBound), range.upperBound)
    }

    /// A limit as this app holds one: a whole number inside `range`.
    ///
    /// The settings take whole numbers only, but a file can carry any. A limit of
    /// 12.5 g would read "13 g" in the settings and count days over 12.5 g. Halves
    /// round up, as on Android (`AppSettings.wholeNumber`).
    ///
    /// Non-finite doubles cannot come from strict JSON, but they can come from a
    /// future writer or a lenient parser, and `min`/`max` on a NaN silently
    /// propagates it. Reject rather than clamp.
    private static func whole(
        _ value: Double, in range: ClosedRange<Double>, default fallback: Double
    ) -> Double {
        guard value.isFinite else { return fallback }
        return min(max(value, range.lowerBound), range.upperBound).rounded()
    }

    /// `stored` with whole-number limits, for the settings file: a backup restored by
    /// a version before 0.88.0 can have left a fraction in it.
    static func withWholeLimits(_ stored: AppSettings) -> AppSettings {
        let defaults = AppSettings()
        var settings = stored
        settings.dailyLimitGrams = whole(
            stored.dailyLimitGrams, in: dailyLimitRange, default: defaults.dailyLimitGrams
        )
        settings.weeklyLimitGrams = whole(
            stored.weeklyLimitGrams, in: weeklyLimitRange, default: defaults.weeklyLimitGrams
        )
        return settings
    }

    /// See the rule in the file header: kept only when it is exactly what the
    /// formatter would write.
    private static func canonicalDate(_ raw: String) -> String {
        // No trimming: Android (`BackupManager.parseSettings`) accepts the exact
        // canonical string or nothing, and a padded date is not canonical.
        guard let parsed = DayResolver.parseDate(raw),
              DayResolver.formatDate(parsed) == raw
        else { return "" }
        return raw
    }
}
