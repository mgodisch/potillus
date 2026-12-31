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
import PotillusKit
import Security
import XCTest

// =============================================================================
// KeychainKeyProviderDeviceTests.swift – the provider on the real Keychain
// =============================================================================
//
// `KeychainKeyProviderTests` in PotillusKit replaces the Keychain with a fake,
// because a plain `swift test` process has no access to it. This target runs inside
// the app and has. It checks what the fake assumes: a stored key is found again, and
// a replaced one is not.
//
// The service is the test's own, so the key of the installed app is not touched.
// =============================================================================

final class KeychainKeyProviderDeviceTests: XCTestCase {

    private static let service = "de.godisch.potillus.tests.keychain"

    override func setUp() {
        super.setUp()
        deleteTestItems()
    }

    override func tearDown() {
        deleteTestItems()
        super.tearDown()
    }

    private func deleteTestItems() {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: Self.service,
            kSecUseDataProtectionKeychain as String: true,
        ]
        SecItemDelete(query as CFDictionary)
    }

    private func makeProvider() -> KeychainKeyProvider {
        KeychainKeyProvider(service: Self.service, account: "test_key")
    }

    /// A second provider stands for the next launch of the app.
    func testTheKeyIsFoundAgainByAnotherProvider() throws {
        let created = try makeProvider().key()

        XCTAssertEqual(try makeProvider().key(), created)
    }

    func testAReplacedKeyIsTheOneFoundAfterwards() throws {
        let first = try makeProvider().key()

        let replaced = try makeProvider().replaceKey()

        XCTAssertNotEqual(replaced, first)
        XCTAssertEqual(try makeProvider().key(), replaced)
    }
}
