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
// The two buttons at the top of a sheet
// =============================================================================
//
// WHAT IT IS FOR
//   Three sheets are left by one of two buttons: the entry, the drink and the
//   export range. The left one discards, the right one saves or exports.
//
// WHY SYMBOLS AND NOT WORDS
//   The title stands between the buttons, and all three share the width of the
//   sheet. Two words leave it about 110 points in German on an iPhone 18 Pro,
//   where "Getränk erfassen" needs 137, and the navigation bar cuts a title it
//   cannot fit. With symbols the title has about 230 points on the narrowest
//   supported iPhone, 375 points wide, and the longest one of all languages,
//   "Экспортировать отчёт PDF", needs 221.
//
// WHY THE WORD IS STILL PASSED IN
//   It names the button for VoiceOver and Voice Control. A `Label` keeps its title
//   as the accessibility label when only the icon is drawn, so nothing has to be
//   stated twice. The caller resolves it through `Loc`, because the literal key
//   belongs where `check-l10n-parity.py` finds it.
// =============================================================================

/// A cancel or confirm button for the toolbar of a sheet, drawn as a symbol.
struct SheetButton: View {

    /// What the button does with the sheet's input. The symbol follows from it, so
    /// the three sheets cannot use different ones for the same thing.
    enum Role {
        /// Leaves the sheet without using the input: a cross.
        case cancel
        /// Uses the input, by saving or by exporting: a check mark.
        case confirm
    }

    let role: Role
    /// The localized word for the action, spoken but not drawn.
    let title: String
    let action: () -> Void

    private var symbol: String {
        switch role {
        case .cancel: return "xmark"
        case .confirm: return "checkmark"
        }
    }

    var body: some View {
        Button(action: action) {
            Label(title, systemImage: symbol)
                .labelStyle(.iconOnly)
        }
    }
}
