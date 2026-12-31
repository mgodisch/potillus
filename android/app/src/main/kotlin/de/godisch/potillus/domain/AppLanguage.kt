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
package de.godisch.potillus.domain

// =============================================================================
// AppLanguage.kt – which language the app runs in, and who decides
// =============================================================================
//
// THE CHOICE IS KEPT IN TWO PLACES, and neither can be dropped:
//   • AppSettings.language, the app's own preference. Backups carry it, the
//     Settings picker shows it, and "" means "(System)".
//   • The PER-APP LOCALE of the platform, reached through AppCompatDelegate. It
//     is what Android resolves string resources by. Since Android 13 the user
//     can change it without opening the app, under Settings → Apps → Language.
//
// THE PLATFORM HAS THE LAST WORD. Where the two disagree, the user has changed
// the language outside the app, because every change made inside it writes both.
// So the preference follows the per-app locale and not the other way round.
// Overwriting the locale from the preference would undo what the user has just
// set in the system settings, at every launch.
//
// "(SYSTEM)" MEANS NO PER-APP LOCALE AT ALL. An empty locale list leaves the
// choice to Android, and that is worth more than applying the detected tag:
//   • The region survives. A British phone reports "en-GB" and gets 28/12/2026;
//     the bare tag "en" would format the date the American way.
//   • The whole list of preferred languages counts, not only its first entry.
//   • A change of the phone's language reaches the running app.
//   • The system settings show "System default" rather than a language nobody
//     has picked.
//
// NORWEGIAN IS THE ONE EXCEPTION; see [appLocaleForSystem].
//
// WHY THIS IS A PURE OBJECT. The calls to AppCompatDelegate need a running
// Activity and stay in PotillusApp.reconcileLanguage. What they should do is
// decided here, on plain values, so AppLanguageTest covers every case on the JVM.
// =============================================================================

import java.util.Locale

/** Pure decisions about the app language; see the file header for the model. */
object AppLanguage {

    /** What the picker's bare `pt` stands for; see [formattingLocale]. */
    private val EUROPEAN_PORTUGUESE: Locale = Locale.forLanguageTag("pt-PT")

    /**
     * What has to change so that the preference and the per-app locale agree.
     *
     * `null` means "leave this one alone", which is different from `""`, the
     * value that stands for "(System)" in both places.
     *
     * @property preference The tag to store in [de.godisch.potillus.domain.model.AppSettings.language].
     * @property appLocale  The tag to apply as the per-app locale.
     */
    data class Correction(val preference: String? = null, val appLocale: String? = null)

    /**
     * The per-app locale that "(System)" stands for on a phone set to [system]:
     * `""` for every language but two.
     *
     * Nynorsk (`nn`) and the collective code `no` have no translation of their
     * own. Android would skip them and take the next language of the user's list,
     * or English if there is none, although the app ships Bokmål, which any
     * reader of Nynorsk can read. So `nb` is applied explicitly for them.
     * [LocaleDetector] folds the same two codes.
     *
     * @param system The phone's first preferred language.
     */
    fun appLocaleForSystem(system: Locale): String =
        if (system.language in LocaleDetector.READ_AS_BOKMAL) "nb" else ""

    /**
     * Compares the two places the language is kept in and says what to correct.
     *
     * The cases, in the order the code asks for them:
     *  1. A language is chosen and the platform runs in it. Nothing to do.
     *  2. No language is chosen, and the platform either has no per-app locale or
     *     has the one the phone's own language maps to. The app follows the
     *     system; the per-app locale is brought to [appLocaleForSystem]. This also
     *     removes a detected tag that version 0.86.0 applied at every launch.
     *     Someone who picks the phone's own language in the system settings ends
     *     up here too and gets "(System)", which is the same language.
     *  3. A language is stored, and the platform has no per-app locale: the user
     *     has set the app back to "System default" outside of it.
     *  4. Anything else: the user has picked another language outside the app.
     *
     * Applying the result and calling this again yields no further correction,
     * which matters because applying a locale recreates the Activity, and the new
     * Activity asks again.
     *
     * @param preference    The stored tag, `""` for "(System)".
     * @param appLocale     The first per-app locale, or `null` if there is none.
     * @param system        The phone's first preferred language.
     * @param supportedTags The tags the app ships translations for.
     */
    fun reconcile(
        preference: String,
        appLocale: Locale?,
        system: Locale,
        supportedTags: Set<String>,
    ): Correction {
        val applied = appLocale?.let { LocaleDetector.detect(it, supportedTags) }.orEmpty()
        val followsSystem = applied.isEmpty() || applied == LocaleDetector.detect(system, supportedTags)
        val forSystem = appLocaleForSystem(system)
        return when {
            preference.isNotEmpty() && applied == preference -> Correction()
            preference.isEmpty() && followsSystem -> Correction(appLocale = forSystem.takeIf { it != applied })
            applied.isEmpty() -> Correction(preference = "", appLocale = forSystem.takeIf { it.isNotEmpty() })
            else -> Correction(preference = applied)
        }
    }

    /**
     * The locale to format dates and numbers in while the interface runs under
     * [configured].
     *
     * Without a per-app locale, [configured] is whatever the phone is set to,
     * and that can be a language the app has no translation for. Its texts are
     * then English, and a Hungarian month name between them would be wrong. So
     * the locale is used as it is, region included, where a translation exists,
     * and English takes its place where none does.
     *
     * PORTUGUESE WITHOUT A COUNTRY MEANS PORTUGAL. The picker offers "Português"
     * (`pt`) beside "Português (Brasil)" (`pt-BR`), and the texts of the first are
     * European. For the platform's locale data a bare `pt` is Brazil, so it would
     * put "29 de dez. de 2026" and "1.500" between them. `Loc.locale(for:)` does
     * the same on iOS.
     *
     * @param configured    The first locale of the configuration in force.
     * @param supportedTags The tags the app ships translations for.
     */
    fun formattingLocale(configured: Locale, supportedTags: Set<String>): Locale {
        val fallsBackToEnglish = LocaleDetector.detect(configured, supportedTags) == "en"
        return when {
            fallsBackToEnglish && configured.language != "en" -> Locale.ENGLISH
            configured.language == "pt" && configured.country.isEmpty() -> EUROPEAN_PORTUGUESE
            else -> configured
        }
    }
}
