// vim: set et ts=4:
// =============================================================================
// Libellus Potionis - Privacy-Friendly Alcohol Tracker
// Copyright (c) 2026 Martin A. Godisch <martin@godisch.de>
// =============================================================================
//
// This program is free software: you can redistribute it and/or modify it under
// the terms of the GNU General Public License as published by the Free Software
// Foundation, either version 3 of the License, or (at your option) any later
// version.
//
// This program is distributed in the hope that it will be useful, but WITHOUT
// ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
// FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
// details.
//
// You should have received a copy of the GNU General Public License along with
// this program.  If not, see <https://www.gnu.org/licenses/>.
//
// In addition, as permitted by section 7 of the GNU General Public License,
// this program may carry additional permissions; any such permissions that
// apply to it are stated in the accompanying COPYING.md file.
//
// =============================================================================

import Foundation
import GRDB

// =============================================================================
// BackupImporter.swift – applying a parsed backup to the live database
// =============================================================================
//
// The counterpart of Android's `BackupRepository.importReplace/importMerge`, and
// the step that finally closes the gap left open in the backup port: the
// `settings` block is now applied, not merely carried through.
//
// WHY IDS ARE REMAPPED, NOT TRUSTED
//   A backup's `drinkId` values are row ids from the DEVICE THAT WROTE IT. On the
//   importing device those ids belong to different drinks, or to none. Copying
//   them across would silently re-attribute history: an entry logged as "Pils"
//   would reappear as "Whisky".
//
//   A REPLACE wipes the catalogue first and inserts every backup drink as a row
//   of its own, so the join is simply "the id in the file → the id just assigned".
//   Two drinks that share a name stay two drinks.
//
//   A MERGE has a catalogue to fit into, and joins on the drink NAME, which is what
//   the user sees and what carries meaning across devices. A backup drink whose
//   name already exists locally maps onto the local row; one that does not is
//   inserted, and the new id is remembered.
//
//   Either way every entry is then rewritten to point at the local id.
//
// THE TWO MODES
//   REPLACE wipes the log and EVERY drink (presets included), then imports, so
//   the catalogue afterwards is exactly the backup's drink list — a preset the
//   backup does not carry is dropped. Presets the backup contains are recreated
//   from it, `isPreset` flag and all.
//   MERGE keeps what is there and skips entries that already exist, identified by
//   timestamp plus drink — the natural key. Importing the same file twice must
//   not double the history.
//
// ATOMICITY
//   Drinks and entries move inside ONE write transaction. A failure halfway
//   through must leave the database exactly as it was; a half-imported history is
//   worse than none, because the user cannot tell which half is missing.
//   Settings are applied afterwards, outside the transaction: they live in a
//   different store, and a settings failure must not roll back a good import.
// =============================================================================

/// How an import treats the data already on the device.
public enum ImportMode: String, Sendable, Equatable {
    /// Erase the log and ALL drinks (presets included) first, so the catalogue
    /// ends up identical to the backup.
    case replace = "REPLACE"
    /// Keep existing data; skip entries that are already present.
    case merge = "MERGE"
}

/// What an import did, for the confirmation the user sees.
public struct ImportStats: Sendable, Equatable {
    /// Entries written to the database.
    public let imported: Int
    /// Entries recognised as duplicates and skipped. Always 0 for REPLACE.
    public let skipped: Int
    /// `true` when the backup asked for the biometric lock and it was NOT
    /// applied because the device cannot authenticate (see `restore`). The
    /// caller tells the user; silently dropping it would leave them believing
    /// the backup's lock is on.
    public let lockNotRestored: Bool

    public init(imported: Int, skipped: Int, lockNotRestored: Bool = false) {
        self.imported = imported
        self.skipped = skipped
        self.lockNotRestored = lockNotRestored
    }
}

/// Failures that abort an import.
public enum ImportError: Error, Equatable, CustomStringConvertible {
    /// An entry references a drink the backup does not contain. The file is
    /// internally inconsistent; importing it would orphan the entry.
    case unmappedDrink(backupDrinkId: Int64)

    public var description: String {
        switch self {
        case .unmappedDrink(let id):
            return "The backup has an entry for drink \(id), which the backup does not define."
        }
    }
}

/// Applies a parsed `BackupFile` to the database and the preferences.
public struct BackupImporter: Sendable {

    private let database: AppDatabase
    private let preferences: (any PreferencesStoring)?
    private let entries: (any EntryRepositoryProtocol)?

    /// - Parameters:
    ///   - database: The live database.
    ///   - preferences: Where a restored `settings` block lands. Pass `nil` to
    ///     import data only — the behaviour of a pre-v3 backup.
    ///   - entries: The repository that derives the logical day. When both it
    ///     and `preferences` are present, `restore` ends by realigning the
    ///     rows it inserted; see there. `nil` leaves that to the collector in
    ///     `DayRealignment`.
    public init(
        database: AppDatabase,
        preferences: (any PreferencesStoring)? = nil,
        entries: (any EntryRepositoryProtocol)? = nil
    ) {
        self.database = database
        self.preferences = preferences
        self.entries = entries
    }

    /// Restores `backup`, returning what it did.
    ///
    /// Data first, in one transaction; settings after. Restoring a backup that
    /// carries no settings block leaves the local preferences untouched.
    ///
    /// Settings follow the MODE, and only `.replace` applies them. `.merge` means
    /// "add this history to mine", and someone merging a friend's or an old export
    /// does not thereby ask for their daily limit, day-change time, theme and
    /// language to be overwritten — least of all the limits, which decide what the
    /// app then tells them about their drinking. Android states this contract in
    /// `BackupManager.kt` and has always honoured it; this side applied the block in
    /// both modes until the 0.84.0 review.
    ///
    /// Named `restore` rather than `import`: the latter is a Swift keyword, and a
    /// call site full of backticks reads worse than a synonym.
    ///
    /// - Parameter deviceCanAuthenticate: Whether the device can satisfy the
    ///   biometric lock right now (`BiometricAuthenticator.canEvaluate`). The
    ///   lock fails closed (`AppLockModel`), so a restored `biometricEnabled`
    ///   is applied only when this is `true`; otherwise it is left off and
    ///   `ImportStats.lockNotRestored` says so. The kit cannot probe the device
    ///   itself — LocalAuthentication lives in the app shell — hence the
    ///   parameter. Android's `SettingsViewModel.applyImportedSettings` applies
    ///   the same rule.
    @discardableResult
    public func restore(
        _ backup: BackupFile, mode: ImportMode, deviceCanAuthenticate: Bool = true
    ) async throws -> ImportStats {
        let stats = try importData(backup, mode: mode, dayChange: await fileDayChange(backup))
        var lockNotRestored = false
        if mode == .replace {
            lockNotRestored = try await applySettings(
                backup, deviceCanAuthenticate: deviceCanAuthenticate
            )
        }
        await realignImportedDays()
        return ImportStats(
            imported: stats.imported, skipped: stats.skipped, lockNotRestored: lockNotRestored
        )
    }

    /// Puts the derived logical day back in force over the rows that came in.
    ///
    /// `importData` inserts rows without deriving their day and invalidates the
    /// key in `logical_day_key`. Until the v0.86.0 QA round nothing here derived
    /// them afterwards: `DayRealignment` was expected to, on the next settings
    /// emission, and that emission does not come from a `.merge` (which writes
    /// no setting) or from a `.replace` without a settings block. The imported
    /// rows then kept the file's days until the next launch, wrong by a day
    /// wherever the file was written under another boundary.
    ///
    /// Runs AFTER `applySettings`, so a restored day-change time is the one the
    /// rows are derived under; `DayRealignment` then finds the key current and
    /// does nothing. Needs both collaborators: without a store there is no
    /// boundary to derive under that the key could truthfully name, and the
    /// collector's next emission does the work instead.
    ///
    /// A failure here is not an import failure: the rows are in, the key still
    /// says "not derived", and the next emission retries — the reasoning of
    /// `DayRealignment.run`, which swallows the same way.
    private func realignImportedDays() async {
        guard let entries, let preferences else { return }
        let settings = await preferences.load()
        try? entries.realignDays(settings: settings)
    }

    // ── Data ─────────────────────────────────────────────────────────────────

    /// The day-change boundary the file's `logicalDate` values were derived under.
    ///
    /// The file's own when it carries a settings block: those dates were written
    /// under that boundary, and it may differ from this device's. Otherwise —
    /// formats 1 and 2 — this device's, which is the best available and the one
    /// the app assumed before it recorded the setting in backups at all.
    ///
    /// Only the repair of pre-0.85.0 calendar entries uses it. The days
    /// themselves are NOT taken from the file: the import invalidates the key,
    /// and the realignment derives every day afresh under the setting in force
    /// here. A backup written under another boundary therefore lands on the days
    /// that hold on this device.
    private func fileDayChange(_ backup: BackupFile) async -> (hour: Int, minute: Int) {
        if let settings = backup.settings {
            return (settings.dayChangeHour, settings.dayChangeMinute)
        }
        let local = await preferences?.load() ?? AppSettings()
        return (local.dayChangeHour, local.dayChangeMinute)
    }

    private func importData(
        _ backup: BackupFile, mode: ImportMode, dayChange: (hour: Int, minute: Int)
    ) throws -> ImportStats {
        // Outside the transaction: pure arithmetic over values already in memory,
        // and holding a write open across it would lock the database for nothing.
        //
        // The MERGE duplicate check runs on the REPAIRED timestamps, which is
        // what lets a re-import recognise a row it repaired the first time — as
        // long as both runs compute the same repair, i.e. same file boundary and
        // same device zone. Under a changed zone the instants differ and the row
        // comes in twice; matching on the unrepaired timestamp instead would fail
        // against local rows that the realignment repaired.
        let incoming = backup.entries.map { entry -> ConsumptionEntry in
            guard let fixed = LegacyDayRepair.repair(
                timestampMillis: entry.timestampMillis,
                utcOffsetSeconds: entry.utcOffsetSeconds,
                logicalDate: entry.logicalDate,
                changeHour: dayChange.hour,
                changeMinute: dayChange.minute
            ) else { return entry }
            var repaired = entry
            repaired.timestampMillis = fixed.timestampMillis
            repaired.utcOffsetSeconds = fixed.utcOffsetSeconds
            return repaired
        }

        return try database.write { db in
            if mode == .replace {
                _ = try Entry.deleteAll(db)
                // Wipe EVERY drink, presets included. The log was just cleared,
                // so no entry references any drink and the foreign key cannot
                // trip. REPLACE means "the catalogue becomes exactly the backup":
                // a preset the backup does not contain must NOT survive. Keeping
                // presets here was the reported bug — right after a fresh install
                // (or a storage reset), where the preset set seeded by
                // `AppDatabase.openOrCreate` was still present, they lingered
                // ALONGSIDE the imported drinks instead of being replaced.
                // Presets the backup DOES carry are re-inserted below with their
                // `isPreset` flag intact.
                _ = try Drink.deleteAll(db)
            }

            let idMap = try Self.buildIdMap(db, backupDrinks: backup.drinks, mode: mode)

            var imported = 0
            var skipped = 0
            // MERGE only: how many more rows each (instant, drink) pair may still
            // add. Read before the first insert; see `mergeQuota`.
            var quota = try mode == .merge ? Self.mergeQuota(db, incoming, idMap: idMap) : [:]

            for entry in incoming {
                guard let localDrinkId = idMap[entry.drinkId] else {
                    // Thrown inside the transaction, so nothing is committed.
                    throw ImportError.unmappedDrink(backupDrinkId: entry.drinkId)
                }

                if mode == .merge {
                    let key = MergeKey(timestampMillis: entry.timestampMillis, drinkId: localDrinkId)
                    let remaining = quota[key, default: 0]
                    if remaining <= 0 {
                        skipped += 1
                        continue
                    }
                    quota[key] = remaining - 1
                }

                var record = Entry(entry)
                record.id = nil              // let SQLite assign a fresh row id
                record.drinkId = localDrinkId
                try record.insert(db)
                imported += 1
            }

            // ROWS WENT IN WITHOUT A DERIVED DAY, so the key goes back to "not
            // computed yet". That is the rule, not a special case for imports:
            // any path that inserts rows or moves their reading without deriving
            // the day invalidates the key, and the realignment `restore` runs
            // next rebuilds the column under this device's boundary. Inside the
            // transaction, so a rolled-back import cannot leave the key claiming
            // something about rows that never landed.
            try LogicalDayKey().save(db)

            return ImportStats(imported: imported, skipped: skipped)
        }
    }

    /// Maps each backup drink id onto a local one, inserting drinks that are new.
    ///
    /// REPLACE: every drink is new, because the table has just been emptied. No
    /// lookup by name: the name is not a key, the user may keep a small and a
    /// large "Pils", and a lookup would fold the two into one and move the
    /// entries of the second to the first.
    ///
    /// MERGE: the map is built from the drink NAME, the only identifier that means
    /// the same thing on both devices. Names encountered during this loop are added
    /// to the lookup, so a backup listing the same name twice maps both to one
    /// local row rather than inserting a duplicate.
    private static func buildIdMap(
        _ db: Database, backupDrinks: [DrinkDefinition], mode: ImportMode
    ) throws -> [Int64: Int64] {
        var nameToLocalId: [String: Int64] = [:]
        if mode == .merge {
            for drink in try Drink.fetchAll(db) {
                if let id = drink.id { nameToLocalId[drink.name] = id }
            }
        }

        var idMap: [Int64: Int64] = [:]
        for backupDrink in backupDrinks {
            let localId: Int64
            if mode == .merge, let existing = nameToLocalId[backupDrink.name] {
                localId = existing
            } else {
                var record = Drink(backupDrink)
                record.id = nil
                try record.insert(db)
                guard let newId = record.id else {
                    throw DatabaseError(message: "insert did not yield a row id")
                }
                localId = newId
                nameToLocalId[backupDrink.name] = newId
            }
            idMap[backupDrink.id] = localId
        }
        return idMap
    }

    // ── Settings ─────────────────────────────────────────────────────────────

    /// Sanitises and stores the backup's settings, if it has any.
    ///
    /// Called only for `.replace`; see `restore(_:mode:)` for why.
    ///
    /// A backup is user-editable JSON, so every value passes through
    /// `SettingsSanitizer` before it can influence the alcohol maths. The result
    /// REPLACES the local settings — with the exceptions, and the one refusal,
    /// that Android's `SettingsViewModel.applyImportedSettings` makes as well:
    ///
    ///   - `weightKg == 0` is not a value but the ABSENCE of one. Writing it
    ///     would discard a real local weight for nothing, so that stays.
    ///   - `language` and `statsFromDate` stay local if the file has no such key
    ///     or an unusable value there. An empty string the file does state is a
    ///     choice, "(System)" or the whole history, and is restored like any
    ///     other. The sanitiser turns all of these into "", so the question goes
    ///     to `raw`.
    ///   - `biometricEnabled == true` is applied only if the device can
    ///     authenticate: the lock fails closed, so arming it without a
    ///     credential would lock the user out at the next start.
    ///
    /// - Returns: `true` when the lock was asked for and not applied.
    private func applySettings(
        _ backup: BackupFile, deviceCanAuthenticate: Bool
    ) async throws -> Bool {
        guard let preferences, let raw = backup.settings else { return false }
        let current = await preferences.load()
        var merged = SettingsSanitizer.sanitize(raw)
        if merged.language.isEmpty, raw.language != "" { merged.language = current.language }
        if merged.weightKg <= 0.0 { merged.weightKg = current.weightKg }
        if merged.statsFromDate.isEmpty, raw.statsFromDate != "" {
            merged.statsFromDate = current.statsFromDate
        }
        let lockNotRestored = merged.biometricEnabled && !deviceCanAuthenticate
        if lockNotRestored { merged.biometricEnabled = false }
        try await preferences.replace(with: merged)
        return lockNotRestored
    }
}

// =============================================================================
// MERGE: counting duplicates
// =============================================================================
//
// IN AN EXTENSION, NOT IN THE TYPE BODY: `check-swift-length` holds the body to
// what SwiftLint's `type_body_length` allows, and an extension is not counted.
// =============================================================================

extension BackupImporter {

    /// The MERGE de-duplication key: same instant, same LOCAL drink.
    struct MergeKey: Hashable {
        let timestampMillis: Int64
        let drinkId: Int64
    }

    /// How many more rows each key may add in a MERGE: the backup's count of the
    /// key minus the count already on this device.
    ///
    /// WHY COUNT. The entry sheet composes every reading at minute precision, so
    /// two servings of one drink logged in the same minute share a key while
    /// being two real entries. Asking "does the key exist?" per row — the check
    /// this replaces — also saw the rows the same transaction had just written,
    /// so the second serving was skipped against the first, even on an empty
    /// device. Comparing counts keeps both and still makes a repeated merge of
    /// the same file a no-op, because afterwards both sides hold the key equally
    /// often. Android's `BackupRepository.importMerge` counts the same way.
    ///
    /// Must run inside the import transaction and before its first insert, so
    /// the local counts are the device's own. Entries whose drink the map does
    /// not know are left out; the import loop rejects them anyway.
    static func mergeQuota(
        _ db: Database, _ incoming: [ConsumptionEntry], idMap: [Int64: Int64]
    ) throws -> [MergeKey: Int] {
        var inBackup: [MergeKey: Int] = [:]
        for entry in incoming {
            guard let drinkId = idMap[entry.drinkId] else { continue }
            inBackup[MergeKey(timestampMillis: entry.timestampMillis, drinkId: drinkId), default: 0] += 1
        }
        var quota: [MergeKey: Int] = [:]
        for (key, count) in inBackup {
            let onDevice = try Entry
                .filter(Column("timestampMillis") == key.timestampMillis && Column("drinkId") == key.drinkId)
                .fetchCount(db)
            quota[key] = count - onDevice
        }
        return quota
    }
}
