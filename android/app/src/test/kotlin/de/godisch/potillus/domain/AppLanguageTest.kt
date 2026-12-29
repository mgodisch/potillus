/* vim: set et ts=4:
 * =============================================================================
 * Libellus Potionis - Privacy-Friendly Alcohol Tracker
 * Copyright (c) 2026 Martin A. Godisch <martin@godisch.de>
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
package de.godisch.potillus.domain

// =============================================================================
// AppLanguageTest.kt – Unit tests for AppLanguage
// =============================================================================
//
// WHAT IS TESTED:
//   • reconcile(): every way in which the stored preference and the platform's
//     per-app locale can agree or disagree, and that one correction settles it.
//   • appLocaleForSystem(): only Norwegian needs a per-app locale for "(System)".
//   • formattingLocale(): the region survives, an untranslated language does not,
//     and Portuguese without a country is that of Portugal.
//
// WHAT IS NOT: the calls to AppCompatDelegate, which need a live Activity. They
// live in PotillusApp.reconcileLanguage and only carry out what is decided here.
//
// SUPPORTED-TAGS FIXTURE: a small fixed set, for the reason LocaleDetectorTest
// gives: these tests are about the rules, not about the list of translations.
// =============================================================================

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** Unit tests for [AppLanguage]. */
class AppLanguageTest {

    private val supported = setOf("en", "de", "fr", "nb", "zh-TW")

    /** Calls [AppLanguage.reconcile] with tags; an empty [appLocale] means "none set". */
    private fun reconcile(preference: String, appLocale: String, system: String): AppLanguage.Correction = AppLanguage.reconcile(
        preference = preference,
        appLocale = appLocale.takeIf { it.isNotEmpty() }?.let { Locale.forLanguageTag(it) },
        system = Locale.forLanguageTag(system),
        supportedTags = supported,
    )

    private val nothing = AppLanguage.Correction()

    // ── reconcile: both sides agree ──────────────────────────────────────────

    @Test fun `a chosen language the platform runs in is left alone`() {
        assertEquals(nothing, reconcile(preference = "fr", appLocale = "fr", system = "de-DE"))
    }

    /** Choosing the phone's own language explicitly is a choice, not "(System)". */
    @Test fun `a chosen language equal to the system language is left alone`() {
        assertEquals(nothing, reconcile(preference = "de", appLocale = "de", system = "de-DE"))
    }

    @Test fun `following the system without a per-app locale needs nothing`() {
        assertEquals(nothing, reconcile(preference = "", appLocale = "", system = "de-DE"))
        assertEquals(nothing, reconcile(preference = "", appLocale = "", system = "hu-HU"))
    }

    // ── reconcile: following the system, with something left over ────────────

    /** Version 0.86.0 applied the detected tag at every launch without storing it. */
    @Test fun `the detected tag is removed while following the system`() {
        val expected = AppLanguage.Correction(appLocale = "")
        assertEquals(expected, reconcile(preference = "", appLocale = "de", system = "de-AT"))
        assertEquals(expected, reconcile(preference = "", appLocale = "zh-TW", system = "zh-Hant-HK"))
        assertEquals("English was the fallback for an untranslated language", expected, reconcile("", "en", "hu-HU"))
    }

    @Test fun `Nynorsk gets Bokmål while following the system`() {
        assertEquals(AppLanguage.Correction(appLocale = "nb"), reconcile(preference = "", appLocale = "", system = "nn-NO"))
        assertEquals(nothing, reconcile(preference = "", appLocale = "nb", system = "nn-NO"))
    }

    // ── reconcile: the user changed the language in the system settings ──────

    /** The case that used to be undone at the next start. */
    @Test fun `a language picked outside the app is adopted`() {
        assertEquals(AppLanguage.Correction(preference = "fr"), reconcile(preference = "", appLocale = "fr", system = "de-DE"))
        assertEquals(AppLanguage.Correction(preference = "fr"), reconcile(preference = "de", appLocale = "fr", system = "de-DE"))
    }

    @Test fun `resetting the language outside the app returns to the system`() {
        assertEquals(AppLanguage.Correction(preference = ""), reconcile(preference = "fr", appLocale = "", system = "de-DE"))
        assertEquals(
            "a Nynorsk phone needs its per-app locale at once",
            AppLanguage.Correction(preference = "", appLocale = "nb"),
            reconcile(preference = "fr", appLocale = "", system = "nn-NO"),
        )
    }

    // ── reconcile: one correction is enough ──────────────────────────────────

    /**
     * Applying a correction recreates the Activity, which asks again. A second
     * correction would recreate it once more, and two that undo each other would
     * never stop. So every combination has to be settled after one.
     */
    @Test fun `a corrected state needs no further correction`() {
        val stored = listOf("", "en", "de", "fr", "nb", "zh-TW")
        val systems = listOf("en-GB", "de-AT", "nn-NO", "no", "nb-NO", "hu-HU", "zh-Hant-HK")
        for (preference in stored) {
            for (appLocale in stored) {
                for (system in systems) {
                    val first = reconcile(preference, appLocale, system)
                    val second = reconcile(first.preference ?: preference, first.appLocale ?: appLocale, system)
                    assertEquals("preference '$preference', locale '$appLocale', system '$system'", nothing, second)
                }
            }
        }
    }

    // ── formattingLocale ─────────────────────────────────────────────────────

    @Test fun `the region of a translated language survives`() {
        assertEquals(Locale.UK, AppLanguage.formattingLocale(Locale.UK, supported))
        assertEquals(Locale.forLanguageTag("de-AT"), AppLanguage.formattingLocale(Locale.forLanguageTag("de-AT"), supported))
    }

    @Test fun `an untranslated language formats like the English texts`() {
        assertEquals(Locale.ENGLISH, AppLanguage.formattingLocale(Locale.forLanguageTag("hu-HU"), supported))
    }

    @Test fun `Portuguese without a country formats as in Portugal`() {
        val tags = supported + setOf("pt", "pt-BR")
        fun formatted(tag: String): String = AppLanguage.formattingLocale(Locale.forLanguageTag(tag), tags).toLanguageTag()
        assertEquals("pt-PT", formatted("pt"))
        assertEquals("pt-BR", formatted("pt-BR"))
        assertEquals("pt-AO", formatted("pt-AO"))
    }
}
