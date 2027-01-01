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
package de.godisch.potillus.screenshot

import tools.fastlane.screengrab.ScreenshotCallback
import tools.fastlane.screengrab.ScreenshotStrategy
import androidx.test.core.app.takeScreenshot as takeScreenshotAfterRedraw

// =============================================================================
// RedrawnScreenshotStrategy.kt — full-screen capture that waits for the frame
// =============================================================================
//
// WHAT IT DOES
//   Hands screengrab a picture of the WHOLE screen, system bars included, taken
//   after the app's windows have drawn their current state once more.
//
// WHY SCREENGRAB'S OWN STRATEGY IS NOT ENOUGH
//   screengrab ships a UiAutomatorScreenshotStrategy whose single step is
//   UiAutomation.takeScreenshot(). That call copies what the display shows at that
//   moment and waits for nothing. ScreenshotTest asks the semantics and the
//   accessibility tree whether a screen is ready, and both trees change as soon as
//   Compose has APPLIED a new state. The pixels follow later: the frame has to be
//   recorded, rendered and handed to the compositor. A capture that falls into
//   this gap finds every marker in place and still saves the frame before it, for
//   example a Statistics screen without a period.
//
//   Waiting for the device to go idle does not close the gap. UiAutomation counts
//   a device as idle once no accessibility event has arrived for a while, and if
//   the last one is already old enough, the wait returns at once. An event says
//   that the tree has changed, not that the change is on the display.
//
// HOW THE GAP IS CLOSED
//   `takeScreenshot()` from androidx.test:core does three things in order:
//     1. it invalidates the root view of every window of this process (the
//        Activity and an open dialog alike),
//     2. it waits for each window's frame-commit callback, which the platform
//        calls once the content has been submitted for display,
//     3. it waits for the following frame and takes the picture through the same
//        UiAutomation call as screengrab, so size and content are the same.
//
// WHAT REMAINS OPEN
//   "Submitted" is not "visible": the compositor shows a frame shortly after it
//   was submitted. Step 3 leaves it one frame for that; the library offers no
//   stronger signal.
//
// FAILURE MODE
//   A window that does not draw within five seconds, or a system that returns no
//   picture, ends in an exception and thus in a red test. No file is written then.
// =============================================================================

/**
 * A [ScreenshotStrategy] that captures the full screen after a forced redraw of
 * all windows of the app under test. See the file header for the rationale.
 *
 * Must be used off the main thread, as `takeScreenshot()` demands; JUnit test
 * methods run on the instrumentation thread and satisfy that.
 */
internal class RedrawnScreenshotStrategy : ScreenshotStrategy {

    /**
     * Takes the picture and passes it on.
     *
     * The import alias keeps the library function apart from this method, which
     * bears the same name because screengrab's interface prescribes it.
     *
     * @param screenshotName     asset name, passed through unchanged; screengrab
     *                           derives the file name from it.
     * @param screenshotCallback receives the bitmap. screengrab's implementation
     *                           writes the PNG and recycles the bitmap, so it must
     *                           not be touched here afterwards.
     */
    override fun takeScreenshot(screenshotName: String, screenshotCallback: ScreenshotCallback) {
        screenshotCallback.screenshotCaptured(screenshotName, takeScreenshotAfterRedraw())
    }
}
