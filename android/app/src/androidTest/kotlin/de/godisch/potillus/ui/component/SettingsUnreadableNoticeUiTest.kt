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
 * INSTRUMENTED UI TEST — SettingsUnreadableNotice
 *
 * The notice stands between the user and the whole app, so its two parts are
 * pinned: the explanation is there, and the button does what it says. When it is
 * shown is decided in MainActivity from AppPreferences.readOrNull, whose failure
 * path AppPreferencesIoSafetyTest covers on the JVM.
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.godisch.potillus.R
import de.godisch.potillus.ui.theme.PotillusTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** UI test for [SettingsUnreadableNotice]. */
@RunWith(AndroidJUnit4::class)
class SettingsUnreadableNoticeUiTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** Application [Context], used only to resolve the localised texts. */
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun explainsAndRetriesOnTap() {
        var retries = 0
        composeTestRule.setContent {
            PotillusTheme { SettingsUnreadableNotice(onRetry = { retries++ }) }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.settings_unreadable)).assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.try_again)).performScrollTo().performClick()

        // The click is queued under the v2 dispatcher; see EntryListItemUiTest.
        composeTestRule.runOnIdle { assertEquals(1, retries) }
    }
}
