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
 * INSTRUMENTED UI TEST — layouts that adapt to text size and layout direction
 *
 * WHAT IS UNDER TEST
 *   - [AdaptiveGrid] puts its children side by side while they fit and one below
 *     the other when they do not.
 *   - The axis labels of [ValueBarChart] run from left to right in a
 *     right-to-left layout too, because the bars above them do.
 *
 * WHY THE TESTS SET WIDTHS AND NO FONT SCALE
 *   What decides is whether a child needs more width than its column has. A wider
 *   text and a narrower column ask the same question, and the width can be set
 *   exactly.
 *
 * See [EntryListItemUiTest] for how Compose UI tests work in this project.
 *
 * RUNNING
 *   ./gradlew connectedDebugAndroidTest   (requires a connected device/emulator)
 */
package de.godisch.potillus.ui.component

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.godisch.potillus.ui.theme.PotillusTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** [AdaptiveGrid] and the axis of the bar charts. */
@RunWith(AndroidJUnit4::class)
class AdaptiveLayoutUiTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** Two cells that ask for 100 dp each, in a grid of two columns and [width]. */
    private fun setGrid(width: Dp) {
        composeTestRule.setContent {
            Box(Modifier.width(width)) {
                AdaptiveGrid(columns = 2) {
                    Box(Modifier.testTag("first").width(100.dp).height(20.dp))
                    Box(Modifier.testTag("second").width(100.dp).height(20.dp))
                }
            }
        }
    }

    /** 220 dp leave 106 dp per column beside the gap of 8 dp. */
    @Test
    fun grid_placesChildrenSideBySideWhileTheyFit() {
        setGrid(220.dp)

        val first = composeTestRule.onNodeWithTag("first").getUnclippedBoundsInRoot()
        val second = composeTestRule.onNodeWithTag("second").getUnclippedBoundsInRoot()
        assertEquals("both in one line", first.top, second.top)
        assertTrue("the second to the right of the first", second.left >= first.right)
    }

    /** 180 dp leave 86 dp per column, less than the 100 dp a child asks for. */
    @Test
    fun grid_stacksChildrenThatDoNotFit() {
        setGrid(180.dp)

        val first = composeTestRule.onNodeWithTag("first").getUnclippedBoundsInRoot()
        val second = composeTestRule.onNodeWithTag("second").getUnclippedBoundsInRoot()
        assertEquals("both at the same edge", first.left, second.left)
        assertTrue("the second below the first", second.top >= first.bottom)
    }

    /** The order on screen is the order of the bars, not the mirrored one. */
    @Test
    fun chartAxis_runsLeftToRightInARightToLeftLayout() {
        val labels = listOf("Mo", "Tu", "We")
        composeTestRule.setContent {
            PotillusTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(Modifier.width(300.dp)) {
                        ValueBarChart(values = listOf(1.0, 2.0, 3.0), labelFor = { labels[it] })
                    }
                }
            }
        }

        val lefts = labels.map { composeTestRule.onNodeWithText(it).getUnclippedBoundsInRoot().left }
        assertEquals("labels from left to right", lefts.sorted(), lefts)
    }
}
