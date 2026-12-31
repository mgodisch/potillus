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
package de.godisch.potillus.ui.screen

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

// =============================================================================
// WriteFailures.kt – a failed write reaches the screen
// =============================================================================
//
// WHAT WENT WRONG BEFORE
//   The writes of the Today, Calendar, Drinks and Settings screens ran as bare
//   `viewModelScope.launch { entryRepo.… }`. An exception thrown by Room — a
//   full disk (`SQLiteFullException`), a constraint, an I/O fault — or by the
//   preferences DataStore (an `IOException` while it replaces its file, a
//   Keystore error while it encrypts) has no handler in `viewModelScope`, so it
//   travelled to the thread's uncaught-exception handler and ended the process.
//   The user lost the app, and with it the form they had just filled in, without
//   a word about why.
//
// WHAT HAPPENS
//   The write runs inside [launch], which catches the exception and emits a
//   one-line reason on [events]. The screen collects that stream and shows a
//   snackbar headed "Something went wrong" (`R.string.something_went_wrong`),
//   the title of the alert on the iOS entry and drink screens. Nothing is
//   retried and nothing is half-written: each repository write is a single
//   statement or a transaction, and DataStore writes a new file before it
//   replaces the old one, so a failed write leaves the stored state as it was. A
//   control bound to that state (a switch, the favourite star) therefore keeps
//   showing the value before the failed write.
//
// WHY A SHARED FLOW AND NOT A STATE
//   A failure is an event: it should be shown once, not again after a rotation.
//   `extraBufferCapacity = 1` lets [launch] emit without suspending; when no
//   screen collects at that moment the message is dropped, which is the right
//   outcome for a screen nobody looks at. [DrinksViewModel.events] follows the
//   same pattern for its messages.
//
// WHAT IS NOT CAUGHT
//   [CancellationException] is rethrown: it is how a coroutine ends when its
//   ViewModel is cleared, not a failure to report.
// =============================================================================

/**
 * Runs database and preference writes for one ViewModel and reports the ones
 * that fail.
 *
 * Owned by the ViewModel (one instance each); see the file header.
 */
class WriteFailures {

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 1)

    /** One technical reason per failed write, for the screen to show once. */
    val events: SharedFlow<String> = _events.asSharedFlow()

    /**
     * Launches [write] in [scope]; an exception it throws becomes an [events]
     * emission instead of a crash.
     *
     * @param scope The ViewModel's scope, so the write ends with the ViewModel.
     * @param write The suspending write, including any settings read it needs.
     */
    fun launch(scope: CoroutineScope, write: suspend () -> Unit) {
        scope.launch {
            try {
                write()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The message names the cause ("database or disk is full"); a
                // bare class name is the fallback for exceptions without one.
                _events.tryEmit(e.message ?: e.javaClass.simpleName)
            }
        }
    }
}
