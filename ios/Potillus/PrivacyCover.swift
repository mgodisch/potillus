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

import SwiftUI

// =============================================================================
// PrivacyCover – what the app switcher photographs
// =============================================================================
//
// Android sets FLAG_SECURE, which blanks the Recents thumbnail AND blocks active
// screenshots in one flag. iOS has no such flag. It has two SEPARATE problems, and
// this file solves the one that has a clean, public answer.
//
// WHAT THIS DOES: the app-switcher thumbnail.
//   When the app leaves the foreground, iOS snapshots the window for the switcher.
//   Placing an opaque cover over the content during the `.inactive`/`.background`
//   phases means the snapshot is of the cover, not of the diary. `.inactive` counts
//   on purpose: waiting for `.background` could photograph the diary a frame too
//   early. No private API, nothing App Review can object to.
//
// WHAT THIS DELIBERATELY DOES NOT DO: block an ACTIVE screenshot.
//   The only known way to stop a foreground screenshot on iOS is the
//   `isSecureTextEntry` trick — wrapping the UI in a secure text field so the
//   system excludes it from captures. That is undocumented behaviour, fragile
//   across iOS releases, and a poor fit for a privacy app that is meant to contain
//   no such tricks. Android gets active blocking for free because the platform
//   offers it; iOS would charge a hack for it, and we decline to pay. A user who
//   deliberately screenshots their own diary may do so.
//
// DEFAULT ON, as on Android, where FLAG_SECURE is set unless the user allows
// screenshots.
//
// WHEN IT SHOWS is decided by `AppLockModel.cover`, together with the lock, because
// the two hand over to each other when the app returns. With the lock on, the cover
// shows even if the user allows the preview. WHERE it shows is `CoverWindow`.
// =============================================================================

struct PrivacyCover: View {

    let locale: Locale

    var body: some View {
        ZStack {
            Color(.systemBackground).ignoresSafeArea()

            VStack(spacing: 12) {
                Image(systemName: "lock.shield")
                    .font(.system(size: 40))
                    .foregroundStyle(.secondary)
                Text("Libellus Potionis")
                    .font(.headline)
                    .foregroundStyle(.secondary)
            }
        }
    }
}
