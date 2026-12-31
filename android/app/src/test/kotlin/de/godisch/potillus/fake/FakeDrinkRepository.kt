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
package de.godisch.potillus.fake

import de.godisch.potillus.data.repository.IDrinkRepository
import de.godisch.potillus.domain.model.DrinkDefinition
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

// See FakeEntryRepository.kt for the rationale behind Fake vs Mock.

class FakeDrinkRepository(
    initialDrinks: List<DrinkDefinition> = emptyList(),
) : IDrinkRepository {

    private val _drinks = MutableStateFlow(initialDrinks)
    override val drinks: Flow<List<DrinkDefinition>> = _drinks

    private var nextId = (initialDrinks.maxOfOrNull { it.id } ?: 0L) + 1

    /**
     * Configures how many consumption entries each drink ID has.
     * Used by tests for [deleteDrink] / [countEntriesForDrink] scenarios.
     */
    var entryCounts: Map<Long, Int> = emptyMap()

    /** When set, [add], [update] and [delete] throw it; see [FakeEntryRepository.failWritesWith]. */
    var failWritesWith: Exception? = null

    // ── IDrinkRepository ─────────────────────────────────────────────────────

    override suspend fun add(drink: DrinkDefinition): Long {
        failWritesWith?.let { throw it }
        val id = nextId++
        _drinks.value = _drinks.value + drink.copy(id = id)
        return id
    }

    override suspend fun update(drink: DrinkDefinition) {
        failWritesWith?.let { throw it }
        _drinks.value = _drinks.value.map { if (it.id == drink.id) drink else it }
    }

    override suspend fun delete(drink: DrinkDefinition) {
        failWritesWith?.let { throw it }
        _drinks.value = _drinks.value.filter { it.id != drink.id }
    }

    override suspend fun countEntriesForDrink(drinkId: Long): Int = entryCounts[drinkId] ?: 0
}
