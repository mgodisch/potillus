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

/// The note that the app is locked by hand has to outlive the object that wrote it.
/// Its own `UserDefaults` suite keeps the tests off the real one.
@MainActor
final class ManualLockStoreTests: XCTestCase {

    private let suiteName = "ManualLockStoreTests"
    private var defaults: UserDefaults!

    override func setUp() {
        super.setUp()
        defaults = UserDefaults(suiteName: suiteName)
        defaults.removePersistentDomain(forName: suiteName)
    }

    override func tearDown() {
        defaults.removePersistentDomain(forName: suiteName)
        super.tearDown()
    }

    func testNothingIsLockedAtFirst() {
        XCTAssertFalse(ManualLockStore(defaults: defaults).isSet)
    }

    func testTheNoteOutlivesTheStoreThatWroteIt() {
        ManualLockStore(defaults: defaults).isSet = true
        XCTAssertTrue(ManualLockStore(defaults: defaults).isSet)

        ManualLockStore(defaults: defaults).isSet = false
        XCTAssertFalse(ManualLockStore(defaults: defaults).isSet)
    }
}
