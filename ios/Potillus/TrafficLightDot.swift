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

import PotillusKit
import SwiftUI

// =============================================================================
// TrafficLightDot – "how many more of this drink fit?" as a 12-pt dot
// =============================================================================
//
// The SwiftUI counterpart of Android's TrafficLightDot. Same three states and
// the same two styles.
//
// COLOUR (always): green / amber / red from `StatusPalette`, the measured
//   values Android's TrafficLightDot draws (successColor / warningColor /
//   dangerRedColor). NOT `Emphasis.tint`: that palette paints the Today screen's
//   limit bars, whose calm state is the app tint (blue), and with it a "servings
//   remain" dot would read blue here and green on Android. See `color` below.
//
// SYMBOLS (opt-in, Settings → Appearance → alternative status symbols): the dot
//   adds a glyph that encodes the state by SHAPE as well as hue, for red–green
//   colour-vision deficiency (WCAG 1.4.1): a cross for red, an up-arrow for
//   green, a "1" for yellow. The glyph is black on green and amber and white on
//   red, as on Android; see `glyphColor`. The specular highlight of the plain
//   style is dropped so it does not compete with the glyph.
//
// ACCESSIBILITY (either style): the dot is one element carrying a localised
//   description of the capacity state, so VoiceOver speaks what sighted users
//   read from the colour or glyph — the glyph itself is decorative.
// =============================================================================

struct TrafficLightDot: View {

    /// The pre-computed status for this drink's serving.
    let light: TrafficLight

    /// When `true`, overlay the colour-blind glyph (flat style); when `false`,
    /// draw the plain coloured sphere. Threaded from `alternativeStatusSymbols`.
    var useSymbols = false

    @Environment(\.appLocale) private var locale

    private static let size: CGFloat = 12

    private var color: Color {
        switch light {
        // A traffic light's calm state is GREEN, not the app's blue accent. The
        // three states match Android's TrafficLightDot: green / amber / red.
        case .green: return .statusSuccess
        case .yellow: return .statusWarning
        case .red: return .statusDanger
        }
    }

    /// The colour-blind glyph, or `nil` for yellow (drawn as a "1" text instead,
    /// since there is no single-digit SF Symbol that reads as a bare numeral).
    private var symbol: String? {
        switch light {
        case .red: return "xmark"
        case .green: return "arrow.up"
        case .yellow: return nil
        }
    }

    /// The glyph's colour, chosen for contrast with the dot beneath it.
    ///
    /// Black on green and amber, white on red, in both appearances: the choice
    /// Android's TrafficLightDot makes. Dark mode decides it. There white reaches
    /// 2.78 : 1 on the green and 2.22 : 1 on the amber, below the 3 : 1 a graphic
    /// needs (WCAG 1.4.11), and black 7.56 and 9.48. In light mode black still has
    /// 4.10 on the green and 5.50 on the amber, so the glyph need not change with
    /// the appearance.
    private var glyphColor: Color {
        switch light {
        case .green, .yellow: return .black
        case .red: return .white
        }
    }

    private var statusDescription: String {
        TrafficLightDot.statusDescription(for: light, locale: locale)
    }

    /// The spoken capacity state, as a plain string.
    ///
    /// `static` so a row that speaks as ONE sentence can name the state its dot
    /// shows without repeating the mapping — the drinks list does exactly that,
    /// and hides the dot itself. The dot keeps this as its own label wherever it
    /// stands alone.
    static func statusDescription(for light: TrafficLight, locale: Locale) -> String {
        switch light {
        case .green: return Loc.string("Within your limits", locale: locale)
        case .yellow: return Loc.string("Almost at your limit", locale: locale)
        case .red: return Loc.string("Limit reached", locale: locale)
        }
    }

    var body: some View {
        ZStack {
            Circle().fill(color)

            if useSymbols {
                glyph
            } else {
                // Specular highlight: a small, semi-transparent white circle set
                // to the upper-left fakes a convex ball lit from ten o'clock —
                // radius 35 % and offset 28 % per axis, matching the Android dot.
                Circle()
                    .fill(Color.white.opacity(0.52))
                    .frame(width: Self.size * 0.35, height: Self.size * 0.35)
                    .offset(x: -Self.size * 0.14, y: -Self.size * 0.14)
            }
        }
        .frame(width: Self.size, height: Self.size)
        .accessibilityElement()
        .accessibilityLabel(statusDescription)
    }

    @ViewBuilder
    private var glyph: some View {
        // Decorative: the dot's accessibility label already carries the meaning.
        if let symbol {
            Image(systemName: symbol)
                .font(.system(size: Self.size * 0.66, weight: .bold))
                .foregroundStyle(glyphColor)
        } else {
            Text(verbatim: "1")
                .font(.system(size: Self.size * 0.66, weight: .bold))
                .foregroundStyle(glyphColor)
        }
    }
}
