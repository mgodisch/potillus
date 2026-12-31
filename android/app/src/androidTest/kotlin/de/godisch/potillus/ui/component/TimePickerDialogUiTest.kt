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
 * INSTRUMENTED UI TEST — a time can be typed as well as picked on the clock
 *
 * WHAT IS UNDER TEST
 *   [TimePickerDialog] swaps the clock face for two number fields and back. Both
 *   edit the same state, so a typed hour must arrive in `onConfirm`, a number that
 *   is no hour must not be saved, and going back to the clock must drop it.
 *
 * HOW THE NODES ARE FOUND
 *   Material supplies the swap button and the fields together with their
 *   descriptions, translated into the language of the device, so no text of ours
 *   leads to them. The swap button is the only button in the dialog that carries a
 *   description; "Save" and "Cancel" carry text, and the hour and minute boxes are
 *   radio buttons. The hour is the first of the text fields.
 *
 * See [EntryListItemUiTest] for how Compose UI tests work in this project.
 *
 * RUNNING
 *   ./gradlew connectedDebugAndroidTest   (requires a connected device/emulator)
 */
package de.godisch.potillus.ui.component

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.godisch.potillus.R
import de.godisch.potillus.ui.theme.PotillusTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The number fields of [TimePickerDialog]. */
@RunWith(AndroidJUnit4::class)
class TimePickerDialogUiTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** Application [Context], used only to resolve the localised button label. */
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** What the dialog handed to `onConfirm`, or null as long as it was not called. */
    private var confirmed: Pair<Int, Int>? = null

    @Before
    fun openDialog() {
        composeTestRule.setContent {
            PotillusTheme {
                TimePickerDialog(
                    title = "Time",
                    initialHour = 8,
                    initialMinute = 30,
                    onConfirm = { hour, minute -> confirmed = hour to minute },
                    onDismiss = {},
                )
            }
        }
    }

    /** Presses the button that swaps the clock face and the number fields. */
    private fun swapInput() {
        composeTestRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription),
        ).performClick()
    }

    private fun typeHour(text: String) {
        composeTestRule.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(text)
    }

    private fun saveButton() = composeTestRule.onNodeWithText(context.getString(R.string.save))

    @Test
    fun aTypedHourIsConfirmed() {
        swapInput()
        typeHour("21")
        saveButton().performClick()
        composeTestRule.runOnIdle { assertEquals(21 to 30, confirmed) }
    }

    @Test
    fun aTypedHourSurvivesTheWayBackToTheClock() {
        swapInput()
        typeHour("21")
        swapInput()
        saveButton().performClick()
        composeTestRule.runOnIdle { assertEquals(21 to 30, confirmed) }
    }

    @Test
    fun aNumberThatIsNoHourCannotBeSaved() {
        swapInput()
        typeHour("77")
        saveButton().assertIsNotEnabled()
    }

    @Test
    fun theClockDropsANumberThatIsNoHour() {
        swapInput()
        typeHour("77")
        swapInput()
        saveButton().assertIsEnabled().performClick()
        composeTestRule.runOnIdle { assertEquals(8 to 30, confirmed) }
    }
}
