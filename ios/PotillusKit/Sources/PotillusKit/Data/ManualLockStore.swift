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
// ManualLockStore.swift – remembers that the user locked the app by hand
// =============================================================================
//
// "Lock app" in the menu is a promise: nobody opens the app without unlocking it.
// Kept in memory alone, the promise would end with the process, and swiping the
// app away in the switcher would be enough to open it again.
//
// WHY NOT A FIELD OF `AppSettings`
//   It is a state, not a setting. `AppSettings` travels in the JSON backup, and a
//   backup must not lock another device.
//
// WHY UserDefaults, WHEN THE SETTINGS ARE ENCRYPTED
//   One Boolean that says nothing about the user or the diary, as with the marker
//   in `BackupExclusion`. It also stays readable while the encrypted settings are
//   not. Whoever can alter the app's container can read the database beside it.
// =============================================================================

/// Holds whether the app is locked by hand. A protocol, so the tests of
/// `AppLockModel` need no `UserDefaults`.
@MainActor
public protocol ManualLockStoring: AnyObject {
    /// `true` from "Lock app" until the next successful prompt.
    var isSet: Bool { get set }
}

/// The lasting store the app uses.
@MainActor
public final class ManualLockStore: ManualLockStoring {

    static let key = "appLock.lockedByHand"

    private let defaults: UserDefaults

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public var isSet: Bool {
        get { defaults.bool(forKey: Self.key) }
        set { defaults.set(newValue, forKey: Self.key) }
    }
}
