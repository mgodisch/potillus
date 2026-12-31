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
 * INSTRUMENTED UI TEST — Tab leads out of the text fields of the dialogs
 *
 * WHAT IS UNDER TEST
 *   Compose takes Tab for itself in a text field that can hold several lines and
 *   types a tab character. Someone working with a keyboard then cannot leave the
 *   field, let alone reach "Save". The number fields are therefore single-line,
 *   and the note catches the key itself (see KEYBOARD in Dialogs.kt).
 *
 * WHY THE NOTE IS TESTED BY ITS TEXT AND NOT BY THE FOCUS
 *   Below the note there are only buttons, and buttons take no focus while the
 *   device is in touch mode, as it is during a test run. Where the focus goes from
 *   there depends on the device; that no tab character arrives does not.
 *
 * See [EntryListItemUiTest] for how Compose UI tests work in this project.
 *
 * RUNNING
 *   ./gradlew connectedDebugAndroidTest   (requires a connected device/emulator)
 */
package de.godisch.potillus.ui.component

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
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

/** The Tab key in [AddEditEntryDialog] and [AddEditDrinkDialog]. */
@RunWith(AndroidJUnit4::class)
class DialogKeyboardUiTest {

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

    private fun setEntryDialog() {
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
    }

    /** Focuses the field labelled [label], presses Tab and returns the field. */
    private fun pressTabIn(label: Int) = composeTestRule.onNodeWithText(context.getString(label)).apply {
        performScrollTo()
        requestFocus()
        assertIsFocused()
        performKeyInput { pressKey(Key.Tab) }
    }

    @Test
    fun entryDialog_tabLeavesTheVolumeField() {
        setEntryDialog()
        pressTabIn(R.string.volume_ml_unit).assertIsNotFocused()
    }

    @Test
    fun entryDialog_tabTypesNothingIntoTheNote() {
        setEntryDialog()
        pressTabIn(R.string.note)
        composeTestRule.onNodeWithText("\t", substring = true).assertDoesNotExist()
    }

    @Test
    fun drinkDialog_tabLeavesTheNumberFields() {
        composeTestRule.setContent {
            PotillusTheme {
                AddEditDrinkDialog(drink = pils, onSave = { _, _, _, _ -> }, onDismiss = {})
            }
        }
        pressTabIn(R.string.volume_ml).assertIsNotFocused()
        pressTabIn(R.string.alcohol_percent).assertIsNotFocused()
    }
}
