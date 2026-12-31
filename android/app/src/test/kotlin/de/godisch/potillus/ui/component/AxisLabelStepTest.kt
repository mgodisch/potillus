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
 *
 * UNIT TEST — which labels the axis of a bar chart shows
 *
 * [axisLabelStep] thins the labels until no two of them overlap. `LargeTextTests`
 * asks the same questions of the iOS twin, `SparseChartAxis.labelStep`.
 */
package de.godisch.potillus.ui.component

import org.junit.Assert.assertEquals
import org.junit.Test

/** Verifies [axisLabelStep] and [axisLabelLeft]. */
class AxisLabelStepTest {

    @Test fun `every label is shown while all of them fit`() {
        assertEquals(1, axisLabelStep(List(12) { 24 }, slice = 25f))
    }

    /** Touching is allowed: the labels carry their own letter spacing. */
    @Test fun `labels as wide as a slice still fit`() {
        assertEquals(1, axisLabelStep(List(12) { 25 }, slice = 25f))
    }

    @Test fun `wider labels leave out every second or third`() {
        assertEquals(2, axisLabelStep(List(12) { 45 }, slice = 25f))
        assertEquals(3, axisLabelStep(List(12) { 60 }, slice = 25f))
    }

    /** One long name between two short ones has the room the short ones leave. */
    @Test fun `neighbours are measured in pairs`() {
        assertEquals(1, axisLabelStep(listOf(20, 28, 20), slice = 25f))
    }

    @Test fun `only the first label is left where no two fit`() {
        assertEquals(3, axisLabelStep(listOf(200, 200, 200), slice = 25f))
    }

    /** A step is a stride and must never be nought. */
    @Test fun `an empty or single axis has step one`() {
        assertEquals(1, axisLabelStep(emptyList(), slice = 25f))
        assertEquals(1, axisLabelStep(listOf(200), slice = 25f))
    }

    /**
     * Labels below every seventh bar have the room of seven bars: the distance counts,
     * not the number of labels.
     */
    @Test fun `labels of a thinned series are measured against their bars`() {
        val sundays = listOf(5, 12, 19, 26)
        assertEquals(1, axisLabelStep(List(4) { 60 }, slice = 10f, bars = sundays))
        assertEquals(2, axisLabelStep(List(4) { 90 }, slice = 10f, bars = sundays))
    }

    /** Whatever the series' length, the middle of a label is the middle of its bar. */
    @Test fun `every label stands below its bar`() {
        val chartWidth = 1000f
        for (bars in 13..31) {
            val slice = chartWidth / bars
            for (bar in 0 until bars) {
                val left = axisLabelLeft(bar, width = 24, slice = slice)
                val middleOfBar = slice * bar + slice / 2
                assertEquals("bar $bar of $bars", middleOfBar, left + 12f, 0.51f)
            }
        }
    }
}
