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
 * INSTRUMENTED UI TEST — the entry and drink dialogs scroll
 *
 * WHAT IS UNDER TEST
 *   AlertDialog cuts off content that is taller than the room between its title
 *   and its buttons. [AddEditEntryDialog] and [AddEditDrinkDialog] therefore put
 *   their fields into a scrolling column. Without it the lower fields are out of
 *   reach at 200 % text size, on a small display and in landscape.
 *
 * WHY THE TEST DOES NOT SHRINK THE SCREEN
 *   A dialog lives in a window of its own and takes size and font scale from the
 *   device, so neither can be set from the composition under test. The test asks
 *   for the property that does not depend on the device: `performScrollTo` fails
 *   if the node has no scrolling ancestor, whether or not the content overflows.
 *   How the dialogs look at 200 % remains a matter for a look at the device.
 *
 * See [EntryListItemUiTest] for how Compose UI tests work in this project.
 *
 * RUNNING
 *   ./gradlew connectedDebugAndroidTest   (requires a connected device/emulator)
 */
package de.godisch.potillus.ui.component

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.godisch.potillus.R
import de.godisch.potillus.domain.EntryDayOrigin
import de.godisch.potillus.domain.model.DrinkCategory
import de.godisch.potillus.domain.model.DrinkDefinition
import de.godisch.potillus.ui.theme.PotillusTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Scrolling of [AddEditEntryDialog] and [AddEditDrinkDialog]. */
@RunWith(AndroidJUnit4::class)
class DialogScrollUiTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** Application [Context], used only to resolve the localised field labels. */
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val pils = DrinkDefinition(
        id = 1L,
        name = "Pilsner",
        volumeMl = 500,
        alcoholPercent = 4.9,
        category = DrinkCategory.BEER,
    )

    /** The note is the last field of the entry dialog. */
    @Test
    fun entryDialog_noteFieldCanBeScrolledTo() {
        composeTestRule.setContent {
            PotillusTheme {
                AddEditEntryDialog(
                    entry = null,
                    drinks = listOf(pils),
                    logicalDay = "2026-05-29",
                    origin = EntryDayOrigin.CALENDAR,
                    onSave = { _, _, _, _, _ -> },
                    onDismiss = {},
                )
            }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.note))
            .performScrollTo()
            .assertIsDisplayed()
    }

    /** The category is the last field of the drink dialog. */
    @Test
    fun drinkDialog_categoryFieldCanBeScrolledTo() {
        composeTestRule.setContent {
            PotillusTheme {
                AddEditDrinkDialog(drink = pils, onSave = { _, _, _, _ -> }, onDismiss = {})
            }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.category))
            .performScrollTo()
            .assertIsDisplayed()
    }
}
