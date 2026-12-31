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
// AppLockPromptTest.kt – when the app asks for authentication before it opens
// =============================================================================
//
// MainActivity needs a device, this decision does not. The iOS counterpart is a
// state machine rather than a function; AppLockModelTests covers it there.
// =============================================================================

import org.junit.Assert.assertEquals
import org.junit.Test

class AppLockPromptTest {

    private fun prompt(
        lockEnabled: Boolean = false,
        lockedByHand: Boolean = false,
        authenticated: Boolean = false,
        expired: Boolean = false,
    ) = AppLock.requiresPrompt(lockEnabled, lockedByHand, authenticated, expired)

    @Test
    fun `without any lock the app opens`() {
        assertEquals(false, prompt())
        assertEquals(false, prompt(expired = true))
    }

    @Test
    fun `the setting asks at the start and after a long absence`() {
        assertEquals(true, prompt(lockEnabled = true))
        assertEquals(false, prompt(lockEnabled = true, authenticated = true))
        assertEquals(true, prompt(lockEnabled = true, authenticated = true, expired = true))
    }

    /** Closing and reopening the app must not open a lock set from the menu. */
    @Test
    fun `a lock set by hand asks although the setting is off`() {
        assertEquals(true, prompt(lockedByHand = true))
    }

    /**
     * The note on disk is taken back a moment after the prompt succeeded. An Activity
     * recreated in between, by a rotation for example, must not ask a second time.
     */
    @Test
    fun `unlocking counts before the note on disk is gone`() {
        assertEquals(false, prompt(lockedByHand = true, authenticated = true))
    }
}
