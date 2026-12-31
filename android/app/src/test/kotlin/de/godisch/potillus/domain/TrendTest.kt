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
package de.godisch.potillus.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class TrendTest {

    @Test fun `lower current average than previous is DOWN`() {
        assertEquals(Trend.DOWN, Trend.of(currentAvg = 18.8, currentDays = 10, prevAvg = 20.0, hasBaseline = true))
    }

    @Test fun `higher current average than previous is UP`() {
        assertEquals(Trend.UP, Trend.of(currentAvg = 22.4, currentDays = 10, prevAvg = 20.0, hasBaseline = true))
    }

    @Test fun `equal at 0_1 g precision is FLAT`() {
        // Exactly equal.
        assertEquals(Trend.FLAT, Trend.of(currentAvg = 20.0, currentDays = 10, prevAvg = 20.0, hasBaseline = true))
        // Different in the raw value but equal once rounded to 0.1 g (20.04 → 20.0,
        // 19.96 → 20.0) → still FLAT.
        assertEquals(Trend.FLAT, Trend.of(currentAvg = 20.04, currentDays = 10, prevAvg = 19.96, hasBaseline = true))
    }

    @Test fun `a 0_1 g difference is enough to show a trend`() {
        assertEquals(Trend.DOWN, Trend.of(currentAvg = 19.9, currentDays = 10, prevAvg = 20.0, hasBaseline = true))
        assertEquals(Trend.UP, Trend.of(currentAvg = 20.1, currentDays = 10, prevAvg = 20.0, hasBaseline = true))
    }

    @Test fun `no previous period is FLAT but a dry one is a baseline`() {
        // No previous period at all (before the statistics floor) → no arrow,
        // whatever the numbers say.
        assertEquals(Trend.FLAT, Trend.of(currentAvg = 18.8, currentDays = 10, prevAvg = 0.0, hasBaseline = false))
        assertEquals(Trend.FLAT, Trend.of(currentAvg = 18.8, currentDays = 10, prevAvg = 20.0, hasBaseline = false))
        // A previous period that exists but was dry IS a baseline: a rise from it
        // is UP, dry against dry is FLAT.
        assertEquals(Trend.UP, Trend.of(currentAvg = 18.8, currentDays = 10, prevAvg = 0.0, hasBaseline = true))
        assertEquals(Trend.FLAT, Trend.of(currentAvg = 0.0, currentDays = 10, prevAvg = 0.0, hasBaseline = true))
    }

    @Test fun `a current period without a counted day is FLAT`() {
        // The first of the month before anything is logged: the average is 0.0
        // because there is no day to divide by, not because less was drunk.
        assertEquals(Trend.FLAT, Trend.of(currentAvg = 0.0, currentDays = 0, prevAvg = 20.0, hasBaseline = true))
        assertEquals(Trend.DOWN, Trend.of(currentAvg = 0.0, currentDays = 1, prevAvg = 20.0, hasBaseline = true))
    }
}
