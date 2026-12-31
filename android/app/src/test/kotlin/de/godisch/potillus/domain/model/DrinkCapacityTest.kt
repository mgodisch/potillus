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
package de.godisch.potillus.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [DrinkCapacity], in particular its derived [DrinkCapacity.todayIsDrinkDay]
 * flag.
 */
class DrinkCapacityTest {

    // Deliberately NON-default limit values (the fresh-install defaults are 20 /
    // 80 / 4). A preservation test must prove the constructor stores its inputs
    // rather than returning a default, so the inputs must differ from the default.
    private fun capacity(todayGrams: Double) = DrinkCapacity(
        todayGrams = todayGrams,
        dailyLimitGrams = 23.0,
        weeklyTotalGrams = 50.0,
        weeklyLimitGrams = 137.0,
        drinkDaysThisWeek = 2,
        maxDrinkDaysPerWeek = 6,
    )

    @Test fun `todayIsDrinkDay is true when grams above zero`() {
        assertTrue(capacity(0.1).todayIsDrinkDay)
    }

    @Test fun `todayIsDrinkDay is false when no grams logged`() {
        assertFalse(capacity(0.0).todayIsDrinkDay)
    }

    @Test fun `fields are preserved`() {
        val c = capacity(12.0)
        assertEquals(12.0, c.todayGrams, 0.0)
        assertEquals(137.0, c.weeklyLimitGrams, 0.0)
        assertEquals(6, c.maxDrinkDaysPerWeek)
    }
}
