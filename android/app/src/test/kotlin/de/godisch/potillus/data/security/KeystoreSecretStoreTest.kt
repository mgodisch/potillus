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
 *
 * UNIT TEST — KeystoreSecretStore
 *
 * The real Android Keystore is unavailable on the plain JVM, so these tests
 * use ordinary software AES-256 keys. Two groups:
 *
 *  - The pure cipher logic via the key-injecting seam (sealWithKey / openWithKey):
 *    the IV framing, the encrypt/decrypt round-trip, GCM tamper detection, and
 *    malformed input.
 *  - What seal and open make of a Keystore that fails, with [FakeKeys] in its
 *    place: a fault of the Keystore must cost neither the key nor the blob.
 *
 * The access to the real Keystore is covered on a device, by
 * KeystoreSecretStoreInstrumentedTest.
 */
package de.godisch.potillus.data.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Verifies the envelope-encryption logic of [KeystoreSecretStore].
 */
class KeystoreSecretStoreTest {

    private val store = KeystoreSecretStore(keyAlias = "test-alias")

    /** A fresh software AES-256 key (no Android Keystore involved). */
    private fun softwareKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    /** seal → open returns the original plaintext. */
    @Test
    fun roundTrip_returnsOriginalPlaintext() {
        val key = softwareKey()
        val plaintext = "the quick brown fox".toByteArray()

        val sealed = store.sealWithKey(key, plaintext)
        val opened = store.openWithKey(key, sealed)

        assertArrayEquals(plaintext, opened)
    }

    /** The sealed blob is framed as [12-byte IV || ciphertext+tag] and is not plaintext. */
    @Test
    fun sealed_hasIvPrefixAndIsNotPlaintext() {
        val key = softwareKey()
        val plaintext = ByteArray(32) { it.toByte() }

        val sealed = store.sealWithKey(key, plaintext)

        // 12-byte IV + ciphertext + 16-byte GCM tag ⇒ strictly longer than plaintext+IV.
        assertEquals(true, sealed.size > plaintext.size + 12)
        assertFalse("ciphertext must not equal plaintext", sealed.copyOfRange(12, sealed.size).contentEquals(plaintext))
    }

    /** Encrypting the same plaintext twice yields different output (fresh IV per call). */
    @Test
    fun sealingTwice_producesDifferentCiphertext() {
        val key = softwareKey()
        val plaintext = "same input".toByteArray()

        val a = store.sealWithKey(key, plaintext)
        val b = store.sealWithKey(key, plaintext)

        assertFalse("two seals of the same input must differ", a.contentEquals(b))
        // ...but both still decrypt back to the same plaintext.
        assertArrayEquals(plaintext, store.openWithKey(key, a))
        assertArrayEquals(plaintext, store.openWithKey(key, b))
    }

    /** A flipped byte in the ciphertext fails the GCM authentication tag check. */
    @Test
    fun tamperedCiphertext_throws() {
        val key = softwareKey()
        val sealed = store.sealWithKey(key, "payload".toByteArray())
        sealed[sealed.size - 1] = (sealed[sealed.size - 1] + 1).toByte() // corrupt the tag

        assertThrows(GeneralSecurityException::class.java) {
            store.openWithKey(key, sealed)
        }
    }

    /** Opening with a different key fails (the key is what protects the data). */
    @Test
    fun wrongKey_throws() {
        val sealed = store.sealWithKey(softwareKey(), "payload".toByteArray())

        assertThrows(GeneralSecurityException::class.java) {
            store.openWithKey(softwareKey(), sealed) // different key
        }
    }

    /**
     * A truncated blob must throw a [GeneralSecurityException] — the SAME
     * exception family as tampering — because it states the same kind of
     * failure: the blob cannot be opened, now or later.
     */
    @Test
    fun blobTooShort_throwsGeneralSecurityException() {
        assertThrows(GeneralSecurityException::class.java) {
            store.openWithKey(softwareKey(), ByteArray(5))
        }
    }

    /** The boundary case: exactly IV-sized (12-byte) input is parsed (empty
     *  ciphertext), and then fails as a normal GCM authentication error — not
     *  as a length error. Documents where the length guard ends. */
    @Test
    fun blobExactlyIvSized_failsAuthenticationNotLengthCheck() {
        assertThrows(GeneralSecurityException::class.java) {
            store.openWithKey(softwareKey(), ByteArray(12))
        }
    }

    // ── A Keystore that fails ─────────────────────────────────────────────────

    /**
     * Stands in for the Android Keystore, holding one software key.
     *
     * @property faults How many of the next calls fail, whichever they are.
     */
    private class FakeKeys(var stored: SecretKey? = newKey()) : SecretKeys {
        var faults = 0

        /** Fails only [find], for a key that exists and is unusable for good. */
        var storedKeyIsBroken = false
        var created = 0

        private fun answer() {
            if (faults > 0) {
                faults--
                // Unchecked, as the Keystore's own providers throw it.
                throw ProviderException("Keystore operation failed")
            }
        }

        override fun find(): SecretKey? {
            answer()
            if (storedKeyIsBroken) throw GeneralSecurityException("Invalid key blob")
            return stored
        }

        override fun create(): SecretKey {
            answer()
            created++
            storedKeyIsBroken = false
            return newKey().also { stored = it }
        }

        override fun <T> withThrowawayKey(use: (SecretKey) -> T): T {
            answer()
            return use(newKey())
        }

        companion object {
            fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
    }

    private val secret = "settings".toByteArray()

    /** The first seal generates the key, and later calls keep to it. */
    @Test
    fun firstSeal_createsTheKeyOnce() {
        val keys = FakeKeys(stored = null)
        val store = KeystoreSecretStore(keys)

        val first = store.seal(secret)
        val second = store.seal(secret)

        assertArrayEquals(secret, store.open(first))
        assertArrayEquals(secret, store.open(second))
        assertEquals(1, keys.created)
    }

    /**
     * While the Keystore is out of order, open reports an I/O fault, which the caller
     * answers by waiting, and the blob opens once the Keystore is back.
     */
    @Test
    fun openDuringAKeystoreFault_reportsItAndKeepsTheKey() {
        val keys = FakeKeys()
        val store = KeystoreSecretStore(keys)
        val sealed = store.seal(secret)
        val key = keys.stored

        keys.faults = 2 // the lookup and the test with the throwaway key
        val failure = assertThrows(KeystoreUnavailableException::class.java) { store.open(sealed) }

        assertTrue("DataStore and the read guards look for this type", IOException::class.java.isInstance(failure))
        assertEquals(key, keys.stored)
        assertEquals(0, keys.created)
        assertArrayEquals(secret, store.open(sealed))
    }

    /** A fault that is over by the second try does not surface at all. */
    @Test
    fun openAfterAShortFault_succeedsOnTheSecondTry() {
        val keys = FakeKeys()
        val store = KeystoreSecretStore(keys)
        val sealed = store.seal(secret)

        keys.faults = 1

        assertArrayEquals(secret, store.open(sealed))
        assertEquals(0, keys.created)
    }

    /** A write during a fault fails as an I/O fault, and the key stays. */
    @Test
    fun sealDuringAKeystoreFault_reportsItAndKeepsTheKey() {
        val keys = FakeKeys()
        val store = KeystoreSecretStore(keys)
        val key = keys.stored

        keys.faults = 2

        assertThrows(KeystoreUnavailableException::class.java) { store.seal(secret) }
        assertEquals(key, keys.stored)
        assertEquals(0, keys.created)
    }

    /** Without its key a blob is lost, and open must not put a new key in the place. */
    @Test
    fun openWithoutAKey_isFinalAndCreatesNone() {
        val keys = FakeKeys()
        val store = KeystoreSecretStore(keys)
        val sealed = store.seal(secret)
        keys.stored = null

        assertThrows(GeneralSecurityException::class.java) { store.open(sealed) }
        assertEquals(0, keys.created)
    }

    /** A damaged blob is final too: the Keystore works, so the fault is the blob's. */
    @Test
    fun openOfADamagedBlob_isFinal() {
        val store = KeystoreSecretStore(FakeKeys())
        val sealed = store.seal(secret)
        sealed[sealed.size - 1] = (sealed[sealed.size - 1] + 1).toByte()

        assertThrows(GeneralSecurityException::class.java) { store.open(sealed) }
    }

    /**
     * A key that exists and is unusable for good must not block the app: open says
     * so, and the seal that follows, with which DataStore resets the file, replaces
     * the key.
     */
    @Test
    fun anUnusableKey_isReplacedBySeal() {
        val keys = FakeKeys()
        val store = KeystoreSecretStore(keys)
        val sealed = store.seal(secret)
        val broken = keys.stored
        keys.storedKeyIsBroken = true

        assertThrows(GeneralSecurityException::class.java) { store.open(sealed) }
        val resealed = store.seal(secret)

        assertNotEquals(broken, keys.stored)
        assertArrayEquals(secret, store.open(resealed))
    }
}
