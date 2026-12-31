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

import UIKit
import XCTest

@testable import Potillus

/// The parts of the layout for large text and right-to-left that can be decided
/// without looking at a screen. How the screens look at 200 % remains a matter for
/// a look at the device.
final class LargeTextTests: XCTestCase {

    // ── Chart axis ───────────────────────────────────────────────────────────
    //
    // `AxisLabelStepTest` asks the same questions of the Android twin.

    /// The step for `widths` below bars that stand `slice` points apart.
    private func step(_ widths: [CGFloat], slice: CGFloat) -> Int {
        SparseChartAxis.labelStep(
            widths: widths,
            centres: widths.indices.map { (CGFloat($0) + 0.5) * slice }
        )
    }

    func testEveryLabelIsShownWhileAllOfThemFit() {
        XCTAssertEqual(step(Array(repeating: 24, count: 12), slice: 25), 1)
        XCTAssertEqual(step(Array(repeating: 25, count: 12), slice: 25), 1, "touching is allowed")
    }

    func testWiderLabelsLeaveOutEverySecondOrThird() {
        XCTAssertEqual(step(Array(repeating: 45, count: 12), slice: 25), 2)
        XCTAssertEqual(step(Array(repeating: 60, count: 12), slice: 25), 3)
    }

    /// One long name between two short ones has the room the short ones leave.
    func testNeighboursAreMeasuredInPairs() {
        XCTAssertEqual(step([20, 28, 20], slice: 25), 1)
    }

    func testOnlyTheFirstLabelIsLeftWhereNoTwoFit() {
        XCTAssertEqual(step([200, 200, 200], slice: 25), 3)
    }

    /// The step is a stride, and a stride of nought does not return.
    func testAnEmptyOrSingleAxisHasStepOne() {
        XCTAssertEqual(step([], slice: 25), 1)
        XCTAssertEqual(step([200], slice: 25), 1)
    }

    /// In a right-to-left chart the centres fall from label to label.
    func testTheDirectionOfTheAxisDoesNotMatter() {
        XCTAssertEqual(SparseChartAxis.labelStep(widths: [45, 45, 45], centres: [60, 35, 10]), 2)
    }

    // ── Paging arrows ────────────────────────────────────────────────────────

    /// A symbol named after a direction of reading turns with the layout, one named
    /// after a side does not. A name that does not exist draws nothing and fails no
    /// build, so it is looked up as well.
    func testThePagingArrowsFollowTheLayoutDirection() {
        for direction in [PagerArrow.Direction.backward, .forward] {
            let name = direction.systemImage
            XCTAssertFalse(name.hasSuffix("left") || name.hasSuffix("right"), name)
            XCTAssertNotNil(UIImage(systemName: name), name)
        }
    }
}
