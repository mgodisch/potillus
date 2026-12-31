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
package de.godisch.potillus.util

import de.godisch.potillus.domain.model.DrinkCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Branch tests for [BackupManager.parseBackupJson] covering absent keys: the two
 * lists, which are required, and a drink's optional fields (id, isPreset,
 * isFavorite, category), which must fall back to their defaults.
 */
class BackupManagerParseDefaultsTest {

    /**
     * A JSON file that lacks one of the two lists is not a backup. Accepting it as
     * an empty one would let "Replace" delete everything on the device. The first
     * case is the smallest such file, the last two name the key but hold no list.
     */
    @Test fun `a file without both lists is rejected as ReadError`() {
        listOf(
            """{}""",
            """{"version":1}""",
            """{"version":3,"drinks":[]}""",
            """{"version":3,"entries":[]}""",
            """{"version":3,"drinks":null,"entries":[]}""",
            """{"version":3,"drinks":[],"entries":{}}""",
        ).forEach { json ->
            val result = BackupManager.parseBackupJson(json)
            assertTrue(json, result.error is BackupManager.ImportError.ReadError)
        }
    }

    /**
     * A file written with the export switch off has no `settings` key, and that
     * absence must reach the caller as a null rather than as a block of defaults.
     * The caller then leaves the local preferences alone; defaults would overwrite
     * them with values the exporting device never chose. This is the property the
     * "Include settings" switch rests on, from both ports.
     */
    @Test fun `backup without a settings block yields no settings`() {
        val json = """{"version":3,"drinks":[],"entries":[]}"""
        val result = BackupManager.parseBackupJson(json)
        assertNull(result.error)
        assertNull(result.settings)
    }

    @Test fun `a drink with only required fields uses defaults`() {
        val json = """{"version":1,"drinks":[{"name":"Beer","volumeMl":500,"alcoholPercent":5.0}],"entries":[]}"""
        val result = BackupManager.parseBackupJson(json)
        assertNull(result.error)
        assertEquals(1, result.drinks.size)
        val drink = result.drinks.first()
        assertEquals(0L, drink.id) // id absent -> 0
        assertFalse(drink.isPreset) // isPreset absent -> false
        assertFalse(drink.isFavorite) // isFavorite absent -> false
        assertEquals(DrinkCategory.OTHER, drink.category) // category absent -> OTHER
    }
}
