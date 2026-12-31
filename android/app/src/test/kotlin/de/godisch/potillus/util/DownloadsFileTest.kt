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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

// =============================================================================
// DownloadsFileTest – an export that fails is reported and leaves nothing behind
// =============================================================================
//
// The steps are driven with a plain string in place of the MediaStore entry; what
// is under test is their order and the way out of each of them. The write itself
// needs a device.
// =============================================================================

class DownloadsFileTest {

    /** What the steps did, in order. */
    private val log = mutableListOf<String>()

    /** Runs the function under test; [failing] names the steps that throw, and what. */
    private fun run(
        failing: Map<String, Exception> = emptyMap(),
        entry: String? = "entry",
    ): Result<String> {
        fun step(name: String) {
            log += name
            failing[name]?.let { throw it }
        }
        return DownloadsFile.createAndFill(
            create = {
                step("create")
                entry
            },
            fill = { step("fill $it") },
            discard = { step("discard $it") },
        )
    }

    @Test
    fun `a filled entry is kept`() {
        assertEquals("entry", run().getOrNull())
        assertEquals(listOf("create", "fill entry"), log)
    }

    @Test
    fun `an entry that is refused is a failure`() {
        assertTrue(run(entry = null).exceptionOrNull() is IOException)
        assertEquals("nothing to fill, nothing to discard", listOf("create"), log)
    }

    /** The MediaStore is another process; what it throws is not only [IOException]. */
    @Test
    fun `whatever creating throws is reported`() {
        MEDIA_STORE_TROUBLES.forEach { thrown ->
            assertSame(thrown, run(failing = mapOf("create" to thrown)).exceptionOrNull())
        }
        assertTrue("no entry was filled", log.all { it == "create" })
    }

    @Test
    fun `whatever filling throws is reported and the entry is discarded`() {
        MEDIA_STORE_TROUBLES.forEach { thrown ->
            log.clear()
            assertSame(thrown, run(failing = mapOf("fill entry" to thrown)).exceptionOrNull())
            assertEquals(listOf("create", "fill entry", "discard entry"), log)
        }
    }

    /** The first failure names the cause, so a second one must not hide it. */
    @Test
    fun `a failing clean-up does not replace the cause`() {
        val cause = IOException("disk full")
        val cleanUp = SecurityException("not yours")

        val reported = run(failing = mapOf("fill entry" to cause, "discard entry" to cleanUp)).exceptionOrNull()

        assertSame(cause, reported)
        assertEquals(listOf<Throwable>(cleanUp), cause.suppressed.toList())
    }

    private companion object {
        val MEDIA_STORE_TROUBLES = listOf(
            IOException("disk full"),
            IllegalStateException("Failed to build unique file"),
            IllegalArgumentException("Primary directory not allowed"),
            SecurityException("denied by policy"),
        )
    }
}
