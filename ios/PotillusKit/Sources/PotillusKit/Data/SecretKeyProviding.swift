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
import Foundation
import Security

// =============================================================================
// SecretKeyProviding.swift – where the preferences encryption key lives
// =============================================================================
//
// The iOS counterpart of the Android Keystore alias "potillus_prefs_key".
//
// The key is a protocol, not a global, for one reason: the Keychain is not
// reachable from a plain `swift test` process (it has no code-signing entitlement
// for a keychain access group). Injecting the provider lets the store be tested
// against an in-memory key, while the app injects the real Keychain one. The
// crypto under test is then exactly the crypto that ships.
//
// A SILENT KEYCHAIN IS NOT A LOST KEY
//   The Keychain is a system service and can fail for a moment. For the caller the
//   difference to a key that is gone decides everything: after a loss, starting
//   over with the defaults is right; after a fault it would throw away settings
//   that are still there. The status code does not settle it, since a general error
//   can stand for either.
//
//   After an unexpected status the provider therefore puts the Keychain to the
//   test with a throwaway item. If that fails as well, the fault is the Keychain's
//   (`KeychainError.unavailable`). If it works, the own key gets a second try, and
//   only a failure of that one counts against the key. What remains is a fault that
//   hits the key twice and spares the throwaway item between the two.
//
//   Android's `KeystoreSecretStore` decides the same way.
// =============================================================================

/// Supplies the symmetric key used to encrypt the preferences file.
public protocol SecretKeyProviding: Sendable {
    /// The key, created on first use and stable thereafter.
    ///
    /// - Throws: `KeychainError`. If it `isTransient`, the key may well exist and the
    ///   caller tries again later; any other one is a verdict on the key.
    func key() throws -> SymmetricKey

    /// Discards the stored key and creates a new one. What the old key sealed can
    /// then never be opened again, so this is only for a write that replaces all of
    /// it, after `key()` has failed for good. Without it no write would ever succeed
    /// once the stored key is unusable.
    func replaceKey() throws -> SymmetricKey
}

/// Everything that can go wrong reaching the Keychain.
public enum KeychainError: Error, Equatable, CustomStringConvertible {
    /// The key exists but cannot be read RIGHT NOW: the item's class is
    /// `WhenUnlocked` and the device is locked (`errSecInteractionNotAllowed`).
    /// A transient condition, not a lost or wrong key — callers must not treat
    /// the preferences as unusable on it, or they would overwrite real settings
    /// with defaults on the next write. See `PreferencesStore.readFromDisk`.
    case unavailableWhileLocked
    /// The Keychain does not work at the moment, whatever the item. Transient like
    /// the locked device, and to be treated the same way.
    case unavailable
    case unexpectedStatus(OSStatus)
    case unexpectedKeySize(Int)

    /// Whether the failure says nothing about the key, so that trying again later is
    /// the right answer.
    public var isTransient: Bool {
        switch self {
        case .unavailableWhileLocked, .unavailable: return true
        case .unexpectedStatus, .unexpectedKeySize: return false
        }
    }

    public var description: String {
        switch self {
        case .unavailableWhileLocked:
            return "Keychain item is not accessible while the device is locked."
        case .unavailable:
            return "The Keychain is not available."
        case .unexpectedStatus(let status):
            return "Keychain operation failed with status \(status)."
        case .unexpectedKeySize(let bytes):
            return "Stored key has \(bytes) bytes, expected 32."
        }
    }
}

/// Stores a 256-bit key in the Keychain, generating it on first launch.
public struct KeychainKeyProvider: SecretKeyProviding {

    /// Bytes in an AES-256 key.
    private static let keyByteCount = 32

    /// What the throwaway item holds. The content does not matter.
    private static let probe = Data([1, 2, 3, 4])

    private let items: any KeychainItems
    private let account: String

    /// The throwaway item's name; it must not be the key's.
    private var probeAccount: String { account + "_probe" }

    /// - Parameters:
    ///   - service: Keychain service, defaults to the bundle identifier.
    ///   - account: Item name; the analogue of the Android Keystore alias.
    public init(
        service: String = "de.godisch.potillus",
        account: String = "potillus_prefs_key"
    ) {
        self.init(items: SystemKeychainItems(service: service), account: account)
    }

    /// For the tests, which let a fake Keychain fail.
    init(items: any KeychainItems, account: String) {
        self.items = items
        self.account = account
    }

    public func key() throws -> SymmetricKey {
        if let existing = try storedKey() { return existing }
        return try createKey()
    }

    public func replaceKey() throws -> SymmetricKey {
        try items.delete(account)
        return try createKey()
    }

    // ── The key ──────────────────────────────────────────────────────────────

    /// The stored key, `nil` if there is none. Separates a fault of the Keychain
    /// from a fault of the key; see A SILENT KEYCHAIN IS NOT A LOST KEY above.
    private func storedKey() throws -> SymmetricKey? {
        do {
            return try readKey()
        } catch KeychainError.unexpectedStatus {
            guard keychainWorks() else { throw KeychainError.unavailable }
            return try readKey()
        }
    }

    private func readKey() throws -> SymmetricKey? {
        guard let data = try items.read(account) else { return nil }
        guard data.count == Self.keyByteCount else {
            throw KeychainError.unexpectedKeySize(data.count)
        }
        return SymmetricKey(data: data)
    }

    private func createKey() throws -> SymmetricKey {
        let key = SymmetricKey(size: .bits256)
        let isNew = try items.add(key.withUnsafeBytes { Data($0) }, account: account)
        // Another code path created the key between our miss and this add — the
        // classic first-launch race. The key that won is just as good (it IS the
        // app's key from here on), so read it back instead of failing the launch
        // over a lost race. A key that was not stored must never be returned:
        // whatever it sealed could not be opened at the next launch.
        guard isNew else {
            guard let existing = try readKey() else {
                throw KeychainError.unexpectedStatus(errSecDuplicateItem)
            }
            return existing
        }
        return key
    }

    /// Whether the Keychain can store an item and hand it out again right now.
    private func keychainWorks() -> Bool {
        do {
            // A leftover of an interrupted test would make the add fail.
            try items.delete(probeAccount)
            _ = try items.add(Self.probe, account: probeAccount)
            let answer = try items.read(probeAccount)
            // The result must not depend on the tidying up; see above for a leftover.
            try? items.delete(probeAccount)
            return answer == Self.probe
        } catch {
            return false
        }
    }
}

/// The three Keychain operations `KeychainKeyProvider` needs. A protocol so that the
/// tests can let them fail, which the real Keychain does not do on request — and
/// which it cannot do at all in a `swift test` process.
protocol KeychainItems: Sendable {
    /// The item's content, `nil` if there is no such item.
    func read(_ account: String) throws -> Data?

    /// Stores a new item. Returns `false`, storing nothing, if one exists already.
    func add(_ data: Data, account: String) throws -> Bool

    /// Deletes the item; one that does not exist is no failure.
    func delete(_ account: String) throws
}

/// `KeychainItems` on the real Keychain.
struct SystemKeychainItems: KeychainItems {

    let service: String

    /// The query identifying one item.
    ///
    /// `kSecUseDataProtectionKeychain` opts in to the modern, iOS-style keychain
    /// on every platform, so the same code behaves identically on macOS.
    private func baseQuery(_ account: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecUseDataProtectionKeychain as String: true,
        ]
    }

    func read(_ account: String) throws -> Data? {
        var query = baseQuery(account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne

        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)

        switch status {
        case errSecSuccess:
            guard let data = item as? Data else { throw KeychainError.unexpectedStatus(status) }
            return data
        case errSecItemNotFound:
            return nil
        default:
            throw failure(status)
        }
    }

    func add(_ data: Data, account: String) throws -> Bool {
        var attributes = baseQuery(account)
        attributes[kSecValueData as String] = data
        // WhenUnlockedThisDeviceOnly is the strictest sensible class:
        //   - "WhenUnlocked": unreadable while the device is locked, so a stolen
        //     locked phone yields nothing.
        //   - "ThisDeviceOnly": the item is excluded from every backup, iCloud
        //     and encrypted local alike, and never migrates to a new device.
        // The consequence is deliberate and matches the Android design: restoring
        // a device backup does NOT carry the key across, so the encrypted
        // preferences file becomes unreadable. That is acceptable because the
        // preferences are re-derivable — the JSON backup carries them — while a
        // key that travels in backups would undo the point of encrypting at all.
        //
        // Two asymmetries to Android worth knowing:
        //   - "WhenUnlocked" means a read while the device is LOCKED fails with
        //     errSecInteractionNotAllowed (mapped to `unavailableWhileLocked`
        //     below). An Android Keystore key without `setUnlockedDeviceRequired`
        //     is usable at any time. The store treats the iOS failure as "not
        //     now", never as "no key".
        //   - A Keychain item outlives the app: deleting and reinstalling the app
        //     finds the old key still there, whereas Android's Keystore drops the
        //     key with the app. Harmless — the file it sealed is gone — but the
        //     stale item stays, and the new installation simply reuses it.
        attributes[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly

        let status = SecItemAdd(attributes as CFDictionary, nil)
        switch status {
        case errSecSuccess: return true
        case errSecDuplicateItem: return false
        default: throw failure(status)
        }
    }

    func delete(_ account: String) throws {
        let status = SecItemDelete(baseQuery(account) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw failure(status) }
    }

    private func failure(_ status: OSStatus) -> KeychainError {
        status == errSecInteractionNotAllowed ? .unavailableWhileLocked : .unexpectedStatus(status)
    }
}

/// A key held only in memory, for tests. Never used by the app.
public struct InMemoryKeyProvider: SecretKeyProviding {
    private let symmetricKey: SymmetricKey

    public init(key: SymmetricKey = SymmetricKey(size: .bits256)) {
        self.symmetricKey = key
    }

    public func key() throws -> SymmetricKey { symmetricKey }

    /// `key()` cannot fail here, so nothing ever has to be replaced.
    public func replaceKey() throws -> SymmetricKey { symmetricKey }
}
