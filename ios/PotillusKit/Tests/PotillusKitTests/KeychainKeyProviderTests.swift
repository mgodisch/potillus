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
import Security
import XCTest
@testable import PotillusKit

// =============================================================================
// KeychainKeyProviderTests.swift – a Keychain fault must not cost the key
// =============================================================================
//
// `KeychainKeyProvider` on a fake Keychain, because the real one is unreachable
// from `swift test` and does not fail on request. What is under test is the verdict
// after a failure: the Keychain's fault, which passes, or the key's, which does not.
//
// The counterpart on Android is `KeystoreSecretStoreTest`.
// =============================================================================

final class KeychainKeyProviderTests: XCTestCase {

    private static let account = "test_key"

    /// Items in memory, with two ways to fail.
    private final class FakeKeychain: KeychainItems, @unchecked Sendable {
        var items: [String: Data] = [:]
        /// How many of the next operations fail, whichever they are.
        var faults = 0
        /// An item that exists and can never be read again.
        var brokenAccount: String?

        private func answer() throws {
            guard faults > 0 else { return }
            faults -= 1
            throw KeychainError.unexpectedStatus(errSecNotAvailable)
        }

        func read(_ account: String) throws -> Data? {
            try answer()
            if account == brokenAccount { throw KeychainError.unexpectedStatus(errSecDecode) }
            return items[account]
        }

        func add(_ data: Data, account: String) throws -> Bool {
            try answer()
            guard items[account] == nil else { return false }
            items[account] = data
            return true
        }

        func delete(_ account: String) throws {
            try answer()
            items[account] = nil
            if account == brokenAccount { brokenAccount = nil }
        }
    }

    private let keychain = FakeKeychain()
    private var provider: KeychainKeyProvider {
        KeychainKeyProvider(items: keychain, account: Self.account)
    }

    func testTheKeyIsCreatedOnceAndFoundAgain() throws {
        let first = try provider.key()
        let second = try provider.key()

        XCTAssertEqual(first, second)
        XCTAssertEqual(Array(keychain.items.keys), [Self.account])
    }

    func testAFaultIsReportedAsTransientAndKeepsTheKey() throws {
        let key = try provider.key()
        keychain.faults = 2 // the key and the throwaway item

        XCTAssertThrowsError(try provider.key()) { error in
            XCTAssertEqual(error as? KeychainError, .unavailable)
        }

        XCTAssertEqual(try provider.key(), key)
    }

    func testAFaultThatPassesAtOnceDoesNotSurface() throws {
        let key = try provider.key()
        keychain.faults = 1

        XCTAssertEqual(try provider.key(), key)
        XCTAssertEqual(Array(keychain.items.keys), [Self.account], "the throwaway item is gone")
    }

    /// The Keychain works and only this item does not: that is final, and the
    /// provider leaves the replacement to the caller.
    func testABrokenItemIsReportedAsFinalAndCanBeReplaced() throws {
        let key = try provider.key()
        keychain.brokenAccount = Self.account

        XCTAssertThrowsError(try provider.key()) { error in
            XCTAssertEqual((error as? KeychainError)?.isTransient, false)
        }

        let replaced = try provider.replaceKey()
        XCTAssertNotEqual(replaced, key)
        XCTAssertEqual(try provider.key(), replaced)
    }

    /// A test that was interrupted leaves its item behind. The next one must not
    /// take that for a Keychain that does not work.
    func testALeftoverThrowawayItemDoesNotDisturb() throws {
        let key = try provider.key()
        keychain.items[Self.account + "_probe"] = Data([9])
        keychain.faults = 1

        XCTAssertEqual(try provider.key(), key)
    }
}
