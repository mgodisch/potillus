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
package de.godisch.potillus.data.repository

// =============================================================================
// IBackupRepository.kt – Contract for transactional backup import operations
// =============================================================================
//
// WHY A DEDICATED REPOSITORY?
//   Backup import requires a database transaction that spans both the
//   `entries` and `drinks` tables. In SettingsViewModel it would need direct
//   AppDatabase access – a layer violation. A repository of its own:
//     - Keeps ViewModels free of AppDatabase references.
//     - Makes the import logic independently testable via FakeBackupRepository.
//     - Separates the "how to import" concern from the "when to import" concern.
// =============================================================================

import de.godisch.potillus.domain.model.ConsumptionEntry
import de.godisch.potillus.domain.model.DrinkDefinition

/**
 * The day-change boundary the `logicalDate` values in a backup file were written
 * under.
 *
 * A named type rather than two loose `Int` parameters: the pair is meaningless
 * apart, and two adjacent integers at a call site are the classic place to swap
 * hour and minute without the compiler noticing.
 *
 * WHERE IT COMES FROM. The file's own `settings` block when it has one (format 3
 * carries `dayChangeHour` and `dayChangeMinute`), because that is the boundary
 * the file's dates were derived under and it may differ from this device's.
 * Otherwise — formats 1 and 2 — the device's own setting, which is the best
 * guess available and the one the app made anyway before it recorded the
 * setting in backups at all.
 *
 * WHAT IT IS FOR. Only the repair of pre-0.85.0 calendar entries (see
 * [LegacyDayRepair]), which has to place a wall-clock time back onto the logical
 * day the file names. The days themselves are NOT taken from the file: the
 * import invalidates the key, and the realignment derives every day afresh under
 * the setting in force on this device.
 */
data class BackupDayChange(val hour: Int, val minute: Int)

/**
 * Counts of rows affected by a single backup import operation.
 *
 * @param imported  Number of entries successfully written to the database.
 * @param skipped   Number of entries skipped because an identical row already
 *                  existed (MERGE mode only; always 0 in REPLACE mode).
 */
data class ImportStats(val imported: Int, val skipped: Int)

/** Contract for transactional backup import operations. */
interface IBackupRepository {

    /**
     * Deletes all user data and replaces it with the backup content.
     *
     * Runs in a single database transaction: either every backup row is
     * inserted, or none are (the database is unchanged on failure).
     *
     * The drink catalogue afterwards is exactly the backup's drink list: ALL
     * local drinks are wiped first (presets included), then the backup's drinks
     * are inserted, each keeping its own `isPreset` flag. A preset the backup
     * does not contain is therefore dropped — REPLACE is authoritative.
     *
     * @param backupDrinks   Drink definitions from the parsed backup.
     * @param backupEntries  Consumption entries from the parsed backup.
     * @param dayChange      The boundary the file's dates were written under; see
     *                       [BackupDayChange].
     * @return [ImportStats] with [ImportStats.imported] = total entries inserted.
     */
    suspend fun importReplace(
        backupDrinks: List<DrinkDefinition>,
        backupEntries: List<ConsumptionEntry>,
        dayChange: BackupDayChange,
    ): ImportStats

    /**
     * Merges backup content into the existing database, skipping duplicates.
     *
     * A duplicate is detected by (timestampMillis, drinkId) pair, counted: a
     * pair the backup holds `k` times and the device `j` times adds `max(0, k − j)`
     * rows, so two servings logged in the same minute both arrive. Drink
     * definitions in the backup are matched to existing local drinks by name,
     * volume and alcohol content, then by name alone (see
     * [de.godisch.potillus.domain.DrinkMerge]); if a match is found the existing
     * ID is used, otherwise a new drink is inserted.
     *
     * This drink-matching runs for EVERY backup drink, so a custom drink with no
     * entries of its own is still added to the local catalogue when it is not
     * already there. Merging the drink catalogue alongside the entries is
     * intentional (a merge should bring over the user's drink definitions too), and
     * it is idempotent: a second merge finds the drink and inserts nothing further.
     *
     * @param backupDrinks   Drink definitions from the parsed backup.
     * @param backupEntries  Consumption entries from the parsed backup.
     * @param dayChange      The boundary the file's dates were written under; see
     *                       [BackupDayChange].
     * @return [ImportStats] with both [ImportStats.imported] and
     *                       [ImportStats.skipped] populated.
     */
    suspend fun importMerge(
        backupDrinks: List<DrinkDefinition>,
        backupEntries: List<ConsumptionEntry>,
        dayChange: BackupDayChange,
    ): ImportStats
}
