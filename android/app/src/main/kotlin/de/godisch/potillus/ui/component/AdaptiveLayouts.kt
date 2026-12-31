/* vim: set et ts=4:
 * =============================================================================
 * Libellus Potionis - Privacy-Friendly Alcohol Tracker
 * Copyright (c) 2026-2027 Martin A. Godisch <martin@godisch.de>
 * =============================================================================
 *
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
 * details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * In addition, as permitted by section 7 of the GNU General Public License,
 * this program may carry additional permissions; any such permissions that
 * apply to it are stated in the accompanying COPYING.md file.
 *
 * =============================================================================
 */
package de.godisch.potillus.ui.component

// =============================================================================
// AdaptiveLayouts.kt – rows that give way when the text grows
// =============================================================================
//
// WHY A ROW IS NOT ENOUGH
//   A Row divides the width it has. With `weight(1f)` on every child it does so
//   without asking what the children need, so a button whose word is wider than
//   its share breaks the word in the middle. That happens at 200 % text size, on
//   a small display, and in Russian at the default size.
//
// WHY NOT FlowRow
//   FlowRow is the right tool where the children differ in width and each one may
//   move to a line of its own; this app uses it for such rows. It cannot promise
//   EQUAL columns, though: it decides about the line break from the widths the
//   children ask for, and `weight` hands out equal shares only afterwards. Two
//   buttons can pass the first test and still be too narrow after the second.
// =============================================================================

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Lays its children out in [columns] equal columns, or one below the other when
 * the widest of them does not fit into a column on a single line.
 *
 * All or nothing: either every child sits in a column or none does. Deciding per
 * line would give a list whose lines are built differently.
 *
 * The children keep their order, line by line, so a screen reader meets them the
 * way the eye does. Each one is measured with a fixed width and centred in its
 * line; `placeRelative` mirrors the columns in a right-to-left layout.
 *
 * Must be used where the width is bounded, as inside a card or a list.
 *
 * @param columns           Number of columns while everything fits.
 * @param modifier          Optional layout modifier.
 * @param horizontalSpacing Gap between two columns.
 * @param verticalSpacing   Gap between two lines. Nought by default: buttons and
 *                          chips reserve a touch target of 48 dp and bring their
 *                          distance with them.
 * @param content           The children, each of them one cell.
 */
@Composable
fun AdaptiveGrid(
    columns: Int,
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier.fillMaxWidth()) { measurables, constraints ->
        val gapX = horizontalSpacing.roundToPx()
        val gapY = verticalSpacing.roundToPx()
        val width = constraints.maxWidth
        val columnWidth = (width - gapX * (columns - 1)) / columns

        // The width a child would take with all its text on one line.
        val widest = measurables.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0
        val fits = widest <= columnWidth
        val cellWidth = if (fits) columnWidth else width
        val lines = measurables
            .map { it.measure(Constraints(minWidth = cellWidth, maxWidth = cellWidth)) }
            .chunked(if (fits) columns else 1)

        val lineHeights = lines.map { line -> line.maxOf { it.height } }
        val height = lineHeights.sum() + gapY * (lines.size - 1).coerceAtLeast(0)
        layout(width, height) {
            var y = 0
            lines.forEachIndexed { row, line ->
                line.forEachIndexed { column, cell ->
                    cell.placeRelative(
                        x = column * (cellWidth + gapX),
                        y = y + (lineHeights[row] - cell.height) / 2,
                    )
                }
                y += lineHeights[row] + gapY
            }
        }
    }
}
