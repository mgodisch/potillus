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

// =============================================================================
// DrinkMergeVectorTest.kt – cross-platform parity suite for the MERGE matching
// =============================================================================
//
// Asserts `DrinkMerge` against `test-vectors/drink-merge.json`, the file the iOS
// suite loads too (`DrinkMergeVectorTest.swift` against PotillusKit's DrinkMerge).
//
// The second test is what the first one is for: whatever a case says, merging the
// same file again must give the same answer and add no drink. The cases state the
// answer for one merge, the test derives the catalogue after it.
// =============================================================================

import de.godisch.potillus.domain.model.DrinkDefinition
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class DrinkMergeVectorTest {

    private companion object {
        val VECTORS = SharedTestVectors.load("drink-merge")

        fun cases(): List<JSONObject> = VECTORS.getJSONArray("cases").objects()

        fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

        fun JSONObject.drinks(key: String): List<DrinkDefinition> = getJSONArray(key).objects().map {
            DrinkDefinition(
                id = it.getLong("id"),
                name = it.getString("name"),
                volumeMl = it.getInt("volumeMl"),
                alcoholPercent = it.getDouble("alcoholPercent"),
            )
        }

        fun JSONObject.expected(): List<DrinkMerge.Target> = getJSONArray("expected").objects().map {
            if (it.has("local")) {
                DrinkMerge.Target.Existing(it.getLong("local"))
            } else {
                DrinkMerge.Target.New(it.getInt("new"))
            }
        }
    }

    @Test
    fun `the targets match the shared vectors`() {
        cases().forEach { case ->
            assertEquals(
                case.getString("description"),
                case.expected(),
                DrinkMerge.targets(case.drinks("backup"), case.drinks("local")),
            )
        }
    }

    @Test
    fun `a second merge finds every drink where the first one put it`() {
        cases().forEach { case ->
            val backup = case.drinks("backup")
            val local = case.drinks("local")
            val first = DrinkMerge.targets(backup, local)

            // The rows the import inserts: fresh ids above every local one.
            val firstFreeId = (local.maxOfOrNull { it.id } ?: 0L) + 1L
            val insertedIds = first.filterIsInstance<DrinkMerge.Target.New>().distinct()
                .withIndex().associate { (offset, target) -> target.index to firstFreeId + offset }
            val merged = local + insertedIds.map { (index, id) -> backup[index].copy(id = id) }

            val expected = first.map { target ->
                when (target) {
                    is DrinkMerge.Target.Existing -> target
                    is DrinkMerge.Target.New -> DrinkMerge.Target.Existing(insertedIds.getValue(target.index))
                }
            }
            assertEquals(case.getString("description"), expected, DrinkMerge.targets(backup, merged))
        }
    }
}
