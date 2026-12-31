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
import XCTest
@testable import PotillusKit

// =============================================================================
// TestVectors.swift – loader for the shared cross-platform golden vectors
// =============================================================================
//
// The vectors live at the repository root in `test-vectors/`, deliberately
// *outside* this Swift package, because the Android (JVM) test suite loads the
// very same files. Neither platform can change a formula without either
// updating the shared vectors — a visible, reviewable change — or turning its
// own suite red.
//
// WHY NOT SwiftPM RESOURCES?
//   SwiftPM can only bundle resources that live inside the target's own
//   directory, so `Bundle.module` cannot reach the repository root. Instead the
//   loader derives the root from `#filePath`, the compile-time path of *this*
//   source file. That is a standard technique for test fixtures: it is exact,
//   needs no build configuration, and is confined to test code (never shipped).
// =============================================================================

enum TestVectors {

    /// Absolute path of the repository root, derived from this file's location:
    /// `<root>/ios/PotillusKit/Tests/PotillusKitTests/TestVectors.swift`
    /// — so the root is four directory levels above the containing directory.
    static var repositoryRoot: URL {
        URL(fileURLWithPath: #filePath)      // .../PotillusKitTests/TestVectors.swift
            .deletingLastPathComponent()     // .../PotillusKitTests
            .deletingLastPathComponent()     // .../Tests
            .deletingLastPathComponent()     // .../PotillusKit
            .deletingLastPathComponent()     // .../ios
            .deletingLastPathComponent()     // repository root
    }

    /// Reads any file from the repository, by path relative to the root.
    ///
    /// Used for fixtures that are not vectors but real artefacts the project
    /// already ships — `fastlane/demo-backup.json` above all, which is a genuine
    /// backup written by the Android app. Reading THAT file, rather than a
    /// hand-written sample, is what makes the interoperability claim a
    /// demonstration instead of an assertion.
    static func repositoryFile(_ relativePath: String) throws -> Data {
        var url = repositoryRoot
        for component in relativePath.split(separator: "/") {
            url.appendPathComponent(String(component))
        }
        return try Data(contentsOf: url)
    }

    /// Loads and decodes a vector file from `test-vectors/`.
    ///
    /// - Parameter name: File name without the `.json` extension.
    /// - Throws: If the file is missing or malformed — a hard failure, because a
    ///   silently skipped parity suite would defeat its entire purpose.
    static func load<T: Decodable>(_ name: String, as type: T.Type) throws -> T {
        let url = repositoryRoot
            .appendingPathComponent("test-vectors")
            .appendingPathComponent("\(name).json")
        let data = try Data(contentsOf: url)
        return try JSONDecoder().decode(T.self, from: data)
    }
}

// =============================================================================
// Decodable mirrors of the JSON vector schema
// =============================================================================

/// `app-lock.json` — when returning to the app must prompt for re-authentication.
struct AppLockVectors: Decodable {
    let thresholdSeconds: Double
    let requiresReauth: [Case]

    struct Case: Decodable {
        let description: String
        /// `null` when the app was never backgrounded this session.
        let backgroundedAt: Double?
        let now: Double
        let expected: Bool
    }
}

/// `sealed-blob.json` — the `nonce || ciphertext || tag` layout of the sealed
/// preferences, pinned in the opening direction under a fixed key.
struct SealedBlobVectors: Decodable {
    let keyHex: String
    let nonceLength: Int
    let tagLength: Int
    let open: [Case]

    struct Case: Decodable {
        let description: String
        let blobHex: String
        /// The UTF-8 plaintext; absent when `expectFailure` is set.
        let expected: String?
        /// `true` when the tag must not authenticate.
        let expectFailure: Bool?
    }
}

/// `report-format.json` — how the report prints a number.
///
/// Every expected string was produced by the JVM, not typed by hand.
struct ReportFormatVectors: Decodable {
    let cases: [Case]
    let twoPlaces: [TwoPlacesCase]

    /// One figure with two significant places, as `fmtTwoPlaces` prints it on Android.
    struct TwoPlacesCase: Decodable {
        let locale: String
        let value: Double
        let expected: String
    }

    struct Case: Decodable {
        /// A BCP-47 tag: `"en"`, `"de"`, `"fr"`.
        let locale: String
        let value: Double
        /// `String.format(locale, "%.1f", value)` on OpenJDK 21.
        let fmt1: String
        /// `String.format(locale, "%.0f", value)`.
        let fmt0: String
    }
}

/// `report-chart.json` — the PDF report's presentation arithmetic.
struct ReportChartVectors: Decodable {
    let pct: [PercentCase]
    let labelIndices: [LabelCase]
    let sundayIndices: [SundayCase]
    let barHeight: [BarCase]
    let ceiling: [CeilingCase]
    let categoryColor: [ColorCase]
    let donut: [DonutCase]
    let abbreviateWeekday: [AbbreviateCase]

    /// One weekday-name truncation. `symbol` is the locale's short weekday name
    /// as the platform's date formatter produced it; `expected` is its first two
    /// UTF-16 code units.
    struct AbbreviateCase: Decodable {
        let description: String
        let symbol: String
        let expected: String
    }

    struct CeilingCase: Decodable {
        let description: String
        let tallest: Double
        /// Present for the trend chart, absent for the hour and weekday charts.
        let limit: Double?
        let expected: Double
    }

    struct PercentCase: Decodable {
        let description: String
        let value: Double
        let max: Double
        let expected: Double
    }

    struct LabelCase: Decodable {
        let description: String
        let count: Int
        let expected: [Int]
    }

    struct SundayCase: Decodable {
        let description: String
        /// The logical dates of the bars, one per bar.
        let dates: [String]
        let expected: [Int]
    }

    struct BarCase: Decodable {
        let description: String
        /// `null` means the weekday never occurred.
        let value: Double?
        let ceiling: Double
        let expected: Double
    }

    struct ColorCase: Decodable {
        let categoryName: String
        let expected: String
    }

    struct DonutCase: Decodable {
        let description: String
        let fractions: [Double]
        let expected: [Slice]

        struct Slice: Decodable {
            let fraction: Double
            let dash: String
            let gap: String
            let offset: String
        }
    }
}

/// `report-data.json` — the PDF report's computed figures.
///
/// Only the zone-, locale- and clock-independent ones: Android reads all three
/// from the device, so its `PdfReportData.from` cannot be driven from a file.
struct ReportDataVectors: Decodable {
    let cases: [Case]

    struct Case: Decodable {
        let description: String
        let dailyLimitGrams: Double
        let weeklyLimitGrams: Double
        let maxDrinkDaysPerWeek: Int
        /// Inclusive start of the reporting window, absent for the legacy cases
        /// that pin the entry-span behaviour.
        let periodStart: String?
        /// Inclusive end of the reporting window, absent with `periodStart`.
        let periodEnd: String?
        /// The logical day to compute against. Absent means the case does not
        /// depend on it, and the suite may pick any day after the entries.
        let today: String?
        let drinks: [Drink]
        let entries: [Entry]
        let expected: Expected
    }

    struct Drink: Decodable {
        let id: Int64
        /// The stored spelling, `"BEER"` … `"OTHER"`.
        let category: String
    }

    struct Entry: Decodable {
        let id: Int64
        let drinkId: Int64
        let logicalDate: String
        let gramsAlcohol: Double
    }

    struct Expected: Decodable {
        let firstDate: String
        let lastDate: String
        let totalDays: Int
        let drinkDays: Int
        let abstinentDays: Int
        /// The two streaks, present in the cases that carry a `today`.
        let longestAbstinence: Int?
        let currentAbstinence: Int?
        let totalGrams: Double
        let avgPerDay: Double
        let avgPerDrinkDay: Double
        let bingeDays: Int
        let daysOverDailyLimit: Int
        let medianPerDay: Double
        let medianPerDrinkDay: Double
        let avgDrinkDaysPerMonth: Double
        let medianDrinkDaysPerMonth: Double
        let maxPerDay: Double
        let maxPer7Days: Double
        let months: [Month]
        let categories: [Category]
    }

    struct Month: Decodable {
        let monthKey: String
        let drinkDays: Int
        let totalGrams: Double
        let avgPerCalendarDay: Double
        let daysOverDailyLimit: Int
    }

    struct Category: Decodable {
        let categoryName: String
        let grams: Double
        let percent: Int
    }
}

/// `template-render.json` — the engine that fills report/report_template.html.
struct TemplateVectors: Decodable {
    let render: [RenderCase]

    struct RenderCase: Decodable {
        let description: String
        let template: String
        let scalars: [String: String]
        /// Block name to rows; each row is its own scalar map.
        let repeats: [String: [[String: String]]]
        let expected: String
    }
}

/// Root of `test-vectors/alcohol-calculator.json`.
///
/// Not the whole file: the cases that need a body weight, and their two constants,
/// belong to a function only Android has. `Decodable` passes over them.
struct AlcoholCalculatorVectors: Decodable {
    let constants: Constants
    let calculateGrams: [GramsCase]
    let limitPercent: [LimitPercentCase]
    let isOverLimit: [IsOverLimitCase]
    let isDrinkDay: [IsDrinkDayCase]
    let trafficLight: [TrafficLightCase]
    let drinkDayLimitReached: [DrinkDayLimitCase]
    let countLimitViolations: [ViolationsCase]

    struct Constants: Decodable {
        let ethanolDensity: Double
        let bingeThreshold: Double
        let windowDays: Int
        let limitEpsilon: Double
    }

    struct IsOverLimitCase: Decodable {
        let description: String
        let totalGrams: Double
        let limitGrams: Double
        let expected: Bool
    }

    struct IsDrinkDayCase: Decodable {
        let description: String
        let totalGrams: Double
        let expected: Bool
    }

    struct GramsCase: Decodable {
        let description: String
        let volumeMl: Int
        let alcoholPercent: Double
        let expected: Double
    }

    struct LimitPercentCase: Decodable {
        let description: String
        let totalGrams: Double
        let limitGrams: Double
        let expected: Double
    }

    struct TrafficLightCase: Decodable {
        let description: String
        let gramsPerDrink: Double
        let todayGrams: Double
        let dailyLimitGrams: Double
        let weeklyTotalGrams: Double
        let weeklyLimitGrams: Double
        let drinkDaysThisWeek: Int
        let maxDrinkDaysPerWeek: Int
        /// `TrafficLight` is `String`-backed and `Codable`, so the JSON values
        /// "GREEN"/"YELLOW"/"RED" decode straight onto the Kotlin enum names.
        let expected: TrafficLight
    }

    struct DrinkDayLimitCase: Decodable {
        let description: String
        let drinkDaysThisWeek: Int
        let maxDrinkDaysPerWeek: Int
        let todayIsDrinkDay: Bool
        let expected: Bool
    }

    struct ViolationsCase: Decodable {
        let description: String
        /// Each day is a `[isoDate, grams]` pair, kept positional to stay compact
        /// and language-neutral in the JSON.
        let days: [[DayField]]
        let dailyLimitGrams: Double
        let weeklyLimitGrams: Double
        let maxDrinkDaysPerWeek: Int
        /// First day that is counted; absent when every day is.
        let countFrom: String?
        let expected: Expected

        struct Expected: Decodable {
            let daysOverDailyLimit: Int
            let daysOverWeeklyLimit: Int
            let daysOverDrinkDayLimit: Int
        }

        /// The day pairs mix a string and a number, so decoding needs a small
        /// either-or wrapper rather than a homogeneous array element type.
        enum DayField: Decodable {
            case date(String)
            case grams(Double)

            init(from decoder: Decoder) throws {
                let container = try decoder.singleValueContainer()
                if let string = try? container.decode(String.self) {
                    self = .date(string)
                } else {
                    self = .grams(try container.decode(Double.self))
                }
            }
        }

        /// Converts the positional pairs into domain `DaySummary` values.
        func daySummaries() throws -> [DaySummary] {
            try days.map { pair in
                guard pair.count == 2,
                      case let .date(date) = pair[0],
                      case let .grams(grams) = pair[1]
                else {
                    throw VectorError.malformedDayPair(description)
                }
                return DaySummary(date: date, totalGrams: grams)
            }
        }
    }

    enum VectorError: Error, CustomStringConvertible {
        case malformedDayPair(String)

        var description: String {
            switch self {
            case .malformedDayPair(let caseName):
                return "Malformed [date, grams] pair in vector case: \(caseName)"
            }
        }
    }
}

/// `stats-window.json` — which days a statistics period covers.
///
/// The window arithmetic is duplicated by necessity — `java.time` on Android,
/// Foundation's `Calendar` here — so this file is what holds the two to the same
/// boundaries.
struct StatsWindowVectors: Decodable {
    let window: [Case]
    let windowOffset: [Case]
    let earliestOffset: [OffsetCase]
    let invalidToday: [InvalidCase]
    let adjacency: Adjacency
    let applyingFloor: [Case]
    let leadInFrom: [LeadInCase]

    /// Where the days begin that the first trailing windows of a period reach into.
    struct LeadInCase: Decodable {
        let description: String
        let from: String
        let floor: String
        let leadInFrom: String
    }

    /// One expected window. `floor` is present only in `applyingFloor` cases, and
    /// `offset` only in `windowOffset` ones — an absent offset means the current
    /// period, which is what the other blocks describe.
    struct Case: Decodable {
        let description: String
        /// `"WEEK"`, `"MONTH"` or `"YEAR"` — the `StatsPeriod` raw values.
        let period: String
        let today: String
        let floor: String?
        let offset: Int?
        let from: String
        let to: String
        let previousFrom: String
        let previousTo: String
        /// `previousFrom <= previousTo`. False means there is no comparable
        /// history, not that the baseline was zero.
        let hasBaseline: Bool
    }

    /// How many steps of a period lie between `day` and `today` — the ceiling
    /// the statistics screen's paging arrows read as `canGoEarlier`.
    struct OffsetCase: Decodable {
        let description: String
        let period: String
        let today: String
        let day: String
        let offset: Int
    }

    struct InvalidCase: Decodable {
        let description: String
        let period: String
        let today: String
    }

    /// The periods and days over which `previousTo` must be the day before
    /// `from`. Held as two lists rather than a case list because the assertion is
    /// the same for every combination.
    struct Adjacency: Decodable {
        let periods: [String]
        let todays: [String]
    }
}

/// `plural-days.json` — the report's day counts in every shipping language.
///
/// The words are Android's `<plurals name="days">`; the category each count picks
/// is CLDR. Keyed by the bare language tag the catalogue uses.
struct DayPluralVectors: Decodable {
    let counts: [Int]
    let cases: [String: [Case]]

    struct Case: Decodable {
        let count: Int
        /// `"one"`, `"few"`, `"many"` or `"other"`.
        let category: String
        let expected: String
    }
}

/// `month-rollup.json` — the monthly table's cap.
struct MonthRollupVectors: Decodable {
    let keep: Int
    let cases: [Case]

    struct Case: Decodable {
        let description: String
        let months: [Row]
        let expected: [Row]
    }

    /// A `MonthStat` as the vector spells it.
    struct Row: Decodable {
        let monthKey: String
        let drinkDays: Int
        let totalGrams: Double
        let avgPerCalendarDay: Double
        let daysOverDailyLimit: Int
        let effectiveDays: Int
        let rollupFromKey: String?

        var asMonthStat: MonthStat {
            MonthStat(
                monthKey: monthKey,
                drinkDays: drinkDays,
                totalGrams: totalGrams,
                avgPerCalendarDay: avgPerCalendarDay,
                daysOverDailyLimit: daysOverDailyLimit,
                effectiveDays: effectiveDays,
                rollupFromKey: rollupFromKey
            )
        }
    }
}

/// `year-grid.json` — which cells the year heat-map draws.
///
/// `statsFrom` is `null` when no statistics start date is set, which is why it
/// decodes as an optional rather than an empty string: the vectors say absent,
/// not blank, and `YearGrid.statsFrom` is optional for the same reason.
struct YearGridVectors: Decodable {
    let isDrawn: [Case]

    struct Case: Decodable {
        let description: String
        let date: String
        let today: String
        let statsFrom: String?
        let expected: Bool
    }
}
