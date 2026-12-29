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

import Charts
import SwiftUI

// =============================================================================
// SparseChartAxis – labels for some of a chart's bars
// =============================================================================
//
// WHY NOT `chartXAxis` WITH `AxisMarks`
//   The bars of the consumption chart stand on a nominal scale: one band per
//   bucket, named by its date. Swift Charts labelled every band of it, also when
//   `AxisMarks(values:)` named six, and cut each label off at the width of its
//   band. Over a month that left thirty numbers of which only the first digit
//   could be read (App Store screenshot of v0.86.0).
//
//   So the chart's own axis is switched off and the labels are drawn here. The
//   chart still says WHERE: `ChartProxy` gives the range a category covers, and
//   the label is centred below it, as wide as it needs to be.
// =============================================================================

/// Replaces a chart's x-axis with the given labels, each below its category.
struct SparseChartAxis: ViewModifier {

    struct Label: Equatable {
        /// The x value of the bar, exactly as the chart's marks carry it.
        let category: String
        let text: String
    }

    let labels: [Label]

    /// Room for one line below the plot. Grows with the text size.
    @ScaledMetric(relativeTo: .caption2) private var height: CGFloat = 20

    func body(content: Content) -> some View {
        content
            .chartXAxis(.hidden)
            .chartOverlay { proxy in
                GeometryReader { geometry in
                    if let anchor = proxy.plotFrame {
                        let plot = geometry[anchor]
                        ForEach(labels, id: \.category) { label in
                            if let band = proxy.positionRange(forX: label.category) {
                                Text(label.text)
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                                    .fixedSize()
                                    .position(
                                        x: plot.minX + (band.lowerBound + band.upperBound) / 2,
                                        y: plot.maxY + height * 0.6
                                    )
                            }
                        }
                    }
                }
                // Each bar speaks its own date; the labels would only repeat it.
                .accessibilityHidden(true)
                .allowsHitTesting(false)
            }
            // The labels are drawn beyond the chart's own bounds, into this.
            .padding(.bottom, height)
    }
}
