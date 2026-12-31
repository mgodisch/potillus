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

import de.godisch.potillus.domain.model.ConsumptionEntry
import de.godisch.potillus.domain.model.DrinkDefinition
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What saving the edit sheet does to a stored entry ([EntryEdit]).
 *
 * The entry below was logged as a 5.0 % beer; the catalogue has since raised the
 * beer to 5.5 % and renamed it. Every test edits that entry through the values
 * the sheet would hand over.
 */
class EntryEditTest {

    private val recorded = ConsumptionEntry(
        id = 3,
        drinkId = 1,
        drinkName = "Lager",
        volumeMl = 500,
        alcoholPercent = 5.0,
        gramsAlcohol = 19.7,
        // 2026-03-14 20:15:37.250 at +01:00
        timestampMillis = 1_773_515_737_250L,
        logicalDate = "2026-03-14",
        note = "",
        utcOffsetSeconds = 3_600,
    )

    private val lagerToday = DrinkDefinition(id = 1, name = "Lager (new recipe)", volumeMl = 500, alcoholPercent = 5.5)
    private val wine = DrinkDefinition(id = 2, name = "Red Wine", volumeMl = 200, alcoholPercent = 13.0)

    /** 2026-03-14 20:15:00.000 at +01:00: the reading as the sheet shows it. */
    private val shownReading = 1_773_515_700_000L

    @Test fun `a note-only edit keeps the snapshot and the timestamp`() {
        val saved = EntryEdit.apply(recorded, lagerToday, 500, shownReading, 3_600, "with friends")

        assertEquals(recorded.copy(note = "with friends"), saved)
    }

    @Test fun `a volume edit keeps the recorded strength and recomputes the grams`() {
        val saved = EntryEdit.apply(recorded, lagerToday, 330, shownReading, 3_600, "")

        assertEquals("Lager", saved.drinkName)
        assertEquals(5.0, saved.alcoholPercent, 0.0)
        assertEquals(13.0, saved.gramsAlcohol, 1e-9)
    }

    @Test fun `picking another drink takes that drink's current snapshot`() {
        val saved = EntryEdit.apply(recorded, wine, 200, shownReading, 3_600, "")

        assertEquals(2L, saved.drinkId)
        assertEquals("Red Wine", saved.drinkName)
        assertEquals(13.0, saved.alcoholPercent, 0.0)
        assertEquals(20.5, saved.gramsAlcohol, 1e-9)
    }

    @Test fun `a changed time replaces the timestamp`() {
        // 21:00 at +01:00
        val saved = EntryEdit.apply(recorded, lagerToday, 500, 1_773_518_400_000L, 3_600, "")

        assertEquals(1_773_518_400_000L, saved.timestampMillis)
    }

    @Test fun `the same minute in another frame is a changed reading`() {
        // The user moved the date and back: the sheet then reads the time in the
        // device frame, here +02:00, which is a different instant.
        val saved = EntryEdit.apply(recorded, lagerToday, 500, shownReading - 3_600_000L, 7_200, "")

        assertEquals(shownReading - 3_600_000L, saved.timestampMillis)
        assertEquals(7_200, saved.utcOffsetSeconds)
    }

    @Test fun `the gram preview uses the recorded strength only for the recorded drink`() {
        assertEquals(5.0, EntryEdit.alcoholPercent(recorded, lagerToday), 0.0)
        assertEquals(13.0, EntryEdit.alcoholPercent(recorded, wine), 0.0)
        assertEquals(5.5, EntryEdit.alcoholPercent(null, lagerToday), 0.0)
    }
}
