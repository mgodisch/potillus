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
package de.godisch.potillus.fake

import de.godisch.potillus.data.prefs.IAppPreferences
import de.godisch.potillus.domain.model.AppSettings
import de.godisch.potillus.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

// See FakeEntryRepository.kt for the rationale behind Fake vs Mock.

class FakeAppPreferences(
    initial: AppSettings = AppSettings(),
) : IAppPreferences {

    private val _settings = MutableStateFlow(initial)
    override val settingsFlow: Flow<AppSettings> = _settings
    override suspend fun readOrNull(): AppSettings? = _settings.value

    private var lockedByHand = false
    override suspend fun isLockedByHand(): Boolean? = lockedByHand
    override suspend fun setLockedByHand(v: Boolean) {
        lockedByHand = v
    }

    // Expose current value for synchronous assertions in tests.
    val currentSettings: AppSettings get() = _settings.value

    /** When set, every setter throws it; see [FakeEntryRepository.failWritesWith]. */
    var failWritesWith: Exception? = null

    /** The one path all setters take, so [failWritesWith] covers each of them. */
    private fun write(transform: (AppSettings) -> AppSettings) {
        failWritesWith?.let { throw it }
        _settings.update(transform)
    }

    // ── IAppPreferences ──────────────────────────────────────────────────────

    override suspend fun setTheme(mode: ThemeMode) = write { it.copy(themeMode = mode) }
    override suspend fun setBiometric(v: Boolean) = write { it.copy(biometricEnabled = v) }
    override suspend fun setAllowScreenshots(v: Boolean) = write { it.copy(allowScreenshots = v) }
    override suspend fun setAlternativeStatusSymbols(v: Boolean) = write { it.copy(alternativeStatusSymbols = v) }
    override suspend fun setLanguage(lang: String) = write { it.copy(language = lang) }
    override suspend fun setStatsFromDate(date: String) = write { it.copy(statsFromDate = date) }

    // The fake derives no start day, so there is none to store.
    override suspend fun settleStatsFrom() = Unit

    // Mirror the range guards from AppPreferences so behaviour is consistent.
    override suspend fun setDailyLimit(g: Double) = write { it.copy(dailyLimitGrams = AppSettings.wholeNumber(g, AppSettings.MAX_DAILY_LIMIT)) }
    override suspend fun setWeeklyLimit(g: Double) = write { it.copy(weeklyLimitGrams = AppSettings.wholeNumber(g, AppSettings.MAX_WEEKLY_LIMIT)) }
    override suspend fun setWeightKg(kg: Double) = write { it.copy(weightKg = AppSettings.wholeNumber(kg, AppSettings.MAX_WEIGHT_KG)) }
    override suspend fun clearWeight() = write { it.copy(weightKg = 0.0) }
    override suspend fun setMaxDrinkDaysPerWeek(days: Int) = write { it.copy(maxDrinkDaysPerWeek = days.coerceIn(1, 7)) }

    override suspend fun setDayChangeTime(hour: Int, minute: Int) = write { it.copy(dayChangeHour = hour, dayChangeMinute = minute) }
}
