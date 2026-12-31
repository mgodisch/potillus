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
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import de.godisch.potillus.domain.model.AppSettings
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// =============================================================================
// AppPreferencesDefaultsTest – what a fresh install is handed
// =============================================================================
//
// WHAT IS UNDER TEST
//   toAppSettings(installMillis) maps a raw DataStore snapshot onto AppSettings.
//   On the very first launch that snapshot is EMPTY, so this mapping alone
//   decides what every new user starts with — the daily and weekly limits above
//   all, which decide what the app then says about their drinking.
//
// WHY A WHOLE-VALUE ASSERTION
//   A mapping that restates the defaults AppSettings already declares is a second
//   list, and the two drift: a fresh install then gets other limits than the data
//   class says. Asserting field by field would be a third list, so the assertion
//   compares the whole object: a field added tomorrow with a hand-written
//   fallback fails here the moment it disagrees with AppSettings, without anyone
//   remembering to extend this file.
//
// WHY THIS RUNS ON THE PLAIN JVM (no device, no Context)
//   toAppSettings is a pure function over a Preferences map. The time of the
//   installation is a parameter precisely so that the package manager stays out
//   of it.
// =============================================================================

/** Pins the settings a first launch produces. */
class AppPreferencesDefaultsTest {

    private companion object {
        /** The zone the installation times below are read in. */
        val ZONE: ZoneId = ZoneId.of("Europe/Berlin")

        /** Noon, so the day-change time plays no part; any day works. */
        val INSTALLED_AT_NOON = berlin("2026-01-15T12:00")
        const val INSTALL_DATE = "2026-01-15"

        /** The instant a Berlin clock reads [localDateTime]. */
        fun berlin(localDateTime: String): Long = LocalDateTime.parse(localDateTime).atZone(ZONE).toInstant().toEpochMilli()

        /** The mapping under test, for an installation at noon on [INSTALL_DATE]. */
        fun Preferences.settings(): AppSettings = toAppSettings(INSTALLED_AT_NOON, ZONE)
    }

    /**
     * An empty store yields exactly `AppSettings()`, save for the statistics start
     * date, which is documented to begin on the day of the installation instead.
     */
    @Test
    fun `defaults are the data class defaults`() {
        assertEquals(
            AppSettings(statsFromDate = INSTALL_DATE),
            emptyPreferences().settings(),
            "the first-run defaults must come from AppSettings, not from a second list",
        )
    }

    /**
     * The two limits, called out by name. The assertion above already covers
     * them; these two lines exist so a future reader sees which values the app
     * actually ships, without opening two files.
     */
    @Test
    fun `a fresh install starts at eighty grams per week over four drink days`() {
        val settings = emptyPreferences().settings()

        assertEquals(80.0, settings.weeklyLimitGrams, 0.0)
        assertEquals(4, settings.maxDrinkDaysPerWeek)
    }

    /** A stored value still wins over the default it replaces. */
    @Test
    fun `a stored value overrides its default`() {
        val stored = mutablePreferencesOf(
            AppPreferences.KEY_WEEKLY_LIMIT to 137.0,
            AppPreferences.KEY_MAX_DRINK_DAYS to 6,
            AppPreferences.KEY_STATS_FROM to "2026-03-01",
        )

        val settings = stored.settings()

        assertEquals(137.0, settings.weeklyLimitGrams, 0.0)
        assertEquals(6, settings.maxDrinkDaysPerWeek)
        assertEquals("2026-03-01", settings.statsFromDate, "an explicit floor beats the install date")
    }

    /**
     * The day of the installation is the LOGICAL one. Whoever installs the app at
     * 01:00 and logs the evening's drinks files them under the day before, because
     * the day changes at 04:00; a start date on the calendar day would drop them.
     */
    @Test
    fun `a night-time install starts on the logical day`() {
        val settings = emptyPreferences().toAppSettings(berlin("2026-03-24T01:00"), ZONE)

        assertEquals("2026-03-23", settings.statsFromDate)
    }

    /** The day-change time that counts is the user's, read from the same snapshot. */
    @Test
    fun `the start day follows the stored day-change time`() {
        val midnight = mutablePreferencesOf(
            AppPreferences.KEY_DAY_HOUR to 0,
            AppPreferences.KEY_DAY_MINUTE to 0,
        )
        val settings = midnight.toAppSettings(berlin("2026-03-24T01:00"), ZONE)

        assertEquals("2026-03-24", settings.statsFromDate)
    }

    /**
     * An empty stored floor means "count my whole history" and must survive.
     *
     * This is what the "Include all history" button writes. The fallback in
     * `toAppSettings` is `?:`, so it fires on a MISSING key — a key holding the
     * empty string is a stored value and passes through. Were that not so, the
     * button would appear to work and the install date would be back on the next
     * launch. iOS draws the same line, by the presence of its preferences file
     * (see `PreferencesStore.seedOnFirstLaunch`).
     */
    @Test
    fun `a stored empty floor is a choice, not a missing value`() {
        val stored = mutablePreferencesOf(AppPreferences.KEY_STATS_FROM to "")

        val settings = stored.settings()

        assertEquals("", settings.statsFromDate, "an empty floor must not fall back to the install date")
    }

    /**
     * The start day must not move with the traveller. The app is installed in Berlin
     * at 23:30 and started there once; the same instant is the next morning in Tokyo.
     */
    @Test
    fun `a settled start day survives a change of the time zone`() {
        val installed = berlin("2026-12-01T23:30")
        val tokyo = ZoneId.of("Asia/Tokyo")
        val store = mutablePreferencesOf()
        store.settleStatsFrom(installed, ZONE)

        assertEquals("2026-12-01", store.toAppSettings(installed, ZONE).statsFromDate)
        assertEquals("2026-12-01", store.toAppSettings(installed, tokyo).statsFromDate)
        assertEquals("2026-12-02", emptyPreferences().toAppSettings(installed, tokyo).statsFromDate)
    }

    /** What the user has chosen stays, the whole history ("") included. */
    @Test
    fun `settling leaves a stored start day alone`() {
        listOf("", "2026-03-01").forEach { chosen ->
            val store = mutablePreferencesOf(AppPreferences.KEY_STATS_FROM to chosen)
            store.settleStatsFrom(INSTALLED_AT_NOON, ZONE)
            assertEquals(chosen, store[AppPreferences.KEY_STATS_FROM])
        }
    }

    /** A backup restored by an older version can have left fractions in the store. */
    @Test
    fun `stored fractions are read as whole numbers`() {
        val settings = mutablePreferencesOf(
            AppPreferences.KEY_DAILY_LIMIT to 12.5,
            AppPreferences.KEY_WEEKLY_LIMIT to 80.4,
            AppPreferences.KEY_WEIGHT_KG to 72.5,
        ).settings()

        assertEquals(13.0, settings.dailyLimitGrams, 0.0)
        assertEquals(80.0, settings.weeklyLimitGrams, 0.0)
        assertEquals(73.0, settings.weightKg, 0.0)
    }

    /** A new installation, and every one from before the key existed, is not locked by hand. */
    @Test
    fun `an app that was never locked by hand is not locked`() {
        assertFalse(emptyPreferences().isLockedByHand())
        assertTrue(mutablePreferencesOf(AppPreferences.KEY_LOCKED_BY_HAND to true).isLockedByHand())
    }

    /** The settings go into the backup, and a backup must not carry the lock along. */
    @Test
    fun `the lock set by hand is no setting`() {
        assertEquals(
            emptyPreferences().settings(),
            mutablePreferencesOf(AppPreferences.KEY_LOCKED_BY_HAND to true).settings(),
        )
    }
}
