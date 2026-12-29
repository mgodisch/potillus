// vim: set et ts=4:
// =============================================================================
// Libellus Potionis - Privacy-Friendly Alcohol Tracker
// Copyright (c) 2026 Martin A. Godisch <martin@godisch.de>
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
import PotillusKit
import SwiftUI

// =============================================================================
// Loc – localisation that obeys the in-app language, not the system's
// =============================================================================
//
// Android has an in-app language picker; this port keeps it (same feature, native
// idiom). That is the whole reason this file exists, because it fights SwiftUI's
// grain.
//
// THE PROBLEM SwiftUI's `Text("Today")` becomes a `LocalizedStringKey` and looks up
// the translation for the ENVIRONMENT locale — which tracks the SYSTEM language.
// Setting `.environment(\.locale, chosen)` moves some views but, by Apple's own
// documentation and wide report, not reliably all of them. A privacy app that
// promises a language must not show half its labels in another.
//
// THE FIX Every user-facing string goes through `Loc.string(_:locale:)`, which looks
// it up in the CHOSEN language's own bundle (`de.lproj` and so on; the build turns
// the String Catalog into one per language). The result is a plain `String`, so it
// is a runtime value — which is exactly why the views must call this rather than
// pass a literal to `Text`, since `Text(runtimeString)` does NOT re-localise.
//
// WHY THE BUNDLE, WHEN `String(localized:locale:)` TAKES A LOCALE That parameter
// formats the interpolated values, numbers above all. It does not choose the
// language, which stays the system's; Apple's documentation says so. Up to v0.86.0
// this file relied on it, and picking another language changed the dates and the
// numbers while every text stayed as it was. "(System)" always looked right, and so
// did the store screenshots, which set the language from outside the app.
//
// NUMBERS CARRY THOUSANDS SEPARATORS, all of them: grams, volumes and counts, on
// every screen and in the PDF report, as on Android. An amount therefore reaches a
// text through `Loc.number`, `Loc.count` or `Loc.percent`, or as the `%lld` of a
// catalogue string. Swift's own interpolation, "\(volume) ml", leaves the separator
// out. It is right only for what is no amount, such as a year, or cannot reach four
// digits, such as the drinking days out of seven.
//
// THE KEY is the English source text, as Apple's String Catalog uses it.
// `Loc.string("Today")` looks up "Today" in Localizable.xcstrings — the committed,
// hand-maintained catalogue (no generator, no android/). A missing key returns
// itself, so an un-added string shows in English rather than crashing — visible,
// not fatal — and tools/check-l10n-parity.py flags any literal with no catalogue
// key so it does not slip through.
// =============================================================================

enum Loc {

    /// The chosen language as a `Locale`. Empty (the "System" choice) falls back to
    /// the system locale, so "System" behaves like ordinary iOS localisation —
    /// with one fold Foundation does not make: a Nynorsk (`nn`) or macrolanguage
    /// (`no`) system reads the Bokmål catalogue, as Android's
    /// `LocaleDetector.normalizeLanguage` decides since the v0.86.0 review, because
    /// Bokmål is the closest shipped language and the English fallback is not.
    ///
    /// Someone whose first language the app does not ship gets the next one of
    /// their list from iOS. Dates and numbers then follow that language as well,
    /// not the first one, or the screen would mix the two.
    ///
    /// A bare "pt" becomes Portugal. The picker offers it beside "pt-BR" and its
    /// texts are European, but for Foundation Portuguese without a country is
    /// Brazilian: "29 de dez. de 2026" and "1.500". Android's
    /// `AppLanguage.formattingLocale` does the same.
    static func locale(for language: String) -> Locale {
        guard language.isEmpty else { return Locale(identifier: language == "pt" ? "pt-PT" : language) }
        let system = Locale.current
        switch system.language.languageCode?.identifier {
        case "nn", "no": return Locale(identifier: "nb")
        default: break
        }
        guard let shown = Bundle.main.preferredLocalizations.first else { return system }
        let sameLanguage = Locale(identifier: shown).language.languageCode == system.language.languageCode
        return sameLanguage ? system : locale(for: shown)
    }

    /// The translation to read for `locale`: the name of its `.lproj` directory.
    ///
    /// A locale often names more than the translation does ("de_DE", "pt-PT",
    /// "zh_Hant_TW", at times with "@" and a preference behind it). Parts are taken
    /// off its end until a translation fits, so "pt-PT" finds "pt" and never the
    /// Brazilian one. Foundation matches what is left over, such as "zh_TW".
    static func localization(for locale: Locale) -> String {
        let tag = locale.identifier.prefix { $0 != "@" }.replacingOccurrences(of: "_", with: "-")
        let shipped = Bundle.main.localizations.filter { $0 != "Base" }
        var parts = tag.split(separator: "-")
        while !parts.isEmpty {
            let candidate = parts.joined(separator: "-")
            if shipped.contains(candidate) { return candidate }
            parts.removeLast()
        }
        return Bundle.preferredLocalizations(from: shipped, forPreferences: [tag]).first ?? "en"
    }

    /// The bundle that holds the texts in the language of `locale`. Foundation
    /// hands out the same instance for the same path, so asking per string is cheap.
    private static func bundle(for locale: Locale) -> Bundle {
        guard let path = Bundle.main.path(forResource: localization(for: locale), ofType: "lproj"),
              let bundle = Bundle(path: path)
        else { return .main }
        return bundle
    }

    /// Looks up `key` in the chosen language.
    ///
    /// - Parameters:
    ///   - key: the English source string, which is the catalogue key.
    ///   - locale: the resolved locale (see `locale(for:)`).
    static func string(_ key: String, locale: Locale) -> String {
        String(localized: String.LocalizationValue(key), bundle: bundle(for: locale), locale: locale)
    }

    /// A string whose catalogue key differs from its English text. This is needed
    /// when one English word must be translated two ways by context: the tab bar
    /// wants a label short enough not to wrap under its icon, while the screen title
    /// wants the full word. `nav_statistics` (French "Stats") sits beside the full
    /// `Statistics` title (French "Statistiques"), mirroring Android's
    /// `nav_statistics` / `statistics` split. `defaultValue` gives the English text,
    /// so the key need not be an English phrase.
    static func string(
        key: StaticString, english: String.LocalizationValue, locale: Locale
    ) -> String {
        String(localized: key, defaultValue: english, bundle: bundle(for: locale), locale: locale)
    }

    /// One interpolated argument. The catalogue key carries a single `%@`/`%lld`.
    static func string(_ key: String, _ arg: CVarArg, locale: Locale) -> String {
        String(format: string(key, locale: locale), locale: locale, arg)
    }

    /// Two interpolated arguments, positional (`%1$…`, `%2$…`).
    static func string(
        _ key: String, _ arg: CVarArg, _ arg2: CVarArg, locale: Locale
    ) -> String {
        String(format: string(key, locale: locale), locale: locale, arg, arg2)
    }

    /// Three interpolated arguments, positional (`%1$…`, `%2$…`, `%3$…`).
    static func string(
        _ key: String, _ arg: CVarArg, _ arg2: CVarArg, _ arg3: CVarArg, locale: Locale
    ) -> String {
        String(format: string(key, locale: locale), locale: locale, arg, arg2, arg3)
    }

    /// Four interpolated arguments, positional (`%1$…` … `%4$…`). The calendar's
    /// entry row is the one that needs them: its drink name sits in the VALUE
    /// beside the three figures, because the LABEL has to stay a bare date value
    /// for VoiceOver to speak the time as a clock reading (see
    /// `CalendarScreen.entrySpokenLabel`).
    static func string(
        _ key: String, _ arg: CVarArg, _ arg2: CVarArg, _ arg3: CVarArg,
        _ arg4: CVarArg, locale: Locale
    ) -> String {
        String(format: string(key, locale: locale), locale: locale, arg, arg2, arg3, arg4)
    }

    /// Six interpolated arguments, positional. The drinks row is the one sentence
    /// long enough to need them; anything longer belongs in two sentences.
    static func string(
        _ key: String, _ arg: CVarArg, _ arg2: CVarArg, _ arg3: CVarArg,
        _ arg4: CVarArg, _ arg5: CVarArg, _ arg6: CVarArg, locale: Locale
    ) -> String {
        String(format: string(key, locale: locale), locale: locale, arg, arg2, arg3, arg4, arg5, arg6)
    }

    /// A percentage the USER typed: one decimal, or two when the second carries a
    /// digit — "5,0" and "9,25".
    ///
    /// A fixed one decimal would round 9,25 % to 9,2 % and disagree with what the
    /// drink editor accepted; a fixed two would spell every beer as 5,00 %. The
    /// editor bounds the input at two decimals, so the result never grows past
    /// them. Android's `fmtPercent` is the same rule.
    static func percent(_ value: Double, locale: Locale) -> String {
        let two = number(value, fractionDigits: 2, locale: locale)
        return two.hasSuffix("0") ? number(value, fractionDigits: 1, locale: locale) : two
    }

    /// A decimal number in the CHOSEN locale: its decimal separator and grouping,
    /// so a comma-decimal language shows "20,0" where a dot language shows "20.0".
    /// This is for on-SCREEN numbers (grams, BAC, percentages, body weight); it
    /// follows the in-app language just like the surrounding text. Exports keep
    /// their own fixed POSIX format and must NOT use this. `signed` forces a
    /// leading plus on non-negative values, as the statistics trend readout wants.
    ///
    /// `ReportFormatting.rounded` settles the digits before the formatter sees the
    /// number. A `NumberFormatter` left to itself rounds a tie to the even digit and
    /// shows 37.85 g as 37.8 g, where Android and the PDF report say 37.9 g.
    static func number(
        _ value: Double, fractionDigits: Int, locale: Locale, signed: Bool = false
    ) -> String {
        let formatter = NumberFormatter()
        formatter.locale = locale
        formatter.numberStyle = .decimal
        formatter.minimumFractionDigits = fractionDigits
        formatter.maximumFractionDigits = fractionDigits
        // Asked of `value`, not of the rounded number: a fall too small to show
        // rounds to zero, and a plus sign beside its falling arrow would be false.
        if signed, value >= 0 { formatter.positivePrefix = formatter.plusSign }
        let settled = ReportFormatting.rounded(value, fractionDigits: fractionDigits)
        return formatter.string(from: settled)
            ?? String(format: "%.\(fractionDigits)f", settled.doubleValue)
    }

    /// A whole number in the CHOSEN locale — millilitres, days, entries: "1.500" in
    /// German. Not for a year, and not for the text of an input field.
    ///
    /// A `%lld` in a catalogue string needs no such call: filled in with a locale,
    /// it carries the same mark (`LocalizationTests` holds both to that).
    static func count(_ value: Int, locale: Locale) -> String {
        number(Double(value), fractionDigits: 0, locale: locale)
    }

    /// A pluralised string with one count. The catalogue key carries plural
    /// variations (one/few/many/other, per language); the runtime picks the form
    /// for `count` in the CHOSEN locale.
    ///
    /// The key is built by interpolating `count` as an `Int` into a
    /// `String.LocalizationValue`, exactly as `Text("\(count) days")` would — that is
    /// what makes the lookup key `"%lld days"` and lets iOS inflect. Passing the
    /// number as a String instead would defeat both, which is the whole subtlety
    /// here. Only two shapes exist in this app, so they are written out rather than
    /// built from a format string.
    static func daysPlural(count: Int, locale: Locale) -> String {
        String(localized: "\(count) days", bundle: bundle(for: locale), locale: locale)
    }

    /// "%lld entries imported." — the replace-import summary.
    static func importedPlural(count: Int, locale: Locale) -> String {
        String(localized: "\(count) entries imported.", bundle: bundle(for: locale), locale: locale)
    }

    /// "%lld entries imported, %lld skipped." — the merge-import summary. The FIRST
    /// count drives the plural form; the second is a plain number in the string.
    static func importedMergedPlural(
        imported: Int, skipped: Int, locale: Locale
    ) -> String {
        String(
            localized: "\(imported) entries imported, \(skipped) skipped.",
            bundle: bundle(for: locale), locale: locale
        )
    }

    /// Appended to the import summary when a REPLACE backup asked for the
    /// biometric lock and the device has no credential to satisfy it
    /// (`ImportStats.lockNotRestored`; Android's `import_lock_not_restored`).
    static func lockNotRestored(locale: Locale) -> String {
        string("The biometric lock was not restored: this device has no screen lock.", locale: locale)
    }
}

// =============================================================================
// Drink-category display names
// =============================================================================
//
// `DrinkCategory` stores raw enum tokens ("BEER", "WINE", …). The UI must show a
// translated, human-readable name rather than the token, so each case maps to a
// catalogue key whose English text and translations mirror Android's `category_*`
// string resources. Because the keys equal Android's English values,
// tools/check-l10n-parity.py links the two and verifies the platforms agree.
// This lives beside `Loc` because both call sites — the drink editor's category
// picker and the statistics breakdown — resolve the key through `Loc.string`.
// =============================================================================

extension DrinkCategory {
    /// Catalogue key for this category's display name (mirrors Android `category_*`).
    var categoryDisplayKey: String {
        switch self {
        case .beer:      return "Beer"
        case .wine:      return "Wine / Sparkling Wine"
        case .spirits:   return "Spirits"
        case .longdrink: return "Long Drink / Mix"
        case .liqueur:   return "Liqueur"
        case .other:     return "Other"
        }
    }
}

// =============================================================================
// SwiftUI glue
// =============================================================================
//
// `\.appLocale` carries the chosen locale down the view tree, set once at the root
// from `settings.language`. A view reads it and passes it to `Loc.string`, so no
// screen needs to know where the language came from.
// =============================================================================

private struct AppLocaleKey: EnvironmentKey {
    static let defaultValue: Locale = .current
}

extension EnvironmentValues {
    var appLocale: Locale {
        get { self[AppLocaleKey.self] }
        set { self[AppLocaleKey.self] = newValue }
    }
}

// `View.localizedText(_:)` and its `LocalizedTextModifier` were removed in the
// 0.84.0 QA review: nothing in the app target, in PotillusKit or in any of the
// three test targets ever called them. Every screen reads `\.appLocale` into a
// local and passes it to `Loc.string` directly, which is the pattern the header
// above describes, so the modifier had no place to fit. It was also shaped
// wrongly for a modifier — it discarded the `content` it was applied to and
// returned a fresh `Text` — so reviving it would mean rewriting it anyway.
