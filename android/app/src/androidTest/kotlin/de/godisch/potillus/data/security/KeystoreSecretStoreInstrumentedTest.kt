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
package de.godisch.potillus.data.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.GeneralSecurityException
import java.security.KeyStore

// =============================================================================
// KeystoreSecretStoreInstrumentedTest – the store on the real Android Keystore
// =============================================================================
//
// WHY ON-DEVICE
//   KeystoreSecretStoreTest runs on the JVM, where there is no Android Keystore, and
//   replaces it with a fake. What the fake assumes is checked here: that a key is
//   found again, that a missing one is reported and not generated, and that the test
//   with the throwaway key leaves nothing behind. A Keystore that fails cannot be
//   had on request; that part stays with the fake.
//
//   The alias is the test's own. The settings of the installed app are sealed under
//   another one and are not touched.
// =============================================================================

@RunWith(AndroidJUnit4::class)
class KeystoreSecretStoreInstrumentedTest {

    private val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val secret = "settings".toByteArray()

    @Before
    @After
    fun deleteTheTestKey() {
        keystore.deleteEntry(ALIAS)
    }

    /** A second instance stands for the next start of the app: it finds the same key. */
    @Test
    fun aSealedBlobOpensInAnotherInstance() {
        val sealed = KeystoreSecretStore(ALIAS).seal(secret)

        assertArrayEquals(secret, KeystoreSecretStore(ALIAS).open(sealed))
    }

    @Test
    fun openWithoutAKeyIsFinalAndCreatesNone() {
        val store = KeystoreSecretStore(ALIAS)
        val sealed = store.seal(secret)
        keystore.deleteEntry(ALIAS)

        assertThrows(GeneralSecurityException::class.java) { store.open(sealed) }
        assertFalse("open must not generate a key", keystore.containsAlias(ALIAS))
    }

    /** The first seal finds no key and therefore runs the test with the throwaway key. */
    @Test
    fun theThrowawayKeyIsDeleted() {
        KeystoreSecretStore(ALIAS).seal(secret)

        assertFalse(keystore.containsAlias("${ALIAS}_probe"))
    }

    private companion object {
        const val ALIAS = "potillus_test_key"
    }
}
