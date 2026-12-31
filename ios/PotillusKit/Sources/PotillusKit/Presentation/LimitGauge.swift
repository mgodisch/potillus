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
// LimitGauge.swift – what a progress bar should show, without knowing about UI
// =============================================================================
//
// The rules Android's `LimitBar` and `DrinkDaysBar` draw by, extracted so they
// can be tested. Android keeps them in `domain/LimitGauge.kt`, and
// `test-vectors/limit-gauge.json` holds the two to one answer sheet. The SwiftUI
// views map `Emphasis` onto colours and nothing else.
//
// TWO FRACTIONS, NOT ONE
//   The bar's FILL is clamped to 0...1, or a 130 % day would draw past the track.
//   The COLOUR is decided from the UNCLAMPED value, so the overflow still shows.
//   Conflating them would either break the layout or hide the violation.
//
// ONE QUESTION FOR ALL THREE BARS: IS THE LIMIT EXCEEDED?
//   A limit is what the user may have, so a full bar is calm and only the one
//   beyond it is red. For grams `AlcoholCalculator.isOverLimit` decides, the same
//   epsilon-guarded check the calendar dots, the statistics chart and the PDF
//   report use; the epsilon keeps a total that DISPLAYS as exactly the limit from
//   flipping red through binary floating-point drift. Drink days are whole numbers
//   and need no tolerance.
//
//   There is no colour for "nearly there". Amber belongs to the traffic-light dot,
//   where it means that exactly one more serving fits. The dot looks ahead to the
//   next drink, the bars look back at what was drunk: with four of four drink days
//   used and today dry, the bar is blue and the dot is red.
// =============================================================================

/// How a gauge should read. The view chooses the colours.
public enum Emphasis: String, Sendable, Equatable, CaseIterable {
    /// Within the limit, the limit itself included.
    case calm = "CALM"
    /// Over the limit.
    case danger = "DANGER"
}

/// Turns a total and a limit into what a progress bar needs.
public enum LimitGauge {

    /// The fill fraction, clamped to `0...1` so the bar cannot overflow its track.
    ///
    /// The clamping is a DRAWING concern. Ask `emphasis` for the truth about
    /// whether the limit was passed.
    public static func fillFraction(totalGrams: Double, limitGrams: Double) -> Double {
        min(AlcoholCalculator.limitPercent(totalGrams: totalGrams, limitGrams: limitGrams), 1.0)
    }

    /// The emphasis of a gram bar.
    ///
    /// An unconfigured limit (`<= 0`) reads as `.calm`: an empty bar, not a
    /// permanent alarm. `isOverLimit` alone would call any amount an excess of zero
    /// and turn that empty bar red.
    public static func emphasis(totalGrams: Double, limitGrams: Double) -> Emphasis {
        guard limitGrams > 0.0 else { return .calm }
        return AlcoholCalculator.isOverLimit(totalGrams: totalGrams, limitGrams: limitGrams) ? .danger : .calm
    }

    /// The fill fraction for the drink-day bar.
    public static func drinkDaysFillFraction(drinkDays: Int, maxDrinkDays: Int) -> Double {
        let denominator = Double(max(maxDrinkDays, 1))
        return min(max(Double(drinkDays) / denominator, 0.0), 1.0)
    }

    /// The emphasis of the drink-day bar.
    ///
    /// - Parameters:
    ///   - drinkDays: Days with alcohol in the trailing window, today included.
    ///   - maxDrinkDays: The allowance.
    public static func drinkDaysEmphasis(drinkDays: Int, maxDrinkDays: Int) -> Emphasis {
        drinkDays > maxDrinkDays ? .danger : .calm
    }
}
