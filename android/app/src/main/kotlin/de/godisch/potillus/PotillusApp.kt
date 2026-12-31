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
package de.godisch.potillus

// =============================================================================
// PotillusApp.kt – Application class (app entry point)
// =============================================================================
//
// WHY AN APPLICATION CLASS?
//   Android creates an Application instance before any Activity or Service.
//   It lives as long as the app process runs and is therefore the right place
//   for objects that must exist for the entire app lifetime.
//
// WITHOUT A DI FRAMEWORK:
//   Libraries like Hilt (Google) or Koin automate dependency management but
//   add build complexity. For a single-user app, manual management here is
//   sufficient.
//
// KOTLIN "by lazy { }":
//   Lazy initialisation: the object is created on FIRST ACCESS, not at app
//   startup (which would slow cold start). Thread-safe by default
//   (LazyThreadSafetyMode.SYNCHRONIZED).
// =============================================================================

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.LocaleManagerCompat
import androidx.core.os.LocaleListCompat
import de.godisch.potillus.data.db.AppDatabase
import de.godisch.potillus.data.prefs.AppPreferences
import de.godisch.potillus.data.prefs.IAppPreferences
import de.godisch.potillus.data.repository.BackupRepository
import de.godisch.potillus.data.repository.DrinkRepository
import de.godisch.potillus.data.repository.EntryRepository
import de.godisch.potillus.data.repository.IBackupRepository
import de.godisch.potillus.data.repository.IDrinkRepository
import de.godisch.potillus.data.repository.IEntryRepository
import de.godisch.potillus.data.repository.RoomTransactor
import de.godisch.potillus.domain.AppLanguage
import de.godisch.potillus.l10n.SupportedLocales
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Application class for Libellus Potionis (Potillus).
 *
 * Exposes all shared singleton objects as properties.
 * Registered in AndroidManifest.xml via android:name=".PotillusApp".
 */
class PotillusApp : Application() {

    /**
     * Long-lived coroutine scope tied to the application process lifetime.
     *
     * Used wherever a coroutine must outlive any single ViewModel – for example
     * the Room database prepopulation callback. SupervisorJob ensures that a
     * failure in one child coroutine does not cancel its siblings.
     *
     * WHY no default dispatcher?
     *   The scope deliberately does not pin a default dispatcher so that each
     *   consumer can choose the correct one explicitly:
     *     - `launch(Dispatchers.IO)` for database / file I/O.
     *     - `launch(Dispatchers.Main)` for UI-thread operations (e.g. locale change).
     *     - `launch(Dispatchers.Default)` for CPU-intensive work.
     *
     *   A default such as `Dispatchers.IO` would mislead: a caller that needs
     *   `Dispatchers.Main` has to switch by hand, and a reader unfamiliar with that
     *   call assumes it runs on IO. Omitting the default makes the dispatcher choice
     *   explicit at every launch site.
     */
    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob())

    /**
     * Room database singleton.
     *
     * Lazy: created on first access.
     * AppDatabase.getInstance() itself enforces a single instance via
     * double-checked locking in AppDatabase.kt.
     *
     * The [applicationScope] is passed so that the prepopulation callback
     * can launch coroutines that are properly scoped to the process lifetime.
     */
    val database: AppDatabase by lazy {
        AppDatabase.getInstance(this, applicationScope)
    }

    /** DataStore preferences – "this" is the Application context (same lifetime as the process). */
    val appPreferences: IAppPreferences by lazy { AppPreferences(this) }

    /** Repository for drink definitions. Accessing this triggers database initialisation. */
    val drinkRepository: IDrinkRepository by lazy { DrinkRepository(database.drinkDao()) }

    /** Repository for consumption entries. */
    val entryRepository: IEntryRepository by lazy {
        EntryRepository(
            dao = database.entryDao(),
            keyDao = database.logicalDayKeyDao(),
            transactor = RoomTransactor(database),
        )
    }

    /**
     * Transactional backup import repository.
     *
     * Owns the database transaction that spans the `entries` and `drinks`
     * tables during backup import. Injected into [SettingsViewModel], so
     * the ViewModel needs no direct [AppDatabase] reference.
     */
    val backupRepository: IBackupRepository by lazy {
        BackupRepository(
            database.entryDao(),
            database.drinkDao(),
            database.logicalDayKeyDao(),
            database,
        )
    }

    /**
     * Process entry point. Has the statistics start stored ([settleStatsFrom]) and
     * then starts the one task that lives as long as the process; see
     * [keepLogicalDaysAligned] for what it does and why it runs on [Dispatchers.IO].
     * The language is not handled here but in [reconcileLanguage], which needs an
     * Activity.
     */
    override fun onCreate() {
        super.onCreate()
        // Without a default dispatcher on applicationScope, every consumer must
        // specify the dispatcher at the launch site.
        applicationScope.launch(Dispatchers.IO) {
            settleStatsFrom()
            keepLogicalDaysAligned()
        }
    }

    /**
     * Has the preferences store the day the statistics start on, once.
     *
     * A failed write costs nothing: the day is derived as before, and the next start
     * tries again. It must not end the process, nor keep [keepLogicalDaysAligned]
     * from running.
     */
    private suspend fun settleStatsFrom() {
        try {
            appPreferences.settleStatsFrom()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) Log.w(TAG, "settleStatsFrom failed; the next start tries again", e)
        }
    }

    /**
     * Keeps `entries.logicalDate` in step with the day-change setting, for as
     * long as the process lives.
     *
     * WHY A COLLECTION AND NOT A SINGLE READ. The logical day is derived from the
     * day-change time, so moving that setting changes what every screen should
     * show — retroactively, which is the point of the whole design. Reading the
     * setting once at startup would postpone the effect to the next launch and
     * leave the app showing days that no longer follow from the setting the user
     * is looking at.
     *
     * WHY IT IS CHEAP TO RUN ON EVERY EMISSION. `settingsFlow` emits for any
     * preference the user touches, most of which have nothing to do with days.
     * [IEntryRepository.realignDays] compares the setting against the key first
     * and returns having read one row when they agree, which is almost always.
     *
     * WHY IT IS SAFE TO START BEFORE ANYTHING ELSE. The first emission usually
     * finds the key unset — a fresh `MIGRATION_3_4` leaves it that way — and does
     * the initial derivation, including the repair of pre-0.85.0 calendar
     * entries. While the preference store cannot be read, the flow does not emit
     * and nothing runs; MainActivity keeps the app closed in the meantime. Nothing
     * is guessed and nothing is lost, because the old `logicalDate` stays until a
     * run completes.
     *
     * THREAD: Dispatchers.IO. The collection reads DataStore and the realignment
     * writes the database; neither belongs on the main thread, and the settings
     * screen stays responsive while a large rewrite runs.
     *
     * WHY A FAILURE IS CAUGHT AND THE COLLECTION GOES ON. [applicationScope] has
     * no exception handler, so a throw out of this collector would reach the
     * thread's uncaught-exception handler and end the process — at every start,
     * for as long as the cause persists. Nothing the user could do would help,
     * and the design does not need it to: the transaction has rolled back, the
     * key still holds its old value, and the next emission disagrees with the
     * setting again and retries. What the user sees in the meantime is the days
     * as stored. The iOS `DayRealignment.run` swallows the failure for the same
     * reason; here it is at least logged in a debug build.
     * `CancellationException` is not a failure and is rethrown, so the scope
     * can still stop the collector.
     */
    private suspend fun keepLogicalDaysAligned() {
        appPreferences.settingsFlow.collect { settings ->
            try {
                entryRepository.realignDays(settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) Log.w(TAG, "realignDays failed; retrying on the next settings emission", e)
            }
        }
    }

    /**
     * Brings the stored language and the platform's per-app locale into
     * agreement. What to correct, and why the platform has the last word, is
     * decided in [AppLanguage]; this function reads the two sides and carries
     * the result out.
     *
     * CALLED FROM [MainActivity.onCreate], NOT FROM [onCreate]. On API 33+
     * AppCompatDelegate reaches the platform's `LocaleManager` through a live
     * Activity. Without one, the getter reports "no per-app locale" whatever is
     * set, and the setter does nothing. Every Activity creation is also the right
     * moment: a language changed in the system settings recreates the Activity.
     *
     * THE PREFERENCE IS WRITTEN FIRST. Applying a locale recreates the Activity
     * and cancels the calling coroutine with it. If that cuts the work short,
     * the new Activity calls again and finishes it.
     *
     * A failed write is logged in a debug build and otherwise ignored: the
     * interface already runs in the right language, only the Settings picker
     * names another one, and the next start tries again. `CancellationException`
     * is not a failure and is rethrown.
     *
     * THREAD: the main thread. The preference calls suspend and do their own
     * dispatching; `setApplicationLocales` requires the main thread.
     */
    suspend fun reconcileLanguage() {
        try {
            val correction = AppLanguage.reconcile(
                preference = appPreferences.settingsFlow.first().language,
                appLocale = AppCompatDelegate.getApplicationLocales().get(0),
                system = systemLocale(this),
                supportedTags = SupportedLocales.TAGS,
            )
            correction.preference?.let { appPreferences.setLanguage(it) }
            correction.appLocale?.let {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(it))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) Log.w(TAG, "reconcileLanguage failed; the next start tries again", e)
        }
    }

    companion object {
        private const val TAG = "PotillusApp"

        /**
         * The per-app locales that "(System)" stands for on this phone: the empty
         * list, or Bokmål for a phone set to Nynorsk (see
         * [AppLanguage.appLocaleForSystem]). Used where the user returns to
         * "(System)", in the Settings picker or with a restored backup, so that
         * both apply what [reconcileLanguage] would.
         */
        fun systemAppLocales(context: Context): LocaleListCompat =
            LocaleListCompat.forLanguageTags(AppLanguage.appLocaleForSystem(systemLocale(context)))

        /**
         * The phone's first preferred language, whatever the app itself is set to.
         *
         * WHY [LocaleManagerCompat]: since API 33 the platform applies the per-app
         * locale to the whole process, and `Resources.getSystem()` reports it like
         * every other configuration does. With the app set to English on a German
         * phone it answers English. `getSystemLocales` asks the platform's
         * `LocaleManager`, which keeps the phone's list apart from the app's; below
         * API 33 it reads `Resources.getSystem()`, which no per-app locale reaches
         * there.
         *
         * The list is empty only if the platform has no `LocaleManager` to ask. The
         * process default is then the best answer left.
         */
        private fun systemLocale(context: Context): Locale =
            LocaleManagerCompat.getSystemLocales(context).get(0) ?: Locale.getDefault()
    }
}
