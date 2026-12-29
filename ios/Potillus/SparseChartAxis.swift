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
import UIKit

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
//
// WHEN THE LABELS NEED MORE ROOM THAN THERE IS
//   Twelve month names fit below twelve bars at the default text size and overlap
//   from about 130 %. The axis then shows every second or third of them, in full.
//   The bars left without a label still speak their date.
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

    /// A label and the middle of its bar, in the overlay's coordinates.
    private struct Placed: Identifiable {
        let label: Label
        let centre: CGFloat

        var id: String { label.category }
    }

    func body(content: Content) -> some View {
        content
            .chartXAxis(.hidden)
            .chartOverlay { proxy in
                GeometryReader { geometry in
                    if let anchor = proxy.plotFrame {
                        let plot = geometry[anchor]
                        ForEach(shown(in: plot, of: proxy)) { placed in
                            Text(placed.label.text)
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                                .fixedSize()
                                .position(x: placed.centre, y: plot.maxY + height * 0.6)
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

    /// The labels that fit side by side, each with the middle of its bar.
    ///
    /// The widths are measured with the UIKit font of the same text style. It
    /// follows the text size of the system, as `.caption2` does, and a change of
    /// that size runs this again through `height`.
    private func shown(in plot: CGRect, of proxy: ChartProxy) -> [Placed] {
        let placed = labels.compactMap { label in
            proxy.positionRange(forX: label.category).map { band in
                Placed(label: label, centre: plot.minX + (band.lowerBound + band.upperBound) / 2)
            }
        }
        let font = UIFont.preferredFont(forTextStyle: .caption2)
        let widths = placed.map { ($0.label.text as NSString).size(withAttributes: [.font: font]).width }
        let step = Self.labelStep(widths: widths, centres: placed.map(\.centre))
        return stride(from: 0, to: placed.count, by: step).map { placed[$0] }
    }

    /// Which labels an axis can show: every one (1), every second (2), every third
    /// (3) and so on, counted from the first.
    ///
    /// The answer is the smallest step at which no two shown labels overlap. Two
    /// neighbours have room if half of the one and half of the other fit into the
    /// distance between their centres. If no step satisfies that, only the first
    /// label is left. `axisLabelStep` in Android's `ChartComponents.kt` is the same
    /// rule. `nonisolated`: it only calculates, and the tests call it from anywhere.
    nonisolated static func labelStep(widths: [CGFloat], centres: [CGFloat]) -> Int {
        let fitting = (1..<max(widths.count, 2)).first { step in
            let indices = Array(stride(from: 0, to: widths.count, by: step))
            return zip(indices, indices.dropFirst()).allSatisfy { left, right in
                (widths[left] + widths[right]) / 2 <= abs(centres[right] - centres[left])
            }
        }
        return fitting ?? max(widths.count, 1)
    }
}
