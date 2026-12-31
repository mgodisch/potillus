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
package de.godisch.potillus.data.prefs

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

// =============================================================================
// AppPreferencesIoSafetyTest – what an unreadable settings file leads to
// =============================================================================
//
// WHAT IS UNDER TEST
//   retryWhileUnreadable(source) and firstOrNullIfUnreadable(source), the two
//   small, Android-free guards between the encrypted DataStore and the app
//   (AppPreferences.settingsFlow and readOrNull). Neither may answer a *transient*
//   read IOException with the defaults: the biometric lock is off by default, so
//   the diary of a user who set a lock would open without it. Both let any non-IO
//   exception — a genuine bug — propagate unchanged.
//
// WHY THIS RUNS ON THE PLAIN JVM (no device, no Context)
//   The guards only transform a Flow<Preferences>; they touch neither the Android
//   Keystore nor the filesystem. Constructing real Preferences values for the
//   inputs is done with the public datastore-preferences builders
//   (mutablePreferencesOf / intPreferencesKey), which are pure data structures.
//   The pause between two attempts passes in runTest's virtual time.
// =============================================================================

/** Verifies that a read failure is never passed off as the default settings. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppPreferencesIoSafetyTest {

    private val key = intPreferencesKey("k")

    /** How often the source under test has been collected. */
    private var attempts = 0

    /** Fails the first [failures] collections, then emits one snapshot holding 7. */
    private fun unreadableAtFirst(failures: Int): Flow<Preferences> = flow {
        attempts++
        if (attempts <= failures) throw IOException("transient read")
        emit(mutablePreferencesOf(key to 7))
    }

    /** The stream waits for the file and emits nothing before it can be read. */
    @Test
    fun theStreamRetriesUntilTheFileCanBeRead() = runTest {
        val emissions = retryWhileUnreadable(unreadableAtFirst(failures = 3)).toList()

        assertEquals(listOf(7), emissions.map { it[key] }, "only the real settings, no defaults before them")
        assertEquals(4, attempts)
        assertEquals(3 * READ_RETRY_MS, currentTime, "one pause per failed attempt")
    }

    /** A non-IO exception is a real bug and must NOT be retried away. */
    @Test
    fun theStreamRethrowsANonIoException() = runTest {
        assertFailsWith<IllegalStateException> {
            retryWhileUnreadable(flow<Preferences> { throw IllegalStateException("boom") }).toList()
        }
    }

    /** A healthy stream is forwarded verbatim, with no extra emissions. */
    @Test
    fun aHealthyStreamPassesThroughUnchanged() = runTest {
        val emissions = retryWhileUnreadable(unreadableAtFirst(failures = 0)).toList()

        assertEquals(listOf(7), emissions.map { it[key] })
        assertEquals(0L, currentTime)
    }

    /** The one-shot read reports the failure at once, and the next call succeeds. */
    @Test
    fun theOneShotReadReturnsNullWhileUnreadable() = runTest {
        val source = unreadableAtFirst(failures = 1)

        assertNull(firstOrNullIfUnreadable(source))
        assertEquals(7, firstOrNullIfUnreadable(source)?.get(key))
        assertEquals(0L, currentTime, "it does not wait")
    }

    /** As for the stream: a bug stays loud. */
    @Test
    fun theOneShotReadRethrowsANonIoException() = runTest {
        assertFailsWith<IllegalStateException> {
            firstOrNullIfUnreadable(flow { throw IllegalStateException("boom") })
        }
    }
}
