// vim: set et ts=4:
// =============================================================================
// Libellus Potionis - Privacy-Friendly Alcohol Tracker
// Copyright (c) 2026-2027 Martin A. Godisch <martin@godisch.de>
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

import CryptoKit
import XCTest
@testable import PotillusKit

// =============================================================================
// PreferencesStoreTests.swift – the settings file must be unreadable and durable
// =============================================================================
//
// Real AES-256-GCM, a real file, a temporary directory. Only the KEY is injected:
// the Keychain is unreachable from a plain `swift test` process, which has no
// keychain access entitlement. Everything the store actually does — sealing,
// nonce freshness, atomic replacement, tamper detection, graceful degradation on
// key loss — is exercised against the code that ships.
// =============================================================================

final class PreferencesStoreTests: XCTestCase {

    private var directory: URL!
    private var fileURL: URL!
    private var key: SymmetricKey!

    override func setUpWithError() throws {
        try super.setUpWithError()
        directory = URL(fileURLWithPath: NSTemporaryDirectory())
            .appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        fileURL = directory.appendingPathComponent("prefs.bin")
        key = SymmetricKey(size: .bits256)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
        try super.tearDownWithError()
    }

    private func makeStore(key overrideKey: SymmetricKey? = nil) -> PreferencesStore {
        PreferencesStore(
            fileURL: fileURL,
            keyProvider: InMemoryKeyProvider(key: overrideKey ?? key)
        )
    }

    /// A store built the way `makeDefault()` builds the real one: seeding on.
    ///
    /// - Parameter millis: The instant the "install" happens at. 1_766_000_000_000
    ///   is 2025-12-17 UTC; the tests below pin only the parts that do not depend
    ///   on the machine's time zone.
    private func makeSeedingStore(millis: Int64) -> PreferencesStore {
        PreferencesStore(
            fileURL: fileURL,
            keyProvider: InMemoryKeyProvider(key: key),
            seedsStatsFloor: true,
            clock: FixedClock(millis: millis)
        )
    }

    // ── First-launch seeding ─────────────────────────────────────────────────
    //
    // Android falls back to the package's firstInstallTime when no start date was
    // ever stored, so statistics begin on the day of the installation. Without a floor of
    // its own the iOS Statistics screen would count the days of the current
    // period that precede the install as abstinent.

    func testAFirstLaunchSeedsTheStatisticsFloorWithTheInstallDay() async throws {
        let noon = try localMillis(day: 24, hour: 12)
        let settings = await makeSeedingStore(millis: noon).load()
        XCTAssertEqual(settings.statsFromDate, "2026-03-24")
    }

    func testTheSeedIsEverythingElseUntouched() async {
        let settings = await makeSeedingStore(millis: 1_766_000_000_000).load()
        var expected = AppSettings()
        expected.statsFromDate = settings.statsFromDate
        XCTAssertEqual(settings, expected, "only the floor may differ from the defaults")
    }

    /// The seed must be WRITTEN, or it would be recomputed as "today" on every
    /// launch and the floor would follow the user around forever.
    func testTheSeedIsPersistedAndDoesNotMoveWithTheClock() async {
        _ = await makeSeedingStore(millis: 1_766_000_000_000).load()
        XCTAssertTrue(FileManager.default.fileExists(atPath: fileURL.path))

        // A later launch, a later clock, the same stored date.
        let firstDate = DayResolver.today(
            now: 1_766_000_000_000,
            changeHour: AppSettings().dayChangeHour,
            changeMinute: AppSettings().dayChangeMinute
        )
        let reopened = await makeSeedingStore(millis: 1_768_000_000_000).load()
        XCTAssertEqual(reopened.statsFromDate, firstDate)
    }

    /// An empty floor is a user's deliberate "cover my whole history"
    /// (SettingsModel.clearStatsFromDate). Seeding must never undo it.
    func testClearingTheFloorSurvivesTheNextLaunch() async throws {
        let store = makeSeedingStore(millis: 1_766_000_000_000)
        _ = await store.load()
        try await store.update { $0.statsFromDate = "" }

        let reopened = makeSeedingStore(millis: 1_768_000_000_000)
        let settings = await reopened.load()
        XCTAssertEqual(settings.statsFromDate, "", "a cleared floor must stay cleared")
    }

    /// An installation that already has a file predates the fix and is left
    /// alone, exactly as an existing database is not seeded with presets.
    func testAnExistingInstallationIsNotSeeded() async throws {
        let existing = makeStore()
        try await existing.update { $0.dailyLimitGrams = 30.0 }

        let settings = await makeSeedingStore(millis: 1_766_000_000_000).load()
        XCTAssertEqual(settings.statsFromDate, "")
        XCTAssertEqual(settings.dailyLimitGrams, 30.0)
    }

    /// Tests, previews and screenshots build the store directly and must keep
    /// their pristine defaults.
    func testAStoreWithoutTheFlagDoesNotSeed() async {
        let settings = await makeStore().load()
        XCTAssertEqual(settings.statsFromDate, "")
    }

    /// A PRESENT but unreadable file is not a first launch, and must not seed.
    ///
    /// This is the device-restore case, and it is reachable: the key is
    /// `ThisDeviceOnly`, so restoring a backup onto a new phone brings prefs.bin
    /// back without the key that opens it. Seeding on "readFromDisk() returned
    /// nil", which this case satisfies, would set the floor to the RESTORE date,
    /// and a user who had opted their database into the device backup would find
    /// their whole restored history silently dropped out of every statistic. The
    /// file's existence is the signal, so the answer here is the plain defaults:
    /// no floor, the whole history.
    func testAnUnreadableFileIsNotAFirstLaunchAndDoesNotSeed() async throws {
        // An installation writes its settings under one key...
        let existing = makeStore()
        try await existing.update { $0.dailyLimitGrams = 30.0 }
        XCTAssertTrue(FileManager.default.fileExists(atPath: fileURL.path))

        // ...and comes back under another: the restored phone, new keychain.
        let restored = PreferencesStore(
            fileURL: fileURL,
            keyProvider: InMemoryKeyProvider(key: SymmetricKey(size: .bits256)),
            seedsStatsFloor: true,
            clock: FixedClock(millis: 1_766_000_000_000)
        )
        let settings = await restored.load()

        XCTAssertEqual(settings.statsFromDate, "", "a restore must not floor the statistics")
        XCTAssertEqual(settings, AppSettings(), "an unreadable file yields the canonical defaults")
    }

    /// The corollary: an unreadable file must not be overwritten by a seed
    /// either. `seedOnFirstLaunch` persists what it seeds, so seeding here would
    /// have destroyed the very bytes a future key recovery would need.
    func testAnUnreadableFileIsLeftOnDisk() async throws {
        let existing = makeStore()
        try await existing.update { $0.dailyLimitGrams = 30.0 }
        let before = try Data(contentsOf: fileURL)

        let restored = PreferencesStore(
            fileURL: fileURL,
            keyProvider: InMemoryKeyProvider(key: SymmetricKey(size: .bits256)),
            seedsStatsFloor: true,
            clock: FixedClock(millis: 1_766_000_000_000)
        )
        _ = await restored.load()

        let after = try Data(contentsOf: fileURL)
        XCTAssertEqual(before, after, "reading an unreadable file must not rewrite it")
    }

    // ── A key the Keychain will not hand over yet ────────────────────────────
    //
    // `WhenUnlocked` items are unreadable while the device is locked. That is a
    // transient state. Folded into "wrong key", it would make `load()` cache
    // the defaults, and the next `update()` would seal those defaults over the
    // user's settings. These pin the separation.

    func testALockedKeychainYieldsDefaultsWithoutCachingThem() async throws {
        try await makeStore().update { $0.dailyLimitGrams = 30.0 }
        let provider = LockableKeyProvider(key: key)
        let store = PreferencesStore(fileURL: fileURL, keyProvider: provider)

        let whileLocked = await store.load()
        XCTAssertEqual(whileLocked, AppSettings(), "nothing better is available yet")

        provider.locked = false
        let afterUnlock = await store.load()
        XCTAssertEqual(afterUnlock.dailyLimitGrams, 30.0, "the real settings, not a cached default")
    }

    func testALockedKeychainRefusesToWriteAndLeavesTheFileAlone() async throws {
        try await makeStore().update { $0.dailyLimitGrams = 30.0 }
        let before = try Data(contentsOf: fileURL)
        let provider = LockableKeyProvider(key: key)
        let store = PreferencesStore(fileURL: fileURL, keyProvider: provider)

        do {
            try await store.update { $0.dailyLimitGrams = 10.0 }
            XCTFail("a write over settings that could not be read must throw")
        } catch let error as PreferencesError {
            XCTAssertEqual(error, .unavailable)
        }

        XCTAssertEqual(try Data(contentsOf: fileURL), before, "the file must not be touched")
        provider.locked = false
        let settings = await store.load()
        XCTAssertEqual(settings.dailyLimitGrams, 30.0)
    }

    func testALockedKeychainDoesNotCountAsAFirstLaunch() async throws {
        try await makeStore().update { $0.dailyLimitGrams = 30.0 }
        let provider = LockableKeyProvider(key: key)
        let store = PreferencesStore(
            fileURL: fileURL, keyProvider: provider,
            seedsStatsFloor: true, clock: FixedClock(millis: 1_766_000_000_000)
        )

        _ = await store.load()
        provider.locked = false
        let settings = await store.load()

        XCTAssertEqual(settings.statsFromDate, "", "no seed was written over the real file")
        XCTAssertEqual(settings.dailyLimitGrams, 30.0)
    }

    // ── Round trip ───────────────────────────────────────────────────────────

    func testFirstLaunchYieldsTheCanonicalDefaults() async {
        let settings = await makeStore().load()
        XCTAssertEqual(settings, AppSettings())
        XCTAssertFalse(
            FileManager.default.fileExists(atPath: fileURL.path),
            "reading must not create a file"
        )
    }

    func testSettingsSurviveAReopen() async throws {
        let store = makeStore()
        try await store.update { $0.dailyLimitGrams = 42.0; $0.themeMode = .night }

        // A second store over the same file and key: the app after a restart.
        let reopened = await makeStore().load()
        XCTAssertEqual(reopened.dailyLimitGrams, 42.0, accuracy: 1e-9)
        XCTAssertEqual(reopened.themeMode, .night)
    }

    func testReplaceOverwritesEveryField() async throws {
        let store = makeStore()
        try await store.update { $0.dailyLimitGrams = 42.0 }

        var wanted = AppSettings()
        wanted.language = "de"
        try await store.replace(with: wanted)

        let reopened = await makeStore().load()
        XCTAssertEqual(reopened, wanted)
        XCTAssertEqual(
            reopened.dailyLimitGrams, AppSettings().dailyLimitGrams,
            "replace must not merge with the old value"
        )
    }

    // ── The file is genuinely encrypted ──────────────────────────────────────

    /// The plainest possible check, and the one that matters: no field value may
    /// be findable in the bytes on disk.
    func testTheFileOnDiskRevealsNothing() async throws {
        try await makeStore().update {
            $0.dailyLimitGrams = 437.0
            $0.language = "de"
            $0.statsFromDate = "2026-01-01"
        }

        let blob = try Data(contentsOf: fileURL)
        for secret in ["dailyLimitGrams", "437", "2026-01-01", "themeMode", "SYSTEM"] {
            XCTAssertNil(
                blob.range(of: Data(secret.utf8)),
                "plaintext '\(secret)' found in the encrypted file"
            )
        }
    }

    /// A fresh nonce per write means two saves of identical settings differ.
    /// Otherwise an observer of the file could tell that nothing changed — or
    /// worse, that the same value was restored twice.
    func testEveryWriteUsesAFreshNonce() async throws {
        let store = makeStore()
        try await store.replace(with: AppSettings())
        let first = try Data(contentsOf: fileURL)

        try await store.replace(with: AppSettings())
        let second = try Data(contentsOf: fileURL)

        XCTAssertNotEqual(first, second, "identical settings must not produce identical bytes")
        XCTAssertEqual(first.count, second.count, "same plaintext, same length")
    }

    /// GCM's authentication tag makes tampering detectable rather than silently
    /// effective: a flipped bit must not become a changed alcohol limit.
    func testATamperedFileFallsBackToDefaults() async throws {
        try await makeStore().update { $0.dailyLimitGrams = 42.0 }

        var blob = try Data(contentsOf: fileURL)
        blob[blob.count - 1] ^= 0x01  // flip one bit of the authentication tag
        try blob.write(to: fileURL)

        let settings = await makeStore().load()
        XCTAssertEqual(settings, AppSettings(), "tampering must not yield usable settings")
    }

    /// The key is `ThisDeviceOnly`, so a restored device backup brings the file
    /// without the key. That is a normal event: fall back to defaults, do not
    /// crash. The user's real settings travel in the JSON backup.
    func testAWrongKeyFallsBackToDefaultsInsteadOfThrowing() async throws {
        try await makeStore().update { $0.dailyLimitGrams = 42.0 }

        let otherDevice = makeStore(key: SymmetricKey(size: .bits256))
        let settings = await otherDevice.load()
        XCTAssertEqual(settings, AppSettings())
    }

    func testAnEmptyOrTruncatedFileFallsBackToDefaults() async throws {
        // The awaits are hoisted out of the assertions: XCTAssert* takes its
        // arguments as autoclosures, which are synchronous, so `await` cannot
        // appear inside one. Naming the values also makes a failure report say
        // which of the two cases broke.
        try Data().write(to: fileURL)
        let fromEmptyFile = await makeStore().load()
        XCTAssertEqual(fromEmptyFile, AppSettings(), "an empty file must read as defaults")

        try Data([0x00, 0x01, 0x02]).write(to: fileURL)
        let fromTruncatedFile = await makeStore().load()
        XCTAssertEqual(fromTruncatedFile, AppSettings(), "a truncated file must read as defaults")
    }

    /// After falling back, a save must succeed and produce a readable file, so a
    /// user whose key was lost is not stuck with an unwritable store.
    func testTheStoreRecoversAfterAnUnreadableFile() async throws {
        try Data([0xDE, 0xAD, 0xBE, 0xEF]).write(to: fileURL)

        let store = makeStore()
        try await store.update { $0.dailyLimitGrams = 42.0 }

        let reopened = await makeStore().load()
        XCTAssertEqual(reopened.dailyLimitGrams, 42.0, accuracy: 1e-9)
    }

    // ── Observation ──────────────────────────────────────────────────────────

    /// A view must render immediately, so the stream opens with the current value.
    func testObservationEmitsTheCurrentValueImmediately() async throws {
        let store = makeStore()
        try await store.update { $0.language = "fr" }

        var iterator = await store.observe().makeAsyncIterator()
        let first = await iterator.next()
        XCTAssertEqual(first?.language, "fr")
    }

    func testObservationEmitsAgainAfterAWrite() async throws {
        let store = makeStore()
        var iterator = await store.observe().makeAsyncIterator()

        _ = await iterator.next()  // the initial value
        try await store.update { $0.maxDrinkDaysPerWeek = 3 }

        let updated = await iterator.next()
        XCTAssertEqual(updated?.maxDrinkDaysPerWeek, 3)
    }

    // ── Atomicity ────────────────────────────────────────────────────────────

    /// The write goes through a temp file and a rename, so no stray file may be
    /// left behind. A half-written blob is indistinguishable from tampering.
    func testWritingLeavesNoTemporaryFilesBehind() async throws {
        try await makeStore().update { $0.dailyLimitGrams = 42.0 }

        let contents = try FileManager.default.contentsOfDirectory(atPath: directory.path)
        XCTAssertEqual(contents, ["prefs.bin"])
    }
}

// =============================================================================
// What the launch learns about settings it cannot read
// =============================================================================
//
// An extension, not more members: `type_body_length` counts the class body and
// this suite was already at the limit.

extension PreferencesStoreTests {

    /// The launch asks this way, because the defaults would tell it that no lock
    /// is set.
    func testALockedKeychainIsReportedToTheLaunch() async throws {
        try await makeStore().update { $0.biometricEnabled = true }
        let provider = LockableKeyProvider(key: key)
        let store = PreferencesStore(fileURL: fileURL, keyProvider: provider)

        do {
            _ = try await store.loadIfReadable()
            XCTFail("settings that cannot be read must not come back as defaults")
        } catch let error as PreferencesError {
            XCTAssertEqual(error, .unavailable)
        }

        provider.locked = false
        let settings = try await store.loadIfReadable()
        XCTAssertTrue(settings.biometricEnabled)
    }

    /// A lost key is final, not a matter of trying again: the launch gets the
    /// defaults, or the owner would never see their diary again.
    func testALostKeyStillYieldsTheDefaultsAtLaunch() async throws {
        try await makeStore().update { $0.biometricEnabled = true }
        let store = PreferencesStore(
            fileURL: fileURL,
            keyProvider: InMemoryKeyProvider(key: SymmetricKey(size: .bits256))
        )

        let settings = try await store.loadIfReadable()
        XCTAssertEqual(settings, AppSettings())
    }
}

// =============================================================================
// A setting the app has given up
// =============================================================================

extension PreferencesStoreTests {

    /// 0.86.0 stored a body weight; this app has no such setting. The first read
    /// must take it out of the file rather than skip over it, and must leave the
    /// other settings as they were.
    func testAValueOfARemovedSettingIsErasedOnTheFirstRead() async throws {
        var wanted = AppSettings()
        wanted.dailyLimitGrams = 42.0
        wanted.language = "de"
        var object = try jsonObject(try JSONEncoder().encode(wanted))
        object["weightKg"] = 82.5
        try seal(object)

        let loaded = await makeStore().load()

        XCTAssertEqual(loaded, wanted)
        let onDisk = try storedObject()
        XCTAssertNil(onDisk["weightKg"], "the value must be gone from the file")
        XCTAssertEqual(onDisk["dailyLimitGrams"] as? Double, 42.0)
        XCTAssertEqual(onDisk["language"] as? String, "de")
    }

    /// A file without such a value is not written again: every write uses a fresh
    /// nonce, so identical bytes prove that none took place.
    func testReadingACurrentFileDoesNotRewriteIt() async throws {
        try await makeStore().update { $0.dailyLimitGrams = 42.0 }
        let before = try Data(contentsOf: fileURL)

        _ = await makeStore().load()

        XCTAssertEqual(try Data(contentsOf: fileURL), before)
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private func jsonObject(_ data: Data) throws -> [String: Any] {
        try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
    }

    /// Writes `object` the way the store does: AES-GCM, nonce and tag included.
    private func seal(_ object: [String: Any]) throws {
        let plaintext = try JSONSerialization.data(withJSONObject: object)
        let sealed = try AES.GCM.seal(plaintext, using: key)
        try XCTUnwrap(sealed.combined).write(to: fileURL)
    }

    /// What the file holds, decrypted but not decoded into `AppSettings`.
    private func storedObject() throws -> [String: Any] {
        let box = try AES.GCM.SealedBox(combined: try Data(contentsOf: fileURL))
        return try jsonObject(try AES.GCM.open(box, using: key))
    }
}

// The seed's day, in an extension for the same reason.
extension PreferencesStoreTests {

    /// The day of the installation is the LOGICAL one. Whoever installs the app at
    /// 01:00 and logs the evening's drinks files them under the day before, because
    /// the day changes at 04:00; a floor on the calendar day would drop them.
    func testANightTimeInstallSeedsTheLogicalDay() async throws {
        let night = try localMillis(day: 24, hour: 1)
        let settings = await makeSeedingStore(millis: night).load()
        XCTAssertEqual(settings.statsFromDate, "2026-03-23")
    }

    /// The instant the device's own clock reads the given hour in March 2026. The
    /// store reads the seed in the device zone, so the test has to as well.
    private func localMillis(day: Int, hour: Int) throws -> Int64 {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        let date = try XCTUnwrap(
            calendar.date(from: DateComponents(year: 2026, month: 3, day: day, hour: hour))
        )
        return Int64(date.timeIntervalSince1970 * 1000)
    }
}

// =============================================================================
// Limits are whole numbers
// =============================================================================

extension PreferencesStoreTests {

    /// A backup restored by an older version can have left a fraction in the file.
    /// The settings would show 13 g and the days be counted over 12.5 g.
    func testStoredFractionsAreReadAsWholeNumbers() async throws {
        var stored = AppSettings()
        stored.dailyLimitGrams = 12.5
        stored.weeklyLimitGrams = 80.4
        try seal(try jsonObject(try JSONEncoder().encode(stored)))

        let loaded = await makeStore().load()

        XCTAssertEqual(loaded.dailyLimitGrams, 13.0)
        XCTAssertEqual(loaded.weeklyLimitGrams, 80.0)
    }
}

// The stub of the locked-Keychain tests, outside the class for its length.
extension PreferencesStoreTests {

    /// A provider whose Keychain is "locked" until the test says otherwise.
    private final class LockableKeyProvider: SecretKeyProviding, @unchecked Sendable {
        var locked = true
        let stored: SymmetricKey
        init(key: SymmetricKey) { stored = key }
        func key() throws -> SymmetricKey {
            if locked { throw KeychainError.unavailableWhileLocked }
            return stored
        }
        func replaceKey() throws -> SymmetricKey {
            XCTFail("a key that is merely unreachable must not be replaced")
            return stored
        }
    }
}
