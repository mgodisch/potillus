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
 * INSTRUMENTED UI TEST — the entry dialog and the future
 *
 * WHAT IS UNDER TEST
 *   [AddEditEntryDialog] saves nothing that lies in the future and says why. The
 *   rule itself is pure and tested on the JVM (`EntrySheetDateTest`); this test
 *   covers what the dialog makes of it: the state of "Save" and the message.
 *
 * WHY TOMORROW AND NOT A FIXED DATE
 *   The dialog compares with the clock of the device. From a tapped day the dialog
 *   offers 20:00 on that day, so for tomorrow the reading lies ahead at any hour the
 *   test may run.
 *
 * See [EntryListItemUiTest] for how Compose UI tests work in this project.
 *
 * RUNNING
 *   ./gradlew connectedDebugAndroidTest   (requires a connected device/emulator)
 */
package de.godisch.potillus.ui.component

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.godisch.potillus.R
import de.godisch.potillus.domain.EntryDayOrigin
import de.godisch.potillus.domain.model.ConsumptionEntry
import de.godisch.potillus.domain.model.DrinkCategory
import de.godisch.potillus.domain.model.DrinkDefinition
import de.godisch.potillus.ui.theme.PotillusTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/** Readings that lie ahead in [AddEditEntryDialog]. */
@RunWith(AndroidJUnit4::class)
class EntryDialogFutureUiTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** Application [Context], used only to resolve the localised labels. */
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val pils = DrinkDefinition(
        id = 1L,
        name = "Pilsner",
        volumeMl = 500,
        alcoholPercent = 4.9,
        category = DrinkCategory.BEER,
    )

    private fun setDialog(logicalDay: String, origin: EntryDayOrigin, entry: ConsumptionEntry? = null) {
        composeTestRule.setContent {
            PotillusTheme {
                AddEditEntryDialog(
                    entry = entry,
                    drinks = listOf(pils),
                    logicalDay = logicalDay,
                    origin = origin,
                    onSave = { _, _, _, _, _ -> },
                    onDismiss = {},
                )
            }
        }
    }

    private fun save() = composeTestRule.onNodeWithText(context.getString(R.string.save))

    private fun message() = composeTestRule.onNodeWithText(context.getString(R.string.entry_in_future))

    @Test
    fun aNewEntryTomorrowCannotBeSaved() {
        setDialog(LocalDate.now().plusDays(1).toString(), EntryDayOrigin.CALENDAR)
        message().assertExists()
        save().assertIsNotEnabled()
    }

    @Test
    fun aNewEntryInThePastCanBeSaved() {
        setDialog("2026-05-29", EntryDayOrigin.CALENDAR)
        message().assertDoesNotExist()
        save().assertIsEnabled()
    }

    /** An entry that came in with a backup: its amount can be corrected as it is. */
    @Test
    fun anExistingFutureEntryCanBeSavedWithItsTimeLeftAlone() {
        val tomorrow = LocalDate.now().plusDays(1).toString()
        val entry = ConsumptionEntry(
            id = 1L,
            drinkId = pils.id,
            drinkName = pils.name,
            volumeMl = pils.volumeMl,
            alcoholPercent = pils.alcoholPercent,
            gramsAlcohol = 19.3,
            timestampMillis = System.currentTimeMillis() + 24 * 60 * 60 * 1000,
            logicalDate = tomorrow,
            utcOffsetSeconds = 0,
        )
        setDialog(tomorrow, EntryDayOrigin.EDIT, entry)
        message().assertDoesNotExist()
        save().assertIsEnabled()
    }
}
