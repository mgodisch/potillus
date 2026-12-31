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

/// What saving the edit sheet does to a stored entry (`EntryEdit`).
///
/// The entry below was logged as a 5.0 % beer; the catalogue has since raised
/// the beer to 5.5 % and renamed it. Every test edits that entry through the
/// values the sheet would hand over. Android's `EntryEditTest` holds the same
/// cases.
final class EntryEditTests: XCTestCase {

    private let recorded = ConsumptionEntry(
        id: 3, drinkId: 1, drinkName: "Lager", volumeMl: 500, alcoholPercent: 5.0,
        gramsAlcohol: 19.7,
        timestampMillis: 1_773_515_737_250,  // 2026-03-14 20:15:37.250 at +01:00
        logicalDate: "2026-03-14", note: "", utcOffsetSeconds: 3_600
    )

    private let lagerToday = DrinkDefinition(id: 1, name: "Lager (new recipe)", volumeMl: 500, alcoholPercent: 5.5)
    private let wine = DrinkDefinition(id: 2, name: "Red Wine", volumeMl: 200, alcoholPercent: 13.0)

    /// 2026-03-14 20:15:00.000 at +01:00: the reading as the sheet shows it.
    private let shownReading: Int64 = 1_773_515_700_000

    func testANoteOnlyEditKeepsTheSnapshotAndTheTimestamp() {
        let saved = EntryEdit.apply(
            recorded, drink: lagerToday, volumeMl: 500,
            timestampMillis: shownReading, utcOffsetSeconds: 3_600, note: "with friends"
        )
        var expected = recorded
        expected.note = "with friends"
        XCTAssertEqual(saved, expected)
    }

    func testAVolumeEditKeepsTheRecordedStrengthAndRecomputesTheGrams() {
        let saved = EntryEdit.apply(
            recorded, drink: lagerToday, volumeMl: 330,
            timestampMillis: shownReading, utcOffsetSeconds: 3_600, note: ""
        )
        XCTAssertEqual(saved.drinkName, "Lager")
        XCTAssertEqual(saved.alcoholPercent, 5.0)
        XCTAssertEqual(saved.gramsAlcohol, 13.0, accuracy: 1e-9)
    }

    func testPickingAnotherDrinkTakesThatDrinksCurrentSnapshot() {
        let saved = EntryEdit.apply(
            recorded, drink: wine, volumeMl: 200,
            timestampMillis: shownReading, utcOffsetSeconds: 3_600, note: ""
        )
        XCTAssertEqual(saved.drinkId, 2)
        XCTAssertEqual(saved.drinkName, "Red Wine")
        XCTAssertEqual(saved.alcoholPercent, 13.0)
        XCTAssertEqual(saved.gramsAlcohol, 20.5, accuracy: 1e-9)
    }

    func testAChangedTimeReplacesTheTimestamp() {
        let nineOClock: Int64 = 1_773_518_400_000  // 21:00 at +01:00
        let saved = EntryEdit.apply(
            recorded, drink: lagerToday, volumeMl: 500,
            timestampMillis: nineOClock, utcOffsetSeconds: 3_600, note: ""
        )
        XCTAssertEqual(saved.timestampMillis, nineOClock)
    }

    /// The user moved the date and back: the sheet then reads the time in the
    /// device frame, here +02:00, which is a different instant.
    func testTheSameMinuteInAnotherFrameIsAChangedReading() {
        let saved = EntryEdit.apply(
            recorded, drink: lagerToday, volumeMl: 500,
            timestampMillis: shownReading - 3_600_000, utcOffsetSeconds: 7_200, note: ""
        )
        XCTAssertEqual(saved.timestampMillis, shownReading - 3_600_000)
        XCTAssertEqual(saved.utcOffsetSeconds, 7_200)
    }

    func testTheGramPreviewUsesTheRecordedStrengthOnlyForTheRecordedDrink() {
        XCTAssertEqual(EntryEdit.alcoholPercent(entry: recorded, drink: lagerToday), 5.0)
        XCTAssertEqual(EntryEdit.alcoholPercent(entry: recorded, drink: wine), 13.0)
        XCTAssertEqual(EntryEdit.alcoholPercent(entry: nil, drink: lagerToday), 5.5)
    }
}
