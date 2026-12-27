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

import SwiftUI

// =============================================================================
// FailureAlert – one alert for a failed write, shown where the user is
// =============================================================================
//
// WHY A SCREEN NEEDS IT TWICE
//   An entry or a drink is saved from a sheet, and the sheet stays open when the
//   write fails, so the input is not lost. An alert attached to the screen
//   BEHIND the sheet cannot appear at that moment: the screen's controller is
//   already presenting the sheet, and UIKit refuses a second presentation from
//   the same controller ("which is already presenting …" in the console). Until
//   v0.86.0 the Today screen and the Drinks screen's log sheet had only that
//   alert, so Save could appear to do nothing.
//
//   The alert therefore hangs in two places that share one model value: on the
//   content of each sheet, and on the screen itself for the writes made without
//   a sheet (deleting, starring, the favourites row).
//
// WHY `isActive`
//   With both attached, both would react to the same value. The screen passes
//   `isActive: false` while one of its sheets is open, which leaves exactly one
//   alert that may present.
//
// WHY A MODIFIER VALUE AND NOT A `View` METHOD
//   Each screen builds the value in one small function — title, failure, what OK
//   does — and applies it with `.modifier(…)` in both places. The long modifier
//   chains of the screens stay as cheap to type-check as they were.
// =============================================================================

/// Presents `failure` as an alert until the user acknowledges it.
struct FailureAlert: ViewModifier {

    /// The localized headline. The body is the raw reason; see the content
    /// policy on `TodayModel.failure`.
    let title: String

    /// The model's failure, or `nil` while there is nothing to report.
    let failure: String?

    /// The in-app language, for the OK button.
    let locale: Locale

    /// Whether this attachment may present; see the header.
    let isActive: Bool

    /// Clears the failure in the model. The models expose it as `private(set)`,
    /// so without this call the alert's still-true `isPresented` binding could
    /// present it again.
    let acknowledge: () -> Void

    func body(content: Content) -> some View {
        content.alert(
            title,
            isPresented: .constant(isActive && failure != nil),
            presenting: failure
        ) { _ in
            Button(Loc.string("OK", locale: locale), role: .cancel) { acknowledge() }
        } message: { reason in
            Text(reason)
        }
    }
}
