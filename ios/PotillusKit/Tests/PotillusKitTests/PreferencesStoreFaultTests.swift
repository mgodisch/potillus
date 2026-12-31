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
// PreferencesStoreFaultTests.swift – the settings file while the Keychain fails
// =============================================================================
//
// What `PreferencesStore` makes of the two kinds of failure its key provider
// reports. How the provider tells them apart is the subject of
// `KeychainKeyProviderTests`; the locked device is in `PreferencesStoreTests`.
// =============================================================================

final class PreferencesStoreFaultTests: XCTestCase {

    private var fileURL: URL!
    private let key = SymmetricKey(size: .bits256)

    override func setUp() {
        super.setUp()
        fileURL = URL(fileURLWithPath: NSTemporaryDirectory())
            .appendingPathComponent("\(UUID().uuidString).bin")
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: fileURL)
        super.tearDown()
    }

    private func healthyStore() -> PreferencesStore {
        PreferencesStore(fileURL: fileURL, keyProvider: InMemoryKeyProvider(key: key))
    }

    /// Fails with `failure` until the test clears it or the key is replaced.
    private final class FailingKeyProvider: SecretKeyProviding, @unchecked Sendable {
        var failure: KeychainError?
        private(set) var replacements = 0
        private var stored: SymmetricKey

        init(key: SymmetricKey, failure: KeychainError) {
            stored = key
            self.failure = failure
        }

        func key() throws -> SymmetricKey {
            if let failure { throw failure }
            return stored
        }

        func replaceKey() throws -> SymmetricKey {
            replacements += 1
            failure = nil
            stored = SymmetricKey(size: .bits256)
            return stored
        }
    }

    /// A Keychain that does not work counts like a locked device: the launch learns
    /// that the settings cannot be read, and nothing is written over them.
    func testAKeychainFaultCostsNoSettings() async throws {
        try await healthyStore().update { $0.biometricEnabled = true }
        let before = try Data(contentsOf: fileURL)
        let provider = FailingKeyProvider(key: key, failure: .unavailable)
        let store = PreferencesStore(fileURL: fileURL, keyProvider: provider)

        do {
            _ = try await store.loadIfReadable()
            XCTFail("settings that cannot be read must not come back as defaults")
        } catch let error as PreferencesError {
            XCTAssertEqual(error, .unavailable)
        }
        do {
            try await store.update { $0.dailyLimitGrams = 10.0 }
            XCTFail("a write over settings that could not be read must throw")
        } catch let error as PreferencesError {
            XCTAssertEqual(error, .unavailable)
        }

        XCTAssertEqual(try Data(contentsOf: fileURL), before)
        XCTAssertEqual(provider.replacements, 0)
        provider.failure = nil
        let settings = try await store.loadIfReadable()
        XCTAssertTrue(settings.biometricEnabled)
    }

    /// A key that is unusable for good yields the defaults, and the next write
    /// replaces it. Without that, no setting could be stored again.
    func testAnUnusableKeyIsReplacedByTheNextWrite() async throws {
        try await healthyStore().update { $0.dailyLimitGrams = 30.0 }
        let provider = FailingKeyProvider(key: key, failure: .unexpectedKeySize(5))
        let store = PreferencesStore(fileURL: fileURL, keyProvider: provider)

        let atLaunch = try await store.loadIfReadable()
        XCTAssertEqual(atLaunch, AppSettings())
        XCTAssertEqual(provider.replacements, 0, "reading must not replace a key")

        try await store.update { $0.dailyLimitGrams = 10.0 }
        XCTAssertEqual(provider.replacements, 1)
        let reopened = await PreferencesStore(fileURL: fileURL, keyProvider: provider).load()
        XCTAssertEqual(reopened.dailyLimitGrams, 10.0)
    }
}
