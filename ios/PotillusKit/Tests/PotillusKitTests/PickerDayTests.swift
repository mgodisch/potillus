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

/// The day a `DatePicker` shows and the day the app stores must be the same one,
/// wherever the phone is (`PickerDay`).
final class PickerDayTests: XCTestCase {

    /// The edges of the clock, a zone in between, and one whose day began at 01:00
    /// on the date tested (Santiago started summer time at midnight).
    private let zones = [
        "Pacific/Kiritimati", "Pacific/Auckland", "Europe/Berlin", "America/Santiago", "Etc/GMT+12",
    ]
    private let days = ["2026-01-15", "2025-09-07", "2024-02-29"]

    func testThePickerShowsTheStoredDayInEveryZone() throws {
        for name in zones {
            let zone = try XCTUnwrap(TimeZone(identifier: name))
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = zone
            for day in days {
                let date = try XCTUnwrap(PickerDay.date(for: day, timeZone: zone))
                let parts = calendar.dateComponents([.year, .month, .day, .hour], from: date)
                let shown = String(
                    format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0
                )
                XCTAssertEqual(shown, day, name)
                XCTAssertEqual(parts.hour, 12, name)
                XCTAssertEqual(PickerDay.isoDay(from: date, timeZone: zone), day, name)
            }
        }
    }

    /// The picker may hand back any time of the chosen day.
    func testAnyTimeOfTheDayBelongsToIt() throws {
        let zone = try XCTUnwrap(TimeZone(identifier: "Pacific/Auckland"))
        let noon = try XCTUnwrap(PickerDay.date(for: "2026-01-15", timeZone: zone))
        XCTAssertEqual(PickerDay.isoDay(from: noon.addingTimeInterval(-11 * 3_600), timeZone: zone), "2026-01-15")
        XCTAssertEqual(PickerDay.isoDay(from: noon.addingTimeInterval(11 * 3_600), timeZone: zone), "2026-01-15")
    }

    func testWhatIsNoDayYieldsNoDate() {
        XCTAssertNil(PickerDay.date(for: ""))
        XCTAssertNil(PickerDay.date(for: "2026-02-30"))
    }
}
