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

@testable import Potillus
import PotillusKit

/// The language picked in the app decides the language of its texts, whatever the
/// device is set to (`Loc`).
///
/// These run in the app target, because the translations are resources of the app.
/// They need no particular language on the simulator: each test names several, and
/// at most one of them can be the system's.
final class LocalizationTests: XCTestCase {

    private func text(_ key: String, _ language: String) -> String {
        Loc.string(key, locale: Loc.locale(for: language))
    }

    func testTheChosenLanguageDecidesTheText() {
        XCTAssertEqual(text("Settings", "en"), "Settings")
        XCTAssertEqual(text("Settings", "de"), "Einstellungen")
        XCTAssertEqual(text("Settings", "fr"), "Paramètres")
        XCTAssertEqual(text("Settings", "ja"), "設定")
    }

    /// Two of these differ from a sibling only in region or script.
    func testRegionAndScriptAreKeptApart() {
        XCTAssertEqual(text("Settings", "pt"), "Definições")
        XCTAssertEqual(text("Settings", "pt-BR"), "Configurações")
        XCTAssertEqual(text("Settings", "zh-Hans"), "设置")
        XCTAssertEqual(text("Settings", "zh-Hant"), "設定")
    }

    /// Every language the picker offers has a translation of its own to read.
    func testEveryOfferedLanguageHasItsBundle() {
        for tag in SupportedLocales.tags {
            XCTAssertEqual(Loc.localization(for: Loc.locale(for: tag)), tag)
            XCTAssertNotNil(Bundle.main.path(forResource: tag, ofType: "lproj"), tag)
        }
    }

    /// The CSV captions and the report labels are looked up by the name of the
    /// translation the screens read. "(System)" must yield such a name as well, and
    /// both tables must have a row for each of them.
    func testTheExportsFindEveryTranslationTheScreensRead() {
        for tag in SupportedLocales.tags + [""] {
            let shown = Loc.localization(for: Loc.locale(for: tag))
            XCTAssertTrue(SupportedLocales.tags.contains(shown), "\(tag) gave \(shown)")
            guard shown != "en" else { continue }
            XCTAssertNotEqual(CsvHeaderLabels.cells(language: shown), CsvHeaderLabels.englishCells, shown)
            XCTAssertNotEqual(ReportLabels(language: shown).title, ReportLabels(language: "en").title, shown)
        }
    }

    /// A system locale names more than the language.
    func testASystemLocaleFindsItsTranslation() {
        XCTAssertEqual(Loc.localization(for: Locale(identifier: "de_AT")), "de")
        XCTAssertEqual(Loc.localization(for: Locale(identifier: "pt_BR")), "pt-BR")
        XCTAssertEqual(Loc.localization(for: Locale(identifier: "pt_PT")), "pt")
        XCTAssertEqual(Loc.localization(for: Locale(identifier: "zh_Hant_TW")), "zh-Hant")
        XCTAssertEqual(Loc.localization(for: Locale(identifier: "en_US@hours=h23")), "en")
    }

    /// "Português" is European: its figures are not the Brazilian ones.
    func testPortugueseWithoutACountryIsThatOfPortugal() {
        XCTAssertEqual(Loc.locale(for: "pt").region?.identifier, "PT")
        XCTAssertEqual(Loc.count(1500, locale: Loc.locale(for: "pt")), "1500")
        XCTAssertEqual(Loc.count(1500, locale: Loc.locale(for: "pt-BR")), "1.500")
    }

    /// The plural form follows the chosen language too, not only the words.
    func testPluralsFollowTheChosenLanguage() {
        let polish = Loc.locale(for: "pl")
        XCTAssertEqual(Loc.daysPlural(count: 1, locale: polish), "1 dzień")
        XCTAssertEqual(Loc.daysPlural(count: 3, locale: polish), "3 dni")
        let english = Loc.locale(for: "en")
        XCTAssertEqual(Loc.daysPlural(count: 1, locale: english), "1 day")
        XCTAssertEqual(Loc.daysPlural(count: 3, locale: english), "3 days")
    }

    /// The one key that is no English text, with its default beside it.
    func testAKeyWithADefaultFollowsTheChosenLanguage() {
        func label(_ language: String) -> String {
            Loc.string(key: "nav_statistics", english: "Statistics", locale: Loc.locale(for: language))
        }
        XCTAssertEqual(label("fr"), "Stats")
        XCTAssertEqual(label("en"), "Statistics")
    }

    /// Screen numbers round a tie upwards, as Android and the PDF report do.
    func testNumbersRoundATieUpwards() {
        XCTAssertEqual(Loc.number(37.85, fractionDigits: 1, locale: Loc.locale(for: "en")), "37.9")
        XCTAssertEqual(Loc.number(37.85, fractionDigits: 1, locale: Loc.locale(for: "de")), "37,9")
    }

    /// Volumes, days and entries carry a thousands mark, whether the number is put
    /// into the sentence as text or as a `%lld` of the catalogue.
    func testCountsCarryAThousandsMark() {
        let english = Loc.locale(for: "en")
        let german = Loc.locale(for: "de")
        XCTAssertEqual(Loc.count(1500, locale: german), "1.500")
        XCTAssertEqual(Loc.daysPlural(count: 1500, locale: english), "1,500 days")
        XCTAssertEqual(Loc.daysPlural(count: 1500, locale: german), "1.500 Tage")
        XCTAssertEqual(Loc.importedPlural(count: 1500, locale: english), "1,500 entries imported.")
        XCTAssertEqual(
            Loc.importedMergedPlural(imported: 1500, skipped: 2500, locale: english),
            "1,500 entries imported, 2,500 skipped."
        )
        XCTAssertEqual(
            Loc.string("%1$@ is used by %2$lld entries.", "Pils", 1500, locale: english),
            "Pils is used by 1,500 entries."
        )
    }

    /// A rise carries a plus. A fall never does, even one that rounds to zero.
    func testOnlyARiseCarriesAPlus() {
        let english = Loc.locale(for: "en")
        XCTAssertEqual(Loc.number(4.2, fractionDigits: 1, locale: english, signed: true), "+4.2")
        XCTAssertEqual(Loc.number(-0.04, fractionDigits: 1, locale: english, signed: true), "0.0")
    }

    /// The trend carries two significant places: one decimal below 10, none from there
    /// on. The kit's vectors pin the rule; this is its form on screen, sign included.
    func testATrendCarriesTwoSignificantPlaces() {
        let german = Loc.locale(for: "de")
        XCTAssertEqual(Loc.twoPlaces(0.3, locale: german, signed: true), "+0,3")
        XCTAssertEqual(Loc.twoPlaces(9.96, locale: german, signed: true), "+10")
        XCTAssertEqual(Loc.twoPlaces(1900, locale: german, signed: true), "+1.900")
    }
}
