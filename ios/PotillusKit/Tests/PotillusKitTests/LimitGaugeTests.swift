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

// =============================================================================
// LimitGaugeTests.swift – the bar must not lie
// =============================================================================
//
// Two failures matter here. A bar that overflows its track is ugly; a bar that
// looks calm while the limit is blown is dishonest. The clamping and the colour
// are therefore tested separately, because they are separate questions.
// =============================================================================

final class LimitGaugeTests: XCTestCase {

    // ── Fill: clamped, so the bar cannot overflow ────────────────────────────

    func testFillIsProportionalBelowTheLimit() {
        XCTAssertEqual(LimitGauge.fillFraction(totalGrams: 10, limitGrams: 20), 0.5, accuracy: 1e-9)
        XCTAssertEqual(LimitGauge.fillFraction(totalGrams: 0, limitGrams: 20), 0.0, accuracy: 1e-9)
    }

    func testFillIsClampedAtOne() {
        XCTAssertEqual(LimitGauge.fillFraction(totalGrams: 26, limitGrams: 20), 1.0, accuracy: 1e-9)
        XCTAssertEqual(LimitGauge.fillFraction(totalGrams: 1e9, limitGrams: 20), 1.0, accuracy: 1e-9)
    }

    /// An unconfigured limit must not divide by zero or draw a full bar.
    func testAnUnconfiguredLimitDrawsAnEmptyBar() {
        XCTAssertEqual(LimitGauge.fillFraction(totalGrams: 50, limitGrams: 0), 0.0, accuracy: 1e-9)
        XCTAssertEqual(LimitGauge.emphasis(totalGrams: 50, limitGrams: 0), .calm)
    }

    // ── Colour: from the UNCLAMPED value, so an overflow still shows ─────────

    func testAGramBarIsRedOnlyOverTheLimit() {
        XCTAssertEqual(LimitGauge.emphasis(totalGrams: 15.0, limitGrams: 20), .calm)
        XCTAssertEqual(LimitGauge.emphasis(totalGrams: 19.9, limitGrams: 20), .calm)
        XCTAssertEqual(LimitGauge.emphasis(totalGrams: 20.0, limitGrams: 20), .calm, "at the limit, not over it")
        XCTAssertEqual(LimitGauge.emphasis(totalGrams: 20.1, limitGrams: 20), .danger, "the smallest real exceedance")
        XCTAssertEqual(LimitGauge.emphasis(totalGrams: 26.0, limitGrams: 20), .danger)
    }

    /// The red band is `isOverLimit`, epsilon and all: drift-sized excess stays
    /// calm, excess above the epsilon is red. The inputs are the boundary cases
    /// `test-vectors/alcohol-calculator.json` pins for `isOverLimit`, so this
    /// test fails the moment the bar and the shared predicate part ways.
    func testEmphasisToleratesFloatDriftAtTheLimit() {
        XCTAssertEqual(LimitGauge.emphasis(totalGrams: 190.60000000000002, limitGrams: 190.6), .calm)
        XCTAssertEqual(LimitGauge.emphasis(totalGrams: 20.0000005, limitGrams: 20.0), .calm)
        XCTAssertEqual(LimitGauge.emphasis(totalGrams: 20.00001, limitGrams: 20.0), .danger)
    }

    /// `.danger` and `isOverLimit` must be the same statement for every
    /// configured limit, or the bar would disagree with the calendar dots, the
    /// chart and the report, which all ask the shared predicate.
    func testDangerAgreesWithIsOverLimitAcrossAGrid() {
        for limit in [1.0, 20.0, 190.6, 500.0] {
            for total in [0.0, limit * 0.5, limit - 0.1, limit, limit + 1e-9, limit + 0.1, limit * 1.3] {
                let barSaysDanger = LimitGauge.emphasis(totalGrams: total, limitGrams: limit) == .danger
                let predicateSaysOver = AlcoholCalculator.isOverLimit(totalGrams: total, limitGrams: limit)
                XCTAssertEqual(barSaysDanger, predicateSaysOver, "total=\(total) limit=\(limit)")
            }
        }
    }

    /// The bar is full at 130 %, but it is red, not calm. Clamping the fill must
    /// never clamp the meaning.
    func testAnOverflowingBarIsStillRed() {
        let total = 26.0, limit = 20.0
        XCTAssertEqual(LimitGauge.fillFraction(totalGrams: total, limitGrams: limit), 1.0, accuracy: 1e-9)
        XCTAssertEqual(LimitGauge.emphasis(totalGrams: total, limitGrams: limit), .danger)
    }

    // ── Drink days: the same question, in whole numbers ──────────────────────

    func testTheDrinkDayBarIsRedOnlyOverTheCap() {
        for maxDays in 1...7 {
            for days in 0...(maxDays + 2) {
                XCTAssertEqual(
                    LimitGauge.drinkDaysEmphasis(drinkDays: days, maxDrinkDays: maxDays),
                    days > maxDays ? .danger : .calm, "days=\(days) max=\(maxDays)"
                )
            }
        }
    }

    func testDrinkDayFillIsClampedAndSafeAgainstAZeroCap() {
        XCTAssertEqual(LimitGauge.drinkDaysFillFraction(drinkDays: 9, maxDrinkDays: 5), 1.0, accuracy: 1e-9)
        XCTAssertEqual(LimitGauge.drinkDaysFillFraction(drinkDays: 2, maxDrinkDays: 0), 1.0, accuracy: 1e-9)
        XCTAssertEqual(LimitGauge.drinkDaysFillFraction(drinkDays: 0, maxDrinkDays: 5), 0.0, accuracy: 1e-9)
    }
}
